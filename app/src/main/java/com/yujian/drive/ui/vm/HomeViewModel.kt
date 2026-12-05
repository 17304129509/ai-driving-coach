package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.repository.TripSummary
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.core.domain.pipeline.LiveTripSnapshot
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class HomeUiState(
    val recentTrips: List<TripSummary> = emptyList(),
    val portfolio: HabitPortfolio = HabitPortfolio.EMPTY,
    val report: WeeklyReport? = null,
    val settings: AppSettings = AppSettings(),
    val phase: SessionPhase = SessionPhase.IDLE,
    val session: LiveTripSnapshot? = null,
    val demoCount: Int = 0,
    val isLoading: Boolean = true,
    val message: String? = null,
)

class HomeViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()
    private val refreshing = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            container.tripRepository.observeRecentTrips(6).collect { trips ->
                val demoCount = withContext(Dispatchers.IO) { container.tripRepository.countDemoTrips() }
                _state.update {
                    it.copy(
                        recentTrips = trips,
                        demoCount = demoCount,
                    )
                }
            }
        }
        viewModelScope.launch {
            container.settingsRepository.settings.collect { settings ->
                _state.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            container.sessionStore.phase.collect { phase ->
                _state.update { it.copy(phase = phase) }
            }
        }
        viewModelScope.launch {
            container.sessionStore.snapshot.collect { snapshot ->
                _state.update { it.copy(session = snapshot) }
            }
        }
        viewModelScope.launch {
            container.sessionStore.message.collect { message ->
                _state.update { it.copy(message = message) }
            }
        }
        refresh()
    }

    fun refresh() {
        if (!refreshing.compareAndSet(false, true)) return
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            runCatching {
                withContext(Dispatchers.IO) {
                    container.demoSeeder.seedIfNeeded()
                    val now = System.currentTimeMillis()
                    val portfolio = container.habitRepository.loadPortfolio(now)
                    val report = container.reportRepository.generate(now)
                    val demoCount = container.tripRepository.countDemoTrips()
                    Triple(portfolio, report, demoCount)
                }
            }.onSuccess { (portfolio, report, demoCount) ->
                _state.update {
                    it.copy(
                        portfolio = portfolio,
                        report = report,
                        demoCount = demoCount,
                        isLoading = false,
                    )
                }
            }.onFailure {
                _state.update { it.copy(isLoading = false) }
            }
            refreshing.set(false)
        }
    }

    fun dismissDemoBanner() {
        viewModelScope.launch {
            container.settingsRepository.setShowDemoData(false)
        }
    }

    fun startRealTrip(): Boolean = container.tripCoordinator.startRealTrip(_state.value.settings)

    fun startDemo(scenarioId: String): Boolean = container.demoRunner.start(scenarioId)

    fun consumeMessage() {
        container.sessionStore.consumeMessage()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(container) }
        }
    }
}
