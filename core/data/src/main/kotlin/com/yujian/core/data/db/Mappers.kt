package com.yujian.core.data.db

import com.yujian.core.data.replay.decodeReplay
import com.yujian.core.data.replay.encodeReplay

import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DataQuality
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventExplanation
import com.yujian.core.domain.model.EventFeedback
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.FocusHabit
import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.RoutePoint
import com.yujian.core.domain.model.SceneSegment
import com.yujian.core.domain.model.TelemetryPoint
import com.yujian.core.domain.model.TimingFactor
import com.yujian.core.domain.model.TimingLevel
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.VisionSummary
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.core.domain.model.NextPlan
import com.yujian.core.domain.model.ReportMetric
import com.yujian.core.domain.model.ReportWin
import com.yujian.core.domain.model.TrendDirection
import com.yujian.core.domain.model.TrendSummary
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val LIST_SEPARATOR = "\u001F"
private const val FIELD_SEPARATOR = "\u001E"

object ListCodec {
    fun encode(values: List<String>): String = values.joinToString(LIST_SEPARATOR)

    fun decode(value: String): List<String> =
        if (value.isBlank()) emptyList() else value.split(LIST_SEPARATOR).filter { it.isNotBlank() }
}

object FactorCodec {
    fun encode(factors: List<TimingFactor>): String = factors.joinToString(LIST_SEPARATOR) {
        "${it.label}$FIELD_SEPARATOR${it.contribution}"
    }

    fun decode(value: String): List<TimingFactor> =
        if (value.isBlank()) {
            emptyList()
        } else {
            value.split(LIST_SEPARATOR).mapNotNull { part ->
                val index = part.lastIndexOf(FIELD_SEPARATOR)
                if (index <= 0) null else {
                    val label = part.substring(0, index)
                    val contribution = part.substring(index + 1).toDoubleOrNull() ?: 0.0
                    TimingFactor(label, contribution)
                }
            }
        }
}

@Serializable
data class MetricDto(
    val key: String,
    val label: String,
    val valueText: String,
    val deltaText: String? = null,
    val direction: String = "UNKNOWN",
)

@Serializable
data class MetricsDto(val items: List<MetricDto>)

@Serializable
data class TrendDto(
    val direction: String,
    val percentChange: Double? = null,
    val confidence: Double,
    val description: String,
)

@Serializable
data class WinDto(val title: String, val detail: String, val timestampMillis: Long? = null)

@Serializable
data class PlanDto(val ifThen: String, val practice: String, val targetText: String)

object Mappers {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun AnalyzedTrip.toTripEntity(ownerId: String = DriverProfile.DEFAULT_ID): TripEntity = TripEntity(
        id = id,
        startedAt = startedAtMillis,
        endedAt = endedAtMillis,
        source = source.name,
        distanceMeters = distanceMeters,
        durationSeconds = durationSeconds,
        avgSpeedMps = avgSpeedMps,
        maxSpeedMps = maxSpeedMps,
        eventCount = events.size,
        tailgatingCount = tailgatingCount,
        harshBrakeCount = harshBrakeCount,
        dataQualityScore = dataQuality.score,
        imuAvailable = dataQuality.imuAvailable,
        gpsAvailable = dataQuality.gpsAvailable,
        cameraAvailable = dataQuality.cameraAvailable,
        attitudeAvailable = dataQuality.attitudeAvailable,
        gpsCoverage = dataQuality.gpsCoverage,
        cameraCoverage = dataQuality.cameraCoverage,
        degradations = ListCodec.encode(dataQuality.degradations),
        laneFrameRatio = visionSummary.laneFrameRatio,
        leadFrameRatio = visionSummary.leadFrameRatio,
        medianTimeHeadway = visionSummary.medianTimeHeadwaySeconds,
        p10TimeHeadway = visionSummary.p10TimeHeadwaySeconds,
        minTimeHeadway = visionSummary.minTimeHeadwaySeconds,
        secondsBelowOne = visionSummary.secondsBelowOneSecond,
        secondsBelowSevenTenths = visionSummary.secondsBelowSevenTenths,
        maxLaneOffset = visionSummary.maxLaneOffsetMeters,
        meanLaneConfidence = visionSummary.meanLaneConfidence,
        framesAnalyzed = visionSummary.framesAnalyzed,
        videoPath = videoPath,
        notes = notes,
        eligibleFollowMs = eligibleFollowMs,
        createdAt = System.currentTimeMillis(),
        ownerId = ownerId,
    )

