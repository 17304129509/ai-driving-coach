package com.yujian.drive.ui.screens.trip


import android.content.Intent
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected as semanticSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.data.settings.AppSettings
import com.yujian.core.domain.explain.AiFeatureFlags
import com.yujian.core.domain.explain.AiGenerationSource
import com.yujian.core.domain.explain.EventExplanationResult
import com.yujian.core.domain.explain.ExplanationContext
import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.AiCapabilitiesDetailContent
import com.yujian.drive.ui.components.ConfidenceMeter
import com.yujian.drive.ui.components.EventEvidenceBar
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.RouteCanvas
import com.yujian.drive.ui.components.SceneChip
import com.yujian.drive.ui.components.SceneTimeline
import com.yujian.drive.ui.components.SectionTitle
import com.yujian.drive.ui.components.StatBlock
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.components.eventColor
import com.yujian.drive.ui.components.eventIcon
import com.yujian.drive.ui.formatDateWithWeekday
import com.yujian.drive.ui.formatDistanceMeters
import com.yujian.drive.ui.formatDuration
import com.yujian.drive.ui.formatRate
import com.yujian.drive.ui.formatSpeedKph
import com.yujian.drive.ui.formatTime
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.TripDetailViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripDetailScreen(
    container: AppContainer,
    tripId: String,
    onBack: () -> Unit,
) {
    val vm: TripDetailViewModel = viewModel(factory = TripDetailViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val palette = LocalYujianPalette.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var selectedEventId by remember { mutableStateOf<String?>(null) }
    var showAiCapabilities by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val aiSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(tripId) { vm.load(tripId) }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    val trip = state.trip
    val selectedEvent = trip?.events?.firstOrNull { it.id == selectedEventId }
    var aiResult by remember(selectedEvent?.id) { mutableStateOf<EventExplanationResult?>(null) }

    LaunchedEffect(
        selectedEvent?.id,
        selectedEvent?.feedback?.verdict,
        settings.aiMasterEnabled,
        settings.aiEventExplainEnabled,
        settings.aiProxyBaseUrl,
    ) {
        val currentEvent = selectedEvent
        val currentTrip = trip
        if (currentEvent == null || currentTrip == null || currentEvent.replay != null) {
            aiResult = null
            return@LaunchedEffect
        }
        if (!settings.aiMasterEnabled || !settings.aiEventExplainEnabled) {
            aiResult = null
            return@LaunchedEffect
        }
        val flags = AiFeatureFlags(
            masterEnabled = settings.aiMasterEnabled,
            eventExplanationEnabled = settings.aiEventExplainEnabled,
            weeklyReportSummaryEnabled = settings.aiWeeklySummaryEnabled,
        )
        val expContext = ExplanationContext(
            event = currentEvent,
            scene = currentEvent.scene,
            timeLabel = formatTime(currentEvent.startMillis),
            repeatedThisWeek = currentTrip.events.count { it.type == currentEvent.type },
        )
        aiResult = withContext(Dispatchers.IO) {
            container.aiCoachingService.explainEvent(
                context = expContext,
                driverKey = "local-driver",
                source = currentTrip.source,
                correctionVersion = if (currentEvent.feedback != null) 1 else 0,
                flags = flags,
            )
        }
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        Column(Modifier.fillMaxSize()) {
            TripTopBar(
                trip = trip,
                onBack = onBack,
                onShare = trip?.takeUnless { it.source == TripSource.PUBLIC_REPLAY }?.let { current -> { shareTrip(context, current) } },
            )
            if (state.isLoading && trip == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = palette.accent)
                }
            } else if (trip == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("没有找到这段行程。", color = palette.textSecondary)
                }
            } else {
                val publicReplay = trip.source == TripSource.PUBLIC_REPLAY
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (publicReplay) item {
                        YujianCard {
                            Text(trip.notes ?: "道路回放", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                            Text("公开道路回放 · %.1f 秒 · %d 条记录".format(trip.durationSeconds, trip.eventCount),
                                color = palette.textSecondary)
                            if (trip.eligibleFollowMs > 0) Text(
                                "可核验的主线跟车 %.1f 秒".format(trip.eligibleFollowMs / 1_000.0),
                                color = palette.textSecondary,
                            )
                        }
                    } else item {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(218.dp)
                                .clip(RoundedCornerShape(24.dp)),
                        ) {
                            RouteCanvas(
                                route = trip.route,
                                events = trip.events,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Pill(
                                    text = formatDateWithWeekday(trip.startedAtMillis),
                                    color = palette.textSecondary,
                                    background = palette.background.copy(alpha = 0.72f),
                                )
                                if (trip.source == TripSource.DEMO || trip.source == TripSource.PREVIEW) {
                                    Pill(
                                        text = "示例",
                                        color = palette.accent,
                                        background = palette.background.copy(alpha = 0.72f),
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Pill(
                                    text = "${trip.eventCount} 个事件",
                                    color = palette.accent,
                                    background = palette.background.copy(alpha = 0.78f),
                                )
                                Pill(
                                    text = "数据完整度 ${(trip.dataQuality.score * 100).toInt()}%",
                                    color = palette.textSecondary,
                                    background = palette.background.copy(alpha = 0.78f),
                                )
                            }
                        }
                    }

                    if (!publicReplay) item {
                        TripStats(trip)
                    }

                    if (trip.sceneSegments.isNotEmpty()) {
                        item {
                            YujianCard {
                                SectionTitle(
                                    title = "这段路",
                                    subtitle = "场景来自 IMU、定位与后摄的融合推断；没有地图 Key 也能工作。",
                                )
                                Spacer(Modifier.height(14.dp))
                                SceneTimeline(trip.sceneSegments)
                            }
                        }
                    }

                    if (!publicReplay) item {
                        TripNarrative(trip, state.prompts)
                    }

                    item {
                        SectionTitle(
                            title = "事件卡",
                            subtitle = "每一张卡只讲一件事：发生了什么、为什么、你做了什么、下次怎么做。",
                        )
                    }

                    if (trip.events.isEmpty()) {
                        item {
                            YujianCard {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier
                                            .size(42.dp)
                                            .clip(CircleShape)
                                            .background(palette.positiveSoft),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Rounded.Insights, null, tint = palette.positive)
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            "这次没有需要提醒的事件",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = palette.textPrimary,
                                        )
                                        Text(
                                            if (publicReplay) "这段回放未生成疑似短时距记录。"
                                            else "继续保持 2 秒车距；下一次行程会重新建立基线。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        items(trip.events, key = { it.id }) { event ->
                            EventRow(event = event, prompt = state.prompts.firstOrNull { it.eventId == event.id },
                                tripStart = trip.startedAtMillis, onClick = { selectedEventId = event.id })
                        }
                    }

                    if (!publicReplay && trip.dataQuality.degradations.isNotEmpty()) {
                        item {
                            YujianCard {
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(
                                        Icons.Rounded.Info,
                                        null,
                                        tint = palette.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column {
                                        Text(
                                            "数据说明",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = palette.textPrimary,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        trip.dataQuality.degradations.forEach { line ->
                                            Text(
                                                "· $line",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = palette.textSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        )
    }

    if (selectedEvent != null) {
        ModalBottomSheet(
            onDismissRequest = { selectedEventId = null },
            sheetState = sheetState,
            containerColor = palette.surface,
        ) {
            EventSheetContent(
                event = selectedEvent,
                tripSource = checkNotNull(trip).source,
                prompt = state.prompts.firstOrNull { it.eventId == selectedEvent.id },
                tripStart = checkNotNull(trip).startedAtMillis,
                aiResult = aiResult,
                feedbackBusy = state.isLoading,
                onFeedback = { verdict ->
                    vm.submitFeedback(selectedEvent.id, verdict)
                },
                onOpenAiCapabilities = { showAiCapabilities = true },
                onClose = { selectedEventId = null },
            )
        }
    }

    if (showAiCapabilities) {
        ModalBottomSheet(
            onDismissRequest = { showAiCapabilities = false },
            sheetState = aiSheetState,
            containerColor = palette.surface,
        ) {
            AiCapabilitiesDetailContent(
                settings = settings,
                onClose = { showAiCapabilities = false },
            )
        }
    }
}

@Composable
private fun TripTopBar(trip: AnalyzedTrip?, onBack: () -> Unit, onShare: (() -> Unit)?) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Rounded.ArrowBack, "返回", tint = palette.textPrimary)
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(
                text = "行程详情",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )
            if (trip != null) {
                Text(
                    text = "${formatTime(trip.startedAtMillis)} · ${formatDateWithWeekday(trip.startedAtMillis)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )
            }
        }
        if (onShare != null) {
            IconButton(onClick = onShare) {
                Icon(Icons.Rounded.Share, "分享", tint = palette.textSecondary)
            }
        }
    }
}

@Composable
private fun TripStats(trip: AnalyzedTrip) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            StatBlock(
                label = "里程",
                value = String.format(java.util.Locale.CHINA, "%.1f", trip.distanceKm),
                unit = "公里",
                modifier = Modifier.weight(1f),
            )
            StatBlock(
                label = "用时",
                value = (trip.durationSeconds / 60).toInt().toString(),
                unit = "分钟",
                modifier = Modifier.weight(1f),
            )
            StatBlock(
                label = "平均速度",
                value = formatSpeedKph(trip.avgSpeedMps),
                unit = "km/h",
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(
                text = "跟车过近 ${trip.tailgatingCount}",
                color = palette.accent,
                background = palette.accentSoft,
            )
            Pill(
                text = "急刹 ${trip.harshBrakeCount}",
                color = palette.negative,
                background = palette.negativeSoft,
            )
        }
        Spacer(Modifier.height(12.dp))
        ConfidenceMeter(
            value = trip.dataQuality.score,
            modifier = Modifier.fillMaxWidth(),
            color = palette.positive,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "本次数据完整度 ${(trip.dataQuality.score * 100).toInt()}%",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
    }
}

@Composable
private fun TripNarrative(trip: AnalyzedTrip, prompts: List<PromptRecord>) {
    val palette = LocalYujianPalette.current
    val quiet = prompts.count { it.action == PromptAction.DEFER }
    val spoken = prompts.count { it.channel == com.yujian.core.domain.model.PromptChannel.VOICE }
    val haptic = prompts.count { it.channel == com.yujian.core.domain.model.PromptChannel.HAPTIC }
    val summary = buildString {
        append("这段 ")
        append(String.format(java.util.Locale.CHINA, "%.1f", trip.distanceKm))
        append(" 公里里，识别到 ")
        append(trip.eventCount)
        append(" 个事件")
        if (trip.tailgatingCount > 0) {
            append("，其中跟车过近 ")
            append(trip.tailgatingCount)
            append(" 次")
        }
        append("。")
        if (spoken > 0) append("行车中语音提醒 $spoken 次")
        if (haptic > 0) {
            if (spoken > 0) append("，")
            append("轻震 $haptic 次")
        }
        if (quiet > 0) append("，另有 $quiet 次我们选择不打扰")
        append("。")
    }
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Insights, null, tint = palette.accent, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "本程解读",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )
            Spacer(Modifier.weight(1f))
            Pill(
                text = if (trip.source == TripSource.DEMO || trip.source == TripSource.PREVIEW) "模拟" else "真实行程",
                color = palette.textSecondary,
                background = palette.surfaceElevated,
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        if (trip.events.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            val scenes = trip.events.mapNotNull { event -> event.scene.takeIf { it != com.yujian.core.domain.model.RoadScene.UNKNOWN } }
            if (scenes.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    scenes.distinct().take(3).forEach { SceneChip(it) }
                }
            }
        }
    }
}

@Composable
private fun EventRow(event: DrivingEvent, prompt: PromptRecord?, tripStart: Long, onClick: () -> Unit) {
    val palette = LocalYujianPalette.current
    val color = eventColor(event.type)
    YujianCard(onClick = onClick, contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(eventIcon(event.type), null, tint = color, modifier = Modifier.size(21.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (event.replay == null) event.type.labelZh else event.explanation?.headline.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = color,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (event.replay == null) formatTime(event.startMillis)
                            else "%.1f 秒 · %s".format(((prompt?.decidedAtMillis ?: event.startMillis) - tripStart) / 1000.0,
                                prompt?.action?.replayLabel ?: "回放"),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                    if (event.scene != com.yujian.core.domain.model.RoadScene.UNKNOWN) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = event.scene.labelZh,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    text = if (event.replay == null) event.explanation?.headline ?: event.type.labelZh
                        else event.feedback?.verdict?.let { "已反馈 · ${it.labelZh}" } ?: "第 ${event.replay?.frame} 帧",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = metricLine(event),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                if (event.replay == null) Text(
                    text = "${(event.confidence * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (event.confidence > 0.65) palette.positive else palette.textSecondary,
                )
                Icon(Icons.Rounded.ChevronRight, null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

private fun metricLine(event: DrivingEvent): String = when {
    event.replay != null && event.evidence.timeHeadwaySeconds == null -> "车头时距无法判断"
    event.replay != null -> "车头时距 %.2f 秒 · 持续 %.1f 秒".format(event.evidence.timeHeadwaySeconds, event.durationSeconds)
    else -> when (event.type) {
    EventType.TAILGATING -> "最小车距 ${formatRate(event.peakValue)} 秒 · 持续 ${event.durationSeconds.toInt()} 秒"
    EventType.HARSH_BRAKE, EventType.HARSH_ACCEL, EventType.HARSH_CORNER ->
        "峰值 ${formatRate(abs(event.peakValue) / 9.80665)}g · 持续 ${formatRate(event.durationSeconds)} 秒"
    EventType.LANE_DEPARTURE -> "最大偏移 ${formatRate(event.peakValue)} 米 · 持续 ${event.durationSeconds.toInt()} 秒"
    }
}

@Composable
private fun EventSheetContent(
    event: DrivingEvent,
    tripSource: TripSource,
    prompt: PromptRecord?,
    tripStart: Long,
    aiResult: EventExplanationResult?,
    feedbackBusy: Boolean,
    onFeedback: (FeedbackVerdict) -> Unit,
    onOpenAiCapabilities: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val color = eventColor(event.type)
    val explanation = aiResult?.explanation ?: event.explanation
    val explanationSource = aiResult?.generationSource ?: AiGenerationSource.LOCAL_TEMPLATE
    val replay = event.replay
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val explanationAndEvidence: @Composable () -> Unit = {
        if (replay != null) {
            ReplayEventEvidence(event, replay, prompt, tripStart)
        } else {
            ExplanationBlock("发生了什么", explanation?.whatHappened ?: "记录到一次${event.type.labelZh}。")
            ExplanationBlock("为什么", explanation?.why ?: "需要更多上下文才能解释。")
            ExplanationBlock("你做了什么", explanation?.whatYouDid ?: "没有足够的横向数据判断。", color = palette.positive)
            ExplanationBlock("下次怎么做", explanation?.nextAction ?: "保持 2 秒车距，提前松油。", color = palette.accent)
        }

        explanation?.evidenceLine?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(6.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }
        explanation?.confidenceNote?.let {
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceElevated)
                    .padding(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(Icons.Rounded.Info, null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
            }
        }
        aiResult?.fallbackReason?.let { reason ->
            Spacer(Modifier.height(8.dp))
            Text(
                text = "文案说明：${reason.labelZh}",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }

        Spacer(Modifier.height(14.dp))
        EventEvidenceBar(
            event = event,
            tripSource = tripSource,
            prompt = prompt,
            explanationSource = explanationSource,
            onOpenAiCapabilities = onOpenAiCapabilities,
        )
    }

    val feedbackControls: @Composable () -> Unit = {
        Text(
            "这条准不准？",
            style = MaterialTheme.typography.titleSmall,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (replay == null) "反馈会改变下一次提醒的时机与通道，也会修正画像。"
            else "纠正会更新回放周报，也可导出到电脑定位这条记录。",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(12.dp))
        val verdicts = listOf(
            FeedbackVerdict.RIGHT to "说得对",
            FeedbackVerdict.TOO_EARLY to "太早",
            FeedbackVerdict.TOO_NOISY to "太吵",
            FeedbackVerdict.BAD_TIMING to "不合时宜",
        ).filter { (verdict, _) -> replay == null || verdict != FeedbackVerdict.BAD_TIMING }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            verdicts.forEach { (verdict, label) ->
                val isSelected = event.feedback?.verdict == verdict
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) color.copy(alpha = 0.18f) else palette.surfaceElevated)
                        .semantics(mergeDescendants = true) {
                            semanticSelected = isSelected
                            contentDescription = "反馈选项：$label，${if (isSelected) "已选中" else "未选中"}"
                        }
                        .clickable(enabled = !feedbackBusy) { onFeedback(verdict) }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) color else palette.textSecondary,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        TextButton(enabled = !feedbackBusy, onClick = { onFeedback(FeedbackVerdict.WRONG_EVENT) }) {
            Text(if (replay == null) "这不是我的习惯" else "不准确")
        }
        if (event.type == EventType.TAILGATING) {
            listOf(FeedbackVerdict.WRONG_LEAD, FeedbackVerdict.WRONG_GAP, FeedbackVerdict.BAD_TIMING).forEach { verdict ->
                if (replay != null || verdict != FeedbackVerdict.BAD_TIMING) {
                    TextButton(enabled = !feedbackBusy, onClick = { onFeedback(verdict) }) { Text(verdict.labelZh) }
                }
            }
        }
        event.feedback?.let { feedback ->
            Text(
                text = "已反馈：${feedback.verdict.labelZh}",
                style = MaterialTheme.typography.labelSmall,
                color = palette.positive,
            )
        }
        Spacer(Modifier.height(6.dp))
        if (event.type == EventType.TAILGATING) RoadCaseButton()
        TextButton(onClick = onClose) { Text("收起", color = palette.textSecondary) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 22.dp, end = 22.dp, bottom = 30.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(eventIcon(event.type), null, tint = color, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (replay == null) event.type.labelZh else "公开回放",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Text(
                    text = if (replay == null) "${formatTime(event.startMillis)} · ${event.scene.labelZh}" else replay.source,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )
            }
            if (replay == null) Pill(
                text = "${(event.confidence * 100).toInt()}% 把握",
                color = if (event.confidence > 0.65) palette.positive else palette.accent,
                background = if (event.confidence > 0.65) palette.positiveSoft else palette.accentSoft,
            )
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = explanation?.headline ?: event.type.labelZh,
            style = MaterialTheme.typography.headlineMedium,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(18.dp))

        if (isLandscape) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1.15f)) {
                    explanationAndEvidence()
                }
                Column(Modifier.weight(0.85f)) {
                    feedbackControls()
                }
            }
        } else {
            explanationAndEvidence()
            Spacer(Modifier.height(22.dp))
            feedbackControls()
        }
    }
}

@Composable
private fun ExplanationBlock(
    label: String,
    body: String,
    color: Color = LocalYujianPalette.current.textPrimary,
) {
    val palette = LocalYujianPalette.current
    Column(Modifier.padding(bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textTertiary,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary,
        )
    }
}

private fun shareTrip(context: android.content.Context, trip: AnalyzedTrip) {
    val first = trip.events.firstOrNull()?.explanation?.headline
    val text = buildString {
        append("驭见 · 行程复盘\n")
        append(formatDateWithWeekday(trip.startedAtMillis)).append(" ")
        append(formatTime(trip.startedAtMillis)).append("\n")
        append("${String.format(java.util.Locale.CHINA, "%.1f", trip.distanceKm)} 公里 · ")
        append("${trip.eventCount} 个事件\n")
        if (first != null) {
            append("最值得看的一次：").append(first).append("\n")
        }
        append("只跟自己比，不排名。")
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "分享行程"))
}
