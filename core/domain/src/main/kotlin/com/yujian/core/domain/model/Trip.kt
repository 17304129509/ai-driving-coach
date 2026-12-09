package com.yujian.core.domain.model

enum class TripSource {
    REAL,
    DEMO,

    /** A playback of the demo scenario; visible in the timeline but not in habit/report statistics. */
    PREVIEW,
    IMPORTED,
    PUBLIC_REPLAY,
}

data class TelemetryPoint(
    val timestampMillis: Long,
    val elapsedSeconds: Double,
    val speedMps: Double,
    val longitudinalAccel: Double,
    val lateralAccel: Double,
    val timeHeadwaySeconds: Double?,
    val leadDistanceMeters: Double?,
    val laneOffsetMeters: Double?,
    val scene: RoadScene,
    val safetyScore: Double? = null,
)

data class RoutePoint(
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMps: Double,
)

data class DataQuality(
    val imuAvailable: Boolean,
    val gpsAvailable: Boolean,
    val cameraAvailable: Boolean,
    val attitudeAvailable: Boolean,
    val gpsCoverage: Double,
    val cameraCoverage: Double,
    val score: Double,
    val degradations: List<String> = emptyList(),
) {
    companion object {
        val UNKNOWN = DataQuality(
            imuAvailable = false,
            gpsAvailable = false,
            cameraAvailable = false,
            attitudeAvailable = false,
            gpsCoverage = 0.0,
            cameraCoverage = 0.0,
            score = 0.0,
            degradations = listOf("无传感器数据"),
        )
    }
}

data class TripRecording(
    val id: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val imu: List<ImuSample>,
    val attitudes: List<AttitudeSample> = emptyList(),
    val locations: List<LocationSample> = emptyList(),
    val vision: List<VisionSample> = emptyList(),
    val navigation: List<NavigationContext> = emptyList(),
    val source: TripSource = TripSource.REAL,
    val cameraEnabled: Boolean = vision.isNotEmpty(),
    val gpsEnabled: Boolean = locations.isNotEmpty(),
    val videoPath: String? = null,
)

data class AnalyzedTrip(
    val id: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val source: TripSource,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val avgSpeedMps: Double,
    val maxSpeedMps: Double,
    val events: List<DrivingEvent>,
    val telemetry: List<TelemetryPoint>,
    val route: List<RoutePoint>,
    val sceneSegments: List<SceneSegment>,
    val visionSummary: VisionSummary,
    val dataQuality: DataQuality,
    val videoPath: String? = null,
    val notes: String? = null,
    val eligibleFollowMs: Long = 0,
) {
    val distanceKm: Double get() = distanceMeters / 1000.0

    val eventCount: Int get() = events.size

    val tailgatingCount: Int get() = events.count { it.type == EventType.TAILGATING }

    val harshBrakeCount: Int get() = events.count { it.type == EventType.HARSH_BRAKE }

    val focusEvents: List<DrivingEvent> get() = events.filter { !it.corrected }

    fun eventsPer100Km(type: EventType? = null): Double {
        if (distanceKm < 0.2) return 0.0
        val count = if (type == null) events.size else events.count { it.type == type }
        return count / distanceKm * 100.0
    }

    fun durationInScene(scene: RoadScene): Double =
        sceneSegments.filter { it.scene == scene }.sumOf { (it.endMillis - it.startMillis) / 1000.0 }

    fun eventById(eventId: String): DrivingEvent? = events.firstOrNull { it.id == eventId }
}

data class TripStats(
    val tripCount: Int,
    val distanceKm: Double,
    val durationSeconds: Double,
    val eventCount: Int,
    val tailgatingCount: Int,
    val harshBrakeCount: Int,
    val nightRatio: Double,
    val averageDataQuality: Double,
)
