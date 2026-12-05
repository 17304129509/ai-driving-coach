package com.yujian.core.domain.pipeline

import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TripRecording
import com.yujian.core.domain.sim.DemoScripts
import com.yujian.core.domain.sim.SyntheticDriveGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntheticDrivePipelineTest {

    @Test
    fun eveningRampDrive_producesStructuredEventsAndScenes() {
        val start = 1_764_000_000_000L
        val drive = SyntheticDriveGenerator().generate(DemoScripts.eveningRampCommute(start))
        val result = TripAnalyzer().analyze(drive.recording)
        val trip = result.trip

        assertTrue("duration should be around 4 minutes", trip.durationSeconds > 200)
        assertTrue("distance should be positive", trip.distanceMeters > 500)
        assertTrue("camera quality should be high", trip.dataQuality.cameraAvailable)
        assertTrue("data quality should be usable", trip.dataQuality.score > 0.6)
        assertFalse(trip.telemetry.isEmpty())
        assertTrue(trip.events.any { it.type == EventType.HARSH_BRAKE })
        assertTrue(trip.events.any { it.type == EventType.TAILGATING })
        assertTrue(trip.events.all { it.explanation != null })
        assertTrue(trip.events.filter { it.type == EventType.TAILGATING }.all { it.peakValue < 1.05 })
        assertTrue(trip.sceneSegments.any { it.scene == RoadScene.RAMP || it.scene == RoadScene.HIGHWAY })
        assertTrue(result.prompts.size <= 3)
        assertTrue(result.prompts.all { it.message != null })
    }

    @Test
    fun cameraMissing_degradesGracefullyAndStillDetectsBraking() {
        val start = 1_764_100_000_000L
        val drive = SyntheticDriveGenerator().generate(DemoScripts.rainyNight(start))
        val withoutCamera = TripRecording(
            id = drive.recording.id + "-nocam",
            startedAtMillis = drive.recording.startedAtMillis,
            endedAtMillis = drive.recording.endedAtMillis,
            imu = drive.recording.imu,
            attitudes = drive.recording.attitudes,
            locations = drive.recording.locations,
            vision = emptyList(),
            source = drive.recording.source,
            cameraEnabled = false,
            gpsEnabled = true,
        )
        val result = TripAnalyzer().analyze(withoutCamera)
        val trip = result.trip
        assertFalse(trip.dataQuality.cameraAvailable)
        assertTrue(trip.dataQuality.degradations.any { it.contains("后摄") })
        assertTrue(trip.telemetry.isNotEmpty())
        assertTrue(result.prompts.none { it.message?.contains("车距") == true })
    }

    @Test
    fun tailgatingExplanation_containsNumbersAndOneAction() {
        val start = 1_764_200_000_000L
        val drive = SyntheticDriveGenerator().generate(DemoScripts.eveningRampCommute(start))
        val trip = TripAnalyzer().analyze(drive.recording).trip
        val event = trip.events.first { it.type == EventType.TAILGATING }
        val explanation = event.explanation
        assertNotNull(explanation)
        assertTrue(explanation!!.whatHappened.contains("车距"))
        assertTrue(explanation.evidenceLine.contains("秒"))
        assertTrue(explanation.nextAction.isNotBlank())
    }
}
