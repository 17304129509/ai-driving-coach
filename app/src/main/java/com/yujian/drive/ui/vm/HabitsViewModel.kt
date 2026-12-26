package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.repository.ReplaySummary
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.isValidProgressTrip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HabitsUiState(
    val portfolio: HabitPortfolio = HabitPortfolio.EMPTY,
    val isLoading: Boolean = true,
    val source: TripSource? = null,
    val replay: ReplaySummary? = null,
    val hasDriver: Boolean = true,
    /** Trips in the selected source that count toward the 3-trip baseline. */
    val validProgressCount: Int = 0,
    /** True when every valid trip in the selected source lacks a camera. */
    val missingCamera: Boolean = false,
    /**
     * Habit categories that cannot be judged from the available signals after
     * three valid trips (for example following distance without a camera).
     * They must read "无法判断", never "0 次".
     */
    val missingHabitTypes: Set<HabitType> = emptySet(),
    val error: String? = null,
)

class HabitsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(HabitsUiState())
    val state: StateFlow<HabitsUiState> = _state.asStateFlow()

    private var loading: Job? = null
    private var generation = 0

    init {
        viewModelScope.launch {
            container.settingsRepository.activeDriverId
                .drop(1)
                .collect { refresh(TripSource.REAL) }
        }
    }

    /** Null keeps the source this page is already showing; a fresh page defaults to real. */
    fun refresh(requested: TripSource? = null) {
        val source = requested ?: _state.value.source ?: TripSource.REAL
        loading?.cancel()
        val request = ++generation
        _state.value = HabitsUiState(source = source, isLoading = true)
        loading = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { load(source) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                HabitsUiState(
                    source = source,
                    isLoading = false,
                    error = error.message?.takeIf { it.isNotBlank() } ?: "习惯画像读取失败，请重试。",
                )
            }
            if (request == generation) _state.value = result
        }
    }

    fun retry() {
        refresh(_state.value.source ?: TripSource.REAL)
    }

    private suspend fun load(source: TripSource): HabitsUiState {
        val ownerId = container.settingsRepository.currentActiveDriverId()
        if (ownerId.isBlank()) {
            return HabitsUiState(
                source = source,
                isLoading = false,
                hasDriver = false,
            )
        }
        val now = System.currentTimeMillis()
        if (source == TripSource.PUBLIC_REPLAY) {
            return HabitsUiState(
                source = source,
                replay = container.reportRepository.publicReplaySummary(now, ownerId),
                isLoading = false,
                hasDriver = true,
            )
        }
        val trips = container.tripRepository.observeTrips(ownerId).first()
        val validTrips = trips.filter { trip ->
            if (source == TripSource.REAL) {
                trip.isValidProgressTrip()
            } else {
                trip.source == source &&
                    trip.durationSeconds >= 30.0 &&
                    (trip.imuAvailable || trip.gpsAvailable)
            }
        }
        val portfolio = container.habitRepository.loadPortfolio(
            nowMillis = now,
            source = source,
            ownerId = ownerId,
        )
        val hasEnoughTrips = validTrips.size >= 3
        val missingHabitTypes = if (!hasEnoughTrips) {
            emptySet()
        } else {
            buildSet {
                if (validTrips.none { it.cameraAvailable }) {
                    add(HabitType.TAILGATING)
                    add(HabitType.LANE_DEPARTURE)
                }
                if (validTrips.none { it.imuAvailable }) {
                    add(HabitType.HARSH_BRAKE)
                    add(HabitType.HARSH_ACCEL)
                    add(HabitType.HARSH_CORNER)
                }
            }
        }
        return HabitsUiState(
            portfolio = portfolio,
            source = source,
            isLoading = false,
            hasDriver = true,
            validProgressCount = validTrips.size,
            missingCamera = validTrips.isNotEmpty() && validTrips.none { it.cameraAvailable },
            missingHabitTypes = missingHabitTypes,
        )
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { HabitsViewModel(container) }
        }
    }
}
