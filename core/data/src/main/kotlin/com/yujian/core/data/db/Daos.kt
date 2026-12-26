package com.yujian.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.yujian.core.domain.model.DriverProfile
import kotlinx.coroutines.flow.Flow

data class TodayAggregate(
    val tripCount: Int,
    val distanceMeters: Double,
    val eventCount: Int,
)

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

    @Query("UPDATE trips SET videoPath = :videoPath WHERE id = :tripId")
    suspend fun updateTripVideoPath(tripId: String, videoPath: String?)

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

    // ---- Owner-aware trip reads -------------------------------------------------

    @Transaction
    @Query("SELECT * FROM trips WHERE id = :tripId AND ownerId = :ownerId")
    suspend fun loadTrip(tripId: String, ownerId: String): TripWithDetails?

    /** Legacy default-owner overload. */
    @Transaction
    suspend fun loadTrip(tripId: String): TripWithDetails? = loadTrip(tripId, DriverProfile.DEFAULT_ID)

    @Transaction
    @Query("SELECT * FROM trips ORDER BY endedAt DESC")
    suspend fun loadAllTrips(): List<TripWithDetails>

    @Transaction
    @Query("SELECT * FROM trips WHERE ownerId = :ownerId ORDER BY endedAt DESC")
    suspend fun loadAllTrips(ownerId: String): List<TripWithDetails>

    @Transaction
    @Query("SELECT * FROM trips WHERE ownerId = :ownerId AND endedAt >= :sinceMillis ORDER BY endedAt DESC")
    suspend fun loadTripsSince(ownerId: String, sinceMillis: Long): List<TripWithDetails>

    /** Legacy default-owner overload. */
    @Transaction
    suspend fun loadTripsSince(sinceMillis: Long): List<TripWithDetails> =
        loadTripsSince(DriverProfile.DEFAULT_ID, sinceMillis)

    @Transaction
    @Query(
        "SELECT * FROM trips WHERE ownerId = :ownerId AND source = :source " +
            "AND endedAt >= :sinceMillis ORDER BY endedAt DESC",
    )
    suspend fun loadSourceSince(ownerId: String, source: String, sinceMillis: Long): List<TripWithDetails>

    /** Legacy default-owner overload. */
    @Transaction
    suspend fun loadSourceSince(source: String, sinceMillis: Long): List<TripWithDetails> =
        loadSourceSince(DriverProfile.DEFAULT_ID, source, sinceMillis)

    @Query("SELECT endedAt FROM trips WHERE ownerId = :ownerId AND source = :source AND endedAt < :before ORDER BY endedAt DESC")
    suspend fun sourceEndDates(ownerId: String, source: String, before: Long): List<Long>

    /** Legacy default-owner overload. */
    suspend fun sourceEndDates(source: String, before: Long): List<Long> =
        sourceEndDates(DriverProfile.DEFAULT_ID, source, before)

    @Query("SELECT EXISTS(SELECT 1 FROM trips WHERE ownerId = :ownerId AND source = :source)")
    suspend fun hasSource(ownerId: String, source: String): Boolean

    /** Legacy default-owner overload. */
    suspend fun hasSource(source: String): Boolean = hasSource(DriverProfile.DEFAULT_ID, source)

    @Query("SELECT EXISTS(SELECT 1 FROM trips WHERE id = :id AND ownerId = :ownerId)")
    suspend fun containsTrip(id: String, ownerId: String): Boolean

    /** Legacy default-owner overload. */
    suspend fun containsTrip(id: String): Boolean = containsTrip(id, DriverProfile.DEFAULT_ID)

    @Query("SELECT EXISTS(SELECT 1 FROM trips WHERE id = :id)")
    suspend fun containsAnyTrip(id: String): Boolean

    /**
     * Inserts a replay only when its id does not exist yet. Returns true when a new
     * trip was inserted; false for a duplicate, leaving the existing feedback intact.
     */
    @Transaction
    suspend fun insertReplayIfAbsent(trip: TripEntity, events: List<EventEntity>, prompts: List<PromptEntity>): Boolean {
        // Trip ids are the primary key and replay ids embed the owner, so a global
        // existence check also prevents one driver's import from replacing another's.
        if (containsAnyTrip(trip.id)) return false
        insertFull(trip, emptyList(), emptyList(), emptyList(), events, prompts)
        return true
    }

    @Transaction
    @Query("SELECT * FROM trips WHERE ownerId = :ownerId AND source = :source ORDER BY endedAt DESC")
    suspend fun loadTripsBySource(ownerId: String, source: String): List<TripWithDetails>

    /** Legacy default-owner overload. */
    @Transaction
    suspend fun loadTripsBySource(source: String): List<TripWithDetails> =
        loadTripsBySource(DriverProfile.DEFAULT_ID, source)

    @Query("SELECT * FROM trips WHERE ownerId = :ownerId ORDER BY endedAt DESC LIMIT :limit")
    fun observeRecentTrips(ownerId: String, limit: Int): Flow<List<TripEntity>>

    /** Legacy default-owner overload. */
    fun observeRecentTrips(limit: Int): Flow<List<TripEntity>> =
        observeRecentTrips(DriverProfile.DEFAULT_ID, limit)

    @Query("SELECT * FROM trips WHERE ownerId = :ownerId ORDER BY endedAt DESC")
    fun observeTrips(ownerId: String): Flow<List<TripEntity>>

    @Query(
        "SELECT DISTINCT events.tripId AS tripId, events.type AS type FROM events " +
            "INNER JOIN trips ON trips.id = events.tripId WHERE trips.ownerId = :ownerId",
    )
    fun observeEventTypes(ownerId: String): Flow<List<TripEventType>>

    @Query("SELECT * FROM trips WHERE id = :tripId AND ownerId = :ownerId")
    fun observeTrip(tripId: String, ownerId: String): Flow<TripEntity?>

    /** Legacy default-owner overload. */
    fun observeTrip(tripId: String): Flow<TripEntity?> = observeTrip(tripId, DriverProfile.DEFAULT_ID)

    @Query("SELECT COUNT(*) FROM trips WHERE ownerId = :ownerId")
    suspend fun countTrips(ownerId: String): Int

    /** Legacy default-owner overload. */
    suspend fun countTrips(): Int = countTrips(DriverProfile.DEFAULT_ID)

    @Query("SELECT COUNT(*) FROM trips WHERE ownerId = :ownerId AND videoPath IS NOT NULL AND videoPath != ''")
    suspend fun countTripsWithVideo(ownerId: String): Int

    @Query("SELECT COUNT(*) FROM trips WHERE ownerId = :ownerId AND source IN ('DEMO', 'PREVIEW')")
    suspend fun countDemoTrips(ownerId: String): Int

    /** Legacy default-owner overload. */
    suspend fun countDemoTrips(): Int = countDemoTrips(DriverProfile.DEFAULT_ID)

    @Query(
        "SELECT COUNT(*) AS tripCount, COALESCE(SUM(distanceMeters), 0.0) AS distanceMeters, " +
            "COALESCE(SUM(eventCount), 0) AS eventCount FROM trips " +
            "WHERE ownerId = :ownerId AND source = 'REAL' AND endedAt >= :startMillis AND endedAt < :endMillis",
    )
    suspend fun todayAggregate(ownerId: String, startMillis: Long, endMillis: Long): TodayAggregate

    @Query("DELETE FROM trips WHERE id = :tripId AND ownerId = :ownerId")
    suspend fun deleteTrip(tripId: String, ownerId: String)

    /** Legacy default-owner overload. */
    suspend fun deleteTrip(tripId: String) = deleteTrip(tripId, DriverProfile.DEFAULT_ID)

    @Query("DELETE FROM trips WHERE ownerId = :ownerId AND source IN ('DEMO', 'PREVIEW')")
    suspend fun deleteDemoTrips(ownerId: String)

    /** Legacy default-owner overload. */
    suspend fun deleteDemoTrips() = deleteDemoTrips(DriverProfile.DEFAULT_ID)

    @Query("DELETE FROM trips WHERE ownerId = :ownerId")
    suspend fun deleteTripsForOwner(ownerId: String)

    /** Alias kept alongside [deleteTripsForOwner] for callers using the explicit name. */
    suspend fun deleteAllTripsForOwner(ownerId: String) = deleteTripsForOwner(ownerId)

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

    @Query("SELECT * FROM weekly_reports WHERE ownerId = :ownerId ORDER BY weekStartEpochDay DESC LIMIT 1")
    suspend fun latest(ownerId: String): WeeklyReportEntity?

    /** Legacy default-owner overload. */
    suspend fun latest(): WeeklyReportEntity? = latest(DriverProfile.DEFAULT_ID)

    @Query("SELECT * FROM weekly_reports WHERE ownerId = :ownerId AND weekStartEpochDay = :weekStart")
    suspend fun byWeek(ownerId: String, weekStart: Long): WeeklyReportEntity?

    /** Legacy default-owner overload. */
    suspend fun byWeek(weekStart: Long): WeeklyReportEntity? = byWeek(DriverProfile.DEFAULT_ID, weekStart)

    @Query("SELECT * FROM weekly_reports WHERE ownerId = :ownerId ORDER BY weekStartEpochDay DESC LIMIT :limit")
    fun observeRecent(ownerId: String, limit: Int): Flow<List<WeeklyReportEntity>>

    /** Legacy default-owner overload. */
    fun observeRecent(limit: Int): Flow<List<WeeklyReportEntity>> =
        observeRecent(DriverProfile.DEFAULT_ID, limit)

    @Query("DELETE FROM weekly_reports WHERE ownerId = :ownerId")
    suspend fun clearAllForOwner(ownerId: String)

    @Query("DELETE FROM weekly_reports")
    suspend fun clearAll()
}

