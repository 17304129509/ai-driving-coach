package com.yujian.core.domain.model

/**
 * A gravity-compensated sample in the vehicle frame.
 *
 * Longitudinal is positive when accelerating forward, lateral positive to the right,
 * vertical positive when accelerating upward. Speed is fused from GPS and IMU.
 */
data class VehicleSample(
    val timestampMillis: Long,
    val longitudinalAccel: Double,
    val lateralAccel: Double,
    val verticalAccel: Double,
    val yawRate: Double,
    val speedMps: Double,
    val distanceMeters: Double,
    val forwardAxisConfidence: Double,
    val gpsCorroborated: Boolean,
    val attitudeAbsolute: Boolean,
    val verticalRms: Double,
    val isStationary: Boolean,
) {
    val headingChangeRate: Double get() = yawRate
}

data class VehicleFrameQuality(
    val forwardAxisConfidence: Double,
    val attitudeAbsolute: Boolean,
    val gpsCorroborated: Boolean,
)
