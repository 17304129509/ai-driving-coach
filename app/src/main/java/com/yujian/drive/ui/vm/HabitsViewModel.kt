package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.drive.data.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HabitsUiState(
    val portfolio: HabitPortfolio = HabitPortfolio.EMPTY,
    val isLoading: Boolean = true,
)

class HabitsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HabitsUiState())
    val state: StateFlow<HabitsUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            val portfolio = withContext(Dispatchers.IO) {
                container.habitRepository.loadPortfolio(System.currentTimeMillis())
            }
            _state.update { it.copy(portfolio = portfolio, isLoading = false) }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { HabitsViewModel(container) }
        }
    }
}
