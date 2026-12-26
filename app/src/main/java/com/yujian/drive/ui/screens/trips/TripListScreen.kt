package com.yujian.drive.ui.screens.trips

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.data.repository.TripSummary
import com.yujian.core.domain.model.EventType
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.EmptyState
import com.yujian.drive.ui.components.ErrorState
import com.yujian.drive.ui.components.GhostActionButton
import com.yujian.drive.ui.components.LoadingState
import com.yujian.drive.ui.components.NonCountingBadge
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.formatDistanceMeters
import com.yujian.drive.ui.formatDurationCompact
import com.yujian.drive.ui.formatTime
import com.yujian.drive.ui.localDate
import com.yujian.drive.ui.missingCollectionLabels
import com.yujian.drive.ui.nonCountingNote
import com.yujian.drive.ui.sourceDetailLabel
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.TripDateFilter
import com.yujian.drive.ui.vm.TripListUiState
import com.yujian.drive.ui.vm.TripListViewModel
import com.yujian.drive.ui.vm.TripSourceFilter
import java.time.LocalDate

private val eventFilterOptions: List<EventType?> = listOf(
    null,
    EventType.TAILGATING,
    EventType.HARSH_BRAKE,
    EventType.HARSH_ACCEL,
    EventType.HARSH_CORNER,
    EventType.LANE_DEPARTURE,
)

private sealed interface TripListEntry {
    val key: String

    data class Header(
        override val key: String,
        val label: String,
    ) : TripListEntry

    data class Trip(
        override val key: String,
        val trip: TripSummary,
    ) : TripListEntry
}

@Composable
fun TripListScreen(
    container: AppContainer,
    onOpenTrip: (String) -> Unit,
    onOpenProfile: () -> Unit,
) {
    val vm: TripListViewModel = viewModel(factory = TripListViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val today = LocalDate.now()
    val entries = remember(state.trips, today) {
        buildList {
            state.trips.groupBy { it.localDate() }.forEach { (day, trips) ->
                add(TripListEntry.Header("header-$day", dayGroupLabel(day, today)))
                trips.forEach { trip ->
                    add(TripListEntry.Trip(trip.id, trip))
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column {
                Text(
                    text = "行程",
                    style = MaterialTheme.typography.displaySmall,
                    color = palette.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                state.activeProfile?.let { profile ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "当前驾驶员：${profile.nickname}",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textSecondary,
                    )
                }
            }
        }

        when {
            !state.profileLoaded && state.error == null -> {
                item { LoadingState(text = "正在读取驾驶员档案…") }
            }
            state.error != null -> {
                item {
                    ErrorState(
                        title = "行程读取失败",
                        detail = state.error.orEmpty(),
                        onRetry = vm::retry,
                    )
                }
            }
            state.activeProfile == null -> {
                item {
                    EmptyState(
                        title = "还没有驾驶员档案",
                        icon = Icons.Rounded.Person,
                    ) {
                        GhostActionButton(
                            text = "去我的创建驾驶员",
                            onClick = onOpenProfile,
                            icon = Icons.Rounded.Person,
                        )
                    }
                }
            }
            state.isLoading -> {
                item {
                    if (!state.profileLoaded) {
                        LoadingState(text = "正在读取驾驶员档案…")
                    } else {
                        LoadingState(text = "正在读取行程…")
                    }
                }
            }
            else -> {
                item {
                    TripFilters(
                        state = state,
                        onQueryChange = vm::setQuery,
                        onSourceFilterChange = vm::setSourceFilter,
                        onDateFilterChange = vm::setDateFilter,
                        onEventFilterChange = vm::setEventFilter,
                    )
                }

                if (state.allTrips.isEmpty()) {
                    item {
                        EmptyState(
                            title = "还没有行程",
                            icon = Icons.Rounded.Route,
                        )
                    }
                } else if (state.trips.isEmpty()) {
                    item {
                        EmptyState(
                            title = "没有符合条件的行程",
                            icon = Icons.Rounded.Search,
                        ) {
                            GhostActionButton(
                                text = "清空筛选",
                                onClick = vm::clearFilters,
                                icon = Icons.Rounded.Close,
                            )
                        }
                    }
                } else {
                    entries.forEach { entry ->
                        when (entry) {
                            is TripListEntry.Header -> item(key = entry.key) {
                                Text(
                                    text = entry.label,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.textSecondary,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .semantics { heading() },
                                )
                            }
                            is TripListEntry.Trip -> item(key = entry.key) {
                                TripRow(
                                    trip = entry.trip,
                                    onClick = { onOpenTrip(entry.trip.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TripFilters(
    state: TripListUiState,
    onQueryChange: (String) -> Unit,
    onSourceFilterChange: (TripSourceFilter) -> Unit,
    onDateFilterChange: (TripDateFilter) -> Unit,
    onEventFilterChange: (EventType?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("搜索备注、来源、事件或行程 ID") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                )
            },
            trailingIcon = if (state.query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清空搜索",
                        )
                    }
                }
            } else {
                null
            },
        )

        FilterGroupLabel("来源")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TripSourceFilter.entries.forEach { option ->
                FilterChip(
                    selected = state.sourceFilter == option,
                    onClick = { onSourceFilterChange(option) },
                    label = { Text(option.label) },
                )
            }
        }

        FilterGroupLabel("日期")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TripDateFilter.entries.forEach { option ->
                FilterChip(
                    selected = state.dateFilter == option,
                    onClick = { onDateFilterChange(option) },
                    label = { Text(option.label) },
                )
            }
        }

        FilterGroupLabel("事件类型")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            eventFilterOptions.forEach { option ->
                FilterChip(
                    selected = state.eventFilter == option,
                    onClick = { onEventFilterChange(option) },
                    label = { Text(option?.labelZh ?: "全部") },
                )
            }
        }

    }
}

@Composable
private fun FilterGroupLabel(text: String) {
    val palette = LocalYujianPalette.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = palette.textSecondary,
    )
}

@Composable
private fun TripRow(
    trip: TripSummary,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val missing = remember(trip) { trip.missingCollectionLabels() }
    val note = trip.notes?.takeIf { it.isNotBlank() }
    YujianCard(
        onClick = onClick,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = formatTime(trip.startedAtMillis),
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = palette.textTertiary,
            )
        }
        Spacer(Modifier.height(8.dp))
        Pill(text = trip.source.sourceDetailLabel())
        if (trip.hasVideo) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.VideoLibrary,
                    contentDescription = null,
                    tint = palette.positive,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = "含视频",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.positive,
                )
            }
        }
        trip.source.nonCountingNote?.let { note ->
            Spacer(Modifier.height(6.dp))
            NonCountingBadge(note)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "${formatDurationCompact(trip.durationSeconds)} · " +
                "${formatDistanceMeters(trip.distanceKm * 1000.0)} · ${trip.eventCount} 个事件",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
        )
        if (missing.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "采集缺项：${missing.joinToString(" / ")}",
                style = MaterialTheme.typography.bodySmall,
                color = palette.warning,
            )
        }
        if (note != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun dayGroupLabel(day: LocalDate, today: LocalDate): String = when (day) {
    today -> "今天"
    today.minusDays(1) -> "昨天"
    else -> "${day.monthValue}月${day.dayOfMonth}日 ${weekdayLabel(day)}"
}

private fun weekdayLabel(day: LocalDate): String = when (day.dayOfWeek.value) {
    1 -> "周一"
    2 -> "周二"
    3 -> "周三"
    4 -> "周四"
    5 -> "周五"
    6 -> "周六"
    else -> "周日"
}
