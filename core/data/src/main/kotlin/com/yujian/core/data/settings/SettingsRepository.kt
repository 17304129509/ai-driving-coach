package com.yujian.core.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.yujian.core.domain.model.QuietMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "yujian_settings")

class SettingsRepository(
    private val context: Context,
) {
    private object Keys {
        val quietMode = stringPreferencesKey("quiet_mode")
        val voice = booleanPreferencesKey("voice_enabled")
        val haptics = booleanPreferencesKey("haptics_enabled")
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
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            AppSettings(
                quietMode = runCatching {
                    QuietMode.valueOf(preferences[Keys.quietMode] ?: QuietMode.BALANCED.name)
                }.getOrDefault(QuietMode.BALANCED),
                voiceEnabled = preferences[Keys.voice] ?: true,
                hapticsEnabled = preferences[Keys.haptics] ?: true,
                videoEnabled = preferences[Keys.video] ?: false,
                economyMode = preferences[Keys.economy] ?: false,
                consentGiven = preferences[Keys.consent] ?: false,
                onboardingDone = preferences[Keys.onboarding] ?: false,
                showDemoData = preferences[Keys.demo] ?: true,
                demoSeeded = preferences[Keys.demoSeeded] ?: false,
                baiduEnabled = preferences[Keys.baidu] ?: true,
                recordFollowSystemRotation = preferences[Keys.recordFollowSystemRotation] ?: false,
                rawCaptureEnabled = preferences[Keys.rawCaptureEnabled] ?: false,
                aiMasterEnabled = preferences[Keys.aiMaster] ?: false,
                aiEventExplainEnabled = preferences[Keys.aiEventExplain] ?: false,
                aiWeeklySummaryEnabled = preferences[Keys.aiWeeklySummary] ?: false,
                aiProxyBaseUrl = preferences[Keys.aiProxyUrl].orEmpty(),
            )
        }

    suspend fun setQuietMode(mode: QuietMode) {
        context.settingsDataStore.edit { it[Keys.quietMode] = mode.name }
    }

    suspend fun setVoiceEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.voice] = enabled }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.haptics] = enabled }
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
}
