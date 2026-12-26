package com.yujian.drive.ui.vm

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DemoUiState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val ownerId: String = "",
    val lastScenarioId: String? = null,
    val sampleCount: Int = 0,
    val isLoadingSampleCount: Boolean = true,
    val clearingSamples: Boolean = false,
    val message: String? = null,
) {
    val canStart: Boolean get() = phase == SessionPhase.IDLE && ownerId.isNotBlank()
}

class DemoViewModel(
    private val container: AppContainer,
    private val preferences: android.content.SharedPreferences,
) : ViewModel() {
    private val _state = MutableStateFlow(
        DemoUiState(lastScenarioId = preferences.getString(LAST_SCENARIO_KEY, null)),
    )
    val state: StateFlow<DemoUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                container.settingsRepository.activeDriverId,
                container.sessionStore.phase,
            ) { ownerId, phase -> ownerId to phase }
                .collectLatest { (ownerId, phase) ->
                    val count = runCatching {
                        if (ownerId.isBlank()) {
                            0
                        } else {
                            withContext(Dispatchers.IO) {
                                container.tripRepository.countDemoTrips(ownerId)
                            }
                        }
                    }.getOrDefault(0)
                    _state.value = _state.value.copy(
                        ownerId = ownerId,
                        phase = phase,
                        sampleCount = count,
                        isLoadingSampleCount = false,
                    )
                }
        }
    }

    /** Starts a synthetic drive and remembers it as the last replayable segment. */
    fun start(scenarioId: String): Boolean {
        if (!_state.value.canStart) return false
        val started = container.demoRunner.start(scenarioId)
        if (started) {
            preferences.edit().putString(LAST_SCENARIO_KEY, scenarioId).apply()
            _state.value = _state.value.copy(
                lastScenarioId = scenarioId,
                phase = SessionPhase.RECORDING,
                message = null,
            )
        }
        return started
    }

    /** The most recent failure reason written by the runner, if any. */
    fun failureMessage(): String? = container.sessionStore.message.value

    fun consumeRunnerMessage() {
        container.sessionStore.consumeMessage()
    }

    fun refreshSampleCount() {
        val ownerId = _state.value.ownerId
        if (ownerId.isBlank()) {
            _state.value = _state.value.copy(sampleCount = 0, isLoadingSampleCount = false)
            return
        }
        viewModelScope.launch {
            val count = runCatching {
                withContext(Dispatchers.IO) { container.tripRepository.countDemoTrips(ownerId) }
            }.getOrDefault(_state.value.sampleCount)
            _state.value = _state.value.copy(sampleCount = count, isLoadingSampleCount = false)
        }
    }

    fun clearSamples() {
        if (_state.value.clearingSamples) return
        val ownerId = _state.value.ownerId
        if (ownerId.isBlank()) {
            _state.value = _state.value.copy(message = "请先在「我的」创建驾驶员档案，再清除样例。")
            return
        }
        if (_state.value.phase != SessionPhase.IDLE) {
            _state.value = _state.value.copy(message = "当前有行程正在记录，请结束后再清除样例。")
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(clearingSamples = true)
            try {
                val removed = withContext(Dispatchers.IO) {
                    val before = container.tripRepository.countDemoTrips(ownerId)
                    container.tripRepository.deleteDemoTrips(ownerId)
                    before
                }
                _state.value = _state.value.copy(
                    clearingSamples = false,
                    sampleCount = 0,
                    isLoadingSampleCount = false,
                    message = if (removed > 0) "已清除 $removed 段模拟样例。" else "当前没有可清除的模拟样例。",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    clearingSamples = false,
                    message = "清除样例失败：${error.message ?: "请稍后重试"}",
                )
            }
        }
    }

    fun consumeMessage() {
        _state.value = _state.value.copy(message = null)
    }

    companion object {
        private const val LAST_SCENARIO_KEY = "last_scenario_id"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val application =
                    checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as Application
                DemoViewModel(
                    container = container,
                    preferences = application.getSharedPreferences("yujian_demo", android.content.Context.MODE_PRIVATE),
                )
            }
        }
    }
}