    fun AnalyzedTrip.toTelemetryEntities(): List<TelemetryEntity> = telemetry.map {
        TelemetryEntity(
            tripId = id,
            elapsedSeconds = it.elapsedSeconds,
            timestampMillis = it.timestampMillis,
            speedMps = it.speedMps,
            longitudinalAccel = it.longitudinalAccel,
            lateralAccel = it.lateralAccel,
            timeHeadwaySeconds = it.timeHeadwaySeconds,
            leadDistanceMeters = it.leadDistanceMeters,
            laneOffsetMeters = it.laneOffsetMeters,
            scene = it.scene.name,
        )
    }

    fun AnalyzedTrip.toRouteEntities(): List<RouteEntity> = route.mapIndexed { index, point ->
        RouteEntity(
            tripId = id,
            sequence = index,
            timestampMillis = point.timestampMillis,
            latitude = point.latitude,
            longitude = point.longitude,
            speedMps = point.speedMps,
        )
    }

    fun AnalyzedTrip.toSceneEntities(): List<SceneSegmentEntity> = sceneSegments.map {
        SceneSegmentEntity(
            tripId = id,
            startMillis = it.startMillis,
            endMillis = it.endMillis,
            scene = it.scene.name,
            confidence = it.confidence,
            isNight = it.isNight,
        )
    }

    fun DrivingEvent.toEntity(tripId: String): EventEntity = EventEntity(
        id = id,
        tripId = tripId,
        type = type.name,
        startMillis = startMillis,
        endMillis = endMillis,
        durationSeconds = durationSeconds,
        peakValue = peakValue,
        severity = severity.name,
        confidence = confidence,
        scene = scene.name,
        speedMps = speedMps,
        distanceMeters = evidence.distanceMeters,
        timeHeadwaySeconds = evidence.timeHeadwaySeconds,
        timeToCollisionSeconds = evidence.timeToCollisionSeconds,
        laneOffsetMeters = evidence.laneOffsetMeters,
        verticalRms = evidence.verticalRms,
        preEventTimeHeadway = evidence.preEventTimeHeadwaySeconds,
        postEventTimeHeadway = evidence.postEventTimeHeadwaySeconds,
        reasons = ListCodec.encode(evidence.reasons),
        headline = explanation?.headline,
        whatHappened = explanation?.whatHappened,
        why = explanation?.why,
        whatYouDid = explanation?.whatYouDid,
        nextAction = explanation?.nextAction,
        evidenceLine = explanation?.evidenceLine,
        confidenceNote = explanation?.confidenceNote,
        feedbackVerdict = feedback?.verdict?.name,
        feedbackNote = feedback?.note,
        feedbackAt = feedback?.createdAtMillis,
        corrected = corrected,
        replayEvidenceJson = replay?.encodeReplay(),
    )

    fun PromptRecord.toEntity(): PromptEntity = PromptEntity(
        id = id,
        tripId = tripId,
        eventId = eventId,
        eventType = eventType.name,
        level = level.name,
        action = action.name,
        channel = channel.name,
        message = message,
        decidedAtMillis = decidedAtMillis,
        reason = reason,
        factors = FactorCodec.encode(factors),
        feedbackVerdict = feedback?.verdict?.name,
        feedbackAt = feedback?.createdAtMillis,
    )

