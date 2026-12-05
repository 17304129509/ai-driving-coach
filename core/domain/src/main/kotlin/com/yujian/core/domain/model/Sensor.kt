package com.yujian.core.domain.model

/** One accelerometer + gyroscope sample, in the Android device frame. */
data class ImuSample(
    val timestampMillis: Long,
    /** m/s^2, includes gravity. */
    val accelX: Float,
    val accelY: Float,
    val accelZ: Float,
    /** rad/s. */
    val gyroX: Float,
    val gyroY: Float,
    val gyroZ: Float,
) {
    val accel: Vec3 get() = Vec3(accelX.toDouble(), accelY.toDouble(), accelZ.toDouble())
    val gyro: Vec3 get() = Vec3(gyroX.toDouble(), gyroY.toDouble(), gyroZ.toDouble())
}

enum class AttitudeSource {
    /** Absolute orientation fused with magnetometer (Android TYPE_ROTATION_VECTOR). */
    ABSOLUTE,

    /** Relative orientation from gyro/accel (Android TYPE_GAME_ROTATION_VECTOR). */
    RELATIVE,

    /** Estimated inside the analysis core with a Mahony complementary filter. */
    ESTIMATED,
}

data class AttitudeSample(
    val timestampMillis: Long,
    val qw: Float,
    val qx: Float,
    val qy: Float,
    val qz: Float,
    val source: AttitudeSource = AttitudeSource.ABSOLUTE,
) {
    val quaternion: Quaternion
        get() = Quaternion(qw.toDouble(), qx.toDouble(), qy.toDouble(), qz.toDouble()).normalized()
}

enum class LocationProvider {
    GPS,
    NETWORK,
    FUSED,
    BAIDU,
    SIMULATED,
    UNKNOWN,
}

data class LocationSample(
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMps: Double,
    val bearingDegrees: Double,
    val accuracyMeters: Double,
    val altitudeMeters: Double = 0.0,
    val hasSpeed: Boolean = true,
    val hasBearing: Boolean = true,
    val provider: LocationProvider = LocationProvider.GPS,
) {
    fun isValid(): Boolean =
        latitude in -90.0..90.0 &&
            longitude in -180.0..180.0 &&
            accuracyMeters.isFinite() &&
            accuracyMeters < 200.0
}

data class SensorAvailability(
    val accelerometer: Boolean = false,
    val gyroscope: Boolean = false,
    val rotationVector: Boolean = false,
    val gps: Boolean = false,
    val camera: Boolean = false,
) {
    fun summary(): String = buildString {
        append(if (accelerometer && gyroscope) "IMU" else "IMU 不完整")
        append(" · ")
        append(if (gps) "定位" else "无定位")
        append(" · ")
        append(if (camera) "后摄" else "无后摄")
    }
}
