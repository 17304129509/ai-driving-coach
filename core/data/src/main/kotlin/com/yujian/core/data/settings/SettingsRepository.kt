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
}
