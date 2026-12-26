package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.PromptRecord
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TripDetailUiState(
    val trip: AnalyzedTrip? = null,
    val prompts: List<PromptRecord> = emptyList(),
    val isLoading: Boolean = true,
    val message: String? = null,
    /** The driver whose trip is currently loaded; used to scope feedback writes. */
    val ownerId: String? = null,
    /** Human-readable load failure detail. */
    val error: String? = null,
    /** The trip does not exist for the current driver, or belongs to someone else. */
    val notFound: Boolean = false,
)

class TripDetailViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TripDetailUiState())
    val state: StateFlow<TripDetailUiState> = _state.asStateFlow()
    private var loadedId: String? = null
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            container.settingsRepository.activeDriverId
                .distinctUntilChanged()
                .collect { activeId ->
                    val current = _state.value
                    val loadedOwner = current.ownerId ?: return@collect
                    if (current.trip != null && activeId != loadedOwner) {
                        loadJob?.cancel()
                        loadedId = null
                        _state.value = TripDetailUiState(
                            isLoading = false,
                            ownerId = activeId,
                            notFound = true,
                            error = "驾驶员已切换，请返回行程列表后重新打开。",
                        )
                    }
                }
        }
    }

    fun load(tripId: String, force: Boolean = false) {
        if (!force && loadedId == tripId && _state.value.trip != null) return
        loadJob?.cancel()
        loadedId = null
        loadJob = viewModelScope.launch {
            _state.value = TripDetailUiState(isLoading = true)
            val ownerId = withContext(Dispatchers.IO) {
                container.settingsRepository.currentActiveDriverId()
            }
            if (ownerId.isBlank()) {
                _state.value = TripDetailUiState(
                    isLoading = false,
                    ownerId = "",
                    error = "请先在「我的」创建驾驶员档案，再查看行程。",
                )
                return@launch
            }
            val pair = try {
                withContext(Dispatchers.IO) {
                    container.tripRepository.getTripWithPrompts(tripId, ownerId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.value = TripDetailUiState(
                    isLoading = false,
                    ownerId = ownerId,
                    error = error.message?.takeIf { it.isNotBlank() } ?: "读取行程失败，请重试。",
                )
                return@launch
            }
            val stillOwner = withContext(Dispatchers.IO) {
                container.settingsRepository.currentActiveDriverId()
            }
            if (stillOwner != ownerId) {
                _state.value = TripDetailUiState(
                    isLoading = false,
                    ownerId = stillOwner,
                    notFound = true,
                    error = "驾驶员已切换，请返回行程列表后重新打开。",
                )
                return@launch
            }
            if (pair == null) {
                _state.value = TripDetailUiState(
                    isLoading = false,
                    ownerId = ownerId,
                    notFound = true,
                    error = "它可能已被删除，或属于另一位驾驶员。",
                )
                return@launch
            }
            loadedId = tripId
            _state.value = TripDetailUiState(
                trip = pair.first,
                prompts = pair.second,
                isLoading = false,
                ownerId = ownerId,
            )
        }
    }

    fun submitFeedback(eventId: String, verdict: FeedbackVerdict) {
        val tripId = _state.value.trip?.id ?: return
        val ownerId = _state.value.ownerId ?: return
        if (_state.value.isLoading) return
        _state.update { it.copy(isLoading = true, message = null) }
        viewModelScope.launch {
            val updated = try {
                withContext(Dispatchers.IO) {
                    container.tripRepository.submitEventFeedback(eventId, verdict)
                    container.tripRepository.getTripWithPrompts(tripId, ownerId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(isLoading = false, message = "反馈保存失败，请重试。") }
                return@launch
            }
            if (updated == null) {
                _state.update {
                    it.copy(isLoading = false, message = "这段行程已不存在，无法保存反馈。")
                }
                return@launch
            }
            val message = when (verdict) {
                FeedbackVerdict.RIGHT -> "已记录：说得对"
                FeedbackVerdict.TOO_EARLY -> "已记录：下次再晚一点"
                FeedbackVerdict.TOO_NOISY -> "已记录：下次更安静"
                FeedbackVerdict.BAD_TIMING -> "已记录：换个时机"
                FeedbackVerdict.WRONG_EVENT -> "已标记为不准，这个习惯不会计入画像"
                FeedbackVerdict.WRONG_LEAD, FeedbackVerdict.WRONG_GAP -> "已保存：${verdict.labelZh}"
            }
            _state.update {
                it.copy(
                    trip = updated.first,
                    prompts = updated.second,
                    isLoading = false,
                    message = message,
                    error = null,
                    notFound = false,
                )
            }
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { TripDetailViewModel(container) }
        }
    }
}
