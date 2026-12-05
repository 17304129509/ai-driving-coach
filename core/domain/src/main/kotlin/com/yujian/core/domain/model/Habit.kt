package com.yujian.core.domain.model

enum class HabitType(
    val labelZh: String,
    val eventType: EventType,
    /** An event rate that should read as "this is a real pattern". */
    val referenceRatePer100Km: Double,
    /** How much a coach can realistically change this habit in four weeks. */
    val actionability: Double,
) {
    TAILGATING("跟车过近", EventType.TAILGATING, referenceRatePer100Km = 7.0, actionability = 1.0),
    HARSH_BRAKE("急刹", EventType.HARSH_BRAKE, referenceRatePer100Km = 9.0, actionability = 0.8),
    HARSH_CORNER("急转", EventType.HARSH_CORNER, referenceRatePer100Km = 5.0, actionability = 0.55),
    LANE_DEPARTURE("车道偏离", EventType.LANE_DEPARTURE, referenceRatePer100Km = 5.0, actionability = 0.5),
    HARSH_ACCEL("急加速", EventType.HARSH_ACCEL, referenceRatePer100Km = 10.0, actionability = 0.4),
}

data class HabitTrigger(
    val label: String,
    val count: Int,
    val share: Double,
    val scene: RoadScene? = null,
    val timeBucket: String? = null,
)

enum class TrendDirection { IMPROVING, WORSENING, STABLE, UNKNOWN }

data class TrendSummary(
    val direction: TrendDirection,
    val percentChange: Double?,
    val confidence: Double,
    val description: String,
)

data class HabitCard(
    val title: String,
    val trigger: String,
    val oldRoutine: String,
    val replacement: String,
    val ifThenPlan: String,
    val practice: String,
)

data class HabitProfile(
    val type: HabitType,
    val title: String,
    val oneLiner: String,
    /** 0..100, how entrenched the pattern is. */
    val strength: Double,
    /** 0..1, how much we trust the estimate. */
    val confidence: Double,
    val ratePer100Km: Double,
    val eventCount: Int,
    val tripCount: Int,
    val distanceKm: Double,
    val baselineValue: Double?,
    val baselineLabel: String,
    val triggers: List<HabitTrigger>,
    val trend: TrendSummary,
    val lastEventAtMillis: Long?,
    val card: HabitCard,
)

data class FocusHabit(
    val type: HabitType,
    val startedAtMillis: Long,
    val targetText: String,
    val practiceText: String,
    val baselineRatePer100Km: Double,
    val targetRatePer100Km: Double,
)

data class HabitPortfolio(
    val generatedAtMillis: Long,
    val habits: List<HabitProfile>,
    val focus: FocusHabit?,
    val tripCount: Int,
    val distanceKm: Double,
    val windowDays: Int,
) {
    fun habit(type: HabitType): HabitProfile? = habits.firstOrNull { it.type == type }

    companion object {
        val EMPTY = HabitPortfolio(
            generatedAtMillis = 0L,
            habits = emptyList(),
            focus = null,
            tripCount = 0,
            distanceKm = 0.0,
            windowDays = 28,
        )
    }
}
