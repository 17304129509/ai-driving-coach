package com.yujian.core.domain.timing

import com.yujian.core.domain.model.DriverState
import com.yujian.core.domain.model.EventFeedback
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.QuietMode
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TimingConfig
import com.yujian.core.domain.model.TimingContext
import com.yujian.core.domain.model.TimingDecision
import com.yujian.core.domain.model.TimingFactor
import com.yujian.core.domain.model.TimingLevel
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Decides whether a detected risk should become a prompt now, a gentle haptic, a
 * card after the trip, or nothing at all.
 *
 * Two layers:
 * - a hard safety kernel (TTC, fatigue) that may override everything;
 * - an acceptance-aware utility model that starts from rules and becomes personal
 *   as the user judges prompts.
 *
 * The decision is always returned with a human-readable reason and its factors, so
 * the product can explain "why it stayed quiet" instead of hiding the policy.
 */
class TimingEngine(
    private val config: TimingConfig = TimingConfig(),
    val acceptance: AcceptanceModel = AcceptanceModel(),
) {

    fun decide(context: TimingContext, nowMillis: Long): TimingDecision {
        val voiceBudget = voiceBudget(context.quietMode)
        val hapticBudget = if (context.quietMode == QuietMode.QUIET) 0 else config.maxHapticPromptsPerTrip

        val ttc = context.timeToCollisionSeconds
        if (ttc != null && ttc <= config.safetyTtcSeconds && context.speedMps > 4.0) {
            val level = TimingLevel.L4
            val channel = when {
                context.voiceEnabled -> PromptChannel.VOICE
                context.hapticsEnabled -> PromptChannel.HAPTIC
                else -> PromptChannel.NONE
            }
            return TimingDecision(
                action = PromptAction.NOW,
                level = level,
                channel = channel,
                message = if (channel == PromptChannel.VOICE) CoachCopy.safetyTtc() else null,
                reason = "碰撞时间仅 ${"%.1f".format(ttc)} 秒，安全内核越过所有安静策略。",
                factors = listOf(
                    TimingFactor("碰撞时间 ${"%.1f".format(ttc)} 秒", 1.0),
                    TimingFactor("车速 ${context.speedMps.times(3.6).toInt()} km/h", 0.2),
                ),
                suppressionWindowSeconds = 25.0,
            )
        }

        if (context.driverState.state == DriverState.FATIGUED &&
            context.driverState.confidence >= 0.6 &&
            context.driveMinutes >= config.fatigueDriveMinutes
        ) {
            val channel = if (context.voiceEnabled) PromptChannel.VOICE else PromptChannel.HAPTIC
            return TimingDecision(
                action = PromptAction.NOW,
                level = TimingLevel.L4,
                channel = channel,
                message = if (channel == PromptChannel.VOICE) CoachCopy.fatigue() else null,
                reason = "已连续驾驶 ${context.driveMinutes.toInt()} 分钟，疲劳置信度 ${"%.0f".format(context.driverState.confidence * 100)}%。",
                factors = listOf(
                    TimingFactor("连续驾驶 ${context.driveMinutes.toInt()} 分钟", 0.4),
                    TimingFactor("疲劳置信度 ${"%.0f".format(context.driverState.confidence * 100)}%", 0.4),
                ),
                suppressionWindowSeconds = 600.0,
            )
        }

        if (context.isTripEnding) {
            return defer("行程即将结束", context, "停车后用事件卡复盘，比在收车时再说一句更有用。")
        }

        if (context.confidence < 0.45) {
            return TimingDecision(
                action = PromptAction.SILENT,
                level = TimingLevel.L0,
                channel = PromptChannel.NONE,
                message = null,
                reason = "事件置信度 ${"%.0f".format(context.confidence * 100)}%，不足以打扰驾驶。",
                factors = listOf(TimingFactor("置信度 ${"%.0f".format(context.confidence * 100)}%", -0.4)),
            )
        }

        if (context.quietMode == QuietMode.QUIET) {
            return defer("安静模式", context, "安静模式下只保留安全提醒；这次记录会在停车后的卡片里出现。")
        }

        if (context.promptsThisTrip >= voiceBudget && context.hapticsThisTrip >= hapticBudget) {
            return defer("本次提醒额度已用完", context, "本次行程已经提醒过几次，剩下的放进事件卡。")
        }

        val sinceLast = context.millisSinceLastPrompt
        if (sinceLast != null && sinceLast < config.minSecondsBetweenPrompts * 1000 &&
            context.promptsThisTrip > 0
        ) {
            return defer(
                "距上次提醒 ${sinceLast / 1000} 秒",
                context,
                "两次提醒间隔太短会变成噪音，这次留到行程结束。",
            )
        }

        return when (context.eventType) {
            EventType.TAILGATING -> decideTailgating(context, voiceBudget, hapticBudget, nowMillis)
            EventType.LANE_DEPARTURE -> decideLaneDeparture(context, hapticBudget)
            EventType.HARSH_BRAKE,
            EventType.HARSH_ACCEL,
            EventType.HARSH_CORNER,
            -> defer("动作已经发生", context, "急刹/急转已经完成，实时提示帮不上忙；停车后用事件卡讲清楚原因。")
        }
    }

    private fun decideTailgating(
        context: TimingContext,
        voiceBudget: Int,
        hapticBudget: Int,
        nowMillis: Long,
    ): TimingDecision {
        if (!context.isOngoing) {
            return defer("跟车已经结束", context, "风险已经过去，停车后用事件卡复盘更合适。")
        }
        val thw = context.timeHeadwaySeconds
        if (thw == null) {
            return defer("没有可用车距", context, "视觉没有稳定的前车距离，这次只记录。")
        }
        val risk = (
            context.severity.weight *
                context.confidence *
                ((1.20 - thw) / 0.60).coerceIn(0.15, 1.0)
            ).coerceIn(0.05, 1.0)
        val sceneLoad = when (context.scene) {
            RoadScene.RAMP, RoadScene.INTERSECTION, RoadScene.CONGESTION -> 0.12
            RoadScene.HIGHWAY -> 0.04
            else -> 0.0
        }
        val workload = (context.workload + sceneLoad).coerceIn(0.0, 1.0)
        val voiceAcceptance = acceptance.expectedAcceptance(EventType.TAILGATING, PromptChannel.VOICE, context.scene)
        val hapticAcceptance = acceptance.expectedAcceptance(EventType.TAILGATING, PromptChannel.HAPTIC, context.scene)
        val negativePenalty = context.recentNegativeFeedback.coerceAtMost(3) * 0.07
        val voiceUtility = risk * 0.95 * voiceAcceptance - 0.22 * (0.40 + workload) - negativePenalty
        val hapticUtility = risk * 0.55 * hapticAcceptance - 0.06 * (0.40 + workload) - negativePenalty * 0.5

        val factors = mutableListOf(
            TimingFactor("车距 ${"%.1f".format(thw)} 秒", ((1.10 - thw) / 0.5).coerceIn(-0.3, 0.6)),
            TimingFactor("持续 ${context.durationSeconds.toInt()} 秒", min(0.2, context.durationSeconds / 30.0)),
            TimingFactor("置信度 ${"%.0f".format(context.confidence * 100)}%", context.confidence * 0.2),
            TimingFactor("语音接受度 ${"%.0f".format(voiceAcceptance * 100)}%", voiceAcceptance * 0.25),
        )
        if (workload > 0.55) factors += TimingFactor("路况负荷高，语音代价上升", -0.18)
        if (context.recentNegativeFeedback > 0) {
            factors += TimingFactor("最近 ${context.recentNegativeFeedback} 次负反馈", -negativePenalty)
        }

        val canVoice = context.voiceEnabled &&
            context.promptsThisTrip < voiceBudget &&
            voiceUtility >= config.voiceUtilityThreshold &&
            thw < 0.95 &&
            !(workload > 0.72 && thw > 0.72)
        if (canVoice) {
            return TimingDecision(
                action = PromptAction.NOW,
                level = TimingLevel.L2,
                channel = PromptChannel.VOICE,
                message = CoachCopy.tailgatingVoice(context.scene),
                reason = "车距 ${"%.1f".format(thw)} 秒、持续 ${context.durationSeconds.toInt()} 秒，路况允许一句短语音。",
                factors = factors,
                suppressionWindowSeconds = config.minSecondsBetweenPrompts,
            )
        }

        val canHaptic = context.hapticsEnabled &&
            context.hapticsThisTrip < hapticBudget &&
            hapticUtility >= config.hapticUtilityThreshold &&
            thw < 1.02
        if (canHaptic) {
            return TimingDecision(
                action = PromptAction.PREPARE,
                level = TimingLevel.L1,
                channel = PromptChannel.HAPTIC,
                message = null,
                reason = "风险已经出现但还不需要语音，先用一次轻震提醒松油。",
                factors = factors,
                suppressionWindowSeconds = 8.0,
            )
        }

        return defer(
            if (voiceUtility < config.voiceUtilityThreshold) "现在说的收益不够高" else "提醒额度或路况不合适",
            context,
            "这次先不打扰；停车后会用一张卡讲清车距和动作。",
        ).copy(factors = factors)
    }

    private fun decideLaneDeparture(context: TimingContext, hapticBudget: Int): TimingDecision {
        if (!context.isOngoing) {
            return defer("偏离已经回正", context, "已经回到车道内，实时提示没有必要。")
        }
        if (context.confidence < 0.65) {
            return TimingDecision(
                action = PromptAction.SILENT,
                level = TimingLevel.L0,
                channel = PromptChannel.NONE,
                message = null,
                reason = "车道线置信度 ${"%.0f".format(context.confidence * 100)}%，不足以判断是分心还是主动变道。",
                factors = listOf(TimingFactor("无转向灯数据", -0.35)),
            )
        }
        if (context.hapticsEnabled && context.hapticsThisTrip < hapticBudget && context.speedMps > 12.0) {
            return TimingDecision(
                action = PromptAction.NOW,
                level = TimingLevel.L1,
                channel = PromptChannel.HAPTIC,
                message = null,
                reason = "偏离持续 ${context.durationSeconds.toInt()} 秒，用一次轻震提醒回正，不开口。",
                factors = listOf(
                    TimingFactor("偏离持续 ${context.durationSeconds.toInt()} 秒", 0.3),
                    TimingFactor("没有转向灯数据，保持低干扰", -0.2),
                ),
                suppressionWindowSeconds = 15.0,
            )
        }
        return defer("车道偏离", context, "这次只记录；没有转向灯数据，语音提醒容易误伤主动变道。")
    }

    private fun voiceBudget(mode: QuietMode): Int = when (mode) {
        QuietMode.QUIET -> 0
        QuietMode.BALANCED -> config.maxVoicePromptsPerTrip
        QuietMode.ACTIVE -> config.activeModeMaxVoicePrompts
    }

    private fun defer(
        shortReason: String,
        context: TimingContext,
        explanation: String,
    ): TimingDecision = TimingDecision(
        action = PromptAction.DEFER,
        level = TimingLevel.L0,
        channel = PromptChannel.CARD,
        message = null,
        reason = "$shortReason：$explanation",
        factors = listOf(
            TimingFactor(shortReason, -0.3),
            TimingFactor("停车后卡片", 0.2),
        ),
        deferToTripEnd = true,
    )

    fun recordFeedback(
        eventType: EventType,
        channel: PromptChannel,
        scene: RoadScene,
        feedback: EventFeedback,
    ) {
        acceptance.record(eventType, channel, scene, feedback)
    }

    fun recentNegativeCount(feedbacks: List<EventFeedback>): Int =
        feedbacks.count {
            it.verdict != com.yujian.core.domain.model.FeedbackVerdict.RIGHT
        }
}
