package com.yujian.core.domain.signal

import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.Vec3
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Learns which horizontal direction in the (gravity-aligned) world frame is the
 * car's forward axis.
 *
 * For every sample where GPS gives a reliable longitudinal acceleration we solve
 * the least-squares problem  a_horizontal ≈ forward * a_gps_long  over a forgetting
 * window. This makes the detector independent of how the phone is mounted: portrait,
 * landscape, tilted on a vent or lying flat on the dashboard.
 */
class ForwardAxisEstimator(
    private val forgetting: Double = 0.9995,
    private val minObservations: Int = 12,
    private val ridge: Double = 0.02,
) {
    private var sxx = 0.0
    private var sxy = 0.0
    private var syy = 0.0
    private var bx = 0.0
    private var by = 0.0
    private var sumY2 = 0.0
    private var observations = 0

    private var forward = Vec3(0.0, 1.0, 0.0)
    private var confidence = 0.0
    private var lastGpsAccel = 0.0
    private var signAgreement = 0.0
    private var signSamples = 0

    fun currentForward(): Vec3 = forward

    fun currentConfidence(): Double = confidence

    fun setFallback(candidate: Vec3) {
        if (candidate.horizontalLength() < 1e-6) return
        if (observations < minObservations) {
            forward = candidate.horizontal().normalized()
        }
    }

    fun observe(accelHorizontal: Vec3, gpsLongitudinalAccel: Double, weight: Double = 1.0) {
        val ax = accelHorizontal.x
        val ay = accelHorizontal.y
        val accelMagnitude = sqrt(ax * ax + ay * ay)
        if (accelMagnitude < 0.35 || abs(gpsLongitudinalAccel) < 0.35) {
            decay()
            return
        }

        val w = weight.coerceIn(0.05, 4.0)
        sxx = sxx * forgetting + w * ax * ax
        sxy = sxy * forgetting + w * ax * ay
        syy = syy * forgetting + w * ay * ay
        bx = bx * forgetting + w * ax * gpsLongitudinalAccel
        by = by * forgetting + w * ay * gpsLongitudinalAccel
        sumY2 = sumY2 * forgetting + w * gpsLongitudinalAccel * gpsLongitudinalAccel
        observations++

        if (sign(accelHorizontal.dot(forward)) == sign(gpsLongitudinalAccel)) {
            signAgreement++
        }
        signSamples++

        solve(accelMagnitude)
    }

    private fun decay() {
        sxx *= forgetting
        sxy *= forgetting
        syy *= forgetting
        bx *= forgetting
        by *= forgetting
        sumY2 *= forgetting
        signAgreement *= forgetting
        signSamples = (signSamples * forgetting).toInt()
    }

    private fun solve(accelMagnitude: Double) {
        val trace = sxx + syy
        if (trace < 1e-6) return
        val lambda = ridge * trace + 1e-9
        val a = sxx + lambda
        val b = sxy
        val d = syy + lambda
        val det = a * d - b * b
        if (abs(det) < 1e-9) return

        val fx = (d * bx - b * by) / det
        val fy = (a * by - b * bx) / det
        val length = sqrt(fx * fx + fy * fy)
        if (length < 1e-6) return

        forward = Vec3(fx / length, fy / length, 0.0)

        val explained = forward.x * bx + forward.y * by
        val r2 = if (sumY2 > 1e-9) (explained / sumY2).coerceIn(0.0, 1.0) else 0.0
        val sampleConfidence = (observations.toDouble() / (minObservations * 2.0)).coerceIn(0.0, 1.0)
        val agreement = if (signSamples > 0) signAgreement / signSamples else 0.5
        confidence = (
            sqrt(r2) * 0.55 +
                sampleConfidence * 0.25 +
                agreement.coerceIn(0.0, 1.0) * 0.20
            ).coerceIn(0.0, 0.98)

        // A weak regression still gives a direction; never let confidence collapse to zero
        // while a usable unit vector exists.
        if (accelMagnitude > 0.5 && confidence < 0.05) confidence = 0.05
    }

    fun reset() {
        sxx = 0.0
        sxy = 0.0
        syy = 0.0
        bx = 0.0
        by = 0.0
        sumY2 = 0.0
        observations = 0
        confidence = 0.0
        signAgreement = 0.0
        signSamples = 0
    }

    private fun sign(value: Double): Int = when {
        value > 0.05 -> 1
        value < -0.05 -> -1
        else -> 0
    }
}