@Dao
interface FocusHabitDao {
    @Upsert
    suspend fun upsert(focus: FocusHabitEntity)

    @Query("SELECT * FROM focus_habit WHERE ownerId = :ownerId")
    suspend fun current(ownerId: String): FocusHabitEntity?

    /** Legacy default-owner overload. */
    suspend fun current(): FocusHabitEntity? = current(DriverProfile.DEFAULT_ID)

    @Query("DELETE FROM focus_habit WHERE ownerId = :ownerId")
    suspend fun clear(ownerId: String)

    /** Legacy global clear. */
    @Query("DELETE FROM focus_habit")
    suspend fun clear()
}

@Dao
interface DriverDao {
    @Upsert
    suspend fun upsert(profile: DriverProfileEntity)

    @Query("SELECT * FROM driver_profiles ORDER BY createdAt ASC, id ASC")
    fun observeProfiles(): Flow<List<DriverProfileEntity>>

    @Query("SELECT * FROM driver_profiles ORDER BY createdAt ASC, id ASC")
    suspend fun loadProfiles(): List<DriverProfileEntity>

    @Query("SELECT * FROM driver_profiles WHERE id = :id")
    suspend fun load(id: String): DriverProfileEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM driver_profiles WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    @Query("DELETE FROM driver_profiles WHERE id = :id")
    suspend fun delete(id: String)
}
