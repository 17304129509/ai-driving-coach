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
import java.io.InputStream
import kotlinx.coroutines.CancellationException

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
    val statsSource: TripSource = TripSource.REAL,
    val importing: Boolean = false,
    val importedTripId: String? = null,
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
                    val source = container.tripRepository.defaultStatsSource()
                    val portfolio = container.habitRepository.loadPortfolio(now, source = source)
                    val report = container.reportRepository.generate(now, source)
                    val demoCount = container.tripRepository.countDemoTrips()
                    HomeUiState(portfolio = portfolio, report = report, demoCount = demoCount, statsSource = source)
                }
            }.onSuccess { result ->
                _state.update {
                    it.copy(
                        portfolio = result.portfolio,
                        report = result.report,
                        demoCount = result.demoCount,
                        statsSource = result.statsSource,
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

    fun importRoadReplay(open: () -> InputStream?) {
        if (_state.value.importing) return
        _state.update { it.copy(importing = true) }
        viewModelScope.launch {
            try {
                val id = withContext(Dispatchers.IO) {
                    checkNotNull(open()).use { container.tripRepository.importRoadReplay(it) }
                }
                _state.update { it.copy(importedTripId = id) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(message = "导入失败，请选择完整的驭见道路回放 JSON。") }
            } finally {
                _state.update { it.copy(importing = false) }
            }
        }
    }

    fun consumeImportedTrip() { _state.update { it.copy(importedTripId = null) } }

    fun startDemo(scenarioId: String): Boolean = container.demoRunner.start(scenarioId)

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
        container.sessionStore.consumeMessage()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(container) }
        }
    }
}
