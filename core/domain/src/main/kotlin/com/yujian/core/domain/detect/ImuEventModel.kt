package com.yujian.core.domain.detect

import com.yujian.core.domain.model.VehicleSample

/**
 * Optional IMU event classifier (M17). The threshold detector in [EventDetector] stays
 * the source of truth while the model is missing, loading, uncertain or slow: the model
 * may only ADD a vote, it can never remove a threshold event.
 */
interface ImuEventModel {
    /**
     * Feed one vehicle-frame sample. Returns a vote only when a full window has been
     * evaluated; null while warming up, below confidence, or on any failure.
     */
    fun onSample(sample: VehicleSample): ImuModelVote?

    fun reset()
}

enum class ImuModelClass {
    NORMAL,
    HARSH_BRAKE,
    LATERAL,
    HARSH_CORNER,
    HARSH_ACCEL,
}

data class ImuModelVote(
    val className: ImuModelClass,
    val confidence: Double,
    val timestampMillis: Long,
    val windowStartMillis: Long,
    val windowEndMillis: Long,
    val modelVersion: String,
)