    fun TripWithDetails.toDomain(): AnalyzedTrip {
        val trip = this.trip
        val events = this.events.map { it.toDomain() }.sortedBy { it.startMillis }
        val sceneSegments = this.scenes.map {
            SceneSegment(
                startMillis = it.startMillis,
                endMillis = it.endMillis,
                scene = enumOr(RoadScene.UNKNOWN, it.scene),
                confidence = it.confidence,
                isNight = it.isNight,
            )
        }.sortedBy { it.startMillis }
        val telemetry = this.telemetry.map {
            TelemetryPoint(
                timestampMillis = it.timestampMillis,
                elapsedSeconds = it.elapsedSeconds,
                speedMps = it.speedMps,
                longitudinalAccel = it.longitudinalAccel,
                lateralAccel = it.lateralAccel,
                timeHeadwaySeconds = it.timeHeadwaySeconds,
                leadDistanceMeters = it.leadDistanceMeters,
                laneOffsetMeters = it.laneOffsetMeters,
                scene = enumOr(RoadScene.UNKNOWN, it.scene),
            )
        }.sortedBy { it.elapsedSeconds }
        val route = this.route.sortedBy { it.sequence }.map {
            RoutePoint(it.timestampMillis, it.latitude, it.longitude, it.speedMps)
        }
        return AnalyzedTrip(
            id = trip.id,
            startedAtMillis = trip.startedAt,
            endedAtMillis = trip.endedAt,
            source = enumOr(TripSource.REAL, trip.source),
            distanceMeters = trip.distanceMeters,
            durationSeconds = trip.durationSeconds,
            avgSpeedMps = trip.avgSpeedMps,
            maxSpeedMps = trip.maxSpeedMps,
            events = events,
            telemetry = telemetry,
            route = route,
            sceneSegments = sceneSegments,
            visionSummary = VisionSummary(
                laneFrameRatio = trip.laneFrameRatio,
                leadFrameRatio = trip.leadFrameRatio,
                medianTimeHeadwaySeconds = trip.medianTimeHeadway,
                p10TimeHeadwaySeconds = trip.p10TimeHeadway,
                minTimeHeadwaySeconds = trip.minTimeHeadway,
                secondsBelowOneSecond = trip.secondsBelowOne,
                secondsBelowSevenTenths = trip.secondsBelowSevenTenths,
                maxLaneOffsetMeters = trip.maxLaneOffset,
                meanLaneConfidence = trip.meanLaneConfidence,
                framesAnalyzed = trip.framesAnalyzed,
            ),
            dataQuality = DataQuality(
                imuAvailable = trip.imuAvailable,
                gpsAvailable = trip.gpsAvailable,
                cameraAvailable = trip.cameraAvailable,
                attitudeAvailable = trip.attitudeAvailable,
                gpsCoverage = trip.gpsCoverage,
                cameraCoverage = trip.cameraCoverage,
                score = trip.dataQualityScore,
                degradations = ListCodec.decode(trip.degradations),
            ),
            videoPath = trip.videoPath,
            notes = trip.notes,
            eligibleFollowMs = trip.eligibleFollowMs,
        )
    }

    fun EventEntity.toDomain(): DrivingEvent = DrivingEvent(
        id = id,
        type = enumOr(EventType.TAILGATING, type),
        startMillis = startMillis,
        endMillis = endMillis,
        durationSeconds = durationSeconds,
        peakValue = peakValue,
        severity = enumOr(EventSeverity.MILD, severity),
        confidence = confidence,
        scene = enumOr(RoadScene.UNKNOWN, scene),
        speedMps = speedMps,
        evidence = EventEvidence(
            peakValue = peakValue,
            durationSeconds = durationSeconds,
            speedMps = speedMps,
            distanceMeters = distanceMeters,
            timeHeadwaySeconds = timeHeadwaySeconds,
            timeToCollisionSeconds = timeToCollisionSeconds,
            laneOffsetMeters = laneOffsetMeters,
            verticalRms = verticalRms,
            preEventTimeHeadwaySeconds = preEventTimeHeadway,
            postEventTimeHeadwaySeconds = postEventTimeHeadway,
            reasons = ListCodec.decode(reasons),
        ),
        explanation = if (headline != null) {
            EventExplanation(
                headline = headline,
                whatHappened = whatHappened.orEmpty(),
                why = why.orEmpty(),
                whatYouDid = whatYouDid.orEmpty(),
                nextAction = nextAction.orEmpty(),
                evidenceLine = evidenceLine.orEmpty(),
                confidenceNote = confidenceNote,
            )
        } else {
            null
        },
        feedback = feedbackVerdict?.let {
            EventFeedback(
                verdict = enumOr(FeedbackVerdict.RIGHT, it),
                note = feedbackNote,
                createdAtMillis = feedbackAt ?: 0L,
            )
        },
        corrected = corrected,
        replay = replayEvidenceJson?.let(::decodeReplay),
    )

    fun PromptEntity.toDomain(): PromptRecord = PromptRecord(
        id = id,
        tripId = tripId,
        eventId = eventId,
        eventType = enumOr(EventType.TAILGATING, eventType),
        level = enumOr(TimingLevel.L0, level),
        action = enumOr(PromptAction.DEFER, action),
        channel = enumOr(PromptChannel.CARD, channel),
        message = message,
        decidedAtMillis = decidedAtMillis,
        reason = reason,
        factors = FactorCodec.decode(factors),
        feedback = feedbackVerdict?.let {
            EventFeedback(enumOr(FeedbackVerdict.RIGHT, it), null, feedbackAt ?: 0L)
        },
    )

