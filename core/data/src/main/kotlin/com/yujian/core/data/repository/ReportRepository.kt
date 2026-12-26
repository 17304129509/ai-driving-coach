package com.yujian.core.data.repository

import com.yujian.core.data.db.Mappers.toDomain
import com.yujian.core.data.db.Mappers.toEntity
import com.yujian.core.data.db.TripDao
import com.yujian.core.data.db.WeeklyReportDao
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.report.WeeklyReportGenerator
import com.yujian.core.domain.report.WeeklyReportInput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.ZoneId

class ReportRepository(
    private val tripDao: TripDao,
    private val reportDao: WeeklyReportDao,
    private val habitRepository: HabitRepository,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    private val generator = WeeklyReportGenerator(zoneId)

    suspend fun generate(
        nowMillis: Long = System.currentTimeMillis(),
        source: TripSource = TripSource.REAL,
        persist: Boolean = true,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): WeeklyReport {
        require(source == TripSource.REAL || source == TripSource.DEMO)
        val weekStart = generator.weekStartEpochDay(nowMillis)
        val weekStartMillis = LocalDate.ofEpochDay(weekStart).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val weekEndMillis = LocalDate.ofEpochDay(weekStart + 7).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val previousStart = weekStart - 7
        val previousStartMillis = LocalDate.ofEpochDay(previousStart).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val details = tripDao.loadSourceSince(ownerId, source.name, previousStartMillis)
        val currentDetails = details.filter { it.trip.endedAt in weekStartMillis until weekEndMillis && it.trip.endedAt <= nowMillis }
        val currentTrips = currentDetails.map { it.toDomain() }
        val previousTrips = details.filter { it.trip.endedAt < weekStartMillis }.map { it.toDomain() }
        val prompts = currentDetails.flatMap { trip -> trip.prompts.map { it.toDomain() } }
        val portfolio = habitRepository.loadPortfolio(
            nowMillis,
            source = source,
            persistFocus = persist,
            ownerId = ownerId,
        )
        val report = generator.generate(
            WeeklyReportInput(
                weekStartEpochDay = weekStart,
                nowMillis = nowMillis,
                trips = currentTrips,
                previousTrips = previousTrips,
                portfolio = portfolio,
                prompts = prompts,
            ),
        )
        if (persist && source == TripSource.REAL) reportDao.upsert(report.toEntity(ownerId))
        return report
    }

    suspend fun history(
        source: TripSource,
        now: Long,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): List<WeeklyReport> {
        val beginning = LocalDate.ofEpochDay(generator.weekStartEpochDay(now))
            .atStartOfDay(zoneId).toInstant().toEpochMilli()
        return tripDao.sourceEndDates(ownerId, source.name, beginning).asSequence()
            .map { generator.weekStartEpochDay(it) }.distinct().take(7).toList()
            .map { day ->
                val end = LocalDate.ofEpochDay(day + 7).atStartOfDay(zoneId).toInstant().toEpochMilli()
                generate(end - 1, source, persist = false, ownerId = ownerId)
            }
    }

    suspend fun publicReplaySummary(
        now: Long = System.currentTimeMillis(),
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): ReplaySummary {
        val week = generator.weekStartEpochDay(now)
        fun at(day: Long) = LocalDate.ofEpochDay(day).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val start = at(week)
        val trips = tripDao.loadSourceSince(ownerId, TripSource.PUBLIC_REPLAY.name, at(week - 7))
            .map { it.toDomain() }
        val current = trips.filter { it.endedAtMillis in start..now }
        val prior = trips.filter { it.endedAtMillis < start }
        val events = current.flatMap { it.events }
        val suspected = events.filter { it.replay?.suspected == true && !it.corrected }
        fun rate(group: List<com.yujian.core.domain.model.AnalyzedTrip>): Double? {
            val valid = group.filter { it.eligibleFollowMs > 0 }
            val time = valid.sumOf { it.eligibleFollowMs }
            if (valid.size < 2 || time < 180_000) return null
            val count = valid.sumOf { trip -> trip.events.count { event ->
                val replay = event.replay
                replay?.suspected == true && !event.corrected && replay.laneId?.let { it in 1L..5L } == true
            } }
            return count * 600_000.0 / time
        }
        return ReplaySummary(
            current.size, current.sumOf { it.eligibleFollowMs }, suspected.size,
            events.count { it.replay?.suspected == false },
            events.mapNotNull { it.feedback?.verdict }.groupingBy { it }.eachCount(),
            rate(current), rate(prior), suspected.any { it.feedback?.verdict == com.yujian.core.domain.model.FeedbackVerdict.RIGHT },
        )
    }

    suspend fun latest(ownerId: String = DriverProfile.DEFAULT_ID): WeeklyReport? =
        reportDao.latest(ownerId)?.toDomain()

    suspend fun byWeek(
        weekStartEpochDay: Long,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): WeeklyReport? = reportDao.byWeek(ownerId, weekStartEpochDay)?.toDomain()

    fun observeRecent(
        limit: Int = 8,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): Flow<List<WeeklyReport>> =
        reportDao.observeRecent(ownerId, limit).map { reports -> reports.map { it.toDomain() } }

    suspend fun clearAll() = reportDao.clearAll()

    suspend fun clearAllForOwner(ownerId: String) = reportDao.clearAllForOwner(ownerId)
}

data class ReplaySummary(
    val trips: Int,
    val eligibleMs: Long,
    val suspected: Int,
    val pending: Int,
    val feedback: Map<com.yujian.core.domain.model.FeedbackVerdict, Int>,
    val currentRate: Double?,
    val priorRate: Double?,
    val confirmedExample: Boolean,
)
