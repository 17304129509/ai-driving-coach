package com.yujian.core.data.db

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import com.yujian.core.data.repository.RoadReplayImportResult
import com.yujian.core.data.repository.TripRepository
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DataQuality
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventExplanation
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.VisionSummary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 1 号迭代的数据归属回归：按驾驶员隔离行程与反馈，重复导入保留反馈，
 * 同一文件可被不同驾驶员各自导入而不覆盖。
 */
@RunWith(AndroidJUnit4::class)
class Role1OwnershipTest {

    private lateinit var database: YujianDatabase
    private lateinit var repository: TripRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = androidx.room.Room.inMemoryDatabaseBuilder(context, YujianDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = TripRepository(database.tripDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun tripsAreVisibleOnlyToTheirOwner() = runBlocking {
        val a = sampleTrip("trip-a")
        val b = sampleTrip("trip-b")
        repository.saveTrip(a, emptyList(), ownerId = "driver-a")
        repository.saveTrip(b, emptyList(), ownerId = "driver-b")

        assertNotNull(repository.getTrip("trip-a", "driver-a"))
        assertNull(repository.getTrip("trip-a", "driver-b"))
        assertEquals(listOf("trip-a"), repository.getAllTrips("driver-a").map { it.id })
        assertEquals(listOf("trip-b"), repository.getAllTrips("driver-b").map { it.id })

        // Deleting from the wrong owner must not remove the trip.
        repository.deleteTrip("trip-a", "driver-b")
        assertNotNull(repository.getTrip("trip-a", "driver-a"))
    }

    @Test
    fun duplicateImportKeepsFeedbackAndDifferentOwnersGetSeparateIds() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun sampleStream() = context.assets.open("Yujian-KITTI-replay.json")

        val first = repository.importRoadReplayResult(sampleStream(), now = 1_700_000_000_000L, ownerId = "driver-a")
        val imported = first as RoadReplayImportResult.Imported
        val eventId = repository.getTripWithPrompts(imported.tripId, "driver-a")!!.first.events.first().id
        repository.submitEventFeedback(eventId, FeedbackVerdict.WRONG_LEAD, "前车选错了", 1L)

        val second = repository.importRoadReplayResult(sampleStream(), now = 1_700_000_100_000L, ownerId = "driver-a")
        val existing = second as RoadReplayImportResult.Existing
        assertEquals(imported.tripId, existing.tripId)
        val kept = repository.getTripWithPrompts(existing.tripId, "driver-a")!!.first.events.first()
        assertEquals(FeedbackVerdict.WRONG_LEAD, kept.feedback?.verdict)

        val other = repository.importRoadReplayResult(sampleStream(), now = 1_700_000_200_000L, ownerId = "driver-b")
        val importedByB = other as RoadReplayImportResult.Imported
        assertNotEquals(imported.tripId, importedByB.tripId)
        assertNull(repository.getTripWithPrompts(imported.tripId, "driver-b"))
        assertNotNull(repository.getTripWithPrompts(importedByB.tripId, "driver-b"))

        val invalid = repository.importRoadReplayResult("{\"format\":\"wrong\"}".byteInputStream(), ownerId = "driver-a")
        assertTrue(invalid is RoadReplayImportResult.Invalid)
        val invalidResult = invalid as RoadReplayImportResult.Invalid
        assertFalse(invalidResult.field.isBlank())
        assertFalse(invalidResult.reason.isBlank())
    }

    private fun sampleTrip(id: String): AnalyzedTrip {
        val start = 1_764_000_000_000L
        val event = DrivingEvent(
            id = "event-$id",
            type = EventType.TAILGATING,
            startMillis = start + 60_000L,
            endMillis = start + 65_000L,
            durationSeconds = 5.0,
            peakValue = 0.76,
            severity = EventSeverity.MODERATE,
            confidence = 0.82,
            scene = RoadScene.RAMP,
            speedMps = 11.0,
            evidence = EventEvidence(0.76, 5.0, 11.0, distanceMeters = 8.4, timeHeadwaySeconds = 0.76),
            explanation = EventExplanation(
                headline = "匝道并线时，你跟得太近",
                whatHappened = "前车最近约 8.4 米",
                why = "进弯前没有留出余量",
                whatYouDid = "松油后恢复车距",
                nextAction = "进匝道前 2 秒松油",
                evidenceLine = "最小车距 0.76 秒",
            ),
        )
        return AnalyzedTrip(
            id = id,
            startedAtMillis = start,
            endedAtMillis = start + 600_000L,
            source = TripSource.REAL,
            distanceMeters = 1000.0,
            durationSeconds = 600.0,
            avgSpeedMps = 1.67,
            maxSpeedMps = 14.0,
            events = listOf(event),
            telemetry = emptyList(),
            route = emptyList(),
            sceneSegments = emptyList(),
            visionSummary = VisionSummary.EMPTY,
            dataQuality = DataQuality(
                imuAvailable = true,
                gpsAvailable = true,
                cameraAvailable = true,
                attitudeAvailable = true,
                gpsCoverage = 0.9,
                cameraCoverage = 0.9,
                score = 0.88,
                degradations = emptyList(),
            ),
        )
    }
}
