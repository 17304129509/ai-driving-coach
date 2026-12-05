package com.yujian.core.domain.timing

import com.yujian.core.domain.model.DriverState
import com.yujian.core.domain.model.DriverStateEstimate
import com.yujian.core.domain.model.EventFeedback
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.QuietMode
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TimingContext
import com.yujian.core.domain.model.TimingLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimingEngineTest {

    private fun context(
        type: EventType = EventType.TAILGATING,
        thw: Double? = 0.7,
        ttc: Double? = null,
        severity: EventSeverity = EventSeverity.MODERATE,
        confidence: Double = 0.9,
        scene: RoadScene = RoadScene.HIGHWAY,
        ongoing: Boolean = true,
        duration: Double = 4.0,
        quiet: QuietMode = QuietMode.BALANCED,
        prompts: Int = 0,
        haptics: Int = 0,
        sinceLast: Long? = null,
        negative: Int = 0,
        state: DriverStateEstimate = DriverStateEstimate.UNKNOWN,
        driveMinutes: Double = 30.0,
    ) = TimingContext(
        eventType = type,
        severity = severity,
        confidence = confidence,
        speedMps = 20.0,
        timeHeadwaySeconds = thw,
        timeToCollisionSeconds = ttc,
        scene = scene,
        isOngoing = ongoing,
        durationSeconds = duration,
        driverState = state,
        quietMode = quiet,
        workload = 0.35,
        promptsThisTrip = prompts,
        hapticsThisTrip = haptics,
        millisSinceLastPrompt = sinceLast,
        recentNegativeFeedback = negative,
        driveMinutes = driveMinutes,
    )

    @Test
    fun quietMode_defersTailgating() {
        val decision = TimingEngine().decide(context(quiet = QuietMode.QUIET), 1_000L)
        assertEquals(PromptAction.DEFER, decision.action)
        assertTrue(decision.deferToTripEnd)
    }

    @Test
    fun safetyKernel_overridesQuietModeForTtc() {
        val decision = TimingEngine().decide(context(ttc = 1.4, quiet = QuietMode.QUIET), 1_000L)
        assertEquals(PromptAction.NOW, decision.action)
        assertEquals(TimingLevel.L4, decision.level)
        assertEquals(PromptChannel.VOICE, decision.channel)
        assertTrue(decision.reason.contains("安全内核"))
    }

    @Test
    fun severeCloseTailgating_getsOneShortVoicePrompt() {
        val decision = TimingEngine().decide(
            context(thw = 0.5, severity = EventSeverity.SEVERE, scene = RoadScene.RAMP),
            1_000L,
        )
        assertEquals(PromptAction.NOW, decision.action)
        assertEquals(TimingLevel.L2, decision.level)
        assertEquals(PromptChannel.VOICE, decision.channel)
        assertNotNull(decision.message)
        assertTrue(decision.message!!.length <= 14)
    }

    @Test
    fun moderateTailgating_prefersHapticBeforeVoice() {
        val decision = TimingEngine().decide(context(thw = 0.78), 1_000L)
        assertEquals(PromptAction.PREPARE, decision.action)
        assertEquals(PromptChannel.HAPTIC, decision.channel)
    }

    @Test
    fun harshBrake_isNeverPromptedInRealTime() {
        val decision = TimingEngine().decide(
            context(type = EventType.HARSH_BRAKE, thw = null, severity = EventSeverity.SEVERE),
            1_000L,
        )
        assertEquals(PromptAction.DEFER, decision.action)
        assertTrue(decision.reason.contains("已经发生"))
    }

    @Test
    fun laneDeparture_usesHapticOnlyAndNeedsConfidence() {
        val engine = TimingEngine()
        val high = engine.decide(
            context(
                type = EventType.LANE_DEPARTURE,
                thw = null,
                confidence = 0.8,
                scene = RoadScene.HIGHWAY,
            ),
            1_000L,
        )
        assertEquals(PromptChannel.HAPTIC, high.channel)
        val low = engine.decide(
            context(
                type = EventType.LANE_DEPARTURE,
                thw = null,
                confidence = 0.55,
                scene = RoadScene.HIGHWAY,
            ),
            2_000L,
        )
        assertEquals(PromptAction.SILENT, low.action)
    }

    @Test
    fun lowConfidence_isSilent() {
        val decision = TimingEngine().decide(context(confidence = 0.3), 1_000L)
        assertEquals(PromptAction.SILENT, decision.action)
    }

    @Test
    fun rateLimit_defersWhenAskedTooSoon() {
        val decision = TimingEngine().decide(
            context(prompts = 1, sinceLast = 20_000L, thw = 0.5, severity = EventSeverity.SEVERE),
            1_000L,
        )
        assertEquals(PromptAction.DEFER, decision.action)
    }

    @Test
    fun repeatedNoisyFeedback_lowersVoiceAcceptance() {
        val engine = TimingEngine()
        val feedback = EventFeedback(FeedbackVerdict.TOO_NOISY, createdAtMillis = 1L)
        repeat(4) {
            engine.recordFeedback(EventType.TAILGATING, PromptChannel.VOICE, RoadScene.RAMP, feedback)
        }
        val decision = engine.decide(
            context(thw = 0.5, severity = EventSeverity.SEVERE, scene = RoadScene.RAMP),
            2_000L,
        )
        assertTrue(
            "voice should be suppressed after repeated noise feedback: ${decision.action}/${decision.channel}",
            decision.channel != PromptChannel.VOICE,
        )
    }

    @Test
    fun fatigue_getsRestSuggestion() {
        val decision = TimingEngine().decide(
            context(
                type = EventType.TAILGATING,
                thw = 1.4,
                state = DriverStateEstimate(DriverState.FATIGUED, 0.8, listOf("long drive")),
                driveMinutes = 130.0,
            ),
            1_000L,
        )
        assertEquals(TimingLevel.L4, decision.level)
        assertEquals(PromptChannel.VOICE, decision.channel)
        assertTrue(decision.message!!.contains("休息"))
    }
}
