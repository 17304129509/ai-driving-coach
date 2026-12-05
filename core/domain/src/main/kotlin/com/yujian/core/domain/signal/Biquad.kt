package com.yujian.core.domain.signal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Second-order IIR section (RBJ cookbook). One instance per signal channel.
 * Used to separate gravity, smooth accelerations and estimate road roughness.
 */
class Biquad private constructor(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
) {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun process(input: Double): Double {
        val output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = input
        y2 = y1
        y1 = output
        return output
    }

    fun reset() {
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
    }

    companion object {
        private const val DEFAULT_Q = 0.7071067811865476

        fun lowPass(sampleRateHz: Double, cutoffHz: Double, q: Double = DEFAULT_Q): Biquad {
            val (w0, alpha, cosW) = coefficients(sampleRateHz, cutoffHz, q)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = (1.0 - cosW) / 2.0 / a0,
                b1 = (1.0 - cosW) / a0,
                b2 = (1.0 - cosW) / 2.0 / a0,
                a1 = -2.0 * cosW / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }

        fun highPass(sampleRateHz: Double, cutoffHz: Double, q: Double = DEFAULT_Q): Biquad {
            val (w0, alpha, cosW) = coefficients(sampleRateHz, cutoffHz, q)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = (1.0 + cosW) / 2.0 / a0,
                b1 = -(1.0 + cosW) / a0,
                b2 = (1.0 + cosW) / 2.0 / a0,
                a1 = -2.0 * cosW / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }

        fun bandPass(sampleRateHz: Double, centreHz: Double, q: Double): Biquad {
            val (w0, alpha, cosW) = coefficients(sampleRateHz, centreHz, q)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = alpha / a0,
                b1 = 0.0,
                b2 = -alpha / a0,
                a1 = -2.0 * cosW / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }

        private fun coefficients(
            sampleRateHz: Double,
            frequencyHz: Double,
            q: Double,
        ): Triple<Double, Double, Double> {
            require(sampleRateHz > 0.0) { "sample rate must be positive" }
            val safeFrequency = frequencyHz.coerceIn(0.01, sampleRateHz * 0.49)
            val w0 = 2.0 * PI * safeFrequency / sampleRateHz
            val alpha = sin(w0) / (2.0 * q)
            return Triple(w0, alpha, cos(w0))
        }
    }
}

/** A fixed-duration time window that keeps memory bounded on long drives. */
class TimeWindow(private val maxAgeMillis: Long) {
    private val timestamps = ArrayDeque<Long>()
    private val values = ArrayDeque<Double>()

    fun add(timestampMillis: Long, value: Double) {
        timestamps.addLast(timestampMillis)
        values.addLast(value)
        trim(timestampMillis)
    }

    fun trim(nowMillis: Long) {
        while (timestamps.isNotEmpty() && nowMillis - timestamps.first() > maxAgeMillis) {
            timestamps.removeFirst()
            values.removeFirst()
        }
    }

    fun values(): List<Double> = values.toList()

    fun size(): Int = values.size

    fun mean(): Double = if (values.isEmpty()) 0.0 else values.sum() / values.size

    fun rms(): Double {
        if (values.isEmpty()) return 0.0
        var sum = 0.0
        values.forEach { sum += it * it }
        return sqrt(sum / values.size)
    }

    /** RMS after removing the window mean; isolates vibration from sustained acceleration. */
    fun acRms(): Double {
        if (values.size < 2) return 0.0
        val m = mean()
        var sum = 0.0
        values.forEach { val d = it - m; sum += d * d }
        return sqrt(sum / values.size)
    }

    fun maxAbs(): Double = values.maxOfOrNull { kotlin.math.abs(it) } ?: 0.0

    fun clear() {
        timestamps.clear()
        values.clear()
    }
}