    fun WeeklyReport.toEntity(ownerId: String = DriverProfile.DEFAULT_ID): WeeklyReportEntity = WeeklyReportEntity(
        ownerId = ownerId,
        weekStartEpochDay = weekStartEpochDay,
        weekEndEpochDay = weekEndEpochDay,
        generatedAtMillis = generatedAtMillis,
        focusHabit = focusHabit.name,
        headline = headline,
        summary = summary,
        metricsJson = json.encodeToString(
            MetricsDto(metrics.map { MetricDto(it.key, it.label, it.valueText, it.deltaText, it.direction.name) }),
        ),
        trendJson = json.encodeToString(
            TrendDto(trend.direction.name, trend.percentChange, trend.confidence, trend.description),
        ),
        winJson = json.encodeToString(WinDto(win.title, win.detail, win.timestampMillis)),
        nextPlanJson = json.encodeToString(PlanDto(nextPlan.ifThen, nextPlan.practice, nextPlan.targetText)),
        totalDistanceKm = totalDistanceKm,
        tripCount = tripCount,
        quietPromptCount = quietPromptCount,
        acceptedPromptRate = acceptedPromptRate,
        confidence = confidence,
        isBaseline = isBaseline,
        shareText = shareText,
    )

    fun WeeklyReportEntity.toDomain(): WeeklyReport {
        val metrics = runCatching { json.decodeFromString<MetricsDto>(metricsJson).items }.getOrDefault(emptyList())
            .map {
                ReportMetric(
                    key = it.key,
                    label = it.label,
                    valueText = it.valueText,
                    deltaText = it.deltaText,
                    direction = enumOr(TrendDirection.UNKNOWN, it.direction),
                )
            }
        val trend = runCatching { json.decodeFromString<TrendDto>(trendJson) }.getOrNull()
        val win = runCatching { json.decodeFromString<WinDto>(winJson) }.getOrNull()
        val plan = runCatching { json.decodeFromString<PlanDto>(nextPlanJson) }.getOrNull()
        return WeeklyReport(
            weekStartEpochDay = weekStartEpochDay,
            weekEndEpochDay = weekEndEpochDay,
            generatedAtMillis = generatedAtMillis,
            focusHabit = enumOr(HabitType.TAILGATING, focusHabit),
            headline = headline,
            summary = summary,
            metrics = metrics,
            trend = TrendSummary(
                direction = enumOr(TrendDirection.UNKNOWN, trend?.direction ?: "UNKNOWN"),
                percentChange = trend?.percentChange,
                confidence = trend?.confidence ?: 0.0,
                description = trend?.description ?: "",
            ),
            win = ReportWin(win?.title ?: "", win?.detail ?: "", win?.timestampMillis),
            nextPlan = NextPlan(plan?.ifThen ?: "", plan?.practice ?: "", plan?.targetText ?: ""),
            totalDistanceKm = totalDistanceKm,
            tripCount = tripCount,
            quietPromptCount = quietPromptCount,
            acceptedPromptRate = acceptedPromptRate,
            confidence = confidence,
            isBaseline = isBaseline,
            shareText = shareText,
        )
    }

    fun FocusHabit.toEntity(ownerId: String = DriverProfile.DEFAULT_ID): FocusHabitEntity = FocusHabitEntity(
        ownerId = ownerId,
        type = type.name,
        startedAtMillis = startedAtMillis,
        targetText = targetText,
        practiceText = practiceText,
        baselineRatePer100Km = baselineRatePer100Km,
        targetRatePer100Km = targetRatePer100Km,
    )

    fun FocusHabitEntity.toDomain(): FocusHabit = FocusHabit(
        type = enumOr(HabitType.TAILGATING, type),
        startedAtMillis = startedAtMillis,
        targetText = targetText,
        practiceText = practiceText,
        baselineRatePer100Km = baselineRatePer100Km,
        targetRatePer100Km = targetRatePer100Km,
    )

    private inline fun <reified T : Enum<T>> enumOr(fallback: T, name: String): T =
        runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
}
