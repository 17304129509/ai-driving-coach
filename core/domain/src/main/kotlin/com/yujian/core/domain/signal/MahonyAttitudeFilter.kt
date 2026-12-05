package com.yujian.core.domain.signal

import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.Quaternion
import com.yujian.core.domain.model.Vec3
import kotlin.math.abs

/**
 * Mahony complementary attitude filter (accel + gyro).
 *
 * The rotation vector sensor is preferred on Android. This filter is the fallback
 * for devices that do not expose one, and it is also used to make the analysis
 * core fully testable without Android sensor fusion.
 */
class MahonyAttitudeFilter(
    private val proportionalGain: Double = 1.8,
    private val integralGain: Double = 0.08,
) {
    private var q: Quaternion = Quaternion.IDENTITY
    private var integral = Vec3.ZERO
    private var initialized = false

    fun attitude(): Quaternion = q

    fun reset() {
        q = Quaternion.IDENTITY
        integral = Vec3.ZERO
        initialized = false
    }

    fun update(gyro: Vec3, accel: Vec3, dtSeconds: Double): Quaternion {
        if (dtSeconds <= 0.0 || dtSeconds > 0.5) return q
        if (!initialized) {
            val magnitude = accel.length()
            if (magnitude > 1.0 && magnitude < 30.0) {
                q = Quaternion.fromTo(accel.normalized(), Vec3.UP)
                initialized = true
            }
            return q
        }

        var omega = gyro
        val magnitude = accel.length()
        val gravityTrustworthy = magnitude in 0.75 * MathUtils.GRAVITY..1.25 * MathUtils.GRAVITY
        if (gravityTrustworthy) {
            val measuredUp = accel.normalized()
            val estimatedUp = q.conjugate().rotate(Vec3.UP)
            val error = measuredUp.cross(estimatedUp)
            integral = integral + error * (integralGain * dtSeconds)
            // Keep the integral bounded; a long hard brake should not bias the horizon forever.
            val integralLength = integral.length()
            if (integralLength > 0.35) integral = integral * (0.35 / integralLength)
            omega = omega + error * proportionalGain + integral
        }

        // qdot = 0.5 * q * omega_body
        val delta = q * Quaternion(0.0, omega.x, omega.y, omega.z)
        q = Quaternion(
            q.w + 0.5 * delta.w * dtSeconds,
            q.x + 0.5 * delta.x * dtSeconds,
            q.y + 0.5 * delta.y * dtSeconds,
            q.z + 0.5 * delta.z * dtSeconds,
        ).normalized()
        return q
    }

    fun yawDriftPerSecond(): Double {
        val euler = q.toYawPitchRoll()
        return abs(euler[0])
    }
}
