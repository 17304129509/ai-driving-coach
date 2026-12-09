package com.yujian.core.domain.replay

data class ReplayEvidence(
    val frame: Int,
    val model: String,
    val source: String,
    val rule: String,
    val evidenceSource: String,
    val previewJpeg: String,
    val suspected: Boolean,
    val depthMeters: Double? = null,
    val trackId: Long? = null,
    val laneId: Long? = null,
)

/** These values must come from the calibrated device and synchronized sensor samples. */
data class LiveGapQuality(
    val sameLaneConfirmed: Boolean,
    val speedMps: Double,
    val speedErrorMps: Double,
    val distanceErrorMeters: Double,
    val timeOffsetMs: Long,
)
