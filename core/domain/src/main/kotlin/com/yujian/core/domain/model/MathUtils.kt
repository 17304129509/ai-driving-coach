package com.yujian.core.domain.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Small, dependency-free vector used by the signal and geometry code. */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(other: Vec3) = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3) = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scale: Double) = Vec3(x * scale, y * scale, z * scale)
    operator fun div(scale: Double) = Vec3(x / scale, y / scale, z / scale)

    fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    fun cross(other: Vec3): Vec3 = Vec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x,
    )

    fun length(): Double = sqrt(x * x + y * y + z * z)

    fun normalized(): Vec3 {
        val len = length()
        return if (len < 1e-9) ZERO else this / len
    }

    fun horizontal(): Vec3 = Vec3(x, y, 0.0)

    fun horizontalLength(): Double = sqrt(x * x + y * y)

    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val UP = Vec3(0.0, 0.0, 1.0)
    }
}

/** Unit quaternion; rotation from sensor/device frame to world frame. */
data class Quaternion(val w: Double, val x: Double, val y: Double, val z: Double) {

    fun normalized(): Quaternion {
        val n = sqrt(w * w + x * x + y * y + z * z)
        return if (n < 1e-9) IDENTITY else Quaternion(w / n, x / n, y / n, z / n)
    }

    fun conjugate(): Quaternion = Quaternion(w, -x, -y, -z)

    /**
     * Hamilton product. The result is not re-normalised: [rotate] deliberately uses a
     * pure quaternion for the vector, and normalising would erase its magnitude.
     */
    operator fun times(other: Quaternion): Quaternion = Quaternion(
        w * other.w - x * other.x - y * other.y - z * other.z,
        w * other.x + x * other.w + y * other.z - z * other.y,
        w * other.y - x * other.z + y * other.w + z * other.x,
        w * other.z + x * other.y - y * other.x + z * other.w,
    )

    fun rotate(vector: Vec3): Vec3 {
        val qv = Quaternion(0.0, vector.x, vector.y, vector.z)
        val result = this * qv * conjugate()
        return Vec3(result.x, result.y, result.z)
    }

    fun inverseRotate(vector: Vec3): Vec3 = conjugate().rotate(vector)

    fun toYawPitchRoll(): DoubleArray {
        val sinPitch = (2.0 * (w * y - z * x)).coerceIn(-1.0, 1.0)
        val pitch = kotlin.math.asin(sinPitch)
        val roll = atan2(2.0 * (w * x + y * z), 1.0 - 2.0 * (x * x + y * y))
        val yaw = atan2(2.0 * (w * z + x * y), 1.0 - 2.0 * (y * y + z * z))
        return doubleArrayOf(yaw, pitch, roll)
    }

    companion object {
        val IDENTITY = Quaternion(1.0, 0.0, 0.0, 0.0)

        fun fromAxisAngle(axis: Vec3, angleRad: Double): Quaternion {
            val half = angleRad / 2.0
            val s = kotlin.math.sin(half)
            return Quaternion(kotlin.math.cos(half), axis.x * s, axis.y * s, axis.z * s).normalized()
        }

        /** Shortest-arc rotation that maps [from] onto [to]. */
        fun fromTo(from: Vec3, to: Vec3): Quaternion {
            val a = from.normalized()
            val b = to.normalized()
            val dot = a.dot(b).coerceIn(-1.0, 1.0)
            if (dot > 0.999999) return IDENTITY
            if (dot < -0.999999) {
                val axis = a.cross(Vec3.UP)
                val fallbackAxis = if (axis.length() > 1e-6) axis.normalized() else Vec3(1.0, 0.0, 0.0)
                return fromAxisAngle(fallbackAxis, PI)
            }
            val axis = a.cross(b)
            val angle = kotlin.math.acos(dot)
            return fromAxisAngle(axis, angle)
        }

        /**
         * Builds the rotation that maps the device basis to the given target axes.
         * [xAxis], [yAxis] and [zAxis] are the images of device X/Y/Z expressed in
         * the target frame, e.g. the vehicle frame.
         */
        fun fromBasis(xAxis: Vec3, yAxis: Vec3, zAxis: Vec3): Quaternion {
            val m00 = xAxis.x
            val m01 = yAxis.x
            val m02 = zAxis.x
            val m10 = xAxis.y
            val m11 = yAxis.y
            val m12 = zAxis.y
            val m20 = xAxis.z
            val m21 = yAxis.z
            val m22 = zAxis.z
            val trace = m00 + m11 + m22
            val q = if (trace > 0.0) {
                val s = kotlin.math.sqrt(trace + 1.0) * 2.0
                Quaternion(0.25 * s, (m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s)
            } else if (m00 > m11 && m00 > m22) {
                val s = kotlin.math.sqrt(1.0 + m00 - m11 - m22) * 2.0
                Quaternion((m21 - m12) / s, 0.25 * s, (m01 + m10) / s, (m02 + m20) / s)
            } else if (m11 > m22) {
                val s = kotlin.math.sqrt(1.0 + m11 - m00 - m22) * 2.0
                Quaternion((m02 - m20) / s, (m01 + m10) / s, 0.25 * s, (m12 + m21) / s)
            } else {
                val s = kotlin.math.sqrt(1.0 + m22 - m00 - m11) * 2.0
                Quaternion((m10 - m01) / s, (m02 + m20) / s, (m12 + m21) / s, 0.25 * s)
            }
            return q.normalized()
        }

        /** Rotation from vehicle frame (x forward, y left, z up) to ENU (x east, y north, z up). */
        fun fromHeadingRad(headingRad: Double): Quaternion {
            // Heading is clockwise from north. Rotate about world up by -heading + 90 degrees
            // so vehicle +x maps to east/north correctly.
            val yaw = PI / 2.0 - headingRad
            return fromAxisAngle(Vec3.UP, yaw)
        }
    }
}

object MathUtils {
    const val GRAVITY = 9.80665
    const val DEG_TO_RAD = PI / 180.0
    const val RAD_TO_DEG = 180.0 / PI

