package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.pipeline.LiveTripSnapshot
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.CaptureStatus
import com.yujian.drive.session.SessionPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RecordUiState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val snapshot: LiveTripSnapshot? = null,
    val prompt: PromptRecord? = null,
    val message: String? = null,
    val isDemo: Boolean = false,
    val lastFinishedTripId: String? = null,
    val settings: AppSettings = AppSettings(),
    val captureStatus: CaptureStatus = CaptureStatus(),
)

class RecordViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(RecordUiState())
    val state: StateFlow<RecordUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.sessionStore.phase.collect { phase -> _state.update { it.copy(phase = phase) } }
        }
        viewModelScope.launch {
            container.sessionStore.snapshot.collect { snapshot -> _state.update { it.copy(snapshot = snapshot) } }
        }
        viewModelScope.launch {
            container.sessionStore.promptPulse.collect { prompt -> _state.update { it.copy(prompt = prompt) } }
        }
        viewModelScope.launch {
            container.sessionStore.message.collect { message -> _state.update { it.copy(message = message) } }
        }
        viewModelScope.launch {
            container.sessionStore.isDemo.collect { demo -> _state.update { it.copy(isDemo = demo) } }
        }
        viewModelScope.launch {
            container.sessionStore.lastFinishedTripId.collect { id ->
                _state.update { it.copy(lastFinishedTripId = id) }
            }
        }
        viewModelScope.launch {
            container.settingsRepository.settings.collect { settings -> _state.update { it.copy(settings = settings) } }
        }
        viewModelScope.launch {
            container.sessionStore.captureStatus.collect { status ->
                _state.update { it.copy(captureStatus = status) }
            }
        }
    }

    fun startRealTrip() {
        container.tripCoordinator.startRealTrip(_state.value.settings)
    }

    fun startDemo(scenarioId: String) {
        container.demoRunner.start(scenarioId)
    }

    fun stop() {
        if (_state.value.isDemo) {
            container.demoRunner.stop()
        } else {
            container.tripCoordinator.stopRealTrip()
        }
    }

    fun retryCamera() {
        container.tripCoordinator.retryCamera()
    }

    fun setRecordFollowSystemRotation(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setRecordFollowSystemRotation(enabled)
        }
    }

    fun setRawCaptureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setRawCaptureEnabled(enabled)
        }
    }

    fun clearPrompt() {
        container.sessionStore.clearPrompt()
    }

    fun consumeMessage() {
        container.sessionStore.consumeMessage()
    }

    fun consumeFinished() {
        container.sessionStore.lastFinishedTripId.value = null
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { RecordViewModel(container) }
        }
    }
}
