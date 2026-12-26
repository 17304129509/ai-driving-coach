package com.yujian.drive.ui

import com.yujian.core.data.repository.TripSummary
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.TripSource
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripUiTest {

    private fun summary(
        id: String = "trip-1",
        source: TripSource = TripSource.REAL,
        durationSeconds: Double = 60.0,
        imu: Boolean = true,
        gps: Boolean = true,
        camera: Boolean = true,
        notes: String? = null,
        eventTypes: Set<EventType> = setOf(EventType.TAILGATING),
    ) = TripSummary(
        id = id,
        startedAtMillis = 0L,
        endedAtMillis = 1_000L,
        distanceKm = 1.0,
        durationSeconds = durationSeconds,
        eventCount = eventTypes.size,
        tailgatingCount = if (EventType.TAILGATING in eventTypes) 1 else 0,
        harshBrakeCount = 0,
        source = source,
        dataQualityScore = 0.8,
        hasVideo = false,
        imuAvailable = imu,
        gpsAvailable = gps,
        cameraAvailable = camera,
        eventTypes = eventTypes,
        notes = notes,
    )

    @Test
    fun validProgressNeedsRealTripDurationAndBehaviourSignal() {
        assertTrue(summary().isValidProgressTrip())
        assertFalse(summary(durationSeconds = 29.0).isValidProgressTrip())
        assertFalse(summary(source = TripSource.DEMO).isValidProgressTrip())
        assertFalse(summary(source = TripSource.PREVIEW).isValidProgressTrip())
        assertFalse(summary(imu = false, gps = false).isValidProgressTrip())
        // Camera evidence is tracked separately; a camera-less real trip still counts.
        assertTrue(summary(camera = false).isValidProgressTrip())
    }

    @Test
    fun missingCollectionLabelsAreSpecific() {
        assertEquals(emptyList<String>(), summary().missingCollectionLabels())
        assertEquals(listOf("前车画面"), summary(camera = false).missingCollectionLabels())
        assertEquals(listOf("前车画面", "定位", "IMU"), summary(camera = false, gps = false, imu = false).missingCollectionLabels())
    }

    @Test
    fun searchMatchesNotesTypesAndSourceLabels() {
        val trip = summary(notes = "晚高峰匝道回放", eventTypes = setOf(EventType.HARSH_BRAKE))
        assertTrue(trip.matchesQuery("晚高峰"))
        assertTrue(trip.matchesQuery("急刹"))
        assertTrue(trip.matchesQuery("真实采集"))
        assertFalse(trip.matchesQuery("夜间"))
        assertTrue(trip.matchesQuery("  "))
    }

    @Test
    fun localDayUsesProvidedZone() {
        val zone = ZoneId.of("Asia/Shanghai")
        val trip = summary()
        assertEquals(LocalDate.of(1970, 1, 1), trip.localDate(zone))
        assertTrue(trip.isOnLocalDay(LocalDate.of(1970, 1, 1), zone))
        assertFalse(trip.isOnLocalDay(LocalDate.of(1970, 1, 2), zone))
    }
}
