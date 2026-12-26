package com.yujian.core.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.QuietMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "yujian_settings")

class SettingsRepository(
    private val context: Context,
) {
    private object Keys {
        // Legacy global preference keys. Quiet/voice/haptics are kept as the default
        // driver's fallback so existing installations do not lose their settings.
        val quietMode = stringPreferencesKey("quiet_mode")
        val voice = booleanPreferencesKey("voice_enabled")
        val haptics = booleanPreferencesKey("haptics_enabled")

        // Device/global preferences.
        val video = booleanPreferencesKey("video_enabled")
        val economy = booleanPreferencesKey("economy_mode")
        val consent = booleanPreferencesKey("consent_given")
        val onboarding = booleanPreferencesKey("onboarding_done")
        val demo = booleanPreferencesKey("show_demo_data")
        val demoSeeded = booleanPreferencesKey("demo_seeded")
        val baidu = booleanPreferencesKey("baidu_enabled")
        val recordFollowSystemRotation = booleanPreferencesKey("record_follow_system_rotation")
        val rawCaptureEnabled = booleanPreferencesKey("raw_capture_enabled")
        val aiMaster = booleanPreferencesKey("ai_master_enabled")
        val aiEventExplain = booleanPreferencesKey("ai_event_explain_enabled")
        val aiWeeklySummary = booleanPreferencesKey("ai_weekly_summary_enabled")
        val aiProxyUrl = stringPreferencesKey("ai_proxy_base_url")
        val vehicleBackend = stringPreferencesKey("vehicle_backend")
        val videoQualityProfile = stringPreferencesKey("video_quality_profile")
        val autoArchiveVideo = booleanPreferencesKey("auto_archive_video")
        val activeDriver = stringPreferencesKey("active_driver_id")

        // Per-driver preferences, prefixed with driver_<id>_.
        fun driverQuietMode(driverId: String) = stringPreferencesKey("driver_${driverId}_quiet_mode")
        fun driverVoice(driverId: String) = booleanPreferencesKey("driver_${driverId}_voice_enabled")
        fun driverHaptics(driverId: String) = booleanPreferencesKey("driver_${driverId}_haptics_enabled")
        fun driverReportPeriodDays(driverId: String) = intPreferencesKey("driver_${driverId}_report_period_days")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences -> preferences.toSettings() }

    /** Emits the persisted active driver id; an explicit empty string means no driver. */
    val activeDriverId: Flow<String> = settings.map { it.activeDriverId }.distinctUntilChanged()

    suspend fun currentActiveDriverId(): String = activeDriverId.first()

    private fun Preferences.toSettings(): AppSettings {
        val active = this[Keys.activeDriver] ?: DriverProfile.DEFAULT_ID
        val hasDriver = active.isNotBlank()
        val defaultDriverLegacyFallback = active == DriverProfile.DEFAULT_ID

        val quietRaw = when {
            !hasDriver -> null
            this[Keys.driverQuietMode(active)] != null -> this[Keys.driverQuietMode(active)]
            defaultDriverLegacyFallback -> this[Keys.quietMode]
            else -> null
        }
        val quietMode = runCatching {
            QuietMode.valueOf(quietRaw ?: QuietMode.BALANCED.name)
        }.getOrDefault(QuietMode.BALANCED)

        val voiceForActive = if (hasDriver) this[Keys.driverVoice(active)] else null
        val voice = when {
            !hasDriver -> true
            voiceForActive != null -> voiceForActive
            defaultDriverLegacyFallback -> this[Keys.voice] ?: true
            else -> true
        }
        val hapticsForActive = if (hasDriver) this[Keys.driverHaptics(active)] else null
        val haptics = when {
            !hasDriver -> true
            hapticsForActive != null -> hapticsForActive
            defaultDriverLegacyFallback -> this[Keys.haptics] ?: true
            else -> true
        }
        val reportPeriodDays = if (hasDriver) {
            (this[Keys.driverReportPeriodDays(active)] ?: 7).coerceIn(1, 30)
        } else {
            7
        }

        return AppSettings(
            quietMode = quietMode,
            voiceEnabled = voice,
            hapticsEnabled = haptics,
            videoEnabled = this[Keys.video] ?: false,
            economyMode = this[Keys.economy] ?: false,
            consentGiven = this[Keys.consent] ?: false,
            onboardingDone = this[Keys.onboarding] ?: false,
            showDemoData = this[Keys.demo] ?: true,
            demoSeeded = this[Keys.demoSeeded] ?: false,
            baiduEnabled = this[Keys.baidu] ?: true,
            recordFollowSystemRotation = this[Keys.recordFollowSystemRotation] ?: false,
            rawCaptureEnabled = this[Keys.rawCaptureEnabled] ?: false,
            aiMasterEnabled = this[Keys.aiMaster] ?: false,
            aiEventExplainEnabled = this[Keys.aiEventExplain] ?: false,
            aiWeeklySummaryEnabled = this[Keys.aiWeeklySummary] ?: false,
            aiProxyBaseUrl = this[Keys.aiProxyUrl].orEmpty(),
            vehicleBackend = this[Keys.vehicleBackend] ?: "YOLO11N",
            videoQualityProfile = this[Keys.videoQualityProfile] ?: "BALANCED",
            autoArchiveVideo = this[Keys.autoArchiveVideo] ?: true,
            activeDriverId = active,
            reportPeriodDays = reportPeriodDays,
        )
    }

    private suspend fun editForActiveDriver(block: (MutablePreferences, String) -> Unit) {
        context.settingsDataStore.edit { preferences ->
            val active = preferences[Keys.activeDriver] ?: DriverProfile.DEFAULT_ID
            if (active.isNotBlank()) block(preferences, active)
        }
    }

    suspend fun setActiveDriver(id: String) {
        context.settingsDataStore.edit { it[Keys.activeDriver] = id }
    }

    suspend fun setQuietMode(mode: QuietMode) {
        editForActiveDriver { preferences, active -> preferences[Keys.driverQuietMode(active)] = mode.name }
    }

    suspend fun setVoiceEnabled(enabled: Boolean) {
        editForActiveDriver { preferences, active -> preferences[Keys.driverVoice(active)] = enabled }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        editForActiveDriver { preferences, active -> preferences[Keys.driverHaptics(active)] = enabled }
    }

    suspend fun setReportPeriodDays(days: Int) {
        val clamped = days.coerceIn(1, 30)
        editForActiveDriver { preferences, active -> preferences[Keys.driverReportPeriodDays(active)] = clamped }
    }

    suspend fun setVideoEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.video] = enabled }
    }

    suspend fun setEconomyMode(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.economy] = enabled }
    }

    suspend fun setConsentGiven(given: Boolean) {
        context.settingsDataStore.edit { it[Keys.consent] = given }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.settingsDataStore.edit { it[Keys.onboarding] = done }
    }

    suspend fun setShowDemoData(show: Boolean) {
        context.settingsDataStore.edit { it[Keys.demo] = show }
    }

    suspend fun setDemoSeeded(seeded: Boolean) {
        context.settingsDataStore.edit { it[Keys.demoSeeded] = seeded }
    }

    suspend fun setBaiduEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.baidu] = enabled }
    }

    suspend fun setRecordFollowSystemRotation(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.recordFollowSystemRotation] = enabled }
    }

    suspend fun setRawCaptureEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.rawCaptureEnabled] = enabled }
    }

    suspend fun setAiMasterEnabled(enabled: Boolean) {
        context.settingsDataStore.edit {
            it[Keys.aiMaster] = enabled
            if (!enabled) {
                it[Keys.aiEventExplain] = false
                it[Keys.aiWeeklySummary] = false
            }
        }
    }

    suspend fun setAiEventExplainEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.aiEventExplain] = enabled }
    }

    suspend fun setAiWeeklySummaryEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.aiWeeklySummary] = enabled }
    }

    suspend fun setAiProxyBaseUrl(url: String) {
        context.settingsDataStore.edit { it[Keys.aiProxyUrl] = url.trim() }
    }

    suspend fun setVehicleBackend(backend: String) {
        val normalized = backend.trim().uppercase().ifBlank { "YOLO11N" }
        context.settingsDataStore.edit { it[Keys.vehicleBackend] = normalized }
    }

    suspend fun setVideoQualityProfile(profile: String) {
        val normalized = profile.trim().uppercase().ifBlank { "BALANCED" }
        context.settingsDataStore.edit { it[Keys.videoQualityProfile] = normalized }
    }

    suspend fun setAutoArchiveVideo(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.autoArchiveVideo] = enabled }
    }
}
