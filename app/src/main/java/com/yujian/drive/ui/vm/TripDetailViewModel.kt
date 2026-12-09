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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TripDetailUiState(
    val trip: AnalyzedTrip? = null,
    val prompts: List<PromptRecord> = emptyList(),
    val isLoading: Boolean = true,
    val message: String? = null,
)

class TripDetailViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(TripDetailUiState())
    val state: StateFlow<TripDetailUiState> = _state.asStateFlow()
    private var loadedId: String? = null

    fun load(tripId: String) {
        if (loadedId == tripId && _state.value.trip != null) return
        loadedId = tripId
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            val pair = withContext(Dispatchers.IO) { container.tripRepository.getTripWithPrompts(tripId) }
            _state.update {
                it.copy(
                    trip = pair?.first,
                    prompts = pair?.second.orEmpty(),
                    isLoading = false,
                )
            }
        }
    }

    fun submitFeedback(eventId: String, verdict: FeedbackVerdict) {
        val tripId = _state.value.trip?.id ?: return
        if (_state.value.isLoading) return
        _state.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val updated = try {
                withContext(Dispatchers.IO) {
                    container.tripRepository.submitEventFeedback(eventId, verdict)
                    container.tripRepository.getTripWithPrompts(tripId)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(isLoading = false, message = "反馈保存失败，请重试。") }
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
                it.copy(trip = updated?.first, prompts = updated?.second.orEmpty(), isLoading = false, message = message)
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
