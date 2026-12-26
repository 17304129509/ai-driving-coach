package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.repository.TodaySummary
import com.yujian.core.data.repository.TripSummary
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.pipeline.LiveTripSnapshot
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.isSameWeek
import com.yujian.drive.ui.isValidProgressTrip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Each overview block has its own loading/failure state. A failed read is never
 * collapsed into a zero, so an empty day and an unreadable day look different.
 */
sealed interface HomeBlock<out T> {
    data object Loading : HomeBlock<Nothing>
    data object NoDriver : HomeBlock<Nothing>
    data class Ready<T>(val value: T) : HomeBlock<T>
    data class Failed(val message: String) : HomeBlock<Nothing>
}

data class WeekProgress(
    val tripCount: Int,
    val distanceMeters: Double,
    val eventCount: Int,
    val validTripCount: Int,
    val reportHeadline: String?,
    val reportWeekLabel: String?,
)

data class HomeUiState(
    val settings: AppSettings = AppSettings(),
    val settingsLoaded: Boolean = false,
    val activeProfile: DriverProfile? = null,
    val profileLoaded: Boolean = false,
    val phase: SessionPhase = SessionPhase.IDLE,
    val session: LiveTripSnapshot? = null,
    val today: HomeBlock<TodaySummary> = HomeBlock.Loading,
    val week: HomeBlock<WeekProgress> = HomeBlock.Loading,
)

private data class HomeBlocks(
    val today: HomeBlock<TodaySummary>,
    val week: HomeBlock<WeekProgress>,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()
    private val retryTick = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            container.settingsRepository.settings.collect { settings ->
                _state.update {
                    it.copy(
                        settings = settings,
                        settingsLoaded = true,
                    )
                }
            }
        }

        viewModelScope.launch {
            container.driverRepository.activeProfile.collect { profile ->
                _state.update {
                    it.copy(
                        activeProfile = profile,
                        profileLoaded = true,
                    )
                }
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
            combine(
                container.driverRepository.activeProfile
                    .map { it?.id }
                    .distinctUntilChanged(),
                retryTick,
            ) { ownerId, _ -> ownerId }
                .flatMapLatest { ownerId ->
                    if (ownerId.isNullOrBlank()) {
                        flowOf(HomeBlocks(HomeBlock.NoDriver, HomeBlock.NoDriver))
                    } else {
                        container.tripRepository.observeTrips(ownerId)
                            .map { trips -> loadBlocks(ownerId, trips) }
                            .onStart { emit(HomeBlocks(HomeBlock.Loading, HomeBlock.Loading)) }
                            .catch { error ->
                                emit(
                                    HomeBlocks(
                                        HomeBlock.Failed(error.message ?: "读取今日数据失败，请重试。"),
                                        HomeBlock.Failed(error.message ?: "读取本周数据失败，请重试。"),
                                    ),
                                )
                            }
                    }
                }
                .collect { blocks ->
                    _state.update {
                        it.copy(
                            today = blocks.today,
                            week = blocks.week,
                        )
                    }
                }
        }
    }

    /**
     * Reloads both overview blocks. The real data is recomputed exclusively from
     * the active driver's trips; no demo seeder runs here.
     */
    fun refresh() {
        retryTick.update { it + 1 }
    }

    private suspend fun loadBlocks(ownerId: String, trips: List<TripSummary>): HomeBlocks {
        val now = System.currentTimeMillis()

        val today = load("读取今日数据失败，请重试。") {
            container.tripRepository.todaySummary(ownerId, now)
        }

        val week = load("读取本周数据失败，请重试。") {
            val weekTrips = trips.filter { trip ->
                trip.source == TripSource.REAL && isSameWeek(trip.endedAtMillis, now)
            }
            val report = if (weekTrips.isNotEmpty()) {
                container.reportRepository.generate(
                    nowMillis = now,
                    source = TripSource.REAL,
                    persist = false,
                    ownerId = ownerId,
                )
            } else {
                null
            }
            WeekProgress(
                tripCount = weekTrips.size,
                distanceMeters = weekTrips.sumOf { it.distanceKm * 1000.0 },
                eventCount = weekTrips.sumOf { it.eventCount },
                validTripCount = trips.count { it.isValidProgressTrip() },
                reportHeadline = report?.headline,
                reportWeekLabel = report?.weekLabel,
            )
        }

        return HomeBlocks(today, week)
    }

    private suspend fun <T> load(
        failureMessage: String,
        block: suspend () -> T,
    ): HomeBlock<T> = try {
        HomeBlock.Ready(withContext(Dispatchers.IO) { block() })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        HomeBlock.Failed(failureMessage)
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(container) }
        }
    }
}
