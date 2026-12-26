package com.yujian.core.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey val id: String,
    val startedAt: Long,
    val endedAt: Long,
    val source: String,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val avgSpeedMps: Double,
    val maxSpeedMps: Double,
    val eventCount: Int,
    val tailgatingCount: Int,
    val harshBrakeCount: Int,
    val dataQualityScore: Double,
    val imuAvailable: Boolean,
    val gpsAvailable: Boolean,
    val cameraAvailable: Boolean,
    val attitudeAvailable: Boolean,
    val gpsCoverage: Double,
    val cameraCoverage: Double,
    val degradations: String,
    val laneFrameRatio: Double,
    val leadFrameRatio: Double,
    val medianTimeHeadway: Double?,
    val p10TimeHeadway: Double?,
    val minTimeHeadway: Double?,
    val secondsBelowOne: Double,
    val secondsBelowSevenTenths: Double,
    val maxLaneOffset: Double?,
    val meanLaneConfidence: Double,
    val framesAnalyzed: Int,
    val videoPath: String?,
    val notes: String?,
    @androidx.room.ColumnInfo(defaultValue = "0") val eligibleFollowMs: Long = 0,
    val createdAt: Long,
    @androidx.room.ColumnInfo(defaultValue = "'driver-local'") val ownerId: String = com.yujian.core.domain.model.DriverProfile.DEFAULT_ID,
)

@Entity(
    tableName = "trip_telemetry",
    primaryKeys = ["tripId", "elapsedSeconds"],
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["tripId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("tripId")],
)
data class TelemetryEntity(
    val tripId: String,
    val elapsedSeconds: Double,
    val timestampMillis: Long,
    val speedMps: Double,
    val longitudinalAccel: Double,
    val lateralAccel: Double,
    val timeHeadwaySeconds: Double?,
    val leadDistanceMeters: Double?,
    val laneOffsetMeters: Double?,
    val scene: String,
)

@Entity(
    tableName = "trip_route",
    primaryKeys = ["tripId", "sequence"],
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["tripId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("tripId")],
)
data class RouteEntity(
    val tripId: String,
    val sequence: Int,
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMps: Double,
)

@Entity(
    tableName = "trip_scenes",
    primaryKeys = ["tripId", "startMillis"],
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["tripId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("tripId")],
)
data class SceneSegmentEntity(
    val tripId: String,
    val startMillis: Long,
    val endMillis: Long,
    val scene: String,
    val confidence: Double,
    val isNight: Boolean,
)

@Entity(
    tableName = "events",
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["tripId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("tripId"), Index("startMillis")],
)
data class EventEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val type: String,
    val startMillis: Long,
    val endMillis: Long,
    val durationSeconds: Double,
    val peakValue: Double,
    val severity: String,
    val confidence: Double,
    val scene: String,
    val speedMps: Double,
    val distanceMeters: Double?,
    val timeHeadwaySeconds: Double?,
    val timeToCollisionSeconds: Double?,
    val laneOffsetMeters: Double?,
    val verticalRms: Double,
    val preEventTimeHeadway: Double?,
    val postEventTimeHeadway: Double?,
    val reasons: String,
    val headline: String?,
    val whatHappened: String?,
    val why: String?,
    val whatYouDid: String?,
    val nextAction: String?,
    val evidenceLine: String?,
    val confidenceNote: String?,
    val feedbackVerdict: String?,
    val feedbackNote: String?,
    val feedbackAt: Long?,
    val corrected: Boolean,
    val replayEvidenceJson: String? = null,
)

@Entity(
    tableName = "prompts",
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["tripId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("tripId"), Index("eventId")],
)
data class PromptEntity(
    @PrimaryKey val id: String,
    val tripId: String,
    val eventId: String?,
    val eventType: String,
    val level: String,
    val action: String,
    val channel: String,
    val message: String?,
    val decidedAtMillis: Long,
    val reason: String,
    val factors: String,
    val feedbackVerdict: String?,
    val feedbackAt: Long?,
)

@Entity(
    tableName = "weekly_reports",
    primaryKeys = ["ownerId", "weekStartEpochDay"],
)
data class WeeklyReportEntity(
    @androidx.room.ColumnInfo(defaultValue = "'driver-local'") val ownerId: String =
        com.yujian.core.domain.model.DriverProfile.DEFAULT_ID,
    val weekStartEpochDay: Long,
    val weekEndEpochDay: Long,
    val generatedAtMillis: Long,
    val focusHabit: String,
    val headline: String,
    val summary: String,
    val metricsJson: String,
    val trendJson: String,
    val winJson: String,
    val nextPlanJson: String,
    val totalDistanceKm: Double,
    val tripCount: Int,
    val quietPromptCount: Int,
    val acceptedPromptRate: Double?,
    val confidence: Double,
    val isBaseline: Boolean,
    val shareText: String,
)

@Entity(tableName = "focus_habit")
data class FocusHabitEntity(
    @PrimaryKey val ownerId: String,
    val type: String,
    val startedAtMillis: Long,
    val targetText: String,
    val practiceText: String,
    val baselineRatePer100Km: Double,
    val targetRatePer100Km: Double,
)

@Entity(tableName = "driver_profiles")
data class DriverProfileEntity(
    @PrimaryKey val id: String,
    val nickname: String,
    val drivingYears: Int?,
    val vehicle: String?,
    val routeAlias: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

data class TripWithDetails(
    @Embedded val trip: TripEntity,
    @Relation(parentColumn = "id", entityColumn = "tripId") val telemetry: List<TelemetryEntity>,
    @Relation(parentColumn = "id", entityColumn = "tripId") val route: List<RouteEntity>,
    @Relation(parentColumn = "id", entityColumn = "tripId") val scenes: List<SceneSegmentEntity>,
    @Relation(parentColumn = "id", entityColumn = "tripId") val events: List<EventEntity>,
    @Relation(parentColumn = "id", entityColumn = "tripId") val prompts: List<PromptEntity>,
)

/** Lightweight list projection: the trip id and one event type per row. */
data class TripEventType(
    val tripId: String,
    val type: String,
)
