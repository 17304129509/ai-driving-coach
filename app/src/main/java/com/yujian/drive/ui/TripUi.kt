package com.yujian.drive.ui

import com.yujian.core.data.repository.TripSummary
import com.yujian.core.domain.model.TripSource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One definition of "valid trip" for the first-run progress shown on the
 * overview and habits page: an owned real trip of at least 30 seconds with at
 * least one working behaviour signal (IMU or GPS). Camera evidence is tracked
 * separately, so a camera-less trip still advances the count and is flagged.
 */
fun TripSummary.isValidProgressTrip(): Boolean =
    source == TripSource.REAL &&
        durationSeconds >= 30.0 &&
        (imuAvailable || gpsAvailable)

fun TripSummary.localDate(zoneId: ZoneId = ZoneId.systemDefault()): LocalDate =
    Instant.ofEpochMilli(endedAtMillis).atZone(zoneId).toLocalDate()

fun TripSummary.isOnLocalDay(
    day: LocalDate,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Boolean = localDate(zoneId) == day

/** Human-readable list of collection gaps for the trip list. */
fun TripSummary.missingCollectionLabels(): List<String> = buildList {
    if (!cameraAvailable) add("前车画面")
    if (!gpsAvailable) add("定位")
    if (!imuAvailable) add("IMU")
}

fun TripSummary.matchesQuery(query: String): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return true
    return listOf(
        id,
        source.sourceLabel(),
        source.sourceDetailLabel(),
        notes.orEmpty(),
        eventTypes.joinToString(" ") { it.labelZh },
    ).any { it.lowercase().contains(needle) }
}
