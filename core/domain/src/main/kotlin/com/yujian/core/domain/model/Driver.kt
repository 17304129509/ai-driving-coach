package com.yujian.core.domain.model

/**
 * A local driver profile. Data owned by a profile is isolated by its [id]; no
 * account or backend is required.
 */
data class DriverProfile(
    val id: String,
    val nickname: String,
    val drivingYears: Int?,
    val vehicle: String?,
    val routeAlias: String?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    companion object {
        const val DEFAULT_ID = "driver-local"
        const val DEFAULT_NICKNAME = "本机驾驶员"
    }
}
