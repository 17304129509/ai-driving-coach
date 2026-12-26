package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.repository.DriverDeleteImpact
import com.yujian.core.data.repository.DriverDeleteResult
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.QuietMode
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ProfileUiState(
    val settings: AppSettings = AppSettings(),
    val profiles: List<DriverProfile> = emptyList(),
    val activeProfile: DriverProfile? = null,
    val activeDriverId: String = "",
    val phase: SessionPhase = SessionPhase.IDLE,
    val tripCount: Int = 0,
    val demoCount: Int = 0,
    val isLoading: Boolean = true,
    val loadError: String? = null,
    val isWorking: Boolean = false,
    val message: String? = null,
)

/**
 * State holder for the "我的" tab. It owns profile CRUD, per-driver counts and
 * preference setters, but never holds an Activity/Context. All repository calls
 * are suspend calls made through [AppContainer].
 */
open class ProfileViewModel(
    private val container: AppContainer,
) : ViewModel() {

    private val _state = MutableStateFlow(ProfileUiState())
    val profileState: StateFlow<ProfileUiState> = _state.asStateFlow()

    /** Compatibility alias for callers that still use the old ViewModel name. */
    val state: StateFlow<ProfileUiState> get() = profileState

    private val operationMutex = Mutex()
    private var countsJob: Job? = null

    init {
        viewModelScope.launch {
            container.settingsRepository.settings
                .catch {
                    _state.update { it.copy(message = "读取偏好设置失败，请重试。") }
                }
                .collect { settings ->
                    _state.update { it.copy(settings = settings) }
                }
        }
        viewModelScope.launch {
            container.driverRepository.profiles
                .catch {
                    _state.update { it.copy(message = "读取驾驶员档案失败，请重试。") }
                }
                .collect { profiles ->
                    _state.update { current ->
                        current.copy(
                            profiles = profiles,
                            activeProfile = profiles.firstOrNull { it.id == current.activeDriverId },
                        )
                    }
                }
        }
        viewModelScope.launch {
            container.driverRepository.activeDriverId
                .distinctUntilChanged()
                .catch {
                    _state.update {
                        it.copy(
                            isLoading = false,
                            loadError = "读取当前驾驶员失败。",
                            message = "读取当前驾驶员失败，请重试。",
                        )
                    }
                }
                .collect { id ->
                    _state.update { current ->
                        current.copy(
                            activeDriverId = id,
                            activeProfile = current.profiles.firstOrNull { it.id == id },
                            tripCount = 0,
                            demoCount = 0,
                            isLoading = true,
                            loadError = null,
                        )
                    }
                    requestCounts(id)
                }
        }
        viewModelScope.launch {
            container.sessionStore.phase.collect { phase ->
                _state.update { it.copy(phase = phase) }
            }
        }
    }

    fun refreshCounts() {
        requestCounts(_state.value.activeDriverId)
    }

    fun retryCounts() = refreshCounts()

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    /**
     * Creates a profile. [drivingYears] is optional; when present it must be in
     * 0..60. The nickname is trimmed by the repository and must not be blank.
     */
    suspend fun createProfile(
        nickname: String,
        drivingYears: Int?,
        vehicle: String,
        routeAlias: String,
    ): Boolean {
        if (rejectIfLocked()) return false
        val validation = validateProfile(nickname, drivingYears)
        if (validation != null) {
            setMessage(validation)
            return false
        }
        return withOperation {
            try {
                withContext(Dispatchers.IO) {
                    container.driverRepository.create(
                        nickname = nickname,
                        drivingYears = drivingYears,
                        vehicle = vehicle,
                        routeAlias = routeAlias,
                    )
                }
                setMessage("驾驶员档案已创建。")
                refreshCounts()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setMessage("创建驾驶员档案失败：${error.message ?: "未知错误"}")
                false
            }
        }
    }

    suspend fun updateProfile(
        id: String,
        nickname: String,
        drivingYears: Int?,
        vehicle: String,
        routeAlias: String,
    ): Boolean {
        if (rejectIfLocked()) return false
        val validation = validateProfile(nickname, drivingYears)
        if (validation != null) {
            setMessage(validation)
            return false
        }
        return withOperation {
            try {
                val updated = withContext(Dispatchers.IO) {
                    container.driverRepository.update(
                        id = id,
                        nickname = nickname,
                        drivingYears = drivingYears,
                        vehicle = vehicle,
                        routeAlias = routeAlias,
                    )
                }
                if (updated == null) {
                    setMessage("驾驶员档案不存在，可能已被删除。")
                    false
                } else {
                    setMessage("驾驶员档案已更新。")
                    refreshCounts()
                    true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setMessage("更新驾驶员档案失败：${error.message ?: "未知错误"}")
                false
            }
        }
    }

    suspend fun switchProfile(id: String): Boolean {
        if (rejectIfLocked()) return false
        return withOperation {
            try {
                val nickname = _state.value.profiles.firstOrNull { it.id == id }?.nickname
                val switched = withContext(Dispatchers.IO) {
                    container.driverRepository.switchTo(id)
                }
                if (switched) {
                    setMessage(if (nickname == null) "已切换驾驶员。" else "已切换到「$nickname」。")
                    true
                } else {
                    setMessage("切换失败：驾驶员档案不存在。")
                    false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setMessage("切换驾驶员失败：${error.message ?: "未知错误"}")
                false
            }
        }
    }

    suspend fun deleteImpact(id: String): DriverDeleteImpact? = withOperation {
        try {
            withContext(Dispatchers.IO) { container.driverRepository.deleteImpact(id) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            setMessage("读取删除影响失败：${error.message ?: "未知错误"}")
            null
        }
    }

    suspend fun deleteProfile(id: String): Boolean {
        if (rejectIfLocked()) return false
        return withOperation {
            try {
                val nickname = _state.value.profiles.firstOrNull { it.id == id }?.nickname
                when (val result = withContext(Dispatchers.IO) { container.driverRepository.delete(id) }) {
                    is DriverDeleteResult.Deleted -> {
                        setMessage(if (nickname == null) "驾驶员档案已删除。" else "已删除「$nickname」的档案与数据。")
                        refreshCounts()
                        true
                    }

                    DriverDeleteResult.NotFound -> {
                        setMessage("驾驶员档案不存在，可能已被删除。")
                        false
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setMessage("删除驾驶员档案失败：${error.message ?: "未知错误"}")
                false
            }
        }
    }

    suspend fun exportJson(ownerId: String): String? {
        if (ownerId.isBlank()) {
            setMessage("请先创建并选择驾驶员档案。")
            return null
        }
        return withOperation {
            try {
                withContext(Dispatchers.IO) {
                    container.tripRepository.exportJson(
                        nowMillis = System.currentTimeMillis(),
                        ownerId = ownerId,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setMessage("导出失败，请检查存储空间后重试。")
                null
            }
        }
    }

    /** Deletes only the current driver's DEMO trips; real trips are untouched. */
    suspend fun clearDemoData(): Boolean {
        val ownerId = _state.value.activeDriverId
        if (ownerId.isBlank()) {
            setMessage("请先创建并选择驾驶员档案。")
            return false
        }
        return withOperation {
            try {
                withContext(Dispatchers.IO) {
                    container.tripRepository.deleteDemoTrips(ownerId)
                    container.settingsRepository.setDemoSeeded(true)
                }
                setMessage("当前驾驶员的模拟数据已清除。")
                refreshCounts()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setMessage("清除模拟数据失败：${error.message ?: "未知错误"}")
                false
            }
        }
    }

    /** Legacy global cleanup: all drivers' trips/history, but profiles themselves stay. */
    suspend fun deleteAllData(): Boolean = withOperation {
        try {
            withContext(Dispatchers.IO) {
                container.tripRepository.deleteAll()
                container.reportRepository.clearAll()
                container.habitRepository.clearFocus()
            }
            setMessage("所有驾驶员的行程数据已删除，驾驶员档案保留。")
            refreshCounts()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            setMessage("删除行程数据失败：${error.message ?: "未知错误"}")
            false
        }
    }

    fun setQuietMode(mode: QuietMode) {
        if (!requireActiveDriver()) return
        launchSetting { container.settingsRepository.setQuietMode(mode) }
    }

    fun setVoiceEnabled(enabled: Boolean) {
        if (!requireActiveDriver()) return
        launchSetting { container.settingsRepository.setVoiceEnabled(enabled) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        if (!requireActiveDriver()) return
        launchSetting { container.settingsRepository.setHapticsEnabled(enabled) }
    }

    fun setReportPeriodDays(days: Int) {
        if (!requireActiveDriver()) return
        val clamped = days.coerceIn(1, 30)
        val previous = _state.value.settings.reportPeriodDays
        _state.update { it.copy(settings = it.settings.copy(reportPeriodDays = clamped)) }
        viewModelScope.launch {
            try {
                container.settingsRepository.setReportPeriodDays(clamped)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        settings = it.settings.copy(reportPeriodDays = previous),
                        message = "保存报告周期失败，请重试。",
                    )
                }
            }
        }
    }

    fun setAiMasterEnabled(enabled: Boolean) {
        launchSetting { container.settingsRepository.setAiMasterEnabled(enabled) }
    }

    fun setAiEventExplainEnabled(enabled: Boolean) {
        launchSetting { container.settingsRepository.setAiEventExplainEnabled(enabled) }
    }

    fun setAiWeeklySummaryEnabled(enabled: Boolean) {
        launchSetting { container.settingsRepository.setAiWeeklySummaryEnabled(enabled) }
    }

    fun setAiProxyBaseUrl(url: String) {
        launchSetting { container.settingsRepository.setAiProxyBaseUrl(url) }
    }

    fun setVehicleBackend(backend: String) {
        launchSetting { container.settingsRepository.setVehicleBackend(backend) }
    }

    fun setVideoEnabled(enabled: Boolean) {
        launchSetting { container.settingsRepository.setVideoEnabled(enabled) }
    }

    fun setVideoQualityProfile(profile: String) {
        launchSetting { container.settingsRepository.setVideoQualityProfile(profile) }
    }

    fun setAutoArchiveVideo(enabled: Boolean) {
        launchSetting { container.settingsRepository.setAutoArchiveVideo(enabled) }
    }

    fun setRawCaptureEnabled(enabled: Boolean) {
        launchSetting { container.settingsRepository.setRawCaptureEnabled(enabled) }
    }

    fun setEconomyMode(enabled: Boolean) {
        launchSetting { container.settingsRepository.setEconomyMode(enabled) }
    }

    fun setBaiduEnabled(enabled: Boolean) {
        launchSetting { container.settingsRepository.setBaiduEnabled(enabled) }
    }

    fun setShowDemoData(show: Boolean) {
        launchSetting { container.settingsRepository.setShowDemoData(show) }
    }

    fun setDemoSeeded(seeded: Boolean) {
        launchSetting { container.settingsRepository.setDemoSeeded(seeded) }
    }

    private fun requestCounts(ownerId: String) {
        countsJob?.cancel()
        countsJob = viewModelScope.launch { loadCounts(ownerId) }
    }

    private suspend fun loadCounts(ownerId: String) {
        if (ownerId.isBlank()) {
            _state.update {
                it.copy(tripCount = 0, demoCount = 0, isLoading = false, loadError = null)
            }
            return
        }
        _state.update { it.copy(isLoading = true, loadError = null) }
        try {
            val counts = withContext(Dispatchers.IO) {
                container.tripRepository.countTrips(ownerId) to
                    container.tripRepository.countDemoTrips(ownerId)
            }
            if (_state.value.activeDriverId == ownerId) {
                _state.update {
                    it.copy(
                        tripCount = counts.first,
                        demoCount = counts.second,
                        isLoading = false,
                        loadError = null,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (_state.value.activeDriverId == ownerId) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        loadError = "读取本机数据失败：${error.message ?: "未知错误"}",
                        message = "读取本机数据失败，请重试。",
                    )
                }
            }
        }
    }

    private fun rejectIfLocked(): Boolean {
        if (_state.value.phase == SessionPhase.IDLE) return false
        setMessage(LOCKED_MESSAGE)
        return true
    }

    private fun requireActiveDriver(): Boolean {
        if (_state.value.activeProfile != null) return true
        setMessage("请先创建并选择驾驶员档案。")
        return false
    }

    private fun validateProfile(nickname: String, drivingYears: Int?): String? = when {
        nickname.trim().isEmpty() -> "昵称不能为空。"
        drivingYears != null && drivingYears !in 0..60 -> "驾龄需为 0–60 的整数。"
        else -> null
    }

    private fun setMessage(message: String) {
        _state.update { it.copy(message = message) }
    }

    private fun launchSetting(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                setMessage("保存设置失败，请重试。")
            }
        }
    }

    private suspend fun <T> withOperation(block: suspend () -> T): T = operationMutex.withLock {
        _state.update { it.copy(isWorking = true) }
        try {
            block()
        } finally {
            _state.update { it.copy(isWorking = false) }
        }
    }

    companion object {
        const val LOCKED_MESSAGE = "正在记录行程，结束后才能切换或修改驾驶员档案。"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ProfileViewModel(container) }
        }
    }
}
