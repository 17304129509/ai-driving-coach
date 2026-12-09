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
import com.yujian.core.data.replay.readRoadReplay
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TripSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.InputStream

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
) {
    val durationMinutes: Int get() = (durationSeconds / 60.0).toInt()
}

private fun TripEntity.toSummary(): TripSummary = TripSummary(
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
)

class TripRepository(
    private val dao: TripDao,
) {
    fun observeRecentTrips(limit: Int = 5): Flow<List<TripSummary>> =
        dao.observeRecentTrips(limit).map { trips -> trips.map { it.toSummary() } }

    fun observeTripEntity(tripId: String): Flow<TripEntity?> = dao.observeTrip(tripId)

    suspend fun getTrip(tripId: String): AnalyzedTrip? = dao.loadTrip(tripId)?.toDomain()

    suspend fun getTripsSince(sinceMillis: Long): List<AnalyzedTrip> =
        dao.loadTripsSince(sinceMillis).map { it.toDomain() }

    suspend fun getAllTrips(): List<AnalyzedTrip> = dao.loadAllTrips().map { it.toDomain() }

    suspend fun getDemoTrips(): List<AnalyzedTrip> = dao.loadTripsBySource("DEMO").map { it.toDomain() }

    suspend fun defaultStatsSource(): TripSource =
        if (dao.hasSource(TripSource.REAL.name) || !dao.hasSource(TripSource.DEMO.name)) TripSource.REAL
        else TripSource.DEMO

    suspend fun importRoadReplay(stream: InputStream, now: Long = System.currentTimeMillis()): String {
        val replay = readRoadReplay(stream, now)
        val trip = replay.trip
        dao.insertReplayIfAbsent(trip.toTripEntity(), trip.events.map { it.toEntity(trip.id) },
            replay.prompts.map { it.toEntity() })
        return trip.id
    }

    suspend fun saveTrip(trip: AnalyzedTrip, prompts: List<PromptRecord>) {
        dao.insertFull(
            trip = trip.toTripEntity(),
            telemetry = trip.toTelemetryEntities(),
            route = trip.toRouteEntities(),
            scenes = trip.toSceneEntities(),
            events = trip.events.map { it.toEntity(trip.id) },
            prompts = prompts.map { it.toEntity() },
        )
    }

    suspend fun saveTrips(trips: List<AnalyzedTrip>, prompts: Map<String, List<PromptRecord>> = emptyMap()) {
        trips.forEach { trip -> saveTrip(trip, prompts[trip.id].orEmpty()) }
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

    suspend fun deleteTrip(tripId: String) = dao.deleteTrip(tripId)

    suspend fun deleteDemoTrips() = dao.deleteDemoTrips()

    suspend fun deleteAll() = dao.deleteAllTrips()

    suspend fun countTrips(): Int = dao.countTrips()

    suspend fun countDemoTrips(): Int = dao.countDemoTrips()

    suspend fun getPromptRecords(tripId: String): List<PromptRecord> =
        dao.loadPrompts(tripId).map { it.toDomain() }

    suspend fun getTripWithPrompts(tripId: String): Pair<AnalyzedTrip, List<PromptRecord>>? {
        val details: TripWithDetails = dao.loadTrip(tripId) ?: return null
        return details.toDomain() to details.prompts.map { it.toDomain() }
    }

    /**
     * Human-readable JSON export. Raw video and 50 Hz sensor samples are deliberately
     * not included; the export contains trips, events and feedback so the user owns
     * the interpretation, not a surveillance archive.
     */
    suspend fun exportJson(nowMillis: Long = System.currentTimeMillis()): String {
        val trips = getAllTrips()
        val root = buildJsonObject {
            put("app", "驭见")
            put("formatVersion", 1)
            put("exportedAtMillis", nowMillis)
            putJsonArray("trips") {
                trips.forEach { trip ->
                    addJsonObject {
                        put("id", trip.id)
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
