package com.yujian.core.domain.signal

import com.yujian.core.domain.model.AttitudeSample
import com.yujian.core.domain.model.AttitudeSource
import com.yujian.core.domain.model.ImuSample
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.Quaternion
import com.yujian.core.domain.model.Vec3
import com.yujian.core.domain.model.VehicleSample
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Turns raw device-frame IMU into the vehicle frame:
 *
 * 1. obtain a gravity-aligned attitude (sensor rotation vector, or Mahony fallback);
 * 2. rotate acceleration into the world frame and subtract gravity;
 * 3. learn the car's forward axis from GPS longitudinal acceleration;
 * 4. project the horizontal acceleration onto forward/right;
 * 5. fuse speed from GPS and integrated acceleration.
 *
 * The phone may be mounted in any orientation. Only the camera's view direction
 * is used as a weak prior before enough GPS observations are available.
 */
class VehicleProjector(
    private val mahony: MahonyAttitudeFilter = MahonyAttitudeFilter(),
    private val forwardEstimator: ForwardAxisEstimator = ForwardAxisEstimator(),
    private val speedEstimator: SpeedEstimator = SpeedEstimator(),
    private val sampleRateHz: Double = 50.0,
) {
    private var lastTimestampMillis: Long? = null
    private val verticalWindow = TimeWindow(maxAgeMillis = 600L)
    private var lastForward: Vec3 = Vec3(0.0, 1.0, 0.0)
    private var lastQuality = 0.0
    private var lastGpsAccel = 0.0
    private var lastGpsObservedTimestamp = 0L

    fun reset() {
        mahony.reset()
        forwardEstimator.reset()
        speedEstimator.reset()
        verticalWindow.clear()
        lastTimestampMillis = null
        lastForward = Vec3(0.0, 1.0, 0.0)
        lastQuality = 0.0
        lastGpsAccel = 0.0
        lastGpsObservedTimestamp = 0L
    }

    fun process(
        imu: ImuSample,
        attitude: AttitudeSample?,
        location: LocationSample?,
    ): VehicleSample {
        val timestamp = imu.timestampMillis
        val last = lastTimestampMillis
        val dt = if (last == null) {
            1.0 / sampleRateHz
        } else {
            ((timestamp - last) / 1000.0).coerceIn(0.002, 0.1)
        }
        lastTimestampMillis = timestamp

        val gyro = imu.gyro
        val accel = imu.accel
        val q: Quaternion = if (attitude != null) {
            attitude.quaternion
        } else {
            mahony.update(gyro, accel, dt)
        }
        val attitudeAbsolute = attitude?.source == AttitudeSource.ABSOLUTE

        // World-frame proper acceleration minus gravity.
        val worldAccel = q.rotate(accel) - Vec3(0.0, 0.0, MathUtils.GRAVITY)
        val horizontal = worldAccel.horizontal()
        val verticalAccel = worldAccel.z

        val gpsCourseValid = location?.isValid() == true && location.hasBearing && location.speedMps > 2.5

        // Weak prior: the rear camera looks through the windshield, i.e. device -Z.
        val cameraForward = q.rotate(Vec3(0.0, 0.0, -1.0)).horizontal().normalized()
        val gpsForward = if (location != null && gpsCourseValid) {
            val bearing = location.bearingDegrees * MathUtils.DEG_TO_RAD
            Vec3(sin(bearing), cos(bearing), 0.0)
        } else {
            null
        }

        // With an absolute attitude, ENU course is directly usable as a prior. With a
        // relative attitude, only the camera direction is in the same frame.
        val fallbackForward = if (attitudeAbsolute && gpsForward != null) gpsForward else cameraForward
        forwardEstimator.setFallback(fallbackForward)

        val previousGpsAccel = lastGpsAccel
        var gpsFresh = false
        if (location != null && location.timestampMillis != lastGpsObservedTimestamp) {
            lastGpsObservedTimestamp = location.timestampMillis
            gpsFresh = true
        }
        if (gpsFresh && abs(previousGpsAccel) > 0.35) {
            forwardEstimator.observe(horizontal, previousGpsAccel, weight = 1.0)
        }

        val estimatorConfidence = forwardEstimator.currentConfidence()
        val forward = when {
            estimatorConfidence > 0.28 -> forwardEstimator.currentForward()
            gpsForward != null && attitudeAbsolute -> gpsForward
            else -> fallbackForward
        }.let { candidate ->
            if (candidate.horizontalLength() < 1e-6) fallbackForward else candidate.horizontal().normalized()
        }
        lastForward = forward
        val right = Vec3(forward.y, -forward.x, 0.0)

        val longitudinal = horizontal.dot(forward)
        val lateral = horizontal.dot(right)
        val yawRate = q.rotate(gyro).z

        val fused = speedEstimator.update(timestamp, longitudinal, location)
        if (fused.gpsLongitudinalAccel != 0.0) {
            lastGpsAccel = fused.gpsLongitudinalAccel
        }

        verticalWindow.add(timestamp, verticalAccel)
        verticalWindow.trim(timestamp)
        val verticalRms = verticalWindow.acRms()

        val forwardConfidence = when {
            estimatorConfidence > 0.28 -> estimatorConfidence
            gpsForward != null && attitudeAbsolute -> 0.62
            else -> 0.18
        }
        lastQuality = forwardConfidence

        val stationary = fused.speedMps < 0.7 &&
            abs(longitudinal) < 0.25 &&
            verticalRms < 0.4

        return VehicleSample(
            timestampMillis = timestamp,
            longitudinalAccel = longitudinal,
            lateralAccel = lateral,
            verticalAccel = verticalAccel,
            yawRate = yawRate,
            speedMps = fused.speedMps,
            distanceMeters = fused.distanceMeters,
            forwardAxisConfidence = forwardConfidence,
            gpsCorroborated = fused.gpsCorroborated,
            attitudeAbsolute = attitudeAbsolute,
            verticalRms = verticalRms,
            isStationary = stationary,
        )
    }

    fun currentForwardAxis(): Vec3 = lastForward

    fun currentForwardConfidence(): Double = lastQuality

    fun currentSpeedMps(): Double = speedEstimator.currentSpeed()

    fun currentDistanceMeters(): Double = speedEstimator.currentDistance()
}
