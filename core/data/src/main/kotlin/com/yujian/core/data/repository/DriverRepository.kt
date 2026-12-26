package com.yujian.core.data.repository

import com.yujian.core.data.db.DriverDao
import com.yujian.core.data.db.DriverProfileEntity
import com.yujian.core.data.db.FocusHabitDao
import com.yujian.core.data.db.TripDao
import com.yujian.core.data.db.WeeklyReportDao
import com.yujian.core.data.settings.SettingsRepository
import com.yujian.core.domain.model.DriverProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.util.UUID

data class DriverDeleteImpact(
    val tripCount: Int,
    val mediaCount: Int,
    /**
     * Reserved for the future practice store. The current schema has no practice
     * records, so this is always 0 until that repository is wired in here.
     */
    val practiceCount: Int,
)

sealed interface DriverDeleteResult {
    data class Deleted(val deletedId: String, val nextActiveDriverId: String?) : DriverDeleteResult
    data object NotFound : DriverDeleteResult
}

class DriverRepository(
    private val driverDao: DriverDao,
    private val tripDao: TripDao,
    private val reportDao: WeeklyReportDao,
    private val focusDao: FocusHabitDao,
    private val settingsRepository: SettingsRepository,
) {
    val activeDriverId: Flow<String> = settingsRepository.activeDriverId

    val profiles: Flow<List<DriverProfile>> = driverDao.observeProfiles()
        .map { entities -> entities.map { it.toDomain() } }

    val activeProfile: Flow<DriverProfile?> = combine(profiles, activeDriverId) { profiles, activeId ->
        profiles.firstOrNull { it.id == activeId }
    }

    /**
     * Creates a profile. When there is no active driver yet, the new profile
     * becomes active; otherwise the current selection is left untouched.
     */
    suspend fun create(
        nickname: String,
        drivingYears: Int?,
        vehicle: String?,
        routeAlias: String?,
    ): DriverProfile {
        val cleanNickname = nickname.trim()
        require(cleanNickname.isNotEmpty()) { "驾驶员昵称不能为空" }
        val now = System.currentTimeMillis()
        val profile = DriverProfile(
            id = "driver-${UUID.randomUUID()}",
            nickname = cleanNickname,
            drivingYears = drivingYears,
            vehicle = vehicle?.trim()?.takeIf { it.isNotEmpty() },
            routeAlias = routeAlias?.trim()?.takeIf { it.isNotEmpty() },
            createdAt = now,
            updatedAt = now,
        )
        driverDao.upsert(profile.toEntity())
        if (settingsRepository.currentActiveDriverId().isBlank()) {
            settingsRepository.setActiveDriver(profile.id)
        }
        return profile
    }

    /** Updates an existing profile. Returns null when [id] no longer exists. */
    suspend fun update(
        id: String,
        nickname: String,
        drivingYears: Int?,
        vehicle: String?,
        routeAlias: String?,
    ): DriverProfile? {
        val cleanNickname = nickname.trim()
        require(cleanNickname.isNotEmpty()) { "驾驶员昵称不能为空" }
        val existing = driverDao.load(id)?.toDomain() ?: return null
        val updated = existing.copy(
            nickname = cleanNickname,
            drivingYears = drivingYears,
            vehicle = vehicle?.trim()?.takeIf { it.isNotEmpty() },
            routeAlias = routeAlias?.trim()?.takeIf { it.isNotEmpty() },
            updatedAt = System.currentTimeMillis(),
        )
        driverDao.upsert(updated.toEntity())
        return updated
    }

    /** Switches only to an existing profile. */
    suspend fun switchTo(id: String): Boolean {
        if (!driverDao.exists(id)) return false
        settingsRepository.setActiveDriver(id)
        return true
    }

    suspend fun deleteImpact(id: String): DriverDeleteImpact = DriverDeleteImpact(
        tripCount = tripDao.countTrips(id),
        mediaCount = tripDao.countTripsWithVideo(id),
        practiceCount = 0,
    )

    /**
     * Deletes a profile and all of its owned trips/reports/focus state. If the
     * deleted profile was active, the first remaining profile becomes active; when
     * none remain the active id is explicitly cleared and no default is recreated.
     */
    suspend fun delete(id: String): DriverDeleteResult {
        if (!driverDao.exists(id)) return DriverDeleteResult.NotFound
        val wasActive = settingsRepository.currentActiveDriverId() == id

        tripDao.deleteTripsForOwner(id)
        reportDao.clearAllForOwner(id)
        focusDao.clear(id)
        driverDao.delete(id)

        val remaining = driverDao.loadProfiles()
        val nextActiveId = if (wasActive) {
            val next = remaining.firstOrNull()?.id
            settingsRepository.setActiveDriver(next.orEmpty())
            next
        } else {
            settingsRepository.currentActiveDriverId().takeIf { it.isNotBlank() }
        }
        return DriverDeleteResult.Deleted(deletedId = id, nextActiveDriverId = nextActiveId)
    }
}

private fun DriverProfileEntity.toDomain(): DriverProfile = DriverProfile(
    id = id,
    nickname = nickname,
    drivingYears = drivingYears,
    vehicle = vehicle,
    routeAlias = routeAlias,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun DriverProfile.toEntity(): DriverProfileEntity = DriverProfileEntity(
    id = id,
    nickname = nickname,
    drivingYears = drivingYears,
    vehicle = vehicle,
    routeAlias = routeAlias,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
