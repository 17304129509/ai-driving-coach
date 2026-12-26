package com.yujian.drive.camera

import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventEvidence
import com.yujian.core.domain.model.EventSeverity
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoArchivePlannerTest {

    private fun event(
        id: String,
        type: EventType,
        startMs: Long,
        endMs: Long,
        corrected: Boolean = false,
    ): DrivingEvent {
        val durationSec = ((endMs - startMs) / 1000.0).coerceAtLeast(0.5)
        return DrivingEvent(
            id = id,
            type = type,
            startMillis = startMs,
            endMillis = endMs,
            durationSeconds = durationSec,
            scene = RoadScene.URBAN,
            peakValue = 4.2,
            severity = EventSeverity.MODERATE,
            confidence = 0.85,
            evidence = EventEvidence(
                peakValue = 4.2,
                durationSeconds = durationSec,
                speedMps = 12.0,
            ),
            corrected = corrected,
        )
    }

    @Test
    fun eventClipWindowPlanner_mergesOverlappingWindowsAndSkipsCorrected() {
        val tripStart = 1_000_000L
        val events = listOf(
            event("e1", EventType.HARSH_BRAKE, tripStart + 10_000L, tripStart + 12_000L),
            // Overlaps with e1 after ±8s padding (22s - 8s = 14s <= 12s + 8s = 20s)
            event("e2", EventType.TAILGATING, tripStart + 22_000L, tripStart + 25_000L),
            // Corrected event must be skipped
            event("e3", EventType.HARSH_CORNER, tripStart + 60_000L, tripStart + 62_000L, corrected = true),
            // Distinct later event clamped to video end
            event("e4", EventType.LANE_DEPARTURE, tripStart + 115_000L, tripStart + 118_000L),
        )

        val windows = EventClipWindowPlanner.plan(
            tripStartedAtMillis = tripStart,
            videoDurationMs = 120_000L,
            events = events,
            paddingMs = 8_000L,
        )

        assertEquals(2, windows.size)
        assertEquals(listOf("e1", "e2"), windows[0].eventIds)
        assertEquals(2_000L, windows[0].startOffsetMs)
        assertEquals(33_000L, windows[0].endOffsetMs)
        assertTrue(windows[0].label.contains("急刹"))

        assertEquals(listOf("e4"), windows[1].eventIds)
        assertEquals(107_000L, windows[1].startOffsetMs)
        assertEquals(120_000L, windows[1].endOffsetMs)
    }

    @Test
    fun videoArchiveManifest_roundTripsJsonAndComputesSavings() {
        val manifest = VideoArchiveManifest(
            tripId = "trip-42",
            archivedAtMillis = 999L,
            originalBytes = 1_000_000_000L,
            archivedBytes = 50_000_000L,
            overviewVideoPath = "/tmp/overview.mp4",
            eventClips = listOf(
                EventVideoClip(
                    clipId = "clip-01",
                    eventIds = listOf("e1"),
                    label = "急刹",
                    startOffsetMs = 2_000L,
                    endOffsetMs = 20_000L,
                    videoPath = "/tmp/clip-01.mp4",
                    keyframePath = "/tmp/clip-01.webp",
                    sizeBytes = 4_000_000L,
                ),
            ),
        )
        assertEquals(95, manifest.savedPercent)

        val decoded = VideoArchiveManifest.fromJsonString(manifest.toJsonString())
        assertNotNull(decoded)
        assertEquals("trip-42", decoded!!.tripId)
        assertEquals(VideoArchiveManifest.TIER_EVENT_HEVC_V1, decoded.archiveTier)
        assertEquals(1, decoded.eventClips.size)
        assertEquals(95, decoded.savedPercent)
    }

    @Test
    fun videoRecordingProfile_parsesFallbackSafely() {
        assertEquals(VideoRecordingProfile.COMPACT, VideoRecordingProfile.fromId("compact"))
        assertEquals(VideoRecordingProfile.HIGH, VideoRecordingProfile.fromId("HIGH"))
        assertEquals(VideoRecordingProfile.BALANCED, VideoRecordingProfile.fromId("unknown"))
        assertTrue(VideoRecordingProfile.COMPACT.targetBitrateBps < VideoRecordingProfile.BALANCED.targetBitrateBps)
        assertTrue(VideoRecordingProfile.BALANCED.targetBitrateBps < VideoRecordingProfile.HIGH.targetBitrateBps)
    }
}
