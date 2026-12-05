package com.yujian.core.data.repository

import com.yujian.core.data.db.Mappers.toDomain
import com.yujian.core.data.db.Mappers.toEntity
import com.yujian.core.data.db.TripDao
import com.yujian.core.data.db.WeeklyReportDao
import com.yujian.core.domain.model.WeeklyReport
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

    suspend fun generate(nowMillis: Long = System.currentTimeMillis()): WeeklyReport {
        val weekStart = generator.weekStartEpochDay(nowMillis)
        val weekStartMillis = LocalDate.ofEpochDay(weekStart).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val weekEndMillis = LocalDate.ofEpochDay(weekStart + 7).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val previousStart = weekStart - 7
        val previousStartMillis = LocalDate.ofEpochDay(previousStart).atStartOfDay(zoneId).toInstant().toEpochMilli()

        val currentDetails = tripDao.loadTripsSince(weekStartMillis)
            .filter { it.trip.endedAt < weekEndMillis }
        val previousDetails = tripDao.loadTripsSince(previousStartMillis)
            .filter { it.trip.endedAt < weekStartMillis }
        val currentTrips = currentDetails
            .map { it.toDomain() }
            .filter { it.source != com.yujian.core.domain.model.TripSource.PREVIEW }
        val previousTrips = previousDetails
            .map { it.toDomain() }
            .filter { it.source != com.yujian.core.domain.model.TripSource.PREVIEW }
        val prompts = currentDetails
            .filter { it.trip.source != com.yujian.core.domain.model.TripSource.PREVIEW.name }
            .flatMap { details -> tripDao.loadPrompts(details.trip.id).map { it.toDomain() } }
        val portfolio = habitRepository.loadPortfolio(nowMillis)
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
        reportDao.upsert(report.toEntity())
        return report
    }

    suspend fun latest(): WeeklyReport? = reportDao.latest()?.toDomain()

    suspend fun byWeek(weekStartEpochDay: Long): WeeklyReport? =
        reportDao.byWeek(weekStartEpochDay)?.toDomain()

    fun observeRecent(limit: Int = 8): Flow<List<WeeklyReport>> =
        reportDao.observeRecent(limit).map { reports -> reports.map { it.toDomain() } }

    suspend fun clearAll() = reportDao.clearAll()
}
