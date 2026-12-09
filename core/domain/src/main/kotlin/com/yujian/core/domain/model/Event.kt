package com.yujian.core.domain.model

enum class EventType(val labelZh: String) {
    HARSH_BRAKE("急刹"),
    HARSH_ACCEL("急加速"),
    HARSH_CORNER("急转"),
    TAILGATING("跟车过近"),
    LANE_DEPARTURE("车道偏离"),
}

enum class EventSeverity(val labelZh: String, val weight: Double) {
    MILD("轻微", 0.35),
    MODERATE("中等", 0.65),
    SEVERE("明显", 1.0),
}

data class EventEvidence(
    val peakValue: Double,
    val durationSeconds: Double,
    val speedMps: Double,
    val distanceMeters: Double? = null,
    val timeHeadwaySeconds: Double? = null,
    val timeToCollisionSeconds: Double? = null,
    val laneOffsetMeters: Double? = null,
    val verticalRms: Double = 0.0,
    val preEventTimeHeadwaySeconds: Double? = null,
    val postEventTimeHeadwaySeconds: Double? = null,
    val reasons: List<String> = emptyList(),
)

data class EventExplanation(
    val headline: String,
    val whatHappened: String,
    val why: String,
    val whatYouDid: String,
    val nextAction: String,
    val evidenceLine: String,
    val confidenceNote: String? = null,
)

enum class FeedbackVerdict(val labelZh: String) {
    RIGHT("说得对"),
    TOO_EARLY("太早"),
    TOO_NOISY("太吵"),
    BAD_TIMING("提醒时机不合适"),
    WRONG_EVENT("这不是我的习惯"),
    WRONG_LEAD("前车选错了"),
    WRONG_GAP("距离有疑问");

    val disputesEvidence: Boolean
        get() = this == WRONG_EVENT || this == WRONG_LEAD || this == WRONG_GAP
}

data class EventFeedback(
    val verdict: FeedbackVerdict,
    val note: String? = null,
    val createdAtMillis: Long,
)

data class DrivingEvent(
    val id: String,
    val type: EventType,
    val startMillis: Long,
    val endMillis: Long,
    val durationSeconds: Double,
    /** Primary metric: m/s^2 for brake/accel/corner, seconds for tailgating, metres for lane offset. */
    val peakValue: Double,
    val severity: EventSeverity,
    val confidence: Double,
    val scene: RoadScene = RoadScene.UNKNOWN,
    val speedMps: Double = 0.0,
    val evidence: EventEvidence,
    val explanation: EventExplanation? = null,
    val feedback: EventFeedback? = null,
    val corrected: Boolean = false,
    val replay: com.yujian.core.domain.replay.ReplayEvidence? = null,
) {
    val typeLabel: String get() = type.labelZh

    fun withScene(scene: RoadScene): DrivingEvent = copy(scene = scene)

    fun withExplanation(explanation: EventExplanation): DrivingEvent = copy(explanation = explanation)
}

/** A risk that is still unfolding; used for in-drive timing decisions. */
data class ActiveRisk(
    val type: EventType,
    val startMillis: Long,
    val durationSeconds: Double,
    val peakValue: Double,
    val currentValue: Double,
    val speedMps: Double,
    val timeHeadwaySeconds: Double?,
    val confidence: Double,
    val scene: RoadScene,
    val timeToCollisionSeconds: Double? = null,
) {
    val severity: EventSeverity
        get() = when (type) {
            EventType.TAILGATING -> when {
                currentValue < 0.6 -> EventSeverity.SEVERE
                currentValue < 0.85 -> EventSeverity.MODERATE
                else -> EventSeverity.MILD
            }
            EventType.HARSH_BRAKE,
            EventType.HARSH_ACCEL,
            EventType.HARSH_CORNER,
            -> when {
                kotlin.math.abs(peakValue) > 4.5 -> EventSeverity.SEVERE
                kotlin.math.abs(peakValue) > 3.4 -> EventSeverity.MODERATE
                else -> EventSeverity.MILD
            }
            EventType.LANE_DEPARTURE -> when {
                kotlin.math.abs(peakValue) > 0.9 -> EventSeverity.MODERATE
                else -> EventSeverity.MILD
            }
        }
}
