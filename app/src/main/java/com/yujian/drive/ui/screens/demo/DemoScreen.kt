package com.yujian.drive.ui.screens.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.GhostActionButton
import com.yujian.drive.ui.components.NonCountingBadge
import com.yujian.drive.ui.components.NoticeBanner
import com.yujian.drive.ui.components.PrimaryActionButton
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.DemoViewModel
import kotlinx.coroutines.launch

private data class DemoScenario(
    val id: String,
    val title: String,
    val icon: ImageVector,
    val color: Color,
)

@Composable
fun DemoScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onStarted: () -> Unit,
) {
    val vm: DemoViewModel = viewModel(factory = DemoViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showClearDialog by remember { mutableStateOf(false) }

    val scenarios = listOf(
        DemoScenario(
            id = "ramp",
            title = "通勤匝道",
            icon = Icons.Rounded.DirectionsCar,
            color = palette.accent,
        ),
        DemoScenario(
            id = "highway",
            title = "周末高速",
            icon = Icons.Rounded.WbSunny,
            color = Color(0xFF7EB8FF),
        ),
        DemoScenario(
            id = "night",
            title = "雨夜",
            icon = Icons.Rounded.Nightlight,
            color = palette.positive,
        ),
    )

    fun launchScenario(scenarioId: String) {
        if (vm.start(scenarioId)) {
            onStarted()
        } else {
            val runnerMessage = vm.failureMessage()
            vm.consumeRunnerMessage()
            val fallback = when {
                container.sessionStore.phase.value != SessionPhase.IDLE ->
                    "当前有行程正在记录，请结束后再开始模拟驾驶。"
                state.ownerId.isBlank() -> "请先在「我的」创建驾驶员档案。"
                else -> "无法启动模拟驾驶，请稍后重试。"
            }
            scope.launch { snackbar.showSnackbar(runnerMessage ?: fallback) }
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().statusBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Rounded.ArrowBack, "返回", tint = palette.textPrimary)
                    }
                    Text(
                        text = "模拟驾驶",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.textPrimary,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .semantics { heading() },
                    )
                }
                Spacer(Modifier.height(12.dp))
                NonCountingBadge("预览，不计入统计")
            }

            if (!state.isLoadingSampleCount && state.ownerId.isBlank()) {
                item {
                    NoticeBanner(
                        text = "请先创建驾驶员档案",
                        icon = Icons.Rounded.CloudOff,
                    )
                }
            }
            if (state.phase != SessionPhase.IDLE) {
                item {
                    NoticeBanner(
                        text = "正在记录中",
                        icon = Icons.Rounded.PlayCircle,
                    )
                }
            }

            if (state.lastScenarioId != null) {
                val lastName = scenarios.firstOrNull { it.id == state.lastScenarioId }?.title ?: "上一段"
                item {
                    YujianCard(contentPadding = PaddingValues(16.dp)) {
                        Text(
                            text = "上次播放 · $lastName",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(10.dp))
                        GhostActionButton(
                            text = if (state.canStart) "重放上一段" else "记录中，暂不可重放",
                            icon = Icons.Rounded.Replay,
                            enabled = state.canStart,
                            onClick = { state.lastScenarioId?.let { launchScenario(it) } },
                        )
                    }
                }
            }

            item {
                YujianCard(contentPadding = PaddingValues(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (state.isLoadingSampleCount) "模拟样例" else "模拟样例 ${state.sampleCount} 段",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(10.dp))
                        TextButton(
                            enabled = state.ownerId.isNotBlank() && !state.clearingSamples && state.phase == SessionPhase.IDLE,
                            onClick = { showClearDialog = true },
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("清除样例")
                        }
                    }
                }
            }

            item {
                Text(
                    text = "选择场景",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
            }

            items(scenarios, key = { it.id }) { scenario ->
                YujianCard(contentPadding = PaddingValues(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(scenario.color.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(scenario.icon, null, tint = scenario.color, modifier = Modifier.size(21.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(
                            scenario.title,
                            style = MaterialTheme.typography.titleLarge,
                            color = palette.textPrimary,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { heading() },
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    PrimaryActionButton(
                        text = when {
                            state.phase != SessionPhase.IDLE -> "记录中，暂不可启动"
                            state.ownerId.isBlank() -> "请先创建驾驶员档案"
                            else -> "开始回放"
                        },
                        icon = Icons.Rounded.PlayCircle,
                        enabled = state.canStart,
                        onClick = { launchScenario(scenario.id) },
                    )
                }
            }

        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清除模拟样例？") },
            text = {
                Text("删除当前驾驶员的 ${state.sampleCount} 段模拟数据？")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        vm.clearSamples()
                    },
                ) { Text("清除", color = palette.negative, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            },
        )
    }
}
