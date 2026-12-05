package com.yujian.core.domain.signal

import com.yujian.core.domain.model.AttitudeSample
import com.yujian.core.domain.model.AttitudeSource
import com.yujian.core.domain.model.ImuSample
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.Quaternion
import com.yujian.core.domain.model.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class SignalProcessingTest {

    @Test
    fun lowPass_passesDcAndAttenuatesHighFrequency() {
        val filter = Biquad.lowPass(sampleRateHz = 50.0, cutoffHz = 2.0)
        var dc = 0.0
        repeat(500) { dc = filter.process(1.0) }
        assertEquals(1.0, dc, 1e-2)

        filter.reset()
        var peak = 0.0
        repeat(500) { index ->
            val value = filter.process(sin(2.0 * Math.PI * 20.0 * index / 50.0))
            if (index > 100) peak = maxOf(peak, abs(value))
        }
        assertTrue("20 Hz should be strongly attenuated, peak=$peak", peak < 0.08)
    }

    @Test
    fun mahony_convergesToGravityDirection() {
        val filter = MahonyAttitudeFilter()
        // Phone portrait on a vent mount, tilted back 20 degrees.
        val qTrue = Quaternion.fromBasis(
            xAxis = Vec3(0.0, -1.0, 0.0),
            yAxis = Vec3(0.0, 0.0, 1.0),
            zAxis = Vec3(-1.0, 0.0, 0.0),
        ) * Quaternion.fromAxisAngle(Vec3(1.0, 0.0, 0.0), Math.toRadians(20.0))
        val gravityDevice = qTrue.conjugate().rotate(Vec3(0.0, 0.0, MathUtils.GRAVITY))

        repeat(1000) {
            filter.update(Vec3.ZERO, gravityDevice, 0.02)
        }
        val worldAccel = filter.attitude().rotate(gravityDevice)
        assertEquals(0.0, worldAccel.x, 0.15)
        assertEquals(0.0, worldAccel.y, 0.15)
        assertEquals(MathUtils.GRAVITY, worldAccel.z, 0.2)
    }

    @Test
    fun forwardAxisEstimator_recoversMountRotation() {
        val estimator = ForwardAxisEstimator()
        val trueForward = Vec3(0.5, 0.866, 0.0)
        val right = Vec3(trueForward.y, -trueForward.x, 0.0)
        var seed = 7L
        repeat(600) { index ->
            fun noise(): Double {
                seed = seed * 6364136223846793005L + 1442695040888963407L
                return ((seed ushr 33) / 2147483648.0 - 0.5) * 0.5
            }
            val gpsLong = 1.2 * sin(index / 25.0)
            if (abs(gpsLong) < 0.35) return@repeat
            val accel = trueForward * gpsLong + right * noise()
            estimator.observe(accel, gpsLong)
        }
        val estimate = estimator.currentForward()
        val cosine = estimate.dot(trueForward)
        assertTrue("estimated forward is wrong: $estimate", cosine > 0.97)
        assertTrue(estimator.currentConfidence() > 0.5)
    }

    @Test
    fun speedEstimator_tracksGpsAndIntegratesBetweenFixes() {
        val estimator = SpeedEstimator()
        var distance = 0.0
        var t = 0L
        var speed = 0.0
        repeat(50 * 60) { index ->
            t += 20L
            val accel = if (index < 300) 1.0 else 0.0
            speed = (speed + accel * 0.02).coerceAtLeast(0.0)
            val location = if (index % 50 == 0) {
                LocationSample(
                    timestampMillis = t,
                    latitude = 31.0,
                    longitude = 121.0,
                    speedMps = speed,
                    bearingDegrees = 90.0,
                    accuracyMeters = 4.0,
                    hasSpeed = true,
                    hasBearing = true,
                )
            } else {
                null
            }
            val fused = estimator.update(t, accel, location)
            distance = fused.distanceMeters
        }
        assertTrue("distance should be positive, was $distance", distance > 20.0)
        assertTrue("speed should be near 6 m/s, was ${estimator.currentSpeed()}", abs(estimator.currentSpeed() - 6.0) < 0.5)
    }

    @Test
    fun vehicleProjector_recoversLongitudinalAcceleration() {
        val projector = VehicleProjector(sampleRateHz = 50.0)
        val heading = Math.toRadians(35.0)
        val qVehicleToWorld = Quaternion.fromHeadingRad(heading)
        // Portrait mount: device X points right, Y up, -Z forward.
        val qDeviceToVehicle = Quaternion.fromBasis(
            xAxis = Vec3(0.0, -1.0, 0.0),
            yAxis = Vec3(0.0, 0.0, 1.0),
            zAxis = Vec3(-1.0, 0.0, 0.0),
        )
        val qDeviceToWorld = qVehicleToWorld * qDeviceToVehicle

        var t = 1_000_000L
        var speed = 10.0
        repeat(400) { index ->
            t += 20L
            val aLong = if (index in 100..149) -3.0 else 0.0
            speed = (speed + aLong * 0.02).coerceAtLeast(0.0)
            val vehicleAccel = Vec3(aLong, 0.0, MathUtils.GRAVITY)
            val accelDevice = qDeviceToVehicle.conjugate().rotate(vehicleAccel)
            val imu = ImuSample(
                timestampMillis = t,
                accelX = accelDevice.x.toFloat(),
                accelY = accelDevice.y.toFloat(),
                accelZ = accelDevice.z.toFloat(),
                gyroX = 0f,
                gyroY = 0f,
                gyroZ = 0f,
            )
            val attitude = AttitudeSample(
                timestampMillis = t,
                qw = qDeviceToWorld.w.toFloat(),
                qx = qDeviceToWorld.x.toFloat(),
                qy = qDeviceToWorld.y.toFloat(),
                qz = qDeviceToWorld.z.toFloat(),
                source = AttitudeSource.ABSOLUTE,
            )
            val location = LocationSample(
                timestampMillis = t,
                latitude = 31.0,
                longitude = 121.0,
                speedMps = speed,
                bearingDegrees = 35.0,
                accuracyMeters = 3.0,
            )
            val sample = projector.process(imu, attitude, location)
            if (index in 110..145) {
                assertTrue("aLong=${sample.longitudinalAccel} at $index", sample.longitudinalAccel < -2.0)
            }
            if (index in 110..145) {
                assertTrue("lateral should stay small: ${sample.lateralAccel}", abs(sample.lateralAccel) < 1.0)
            }
        }
    }
}
