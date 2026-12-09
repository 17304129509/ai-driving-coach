package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.core.domain.model.TripSource
import com.yujian.core.data.repository.ReplaySummary
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HabitsUiState(
    val portfolio: HabitPortfolio = HabitPortfolio.EMPTY,
    val isLoading: Boolean = true,
    val source: TripSource? = null,
    val replay: ReplaySummary? = null,
)

class HabitsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HabitsUiState())
    val state: StateFlow<HabitsUiState> = _state.asStateFlow()

    private var loading: Job? = null

    fun refresh(requested: TripSource? = _state.value.source) {
        loading?.cancel()
        loading = viewModelScope.launch {
            _state.update { HabitsUiState(source = requested) }
            val result = withContext(Dispatchers.IO) {
                val source = requested ?: container.tripRepository.defaultStatsSource()
                if (source == TripSource.PUBLIC_REPLAY)
                    HabitsUiState(source = source, replay = container.reportRepository.publicReplaySummary(), isLoading = false)
                else HabitsUiState(
                    portfolio = container.habitRepository.loadPortfolio(source = source),
                    source = source, isLoading = false,
                )
            }
            _state.value = result
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { HabitsViewModel(container) }
        }
    }
}
