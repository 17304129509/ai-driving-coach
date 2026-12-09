package com.yujian.drive.ui.screens.home

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TrendingDown
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.data.repository.TripSummary
import com.yujian.core.domain.model.FocusHabit
import com.yujian.core.domain.model.HabitProfile
import com.yujian.core.domain.model.ReportMetric
import com.yujian.core.domain.model.TripSource
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.BrandMark
import com.yujian.drive.ui.components.GhostActionButton
import com.yujian.drive.ui.components.NoticeBanner
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.PrimaryActionButton
import com.yujian.drive.ui.components.ProgressRing
import com.yujian.drive.ui.components.RoadBackdrop
import com.yujian.drive.ui.components.SectionTitle
import com.yujian.drive.ui.components.StatBlock
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.formatDateWithWeekday
import com.yujian.drive.ui.formatDistanceMeters
import com.yujian.drive.ui.formatDurationCompact
import com.yujian.drive.ui.formatRate
import com.yujian.drive.ui.formatSignedPercent
import com.yujian.drive.ui.formatTime
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.timeOfDayGreeting
import com.yujian.drive.ui.vm.HomeUiState
import com.yujian.drive.ui.vm.HomeViewModel
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    container: AppContainer,
    onOpenSettings: () -> Unit,
    onOpenRecord: () -> Unit,
    onOpenTrip: (String) -> Unit,
    onOpenDemo: () -> Unit,
    onOpenReport: () -> Unit,
) {
    val vm: HomeViewModel = viewModel(factory = HomeViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var permissionTick by remember { mutableIntStateOf(0) }

    val hasLocation = remember(permissionTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }
    val hasCamera = remember(permissionTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }
    val replayPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importRoadReplay { context.contentResolver.openInputStream(it) } }
    }
    LaunchedEffect(state.importedTripId) {
        state.importedTripId?.let {
            vm.consumeImportedTrip()
            onOpenTrip(it)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        permissionTick++
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.CAMERA] == true
        if (granted && vm.startRealTrip()) {
            onOpenRecord()
        } else {
            scope.launch { snackbar.showSnackbar("需要定位或相机权限才能记录行程。") }
        }
    }

    fun requestPermissionsThenStart() {
        val permissions = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    fun beginTrip() {
        if (!hasLocation && !hasCamera) {
            requestPermissionsThenStart()
        } else if (vm.startRealTrip()) {
            onOpenRecord()
        } else {
            scope.launch { snackbar.showSnackbar("无法开始记录，请检查权限。") }
        }
    }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        vm.consumeMessage()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissionTick++
        vm.refresh()
    }

    Box(Modifier.fillMaxSize().background(palette.background)) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                HomeHeader(onOpenSettings = onOpenSettings)
            }

            if (state.phase == SessionPhase.RECORDING || state.phase == SessionPhase.FINISHING) {
                item {
                    NoticeBanner(
                        text = if (state.phase == SessionPhase.FINISHING) {
                            "正在收尾并保存行程…"
                        } else {
                            "正在记录 · ${formatDistanceMeters(state.session?.distanceMeters ?: 0.0)} · 本地分析"
                        },
                        icon = Icons.Rounded.Route,
                        actionLabel = "返回",
                        onAction = onOpenRecord,
                    )
                }
            }

            if (state.demoCount > 0 && state.settings.showDemoData) {
                item {
                    NoticeBanner(
                        text = "包含 ${state.demoCount} 段示例/模拟记录。画像和周报可切换数据来源。",
                        icon = Icons.Rounded.Info,
                        actionLabel = "隐藏",
                        onAction = { vm.dismissDemoBanner() },
                    )
                }
            }

            if (!hasCamera || !hasLocation) {
                item {
                    NoticeBanner(
                        text = if (!hasCamera) {
                            "相机未开启：事件解释会降级为 IMU + 定位。"
                        } else {
                            "定位未开启：距离与场景推断会降级。"
                        },
                        color = palette.accent,
                        icon = Icons.Rounded.CameraAlt,
                        actionLabel = "去设置",
                        onAction = onOpenSettings,
                    )
                }
            }

            item {
                if (state.portfolio.focus != null) {
                    FocusHero(
                        focus = state.portfolio.focus!!,
                        habit = state.portfolio.habit(state.portfolio.focus!!.type),
                        isLoading = state.isLoading,
                        onStart = ::beginTrip,
                        onDemo = onOpenDemo,
                    )
                } else {
                    BaselineHero(
                        isLoading = state.isLoading,
                        hasTrips = state.recentTrips.isNotEmpty(),
                        onStart = ::beginTrip,
                        onDemo = onOpenDemo,
                    )
                }
            }

            if (state.phase == SessionPhase.IDLE) item {
                GhostActionButton(
                    if (state.importing) "正在核验道路回放…" else "导入道路回放",
                    { if (!state.importing) replayPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                )
            }

            state.report?.let { report ->
                item {
                    WeeklyPeek(report = report, source = state.statsSource, onOpen = onOpenReport)
                }
            }

            item {
                SectionTitle(
                    title = "最近行程",
                    subtitle = if (state.recentTrips.isEmpty()) "第一段路，就是画像的起点。" else "只看自己的变化，不做排名。",
                )
            }

            if (state.isLoading && state.recentTrips.isEmpty()) {
                item {
                    YujianCard {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = palette.accent,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "正在整理示例数据…",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                            )
                        }
                    }
                }
            }

            items(state.recentTrips, key = { it.id }) { trip ->
                TripRow(trip = trip, onClick = { onOpenTrip(trip.id) })
            }

            if (state.recentTrips.isEmpty() && !state.isLoading) {
                item {
                    YujianCard {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                "还没有行程",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "没有车也可以先跑一段模拟行程，看看完整的事件卡与周报。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                            )
                            Spacer(Modifier.height(14.dp))
                            GhostActionButton(
                                text = "选择模拟场景",
                                onClick = onOpenDemo,
                                icon = Icons.Rounded.PlayCircle,
                                modifier = Modifier.fillMaxWidth(0.72f),
                            )
                        }
                    }
                }
            }

            item {
                DemoInviteCard(onOpenDemo = onOpenDemo)
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }
}

