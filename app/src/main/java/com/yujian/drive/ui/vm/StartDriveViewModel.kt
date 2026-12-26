package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.model.DriverProfile
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class ImportFailure(
    val field: String,
    val reason: String,
)

data class StartDriveUiState(
    val profiles: List<DriverProfile> = emptyList(),
    val activeProfile: DriverProfile? = null,
    val settings: AppSettings = AppSettings(),
    val phase: SessionPhase = SessionPhase.IDLE,
    val importing: Boolean = false,
    val importedTripId: String? = null,
    val importError: ImportFailure? = null,
    val message: String? = null,
    val isLoading: Boolean = true,
)

class StartDriveViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(StartDriveUiState())
    val state: StateFlow<StartDriveUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.driverRepository.profiles
                .catch { error -> _state.update { it.copy(message = error.message ?: "读取驾驶员档案失败。") } }
                .collect { profiles -> _state.update { it.copy(profiles = profiles) } }
        }

        viewModelScope.launch {
            combine(
                container.settingsRepository.settings,
                container.driverRepository.activeProfile,
            ) { settings, profile -> settings to profile }
                .catch { error ->
                    _state.update {
                        it.copy(
                            isLoading = false,
                            message = error.message ?: "读取驾驶员数据失败。",
                        )
                    }
                }
                .collect { (settings, profile) ->
                    _state.update {
                        it.copy(
                            settings = settings,
                            activeProfile = profile,
                            isLoading = false,
                        )
                    }
                }
        }

        viewModelScope.launch {
            container.sessionStore.phase.collect { phase ->
                _state.update { it.copy(phase = phase) }
            }
        }
    }

    fun startRealTrip(): Boolean {
        val started = container.tripCoordinator.startRealTrip(_state.value.settings)
        if (started) {
            container.sessionStore.consumeMessage()
            _state.update { it.copy(message = null) }
        } else {
            val reason = container.sessionStore.message.value ?: "无法开始记录，请检查权限。"
            container.sessionStore.consumeMessage()
            _state.update { it.copy(message = reason) }
        }
        return started
    }

    fun switchDriver(id: String) {
        if (_state.value.phase != SessionPhase.IDLE) return
        if (id == _state.value.activeProfile?.id) return
        viewModelScope.launch {
            val switched = runCatching {
                container.driverRepository.switchTo(id)
            }.getOrElse { error ->
                _state.update { it.copy(message = error.message ?: "切换驾驶员失败，请重试。") }
                return@launch
            }
            if (!switched) {
                _state.update { it.copy(message = "找不到这位驾驶员，请刷新后重试。") }
            }
        }
    }

    fun importRoadReplay(open: () -> java.io.InputStream?) {
        if (_state.value.importing) return
        val ownerId = _state.value.settings.activeDriverId
        if (ownerId.isBlank()) {
            _state.update { it.copy(message = "请先创建驾驶员档案，再导入回放。") }
            return
        }
        _state.update {
            it.copy(
                importing = true,
                importError = null,
                importedTripId = null,
                message = null,
            )
        }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val stream = open() ?: throw IOException("没有选择文件")
                    stream.use {
                        container.tripRepository.importRoadReplayResult(
                            stream = it,
                            now = System.currentTimeMillis(),
                            ownerId = ownerId,
                        )
                    }
                }
                when (result) {
                    is com.yujian.core.data.repository.RoadReplayImportResult.Imported ->
                        _state.update { it.copy(importedTripId = result.tripId) }
                    is com.yujian.core.data.repository.RoadReplayImportResult.Existing ->
                        _state.update { it.copy(importedTripId = result.tripId) }
                    is com.yujian.core.data.repository.RoadReplayImportResult.Invalid ->
                        _state.update {
                            it.copy(importError = ImportFailure(result.field, result.reason))
                        }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        importError = ImportFailure(
                            field = "file",
                            reason = error.message ?: "回放文件无法读取",
                        ),
                    )
                }
            } finally {
                _state.update { it.copy(importing = false) }
            }
        }
    }

    fun consumeImportedTrip() {
        _state.update { it.copy(importedTripId = null) }
    }

    fun consumeImportError() {
        _state.update { it.copy(importError = null) }
    }

    fun consumeMessage() {
        container.sessionStore.consumeMessage()
        _state.update { it.copy(message = null) }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { StartDriveViewModel(container) }
        }
    }
}
