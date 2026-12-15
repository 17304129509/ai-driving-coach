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
    /** High-confidence YOLO threshold trusted immediately without Transformer confirmation. */
    val trustedPrimaryConfThreshold: Double = 0.50,
    /** Primary YOLO acceptance confidence threshold. */
    val primaryConfThreshold: Double = 0.26,
    /** Soft lower threshold for Transformer-confirmed or 2-frame CV rescue when resource load is low. */
    val softConfThreshold: Double = 0.14,
    /** Minimum Transformer score counted as supporting evidence (confirms YOLO / prevents FP suppression). */
    val transformerSupportThreshold: Double = 0.25,
    /** High-confidence threshold for Slow-Fast Transformer Auditor direct rescue of YOLO misses. */
    val transformerRescueThreshold: Double = 0.48,
    /** IoU threshold for Transformer confirmation of a weak YOLO candidate. */
    val transformerConfirmIou: Double = 0.30,
    /** IoU threshold for Transformer support of a newly-appearing moderate YOLO candidate. */
    val transformerSupportIou: Double = 0.22,
    /** Suppress newly-appearing moderate YOLO detections when fresh Transformer audit gives zero support. */
    val suppressUnconfirmedNewDetections: Boolean = true,
    /** Suppress smaller nested split-boxes inside a larger higher-confidence vehicle (multi-detection cleanup). */
    val suppressNestedSplitDuplicates: Boolean = true,
    /** Cross-class deduplication IoU threshold (critical for NMS-free YOLO26n & Slow-Fast fusion). */
    val crossClassDedupIou: Double = 0.55,
    /** Minimum Sobel-like gradient energy inside candidate box to reject flat cast shadows / asphalt. */
    val minEdgeEnergy: Double = 22.0,
    /** Reduced gradient energy factor allowed when a weak candidate persists across 2 frames. */
    val temporalPersistenceEdgeFactor: Double = 0.65,
    /** Require 2-frame temporal persistence for CV-only weak rescues (prevents single-frame tree/sign FP). */
    val requireTemporalForCvOnlyRescue: Boolean = true,
    /** Enable 3D physical-size class correction (prevents sedans misread as Truck/Bus). */
    val enable3dSizePrior: Boolean = true,
    /** Maximum height (m) for passenger car reclassification sanity check. */
    val maxCarPhysHeightMeters: Double = 2.35,
    /** Maximum frontal area (m^2) for passenger car reclassification sanity check. */
    val maxCarPhysAreaSqMeters: Double = 6.8,
    /** Auto-bypass soft-threshold image verification when steady-state latency exceeds this budget (ms). */
    val maxLatencyBudgetMs: Double = 110.0,
)

data class HybridVerificationStats(
    val horizonFiltered: Int = 0,
    val facadeFiltered: Int = 0,
    val crossClassDeduped: Int = 0,
    val nestedMultiDetSuppressed: Int = 0,
    val sizeReclassified: Int = 0,
    val softRescued: Int = 0,
    val temporalRescued: Int = 0,
    val transformerConfirmed: Int = 0,
    val transformerRescued: Int = 0,
    val transformerSuppressedFp: Int = 0,
    val bypassedForResourceBudget: Boolean = false,
)

data class HybridVerificationResult(
    val detections: List<ObjectDetection>,
    val stats: HybridVerificationStats,
)

