package com.yujian.core.domain.vision

import com.yujian.core.domain.model.LaneObservation
import com.yujian.core.domain.model.LeadVehicleObservation
import com.yujian.core.domain.model.VisionConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** A single object detector box, in image pixels. */
data class ObjectDetection(
    val label: String,
    val confidence: Double,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val classId: Int = -1,
) {
    val width: Double get() = (right - left).coerceAtLeast(1.0)
    val height: Double get() = (bottom - top).coerceAtLeast(1.0)
    val centreX: Double get() = (left + right) / 2.0
    val area: Double get() = width * height

    fun iou(other: ObjectDetection): Double {
        val x1 = max(left, other.left)
        val y1 = max(top, other.top)
        val x2 = min(right, other.right)
        val y2 = min(bottom, other.bottom)
        val intersection = max(0.0, x2 - x1) * max(0.0, y2 - y1)
        val union = area + other.area - intersection
        return if (union <= 0.0) 0.0 else intersection / union
    }
}

object LeadVehicleGeometry {
    private val vehicleHeights = mapOf(
        "car" to 1.52,
        "van" to 1.85,
        "truck" to 2.8,
        "bus" to 3.05,
        "motorcycle" to 1.2,
    )

    fun focalLengthPx(imageWidth: Int, horizontalFovDegrees: Double): Double =
        (imageWidth / 2.0) / tan(horizontalFovDegrees * PI / 360.0)

    /** Distance from the bottom of the bounding box via the flat-ground assumption. */
    fun distanceFromGround(
        bottomY: Double,
        imageHeight: Int,
        focalPx: Double,
        cameraHeightMeters: Double,
        horizonRatio: Double,
    ): Double? {
        val horizon = imageHeight * horizonRatio
        val dy = bottomY - horizon
        if (dy < 3.0) return null
        val distance = focalPx * cameraHeightMeters / dy
        return distance.takeIf { it.isFinite() && it in 1.5..160.0 }
    }

    /** Distance from the apparent height, using a class prior. */
    fun distanceFromHeight(
        boxHeightPx: Double,
        focalPx: Double,
        label: String,
        config: VisionConfig,
    ): Double? {
        if (boxHeightPx < 2.0) return null
        val realHeight = vehicleHeights[label.lowercase()] ?: config.leadVehicleRealHeightMeters
        val distance = focalPx * realHeight / boxHeightPx
        return distance.takeIf { it.isFinite() && it in 1.5..160.0 }
    }

    data class DistanceEstimate(
        val distanceMeters: Double,
        val agreement: Double,
        val uncertaintyMeters: Double,
    )

    fun estimateDistanceDetailed(
        detection: ObjectDetection,
        imageHeight: Int,
        focalPx: Double,
        config: VisionConfig,
    ): DistanceEstimate? {
        val ground = distanceFromGround(
            detection.bottom,
            imageHeight,
            focalPx,
            config.cameraHeightMeters,
            config.horizonRatio,
        )
        val height = distanceFromHeight(detection.height, focalPx, detection.label, config)
        return when {
            ground != null && height != null -> {
                val fused = ground * 0.68 + height * 0.32
                val spread = abs(ground - height)
                val agreement = 1.0 - (spread / max(1.0, fused)).coerceIn(0.0, 1.0)
                val uncertainty = max(1.2, fused * 0.08 + spread * 0.45)
                DistanceEstimate(fused, agreement, uncertainty)
            }
            ground != null -> DistanceEstimate(ground, 0.55, max(1.8, ground * 0.14))
            height != null -> DistanceEstimate(height, 0.40, max(2.2, height * 0.18))
            else -> null
        }
    }

    fun estimateDistance(
        detection: ObjectDetection,
        imageHeight: Int,
        focalPx: Double,
        config: VisionConfig,
    ): Pair<Double, Double>? = estimateDistanceDetailed(detection, imageHeight, focalPx, config)
        ?.let { it.distanceMeters to it.agreement }
}

/**
 * Tracks the nearest in-lane vehicle and turns boxes into time headway / TTC.
 *
 * Distance is fused from ground-plane and apparent-height geometry. A 1D
 * constant-velocity Kalman filter removes the box jitter and gives a usable
 * relative-speed estimate without a radar.
 */
