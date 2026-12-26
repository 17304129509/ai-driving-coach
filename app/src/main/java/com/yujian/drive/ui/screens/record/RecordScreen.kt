package com.yujian.drive.ui.screens.record

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.domain.model.ActiveRisk
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TimingLevel
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.CameraAvailability
import com.yujian.drive.session.CameraResolution
import com.yujian.drive.session.CaptureStatus
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.RecordingPulse
import com.yujian.drive.ui.components.RoadBackdrop
import com.yujian.drive.ui.components.RouteCanvas
import com.yujian.drive.ui.components.SceneChip
import com.yujian.drive.ui.formatDistanceMeters
import com.yujian.drive.ui.formatElapsed
import com.yujian.drive.ui.formatRate
import com.yujian.drive.ui.formatSpeedKph
import com.yujian.drive.ui.formatTime
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.theme.YujianTheme
import com.yujian.drive.ui.vm.RecordUiState
import com.yujian.drive.ui.vm.RecordViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

private enum class PreviewState { OFF, BINDING, ACTIVE, ERROR }

@Composable
fun RecordScreen(
    container: AppContainer,
    onFinished: (String) -> Unit,
    onBack: () -> Unit,
) {
    val vm: RecordViewModel = viewModel(factory = RecordViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val snackbar = remember { SnackbarHostState() }
    val view = LocalView.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showStopDialog by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var previewExpanded by remember { mutableStateOf(true) }
    var previewState by remember { mutableStateOf(PreviewState.OFF) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var permissionTick by remember { mutableStateOf(0) }
    var pendingStart by remember { mutableStateOf(false) }

    val isRecording = state.phase == SessionPhase.RECORDING || state.phase == SessionPhase.FINISHING
    val isDemo = state.isDemo
    val cameraGranted = remember(permissionTick) { granted(context, Manifest.permission.CAMERA) }
    val locationGranted = remember(permissionTick) {
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissionTick++ }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Preview belongs to "prepare" by default and is collapsed while driving.
    LaunchedEffect(isRecording, isDemo) {
        previewExpanded = !isRecording && !isDemo
    }

    // The UI preview is its own CameraX bind in prepare state. Release it and
    // let CameraPreviewBox publish OFF before handing the camera to the recorder
    // service; otherwise both sessions compete for the same lens.
    LaunchedEffect(pendingStart, previewExpanded, previewState) {
        if (
            pendingStart &&
            !previewExpanded &&
            previewState != PreviewState.BINDING &&
            previewState != PreviewState.ACTIVE
        ) {
            pendingStart = false
            vm.startRealTrip()
        }
    }

    val activity = view.context.findActivity()
    val originalOrientation = rememberSaveable {
        activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    val insetsController = remember {
        activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
    }
    DisposableEffect(Unit) {
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        insetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            // Coming back after the lock itself must not fight the orientation we are applying.
            if (activity?.isChangingConfigurations != true) {
                activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                insetsController?.show(WindowInsetsCompat.Type.systemBars())
                activity?.requestedOrientation = originalOrientation
            }
        }
    }
    LaunchedEffect(state.settings.recordFollowSystemRotation) {
        activity?.requestedOrientation = if (state.settings.recordFollowSystemRotation) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    BackHandler(enabled = isRecording) { showStopDialog = true }
    BackHandler(enabled = !isRecording) { onBack() }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    LaunchedEffect(state.prompt?.id) {
        if (state.prompt != null) {
            delay(7_000)
            vm.clearPrompt()
        }
    }

    LaunchedEffect(state.lastFinishedTripId, state.phase) {
        val id = state.lastFinishedTripId
        if (id != null && state.phase == SessionPhase.IDLE) {
            vm.consumeFinished()
            onFinished(id)
        }
    }

    YujianTheme(darkTheme = true) {
        val darkPalette = LocalYujianPalette.current
        Box(
            Modifier
                .fillMaxSize()
                .background(darkPalette.background),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val landscape = maxWidth > maxHeight
                // Preview is a prepare-state check. The recorder service owns
                // the lens while recording; a second CameraX preview here
                // would stop the service's frames with a 5-second timeout.
                val previewActive = !isDemo && cameraGranted &&
                    previewExpanded && !isRecording

                if (isRecording) {
                    RecordingContent(
                        state = state,
                        landscape = landscape,
                        cameraGranted = cameraGranted,
                        previewActive = previewActive,
                        previewExpanded = previewExpanded,
                        previewState = previewState,
                        previewError = previewError,
                        onPreviewState = { st, err ->
                            previewState = st
                            previewError = err
                        },
                        onPreviewClick = { /* preview is disabled while recording */ },
                        onRequestStop = { showStopDialog = true },
                        onOpenDiagnostics = { showDiagnostics = true },
                    )
                } else {
                    PrepareContent(
                        state = state,
                        landscape = landscape,
                        cameraGranted = cameraGranted,
                        locationGranted = locationGranted,
                        previewExpanded = previewExpanded,
                        previewState = previewState,
                        previewError = previewError,
                        onPreviewState = { st, err ->
                            previewState = st
                            previewError = err
                        },
                        onPreviewClick = { previewExpanded = !previewExpanded },
                        onRequestPermissions = {
                            val permissions = buildList {
                                add(Manifest.permission.CAMERA)
                                add(Manifest.permission.ACCESS_FINE_LOCATION)
                                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }.toTypedArray()
                            permissionLauncher.launch(permissions)
                        },
                        onStart = {
                            permissionTick++
                            if (previewExpanded) {
                                // Let the prepare preview unbind first; the
                                // LaunchedEffect above starts the service once
                                // CameraPreviewBox has reported OFF.
                                previewExpanded = false
                                pendingStart = true
                            } else {
                                vm.startRealTrip()
                            }
                        },
                        onBack = onBack,
                    )
                }
            }

            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
            )

            if (state.phase == SessionPhase.FINISHING) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(darkPalette.background.copy(alpha = 0.72f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CheckCircleIcon()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "正在保存行程与事件卡…",
                            style = MaterialTheme.typography.titleLarge,
                            color = darkPalette.textPrimary,
                        )
                    }
                }
            }
        }
    }

    if (showStopDialog) {
        val isDemo = state.isDemo
        AlertDialog(
            onDismissRequest = { showStopDialog = false },
            title = { Text(if (isDemo) "结束模拟行程？" else "结束并保存这段行程？") },
            text = {
                Text(
                    if (isDemo) "已经产生的行程会被保存，并生成事件卡。"
                    else "停车后再操作。驭见不会替你控制车辆；结束只停止记录，不会删除任何数据。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStopDialog = false
                        vm.stop()
                    },
                ) { Text("结束", color = palette.negative) }
            },
            dismissButton = {
                TextButton(onClick = { showStopDialog = false }) { Text("继续记录") }
            },
        )
    }

    if (showDiagnostics) {
        CaptureDiagnosticsDialog(
            state = state,
            cameraGranted = cameraGranted,
            previewExpanded = previewExpanded,
            previewState = previewState,
            previewError = previewError,
            onRetryCamera = { vm.retryCamera() },
            onSetFollowSystemRotation = { vm.setRecordFollowSystemRotation(it) },
            onSetRawCaptureEnabled = { vm.setRawCaptureEnabled(it) },
            onDismiss = { showDiagnostics = false },
        )
    }
}

