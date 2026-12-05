package com.yujian.core.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yujian.core.data.repository.TripRepository
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DataQuality
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventExplanation
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.RoutePoint
import com.yujian.core.domain.model.SceneSegment
import com.yujian.core.domain.model.TelemetryPoint
import com.yujian.core.domain.model.TimingLevel
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.VisionSummary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class TripRepositoryTest {

    private lateinit var database: YujianDatabase
    private lateinit var repository: TripRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, YujianDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = TripRepository(database.tripDao())
    }

    @After
    @Throws(IOException::class)
    fun tearDown() {
        database.close()
    }

    @Test
    fun saveAndLoad_roundTripsTripEventsAndPrompts() = runBlocking {
        val trip = sampleTrip()
        val prompt = samplePrompt(trip.id)
        repository.saveTrip(trip, listOf(prompt))

        val loaded = repository.getTrip(trip.id)
        assertNotNull(loaded)
        assertEquals(trip.id, loaded!!.id)
        assertEquals(1, loaded.events.size)
        assertEquals(EventType.TAILGATING, loaded.events.first().type)
        assertEquals("匝道并线时，你跟得太近", loaded.events.first().explanation?.headline)
        assertEquals(1, loaded.telemetry.size)
        assertEquals(2, loaded.route.size)
        assertEquals(1, loaded.sceneSegments.size)
        assertEquals(0.88, loaded.dataQuality.score, 0.001)
        assertEquals(1, repository.countTrips())

        val (_, prompts) = repository.getTripWithPrompts(trip.id)!!
        assertEquals(1, prompts.size)
        assertEquals(PromptChannel.CARD, prompts.first().channel)
    }

    @Test
    fun feedback_isPersistedAndWrongEventMarksCorrected() = runBlocking {
        val trip = sampleTrip()
        repository.saveTrip(trip, emptyList())
        val eventId = trip.events.first().id

        repository.submitEventFeedback(eventId, FeedbackVerdict.TOO_NOISY, "确实有点吵", 1234L)
        var event = repository.getTrip(trip.id)!!.events.first()
        assertEquals(FeedbackVerdict.TOO_NOISY, event.feedback?.verdict)
        assertFalse(event.corrected)

        repository.submitEventFeedback(eventId, FeedbackVerdict.WRONG_EVENT, "不是我的习惯", 5678L)
        event = repository.getTrip(trip.id)!!.events.first()
        assertEquals(FeedbackVerdict.WRONG_EVENT, event.feedback?.verdict)
        assertTrue(event.corrected)
    }

    @Test
    fun deleteTrip_cascadesChildren() = runBlocking {
        val trip = sampleTrip()
        repository.saveTrip(trip, listOf(samplePrompt(trip.id)))
        repository.deleteTrip(trip.id)
        assertNull(repository.getTrip(trip.id))
        assertEquals(0, repository.countTrips())
    }

    @Test
    fun exportJson_containsOnlyInterpretationData() = runBlocking {
        val trip = sampleTrip()
        repository.saveTrip(trip, listOf(samplePrompt(trip.id)))
        val json = repository.exportJson(nowMillis = 42L)
        assertTrue(json.contains(trip.id))
        assertTrue(json.contains("TAILGATING"))
        assertTrue(json.contains("匝道并线时，你跟得太近"))
        assertFalse(json.contains("telemetry"))
        assertTrue(json.contains("\"formatVersion\": 1"))
    }

    private fun sampleTrip(): AnalyzedTrip {
        val start = 1_764_000_000_000L
        val event = DrivingEvent(
            id = "event-1",
            type = EventType.TAILGATING,
            startMillis = start + 60_000L,
            endMillis = start + 65_000L,
            durationSeconds = 5.0,
            peakValue = 0.76,
            severity = EventSeverity.MODERATE,
            confidence = 0.82,
            scene = RoadScene.RAMP,
            speedMps = 11.0,
            evidence = EventEvidence(
                peakValue = 0.76,
                durationSeconds = 5.0,
                speedMps = 11.0,
                distanceMeters = 8.4,
                timeHeadwaySeconds = 0.76,
                preEventTimeHeadwaySeconds = 1.01,
                postEventTimeHeadwaySeconds = 1.8,
                reasons = listOf("最小车距 0.76 秒", "最近约 8.4 米"),
            ),
            explanation = EventExplanation(
                headline = "匝道并线时，你跟得太近",
                whatHappened = "在匝道并线上，你与前车最近约 8.4 米。",
                why = "进弯前没有留出余量。",
                whatYouDid = "松油后把车距恢复到 1.8 秒。",
                nextAction = "进匝道前 2 秒松油，把车距留到 2 秒。",
                evidenceLine = "最小车距 0.76 秒 · 约 8.4 米 · 视觉估算",
            ),
        )
        return AnalyzedTrip(
            id = "trip-test-1",
            startedAtMillis = start,
            endedAtMillis = start + 600_000L,
            source = TripSource.REAL,
            distanceMeters = 1000.0,
            durationSeconds = 600.0,
            avgSpeedMps = 1.67,
            maxSpeedMps = 14.0,
            events = listOf(event),
            telemetry = listOf(
                TelemetryPoint(
                    timestampMillis = start,
                    elapsedSeconds = 0.0,
                    speedMps = 10.0,
                    longitudinalAccel = 0.0,
                    lateralAccel = 0.0,
                    timeHeadwaySeconds = 1.5,
                    leadDistanceMeters = 15.0,
                    laneOffsetMeters = 0.1,
                    scene = RoadScene.RAMP,
                ),
            ),
            route = listOf(
                RoutePoint(start, 31.2304, 121.4737, 10.0),
                RoutePoint(start + 1_000L, 31.2305, 121.4738, 11.0),
            ),
            sceneSegments = listOf(
                SceneSegment(start, start + 600_000L, RoadScene.RAMP, 0.88, false),
            ),
            visionSummary = VisionSummary(
                laneFrameRatio = 0.8,
                leadFrameRatio = 0.9,
                medianTimeHeadwaySeconds = 1.6,
                p10TimeHeadwaySeconds = 0.8,
                minTimeHeadwaySeconds = 0.76,
                secondsBelowOneSecond = 20.0,
                secondsBelowSevenTenths = 4.0,
                maxLaneOffsetMeters = 0.4,
                meanLaneConfidence = 0.8,
                framesAnalyzed = 300,
            ),
            dataQuality = DataQuality(
                imuAvailable = true,
                gpsAvailable = true,
                cameraAvailable = true,
                attitudeAvailable = true,
                gpsCoverage = 0.95,
                cameraCoverage = 0.9,
                score = 0.88,
                degradations = emptyList(),
            ),
        )
    }

    private fun samplePrompt(tripId: String): PromptRecord = PromptRecord(
        id = "prompt-1",
        tripId = tripId,
        eventId = "event-1",
        eventType = EventType.TAILGATING,
        level = TimingLevel.L0,
        action = PromptAction.DEFER,
        channel = PromptChannel.CARD,
        message = "匝道并线时，你跟得太近",
        decidedAtMillis = 1_764_000_100_000L,
        reason = "停车后复盘",
    )
}
