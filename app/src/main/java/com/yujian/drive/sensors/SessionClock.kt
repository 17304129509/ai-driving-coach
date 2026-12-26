package com.yujian.drive.sensors

import android.os.SystemClock

/**
 * One clock mapping for a whole drive: monotonic elapsedRealtimeNanos -> wall millis.
 *
 * The camera frame, each IMU event and each GPS fix are converted through this same
 * mapping. A wall-clock change (NTP, user, timezone tooling) mid-drive therefore can no
 * longer reorder or stretch samples, while the persisted timestamps stay meaningful
 * wall times relative to the session start.
 */
class SessionClock(
    val startWallMillis: Long,
    val startElapsedRealtimeNanos: Long,
) {
    fun wallMillisForElapsedNanos(elapsedRealtimeNanos: Long): Long {
        if (elapsedRealtimeNanos <= 0L) return wallMillisNow()
        return startWallMillis + (elapsedRealtimeNanos - startElapsedRealtimeNanos) / 1_000_000L
    }

    fun wallMillisNow(): Long = wallMillisForElapsedNanos(SystemClock.elapsedRealtimeNanos())

    companion object {
        fun start(): SessionClock = SessionClock(
            startWallMillis = System.currentTimeMillis(),
            startElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos(),
        )
    }
}
