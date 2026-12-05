package com.yujian.core.domain.scene

import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.SceneConfig
import com.yujian.core.domain.model.SceneFeatures
import com.yujian.core.domain.model.VehicleSample
import com.yujian.core.domain.model.VisionSample
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Builds overlapping feature windows from the streaming samples. The window is
 * intentionally short enough to follow a ramp merge, but long enough that a single
 * bump or a traffic-light stop does not flip the scene.
 */
class SceneFeatureExtractor(
    private val config: SceneConfig = SceneConfig(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    private data class WindowPoint(
        val timestampMillis: Long,
        val speedMps: Double,
        val yawRate: Double,
        val laneConfidence: Double?,
        val timeHeadway: Double?,
        val altitudeMeters: Double?,
        val dtSeconds: Double,
    )

    private val points = ArrayDeque<WindowPoint>()
    private var lastEmitTimestamp = 0L
    private var lastTimestamp = 0L

    fun reset() {
        points.clear()
        lastEmitTimestamp = 0L
        lastTimestamp = 0L
    }

    fun add(
        sample: VehicleSample,
        vision: VisionSample?,
        location: LocationSample?,
    ): SceneFeatures? {
        val dt = if (lastTimestamp == 0L) 0.02 else ((sample.timestampMillis - lastTimestamp) / 1000.0).coerceIn(0.001, 0.5)
        lastTimestamp = sample.timestampMillis
        points.addLast(
            WindowPoint(
                timestampMillis = sample.timestampMillis,
                speedMps = sample.speedMps,
                yawRate = sample.yawRate,
                laneConfidence = vision?.lane?.takeIf { it.connected }?.confidence,
                timeHeadway = vision?.lead?.timeHeadwaySeconds,
                altitudeMeters = location?.takeIf { it.isValid() }?.altitudeMeters,
                dtSeconds = dt,
            ),
        )
        val cutoff = sample.timestampMillis - (config.windowSeconds * 1000).toLong()
        while (points.isNotEmpty() && points.first().timestampMillis < cutoff) {
            points.removeFirst()
        }
        if (points.size < 5) return null
        if (sample.timestampMillis - lastEmitTimestamp < (config.updateIntervalSeconds * 1000).toLong()) {
            return null
        }
        lastEmitTimestamp = sample.timestampMillis
        return compute(sample.timestampMillis)
    }

    fun compute(nowMillis: Long): SceneFeatures? {
        if (points.size < 5) return null
        val spanSeconds = ((points.last().timestampMillis - points.first().timestampMillis) / 1000.0)
            .coerceAtLeast(0.001)
        if (spanSeconds < 1.0) return null

        val speeds = points.map { it.speedMps }
        val medianSpeed = median(speeds)
        val meanSpeed = speeds.average()
        val speedStd = sqrt(speeds.sumOf { (it - meanSpeed) * (it - meanSpeed) } / speeds.size)
        val stopCount = speeds.count { it < 1.5 }
        val stopRatio = stopCount.toDouble() / speeds.size

        var headingChangeRad = 0.0
        var curvatureWeighted = 0.0
        var curvatureWeight = 0.0
        points.forEach {
            headingChangeRad += abs(it.yawRate) * it.dtSeconds
            val weight = it.dtSeconds.coerceAtMost(0.2)
            curvatureWeighted += (abs(it.yawRate) / it.speedMps.coerceAtLeast(4.0)) * weight
            curvatureWeight += weight
        }
        val curvature = if (curvatureWeight > 0) curvatureWeighted / curvatureWeight else 0.0

        val altitudeValues = points.mapNotNull { it.altitudeMeters }.filter { it.isFinite() && it != 0.0 }
        val elevationRate = if (altitudeValues.size >= 3) {
            (altitudeValues.last() - altitudeValues.first()) / spanSeconds
        } else {
            0.0
        }

        val thws = points.mapNotNull { it.timeHeadway }.filter { it in 0.0..20.0 }
        val laneConfs = points.mapNotNull { it.laneConfidence }

        val hour = Instant.ofEpochMilli(nowMillis).atZone(zoneId).hour
        val isNight = hour >= config.nightStartHour || hour < config.nightEndHour

        return SceneFeatures(
            timestampMillis = nowMillis,
            speedMps = points.last().speedMps,
            medianSpeedMps = medianSpeed,
            speedStdMps = speedStd,
            stopRatio = stopRatio,
            curvaturePerMeter = curvature,
            headingChangeDeg = headingChangeRad * 180.0 / Math.PI,
            elevationRateMps = elevationRate,
            timeHeadwaySeconds = if (thws.isEmpty()) null else median(thws),
            laneConfidence = if (laneConfs.isEmpty()) 0.0 else laneConfs.average(),
            isNight = isNight,
            windowSeconds = spanSeconds,
        )
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2.0 else sorted[mid]
    }
}
