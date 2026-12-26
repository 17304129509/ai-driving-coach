package com.yujian.drive.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yujian.core.data.repository.ReplaySummary
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.core.domain.report.WeeklyReportGenerator
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.formatDate
import com.yujian.drive.ui.formatTime
import com.yujian.drive.ui.isImport
import com.yujian.drive.ui.isSimulation
import com.yujian.drive.ui.sourceDetailLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

data class ReportEventLink(
    val tripId: String,
    val eventId: String,
    val typeLabel: String,
    val headline: String,
    val timeText: String,
    val sourceLabel: String,
)

data class ReportUiState(
    val report: WeeklyReport? = null,
    val history: List<WeeklyReport> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null,
    val source: TripSource? = null,
    val replay: ReplaySummary? = null,
    val hasTrips: Boolean = false,
    val validObservation: Boolean = false,
    val missingObservations: List<String> = emptyList(),
    val eventLinks: List<ReportEventLink> = emptyList(),
    val hasDriver: Boolean = true,
    val currentWeekStartEpochDay: Long? = null,
)

class ReportViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(ReportUiState())
    val state: StateFlow<ReportUiState> = _state.asStateFlow()

    private val generator = WeeklyReportGenerator()
    private var loading: Job? = null
    private var generation = 0

    init {
        viewModelScope.launch {
            container.settingsRepository.activeDriverId
                .drop(1)
                .collect { refresh(TripSource.REAL) }
        }
    }

    fun select(report: WeeklyReport) {
        _state.value = _state.value.copy(report = report)
    }

    /** Null keeps the source this page is already showing; a fresh page defaults to real. */
    fun refresh(requested: TripSource? = null) {
        val source = requested ?: _state.value.source ?: TripSource.REAL
        loading?.cancel()
        val request = ++generation
        _state.value = ReportUiState(source = source, isLoading = true)
        loading = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { load(source) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ReportUiState(
                    source = source,
                    isLoading = false,
                    error = error.message?.takeIf { it.isNotBlank() } ?: "周报读取失败，请重试。",
                )
            }
            if (request == generation) _state.value = result
        }
    }

    fun retry() {
        refresh(_state.value.source ?: TripSource.REAL)
    }

    private suspend fun load(source: TripSource): ReportUiState {
        val ownerId = container.settingsRepository.currentActiveDriverId()
        if (ownerId.isBlank()) {
            return ReportUiState(
                source = source,
                isLoading = false,
                hasDriver = false,
            )
        }
        val now = System.currentTimeMillis()
        val weekStartEpochDay = generator.weekStartEpochDay(now)
        val zone = ZoneId.systemDefault()
        val weekStartMillis = LocalDate.ofEpochDay(weekStartEpochDay)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val weekEndMillis = LocalDate.ofEpochDay(weekStartEpochDay + 7)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val weekTrips = container.tripRepository
            .getTripsSince(weekStartMillis, ownerId)
            .filter { trip ->
                trip.source == source &&
                    trip.endedAtMillis in weekStartMillis until weekEndMillis &&
                    trip.endedAtMillis <= now
            }
        val eventLinks = eventLinks(weekTrips)

        if (source == TripSource.PUBLIC_REPLAY) {
            val replay = container.reportRepository.publicReplaySummary(now, ownerId)
            return ReportUiState(
                source = source,
                replay = replay,
                hasTrips = weekTrips.isNotEmpty(),
                validObservation = weekTrips.isNotEmpty(),
                eventLinks = eventLinks,
                isLoading = false,
                hasDriver = true,
                currentWeekStartEpochDay = weekStartEpochDay,
            )
        }

        val report = container.reportRepository.generate(
            nowMillis = now,
            source = source,
            persist = true,
            ownerId = ownerId,
        )
        val history = container.reportRepository.history(source, now, ownerId)
        val hasTrips = weekTrips.isNotEmpty()
        val validObservation = weekTrips.any { trip ->
            trip.dataQuality.imuAvailable ||
                trip.dataQuality.gpsAvailable ||
                trip.dataQuality.cameraAvailable
        }
        val missingObservations = if (hasTrips && !validObservation) {
            buildList {
                if (weekTrips.none { it.dataQuality.cameraAvailable }) add("前车画面")
                if (weekTrips.none { it.dataQuality.gpsAvailable }) add("定位")
                if (weekTrips.none { it.dataQuality.imuAvailable }) add("IMU")
            }
        } else {
            emptyList()
        }
        return ReportUiState(
            report = report,
            history = listOf(report) + history,
            source = source,
            hasTrips = hasTrips,
            validObservation = validObservation,
            missingObservations = missingObservations,
            eventLinks = if (validObservation) eventLinks else emptyList(),
            isLoading = false,
            hasDriver = true,
            currentWeekStartEpochDay = weekStartEpochDay,
        )
    }

    private fun eventLinks(trips: List<AnalyzedTrip>): List<ReportEventLink> =
        trips
            .flatMap { trip ->
                trip.events.map { event ->
                    val relativeSeconds = (event.startMillis - trip.startedAtMillis) / 1_000.0
                    ReportEventLink(
                        tripId = trip.id,
                        eventId = event.id,
                        typeLabel = event.type.labelZh,
                        headline = event.explanation?.headline ?: event.type.labelZh,
                        timeText = if (trip.source.isSimulation() || trip.source.isImport()) {
                            "%.1f 秒".format(relativeSeconds)
                        } else {
                            "${formatDate(event.startMillis)} ${formatTime(event.startMillis)}"
                        },
                        sourceLabel = trip.source.sourceDetailLabel(),
                    ) to event.startMillis
                }
            }
            .sortedByDescending { it.second }
            .take(6)
            .map { it.first }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ReportViewModel(container) }
        }
    }
}
