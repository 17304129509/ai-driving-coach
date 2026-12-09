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
)

data class VisionSample(
    val timestampMillis: Long,
    val lane: LaneObservation?,
    val lead: LeadVehicleObservation?,
    val frameQuality: Double,
) {
    val hasAnySignal: Boolean get() = lane != null || lead != null

    companion object {
        fun unavailable(timestampMillis: Long) = VisionSample(
            timestampMillis = timestampMillis,
            lane = null,
            lead = null,
            frameQuality = 0.0,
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
