package com.yujian.drive.ui.vm

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.repository.TripSummary
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.isImport
import com.yujian.drive.ui.localDate
import com.yujian.drive.ui.matchesQuery
import com.yujian.drive.ui.sourceLabel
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
import java.time.LocalDate

enum class TripSourceFilter(val sources: Set<TripSource>?) {
    ALL(null),
    REAL(setOf(TripSource.REAL)),
    PREVIEW(setOf(TripSource.PREVIEW)),
    DEMO(setOf(TripSource.DEMO)),
    IMPORT(setOf(TripSource.IMPORTED, TripSource.PUBLIC_REPLAY));

    val label: String
        get() = when (this) {
            ALL -> "全部"
            IMPORT -> TripSource.IMPORTED.sourceLabel()
            else -> checkNotNull(sources?.firstOrNull()).sourceLabel()
        }

    fun matches(source: TripSource): Boolean = when (this) {
        ALL -> true
        IMPORT -> source.isImport()
        else -> source in checkNotNull(sources)
    }
}

enum class TripDateFilter(val label: String) {
    ALL("全部"),
    TODAY("今天"),
    LAST_7_DAYS("近7天"),
    LAST_30_DAYS("近30天"),
}

data class TripListUiState(
    val activeProfile: DriverProfile? = null,
    val profileLoaded: Boolean = false,
    val allTrips: List<TripSummary> = emptyList(),
    val trips: List<TripSummary> = emptyList(),
    val sourceFilter: TripSourceFilter = TripSourceFilter.REAL,
    val dateFilter: TripDateFilter = TripDateFilter.ALL,
    val eventFilter: EventType? = null,
    val query: String = "",
    val isLoading: Boolean = true,
    val error: String? = null,
) {
    val hasActiveFilters: Boolean
        get() = sourceFilter != TripSourceFilter.REAL ||
            dateFilter != TripDateFilter.ALL ||
            eventFilter != null ||
            query.isNotBlank()
}

private sealed interface TripsLoad {
    data object NoDriver : TripsLoad
    data object Loading : TripsLoad
    data class Ready(val trips: List<TripSummary>) : TripsLoad
    data class Error(val message: String) : TripsLoad
}