/**
 * Slow-Fast Transformer Audit + Traditional CV + Monocular 3D Geometry Hybrid Verifier.
 *
 * Adapted from `TrafficProject-Backend/yolobase/hybrid_cv.py` for mobile dashcams:
 *   1. Horizon & edge-facade plausibility gate: drops sky ghosts above horizon and giant
 *      border-touching vertical storefront/pillar false positives.
 *   2. Monocular 3D physical-size class prior: reclassifies sedan-sized Truck/Bus false labels to `car`
 *      so height-fused range estimation doesn't overestimate distance by ~2x.
 *   3. Slow-Fast Transformer Auditor fusion (`extraAuditDetections` from lazy-loaded D-FINE-Nano):
 *      - Confirms weak YOLO candidates (`softConf <= c < primaryConf`) with high precision, AND
 *      - Directly rescues high-confidence vehicles (`c >= transformerRescueThreshold`) missed by YOLO.
 *   4. Tightened CV-only rescue (when Transformer has not audited yet and resource load is low):
 *      requires 3D physical footprint + vehicle aspect ratio + 2-frame temporal persistence + Sobel texture,
 *      eliminating single-frame tree/foliage false positives.
 *   5. Final cross-class deduplication (`IoU > 0.55`) across all merged detections.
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
        extraAuditDetections: List<ObjectDetection> = emptyList(),
        auditAvailable: Boolean = extraAuditDetections.isNotEmpty(),
    ): HybridVerificationResult {
        if ((rawDetections.isEmpty() && extraAuditDetections.isEmpty()) || imageWidth <= 0 || imageHeight <= 0) {
            prevFrameCandidates = emptyList()
            return HybridVerificationResult(
                detections = emptyList(),
                stats = HybridVerificationStats(bypassedForResourceBudget = !lowResourceAvailable),
            )
        }

        val horizonY = imageHeight * visionConfig.horizonRatio
        val focalPx = LeadVehicleGeometry.focalLengthPx(imageWidth, visionConfig.cameraHorizontalFovDegrees)

        var horizonFiltered = 0
        var facadeFiltered = 0
        var sizeReclassified = 0
        var crossClassDeduped = 0
        var nestedMultiDetSuppressed = 0
        var softRescued = 0
        var temporalRescued = 0
        var transformerConfirmed = 0
        var transformerRescued = 0
        var transformerSuppressedFp = 0

        val validAudit = extraAuditDetections.filter { det ->
            det.width >= 3.0 && det.height >= 3.0 && det.bottom >= horizonY - 4.0 &&
                det.confidence >= config.transformerSupportThreshold &&
                !isEdgeClippedFacadeFalsePositive(det, imageWidth, imageHeight, confirmedByAudit = false)
        }

        val primary = ArrayList<ObjectDetection>(rawDetections.size)
        val weak = ArrayList<ObjectDetection>()

        for (det in rawDetections) {
            if (det.width < 3.0 || det.height < 3.0) continue
            // 1a. Horizon physical gate: ground vehicles cannot float completely above the horizon
            if (det.bottom < horizonY - 4.0) {
                horizonFiltered++
                continue
            }
            val supportedByAudit = validAudit.any { det.iou(it) >= config.transformerSupportIou }
            // 1b. Reject border-touching giant building/storefront false positives unless confirmed by Transformer
            if (isEdgeClippedFacadeFalsePositive(det, imageWidth, imageHeight, supportedByAudit)) {
                facadeFiltered++
                continue
            }
            if (det.confidence >= config.trustedPrimaryConfThreshold) {
                val (adjusted, changed) = apply3dSizePrior(det, imageHeight, focalPx)
                if (changed) sizeReclassified++
                primary += adjusted
            } else if (det.confidence >= config.primaryConfThreshold) {
                // Bidirectional Transformer audit: suppress newly-appearing moderate YOLO boxes
                // when fresh Transformer audit provides zero supporting overlap (eliminates fresh FP/multi-dets)
                val establishedInPrev = matchesPreviousFrame(det, prevFrameCandidates)
                if (auditAvailable && config.suppressUnconfirmedNewDetections && !supportedByAudit && !establishedInPrev) {
                    transformerSuppressedFp++
                    continue
                }
                val (adjusted, changed) = apply3dSizePrior(det, imageHeight, focalPx)
                if (changed) sizeReclassified++
                primary += adjusted
            } else if (det.confidence >= config.softConfThreshold) {
                weak += det
            }
        }

        // 2. Cross-class overlapping deduplication on primary YOLO boxes
        val dedupedPrimary = dedupCrossClass(primary)
        crossClassDeduped += primary.size - dedupedPrimary.size

        val finalList = ArrayList<ObjectDetection>(dedupedPrimary.size + weak.size + validAudit.size)
        finalList.addAll(dedupedPrimary)

        // 3. Slow-Fast Transformer confirmation of weak YOLO boxes & direct rescue of YOLO misses
        if (validAudit.isNotEmpty()) {
            for (wdet in weak.sortedByDescending { it.confidence }) {
                if (finalList.any { wdet.iou(it) > 0.40 }) continue
                val auditMatch = validAudit.firstOrNull { wdet.iou(it) >= config.transformerConfirmIou }
                if (auditMatch != null) {
                    val (adjusted, changed) = apply3dSizePrior(wdet, imageHeight, focalPx)
                    if (changed) sizeReclassified++
                    finalList += adjusted.copy(
                        confidence = max(adjusted.confidence, max(auditMatch.confidence, config.primaryConfThreshold + 0.05)),
                    )
                    transformerConfirmed++
                    softRescued++
                }
            }
            for (adet in validAudit.sortedByDescending { it.confidence }) {
                if (adet.confidence < config.transformerRescueThreshold) continue
                if (finalList.any { adet.iou(it) > 0.35 }) continue
                val (adjusted, changed) = apply3dSizePrior(adet, imageHeight, focalPx)
                if (changed) sizeReclassified++
                finalList += adjusted
                transformerRescued++
            }
        }

        // 4. Low-resource-gated CV-only soft-threshold rescue (only when Transformer didn't already confirm it)
        if (!lowResourceAvailable || weak.isEmpty()) {
            val (cleaned, dupRemoved, nestedRemoved) = dedupAndCleanMultiDets(finalList)
            crossClassDeduped += dupRemoved
            nestedMultiDetSuppressed += nestedRemoved
            prevFrameCandidates = cleaned.take(24)
            return HybridVerificationResult(
                detections = cleaned,
                stats = HybridVerificationStats(
                    horizonFiltered = horizonFiltered,
                    facadeFiltered = facadeFiltered,
                    crossClassDeduped = crossClassDeduped,
                    nestedMultiDetSuppressed = nestedMultiDetSuppressed,
                    sizeReclassified = sizeReclassified,
                    softRescued = softRescued,
                    temporalRescued = 0,
                    transformerConfirmed = transformerConfirmed,
                    transformerRescued = transformerRescued,
                    transformerSuppressedFp = transformerSuppressedFp,
                    bypassedForResourceBudget = !lowResourceAvailable,
                ),
            )
        }

        val nextTemporalCandidates = ArrayList<ObjectDetection>(finalList.size + weak.size)
        nextTemporalCandidates.addAll(finalList)

        for (wdet in weak.sortedByDescending { it.confidence }) {
            if (finalList.any { wdet.iou(it) > 0.40 }) continue
            val aspect = wdet.width / max(wdet.height, 1.0)
            if (aspect !in 0.55..3.2) continue

            val phys = estimatePhysicalSize(wdet, imageHeight, focalPx) ?: continue
            val (physW, physH, distM) = phys
            // Tight physical vehicle envelope (rejects tiny background bushes and giant structures)
            if (physW !in 0.75..4.2 || physH !in 0.85..4.2 || distM !in 4.0..140.0) continue

            val matchedPrev = matchesPreviousFrame(wdet, prevFrameCandidates)
            nextTemporalCandidates += wdet

            // Prevent single-frame tree/sign false positives when no Transformer auditor confirmed the box
            if (config.requireTemporalForCvOnlyRescue && !matchedPrev) {
                continue
            }

            if (lumaImage != null) {
                val edgeEnergy = computeBoxEdgeEnergy(wdet, imageWidth, imageHeight, lumaImage)
                val edgeFloor = if (matchedPrev) {
                    config.minEdgeEnergy * config.temporalPersistenceEdgeFactor
                } else {
                    config.minEdgeEnergy
                }
                if (edgeEnergy < edgeFloor) continue
            }

            val (adjusted, changed) = apply3dSizePrior(wdet, imageHeight, focalPx)
            if (changed) sizeReclassified++
            finalList += adjusted.copy(
                confidence = max(adjusted.confidence, config.primaryConfThreshold + 0.04),
            )
            softRescued++
            if (matchedPrev) temporalRescued++
        }

        val (dedupedFinal, dupRemoved, nestedRemoved) = dedupAndCleanMultiDets(finalList)
        crossClassDeduped += dupRemoved
        nestedMultiDetSuppressed += nestedRemoved
        prevFrameCandidates = nextTemporalCandidates.take(24)

        return HybridVerificationResult(
            detections = dedupedFinal,
            stats = HybridVerificationStats(
                horizonFiltered = horizonFiltered,
                facadeFiltered = facadeFiltered,
                crossClassDeduped = crossClassDeduped,
                nestedMultiDetSuppressed = nestedMultiDetSuppressed,
                sizeReclassified = sizeReclassified,
                softRescued = softRescued,
                temporalRescued = temporalRescued,
                transformerConfirmed = transformerConfirmed,
                transformerRescued = transformerRescued,
                transformerSuppressedFp = transformerSuppressedFp,
                bypassedForResourceBudget = false,
            ),
        )
    }

    private fun dedupAndCleanMultiDets(boxes: List<ObjectDetection>): Triple<List<ObjectDetection>, Int, Int> {
        if (boxes.size <= 1) return Triple(boxes, 0, 0)
        val sorted = boxes.sortedByDescending { it.confidence }
        val kept = ArrayList<ObjectDetection>(sorted.size)
        var dupRemoved = 0
        var nestedRemoved = 0
        for (cand in sorted) {
            if (kept.any { cand.iou(it) > config.crossClassDedupIou }) {
                dupRemoved++
                continue
            }
            if (config.suppressNestedSplitDuplicates) {
                val candArea = max(1.0, cand.width * cand.height)
                val isNestedSplit = kept.any { parent ->
                    val parentArea = max(1.0, parent.width * parent.height)
                    candArea < 0.60 * parentArea &&
                        cand.confidence < parent.confidence - 0.12 &&
                        boxIoA(cand, parent) >= 0.78
                }
                if (isNestedSplit) {
                    nestedRemoved++
                    continue
                }
            }
            kept += cand
        }
        return Triple(kept, dupRemoved, nestedRemoved)
    }

    private fun boxIoA(inner: ObjectDetection, outer: ObjectDetection): Double {
        val ix1 = max(inner.left, outer.left)
        val iy1 = max(inner.top, outer.top)
        val ix2 = min(inner.right, outer.right)
        val iy2 = min(inner.bottom, outer.bottom)
        val inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
        val innerArea = max(1e-6, inner.width * inner.height)
        return inter / innerArea
    }

    private fun isEdgeClippedFacadeFalsePositive(
        det: ObjectDetection,
        imageWidth: Int,
        imageHeight: Int,
        confirmedByAudit: Boolean,
    ): Boolean {
        if (confirmedByAudit || det.confidence >= 0.88) return false
        val touchesTopAndSide = det.top <= imageHeight * 0.06 &&
            (det.left <= imageWidth * 0.02 || det.right >= imageWidth * 0.98)
        val tallGiant = det.height > imageHeight * 0.72 && det.width < det.height * 0.85
        return touchesTopAndSide && tallGiant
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
