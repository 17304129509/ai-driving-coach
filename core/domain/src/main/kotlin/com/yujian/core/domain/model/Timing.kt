package com.yujian.core.domain.model

enum class QuietMode(val labelZh: String) {
    QUIET("安静"),
    BALANCED("正常"),
    ACTIVE("积极"),
}

enum class TimingLevel(val index: Int, val labelZh: String) {
    L0(0, "只记录"),
    L1(1, "轻震"),
    L2(2, "一句语音"),
    L3(3, "短对话"),
    L4(4, "安全提醒"),
}

enum class PromptAction { NOW, PREPARE, DEFER, SILENT }

enum class PromptChannel { HAPTIC, VOICE, DIALOGUE, CARD, NONE }

enum class DriverState(val labelZh: String) {
    CALM("平稳"),
    FATIGUED("疲劳"),
    STRESSED("烦躁"),
    UNKNOWN("未知"),
}

data class DriverStateEstimate(
    val state: DriverState,
    val confidence: Double,
    val reasons: List<String> = emptyList(),
) {
    companion object {
        val UNKNOWN = DriverStateEstimate(DriverState.UNKNOWN, 0.0)
    }
}

data class TimingFactor(
    val label: String,
    /** Positive means "push to speak", negative means "hold back". */
    val contribution: Double,
)

data class TimingContext(
    val eventType: EventType,
    val severity: EventSeverity,
    val confidence: Double,
    val speedMps: Double,
    val timeHeadwaySeconds: Double? = null,
    val timeToCollisionSeconds: Double? = null,
    val scene: RoadScene = RoadScene.UNKNOWN,
    val isOngoing: Boolean = false,
    val durationSeconds: Double = 0.0,
    val driverState: DriverStateEstimate = DriverStateEstimate.UNKNOWN,
    val quietMode: QuietMode = QuietMode.BALANCED,
    /** 0 = clear road, 1 = maximum attention demand. */
    val workload: Double = 0.3,
    val promptsThisTrip: Int = 0,
    val hapticsThisTrip: Int = 0,
    val millisSinceLastPrompt: Long? = null,
    val recentNegativeFeedback: Int = 0,
    val isTripEnding: Boolean = false,
    val voiceEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val driveMinutes: Double = 0.0,
)

data class TimingDecision(
    val action: PromptAction,
    val level: TimingLevel,
    val channel: PromptChannel,
    val message: String?,
    val reason: String,
    val factors: List<TimingFactor> = emptyList(),
    val deferToTripEnd: Boolean = false,
    val suppressionWindowSeconds: Double = 0.0,
)

data class PromptRecord(
    val id: String,
    val tripId: String,
    val eventId: String?,
    val eventType: EventType,
    val level: TimingLevel,
    val action: PromptAction,
    val channel: PromptChannel,
    val message: String?,
    val decidedAtMillis: Long,
    val reason: String,
    val factors: List<TimingFactor> = emptyList(),
    val feedback: EventFeedback? = null,
)

data class AcceptanceSnapshot(
    val channel: PromptChannel,
    val eventType: EventType,
    val scene: RoadScene,
    val successes: Int,
    val failures: Int,
    val expectedAcceptance: Double,
)
