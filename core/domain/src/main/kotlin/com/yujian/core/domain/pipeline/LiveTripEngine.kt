package com.yujian.core.domain.pipeline

import com.yujian.core.domain.replay.GapObservation
import com.yujian.core.domain.replay.GapOutcome
import com.yujian.core.domain.replay.GapRule

import com.yujian.core.domain.detect.EventDetector
import com.yujian.core.domain.detect.ImuEventModel
import com.yujian.core.domain.explain.EventExplainer
import com.yujian.core.domain.explain.ExplanationContext
import com.yujian.core.domain.model.ActiveRisk
import com.yujian.core.domain.model.AnalysisConfig
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DataQuality
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventFeedback
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.ImuSample
import com.yujian.core.domain.model.LocationSample
import com.yujian.core.domain.model.MathUtils
import com.yujian.core.domain.model.NavigationContext
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.QuietMode
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.RoutePoint
import com.yujian.core.domain.model.SceneFeatures
import com.yujian.core.domain.model.SceneSnapshot
import com.yujian.core.domain.model.TelemetryPoint
import com.yujian.core.domain.model.TimingContext
import com.yujian.core.domain.model.TimingDecision
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.VisionSample
import com.yujian.core.domain.model.VisionSummary
import com.yujian.core.domain.scene.SceneEngine
import com.yujian.core.domain.scene.SceneFeatureExtractor
import com.yujian.core.domain.signal.VehicleProjector
import com.yujian.core.domain.timing.PromptPlanner
import com.yujian.core.domain.timing.TimingEngine
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class LiveSessionSettings(
    val quietMode: QuietMode = QuietMode.BALANCED,
    val voiceEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val source: TripSource = TripSource.REAL,
    val videoPath: String? = null,
)

data class LiveTripSnapshot(
    val tripId: String,
    val startedAtMillis: Long,
    val elapsedSeconds: Double,
    val distanceMeters: Double,
    val speedMps: Double,
    val maxSpeedMps: Double,
    val scene: SceneSnapshot?,
    val activeRisk: ActiveRisk?,
    val events: List<DrivingEvent>,
    val prompts: List<PromptRecord>,
    val route: List<RoutePoint>,
    val isActive: Boolean,
)

data class LiveSampleResult(
    val completedEvents: List<DrivingEvent>,
    val newPrompts: List<PromptRecord>,
    val snapshot: LiveTripSnapshot,
)

/**
 * Real-time trip engine used by the foreground service and the in-app demo.
 *
 * The batch [TripAnalyzer] is the reference pipeline; this engine runs the same
 * projector, detector, scene model and timing policy incrementally. It keeps only
 * the data the trip report needs (1 Hz telemetry, events, vision summary), not raw
 * video or 50 Hz IMU, which keeps a 30-minute drive small and private.
 */
