package com.yujian.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface TripDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrip(trip: TripEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTelemetry(points: List<TelemetryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoute(points: List<RouteEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertScenes(scenes: List<SceneSegmentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvents(events: List<EventEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPrompts(prompts: List<PromptEntity>)

    @Query("DELETE FROM trip_telemetry WHERE tripId = :tripId")
    suspend fun deleteTelemetry(tripId: String)

    @Query("DELETE FROM trip_route WHERE tripId = :tripId")
    suspend fun deleteRoute(tripId: String)

    @Query("DELETE FROM trip_scenes WHERE tripId = :tripId")
    suspend fun deleteScenes(tripId: String)

    @Query("DELETE FROM events WHERE tripId = :tripId")
    suspend fun deleteEvents(tripId: String)

    @Query("DELETE FROM prompts WHERE tripId = :tripId")
    suspend fun deletePrompts(tripId: String)

    @Transaction
    suspend fun insertFull(
        trip: TripEntity,
        telemetry: List<TelemetryEntity>,
        route: List<RouteEntity>,
        scenes: List<SceneSegmentEntity>,
        events: List<EventEntity>,
        prompts: List<PromptEntity>,
    ) {
        deletePrompts(trip.id)
        deleteEvents(trip.id)
        deleteScenes(trip.id)
        deleteRoute(trip.id)
        deleteTelemetry(trip.id)
        insertTrip(trip)
        insertTelemetry(telemetry)
        insertRoute(route)
        insertScenes(scenes)
        insertEvents(events)
        insertPrompts(prompts)
    }

    @Transaction
    @Query("SELECT * FROM trips WHERE id = :tripId")
    suspend fun loadTrip(tripId: String): TripWithDetails?

    @Transaction
    @Query("SELECT * FROM trips ORDER BY endedAt DESC")
    suspend fun loadAllTrips(): List<TripWithDetails>

    @Transaction
    @Query("SELECT * FROM trips WHERE endedAt >= :sinceMillis ORDER BY endedAt DESC")
    suspend fun loadTripsSince(sinceMillis: Long): List<TripWithDetails>

    @Transaction
    @Query("SELECT * FROM trips WHERE source = :source AND endedAt >= :sinceMillis ORDER BY endedAt DESC")
    suspend fun loadSourceSince(source: String, sinceMillis: Long): List<TripWithDetails>

    @Query("SELECT endedAt FROM trips WHERE source = :source AND endedAt < :before ORDER BY endedAt DESC")
    suspend fun sourceEndDates(source: String, before: Long): List<Long>

    @Query("SELECT EXISTS(SELECT 1 FROM trips WHERE source = :source)")
    suspend fun hasSource(source: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM trips WHERE id = :id)")
    suspend fun containsTrip(id: String): Boolean

    @Transaction
    suspend fun insertReplayIfAbsent(trip: TripEntity, events: List<EventEntity>, prompts: List<PromptEntity>) {
        if (!containsTrip(trip.id)) {
            insertFull(trip, emptyList(), emptyList(), emptyList(), events, prompts)
        }
    }

    @Transaction
    @Query("SELECT * FROM trips WHERE source = :source ORDER BY endedAt DESC")
    suspend fun loadTripsBySource(source: String): List<TripWithDetails>

    @Query("SELECT * FROM trips ORDER BY endedAt DESC LIMIT :limit")
    fun observeRecentTrips(limit: Int): Flow<List<TripEntity>>

    @Query("SELECT * FROM trips WHERE id = :tripId")
    fun observeTrip(tripId: String): Flow<TripEntity?>

    @Query("SELECT COUNT(*) FROM trips")
    suspend fun countTrips(): Int

    @Query("SELECT COUNT(*) FROM trips WHERE source IN ('DEMO', 'PREVIEW')")
    suspend fun countDemoTrips(): Int

    @Query("DELETE FROM trips WHERE id = :tripId")
    suspend fun deleteTrip(tripId: String)

    @Query("DELETE FROM trips WHERE source IN ('DEMO', 'PREVIEW')")
    suspend fun deleteDemoTrips()

    @Query("DELETE FROM trips")
    suspend fun deleteAllTrips()

    @Query(
        "UPDATE events SET feedbackVerdict = :verdict, feedbackNote = :note, feedbackAt = :at, " +
            "corrected = :corrected WHERE id = :eventId",
    )
    suspend fun updateEventFeedback(
        eventId: String,
        verdict: String,
        note: String?,
        at: Long,
        corrected: Boolean,
    )

    @Query("UPDATE prompts SET feedbackVerdict = :verdict, feedbackAt = :at WHERE eventId = :eventId")
    suspend fun updatePromptFeedbackForEvent(eventId: String, verdict: String, at: Long)

    @Transaction
    suspend fun recordFeedback(eventId: String, verdict: String, note: String?, at: Long, corrected: Boolean) {
        updateEventFeedback(eventId, verdict, note, at, corrected)
        updatePromptFeedbackForEvent(eventId, verdict, at)
    }

    @Query("UPDATE prompts SET feedbackVerdict = :verdict, feedbackAt = :at WHERE id = :promptId")
    suspend fun updatePromptFeedback(promptId: String, verdict: String, at: Long)

    @Query("SELECT * FROM prompts WHERE tripId = :tripId ORDER BY decidedAtMillis ASC")
    suspend fun loadPrompts(tripId: String): List<PromptEntity>
}

@Dao
interface WeeklyReportDao {
    @Upsert
    suspend fun upsert(report: WeeklyReportEntity)

    @Query("SELECT * FROM weekly_reports ORDER BY weekStartEpochDay DESC LIMIT 1")
    suspend fun latest(): WeeklyReportEntity?

    @Query("SELECT * FROM weekly_reports WHERE weekStartEpochDay = :weekStart")
    suspend fun byWeek(weekStart: Long): WeeklyReportEntity?

    @Query("SELECT * FROM weekly_reports ORDER BY weekStartEpochDay DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<WeeklyReportEntity>>

    @Query("DELETE FROM weekly_reports")
    suspend fun clearAll()
}

@Dao
interface FocusHabitDao {
    @Upsert
    suspend fun upsert(focus: FocusHabitEntity)

    @Query("SELECT * FROM focus_habit WHERE id = 1")
    suspend fun current(): FocusHabitEntity?

    @Query("DELETE FROM focus_habit")
    suspend fun clear()
}