@Composable
private fun HomeHeader(onOpenSettings: () -> Unit) {
    val palette = LocalYujianPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        BrandMark(Modifier.size(30.dp))
        Spacer(Modifier.width(9.dp))
        Text(
            text = "驭见",
            style = MaterialTheme.typography.headlineSmall,
            color = palette.textPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onOpenSettings) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "设置",
                tint = palette.textSecondary,
            )
        }
    }
    Spacer(Modifier.height(14.dp))
    Text(
        text = "${timeOfDayGreeting(System.currentTimeMillis())}，今天只改一件事。",
        style = MaterialTheme.typography.displaySmall,
        color = palette.textPrimary,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = "${formatDateWithWeekday(System.currentTimeMillis())} · 默认安静，只有该说的时候说。",
        style = MaterialTheme.typography.bodySmall,
        color = palette.textSecondary,
    )
}

@Composable
private fun FocusHero(
    focus: FocusHabit,
    habit: HabitProfile?,
    isLoading: Boolean,
    onStart: () -> Unit,
    onDemo: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val wide = LocalConfiguration.current.screenWidthDp >= 620
    val shape = RoundedCornerShape(28.dp)
    val text = Color(0xFFF3F5F7)
    val muted = Color(0xFF9AA6B5)
    val track = Color(0xFF26303D)
    val heroBg = Color(0xFF101722)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF1A2330), heroBg),
                ),
            ),
    ) {
        RoadBackdrop(
            modifier = Modifier.matchParentSize().alpha(0.30f),
            night = true,
            accent = palette.accent,
        )
        Column(Modifier.padding(if (wide) 20.dp else 22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(
                    text = "本周只改一件事",
                    color = palette.accent,
                    background = Color(0x2BF2B544),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (isLoading) "更新中" else "第 1 周",
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                )
            }
            Spacer(Modifier.height(if (wide) 10.dp else 16.dp))
            if (wide) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = habit?.title ?: focus.type.labelZh,
                            style = MaterialTheme.typography.headlineMedium,
                            color = text,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = focus.targetText,
                            style = MaterialTheme.typography.bodySmall,
                            color = muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            MiniStat(
                                label = "每百公里",
                                value = "${formatRate(habit?.ratePer100Km ?: 0.0)} 次",
                                labelColor = muted,
                                valueColor = text,
                            )
                            MiniStat(
                                label = "四周目标",
                                value = "${formatRate(focus.targetRatePer100Km)} 次",
                                labelColor = muted,
                                valueColor = palette.positive,
                            )
                            MiniStat(
                                label = "置信度",
                                value = "${((habit?.confidence ?: 0.0) * 100).toInt()}%",
                                labelColor = muted,
                                valueColor = text,
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    StrengthRing(habit?.strength ?: 0.0, text, muted, track, 82.dp)
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryActionButton(
                        text = "开始一段行程",
                        onClick = onStart,
                        icon = Icons.Rounded.Route,
                        modifier = Modifier.weight(1f),
                    )
                    GhostActionButton(
                        text = "模拟一次",
                        onClick = onDemo,
                        icon = Icons.Rounded.PlayCircle,
                        modifier = Modifier.weight(0.65f),
                        containerColor = Color(0xFF202B38),
                        contentColor = text,
                    )
                }
            } else {
                Text(
                    text = habit?.title ?: focus.type.labelZh,
                    style = MaterialTheme.typography.headlineLarge,
                    color = text,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = focus.targetText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StrengthRing(habit?.strength ?: 0.0, text, muted, track, 84.dp)
                    Spacer(Modifier.width(18.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        MiniStat(
                            label = "每百公里",
                            value = "${formatRate(habit?.ratePer100Km ?: 0.0)} 次",
                            labelColor = muted,
                            valueColor = text,
                        )
                        MiniStat(
                            label = "四周目标",
                            value = "${formatRate(focus.targetRatePer100Km)} 次",
                            labelColor = muted,
                            valueColor = palette.positive,
                        )
                        MiniStat(
                            label = "置信度",
                            value = "${((habit?.confidence ?: 0.0) * 100).toInt()}%",
                            labelColor = muted,
                            valueColor = text,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                PrimaryActionButton(
                    text = "开始一段行程",
                    onClick = onStart,
                    icon = Icons.Rounded.Route,
                )
                Spacer(Modifier.height(8.dp))
                GhostActionButton(
                    text = "没有车？跑一段模拟行程",
                    onClick = onDemo,
                    icon = Icons.Rounded.PlayCircle,
                    containerColor = Color(0xFF202B38),
                    contentColor = text,
                )
            }
        }
    }
}

@Composable
private fun StrengthRing(
    strength: Double,
    valueColor: Color,
    labelColor: Color,
    trackColor: Color,
    size: androidx.compose.ui.unit.Dp,
) {
    ProgressRing(
        progress = (strength / 100.0).toFloat(),
        modifier = Modifier.size(size),
        strokeWidth = 7.dp,
        color = LocalYujianPalette.current.accent,
        trackColor = trackColor,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "${strength.toInt()}",
                style = MaterialTheme.typography.headlineSmall,
                color = valueColor,
            )
            Text(
                text = "强度",
                style = MaterialTheme.typography.labelSmall,
                color = labelColor,
            )
        }
    }
}