@OptIn(ExperimentalCoroutinesApi::class)
class TripListViewModel(
    private val container: AppContainer,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val initialSource = savedStateHandle.get<String>(KEY_SOURCE)?.let {
        runCatching { TripSourceFilter.valueOf(it) }.getOrNull()
    } ?: TripSourceFilter.REAL
    private val initialDate = savedStateHandle.get<String>(KEY_DATE)?.let {
        runCatching { TripDateFilter.valueOf(it) }.getOrNull()
    } ?: TripDateFilter.ALL
    private val initialEvent = savedStateHandle.get<String>(KEY_EVENT)?.let {
        runCatching { EventType.valueOf(it) }.getOrNull()
    }
    private val initialQuery = savedStateHandle.get<String>(KEY_QUERY).orEmpty()

    private val _state = MutableStateFlow(
        applyFilters(
            TripListUiState(
                sourceFilter = initialSource,
                dateFilter = initialDate,
                eventFilter = initialEvent,
                query = initialQuery,
            ),
        ),
    )
    val state: StateFlow<TripListUiState> = _state.asStateFlow()
    private val retryTick = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            container.driverRepository.activeProfile
                .catch { error ->
                    _state.update {
                        it.copy(
                            profileLoaded = true,
                            isLoading = false,
                            error = error.message ?: "读取驾驶员档案失败，请重试。",
                        )
                    }
                }
                .collect { profile ->
                    _state.update {
                        it.copy(
                            activeProfile = profile,
                            profileLoaded = true,
                        )
                    }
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
                        flowOf(TripsLoad.NoDriver)
                    } else {
                        container.tripRepository.observeTrips(ownerId)
                            .map { trips -> TripsLoad.Ready(trips) as TripsLoad }
                            .onStart { emit(TripsLoad.Loading) }
                            .catch { error ->
                                emit(TripsLoad.Error(error.message ?: "读取行程失败，请重试。"))
                            }
                    }
                }
                .catch { error ->
                    _state.update {
                        it.copy(
                            isLoading = false,
                            error = error.message ?: "读取行程失败，请重试。",
                        )
                    }
                }
                .collect { load ->
                    when (load) {
                        TripsLoad.NoDriver -> _state.update {
                            it.copy(
                                allTrips = emptyList(),
                                trips = emptyList(),
                                isLoading = false,
                                error = null,
                            )
                        }
                        TripsLoad.Loading -> _state.update {
                            it.copy(
                                allTrips = emptyList(),
                                trips = emptyList(),
                                isLoading = true,
                                error = null,
                            )
                        }
                        is TripsLoad.Ready -> _state.update {
                            applyFilters(
                                it.copy(
                                    allTrips = load.trips.sortedByDescending { trip -> trip.endedAtMillis },
                                    isLoading = false,
                                    error = null,
                                ),
                            )
                        }
                        is TripsLoad.Error -> _state.update {
                            it.copy(
                                allTrips = emptyList(),
                                trips = emptyList(),
                                isLoading = false,
                                error = load.message,
                            )
                        }
                    }
                }
        }
    }

    fun setSourceFilter(filter: TripSourceFilter) {
        savedStateHandle[KEY_SOURCE] = filter.name
        _state.update { applyFilters(it.copy(sourceFilter = filter)) }
    }

    fun setDateFilter(filter: TripDateFilter) {
        savedStateHandle[KEY_DATE] = filter.name
        _state.update { applyFilters(it.copy(dateFilter = filter)) }
    }

    fun setEventFilter(type: EventType?) {
        savedStateHandle[KEY_EVENT] = type?.name.orEmpty()
        _state.update { applyFilters(it.copy(eventFilter = type)) }
    }

    fun setQuery(query: String) {
        savedStateHandle[KEY_QUERY] = query
        _state.update { applyFilters(it.copy(query = query)) }
    }

    fun clearFilters() {
        savedStateHandle[KEY_SOURCE] = TripSourceFilter.REAL.name
        savedStateHandle[KEY_DATE] = TripDateFilter.ALL.name
        savedStateHandle[KEY_EVENT] = ""
        savedStateHandle[KEY_QUERY] = ""
        _state.update {
            applyFilters(
                it.copy(
                    sourceFilter = TripSourceFilter.REAL,
                    dateFilter = TripDateFilter.ALL,
                    eventFilter = null,
                    query = "",
                ),
            )
        }
    }

    fun retry() {
        retryTick.update { it + 1 }
    }

    private fun applyFilters(state: TripListUiState): TripListUiState {
        val today = LocalDate.now()
        val filtered = state.allTrips
            .asSequence()
            .filter { state.sourceFilter.matches(it.source) }
            .filter { state.dateFilter.matches(it, today) }
            .filter { state.eventFilter == null || state.eventFilter in it.eventTypes }
            .filter { it.matchesQuery(state.query) }
            .sortedByDescending { it.endedAtMillis }
            .toList()
        return state.copy(trips = filtered)
    }

    private fun TripDateFilter.matches(trip: TripSummary, today: LocalDate): Boolean {
        val day = trip.localDate()
        return when (this) {
            TripDateFilter.ALL -> true
            TripDateFilter.TODAY -> day == today
            TripDateFilter.LAST_7_DAYS ->
                !day.isBefore(today.minusDays(6)) && !day.isAfter(today)
            TripDateFilter.LAST_30_DAYS ->
                !day.isBefore(today.minusDays(29)) && !day.isAfter(today)
        }
    }

    companion object {
        private const val KEY_SOURCE = "trip_filter_source"
        private const val KEY_DATE = "trip_filter_date"
        private const val KEY_EVENT = "trip_filter_event"
        private const val KEY_QUERY = "trip_filter_query"

        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                TripListViewModel(container, createSavedStateHandle())
            }
        }
    }
}
