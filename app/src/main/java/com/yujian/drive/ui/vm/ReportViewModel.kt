package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.Dispatchers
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
)

class ReportViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ReportUiState())
    val state: StateFlow<ReportUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            container.reportRepository.observeRecent(8).collect { reports ->
                _state.update { it.copy(history = reports, report = it.report ?: reports.firstOrNull()) }
            }
        }
        refresh()
    }

    fun select(report: WeeklyReport) {
        _state.update { it.copy(report = report) }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            runCatching {
                withContext(Dispatchers.IO) {
                    container.reportRepository.generate(System.currentTimeMillis())
                }
            }.onSuccess { report ->
                _state.update { it.copy(report = report, isLoading = false) }
            }.onFailure { error ->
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
