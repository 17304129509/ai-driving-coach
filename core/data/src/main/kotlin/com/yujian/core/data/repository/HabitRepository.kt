package com.yujian.core.data.repository

import com.yujian.core.data.db.FocusHabitDao
import com.yujian.core.data.db.Mappers.toDomain
import com.yujian.core.data.db.Mappers.toEntity
import com.yujian.core.data.db.TripDao
import com.yujian.core.domain.model.FocusHabit
import com.yujian.core.domain.model.HabitConfig
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.core.domain.profile.HabitBuildInput
import com.yujian.core.domain.profile.HabitProfiler
import java.time.ZoneId

class HabitRepository(
    private val tripDao: TripDao,
    private val focusDao: FocusHabitDao,
    private val config: HabitConfig = HabitConfig(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    suspend fun loadPortfolio(
        nowMillis: Long = System.currentTimeMillis(),
        windowDays: Int = config.windowDays,
    ): HabitPortfolio {
        val since = nowMillis - windowDays.toLong() * 86_400_000L
        val trips = tripDao.loadTripsSince(since)
            .map { it.toDomain() }
            .filter { it.source != com.yujian.core.domain.model.TripSource.PREVIEW }
        val existingFocus = focusDao.current()?.toDomain()
        val portfolio = HabitProfiler(config, zoneId).build(
            HabitBuildInput(
                trips = trips,
                nowMillis = nowMillis,
                existingFocus = existingFocus,
                windowDays = windowDays,
            ),
        )
        portfolio.focus?.let { focusDao.upsert(it.toEntity()) }
        return portfolio
    }

    suspend fun currentFocus(): FocusHabit? = focusDao.current()?.toDomain()

    suspend fun clearFocus() = focusDao.clear()
}
