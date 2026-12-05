package com.yujian.core.domain.pipeline

import com.yujian.core.domain.detect.EventDetector
import com.yujian.core.domain.explain.EventExplainer
import com.yujian.core.domain.explain.ExplanationContext
import com.yujian.core.domain.model.AnalysisConfig
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DataQuality
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.NavigationContext
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.RoutePoint
import com.yujian.core.domain.model.SceneFeatures
import com.yujian.core.domain.model.SceneSnapshot
import com.yujian.core.domain.model.TelemetryPoint
import com.yujian.core.domain.model.TripRecording
import com.yujian.core.domain.model.VisionSample
import com.yujian.core.domain.model.VisionSummary
import com.yujian.core.domain.scene.SceneEngine
import com.yujian.core.domain.scene.SceneFeatureExtractor
import com.yujian.core.domain.signal.VehicleProjector
import com.yujian.core.domain.timing.PromptPlanner
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class TripAnalysisResult(
    val trip: AnalyzedTrip,
    val prompts: List<PromptRecord>,
    val sceneSnapshots: List<SceneSnapshot> = emptyList(),
)

/**
 * Batch analysis of a recorded trip. This is the reference implementation used by
 * tests, demo data and the "analyse after stop" path; the live engine uses the same
 * projector, detector and scene model but makes timing decisions online.
 */