class LeadVehicleTracker(
    private val config: VisionConfig = VisionConfig(),
) {
    private class Kalman1D(distance: Double) {
        var d = distance
        var v = 0.0
        var p00 = 4.0
        var p01 = 0.0
        var p11 = 4.0

        fun predict(dt: Double) {
            d += v * dt
            val q = 0.8 * dt
            p00 += dt * (2.0 * p01 + dt * p11) + q
            p01 += dt * p11
            p11 += 1.5 * dt
        }

        fun update(z: Double, measurementVariance: Double) {
            val y = z - d
            val s = p00 + measurementVariance
            if (s <= 1e-6) return
            val k0 = p00 / s
            val k1 = p01 / s
            d += k0 * y
            v += k1 * y
            val newP00 = (1.0 - k0) * p00
            val newP01 = (1.0 - k0) * p01
            val newP11 = p11 - k1 * p01
            p00 = newP00
            p01 = newP01
            p11 = newP11
        }
    }

    private var filter: Kalman1D? = null
    private var lastTimestamp = 0L
    private var lastDetection: ObjectDetection? = null
    private var lastSeenTimestamp = 0L
    private var trackAge = 0
    private var lastConfidence = 0.0
    private var nextTrackId = 1L
    private var currentTrackId: Long? = null
    private var trackStartedMillis = 0L
    private var lastDistanceErrorMeters: Double? = null
    private var lastModelVersion: String? = null
    private var lastFallbackReason: String? = null
    private var lastSameLaneBasis: String? = null
    private var lastDetectorLabel: String? = null
    private var lastDetectorScore: Double? = null

    fun reset() {
        filter = null
        lastTimestamp = 0L
        lastDetection = null
        lastSeenTimestamp = 0L
        trackAge = 0
        lastConfidence = 0.0
        currentTrackId = null
        trackStartedMillis = 0L
        lastDistanceErrorMeters = null
        lastSameLaneBasis = null
        lastDetectorLabel = null
        lastDetectorScore = null
    }

    fun update(
        timestampMillis: Long,
        detections: List<ObjectDetection>,
        lane: LaneObservation?,
        speedMps: Double,
        imageWidth: Int,
        imageHeight: Int,
        modelVersion: String? = null,
        fallbackReason: String? = null,
    ): LeadVehicleObservation? {
        if (modelVersion != null) lastModelVersion = modelVersion
        lastFallbackReason = fallbackReason
        val focalPx = LeadVehicleGeometry.focalLengthPx(imageWidth, config.cameraHorizontalFovDegrees)
        val candidate = detections
            .asSequence()
            .filter { isVehicle(it) }
            .filter { it.confidence >= config.minLeadConfidence }
            .filter { it.width >= 8.0 && it.height >= 6.0 }
            .filter { it.bottom > imageHeight * config.horizonRatio + 4.0 }
            .mapNotNull { detection ->
                val estimate = LeadVehicleGeometry.estimateDistanceDetailed(detection, imageHeight, focalPx, config)
                    ?: return@mapNotNull null
                val d = estimate.distanceMeters
                if (d > config.maxPlausibleDistanceMeters) return@mapNotNull null
                val laneCentre = laneCentrePixels(lane, focalPx, imageWidth, d)
                val expectedWidthPx = config.assumedLaneWidthMeters * focalPx / d
                val lateralDistance = abs(detection.centreX - laneCentre)
                val overlap = (1.0 - lateralDistance / (expectedWidthPx * 0.62)).coerceIn(0.0, 1.0)
                val widthPlausibility = (
                    1.0 - abs(detection.width - 1.8 * focalPx / d) / (1.2 * focalPx / d)
                    ).coerceIn(0.0, 1.0)
                val score = overlap * 0.55 + estimate.agreement * 0.25 + widthPlausibility * 0.10 + detection.confidence * 0.10
                TrackCandidate(detection, d, estimate.agreement, estimate.uncertaintyMeters, overlap, score)
            }
            .filter { it.overlap > 0.12 }
            .maxByOrNull { it.score }

        val now = timestampMillis
        if (candidate == null) {
            val filter = this.filter ?: return null
            val staleSeconds = (now - lastSeenTimestamp) / 1000.0
            if (staleSeconds > 1.5) {
                reset()
                return null
            }
            val dt = ((now - lastTimestamp) / 1000.0).coerceIn(0.0, 0.5)
            lastTimestamp = now
            filter.predict(dt)
            if (filter.d !in 1.0..160.0) {
                reset()
                return null
            }
            lastConfidence *= 0.92
            val coastError = (lastDistanceErrorMeters ?: 2.0) + 1.5 * staleSeconds
            return observation(
                filter = filter,
                speedMps = speedMps,
                confidence = lastConfidence * 0.7,
                candidate = null,
                targetSwitched = false,
                distanceErrorMeters = coastError,
                sameLaneBasis = "卡尔曼短时外推 (断检 ${"%.2f".format(staleSeconds)}s)",
            )
        }

        val dt = if (lastTimestamp == 0L) 0.0 else ((now - lastTimestamp) / 1000.0).coerceIn(0.0, 0.5)
        val prevDet = lastDetection
        val prevFilter = filter
        val maxPlausibleDeltaD = max(5.5, dt * 18.0 + 3.5)
        val switched = prevFilter != null && prevDet != null && (
            abs(candidate.distance - prevFilter.d) > maxPlausibleDeltaD ||
                (prevDet.iou(candidate.detection) < 0.12 && abs(candidate.distance - prevFilter.d) > 3.5) ||
                abs(candidate.detection.centreX - prevDet.centreX) > imageWidth * 0.25
            )

        lastTimestamp = now
        lastSeenTimestamp = now
        lastDetection = candidate.detection
        lastDetectorLabel = candidate.detection.label
        lastDetectorScore = candidate.detection.confidence
        lastDistanceErrorMeters = candidate.uncertaintyMeters

        if (prevFilter == null || switched) {
            filter = Kalman1D(candidate.distance)
            trackAge = 1
            currentTrackId = nextTrackId++
            trackStartedMillis = now
        } else {
            prevFilter.predict(dt)
            val measurementVariance = (1.0 + candidate.distance * 0.10) / max(0.2, candidate.agreement)
            prevFilter.update(candidate.distance, measurementVariance)
            trackAge++
            if (currentTrackId == null) {
                currentTrackId = nextTrackId++
                trackStartedMillis = now
            }
        }
        val active = filter ?: return null
        val confidence = (
            candidate.detection.confidence * 0.55 +
                candidate.overlap * 0.20 +
                candidate.agreement * 0.15 +
                min(1.0, trackAge / 6.0) * 0.10
            ).coerceIn(0.05, 0.96)
        lastConfidence = confidence
        val laneRef = if (lane?.connected == true) "车道线中心参考 (${lane.source.labelZh})" else "画面中心轴先验"
        val basis = "$laneRef · 同道重合 ${(candidate.overlap * 100).toInt()}% · 连续 $trackAge 帧"
        lastSameLaneBasis = basis
        return observation(
            filter = active,
            speedMps = speedMps,
            confidence = confidence,
            candidate = candidate,
            targetSwitched = switched,
            distanceErrorMeters = candidate.uncertaintyMeters,
            sameLaneBasis = basis,
        )
    }

    private data class TrackCandidate(
        val detection: ObjectDetection,
        val distance: Double,
        val agreement: Double,
        val uncertaintyMeters: Double,
        val overlap: Double,
        val score: Double,
    )

    private fun observation(
        filter: Kalman1D,
        speedMps: Double,
        confidence: Double,
        candidate: TrackCandidate?,
        targetSwitched: Boolean,
        distanceErrorMeters: Double,
        sameLaneBasis: String,
    ): LeadVehicleObservation? {
        val distance = filter.d.takeIf { it.isFinite() && it > 0.5 } ?: return null
        val relativeSpeed = filter.v.takeIf { it.isFinite() }
        val thw = if (speedMps > 0.8) distance / speedMps else null
        val ttc = if (relativeSpeed != null && relativeSpeed < -0.15 && distance < 150) {
            (distance / -relativeSpeed).takeIf { it.isFinite() && it < 30 }
        } else {
            null
        }
        val validDuration = if (trackStartedMillis > 0L && lastTimestamp >= trackStartedMillis) {
            lastTimestamp - trackStartedMillis
        } else {
            0L
        }
        val calib = "单目先验 (机高 ${"%.2f".format(config.cameraHeightMeters)}m, 水平FOV ${"%.0f".format(config.cameraHorizontalFovDegrees)}°)"
        return LeadVehicleObservation(
            timestampMillis = lastTimestamp,
            distanceMeters = distance,
            relativeSpeedMps = relativeSpeed,
            timeHeadwaySeconds = thw,
            timeToCollisionSeconds = ttc,
            laneOverlap = candidate?.overlap ?: 0.5,
            confidence = confidence,
            trackId = currentTrackId,
            targetSwitched = targetSwitched,
            detectorLabel = candidate?.detection?.label ?: lastDetectorLabel,
            detectorScore = candidate?.detection?.confidence ?: lastDetectorScore,
            distanceErrorMeters = distanceErrorMeters,
            sameLaneBasis = sameLaneBasis,
            calibrationCondition = calib,
            validDurationMillis = validDuration,
            modelVersion = lastModelVersion,
            fallbackReason = lastFallbackReason,
        )
    }

    private fun laneCentrePixels(
        lane: LaneObservation?,
        focalPx: Double,
        imageWidth: Int,
        distanceMeters: Double,
    ): Double {
        val centreX = imageWidth / 2.0
        val offset = lane?.offsetMeters ?: return centreX
        // Straight-lane approximation: the lane centre is offset metres to the left of
        // the camera axis and projects at cx - offset * f / distance.
        return centreX - offset * focalPx / distanceMeters.coerceAtLeast(1.0)
    }

    private fun isVehicle(detection: ObjectDetection): Boolean {
        val label = detection.label.lowercase()
        return label in setOf("car", "van", "truck", "bus", "motorcycle", "vehicle")
    }
}
