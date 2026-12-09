package com.yujian.drive.ui.screens.record

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.domain.model.ActiveRisk
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.PromptChannel
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.TimingLevel
import com.yujian.drive.BuildConfig
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.BrandMark
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.RecordingPulse
import com.yujian.drive.ui.components.RoadBackdrop
import com.yujian.drive.ui.components.RouteCanvas
import com.yujian.drive.ui.components.SceneChip
import com.yujian.drive.ui.formatDistanceMeters
import com.yujian.drive.ui.formatElapsed
import com.yujian.drive.ui.formatRate
import com.yujian.drive.ui.formatSpeedKph
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.theme.YujianTheme
import com.yujian.drive.ui.vm.RecordUiState
import com.yujian.drive.ui.vm.RecordViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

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

    var showStopDialog by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val activity = view.context.findActivity()
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    BackHandler(enabled = state.phase == SessionPhase.RECORDING) {
        showStopDialog = true
    }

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
        Box(Modifier.fillMaxSize().background(darkPalette.background)) {
            when {
                state.phase == SessionPhase.RECORDING || state.phase == SessionPhase.FINISHING -> {
                    RecordingContent(
                        state = state,
                        onRequestStop = { showStopDialog = true },
                    )
                }
                else -> {
                    IdleRecordState(onBack = onBack)
                }
            }

            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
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
}

@Composable
private fun RecordingContent(
    state: RecordUiState,
    onRequestStop: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val snapshot = state.snapshot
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
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                if (state.isDemo) {
                    Spacer(Modifier.width(8.dp))
                    Pill(
                        text = "6× 回放",
                        color = palette.accent,
                        background = palette.accentSoft,
                    )
                }
                Spacer(Modifier.weight(1f))
                Pill(
                    text = if (!state.isDemo && state.settings.baiduEnabled &&
                        BuildConfig.BAIDU_AK.isNotBlank()
                    ) {
                        "端侧 + 百度定位"
                    } else {
                        "端侧分析"
                    },
                    color = palette.positive,
                    background = palette.positiveSoft,
                    icon = Icons.Rounded.CameraAlt,
                )
            }

            Spacer(Modifier.weight(0.3f))

            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = formatSpeedKph(speed),
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = MaterialTheme.typography.displayLarge.fontSize * 1.7f,
                    ),
                    color = palette.textPrimary,
                )
                Text(
                    text = "km/h",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(start = 8.dp, bottom = 12.dp),
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (scene != null) SceneChip(scene.scene)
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

            AnimatedVisibility(
                visible = risk != null,
                enter = fadeIn() + slideInVertically { it / 3 },
                exit = fadeOut(),
                modifier = Modifier.padding(top = 14.dp),
            ) {
                risk?.let { ActiveRiskCard(it) }
            }

            AnimatedVisibility(
                visible = state.prompt != null,
                enter = fadeIn() + slideInVertically { -it / 4 },
                exit = fadeOut() + slideOutVertically { -it / 4 },
                modifier = Modifier.padding(top = 14.dp),
            ) {
                state.prompt?.let { PromptCard(it) }
            }

            if (risk == null && state.prompt == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Rounded.VolumeOff,
                            contentDescription = null,
                            tint = palette.textTertiary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (state.isDemo) "现在不需要提醒" else "正在记录本次行程",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textSecondary,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = if (state.isDemo) "正在观察车距与场景 · 默认安静"
                            else "设备测距待标定 · 当前不判定跟车距离",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                        )
                    }
                }
            } else {
                Spacer(Modifier.weight(0.45f))
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(118.dp)
                    .clip(RoundedCornerShape(20.dp)),
            ) {
                RouteCanvas(
                    route = snapshot?.route.orEmpty(),
                    events = snapshot?.events.orEmpty(),
                    modifier = Modifier.fillMaxSize(),
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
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

            Spacer(Modifier.height(14.dp))
            HoldToStopButton(
                enabled = state.phase == SessionPhase.RECORDING,
                isDemo = state.isDemo,
                onStop = onRequestStop,
            )
            Spacer(Modifier.height(8.dp))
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
private fun IdleRecordState(onBack: () -> Unit) {
    val palette = LocalYujianPalette.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(28.dp)) {
            BrandMark(Modifier.size(48.dp))
            Spacer(Modifier.height(18.dp))
            Text(
                "没有正在记录的行程",
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "从首页选择一段真实行程，或先跑一段模拟回放。",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(22.dp))
            TextButton(onClick = onBack) {
                Text("返回首页", color = palette.accent)
            }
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

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