class TripAnalyzer(
    private val config: AnalysisConfig = AnalysisConfig(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val explainer: EventExplainer = EventExplainer(),
    private val promptPlanner: PromptPlanner = PromptPlanner(),
) {
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

    fun analyze(
        recording: TripRecording,
        existingPrompts: List<PromptRecord> = emptyList(),
    ): TripAnalysisResult {
        val imu = recording.imu.sortedBy { it.timestampMillis }
        if (imu.isEmpty()) {
            return emptyResult(recording)
        }
        val attitudes = recording.attitudes.sortedBy { it.timestampMillis }
        val locations = recording.locations.sortedBy { it.timestampMillis }
        val vision = recording.vision.sortedBy { it.timestampMillis }
        val navigation = recording.navigation.sortedBy { it.timestampMillis }

        val projector = VehicleProjector(sampleRateHz = config.sampleRateHz)
        val detector = EventDetector(config.detection)
        val featureExtractor = SceneFeatureExtractor(config.scene, zoneId)
        val onlineScenes = SceneEngine(config.scene)
        val features = mutableListOf<SceneFeatures>()
        val onlineSnapshots = mutableListOf<SceneSnapshot>()
        val events = mutableListOf<DrivingEvent>()
        val telemetry = mutableListOf<TelemetryPoint>()
        val route = mutableListOf<RoutePoint>()

        var attitudeIndex = -1
        var locationIndex = -1
        var visionIndex = -1
        var navigationIndex = -1
        var lastTelemetrySecond = Int.MIN_VALUE
        var maxSpeed = 0.0
        var lastRouteDistance = -100.0
        var lastLatitude = Double.NaN
        var lastLongitude = Double.NaN

        imu.forEach { sample ->
            while (attitudeIndex + 1 < attitudes.size && attitudes[attitudeIndex + 1].timestampMillis <= sample.timestampMillis) {
                attitudeIndex++
            }
            while (locationIndex + 1 < locations.size && locations[locationIndex + 1].timestampMillis <= sample.timestampMillis) {
                locationIndex++
            }
            while (visionIndex + 1 < vision.size && vision[visionIndex + 1].timestampMillis <= sample.timestampMillis) {
                visionIndex++
            }
            while (navigationIndex + 1 < navigation.size && navigation[navigationIndex + 1].timestampMillis <= sample.timestampMillis) {
                navigationIndex++
            }

            val attitude = attitudes.getOrNull(attitudeIndex)
            val location = locations.getOrNull(locationIndex)
            val visionSample = vision.getOrNull(visionIndex)
            val navigationSample = navigation.getOrNull(navigationIndex)

            val vehicle = projector.process(sample, attitude, location)
            maxSpeed = max(maxSpeed, vehicle.speedMps)
            featureExtractor.add(vehicle, visionSample, location)?.let { features += it }
            events += detector.onSample(vehicle, visionSample)
            onlineScenes.add(vehicle, visionSample, location, navigationSample)?.let { onlineSnapshots += it }

            val elapsedSeconds = (sample.timestampMillis - recording.startedAtMillis) / 1000.0
            val second = elapsedSeconds.toInt()
            if (second != lastTelemetrySecond) {
                lastTelemetrySecond = second
                val lane = visionSample?.lane
                val lead = visionSample?.lead
                telemetry += TelemetryPoint(
                    timestampMillis = sample.timestampMillis,
                    elapsedSeconds = elapsedSeconds,
                    speedMps = vehicle.speedMps,
                    longitudinalAccel = vehicle.longitudinalAccel,
                    lateralAccel = vehicle.lateralAccel,
                    timeHeadwaySeconds = lead?.timeHeadwaySeconds,
                    leadDistanceMeters = lead?.distanceMeters,
                    laneOffsetMeters = lane?.offsetMeters,
                    scene = onlineSnapshots.lastOrNull()?.scene ?: RoadScene.UNKNOWN,
                )

                if (location != null && location.isValid()) {
                    val moved = if (lastLatitude.isNaN()) Double.MAX_VALUE else {
                        val dx = (location.longitude - lastLongitude) * 111_320.0 *
                            kotlin.math.cos(Math.toRadians(location.latitude))
                        val dy = (location.latitude - lastLatitude) * 111_320.0
                        kotlin.math.sqrt(dx * dx + dy * dy)
                    }
                    if (moved >= 10.0 || vehicle.distanceMeters - lastRouteDistance >= 10.0) {
                        lastRouteDistance = vehicle.distanceMeters
                        lastLatitude = location.latitude
                        lastLongitude = location.longitude
                        route += RoutePoint(
                            timestampMillis = sample.timestampMillis,
                            latitude = location.latitude,
                            longitude = location.longitude,
                            speedMps = vehicle.speedMps,
                        )
                    }
                }
            }
        }

        events += detector.flush()
        val finalDistance = projector.currentDistanceMeters()
        val durationSeconds = ((recording.endedAtMillis - recording.startedAtMillis) / 1000.0)
            .coerceAtLeast(1.0)

        val offlineScenes = if (features.isNotEmpty()) {
            SceneEngine(config.scene).analyze(features, navigation)
        } else {
            onlineSnapshots
        }
        val segments = SceneEngine(config.scene).toSegments(
            offlineScenes,
            recording.startedAtMillis,
            recording.endedAtMillis,
        )

        val explained = events.map { event ->
            val scene = sceneAt(offlineScenes, event.startMillis)?.scene ?: RoadScene.UNKNOWN
            val snapshot = sceneAt(offlineScenes, event.startMillis)
            val preThw = timeHeadwayBefore(vision, event.startMillis)
            val postThw = timeHeadwayAfter(vision, event.endMillis)
            val laneWindow = laneWindow(vision, event.startMillis, event.endMillis)
            // On a ramp or at an intersection the lane itself curves; offset change is
            // not evidence of a steering correction. Only judge stability on straights.
            val laneStable = if (laneWindow.isEmpty() ||
                scene == RoadScene.RAMP ||
                scene == RoadScene.INTERSECTION
            ) {
                null
            } else {
                laneWindow.all { abs(it) < 0.42 }
            }
            val enriched = if (event.evidence.preEventTimeHeadwaySeconds == null && preThw != null) {
                event.copy(
                    evidence = event.evidence.copy(
                        preEventTimeHeadwaySeconds = preThw,
                        postEventTimeHeadwaySeconds = event.evidence.postEventTimeHeadwaySeconds ?: postThw,
                    ),
                )
            } else {
                event
            }
            enriched.copy(
                scene = scene,
                explanation = explainer.explain(
                    ExplanationContext(
                        event = enriched.copy(scene = scene),
                        scene = scene,
                        timeLabel = Instant.ofEpochMilli(event.startMillis).atZone(zoneId).format(timeFormat),
                        preTimeHeadwaySeconds = enriched.evidence.preEventTimeHeadwaySeconds,
                        postTimeHeadwaySeconds = enriched.evidence.postEventTimeHeadwaySeconds,
                        laneStable = laneStable,
                        isNight = snapshot?.isNight ?: false,
                    ),
                ),
            )
        }

        val visionSummary = summarizeVision(vision, durationSeconds)
        val dataQuality = qualityOf(recording, imu.size, durationSeconds, vision.size)
        val trip = AnalyzedTrip(
            id = recording.id,
            startedAtMillis = recording.startedAtMillis,
            endedAtMillis = recording.endedAtMillis,
            source = recording.source,
            distanceMeters = finalDistance,
            durationSeconds = durationSeconds,
            avgSpeedMps = if (durationSeconds > 0) finalDistance / durationSeconds else 0.0,
            maxSpeedMps = maxSpeed,
            events = explained.sortedBy { it.startMillis },
            telemetry = telemetry,
            route = route,
            sceneSegments = segments,
            visionSummary = visionSummary,
            dataQuality = dataQuality,
            videoPath = recording.videoPath,
        )

        val existingEventIds = existingPrompts.mapNotNull { it.eventId }.toSet()
        val cards = promptPlanner.plan(
            tripId = trip.id,
            events = trip.events,
            decisions = emptyMap(),
            tripEndedAtMillis = trip.endedAtMillis,
        ).filter { it.eventId == null || it.eventId !in existingEventIds }
        val prompts = (existingPrompts + cards).distinctBy { it.id }

        return TripAnalysisResult(trip, prompts, offlineScenes)
    }

    private fun emptyResult(recording: TripRecording): TripAnalysisResult {
        val duration = ((recording.endedAtMillis - recording.startedAtMillis) / 1000.0).coerceAtLeast(1.0)
        val trip = AnalyzedTrip(
            id = recording.id,
            startedAtMillis = recording.startedAtMillis,
            endedAtMillis = recording.endedAtMillis,
            source = recording.source,
            distanceMeters = 0.0,
            durationSeconds = duration,
            avgSpeedMps = 0.0,
            maxSpeedMps = 0.0,
            events = emptyList(),
            telemetry = emptyList(),
            route = emptyList(),
            sceneSegments = emptyList(),
            visionSummary = VisionSummary.EMPTY,
            dataQuality = DataQuality.UNKNOWN,
        )
        return TripAnalysisResult(trip, emptyList())
    }

    private fun sceneAt(snapshots: List<SceneSnapshot>, timestamp: Long): SceneSnapshot? =
        snapshots.minByOrNull { abs(it.timestampMillis - timestamp) }
            ?.takeIf { abs(it.timestampMillis - timestamp) <= 20_000L }

    private fun timeHeadwayBefore(vision: List<VisionSample>, timestamp: Long): Double? =
        vision.lastOrNull { it.timestampMillis <= timestamp && it.lead?.timeHeadwaySeconds != null }
            ?.lead?.timeHeadwaySeconds

    private fun timeHeadwayAfter(vision: List<VisionSample>, timestamp: Long): Double? =
        vision.firstOrNull { it.timestampMillis >= timestamp && it.lead?.timeHeadwaySeconds != null }
            ?.lead?.timeHeadwaySeconds

    private fun laneWindow(vision: List<VisionSample>, start: Long, end: Long): List<Double> =
        vision.filter { it.timestampMillis in (start - 3_000L)..(end + 3_000L) }
            .mapNotNull { it.lane?.takeIf { lane -> lane.connected && lane.confidence > 0.35 }?.offsetMeters }

    private fun summarizeVision(vision: List<VisionSample>, durationSeconds: Double): VisionSummary {
        if (vision.isEmpty()) return VisionSummary.EMPTY
        val laneFrames = vision.count { it.lane?.connected == true && (it.lane?.confidence ?: 0.0) > 0.4 }
        val leadFrames = vision.count { it.lead?.timeHeadwaySeconds != null }
        val thws = vision.mapNotNull { it.lead?.timeHeadwaySeconds }.filter { it > 0.05 && it < 20.0 }
        var belowOne = 0.0
        var belowSeven = 0.0
        for (i in 0 until vision.size - 1) {
            val dt = ((vision[i + 1].timestampMillis - vision[i].timestampMillis) / 1000.0).coerceIn(0.0, 2.0)
            val thw = vision[i].lead?.timeHeadwaySeconds ?: continue
            if (thw < 1.0) belowOne += dt
            if (thw < 0.7) belowSeven += dt
        }
        val offsets = vision.mapNotNull { it.lane?.offsetMeters }
        return VisionSummary(
            laneFrameRatio = (laneFrames.toDouble() / vision.size).coerceIn(0.0, 1.0),
            leadFrameRatio = (leadFrames.toDouble() / vision.size).coerceIn(0.0, 1.0),
            medianTimeHeadwaySeconds = if (thws.isEmpty()) null else MathUtils.median(thws),
            p10TimeHeadwaySeconds = if (thws.isEmpty()) null else MathUtils.percentile(thws.toDoubleArray(), 0.10),
            minTimeHeadwaySeconds = thws.minOrNull(),
            secondsBelowOneSecond = belowOne,
            secondsBelowSevenTenths = belowSeven,
            maxLaneOffsetMeters = offsets.maxOfOrNull { abs(it) },
            meanLaneConfidence = vision.mapNotNull { it.lane?.confidence }.average().takeIf { it.isFinite() } ?: 0.0,
            framesAnalyzed = vision.size,
        )
    }

    private fun qualityOf(
        recording: TripRecording,
        imuCount: Int,
        durationSeconds: Double,
        visionFrames: Int,
    ): DataQuality {
        val imuAvailable = imuCount > 20
        val gpsAvailable = recording.locations.size > 1
        val cameraAvailable = recording.vision.size > 5
        val attitudeAvailable = recording.attitudes.size > 20

        val imuCoverage = (imuCount / (durationSeconds * config.sampleRateHz)).coerceIn(0.0, 1.0)
        val gpsCoverage = if (recording.locations.size < 2) {
            0.0
        } else {
            val span = (recording.locations.last().timestampMillis - recording.locations.first().timestampMillis) / 1000.0
            (span / durationSeconds).coerceIn(0.0, 1.0)
        }
        val cameraCoverage = if (visionFrames == 0) {
            0.0
        } else {
            (visionFrames / (durationSeconds * config.vision.analysisFps)).coerceIn(0.0, 1.0)
        }
        val attitudeCoverage = (recording.attitudes.size / (durationSeconds * config.sampleRateHz)).coerceIn(0.0, 1.0)

        var score = 0.35 * imuCoverage + 0.25 * gpsCoverage + 0.25 * cameraCoverage + 0.15 * attitudeCoverage
        if (!imuAvailable) score *= 0.4
        val degradations = buildList {
            if (!cameraAvailable) add("没有后摄画面，事件解释降级为 IMU/GPS")
            if (!gpsAvailable) add("没有定位，距离和场景推断降级")
            if (!attitudeAvailable) add("没有姿态传感器，使用 Mahony 估计")
            if (cameraCoverage in 0.01..0.55) add("后摄分析覆盖率偏低")
            if (gpsCoverage in 0.01..0.55) add("定位覆盖不完整")
        }
        return DataQuality(
            imuAvailable = imuAvailable,
            gpsAvailable = gpsAvailable,
            cameraAvailable = cameraAvailable,
            attitudeAvailable = attitudeAvailable,
            gpsCoverage = gpsCoverage,
            cameraCoverage = cameraCoverage,
            score = score.coerceIn(0.0, 1.0),
            degradations = degradations,
        )
    }
}
