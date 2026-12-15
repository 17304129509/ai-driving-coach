package com.yujian.core.domain.vision

import com.yujian.core.domain.model.LumaImage
import com.yujian.core.domain.model.VisionConfig
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class HybridVerifierConfig(
    /** Primary acceptance confidence threshold. */
    val primaryConfThreshold: Double = 0.22,
    /** Soft lower threshold for hybrid CV + monocular 3D rescue when resource load is low. */
    val softConfThreshold: Double = 0.12,
    /** Cross-class deduplication IoU threshold (critical for NMS-free YOLO26n). */
    val crossClassDedupIou: Double = 0.60,
    /** Minimum Sobel-like gradient energy inside candidate box to reject flat cast shadows / asphalt. */
    val minEdgeEnergy: Double = 18.0,
    /** Reduced gradient energy threshold allowed when a weak candidate persists across 2 frames. */
    val temporalPersistenceEdgeFactor: Double = 0.55,
    /** Enable 3D physical-size class correction (prevents sedans misread as Truck/Bus). */
    val enable3dSizePrior: Boolean = true,
    /** Maximum height (m) for passenger car reclassification sanity check. */
    val maxCarPhysHeightMeters: Double = 2.35,
    /** Maximum frontal area (m^2) for passenger car reclassification sanity check. */
    val maxCarPhysAreaSqMeters: Double = 6.8,
    /** Auto-bypass soft-threshold image verification when inference latency exceeds this budget (ms). */
    val maxLatencyBudgetMs: Double = 110.0,
)

data class HybridVerificationStats(
    val horizonFiltered: Int = 0,
    val crossClassDeduped: Int = 0,
    val sizeReclassified: Int = 0,
    val softRescued: Int = 0,
    val temporalRescued: Int = 0,
    val bypassedForResourceBudget: Boolean = false,
)

data class HybridVerificationResult(
    val detections: List<ObjectDetection>,
    val stats: HybridVerificationStats,
)

/**
 * Lightweight Traditional CV + Monocular 3D Geometry Hybrid Verifier for mobile dashcams.
 *
 * Adapted from `TrafficProject-Backend/yolobase/hybrid_cv.py` for moving in-vehicle cameras:
 *   1. Horizon physical gate: drops physically impossible ground-vehicle boxes floating above the sky horizon.
 *   2. Monocular 3D physical-size class prior: reclassifies sedan-sized Truck/Bus false labels to `car`
 *      so height-fused range estimation doesn't overestimate distance by ~2x.
 *   3. Cross-class overlapping box deduplication (IoU > 0.60): removes duplicate Car/Van/Truck boxes
 *      emitted by NMS-free end-to-end heads (YOLO26n).
 *   4. Low-resource-gated soft-confidence rescue (`softConf <= score < primaryConf`): when CPU/latency
 *      headroom is available (`!economyMode && lastInferenceMs <= maxLatencyBudgetMs`), promotes weak
 *      distant-vehicle detections confirmed by monocular physical width/height plausibility and
 *      internal gradient edge energy (rejecting flat asphalt & cast shadows).
 */