@Composable
private fun RecordingContent(
    state: RecordUiState,
    landscape: Boolean,
    cameraGranted: Boolean,
    previewActive: Boolean,
    previewExpanded: Boolean,
    previewState: PreviewState,
    previewError: String?,
    onPreviewState: (PreviewState, String?) -> Unit,
    onPreviewClick: () -> Unit,
    onRequestStop: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val snapshot = state.snapshot
    val speedKnown = snapshot != null && snapshot.elapsedSeconds > 0.0
    val speed = snapshot?.speedMps ?: 0.0
    val scene = snapshot?.scene
    val risk = snapshot?.activeRisk

    Box(Modifier.fillMaxSize()) {
        RoadBackdrop(
            modifier = Modifier.fillMaxSize(),
            night = true,
            accent = palette.accent,
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            palette.background.copy(alpha = 0.58f),
                            palette.background.copy(alpha = 0.35f),
                            palette.background.copy(alpha = 0.94f),
                        ),
                    ),
                ),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .displayCutoutPadding()
                .padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            RecordingTopBar(
                state = state,
                onOpenDiagnostics = onOpenDiagnostics,
            )

            if (landscape) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 8.dp),
                ) {
                    Column(Modifier.weight(0.56f).fillMaxHeight()) {
                        SpeedRow(speedKnown = speedKnown, speed = speed)
                        Spacer(Modifier.height(8.dp))
                        MetaChips(
                            state = state,
                            sceneName = scene?.scene?.labelZh,
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(top = 10.dp),
                        ) {
                            when {
                                risk != null -> ActiveRiskCard(risk)
                                state.prompt != null -> PromptCard(state.prompt)
                                else -> RecordingIdleHint(isDemo = state.isDemo)
                            }
                        }
                        if (!state.isDemo) {
                            RouteCard(
                                route = snapshot?.route.orEmpty(),
                                events = snapshot?.events.orEmpty(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(78.dp)
                                    .padding(bottom = 6.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(0.44f).fillMaxHeight()) {
                        BoxWithConstraints(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            val panelHeight = if (previewExpanded) maxHeight * 0.58f else null
                            Column(Modifier.fillMaxSize()) {
                                PreviewPanel(
                                    modifier = if (panelHeight != null) {
                                        Modifier
                                            .fillMaxWidth()
                                            .height(panelHeight)
                                    } else {
                                        Modifier.fillMaxWidth()
                                    },
                                    cameraGranted = cameraGranted,
                                    active = previewActive,
                                    expanded = previewExpanded,
                                    previewState = previewState,
                                    previewError = previewError,
                                    onPreviewState = onPreviewState,
                                    onToggle = onPreviewClick,
                                    previewToggleEnabled = false,
                                )
                                Spacer(Modifier.height(8.dp))
                                StatusSummary(
                                    status = state.captureStatus,
                                    previewExpanded = previewExpanded,
                                    previewState = previewState,
                                    cameraGranted = cameraGranted,
                                    onClick = onOpenDiagnostics,
                                )
                            }
                        }
                    }
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SpeedRow(speedKnown = speedKnown, speed = speed)
                    Spacer(Modifier.height(8.dp))
                    MetaChips(
                        state = state,
                        sceneName = scene?.scene?.labelZh,
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth()) {
                        when {
                            risk != null -> ActiveRiskCard(risk)
                            state.prompt != null -> PromptCard(state.prompt)
                            else -> RecordingIdleHint(isDemo = state.isDemo)
                        }
                    }
                    if (!state.isDemo) {
                        Spacer(Modifier.height(10.dp))
                        PreviewPanel(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (previewExpanded) 220.dp else 44.dp),
                            cameraGranted = cameraGranted,
                            active = previewActive,
                            expanded = previewExpanded,
                            previewState = previewState,
                            previewError = previewError,
                            onPreviewState = onPreviewState,
                            onToggle = onPreviewClick,
                            previewToggleEnabled = false,
                        )
                        Spacer(Modifier.height(8.dp))
                        StatusSummary(
                            status = state.captureStatus,
                            previewExpanded = previewExpanded,
                            previewState = previewState,
                            cameraGranted = cameraGranted,
                            onClick = onOpenDiagnostics,
                        )
                        Spacer(Modifier.height(8.dp))
                        RouteCard(
                            route = snapshot?.route.orEmpty(),
                            events = snapshot?.events.orEmpty(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(96.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            HoldToStopButton(
                enabled = state.phase == SessionPhase.RECORDING,
                isDemo = state.isDemo,
                onStop = onRequestStop,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (state.isDemo) "行车中请勿操作屏幕 · 语音与震动会自己出现"
                else "请停车后再操作屏幕或结束记录",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun RecordingTopBar(
    state: RecordUiState,
    onOpenDiagnostics: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val snapshot = state.snapshot
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RecordingPulse()
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (state.isDemo) "模拟回放" else "正在记录",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = formatElapsed(snapshot?.elapsedSeconds ?: 0.0),
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary,
        )
        if (state.settings.baiduEnabled && state.captureStatus.gpsAvailable && !state.isDemo) {
            Spacer(Modifier.width(8.dp))
            Pill(
                text = "定位",
                color = palette.textSecondary,
                background = palette.surface.copy(alpha = 0.55f),
            )
        }
        Spacer(Modifier.weight(1f))
        if (state.isDemo) {
            Pill(
                text = "6× 回放",
                color = palette.accent,
                background = palette.accentSoft,
            )
        } else {
            val mode = when {
                state.phase == SessionPhase.FINISHING -> "正在保存"
                state.captureStatus.videoActive -> "分析中 · 录像中"
                else -> "分析中"
            }
            Pill(
                text = mode,
                color = palette.textSecondary,
                background = palette.surface.copy(alpha = 0.55f),
                icon = Icons.Rounded.CameraAlt,
            )
            Spacer(Modifier.width(8.dp))
            CameraStatusBadge(
                resolution = state.captureStatus.camera,
                onClick = onOpenDiagnostics,
            )
        }
    }
}

@Composable
private fun SpeedRow(speedKnown: Boolean, speed: Double) {
    val palette = LocalYujianPalette.current
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            text = if (speedKnown) formatSpeedKph(speed) else "—",
            style = MaterialTheme.typography.displayLarge.copy(
                fontSize = MaterialTheme.typography.displayLarge.fontSize * 1.6f,
            ),
            color = palette.textPrimary,
        )
        Text(
            text = "km/h",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textSecondary,
            modifier = Modifier.padding(start = 8.dp, bottom = 10.dp),
        )
    }
}

@Composable
private fun MetaChips(state: RecordUiState, sceneName: String?) {
    val palette = LocalYujianPalette.current
    val snapshot = state.snapshot
    val scene = snapshot?.scene
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sceneName != null && scene != null) {
            SceneChip(scene.scene)
        }
        Pill(
            text = formatDistanceMeters(snapshot?.distanceMeters ?: 0.0),
            color = palette.textSecondary,
            background = palette.surface.copy(alpha = 0.55f),
            icon = Icons.Rounded.Route,
        )
        Pill(
            text = "${snapshot?.events?.size ?: 0} 个事件",
            color = if ((snapshot?.events?.size ?: 0) > 0) palette.accent else palette.textSecondary,
            background = palette.surface.copy(alpha = 0.55f),
            icon = Icons.Rounded.GraphicEq,
        )
    }
}

@Composable
private fun RecordingIdleHint(isDemo: Boolean) {
    val palette = LocalYujianPalette.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            Icons.Rounded.VolumeOff,
            contentDescription = null,
            tint = palette.textTertiary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (isDemo) "现在不需要提醒" else "正在记录本次行程",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = if (isDemo) "正在观察车距与场景 · 默认安静"
            else "设备测距待标定 · 当前不判定跟车距离",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
    }
}

@Composable
private fun RouteCard(
    route: List<com.yujian.core.domain.model.RoutePoint>,
    events: List<com.yujian.core.domain.model.DrivingEvent>,
    modifier: Modifier = Modifier,
) {
    val palette = LocalYujianPalette.current
    Box(
        modifier
            .clip(RoundedCornerShape(18.dp)),
    ) {
        RouteCanvas(
            route = route,
            events = events,
            modifier = Modifier.fillMaxSize(),
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Timer, null, tint = palette.textSecondary, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                text = "轨迹 · 本次行程",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
        }
    }
}

@Composable
private fun PrepareContent(
    state: RecordUiState,
    landscape: Boolean,
    cameraGranted: Boolean,
    locationGranted: Boolean,
    previewExpanded: Boolean,
    previewState: PreviewState,
    previewError: String?,
    onPreviewState: (PreviewState, String?) -> Unit,
    onPreviewClick: () -> Unit,
    onRequestPermissions: () -> Unit,
    onStart: () -> Unit,
    onBack: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val canStart = cameraGranted || locationGranted
    Box(Modifier.fillMaxSize()) {
        RoadBackdrop(
            modifier = Modifier.fillMaxSize(),
            night = true,
            accent = palette.accent,
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(palette.background.copy(alpha = 0.55f)),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .displayCutoutPadding()
                .padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onBack)
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.ArrowBack,
                        contentDescription = null,
                        tint = palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "返回",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textSecondary,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "准备记录",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.weight(1f))
                Pill(
                    text = "仅预览",
                    color = palette.textSecondary,
                    background = palette.surface.copy(alpha = 0.6f),
                    icon = Icons.Rounded.CameraAlt,
                )
            }

            if (landscape) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 8.dp),
                ) {
                    PreviewPanel(
                        modifier = if (previewExpanded) {
                            Modifier.weight(0.6f).fillMaxHeight()
                        } else {
                            Modifier.weight(0.6f)
                        },
                        cameraGranted = cameraGranted,
                        active = cameraGranted && previewExpanded,
                        expanded = previewExpanded,
                        previewState = previewState,
                        previewError = previewError,
                        onPreviewState = onPreviewState,
                        onToggle = onPreviewClick,
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(0.4f).fillMaxHeight()) {
                        Text(
                            text = "先确认取景和方向",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "手机固定在后摄能看路的位置。准备时用预览确认取景与方向；开始后画面分析继续，预览会自动收起。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                        Spacer(Modifier.height(14.dp))
                        PermissionRow("相机", cameraGranted)
                        Spacer(Modifier.height(6.dp))
                        PermissionRow("定位", locationGranted)
                        if (!cameraGranted || !locationGranted) {
                            TextButton(onClick = onRequestPermissions) {
                                Text("授予权限", color = palette.accent)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        RecordPrimaryButton(
                            text = "开始记录",
                            enabled = canStart,
                            onClick = onStart,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "至少需要相机或定位之一；只有定位时不会分析画面。",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                }
            } else {
                PreviewPanel(
                    modifier = if (previewExpanded) {
                        Modifier
                            .fillMaxWidth()
                            .height(230.dp)
                    } else {
                        Modifier.fillMaxWidth()
                    },
                    cameraGranted = cameraGranted,
                    active = cameraGranted && previewExpanded,
                    expanded = previewExpanded,
                    previewState = previewState,
                    previewError = previewError,
                    onPreviewState = onPreviewState,
                    onToggle = onPreviewClick,
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 10.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = "先确认取景和方向",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                            text = "手机固定在后摄能看路的位置。准备时用预览确认取景与方向；开始后画面分析继续，预览会自动收起。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.height(12.dp))
                    PermissionRow("相机", cameraGranted)
                    Spacer(Modifier.height(6.dp))
                    PermissionRow("定位", locationGranted)
                    if (!cameraGranted || !locationGranted) {
                        TextButton(onClick = onRequestPermissions) {
                            Text("授予权限", color = palette.accent)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    RecordPrimaryButton(
                        text = "开始记录",
                        enabled = canStart,
                        onClick = onStart,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "至少需要相机或定位之一；只有定位时不会分析画面。",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean) {
    val palette = LocalYujianPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = null,
            tint = if (granted) palette.positive else palette.warning,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "$label：${if (granted) "已授权" else "未授权"}",
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun RecordPrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = LocalYujianPalette.current
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = palette.accent,
            contentColor = palette.background,
            disabledContainerColor = palette.surface.copy(alpha = 0.6f),
            disabledContentColor = palette.textTertiary,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun PreviewPanel(
    modifier: Modifier,
    cameraGranted: Boolean,
    active: Boolean,
    expanded: Boolean,
    previewState: PreviewState,
    previewError: String?,
    onPreviewState: (PreviewState, String?) -> Unit,
    onToggle: () -> Unit,
    previewToggleEnabled: Boolean = true,
) {
    val palette = LocalYujianPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(palette.surface.copy(alpha = 0.72f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = previewToggleEnabled, onClick = onToggle)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.CameraAlt,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "取景预览",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = when {
                    !previewToggleEnabled -> "记录中"
                    expanded -> "收起"
                    else -> "展开"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (previewToggleEnabled) palette.accent else palette.textTertiary,
            )
            if (previewToggleEnabled) {
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (expanded) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    !cameraGranted -> PreviewMessage("未授予相机权限")
                    !active -> PreviewMessage("预览已关闭")
                    previewState == PreviewState.ERROR -> PreviewMessage(
                        previewError ?: "预览不可用",
                    )
                    else -> {
                        CameraPreviewBox(
                            active = true,
                            modifier = Modifier.fillMaxSize(),
                            onState = onPreviewState,
                        )
                        if (previewState != PreviewState.ACTIVE) {
                            PreviewMessage("正在准备相机…")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = Color.LightGray,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(8.dp),
    )
}

@Composable
private fun CameraPreviewBox(
    active: Boolean,
    modifier: Modifier = Modifier,
    onState: (PreviewState, String?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    val currentOnState by rememberUpdatedState(onState)

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
            }.also { previewView = it }
        },
    )

    DisposableEffect(active, previewView, lifecycleOwner) {
        val view = previewView
        if (!active || view == null) {
            currentOnState(PreviewState.OFF, null)
            onDispose { }
        } else {
            var disposed = false
            currentOnState(PreviewState.BINDING, null)
            var boundProvider: ProcessCameraProvider? = null
            var boundPreview: Preview? = null
            val future = ProcessCameraProvider.getInstance(context)
            val listener = Runnable {
                if (disposed) return@Runnable
                runCatching {
                    val provider = future.get()
                    val preview = Preview.Builder().build().apply {
                        setSurfaceProvider(view.surfaceProvider)
                    }
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                    )
                    boundProvider = provider
                    boundPreview = preview
                    currentOnState(PreviewState.ACTIVE, null)
                }.onFailure { error ->
                    currentOnState(
                        PreviewState.ERROR,
                        "预览不可用：${error.message ?: error.javaClass.simpleName}",
                    )
                }
            }
            future.addListener(listener, ContextCompat.getMainExecutor(context))
            onDispose {
                disposed = true
                runCatching {
                    val provider = boundProvider
                    val preview = boundPreview
                    if (provider != null && preview != null) provider.unbind(preview)
                }
                currentOnState(PreviewState.OFF, null)
            }
        }
    }
}

@Composable
private fun CameraStatusBadge(
    resolution: CameraResolution,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val color = when (resolution.availability) {
        CameraAvailability.NORMAL -> palette.positive
        CameraAvailability.DEGRADED -> palette.warning
        CameraAvailability.UNAVAILABLE -> palette.negative
    }
    val background = when (resolution.availability) {
        CameraAvailability.NORMAL -> palette.positiveSoft
        CameraAvailability.DEGRADED -> palette.warning.copy(alpha = 0.16f)
        CameraAvailability.UNAVAILABLE -> palette.negativeSoft
    }
    val description = "相机状态 ${resolution.availability.labelZh}" +
        (resolution.reason?.let { "：$it" } ?: "") + "，点击查看采集诊断"
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(background)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                role = Role.Button
            }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (resolution.availability == CameraAvailability.NORMAL) {
                Icons.Rounded.CheckCircle
            } else {
                Icons.Rounded.Warning
            },
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = "相机 ${resolution.availability.labelZh}",
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun StatusSummary(
    status: CaptureStatus,
    previewExpanded: Boolean,
    previewState: PreviewState,
    cameraGranted: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val description = buildString {
        append("采集摘要。相机${status.camera.availability.labelZh}")
        status.camera.reason?.let { append("，").append(it) }
        status.analysisFps?.let { append("。分析 ").append(String.format(Locale.US, "%.1f", it)).append(" 帧每秒") }
        status.imuHz?.let { append("。IMU ").append(String.format(Locale.US, "%.0f", it)).append(" 赫兹") }
        append("。").append(if (status.gpsAvailable) "定位可用" else "定位不可用")
        append("。点击查看完整诊断")
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surface.copy(alpha = 0.55f))
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                role = Role.Button
            }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "采集",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "诊断 ›",
                style = MaterialTheme.typography.labelSmall,
                color = palette.accent,
            )
        }
        Text(
            text = "相机 ${status.camera.availability.labelZh}" +
                (status.camera.reason?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.labelSmall,
            color = palette.textPrimary,
            maxLines = 2,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = status.analysisFps?.let { "分析 ${String.format(Locale.US, "%.1f", it)} fps" } ?: "分析 —",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
            Text(
                text = status.imuHz?.let { "IMU ${String.format(Locale.US, "%.0f", it)} Hz" } ?: "IMU —",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
            Text(
                text = when {
                    status.gpsAvailable -> status.gpsAgeMs?.let {
                        "GPS ${String.format(Locale.US, "%.0f", it / 1000.0)}s"
                    } ?: "GPS 有"
                    else -> "GPS 无"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (status.gpsAvailable) palette.textSecondary else palette.warning,
            )
        }
        Text(
            text = status.detectorModelVersion ?: "检测模型未提供",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
            maxLines = 1,
        )
    }
}

@Composable
private fun CaptureDiagnosticsDialog(
    state: RecordUiState,
    cameraGranted: Boolean,
    previewExpanded: Boolean,
    previewState: PreviewState,
    previewError: String?,
    onRetryCamera: () -> Unit,
    onSetFollowSystemRotation: (Boolean) -> Unit,
    onSetRawCaptureEnabled: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val status = state.captureStatus
    val previewText = when {
        !cameraGranted -> "未授予相机权限"
        previewState == PreviewState.ERROR -> "不可用：${previewError ?: "未知错误"}"
        previewState == PreviewState.ACTIVE -> "运行中"
        previewState == PreviewState.BINDING -> "准备中"
        previewExpanded -> "准备中"
        else -> "已收起"
    }
    val modeText = when {
        state.phase == SessionPhase.FINISHING -> "正在保存"
        state.isDemo -> "模拟回放"
        state.phase == SessionPhase.RECORDING -> "分析中" + if (status.videoActive) " · 录像中" else ""
        else -> "仅预览"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("采集诊断") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DiagnosticRow("采集模式", modeText)
                DiagnosticRow(
                    "相机状态",
                    status.camera.availability.labelZh +
                        (status.camera.reason?.let { "：$it" } ?: ""),
                )
                status.cameraUnavailableSinceWallMillis?.let { since ->
                    DiagnosticRow("不可用起始", formatTime(since))
                }
                DiagnosticRow(
                    "分析帧率",
                    status.analysisFps?.let { String.format(Locale.US, "%.1f fps", it) } ?: "—",
                )
                DiagnosticRow(
                    "末帧",
                    status.lastFrameAgeMs?.let { String.format(Locale.US, "%.1f 秒前", it / 1000.0) } ?: "—",
                )
                DiagnosticRow(
                    "相机中断",
                    if (status.cameraGapCount == 0) {
                        "无"
                    } else {
                        "${status.cameraGapCount} 次" + (status.lastCameraGapMs?.let {
                            String.format(Locale.US, "（最近 %.1f 秒）", it / 1000.0)
                        } ?: "")
                    },
                )
                DiagnosticRow(
                    "推理延迟",
                    status.inferenceLatencyMs?.let { String.format(Locale.US, "%.0f ms", it) } ?: "—",
                )
                DiagnosticRow(
                    "IMU 实测",
                    status.imuHz?.let { String.format(Locale.US, "%.1f Hz", it) } ?: "—",
                )
                DiagnosticRow(
                    "IMU 中断",
                    if (status.imuGapCount == 0) {
                        "无"
                    } else {
                        "${status.imuGapCount} 次" + (status.lastImuGapMs?.let {
                            String.format(Locale.US, "（最近 %.1f 秒）", it / 1000.0)
                        } ?: "")
                    },
                )
                DiagnosticRow(
                    "GPS",
                    when {
                        status.gpsAvailable -> status.gpsAgeMs?.let {
                            String.format(Locale.US, "可用（%.1f 秒前）", it / 1000.0)
                        } ?: "可用"
                        else -> "不可用：" + (status.gpsReason ?: "未知")
                    },
                )
                DiagnosticRow("检测模型", status.detectorModelVersion ?: "未提供")
                DiagnosticRow(
                    "慢快审计",
                    when (status.auditorState) {
                        com.yujian.core.domain.model.VisionModelState.READY -> buildString {
                            append(status.auditorModelVersion ?: "dfine-nano")
                            status.auditorLatencyMs?.let {
                                append(String.format(Locale.US, "（%.0f ms，异步 1 Hz）", it))
                            }
                        }
                        com.yujian.core.domain.model.VisionModelState.PREPARING -> "后台懒加载中"
                        com.yujian.core.domain.model.VisionModelState.UNAVAILABLE -> "未就绪（仅快路检测）"
                        else -> "待快路就绪后懒加载"
                    },
                )
                DiagnosticRow("车道模型", status.laneModelVersion ?: "未提供")
                DiagnosticRow(
                    "IMU 模型",
                    when {
                        status.imuModelAvailable -> "${status.imuModelVersion ?: "已加载"}（阈值法并行，低置信度回退）"
                        status.imuModelError != null -> status.imuModelError
                        else -> "未加载"
                    },
                )
                DiagnosticRow(
                    "原始采样",
                    when {
                        status.rawCaptureActive -> "已保存：${status.rawCapturePath?.substringAfterLast('/') ?: "capture"}"
                        state.settings.rawCaptureEnabled -> "已开启，下次行程生效"
                        else -> "关闭"
                    },
                )
                DiagnosticRow("视觉回退", status.fallbackReason ?: "无")
                DiagnosticRow("预览", previewText)
                DiagnosticRow(
                    "录像",
                    when {
                        status.videoActive -> "录制中"
                        status.videoReason != null -> status.videoReason
                        else -> "未开启"
                    },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "记录页跟随系统旋转",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "关闭时默认锁定横屏（可翻转 180°）",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                    Switch(
                        checked = state.settings.recordFollowSystemRotation,
                        onCheckedChange = onSetFollowSystemRotation,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "保存原始采样（训练用）",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = "仅本机、不上传；下次行程生效",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                    Switch(
                        checked = state.settings.rawCaptureEnabled,
                        onCheckedChange = onSetRawCaptureEnabled,
                    )
                }
                if (status.camera.availability != CameraAvailability.NORMAL && !state.isDemo) {
                    TextButton(onClick = onRetryCamera, enabled = state.phase == SessionPhase.RECORDING) {
                        Text("重试相机", color = palette.accent)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    val palette = LocalYujianPalette.current
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textPrimary,
        )
    }
}

@Composable
private fun ActiveRiskCard(risk: ActiveRisk) {
    val palette = LocalYujianPalette.current
    val color = when (risk.type) {
        EventType.TAILGATING -> palette.accent
        EventType.LANE_DEPARTURE -> palette.positive
        else -> palette.negative
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = risk.type.labelZh,
                style = MaterialTheme.typography.labelMedium,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "持续 ${risk.durationSeconds.toInt()} 秒",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = when (risk.type) {
                EventType.TAILGATING ->
                    "当前车距约 ${formatRate(risk.currentValue)} 秒 · 风险仍在"
                EventType.LANE_DEPARTURE ->
                    "偏离车道中心，注意回正"
                else -> "保持注意力，先处理前面的路"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textPrimary,
        )
    }
}

@Composable
private fun PromptCard(prompt: PromptRecord) {
    val palette = LocalYujianPalette.current
    val isVoice = prompt.channel == PromptChannel.VOICE
    val color = if (prompt.level == TimingLevel.L4) palette.negative else palette.accent
    val icon = if (isVoice) Icons.Rounded.VolumeUp else Icons.Rounded.Vibration
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(palette.surfaceElevated.copy(alpha = 0.96f))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = if (isVoice) "驭见说" else "轻震提醒",
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = prompt.message ?: "松一点油，留两秒。",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )
            Text(
                text = prompt.level.labelZh,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
        }
        Icon(Icons.Rounded.Close, null, tint = palette.textTertiary, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun HoldToStopButton(
    enabled: Boolean,
    isDemo: Boolean,
    onStop: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    var pressed by remember { mutableStateOf(false) }
    val progress by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(900),
        label = "hold-stop",
    )
    val background by animateColorAsState(
        targetValue = if (pressed) palette.negative.copy(alpha = 0.32f) else palette.negative.copy(alpha = 0.13f),
        label = "hold-stop-bg",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(62.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(background)
            .semantics {
                contentDescription = if (isDemo) {
                    "按住结束模拟行程。也可用无障碍双击结束"
                } else {
                    "按住结束并保存行程。也可用无障碍双击结束"
                }
                role = Role.Button
                onClick(label = "结束行程") {
                    onStop()
                    true
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    pressed = true
                    val up = withTimeoutOrNull(900L) { waitForUpOrCancellation() }
                    pressed = false
                    if (up == null) {
                        onStop()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress)
                .height(62.dp)
                .background(palette.negative.copy(alpha = 0.28f)),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.StopCircle, null, tint = palette.negative, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (pressed) {
                    "继续按住…"
                } else if (isDemo) {
                    "按住结束模拟"
                } else {
                    "按住结束并保存"
                },
                style = MaterialTheme.typography.titleMedium,
                color = palette.negative,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun CheckCircleIcon() {
    val palette = LocalYujianPalette.current
    Icon(
        Icons.Rounded.CheckCircle,
        contentDescription = null,
        tint = palette.positive,
        modifier = Modifier.size(44.dp),
    )
}

private fun granted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
