package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.core.domain.model.TripSource
import com.yujian.core.data.repository.ReplaySummary
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ReportUiState(
    val report: WeeklyReport? = null,
    val history: List<WeeklyReport> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null,
    val source: TripSource? = null,
    val replay: ReplaySummary? = null,
)

class ReportViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ReportUiState())
    val state: StateFlow<ReportUiState> = _state.asStateFlow()

    private var loading: Job? = null

    fun select(report: WeeklyReport) {
        _state.update { it.copy(report = report) }
    }

    fun refresh(requested: TripSource? = _state.value.source) {
        loading?.cancel()
        loading = viewModelScope.launch {
            _state.value = ReportUiState(source = requested)
            runCatching {
                withContext(Dispatchers.IO) {
                    val source = requested ?: container.tripRepository.defaultStatsSource()
                    val now = System.currentTimeMillis()
                    if (source == TripSource.PUBLIC_REPLAY) {
                        ReportUiState(source = source, replay = container.reportRepository.publicReplaySummary(now), isLoading = false)
                    } else {
                        val report = container.reportRepository.generate(now, source)
                        ReportUiState(report = report, history = listOf(report) + container.reportRepository.history(source, now),
                            source = source, isLoading = false)
                    }
                }
            }.onSuccess { result ->
                _state.value = result
            }.onFailure { error ->
                if (error is CancellationException) throw error
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = error.message ?: "周报生成失败",
                    )
                }
            }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ReportViewModel(container) }
        }
    }
}
