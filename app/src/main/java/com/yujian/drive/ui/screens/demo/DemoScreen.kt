package com.yujian.drive.ui.screens.demo

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.PrimaryActionButton
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.DemoViewModel
import kotlinx.coroutines.launch

private data class DemoScenario(
    val id: String,
    val title: String,
    val subtitle: String,
    val description: String,
    val meta: String,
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
    val palette = LocalYujianPalette.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val scenarios = listOf(
        DemoScenario(
            id = "ramp",
            title = "晚高峰 · 匝道并线",
            subtitle = "最完整的一段",
            description = "城市道路 → 匝道并线 → 高速重刹 → 拥堵。展示跟车过近、急刹、语音提醒与三张事件卡。",
            meta = "4 分 14 秒原始行程 · 6× 回放约 43 秒",
            icon = Icons.Rounded.DirectionsCar,
            color = palette.accent,
        ),
        DemoScenario(
            id = "highway",
            title = "周末 · 长途高速",
            subtitle = "看长距离场景",
            description = "高速巡航、一次前车急刹、拥堵下匝道。适合观察场景 HMM 与车距恢复。",
            meta = "约 7 分钟原始行程 · 6× 回放约 70 秒",
            icon = Icons.Rounded.WbSunny,
            color = Color(0xFF7EB8FF),
        ),
        DemoScenario(
            id = "night",
            title = "雨夜 · 被远光晃到",
            subtitle = "安静与降级",
            description = "夜间、湿滑路面、车道轻微偏移。展示低置信度事件只记录、不打扰。",
            meta = "约 4 分钟原始行程 · 6× 回放约 40 秒",
            icon = Icons.Rounded.Nightlight,
            color = palette.positive,
        ),
    )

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
                    Column(Modifier.padding(start = 4.dp)) {
                        Text(
                            "模拟一次行程",
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.textPrimary,
                        )
                        Text(
                            "不需要真车 · 同一套分析内核",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "选一段路，看看驭见\n什么时候开口，什么时候闭嘴。",
                    style = MaterialTheme.typography.displaySmall,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "6× 加速回放，真实结构的 IMU、GPS、后摄观测。事件会在你眼前发生，行程结束后自动生成事件卡与周报。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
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
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    scenario.title,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = palette.textPrimary,
                                )
                                Spacer(Modifier.width(6.dp))
                                Pill(
                                    text = scenario.subtitle,
                                    color = scenario.color,
                                    background = scenario.color.copy(alpha = 0.12f),
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                scenario.meta,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textTertiary,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        scenario.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.height(14.dp))
                    PrimaryActionButton(
                        text = "开始回放",
                        icon = Icons.Rounded.PlayCircle,
                        onClick = {
                            if (vm.start(scenario.id)) {
                                onStarted()
                            } else {
                                scope.launch { snackbar.showSnackbar("已经有一段行程在记录中。") }
                            }
                        },
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.surface.copy(alpha = 0.7f))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.CloudOff, null, tint = palette.positive, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(9.dp))
                    Text(
                        "模拟数据在本机生成，不上传。结束后会以「示例」标记保存，可在设置里一键清除。",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                    )
                }
            }
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        )
    }
}