class LiveTripEngine(
    private val config: AnalysisConfig = AnalysisConfig(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val explainer: EventExplainer = EventExplainer(),
    private val promptPlanner: PromptPlanner = PromptPlanner(),
    val timingEngine: TimingEngine = TimingEngine(config.timing),
    imuEventModel: ImuEventModel? = null,
) {
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
    private val projector = VehicleProjector(sampleRateHz = config.sampleRateHz)
    private val detector = EventDetector(config.detection, imuModel = imuEventModel)
    private val onlineScene = SceneEngine(config.scene)
    private val featureExtractor = SceneFeatureExtractor(config.scene, zoneId)
    private val promptPlannerInternal = promptPlanner

    private var active = false
    private var tripId = ""
    private var startedAtMillis = 0L
    private var settings = LiveSessionSettings()
    private var lastSampleTimestamp = 0L
    private var maxSpeedMps = 0.0

    private val events = mutableListOf<DrivingEvent>()
    private val telemetry = mutableListOf<TelemetryPoint>()
    private val route = mutableListOf<RoutePoint>()
    private val scenes = mutableListOf<SceneSnapshot>()
    private val features = mutableListOf<SceneFeatures>()
    private val visionHistory = mutableListOf<VisionSample>()
    private val navigationHistory = mutableListOf<NavigationContext>()
    private var lastNavigationTimestamp = 0L
    private val prompts = mutableListOf<PromptRecord>()
    private val deferredDecisions = mutableMapOf<Long, TimingDecision>()
    private val promptedRiskChannels = mutableMapOf<Long, MutableSet<com.yujian.core.domain.model.PromptChannel>>()

    private var latestVision: VisionSample? = null
    private var latestScene: SceneSnapshot? = null
    private var activeRisk: ActiveRisk? = null
    private var lastRiskCheckMillis = 0L
    private var lastPromptAtMillis = 0L
    private var voicePromptCount = 0
    private var hapticPromptCount = 0
    private var negativeFeedbackCount = 0
    private var promptCounter = 0

    private var lastTelemetrySecond = Int.MIN_VALUE
    private var lastRouteDistance = -100.0
    private var lastLatitude = Double.NaN
    private var lastLongitude = Double.NaN
    private var firstLocationTimestamp = 0L
    private var lastLocationTimestamp = 0L

    private var imuCount = 0
    private var attitudeCount = 0
    private var locationCount = 0
    private var visionCount = 0

    private var lastNewPrompts: List<PromptRecord> = emptyList()
    private var lastCompletedEvents: List<DrivingEvent> = emptyList()

    fun start(
        tripId: String,
        startedAtMillis: Long,
        settings: LiveSessionSettings = LiveSessionSettings(),
    ) {
        reset()
        this.tripId = tripId
        this.startedAtMillis = startedAtMillis
        this.settings = settings
        this.active = true
    }

    @Synchronized
    fun updateSettings(newSettings: LiveSessionSettings) {
        settings = newSettings
    }

    @Synchronized
    fun onVision(sample: VisionSample) {
        if (!active) return
        latestVision = sample
        visionHistory += if (settings.source == TripSource.REAL)
            checkNotNull(checkedLiveVision(sample, sample.timestampMillis)) else sample
        visionCount++
    }

    @Synchronized
    fun onSample(
        imu: ImuSample,
        attitude: com.yujian.core.domain.model.AttitudeSample?,
        location: LocationSample?,
        navigation: NavigationContext? = null,
    ): LiveSampleResult {
        if (!active) {
            return LiveSampleResult(emptyList(), emptyList(), snapshot())
        }
        lastSampleTimestamp = imu.timestampMillis
        imuCount++
        if (attitude != null) attitudeCount++
        if (location != null && location.isValid()) {
            locationCount++
            if (firstLocationTimestamp == 0L) firstLocationTimestamp = location.timestampMillis
            lastLocationTimestamp = location.timestampMillis
        }

        val freshVision = latestVision?.takeIf { imu.timestampMillis - it.timestampMillis in 0..2_000L }
        val vision = if (settings.source == TripSource.REAL) checkedLiveVision(freshVision, imu.timestampMillis) else freshVision
        val vehicle = projector.process(imu, attitude, location)
        maxSpeedMps = max(maxSpeedMps, vehicle.speedMps)
        if (navigation != null && navigation.timestampMillis != lastNavigationTimestamp) {
            lastNavigationTimestamp = navigation.timestampMillis
            navigationHistory += navigation
        }
        featureExtractor.add(vehicle, vision, location)?.let { features += it }
        onlineScene.add(vehicle, vision, location, navigation)?.let {
            scenes += it
            latestScene = it
        }

        val completed = mutableListOf<DrivingEvent>()
        detector.onSample(vehicle, vision).forEach { raw ->
            val enriched = enrich(raw)
            events += enriched
            completed += enriched
        }

        val elapsed = (imu.timestampMillis - startedAtMillis) / 1000.0
        addTelemetry(vehicle, vision, elapsed, imu.timestampMillis)
        addRoute(vehicle, location, imu.timestampMillis)

        activeRisk = detector.activeRisk()?.let { risk ->
            risk.copy(scene = latestScene?.scene ?: RoadScene.UNKNOWN)
        }

        val newPrompts = mutableListOf<PromptRecord>()
        if (imu.timestampMillis - lastRiskCheckMillis >= 500L) {
            lastRiskCheckMillis = imu.timestampMillis
            activeRisk?.let { risk ->
                val prompt = decideAndPrompt(risk, imu.timestampMillis)
                if (prompt != null) newPrompts += prompt
            }
        }

        lastNewPrompts = newPrompts
        lastCompletedEvents = completed
        return LiveSampleResult(completed, newPrompts, snapshot())
    }

    fun currentSpeedMps(): Double = projector.currentSpeedMps()

    private fun checkedLiveVision(vision: VisionSample?, timestamp: Long): VisionSample? {
        val lead = vision?.lead ?: return vision
        val quality = lead.gapQuality ?: return vision.copy(lead = null)
        val offset = timestamp - lead.timestampMillis
        if (offset !in 0..liveGapRule.maxOffsetMs) return vision.copy(lead = null)
        val checked = liveGapRule.assess(GapObservation(
            true, quality.sameLaneConfirmed, quality.speedMps, lead.distanceMeters,
            "同步车速", "标定车距", quality.timeOffsetMs, quality.speedErrorMps, quality.distanceErrorMeters, 0,
        ))
        return if (checked.outcome == GapOutcome.REVIEW) vision.copy(lead = null)
        else vision.copy(lead = lead.copy(timeHeadwaySeconds = checked.headway, timeToCollisionSeconds = null))
    }

    private val liveGapRule = GapRule(minDurationMs = 0)

    @Synchronized
    fun snapshot(): LiveTripSnapshot {
        val now = if (lastSampleTimestamp > 0) lastSampleTimestamp else startedAtMillis
        return LiveTripSnapshot(
            tripId = tripId,
            startedAtMillis = startedAtMillis,
            elapsedSeconds = ((now - startedAtMillis) / 1000.0).coerceAtLeast(0.0),
            distanceMeters = projector.currentDistanceMeters(),
            speedMps = projector.currentSpeedMps(),
            maxSpeedMps = maxSpeedMps,
            scene = latestScene,
            activeRisk = activeRisk,
            events = events.toList(),
            prompts = prompts.toList(),
            route = route.toList(),
            isActive = active,
        )
    }

    @Synchronized
    fun recordFeedback(
        eventType: EventType,
        channel: com.yujian.core.domain.model.PromptChannel,
        scene: RoadScene,
        verdict: FeedbackVerdict,
    ) {
        val feedback = EventFeedback(verdict, createdAtMillis = lastSampleTimestamp)
        timingEngine.recordFeedback(eventType, channel, scene, feedback)
        if (verdict != FeedbackVerdict.RIGHT) negativeFeedbackCount++
    }

    @Synchronized
    fun finish(endedAtMillis: Long): TripAnalysisResult {
        if (!active) {
            return emptyResult(endedAtMillis)
        }
        active = false
        activeRisk = null
        detector.flush().forEach { raw ->
            val enriched = enrich(raw)
            events += enriched
        }
        val duration = ((endedAtMillis - startedAtMillis) / 1000.0).coerceAtLeast(1.0)
        val finalScenes = if (features.isNotEmpty()) {
            SceneEngine(config.scene).analyze(features, navigationHistory)
        } else {
            scenes
        }
        val segments = SceneEngine(config.scene).toSegments(finalScenes, startedAtMillis, endedAtMillis)
        val explained = events.map { event ->
            val scene = SceneEngine(config.scene).sceneAt(finalScenes, event.startMillis)?.scene ?: event.scene
            if (event.explanation != null && event.scene == scene) {
                event
            } else {
                val explainedEvent = event.copy(scene = scene)
                explainedEvent.copy(explanation = explain(explainedEvent, finalScenes))
            }
        }.sortedBy { it.startMillis }

        val decisionMap = explained.mapNotNull { event ->
            deferredDecisions[event.startMillis]?.let { event.id to it }
        }.toMap()
        val cards = promptPlannerInternal.plan(
            tripId = tripId,
            events = explained,
            decisions = decisionMap,
            tripEndedAtMillis = endedAtMillis,
        )
        val allPrompts = (prompts + cards).distinctBy { it.id }

        val visionSummary = summarizeVision(visionHistory, duration)
        val dataQuality = quality(duration)
        val distance = projector.currentDistanceMeters().coerceAtLeast(0.0)
        val trip = AnalyzedTrip(
            id = tripId,
            startedAtMillis = startedAtMillis,
            endedAtMillis = endedAtMillis,
            source = settings.source,
            distanceMeters = distance,
            durationSeconds = duration,
            avgSpeedMps = if (duration > 0) distance / duration else 0.0,
            maxSpeedMps = maxSpeedMps,
            events = explained,
            telemetry = telemetry.toList(),
            route = route.toList(),
            sceneSegments = segments,
            visionSummary = visionSummary,
            dataQuality = dataQuality,
            videoPath = settings.videoPath,
        )
        return TripAnalysisResult(trip, allPrompts, finalScenes)
    }

    private fun decideAndPrompt(risk: ActiveRisk, nowMillis: Long): PromptRecord? {
        if (!active) return null
        if (settings.source == TripSource.REAL && risk.type != EventType.TAILGATING) return null
        val scene = risk.scene
        val workload = workload(risk)
        val decision = timingEngine.decide(
            TimingContext(
                eventType = risk.type,
                severity = risk.severity,
                confidence = risk.confidence,
                speedMps = risk.speedMps,
                timeHeadwaySeconds = risk.timeHeadwaySeconds,
                timeToCollisionSeconds = risk.timeToCollisionSeconds,
                scene = scene,
                isOngoing = true,
                durationSeconds = risk.durationSeconds,
                quietMode = settings.quietMode,
                workload = workload,
                promptsThisTrip = voicePromptCount,
                hapticsThisTrip = hapticPromptCount,
                millisSinceLastPrompt = if (lastPromptAtMillis > 0) nowMillis - lastPromptAtMillis else null,
                recentNegativeFeedback = negativeFeedbackCount,
                voiceEnabled = settings.voiceEnabled,
                hapticsEnabled = settings.hapticsEnabled,
                driveMinutes = (nowMillis - startedAtMillis) / 60_000.0,
            ),
            nowMillis,
        )
        if (decision.action != com.yujian.core.domain.model.PromptAction.NOW &&
            decision.action != com.yujian.core.domain.model.PromptAction.PREPARE
        ) {
            if (decision.action == com.yujian.core.domain.model.PromptAction.DEFER) {
                deferredDecisions[risk.startMillis] = decision
            }
            return null
        }
        val channels = promptedRiskChannels.getOrPut(risk.startMillis) { mutableSetOf() }
        if (decision.channel in channels) return null
        channels += decision.channel
        val record = PromptRecord(
            id = "live-${tripId}-${promptCounter++}",
            tripId = tripId,
            eventId = null,
            eventType = risk.type,
            level = decision.level,
            action = decision.action,
            channel = decision.channel,
            message = decision.message,
            decidedAtMillis = nowMillis,
            reason = decision.reason,
            factors = decision.factors,
        )
        prompts += record
        when (decision.channel) {
            com.yujian.core.domain.model.PromptChannel.VOICE -> voicePromptCount++
            com.yujian.core.domain.model.PromptChannel.HAPTIC -> hapticPromptCount++
            else -> Unit
        }
        lastPromptAtMillis = nowMillis
        return record
    }

    private fun workload(risk: ActiveRisk): Double {
        val sceneLoad = when (risk.scene) {
            RoadScene.RAMP, RoadScene.INTERSECTION, RoadScene.CONGESTION -> 0.24
            RoadScene.HIGHWAY -> 0.10
            else -> 0.04
        }
        val speedLoad = (risk.speedMps / 35.0).coerceIn(0.0, 1.0) * 0.15
        return (0.12 + sceneLoad + speedLoad).coerceIn(0.0, 1.0)
    }

    private fun addTelemetry(
        vehicle: com.yujian.core.domain.model.VehicleSample,
        vision: VisionSample?,
        elapsed: Double,
        timestamp: Long,
    ) {
        val second = elapsed.toInt()
        if (second == lastTelemetrySecond) return
        lastTelemetrySecond = second
        telemetry += TelemetryPoint(
            timestampMillis = timestamp,
            elapsedSeconds = elapsed,
            speedMps = vehicle.speedMps,
            longitudinalAccel = vehicle.longitudinalAccel,
            lateralAccel = vehicle.lateralAccel,
            timeHeadwaySeconds = vision?.lead?.timeHeadwaySeconds,
            leadDistanceMeters = vision?.lead?.distanceMeters,
            laneOffsetMeters = vision?.lane?.offsetMeters,
            scene = latestScene?.scene ?: RoadScene.UNKNOWN,
        )
    }

    private fun addRoute(
        vehicle: com.yujian.core.domain.model.VehicleSample,
        location: LocationSample?,
        timestamp: Long,
    ) {
        if (location == null || !location.isValid()) return
        val moved = if (lastLatitude.isNaN()) Double.MAX_VALUE else {
            val dx = (location.longitude - lastLongitude) * 111_320.0 * kotlin.math.cos(Math.toRadians(location.latitude))
            val dy = (location.latitude - lastLatitude) * 111_320.0
            kotlin.math.sqrt(dx * dx + dy * dy)
        }
        if (moved >= 10.0 || vehicle.distanceMeters - lastRouteDistance >= 10.0) {
            lastRouteDistance = vehicle.distanceMeters
            lastLatitude = location.latitude
            lastLongitude = location.longitude
            route += RoutePoint(timestamp, location.latitude, location.longitude, vehicle.speedMps)
        }
    }

    private fun enrich(event: DrivingEvent): DrivingEvent {
        val scene = SceneEngine(config.scene).sceneAt(scenes, event.startMillis)?.scene ?: RoadScene.UNKNOWN
        val explainedEvent = event.copy(scene = scene)
        return explainedEvent.copy(explanation = explain(explainedEvent, scenes))
    }

    private fun explain(event: DrivingEvent, scenes: List<SceneSnapshot>) =
        explainer.explain(
            ExplanationContext(
                event = event,
                scene = event.scene,
                timeLabel = Instant.ofEpochMilli(event.startMillis).atZone(zoneId).format(timeFormat),
                preTimeHeadwaySeconds = event.evidence.preEventTimeHeadwaySeconds
                    ?: timeHeadwayBefore(event.startMillis),
                postTimeHeadwaySeconds = event.evidence.postEventTimeHeadwaySeconds
                    ?: timeHeadwayAfter(event.endMillis),
                laneStable = laneStable(event.startMillis, event.endMillis, event.scene),
                isNight = SceneEngine(config.scene).sceneAt(scenes, event.startMillis)?.isNight ?: false,
            ),
        )

    private fun timeHeadwayBefore(timestamp: Long): Double? =
        visionHistory.lastOrNull { it.timestampMillis <= timestamp && it.lead?.timeHeadwaySeconds != null }
            ?.lead?.timeHeadwaySeconds

    private fun timeHeadwayAfter(timestamp: Long): Double? =
        visionHistory.firstOrNull { it.timestampMillis >= timestamp && it.lead?.timeHeadwaySeconds != null }
            ?.lead?.timeHeadwaySeconds

    private fun laneStable(start: Long, end: Long, scene: RoadScene): Boolean? {
        if (scene == RoadScene.RAMP || scene == RoadScene.INTERSECTION) return null
        val offsets = visionHistory
            .filter { it.timestampMillis in (start - 3_000L)..(end + 3_000L) }
            .mapNotNull { it.lane?.takeIf { lane -> lane.connected && lane.confidence > 0.35 }?.offsetMeters }
        return if (offsets.isEmpty()) null else offsets.all { abs(it) < 0.42 }
    }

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

    private fun quality(durationSeconds: Double): DataQuality {
        val imuCoverage = (imuCount / (durationSeconds * config.sampleRateHz)).coerceIn(0.0, 1.0)
        val gpsCoverage = if (firstLocationTimestamp == 0L || lastLocationTimestamp <= firstLocationTimestamp) {
            0.0
        } else {
            ((lastLocationTimestamp - firstLocationTimestamp) / 1000.0 / durationSeconds).coerceIn(0.0, 1.0)
        }
        val cameraCoverage = (visionCount / (durationSeconds * config.vision.analysisFps)).coerceIn(0.0, 1.0)
        val attitudeCoverage = (attitudeCount / (durationSeconds * config.sampleRateHz)).coerceIn(0.0, 1.0)
        var score = 0.35 * imuCoverage + 0.25 * gpsCoverage + 0.25 * cameraCoverage + 0.15 * attitudeCoverage
        if (imuCount < 20) score *= 0.4
        val degradations = buildList {
            if (visionCount < 5) add("没有后摄画面，事件解释降级为 IMU/GPS")
            if (locationCount < 2) add("没有定位，距离和场景推断降级")
            if (attitudeCount < 20) add("没有姿态传感器，使用 Mahony 估计")
            if (cameraCoverage in 0.01..0.55) add("后摄分析覆盖率偏低")
        }
        return DataQuality(
            imuAvailable = imuCount > 20,
            gpsAvailable = locationCount > 1,
            cameraAvailable = visionCount > 5,
            attitudeAvailable = attitudeCount > 20,
            gpsCoverage = gpsCoverage,
            cameraCoverage = cameraCoverage,
            score = score.coerceIn(0.0, 1.0),
            degradations = degradations,
        )
    }

    private fun emptyResult(endedAtMillis: Long): TripAnalysisResult {
        val trip = AnalyzedTrip(
            id = tripId.ifBlank { "unknown" },
            startedAtMillis = startedAtMillis,
            endedAtMillis = endedAtMillis,
            source = settings.source,
            distanceMeters = 0.0,
            durationSeconds = 1.0,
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

    private fun reset() {
        active = false
        tripId = ""
        startedAtMillis = 0L
        settings = LiveSessionSettings()
        lastSampleTimestamp = 0L
        maxSpeedMps = 0.0
        events.clear()
        telemetry.clear()
        route.clear()
        scenes.clear()
        features.clear()
        visionHistory.clear()
        navigationHistory.clear()
        lastNavigationTimestamp = 0L
        prompts.clear()
        deferredDecisions.clear()
        promptedRiskChannels.clear()
        latestVision = null
        latestScene = null
        activeRisk = null
        lastRiskCheckMillis = 0L
        lastPromptAtMillis = 0L
        voicePromptCount = 0
        hapticPromptCount = 0
        negativeFeedbackCount = 0
        promptCounter = 0
        lastTelemetrySecond = Int.MIN_VALUE
        lastRouteDistance = -100.0
        lastLatitude = Double.NaN
        lastLongitude = Double.NaN
        firstLocationTimestamp = 0L
        lastLocationTimestamp = 0L
        imuCount = 0
        attitudeCount = 0
        locationCount = 0
        visionCount = 0
        lastNewPrompts = emptyList()
        lastCompletedEvents = emptyList()
        projector.reset()
        detector.reset()
        onlineScene.reset()
        featureExtractor.reset()
    }
}
