package com.yujian.core.domain.model

/**
 * A single-channel luminance frame. Vision code deliberately avoids Android Bitmap
 * so it can be replayed and tested on the JVM with synthetic road images.
 */
class LumaImage(
    val width: Int,
    val height: Int,
    val data: ByteArray,
) {
    init {
        require(width > 0 && height > 0) { "invalid image size" }
        require(data.size >= width * height) { "luma buffer too small" }
    }

    fun at(x: Int, y: Int): Int {
        if (x !in 0 until width || y !in 0 until height) return 0
        return data[y * width + x].toInt() and 0xFF
    }
}

enum class LaneDetectionSource(val labelZh: String) {
    LITERT_UFLD("LiteRT 车道线模型"),
    GEOMETRIC("几何边缘回退"),
    UNKNOWN("车道不可判断"),
}

enum class VisionModelState(val labelZh: String) {
    UNINITIALIZED("未初始化"),
    PREPARING("模型准备中"),
    READY("运行正常"),
    FALLBACK("已回退"),
    UNAVAILABLE("模型不可用"),
}

data class LaneObservation(
    val timestampMillis: Long,
    val connected: Boolean,
    /** Metres the ego vehicle centre is to the right of the lane centre. */
    val offsetMeters: Double?,
    val laneWidthMeters: Double?,
    val headingErrorRad: Double?,
    val curvaturePerMeter: Double?,
    val confidence: Double,
    val leftConfidence: Double = confidence,
    val rightConfidence: Double = confidence,
    val source: LaneDetectionSource = LaneDetectionSource.GEOMETRIC,
    val modelVersion: String = "lane-geom-1.0",
    val fallbackReason: String? = null,
    val leftBoundaryNorm: List<Pair<Double, Double>> = emptyList(),
    val rightBoundaryNorm: List<Pair<Double, Double>> = emptyList(),
) {
    companion object {
        val UNAVAILABLE = LaneObservation(
            timestampMillis = 0L,
            connected = false,
            offsetMeters = null,
            laneWidthMeters = null,
            headingErrorRad = null,
            curvaturePerMeter = null,
            confidence = 0.0,
            source = LaneDetectionSource.UNKNOWN,
            modelVersion = "lane-geom-1.0",
        )
    }
}

data class LeadVehicleObservation(
    val timestampMillis: Long,
    /** Bumper-to-bumper estimated gap, metres. */
    val distanceMeters: Double?,
    val relativeSpeedMps: Double?,
    val timeHeadwaySeconds: Double?,
    val timeToCollisionSeconds: Double?,
    val laneOverlap: Double,
    val confidence: Double,
    val gapQuality: com.yujian.core.domain.replay.LiveGapQuality? = null,
    val trackId: Long? = null,
    val targetSwitched: Boolean = false,
    val detectorLabel: String? = null,
    /** Raw object-detector box confidence, kept separate from range error and fused confidence. */
    val detectorScore: Double? = null,
    /** Estimated monocular distance uncertainty in metres. */
    val distanceErrorMeters: Double? = null,
    val sameLaneBasis: String? = null,
    val calibrationCondition: String? = null,
    val validDurationMillis: Long = 0L,
    val modelVersion: String? = null,
    val fallbackReason: String? = null,
)

data class VisionSample(
    val timestampMillis: Long,
    val lane: LaneObservation?,
    val lead: LeadVehicleObservation?,
    val frameQuality: Double,
    val detectorModelVersion: String? = null,
    val laneModelVersion: String? = null,
    val detectorState: VisionModelState = VisionModelState.READY,
    val fallbackReason: String? = null,
    val inferenceLatencyMs: Double? = null,
) {
    val hasAnySignal: Boolean get() = lane != null || lead != null

    companion object {
        fun unavailable(
            timestampMillis: Long,
            fallbackReason: String? = null,
            detectorState: VisionModelState = VisionModelState.UNAVAILABLE,
        ) = VisionSample(
            timestampMillis = timestampMillis,
            lane = null,
            lead = null,
            frameQuality = 0.0,
            detectorState = detectorState,
            fallbackReason = fallbackReason,
        )
    }
}

data class VisionSummary(
    val laneFrameRatio: Double,
    val leadFrameRatio: Double,
    val medianTimeHeadwaySeconds: Double?,
    val p10TimeHeadwaySeconds: Double?,
    val minTimeHeadwaySeconds: Double?,
    val secondsBelowOneSecond: Double,
    val secondsBelowSevenTenths: Double,
    val maxLaneOffsetMeters: Double?,
    val meanLaneConfidence: Double,
    val framesAnalyzed: Int,
) {
    companion object {
        val EMPTY = VisionSummary(
            laneFrameRatio = 0.0,
            leadFrameRatio = 0.0,
            medianTimeHeadwaySeconds = null,
            p10TimeHeadwaySeconds = null,
            minTimeHeadwaySeconds = null,
            secondsBelowOneSecond = 0.0,
            secondsBelowSevenTenths = 0.0,
            maxLaneOffsetMeters = null,
            meanLaneConfidence = 0.0,
            framesAnalyzed = 0,
        )
    }
}
