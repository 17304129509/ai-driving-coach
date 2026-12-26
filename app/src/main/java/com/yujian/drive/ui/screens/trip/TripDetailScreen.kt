package com.yujian.drive.ui.screens.trip


import android.content.Intent
import android.content.res.Configuration
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected as semanticSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.camera.EventVideoClip
import com.yujian.drive.camera.VideoArchiveJobState
import com.yujian.drive.camera.VideoArchiveManifest
import com.yujian.drive.data.AppContainer
import com.yujian.drive.sensors.ImuCaptureExportHelper
import com.yujian.drive.sensors.ImuCaptureSessionFiles
import com.yujian.drive.ui.components.AiCapabilitiesDetailContent
import com.yujian.drive.ui.components.ConfidenceMeter
import com.yujian.drive.ui.components.ErrorState
import com.yujian.drive.ui.components.EventEvidenceBar
import com.yujian.drive.ui.components.LoadingState
import com.yujian.drive.ui.components.NonCountingBadge
import com.yujian.drive.ui.components.NoticeBanner
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.RouteCanvas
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
import com.yujian.drive.ui.nonCountingNote
import com.yujian.drive.ui.sourceDetailLabel
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.TripDetailViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripDetailScreen(
    container: AppContainer,
    tripId: String,
    initialEventId: String? = null,
    onBack: () -> Unit,
) {
    val vm: TripDetailViewModel = viewModel(factory = TripDetailViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val palette = LocalYujianPalette.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var selectedEventId by remember { mutableStateOf<String?>(null) }
    var showAiCapabilities by remember { mutableStateOf(false) }
    var locatedEventKey by remember(tripId, initialEventId) { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val aiSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(tripId) {
        selectedEventId = null
        vm.load(tripId)
    }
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
        settings.activeDriverId,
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
                driverKey = settings.activeDriverId.ifBlank { "local-driver" },
                source = currentTrip.source,
                correctionVersion = if (currentEvent.feedback != null) 1 else 0,
                flags = flags,
            )
        }
    }

    val videoPath = trip?.videoPath
    val videoFile = remember(videoPath) {
        videoPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
    }
    val videoMissing = remember(videoPath, videoFile) {
        !videoPath.isNullOrBlank() && videoFile == null
    }
    var videoMeta by remember(videoFile?.absolutePath) { mutableStateOf<TripVideoMeta?>(null) }
    val archiveJobs by container.videoArchiveManager.jobs.collectAsStateWithLifecycle()
    val archiveJob = trip?.id?.let { archiveJobs[it] }
    var archiveManifest by remember(trip?.id) { mutableStateOf<VideoArchiveManifest?>(null) }
    var lastNotifiedArchiveJob by remember(trip?.id) { mutableStateOf<VideoArchiveJobState?>(null) }
    var imuCapture by remember(trip?.id) { mutableStateOf<ImuCaptureSessionFiles?>(null) }
    var playingVideo by remember { mutableStateOf<Pair<String, File>?>(null) }
    var pendingSaveVideoFile by remember { mutableStateOf<File?>(null) }
    var exportingVideo by remember { mutableStateOf(false) }
    var exportingImu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(videoFile?.absolutePath) {
        val target = videoFile
        videoMeta = if (target != null) {
            withContext(Dispatchers.IO) { TripVideoHelper.inspectVideo(target) }
        } else {
            null
        }
    }

    LaunchedEffect(trip?.id, archiveJob) {
        val id = trip?.id ?: return@LaunchedEffect
        archiveManifest = withContext(Dispatchers.IO) {
            container.videoArchiveManager.loadManifest(id)
        }
        val job = archiveJob
        if (job != null && job != lastNotifiedArchiveJob) {
            when (job) {
                is VideoArchiveJobState.Completed -> {
                    lastNotifiedArchiveJob = job
                    archiveManifest = job.manifest
                    if (trip.videoPath != job.manifest.overviewVideoPath) {
                        vm.load(tripId, force = true)
                    }
                    snackbar.showSnackbar(
                        "已极密归档（省 ${job.manifest.savedPercent}%：${TripVideoHelper.formatFileSize(job.manifest.originalBytes)} → ${TripVideoHelper.formatFileSize(job.manifest.archivedBytes)}）",
                    )
                }
                is VideoArchiveJobState.Failed -> {
                    lastNotifiedArchiveJob = job
                    snackbar.showSnackbar("极密压缩失败：${job.reason}")
                }
                is VideoArchiveJobState.Skipped -> {
                    lastNotifiedArchiveJob = job
                    snackbar.showSnackbar(job.reason)
                }
                is VideoArchiveJobState.Running -> Unit
            }
        }
    }

    LaunchedEffect(trip?.id) {
        val id = trip?.id
        imuCapture = if (!id.isNullOrBlank()) {
            withContext(Dispatchers.IO) { ImuCaptureExportHelper.findCaptureForTrip(context, id) }
        } else {
            null
        }
    }

    val saveImuZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { destinationUri ->
        val capture = imuCapture ?: return@rememberLauncherForActivityResult
        if (destinationUri == null) return@rememberLauncherForActivityResult
        val fileName = ImuCaptureExportHelper.suggestedTripExportFileName(capture.tripId)
        scope.launch {
            exportingImu = true
            val res = withContext(Dispatchers.IO) {
                ImuCaptureExportHelper.exportZipToUri(context, capture.files, destinationUri)
            }
            exportingImu = false
            if (res.isSuccess) {
                snackbar.showSnackbar("IMU 原始数据已导出（含 CSV 与 meta.json）")
            } else {
                val fallback = withContext(Dispatchers.IO) {
                    ImuCaptureExportHelper.saveZipToDownloads(context, capture.files, fileName)
                }
                if (fallback != null) {
                    snackbar.showSnackbar("系统文件选择器不可写，已改存到「下载/$fallback」")
                } else {
                    snackbar.showSnackbar("IMU 导出失败：${res.exceptionOrNull()?.message ?: "请重试"}")
                }
            }
        }
    }

    val saveVideoAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("video/mp4"),
    ) { destinationUri ->
        val target = pendingSaveVideoFile ?: videoFile
        pendingSaveVideoFile = null
        if (target == null || destinationUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            exportingVideo = true
            val copied = withContext(Dispatchers.IO) {
                TripVideoHelper.copyToUri(context, target, destinationUri)
            }
            exportingVideo = false
            copied.onSuccess { bytes ->
                snackbar.showSnackbar("视频已导出（${TripVideoHelper.formatFileSize(bytes)}）")
            }.onFailure { err ->
                snackbar.showSnackbar("视频导出失败：${err.message ?: "请重试"}")
            }
        }
    }

    LaunchedEffect(trip?.id, initialEventId, state.isLoading) {
        val target = initialEventId ?: return@LaunchedEffect
        val loaded = trip ?: return@LaunchedEffect
        if (state.isLoading || locatedEventKey == target) return@LaunchedEffect
        val eventIndex = loaded.events.indexOfFirst { it.id == target }
        if (eventIndex < 0) {
            locatedEventKey = target
            snackbar.showSnackbar("未找到要定位的事件，可能已被删除。")
            return@LaunchedEffect
        }
        val publicReplay = loaded.source == TripSource.PUBLIC_REPLAY
        val startIndex = eventListStartIndex(
            publicReplay = publicReplay,
            hasScenes = loaded.sceneSegments.isNotEmpty(),
            showVideoSection = !publicReplay && (videoFile != null || videoMissing),
            showImuSection = !publicReplay && imuCapture != null,
        )
        listState.animateScrollToItem(startIndex + eventIndex)
        locatedEventKey = target
        selectedEventId = target
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        Column(Modifier.fillMaxSize()) {
            TripTopBar(
                onBack = onBack,
                onShare = trip?.takeIf { it.source == TripSource.REAL }?.let { current -> { shareTrip(context, current) } },
            )
            if (state.isLoading && trip == null) {
                LoadingState(Modifier.fillMaxSize())
            } else if (trip == null) {
                val title = when {
                    state.ownerId == "" -> "还没有驾驶员档案"
                    state.notFound -> "没有找到这段行程。"
                    else -> "行程读取失败"
                }
                Box(
                    Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    ErrorState(
                        title = title,
                        detail = state.error ?: "读取行程失败，请重试。",
                        onRetry = { vm.load(tripId, force = true) },
                    )
                }
            } else {
                val publicReplay = trip.source == TripSource.PUBLIC_REPLAY
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (publicReplay) item {
                        YujianCard {
                            Text(
                                text = trip.notes ?: "道路回放",
                                style = MaterialTheme.typography.titleLarge,
                                color = palette.textPrimary,
                                modifier = Modifier.semantics { heading() },
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "${trip.source.sourceDetailLabel()} · %.1f 秒 · %d 条记录".format(
                                    trip.durationSeconds,
                                    trip.eventCount,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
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
                                    text = trip.source.sourceDetailLabel(),
                                    color = palette.accent,
                                    background = palette.background.copy(alpha = 0.72f),
                                )
                                trip.source.nonCountingNote?.let { note ->
                                    NonCountingBadge(note)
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

                    if (!publicReplay && videoFile != null) item {
                        val currentTrip = trip
                        val suggestedName = TripVideoHelper.suggestedExportFileName(
                            startedAtMillis = currentTrip.startedAtMillis,
                            sourceFile = videoFile,
                        )
                        TripVideoCard(
                            videoFile = videoFile,
                            meta = videoMeta,
                            exporting = exportingVideo,
                            archiveManifest = archiveManifest,
                            archiveJob = archiveJob,
                            onCompressNow = {
                                container.videoArchiveManager.enqueueArchive(currentTrip)
                            },
                            onPlay = { playingVideo = "行车视频回放" to videoFile },
                            onExportGallery = {
                                if (exportingVideo) return@TripVideoCard
                                scope.launch {
                                    exportingVideo = true
                                    val res = withContext(Dispatchers.IO) {
                                        TripVideoHelper.exportToGallery(context, videoFile, suggestedName)
                                    }
                                    exportingVideo = false
                                    when (res) {
                                        is VideoExportResult.SavedToGallery ->
                                            snackbar.showSnackbar("已导出到相册：${res.relativePath}/${res.displayName}")
                                        VideoExportResult.RequiresDocumentPicker -> {
                                            pendingSaveVideoFile = videoFile
                                            saveVideoAsLauncher.launch(suggestedName)
                                        }
                                        is VideoExportResult.Failed ->
                                            snackbar.showSnackbar("导出失败：${res.reason}")
                                    }
                                }
                            },
                            onSaveAs = {
                                if (!exportingVideo) {
                                    pendingSaveVideoFile = videoFile
                                    saveVideoAsLauncher.launch(suggestedName)
                                }
                            },
                            onShare = {
                                TripVideoHelper.shareVideo(context, videoFile).onFailure { err ->
                                    scope.launch {
                                        snackbar.showSnackbar("无法分享视频：${err.message ?: "未找到可用应用"}")
                                    }
                                }
                            },
                            onPlayClip = { clip ->
                                val clipFile = File(clip.videoPath)
                                if (clipFile.exists() && clipFile.length() > 0L) {
                                    playingVideo = "高清事件片段 · ${clip.label}" to clipFile
                                } else {
                                    scope.launch { snackbar.showSnackbar("事件高清片段文件不存在") }
                                }
                            },
                            onExportClip = { clip ->
                                val clipFile = File(clip.videoPath)
                                if (!clipFile.exists() || clipFile.length() <= 0L) {
                                    scope.launch { snackbar.showSnackbar("事件高清片段文件不存在") }
                                    return@TripVideoCard
                                }
                                if (exportingVideo) return@TripVideoCard
                                val clipName = "yujian-${clip.clipId}-${currentTrip.id}.mp4"
                                scope.launch {
                                    exportingVideo = true
                                    val res = withContext(Dispatchers.IO) {
                                        TripVideoHelper.exportToGallery(context, clipFile, clipName)
                                    }
                                    exportingVideo = false
                                    when (res) {
                                        is VideoExportResult.SavedToGallery ->
                                            snackbar.showSnackbar("高清片段已导出到相册：${res.relativePath}/${res.displayName}")
                                        VideoExportResult.RequiresDocumentPicker -> {
                                            pendingSaveVideoFile = clipFile
                                            saveVideoAsLauncher.launch(clipName)
                                        }
                                        is VideoExportResult.Failed ->
                                            snackbar.showSnackbar("片段导出失败：${res.reason}")
                                    }
                                }
                            },
                        )
                    } else if (!publicReplay && videoMissing) item {
                        NoticeBanner(
                            text = "视频文件缺失，时间轴与文字记录仍可查看。",
                            icon = Icons.Rounded.Info,
                            color = palette.negative,
                        )
                    }

                    val currentImuCapture = imuCapture
                    if (!publicReplay && currentImuCapture != null) item {
                        TripImuCaptureCard(
                            capture = currentImuCapture,
                            exporting = exportingImu,
                            onExportZip = {
                                if (!exportingImu) {
                                    saveImuZipLauncher.launch(
                                        ImuCaptureExportHelper.suggestedTripExportFileName(currentImuCapture.tripId),
                                    )
                                }
                            },
                            onShareZip = {
                                if (exportingImu) return@TripImuCaptureCard
                                scope.launch {
                                    exportingImu = true
                                    val res = withContext(Dispatchers.IO) {
                                        ImuCaptureExportHelper.shareZip(
                                            context = context,
                                            files = currentImuCapture.files,
                                            fileName = ImuCaptureExportHelper.suggestedTripExportFileName(currentImuCapture.tripId),
                                        )
                                    }
                                    exportingImu = false
                                    res.onFailure { err ->
                                        snackbar.showSnackbar("无法分享 IMU 数据：${err.message ?: "未找到可用应用"}")
                                    }
                                }
                            },
                        )
                    }

                    if (!publicReplay) item {
                        TripStats(trip)
                    }

                    if (trip.sceneSegments.isNotEmpty()) {
                        item {
                            YujianCard {
                                SectionTitle(title = "这段路")
                                Spacer(Modifier.height(14.dp))
                                SceneTimeline(trip.sceneSegments)
                            }
                        }
                    }

                    item {
                        SectionTitle(title = "事件卡")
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
                                    }
                                }
                            }
                        }
                    } else {
                        items(trip.events, key = { it.id }) { event ->
                            EventRow(
                                event = event,
                                prompt = state.prompts.firstOrNull { it.eventId == event.id },
                                tripStart = trip.startedAtMillis,
                                onClick = { selectedEventId = event.id },
                            )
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

    playingVideo?.let { (playerTitle, targetFile) ->
        TripVideoPlayerDialog(
            title = playerTitle,
            videoFile = targetFile,
            onOpenExternal = {
                TripVideoHelper.openExternalPlayer(context, targetFile).onFailure { err ->
                    scope.launch {
                        snackbar.showSnackbar("未找到外部播放器：${err.message ?: "请先导出后查看"}")
                    }
                }
            },
            onDismiss = { playingVideo = null },
        )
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
private fun TripTopBar(onBack: () -> Unit, onShare: (() -> Unit)?) {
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
        Text(
            text = "行程详情",
            style = MaterialTheme.typography.titleLarge,
            color = palette.textPrimary,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp)
                .semantics { heading() },
        )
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
    }
}

@Composable
private fun EventRow(
    event: DrivingEvent,
    prompt: PromptRecord?,
    tripStart: Long,
    onClick: () -> Unit,
) {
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
                    style = MaterialTheme.typography.labelMedium,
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

/**
 * Index of the first event row in the detail LazyColumn. Keep this in sync with
 * the conditional items above `items(trip.events)`: route/replay card, optional
 * video card or missing-video banner, optional stats, optional scenes, and
 * the "事件卡" section heading.
 */
private fun eventListStartIndex(
    publicReplay: Boolean,
    hasScenes: Boolean,
    showVideoSection: Boolean,
    showImuSection: Boolean = false,
): Int = 2 +
    (if (publicReplay) 0 else 1) +
    (if (showVideoSection && !publicReplay) 1 else 0) +
    (if (showImuSection && !publicReplay) 1 else 0) +
    (if (hasScenes) 1 else 0)

@Composable
private fun TripImuCaptureCard(
    capture: ImuCaptureSessionFiles,
    exporting: Boolean,
    onExportZip: () -> Unit,
    onShareZip: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val fileLabels = buildList {
        if (capture.csvFile != null) add("CSV")
        if (capture.metaFile != null) add("meta.json")
    }.joinToString(" + ")
    val sizeText = TripVideoHelper.formatFileSize(capture.totalBytes)

    YujianCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Sensors, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                Text(
                    text = "IMU 原始采样",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = "$fileLabels · $sizeText",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VideoActionChip(
                icon = Icons.Rounded.FileDownload,
                label = if (exporting) "打包中…" else "导出 IMU（ZIP）",
                highlighted = true,
                enabled = !exporting,
                onClick = onExportZip,
                modifier = Modifier.weight(1.4f),
            )
            VideoActionChip(
                icon = Icons.Rounded.Share,
                label = "分享",
                highlighted = false,
                enabled = !exporting,
                onClick = onShareZip,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun TripVideoCard(
    videoFile: File,
    meta: TripVideoMeta?,
    exporting: Boolean,
    onPlay: () -> Unit,
    onExportGallery: () -> Unit,
    onSaveAs: () -> Unit,
    onShare: () -> Unit,
    archiveManifest: VideoArchiveManifest? = null,
    archiveJob: VideoArchiveJobState? = null,
    onCompressNow: (() -> Unit)? = null,
    onPlayClip: ((EventVideoClip) -> Unit)? = null,
    onExportClip: ((EventVideoClip) -> Unit)? = null,
) {
    val palette = LocalYujianPalette.current
    val sizeText = TripVideoHelper.formatFileSize(meta?.fileSizeBytes ?: videoFile.length())
    val durationText = meta?.durationMillis?.let { TripVideoHelper.formatDurationMs(it) }
    val runningJob = archiveJob as? VideoArchiveJobState.Running

    YujianCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Videocam, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
                Text(
                    text = if (archiveManifest != null) "行车视频（HEVC 归档）" else "行车视频",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = listOfNotNull(durationText, sizeText).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary,
            )
        }
        if (archiveManifest != null) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill(
                    text = "已省 ${archiveManifest.savedPercent}%",
                    color = palette.positive,
                    background = palette.positiveSoft,
                )
                Text(
                    text = "原 ${TripVideoHelper.formatFileSize(archiveManifest.originalBytes)} → 现 ${TripVideoHelper.formatFileSize(archiveManifest.archivedBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(156.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surfaceElevated)
                .clickable(onClick = onPlay)
                .semantics(mergeDescendants = true) {
                    contentDescription = "播放行车视频，大小 $sizeText"
                },
            contentAlignment = Alignment.Center,
        ) {
            val thumb = meta?.thumbnail
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = "行程视频首帧预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(palette.background.copy(alpha = 0.76f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.PlayArrow,
                    contentDescription = "播放视频",
                    tint = palette.accent,
                    modifier = Modifier.size(30.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VideoActionChip(
                icon = Icons.Rounded.PlayArrow,
                label = "播放",
                highlighted = true,
                enabled = true,
                onClick = onPlay,
                modifier = Modifier.weight(1f),
            )
            VideoActionChip(
                icon = Icons.Rounded.FileDownload,
                label = if (exporting) "导出中…" else "导出相册",
                highlighted = false,
                enabled = !exporting,
                onClick = onExportGallery,
                modifier = Modifier.weight(1.25f),
            )
            VideoActionChip(
                icon = Icons.Rounded.SaveAlt,
                label = "另存为",
                highlighted = false,
                enabled = !exporting,
                onClick = onSaveAs,
                modifier = Modifier.weight(1f),
            )
            VideoActionChip(
                icon = Icons.Rounded.Share,
                label = "分享",
                highlighted = false,
                enabled = !exporting,
                onClick = onShare,
                modifier = Modifier.weight(0.95f),
            )
        }

        if (runningJob != null) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = runningJob.stage,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${(runningJob.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { runningJob.progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = palette.accent,
                trackColor = palette.surfaceElevated,
            )
        } else if (archiveManifest == null && onCompressNow != null) {
            Spacer(Modifier.height(10.dp))
            VideoActionChip(
                icon = Icons.Rounded.Archive,
                label = "极密压缩（HEVC + 保留 ±8s 事件原画）",
                highlighted = false,
                enabled = !exporting,
                onClick = onCompressNow,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (archiveManifest != null && archiveManifest.eventClips.isNotEmpty() && onPlayClip != null) {
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = palette.hairline)
            Spacer(Modifier.height(10.dp))
            Text(
                text = "事件高清片段（±8s 720p 原画 · ${archiveManifest.eventClips.size} 段）",
                style = MaterialTheme.typography.labelMedium,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                archiveManifest.eventClips.forEach { clip ->
                    val rangeText = "${TripVideoHelper.formatDurationMs(clip.startOffsetMs)}–${TripVideoHelper.formatDurationMs(clip.endOffsetMs)}"
                    val clipSizeText = TripVideoHelper.formatFileSize(clip.sizeBytes)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surfaceElevated)
                            .clickable { onPlayClip(clip) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = "播放高清片段",
                            tint = palette.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = clip.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "$rangeText · $clipSizeText",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary,
                            )
                        }
                        if (onExportClip != null) {
                            IconButton(
                                onClick = { onExportClip(clip) },
                                enabled = !exporting,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.FileDownload,
                                    contentDescription = "导出高清片段",
                                    tint = palette.accent,
                                    modifier = Modifier.size(18.dp),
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
private fun VideoActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalYujianPalette.current
    val bg = if (highlighted) palette.accent else palette.surfaceElevated
    val fg = if (highlighted) palette.background else palette.textPrimary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TripVideoPlayerDialog(
    title: String,
    videoFile: File,
    onOpenExternal: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    var playbackError by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.surface)
                .padding(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onOpenExternal) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("外部播放", color = palette.accent)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭视频", tint = palette.textSecondary)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (playbackError != null) {
                NoticeBanner(
                    text = "内置播放器暂无法解码此视频（$playbackError），请点击右上角「外部播放」或导出到相册查看。",
                    icon = Icons.Rounded.Info,
                    color = palette.warning,
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                val controller = MediaController(ctx)
                                controller.setAnchorView(this)
                                setMediaController(controller)
                                setVideoPath(videoFile.absolutePath)
                                setOnPreparedListener { mp ->
                                    mp.isLooping = false
                                    start()
                                }
                                setOnErrorListener { _, what, extra ->
                                    playbackError = "code=$what/$extra"
                                    true
                                }
                            }
                        },
                        onRelease = { view ->
                            runCatching { view.stopPlayback() }
                        },
                    )
                }
            }
        }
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
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(intent, "分享行程"))
}
