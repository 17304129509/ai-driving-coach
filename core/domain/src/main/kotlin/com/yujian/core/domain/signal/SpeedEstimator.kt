package com.yujian.core.domain.signal

import com.yujian.core.domain.model.LocationSample
import kotlin.math.abs

data class FusedSpeed(
    val speedMps: Double,
    val distanceMeters: Double,
    val gpsRecent: Boolean,
    val gpsLongitudinalAccel: Double,
    val gpsCorroborated: Boolean,
)

/**
 * Speed fusion: integrate longitudinal acceleration at IMU rate, then gently pull
 * the estimate towards GPS speed whenever a fix arrives. Keeps working in short
 * GPS tunnels while avoiding the drift of a pure double integration.
 */
class SpeedEstimator {
    private var speedMps = 0.0
    private var distanceMeters = 0.0
    private var lastTimestampMillis: Long? = null

    private var lastGpsSpeed = Double.NaN
    private var lastGpsTimestampMillis = 0L
    private var lastLocationTimestampMillis = 0L
    private var filteredGpsAccel = 0.0
    private var lastGpsAccelTimestampMillis = 0L

    private var stationarySinceMillis: Long? = null

    fun reset() {
        speedMps = 0.0
        distanceMeters = 0.0
        lastTimestampMillis = null
        lastGpsSpeed = Double.NaN
        lastGpsTimestampMillis = 0L
        lastLocationTimestampMillis = 0L
        filteredGpsAccel = 0.0
        lastGpsAccelTimestampMillis = 0L
        stationarySinceMillis = null
    }

    fun update(
        timestampMillis: Long,
        longitudinalAccel: Double,
        location: LocationSample?,
    ): FusedSpeed {
        val last = lastTimestampMillis
        val dt = if (last == null) 0.02 else ((timestampMillis - last) / 1000.0).coerceIn(0.001, 0.2)
        lastTimestampMillis = timestampMillis

        speedMps = (speedMps + longitudinalAccel * dt).coerceAtLeast(0.0)

        var freshGps = false
        if (location != null && location.isValid() && location.hasSpeed &&
            location.timestampMillis != lastLocationTimestampMillis
        ) {
            lastLocationTimestampMillis = location.timestampMillis
            freshGps = true
            val gpsSpeed = location.speedMps.coerceAtLeast(0.0)
            if (!lastGpsSpeed.isNaN() && lastGpsTimestampMillis > 0L) {
                val gpsDt = (location.timestampMillis - lastGpsTimestampMillis) / 1000.0
                if (gpsDt in 0.35..5.0) {
                    val rawAccel = (gpsSpeed - lastGpsSpeed) / gpsDt
                    filteredGpsAccel = filteredGpsAccel * 0.6 + rawAccel * 0.4
                    lastGpsAccelTimestampMillis = location.timestampMillis
                }
            }
            speedMps = if (lastGpsSpeed.isNaN()) {
                gpsSpeed
            } else {
                speedMps * 0.65 + gpsSpeed * 0.35
            }
            lastGpsSpeed = gpsSpeed
            lastGpsTimestampMillis = location.timestampMillis
        }

        val gpsRecent = lastGpsTimestampMillis > 0L &&
            timestampMillis - lastGpsTimestampMillis < 3_000L
        val gpsCorroborated = gpsRecent &&
            timestampMillis - lastGpsAccelTimestampMillis < 2_500L &&
            abs(filteredGpsAccel) > 0.3 &&
            sign(filteredGpsAccel) == sign(longitudinalAccel) &&
            abs(longitudinalAccel) > 0.4

        // At standstill, tiny accelerometer bias would otherwise walk the speed upwards.
        val nearZero = speedMps < 0.9 && abs(longitudinalAccel) < 0.22
        if (nearZero) {
            if (stationarySinceMillis == null) stationarySinceMillis = timestampMillis
            if (timestampMillis - stationarySinceMillis!! > 2_000L) speedMps = 0.0
        } else {
            stationarySinceMillis = null
        }

        distanceMeters += speedMps * dt

        return FusedSpeed(
            speedMps = speedMps,
            distanceMeters = distanceMeters,
            gpsRecent = gpsRecent,
            gpsLongitudinalAccel = filteredGpsAccel,
            gpsCorroborated = gpsCorroborated || (freshGps && abs(filteredGpsAccel) > 0.3),
        )
    }

    fun currentSpeed(): Double = speedMps

    fun currentDistance(): Double = distanceMeters

    private fun sign(value: Double): Int = when {
        value > 0.05 -> 1
        value < -0.05 -> -1
        else -> 0
    }
}
