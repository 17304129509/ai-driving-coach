package com.yujian.core.data.repository

import com.yujian.core.data.db.FocusHabitDao
import com.yujian.core.data.db.Mappers.toDomain
import com.yujian.core.data.db.Mappers.toEntity
import com.yujian.core.data.db.TripDao
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.FocusHabit
import com.yujian.core.domain.model.HabitConfig
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.core.domain.model.TripSource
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
        source: TripSource = TripSource.REAL,
        persistFocus: Boolean = true,
        ownerId: String = DriverProfile.DEFAULT_ID,
    ): HabitPortfolio {
        require(source == TripSource.REAL || source == TripSource.DEMO)
        val since = nowMillis - windowDays.toLong() * 86_400_000L
        val trips = tripDao.loadSourceSince(ownerId, source.name, since)
            .filter { it.trip.endedAt <= nowMillis }.map { it.toDomain() }
        val useSavedFocus = source == TripSource.REAL && persistFocus
        val existingFocus = if (useSavedFocus) focusDao.current(ownerId)?.toDomain() else null
        val portfolio = HabitProfiler(config, zoneId).build(
            HabitBuildInput(
                trips = trips,
                nowMillis = nowMillis,
                existingFocus = existingFocus,
                windowDays = windowDays,
            ),
        )
        if (useSavedFocus) portfolio.focus?.let { focusDao.upsert(it.toEntity(ownerId)) }
        return portfolio
    }

    suspend fun currentFocus(ownerId: String = DriverProfile.DEFAULT_ID): FocusHabit? =
        focusDao.current(ownerId)?.toDomain()

    suspend fun clearFocus(ownerId: String) = focusDao.clear(ownerId)

    /** Legacy global clear used by the existing "delete all data" action. */
    suspend fun clearFocus() = focusDao.clear()
}
