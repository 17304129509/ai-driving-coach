package com.yujian.drive.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.data.repository.TodaySummary
import com.yujian.core.domain.model.DriverProfile
import com.yujian.core.domain.model.QuietMode
import com.yujian.drive.data.AppContainer
import com.yujian.drive.session.SessionPhase
import com.yujian.drive.ui.components.ErrorState
import com.yujian.drive.ui.components.LoadingCard
import com.yujian.drive.ui.components.NoticeBanner
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.PrimaryActionButton
import com.yujian.drive.ui.components.StatBlock
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.formatDistanceMeters
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.HomeBlock
import com.yujian.drive.ui.vm.HomeViewModel
import com.yujian.drive.ui.vm.WeekProgress

@Composable
fun HomeScreen(
    container: AppContainer,
    onOpenStartDrive: () -> Unit,
    onOpenReport: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenRecord: () -> Unit,
) {
    val vm: HomeViewModel = viewModel(factory = HomeViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "今天开得怎么样",
                    style = MaterialTheme.typography.displaySmall,
                    color = palette.textPrimary,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                if (state.settingsLoaded &&
                    state.activeProfile != null &&
                    state.settings.quietMode == QuietMode.QUIET
                ) {
                    Pill(text = "安静模式")
                }
            }
        }

        if (state.phase != SessionPhase.IDLE) {
            item {
                val snapshot = state.session
                NoticeBanner(
                    text = if (state.phase == SessionPhase.FINISHING) {
                        "正在收尾并保存行程…"
                    } else if (snapshot != null) {
                        "正在记录 · ${formatDistanceMeters(snapshot.distanceMeters)} · 本地分析"
                    } else {
                        "正在记录 · 本地分析"
                    },
                    icon = Icons.Rounded.Route,
                    actionLabel = "返回",
                    onAction = onOpenRecord,
                )
            }
        }

        val activeProfile = state.activeProfile
        if (!state.settingsLoaded || !state.profileLoaded) {
            item { LoadingCard(text = "正在读取本机数据…") }
        } else if (activeProfile == null) {
            item { HomeSectionHeading("今日摘要") }
            item {
                YujianCard {
                    Text(
                        text = "创建驾驶员档案后查看今日数据",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textSecondary,
                    )
                }
            }

            item { HomeSectionHeading("开始驾驶") }
            item {
                YujianCard {
                    Text(
                        text = "还没有驾驶员档案",
                        style = MaterialTheme.typography.titleLarge,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(16.dp))
                    PrimaryActionButton(
                        text = "创建驾驶员档案",
                        onClick = onOpenProfile,
                        icon = Icons.Rounded.Person,
                    )
                }
            }

            item { HomeSectionHeading("本周进度") }
            item {
                YujianCard {
                    Text(
                        text = "创建驾驶员档案后查看本周进度",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textSecondary,
                    )
                }
            }
        } else {
            val profile = activeProfile

            item { HomeSectionHeading("今日摘要") }
            item {
                when (val today = state.today) {
                    HomeBlock.Loading -> LoadingCard()
                    HomeBlock.NoDriver -> NoDriverBlock()
                    is HomeBlock.Failed -> ErrorState(
                        title = "今日摘要暂时读不到",
                        detail = today.message,
                        onRetry = vm::refresh,
                    )
                    is HomeBlock.Ready -> TodaySummaryCard(today.value)
                }
            }

            item { HomeSectionHeading("开始驾驶") }
            item {
                StartDriveCard(
                    profile = profile,
                    phase = state.phase,
                    onOpenStartDrive = onOpenStartDrive,
                )
            }

            item { HomeSectionHeading("本周进度") }
            item {
                when (val week = state.week) {
                    HomeBlock.Loading -> LoadingCard()
                    HomeBlock.NoDriver -> NoDriverBlock()
                    is HomeBlock.Failed -> ErrorState(
                        title = "本周进度暂时读不到",
                        detail = week.message,
                        onRetry = vm::refresh,
                    )
                    is HomeBlock.Ready -> WeekProgressCard(
                        progress = week.value,
                        onOpenReport = onOpenReport,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeSectionHeading(text: String) {
    val palette = LocalYujianPalette.current
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = palette.textPrimary,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun NoDriverBlock() {
    val palette = LocalYujianPalette.current
    YujianCard {
        Text(
            text = "没有驾驶员档案",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun TodaySummaryCard(summary: TodaySummary) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatBlock(
                label = "今日行程",
                value = summary.tripCount.toString(),
                unit = "段",
                modifier = Modifier.weight(1f),
            )
            StatBlock(
                label = "里程",
                value = formatDistanceMeters(summary.distanceMeters),
                modifier = Modifier.weight(1f),
            )
            StatBlock(
                label = "事件",
                value = summary.eventCount.toString(),
                unit = "个",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StartDriveCard(
    profile: DriverProfile,
    phase: SessionPhase,
    onOpenStartDrive: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Text(
            text = "当前驾驶员",
            style = MaterialTheme.typography.labelMedium,
            color = palette.textSecondary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = profile.nickname,
            style = MaterialTheme.typography.titleLarge,
            color = palette.textPrimary,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(16.dp))
        PrimaryActionButton(
            text = "开始驾驶",
            onClick = onOpenStartDrive,
            icon = Icons.Rounded.Route,
            enabled = phase == SessionPhase.IDLE,
        )
    }
}

@Composable
private fun WeekProgressCard(
    progress: WeekProgress,
    onOpenReport: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    val validCount = progress.validTripCount.coerceAtMost(3)
    YujianCard(onClick = onOpenReport) {
        if (progress.tripCount == 0) {
            Text(
                text = "本周还没有真实行程",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
            )
        } else {
            progress.reportWeekLabel?.let { label ->
                Text(
                    text = "周报 · $label",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.textSecondary,
                )
                Spacer(Modifier.height(5.dp))
            }
            Text(
                text = progress.reportHeadline ?: "本周真实行程",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "本周 ${progress.tripCount} 段 · ${formatDistanceMeters(progress.distanceMeters)} · " +
                    "${progress.eventCount} 个事件",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = palette.hairline)
        Spacer(Modifier.height(10.dp))
        Text(
            text = if (validCount < 3) {
                "有效行程 $validCount/3"
            } else {
                "有效行程 3/3 · 已满足基线"
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (validCount < 3) palette.accent else palette.positive,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "查看周报",
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