@Composable
private fun MiniStat(
    label: String,
    value: String,
    accent: Color = LocalYujianPalette.current.textPrimary,
    labelColor: Color = LocalYujianPalette.current.textTertiary,
    valueColor: Color = accent,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
            modifier = Modifier.width(58.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = valueColor,
        )
    }
}

@Composable
private fun BaselineHero(
    isLoading: Boolean,
    hasTrips: Boolean,
    onStart: () -> Unit,
    onDemo: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    YujianCard(contentPadding = PaddingValues(22.dp)) {
        Pill("先建立基线", color = palette.positive, background = palette.positiveSoft)
        Spacer(Modifier.height(14.dp))
        Text(
            text = if (hasTrips) "主攻习惯还在等一个清晰的模式。" else "先跑一段，看看你怎么开。",
            style = MaterialTheme.typography.headlineMedium,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "我们不会一上来给你打分。先记录几次，找到重复出现的触发场景，再只挑一个习惯来改。",
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(18.dp))
        PrimaryActionButton("开始一段行程", onStart, icon = Icons.Rounded.Route)
        Spacer(Modifier.height(9.dp))
        GhostActionButton("选择模拟场景", onDemo, icon = Icons.Rounded.PlayCircle)
        if (isLoading) {
            Spacer(Modifier.height(10.dp))
            Text("正在准备示例数据…", style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
        }
    }
}

@Composable
private fun WeeklyPeek(report: WeeklyReport, source: TripSource, onOpen: () -> Unit) {
    val palette = LocalYujianPalette.current
    YujianCard(onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "${if (source == TripSource.DEMO) "演示周报" else "周报"} · ${report.weekLabel}",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = report.headline,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                )
            }
            Icon(
                imageVector = when (report.trend.direction.name) {
                    "IMPROVING" -> Icons.Rounded.TrendingDown
                    "WORSENING" -> Icons.Rounded.TrendingUp
                    else -> Icons.Rounded.ChevronRight
                },
                contentDescription = null,
                tint = if (report.trend.direction.name == "IMPROVING") palette.positive else palette.textSecondary,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            report.metrics.take(3).forEach { metric: ReportMetric ->
                Column {
                    Text(
                        text = metric.valueText,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = metric.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = report.trend.description,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        formatSignedPercent(report.trend.percentChange)?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.labelMedium, color = palette.positive)
        }
    }
}

@Composable
private fun TripRow(trip: TripSummary, onClick: () -> Unit) {
    val palette = LocalYujianPalette.current
    YujianCard(onClick = onClick, contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(palette.surfaceElevated),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Route,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatTime(trip.startedAtMillis),
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatDateWithWeekday(trip.startedAtMillis),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                    if (trip.source == TripSource.DEMO || trip.source == TripSource.PREVIEW || trip.source == TripSource.PUBLIC_REPLAY) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (trip.source == TripSource.PUBLIC_REPLAY) "公开回放" else "示例",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textTertiary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(palette.surfaceElevated)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${formatDistanceMeters(trip.distanceKm * 1000)} · ${formatDurationCompact(trip.durationSeconds)} · ${trip.eventCount} 个事件",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = palette.textTertiary)
        }
    }
}

@Composable
private fun DemoInviteCard(onOpenDemo: () -> Unit) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(palette.surface.copy(alpha = 0.72f))
            .clickable(onClick = onOpenDemo)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(palette.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.PlayCircle, null, tint = palette.accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = "没有车，也能看完整流程",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary,
            )
            Text(
                text = "6× 回放一段真实结构的驾驶数据：提醒、事件卡、周报。",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
        }
        Icon(Icons.Rounded.ArrowForward, null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
    }
}
