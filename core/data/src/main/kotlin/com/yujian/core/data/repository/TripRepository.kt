package com.yujian.core.data.repository

import com.yujian.core.data.db.Mappers.toDomain
import com.yujian.core.data.db.Mappers.toEntity
import com.yujian.core.data.db.Mappers.toRouteEntities
import com.yujian.core.data.db.Mappers.toSceneEntities
import com.yujian.core.data.db.Mappers.toTelemetryEntities
import com.yujian.core.data.db.Mappers.toTripEntity
import com.yujian.core.data.db.PromptEntity
import com.yujian.core.data.db.TripDao
import com.yujian.core.data.db.TripEntity
import com.yujian.core.data.db.TripWithDetails
import com.yujian.core.data.replay.RoadReplayValidationException
import com.yujian.core.data.replay.readRoadReplay
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TripSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId

data class TripSummary(
    val id: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val distanceKm: Double,
    val durationSeconds: Double,
    val eventCount: Int,
    val tailgatingCount: Int,
    val harshBrakeCount: Int,
    val source: TripSource,
    val dataQualityScore: Double,
    val hasVideo: Boolean,
    val ownerId: String = DriverProfile.DEFAULT_ID,
    val imuAvailable: Boolean = false,
    val gpsAvailable: Boolean = false,
    val cameraAvailable: Boolean = false,
    val eventTypes: Set<EventType> = emptySet(),
    /** Imported replay title / optional note; useful for trip-list search. */
    val notes: String? = null,
) {
    val durationMinutes: Int get() = (durationSeconds / 60.0).toInt()
}

data class TodaySummary(
    val tripCount: Int,
    val distanceMeters: Double,
    val eventCount: Int,
)

sealed interface RoadReplayImportResult {
    data class Imported(val tripId: String) : RoadReplayImportResult
    data class Existing(val tripId: String) : RoadReplayImportResult
    data class Invalid(val field: String, val reason: String) : RoadReplayImportResult
}

private fun TripEntity.toSummary(eventTypes: Set<EventType> = emptySet()): TripSummary = TripSummary(
    id = id,
    startedAtMillis = startedAt,
    endedAtMillis = endedAt,
    distanceKm = distanceMeters / 1000.0,
    durationSeconds = durationSeconds,
    eventCount = eventCount,
    tailgatingCount = tailgatingCount,
    harshBrakeCount = harshBrakeCount,
    source = runCatching { TripSource.valueOf(source) }.getOrDefault(TripSource.REAL),
    dataQualityScore = dataQualityScore,
    hasVideo = !videoPath.isNullOrBlank(),
    ownerId = ownerId,
    imuAvailable = imuAvailable,
    gpsAvailable = gpsAvailable,
    cameraAvailable = cameraAvailable,
    eventTypes = eventTypes,
    notes = notes,
)

