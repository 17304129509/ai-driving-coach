package com.yujian.core.domain.pipeline

import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.QuietMode
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.sim.DemoScripts
import com.yujian.core.domain.sim.SyntheticDriveGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTripEngineTest {

    private fun replay(
        quietMode: QuietMode = QuietMode.BALANCED,
        source: TripSource = TripSource.PREVIEW,
    ): Pair<LiveTripEngine, TripAnalysisResult> {
        val drive = SyntheticDriveGenerator().generate(DemoScripts.eveningRampCommute(1_765_000_000_000L))
        val engine = LiveTripEngine()
        engine.start(
            tripId = drive.recording.id,
            startedAtMillis = drive.recording.startedAtMillis,
            settings = LiveSessionSettings(quietMode = quietMode, source = source),
        )
        var visionIndex = 0
        var locationIndex = 0
        var attitudeIndex = 0
        val vision = drive.recording.vision
        val locations = drive.recording.locations
        val attitudes = drive.recording.attitudes
        var livePrompts = 0
        drive.recording.imu.forEach { imu ->
            while (visionIndex < vision.size && vision[visionIndex].timestampMillis <= imu.timestampMillis) {
                engine.onVision(vision[visionIndex])
                visionIndex++
            }
            while (locationIndex < locations.size && locations[locationIndex].timestampMillis <= imu.timestampMillis) {
                locationIndex++
            }
            while (attitudeIndex < attitudes.size && attitudes[attitudeIndex].timestampMillis <= imu.timestampMillis) {
                attitudeIndex++
            }
            val result = engine.onSample(
                imu = imu,
                attitude = attitudes.getOrNull(attitudeIndex - 1),
                location = locations.getOrNull(locationIndex - 1),
            )
            livePrompts += result.newPrompts.size
        }
        val result = engine.finish(drive.recording.endedAtMillis)
        return engine to result
    }

    @Test
    fun liveEngine_producesTripPromptsAndSegments() {
        val (_, result) = replay()
        assertTrue(result.trip.durationSeconds > 200)
        assertTrue(result.trip.events.any { it.type == EventType.TAILGATING })
        assertTrue(result.trip.events.any { it.type == EventType.HARSH_BRAKE })
        assertTrue(result.trip.events.all { it.explanation != null })
        assertTrue(result.trip.sceneSegments.isNotEmpty())
        assertTrue(result.prompts.isNotEmpty())
        assertTrue(result.trip.dataQuality.score > 0.5)
    }

    @Test
    fun quietMode_onlyMakesCardsNotLivePrompts() {
        val (_, result) = replay(QuietMode.QUIET)
        val live = result.prompts.filter { it.channel == PromptChannel.VOICE || it.channel == PromptChannel.HAPTIC }
        assertTrue("quiet mode should not speak or vibrate: $live", live.isEmpty())
        assertTrue(result.prompts.all { it.channel == PromptChannel.CARD })
    }

    @Test
    fun realUncalibratedVision_staysOutOfFollowingEventsAndLiveAlerts() {
        val (_, result) = replay(source = TripSource.REAL)
        assertFalse(result.trip.events.any { it.type == EventType.TAILGATING })
        assertTrue(result.trip.events.any { it.type == EventType.HARSH_BRAKE })
        assertFalse(result.prompts.any { it.channel == PromptChannel.VOICE || it.channel == PromptChannel.HAPTIC })
    }

    @Test
    fun feedback_updatesAcceptance() {
        val engine = LiveTripEngine()
        engine.start("feedback-test", 1_000L)
        repeat(4) {
            engine.recordFeedback(
                EventType.TAILGATING,
                PromptChannel.VOICE,
                com.yujian.core.domain.model.RoadScene.RAMP,
                com.yujian.core.domain.model.FeedbackVerdict.TOO_NOISY,
            )
        }
        val acceptance = engine.timingEngine.acceptance
            .expectedAcceptance(EventType.TAILGATING, PromptChannel.VOICE, com.yujian.core.domain.model.RoadScene.RAMP)
        assertTrue("acceptance should fall, was $acceptance", acceptance < 0.35)
    }
}
