package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.model.QuietMode
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val tripCount: Int = 0,
    val demoCount: Int = 0,
    val message: String? = null,
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.settingsRepository.settings.collect { settings ->
                _state.update { it.copy(settings = settings) }
            }
        }
        refreshCounts()
    }

    fun refreshCounts() {
        viewModelScope.launch {
            val counts = withContext(Dispatchers.IO) {
                container.tripRepository.countTrips() to container.tripRepository.countDemoTrips()
            }
            _state.update { it.copy(tripCount = counts.first, demoCount = counts.second) }
        }
    }

    fun setQuietMode(mode: QuietMode) {
        viewModelScope.launch { container.settingsRepository.setQuietMode(mode) }
    }

    fun setVoiceEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setVoiceEnabled(enabled) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setHapticsEnabled(enabled) }
    }

    fun setVideoEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setVideoEnabled(enabled) }
    }

    fun setRawCaptureEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setRawCaptureEnabled(enabled) }
    }

    fun setEconomyMode(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setEconomyMode(enabled) }
    }

    fun setBaiduEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setBaiduEnabled(enabled) }
    }

    fun setAiMasterEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setAiMasterEnabled(enabled) }
    }

    fun setAiEventExplainEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setAiEventExplainEnabled(enabled) }
    }

    fun setAiWeeklySummaryEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setAiWeeklySummaryEnabled(enabled) }
    }

    fun setAiProxyBaseUrl(url: String) {
        viewModelScope.launch { container.settingsRepository.setAiProxyBaseUrl(url) }
    }

    fun deleteDemoData() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.tripRepository.deleteDemoTrips()
                container.settingsRepository.setDemoSeeded(true)
            }
            refreshCounts()
            _state.update { it.copy(message = "示例数据已清除。") }
        }
    }

    fun deleteAllData() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.tripRepository.deleteAll()
                container.reportRepository.clearAll()
                container.habitRepository.clearFocus()
            }
            refreshCounts()
            _state.update { it.copy(message = "所有行程与反馈已删除。") }
        }
    }

    suspend fun exportJson(): String = withContext(Dispatchers.IO) {
        container.tripRepository.exportJson()
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(container) }
        }
    }
}