class HybridVisionVerifier(
    private val visionConfig: VisionConfig = VisionConfig(),
    private val config: HybridVerifierConfig = HybridVerifierConfig(),
) {
    private var prevFrameCandidates: List<ObjectDetection> = emptyList()

    fun resetTemporalState() {
        prevFrameCandidates = emptyList()
    }

    fun verify(
        rawDetections: List<ObjectDetection>,
        imageWidth: Int,
        imageHeight: Int,
        lumaImage: LumaImage? = null,
        lowResourceAvailable: Boolean = true,
    ): HybridVerificationResult {
        if (rawDetections.isEmpty() || imageWidth <= 0 || imageHeight <= 0) {
            prevFrameCandidates = emptyList()
            return HybridVerificationResult(
                detections = emptyList(),
                stats = HybridVerificationStats(bypassedForResourceBudget = !lowResourceAvailable),
            )
        }

        val horizonY = imageHeight * visionConfig.horizonRatio
        val focalPx = LeadVehicleGeometry.focalLengthPx(imageWidth, visionConfig.cameraHorizontalFovDegrees)

        var horizonFiltered = 0
        var sizeReclassified = 0
        var crossClassDeduped = 0
        var softRescued = 0
        var temporalRescued = 0

        val primary = ArrayList<ObjectDetection>(rawDetections.size)
        val weak = ArrayList<ObjectDetection>()

        for (det in rawDetections) {
            if (det.width < 2.0 || det.height < 2.0) continue
            // 1. Horizon physical gate: ground vehicles cannot float completely above the horizon
            if (det.bottom < horizonY - 4.0) {
                horizonFiltered++
                continue
            }
            if (det.confidence >= config.primaryConfThreshold) {
                val (adjusted, changed) = apply3dSizePrior(det, imageHeight, focalPx)
                if (changed) sizeReclassified++
                primary += adjusted
            } else if (det.confidence >= config.softConfThreshold) {
                weak += det
            }
        }

        // 2. Cross-class overlapping deduplication (keep highest score per vehicle)
        val dedupedPrimary = dedupCrossClass(primary)
        crossClassDeduped += primary.size - dedupedPrimary.size

        // 3. Low-resource-gated soft-threshold rescue for distant / partially occluded vehicles
        if (!lowResourceAvailable || weak.isEmpty()) {
            prevFrameCandidates = dedupedPrimary
            return HybridVerificationResult(
                detections = dedupedPrimary,
                stats = HybridVerificationStats(
                    horizonFiltered = horizonFiltered,
                    crossClassDeduped = crossClassDeduped,
                    sizeReclassified = sizeReclassified,
                    softRescued = 0,
                    temporalRescued = 0,
                    bypassedForResourceBudget = !lowResourceAvailable,
                ),
            )
        }

        val finalList = ArrayList<ObjectDetection>(dedupedPrimary.size + weak.size)
        finalList.addAll(dedupedPrimary)
        val nextTemporalCandidates = ArrayList<ObjectDetection>(dedupedPrimary.size + weak.size)
        nextTemporalCandidates.addAll(dedupedPrimary)

        for (wdet in weak.sortedByDescending { it.confidence }) {
            if (finalList.any { wdet.iou(it) > 0.40 }) continue
            val phys = estimatePhysicalSize(wdet, imageHeight, focalPx) ?: continue
            val (physW, physH, distM) = phys
            // Enforce physically plausible vehicle footprint (0.65m..4.5m wide, 0.75m..4.4m tall, 4m..160m range)
            if (physW !in 0.65..4.5 || physH !in 0.75..4.4 || distM !in 4.0..160.0) continue

            val matchedPrev = matchesPreviousFrame(wdet, prevFrameCandidates)
            nextTemporalCandidates += wdet

            // Reject flat road/sky/shadow noise using fast gradient edge energy on luma frame,
            // allowing 2-frame temporally persistent candidates a gentler edge floor (adapted from hybrid_cv.py).
            var rescuedByTemporal = false
            if (lumaImage != null) {
                val edgeEnergy = computeBoxEdgeEnergy(wdet, imageWidth, imageHeight, lumaImage)
                if (edgeEnergy < config.minEdgeEnergy) {
                    val temporalFloor = config.minEdgeEnergy * config.temporalPersistenceEdgeFactor
                    if (!matchedPrev || edgeEnergy < temporalFloor) continue
                    rescuedByTemporal = true
                }
            }

            val (adjusted, changed) = apply3dSizePrior(wdet, imageHeight, focalPx)
            if (changed) sizeReclassified++
            finalList += adjusted.copy(
                confidence = max(adjusted.confidence, config.primaryConfThreshold + 0.04),
            )
            softRescued++
            if (rescuedByTemporal) temporalRescued++
        }

        prevFrameCandidates = nextTemporalCandidates.take(24)

        return HybridVerificationResult(
            detections = finalList,
            stats = HybridVerificationStats(
                horizonFiltered = horizonFiltered,
                crossClassDeduped = crossClassDeduped,
                sizeReclassified = sizeReclassified,
                softRescued = softRescued,
                temporalRescued = temporalRescued,
                bypassedForResourceBudget = false,
            ),
        )
    }

    private fun matchesPreviousFrame(cand: ObjectDetection, prev: List<ObjectDetection>): Boolean {
        if (prev.isEmpty()) return false
        val candCy = (cand.top + cand.bottom) * 0.5
        val maxShift = max(12.0, 1.2 * max(cand.width, cand.height))
        return prev.any { p ->
            if (cand.iou(p) >= 0.25) return@any true
            val prevCy = (p.top + p.bottom) * 0.5
            val shift = hypot(cand.centreX - p.centreX, candCy - prevCy)
            val widthRatio = cand.width / max(p.width, 1.0)
            shift <= maxShift && widthRatio in 0.50..2.0
        }
    }

    private fun dedupCrossClass(boxes: List<ObjectDetection>): List<ObjectDetection> {
        if (boxes.size <= 1) return boxes
        val sorted = boxes.sortedByDescending { it.confidence }
        val kept = ArrayList<ObjectDetection>(sorted.size)
        for (cand in sorted) {
            if (kept.none { cand.iou(it) > config.crossClassDedupIou }) {
                kept += cand
            }
        }
        return kept
    }

    private fun estimatePhysicalSize(
        det: ObjectDetection,
        imageHeight: Int,
        focalPx: Double,
    ): Triple<Double, Double, Double>? {
        val distM = LeadVehicleGeometry.distanceFromGround(
            bottomY = det.bottom,
            imageHeight = imageHeight,
            focalPx = focalPx,
            cameraHeightMeters = visionConfig.cameraHeightMeters,
            horizonRatio = visionConfig.horizonRatio,
        ) ?: return null
        val physW = det.width * distM / focalPx
        val physH = det.height * distM / focalPx
        if (!physW.isFinite() || !physH.isFinite()) return null
        return Triple(physW, physH, distM)
    }

    private fun apply3dSizePrior(
        det: ObjectDetection,
        imageHeight: Int,
        focalPx: Double,
    ): Pair<ObjectDetection, Boolean> {
        if (!config.enable3dSizePrior) return det to false
        val lbl = det.label.lowercase()
        if ((lbl != "truck" && lbl != "bus") || det.confidence >= 0.94) return det to false
        val phys = estimatePhysicalSize(det, imageHeight, focalPx) ?: return det to false
        val (physW, physH, _) = phys
        if (physH < config.maxCarPhysHeightMeters && (physW * physH) < config.maxCarPhysAreaSqMeters) {
            return det.copy(label = "car", confidence = max(det.confidence, 0.72)) to true
        }
        return det to false
    }

    private fun computeBoxEdgeEnergy(
        det: ObjectDetection,
        sourceWidth: Int,
        sourceHeight: Int,
        luma: LumaImage,
    ): Double {
        val sx = luma.width.toDouble() / sourceWidth.toDouble()
        val sy = luma.height.toDouble() / sourceHeight.toDouble()
        val x1 = max(1, floor(det.left * sx).toInt())
        val y1 = max(1, floor(det.top * sy).toInt())
        val x2 = min(luma.width - 2, ceil(det.right * sx).toInt())
        val y2 = min(luma.height - 2, ceil(det.bottom * sy).toInt())
        if (x2 <= x1 || y2 <= y1) return 0.0

        var sum = 0L
        var count = 0
        val stepY = max(1, (y2 - y1) / 16)
        val stepX = max(1, (x2 - x1) / 16)
        var y = y1
        while (y <= y2) {
            var x = x1
            while (x <= x2) {
                val gx = abs(luma.at(x + 1, y) - luma.at(x - 1, y))
                val gy = abs(luma.at(x, y + 1) - luma.at(x, y - 1))
                sum += gx + gy
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 0.0 else sum.toDouble() / count.toDouble()
    }
}
