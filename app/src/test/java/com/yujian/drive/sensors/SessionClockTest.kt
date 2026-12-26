package com.yujian.drive.sensors

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionClockTest {

    @Test
    fun mapsElapsedRealtimeToConsistentWallTime() {
        val clock = SessionClock(
            startWallMillis = 1_700_000_000_000L,
            startElapsedRealtimeNanos = 5_000_000_000L,
        )
        assertEquals(
            1_700_000_000_000L,
            clock.wallMillisForElapsedNanos(5_000_000_000L),
        )
        assertEquals(
            1_700_000_001_250L,
            clock.wallMillisForElapsedNanos(6_250_000_000L),
        )
    }
}