    fun clamp(value: Double, minValue: Double, maxValue: Double): Double =
        max(minValue, min(maxValue, value))

    fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t

    fun safeDiv(numerator: Double, denominator: Double, fallback: Double = 0.0): Double =
        if (abs(denominator) < 1e-9) fallback else numerator / denominator

    fun sigmoid(x: Double): Double = 1.0 / (1.0 + exp(-x))

    /** Wraps an angle in radians to (-PI, PI]. */
    fun wrapRadians(angle: Double): Double {
        var a = angle
        while (a > PI) a -= 2.0 * PI
        while (a <= -PI) a += 2.0 * PI
        return a
    }

    /** Wraps an angle in degrees to (-180, 180]. */
    fun wrapDegrees(angle: Double): Double {
        var a = angle
        while (a > 180.0) a -= 360.0
        while (a <= -180.0) a += 360.0
        return a
    }

    fun circularMeanDegrees(angles: List<Double>): Double {
        if (angles.isEmpty()) return 0.0
        var sumSin = 0.0
        var sumCos = 0.0
        angles.forEach {
            val rad = it * DEG_TO_RAD
            sumSin += kotlin.math.sin(rad)
            sumCos += kotlin.math.cos(rad)
        }
        return atan2(sumSin, sumCos) * RAD_TO_DEG
    }

    fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val sorted = values.clone()
        sorted.sort()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }

    fun median(values: List<Double>): Double = median(values.toDoubleArray())

    /** Percentile in [0,1], linear interpolation between order statistics. */
    fun percentile(values: DoubleArray, percentile: Double): Double {
        if (values.isEmpty()) return Double.NaN
        val p = clamp(percentile, 0.0, 1.0)
        val sorted = values.clone()
        sorted.sort()
        if (sorted.size == 1) return sorted[0]
        val rank = p * (sorted.size - 1)
        val low = kotlin.math.floor(rank).toInt()
        val high = kotlin.math.ceil(rank).toInt()
        val weight = rank - low
        return sorted[low] * (1.0 - weight) + sorted[high] * weight
    }

    fun mad(values: DoubleArray, center: Double = median(values)): Double {
        if (values.isEmpty()) return Double.NaN
        val deviations = DoubleArray(values.size) { abs(values[it] - center) }
        return median(deviations) * 1.4826
    }

    fun rms(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        var sum = 0.0
        values.forEach { sum += it * it }
        return sqrt(sum / values.size)
    }

    fun mean(values: List<Double>): Double =
        if (values.isEmpty()) Double.NaN else values.sum() / values.size

    fun variance(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val m = mean(values)
        return values.sumOf { (it - m) * (it - m) } / (values.size - 1)
    }

    /** Wilson score interval lower bound, useful for small-sample success rates. */
    fun wilsonLowerBound(successes: Int, trials: Int, z: Double = 1.0): Double {
        if (trials <= 0) return 0.0
        val p = successes.toDouble() / trials
        val denominator = 1.0 + z * z / trials
        val centre = p + z * z / (2.0 * trials)
        val margin = z * sqrt((p * (1.0 - p) + z * z / (4.0 * trials)) / trials)
        return clamp((centre - margin) / denominator, 0.0, 1.0)
    }

    /** Least-squares slope for evenly spaced samples. */
    fun slope(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val n = values.size
        val meanX = (n - 1) / 2.0
        val meanY = mean(values)
        var numerator = 0.0
        var denominator = 0.0
        values.forEachIndexed { index, y ->
            val dx = index - meanX
            numerator += dx * (y - meanY)
            denominator += dx * dx
        }
        return if (denominator < 1e-9) 0.0 else numerator / denominator
    }

    fun formatDistanceMeters(meters: Double): String = when {
        meters < 1000 -> "${meters.toInt()} 米"
        else -> String.format(java.util.Locale.CHINA, "%.1f 公里", meters / 1000.0)
    }

    fun formatDuration(seconds: Double): String {
        val total = seconds.toInt().coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        return if (h > 0) "${h} 小时 ${m} 分" else "${m} 分钟"
    }
}