class TripRepository(
    private val dao: TripDao,
) {
    fun observeRecentTrips(
        limit: Int = 5,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): Flow<List<TripSummary>> =
        dao.observeRecentTrips(ownerId, limit).map { trips -> trips.map { it.toSummary() } }

    /** Ordered trip list for one driver, including the types of events in each trip. */
    fun observeTrips(ownerId: String = DriverProfile.DEFAULT_ID): Flow<List<TripSummary>> =
        combine(
            dao.observeTrips(ownerId),
            dao.observeEventTypes(ownerId),
        ) { trips, eventTypes ->
            val typesByTrip = eventTypes.groupBy({ it.tripId }, { it.type })
            trips.map { trip ->
                val types = typesByTrip[trip.id].orEmpty().mapNotNull { type ->
                    runCatching { EventType.valueOf(type) }.getOrNull()
                }.toSet()
                trip.toSummary(types)
            }
        }

    fun observeTripEntity(
        tripId: String,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): Flow<TripEntity?> = dao.observeTrip(tripId, ownerId)

    suspend fun getTrip(tripId: String, ownerId: String = DriverProfile.DEFAULT_ID): AnalyzedTrip? =
        dao.loadTrip(tripId, ownerId)?.toDomain()

    suspend fun getTripsSince(
        sinceMillis: Long,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): List<AnalyzedTrip> = dao.loadTripsSince(ownerId, sinceMillis).map { it.toDomain() }

    suspend fun getAllTrips(ownerId: String = DriverProfile.DEFAULT_ID): List<AnalyzedTrip> =
        dao.loadAllTrips(ownerId).map { it.toDomain() }

    suspend fun getDemoTrips(ownerId: String = DriverProfile.DEFAULT_ID): List<AnalyzedTrip> =
        dao.loadTripsBySource(ownerId, "DEMO").map { it.toDomain() }

    suspend fun defaultStatsSource(ownerId: String = DriverProfile.DEFAULT_ID): TripSource =
        if (dao.hasSource(ownerId, TripSource.REAL.name) || !dao.hasSource(ownerId, TripSource.DEMO.name)) {
            TripSource.REAL
        } else {
            TripSource.DEMO
        }

    suspend fun importRoadReplayResult(
        stream: InputStream,
        now: Long = System.currentTimeMillis(),
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): RoadReplayImportResult {
        if (ownerId.isBlank()) {
            return RoadReplayImportResult.Invalid("ownerId", "请先创建驾驶员档案")
        }
        val replay = try {
            readRoadReplay(stream, now, ownerId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RoadReplayValidationException) {
            return RoadReplayImportResult.Invalid(error.field, error.message ?: "回放文件字段无效")
        } catch (error: Exception) {
            return RoadReplayImportResult.Invalid("file", error.message ?: "回放文件无法读取")
        }
        val trip = replay.trip
        val inserted = try {
            dao.insertReplayIfAbsent(
                trip.toTripEntity(ownerId),
                trip.events.map { it.toEntity(trip.id) },
                replay.prompts.map { it.toEntity() },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return RoadReplayImportResult.Invalid("file", error.message ?: "回放记录保存失败")
        }
        return if (inserted) {
            RoadReplayImportResult.Imported(trip.id)
        } else {
            RoadReplayImportResult.Existing(trip.id)
        }
    }

    /**
     * Legacy import API. Duplicate files return the existing id; invalid files throw
     * [RoadReplayValidationException] with the failing field.
     */
    suspend fun importRoadReplay(stream: InputStream, now: Long = System.currentTimeMillis()): String =
        when (val result = importRoadReplayResult(stream, now)) {
            is RoadReplayImportResult.Imported -> result.tripId
            is RoadReplayImportResult.Existing -> result.tripId
            is RoadReplayImportResult.Invalid -> throw RoadReplayValidationException(result.field, result.reason)
        }

    suspend fun saveTrip(
        trip: AnalyzedTrip,
        prompts: List<PromptRecord>,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ) {
        dao.insertFull(
            trip = trip.toTripEntity(ownerId),
            telemetry = trip.toTelemetryEntities(),
            route = trip.toRouteEntities(),
            scenes = trip.toSceneEntities(),
            events = trip.events.map { it.toEntity(trip.id) },
            prompts = prompts.map { it.toEntity() },
        )
    }

    suspend fun saveTrips(
        trips: List<AnalyzedTrip>,
        prompts: Map<String, List<PromptRecord>> = emptyMap(),
        ownerId: String = DriverProfile.DEFAULT_ID,
    ) {
        trips.forEach { trip -> saveTrip(trip, prompts[trip.id].orEmpty(), ownerId) }
    }

    suspend fun submitEventFeedback(
        eventId: String,
        verdict: FeedbackVerdict,
        note: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        dao.recordFeedback(
            eventId = eventId,
            verdict = verdict.name,
            note = note,
            at = nowMillis,
            corrected = verdict.disputesEvidence,
        )
    }

    suspend fun submitPromptFeedback(
        promptId: String,
        verdict: FeedbackVerdict,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        dao.updatePromptFeedback(promptId, verdict.name, nowMillis)
    }

    suspend fun deleteTrip(tripId: String, ownerId: String? = null) =
        dao.deleteTrip(tripId, ownerId ?: DriverProfile.DEFAULT_ID)

    suspend fun updateTripVideoPath(tripId: String, videoPath: String?) =
        dao.updateTripVideoPath(tripId, videoPath)

    suspend fun deleteDemoTrips(ownerId: String = DriverProfile.DEFAULT_ID) = dao.deleteDemoTrips(ownerId)

    suspend fun deleteAll() = dao.deleteAllTrips()

    suspend fun deleteAllForOwner(ownerId: String) = dao.deleteTripsForOwner(ownerId)

    suspend fun countTrips(ownerId: String = DriverProfile.DEFAULT_ID): Int = dao.countTrips(ownerId)

    suspend fun countDemoTrips(ownerId: String = DriverProfile.DEFAULT_ID): Int = dao.countDemoTrips(ownerId)

    suspend fun getPromptRecords(tripId: String): List<PromptRecord> =
        dao.loadPrompts(tripId).map { it.toDomain() }

    suspend fun getTripWithPrompts(
        tripId: String,
        ownerId: String? = null,
    ): Pair<AnalyzedTrip, List<PromptRecord>>? {
        val details: TripWithDetails = dao.loadTrip(tripId, ownerId ?: DriverProfile.DEFAULT_ID) ?: return null
        return details.toDomain() to details.prompts.map { it.toDomain() }
    }

    /**
     * Real trips owned by [ownerId] that ended during the local calendar day
     * containing [nowMillis]. The day boundary uses the device time zone.
     */
    suspend fun todaySummary(
        ownerId: String = DriverProfile.DEFAULT_ID,
        nowMillis: Long = System.currentTimeMillis(),
    ): TodaySummary {
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val startMillis = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMillis = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val row = dao.todayAggregate(ownerId, startMillis, endMillis)
        return TodaySummary(
            tripCount = row.tripCount,
            distanceMeters = row.distanceMeters,
            eventCount = row.eventCount,
        )
    }

    /**
     * Human-readable JSON export. Raw video and 50 Hz sensor samples are deliberately
     * not included; the export contains trips, events and feedback so the user owns
     * the interpretation, not a surveillance archive.
     *
     * [ownerId] null exports every driver (legacy behavior); non-null exports only
     * that driver. The existing JSON shape is preserved, with an additive ownerId.
     */
    suspend fun exportJson(
        nowMillis: Long = System.currentTimeMillis(),
        ownerId: String? = null,
    ): String {
        val details = if (ownerId == null) dao.loadAllTrips() else dao.loadAllTrips(ownerId)
        val trips = details.map { it.toDomain() to it.trip.ownerId }
        val root = buildJsonObject {
            put("app", "驭见")
            put("formatVersion", 1)
            put("exportedAtMillis", nowMillis)
            putJsonArray("trips") {
                trips.forEach { (trip, tripOwnerId) ->
                    addJsonObject {
                        put("id", trip.id)
                        put("ownerId", tripOwnerId)
                        put("startedAtMillis", trip.startedAtMillis)
                        put("endedAtMillis", trip.endedAtMillis)
                        put("source", trip.source.name)
                        if (trip.source == TripSource.PUBLIC_REPLAY) {
                            put("title", trip.notes)
                            put("eligibleFollowMs", trip.eligibleFollowMs)
                        }
                        put("distanceMeters", trip.distanceMeters)
                        put("durationSeconds", trip.durationSeconds)
                        put("maxSpeedMps", trip.maxSpeedMps)
                        put("dataQuality", trip.dataQuality.score)
                        putJsonArray("scenes") {
                            trip.sceneSegments.forEach { scene ->
                                addJsonObject {
                                    put("startMillis", scene.startMillis)
                                    put("endMillis", scene.endMillis)
                                    put("scene", scene.scene.name)
                                    put("confidence", scene.confidence)
                                }
                            }
                        }
                        putJsonArray("events") {
                            trip.events.forEach { event ->
                                addJsonObject {
                                    put("id", event.id)
                                    put("type", event.type.name)
                                    put("startMillis", event.startMillis)
                                    put("endMillis", event.endMillis)
                                    put("scene", event.scene.name)
                                    put("peakValue", event.peakValue)
                                    put("severity", event.severity.name)
                                    put("confidence", event.confidence)
                                    put("corrected", event.corrected)
                                    event.explanation?.let { explanation ->
                                        put("headline", explanation.headline)
                                        put("whatHappened", explanation.whatHappened)
                                        put("why", explanation.why)
                                        put("whatYouDid", explanation.whatYouDid)
                                        put("nextAction", explanation.nextAction)
                                    }
                                    event.feedback?.let { feedback ->
                                        put("feedback", feedback.verdict.name)
                                        feedback.note?.let { put("feedbackNote", it) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), root)
    }
}

fun TripWithDetails.promptEntities(): List<PromptEntity> = prompts
