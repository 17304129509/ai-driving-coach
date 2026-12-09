package com.yujian.drive.ui.screens.report

import androidx.compose.runtime.LaunchedEffect
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.ui.components.ReplayStats
import com.yujian.drive.ui.components.StatsSources

import android.content.Intent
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TrendingDown
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.domain.model.ReportMetric
import com.yujian.core.domain.model.ReportWin
import com.yujian.core.domain.model.TrendDirection
import com.yujian.core.domain.model.WeeklyReport
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.ConfidenceMeter
import com.yujian.drive.ui.components.MiniBars
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.SectionTitle
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.formatDateWithWeekday
import com.yujian.drive.ui.formatPercent
import com.yujian.drive.ui.formatRate
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.ReportViewModel
import kotlin.math.roundToInt

@Composable
fun ReportScreen(container: AppContainer) {
    val vm: ReportViewModel = viewModel(factory = ReportViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val context = LocalContext.current
    val replay = state.replay
    LaunchedEffect(Unit) { vm.refresh() }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "周报",
                        style = MaterialTheme.typography.displaySmall,
                        color = palette.textPrimary,
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = "只跟自己比。一个习惯，一次成功，下周一个动作。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
                IconButton(
                    onClick = { state.report?.let { shareReport(context, it) } },
                    enabled = state.report != null,
                ) {
                    Icon(
                        Icons.Rounded.Share,
                        "分享周报",
                        tint = if (state.report != null) palette.textSecondary else palette.textTertiary,
                    )
                }
            }
        }

        item { StatsSources(state.source ?: TripSource.REAL, vm::refresh) }

        if (replay != null) {
            item { ReplayStats(replay) }
        } else if (state.isLoading && state.report == null) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 60.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = palette.accent)
                }
            }
        } else {
            val report = state.report
            if (report == null) {
                item {
                    YujianCard {
                        Text(state.error ?: "还没有周报。先完成一段行程，我们会从第一周开始记录。", color = palette.textSecondary)
                    }
                }
            } else {
                item {
                    ReportHero(report)
                }

                if (state.history.size >= 2) {
                    item {
                        TrendHistory(
                            history = state.history,
                            selectedWeek = report.weekStartEpochDay,
                            onSelect = { vm.select(it) },
                        )
                    }
                }

                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        report.metrics.take(2).forEach { metric ->
                            MetricCard(metric, modifier = Modifier.weight(1f))
                        }
                    }
                }
                if (report.metrics.size > 2) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            report.metrics.drop(2).take(2).forEach { metric ->
                                MetricCard(metric, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                item {
                    WinCard(report.win)
                }

                item {
                    NextPlanCard(report)
                }

                item {
                    YujianCard {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                Icons.Rounded.Insights,
                                null,
                                tint = palette.accent,
                                modifier = Modifier.size(19.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    "这份周报怎么来的",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.textPrimary,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "本周 ${report.tripCount} 次行程、${formatRate(report.totalDistanceKm)} 公里。" +
                                        "置信度 ${formatPercent(report.confidence)}。我们不做排名，也不把一次坏行程当成失败。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                )
                            }
                        }
                        if (report.isBaseline) {
                            Spacer(Modifier.height(10.dp))
                            Pill(
                                text = "本周是基线周",
                                color = palette.positive,
                                background = palette.positiveSoft,
                            )
                        }
                    }
                }

                if (state.history.size > 1) {
                    item {
                        SectionTitle(
                            title = "往期",
                            subtitle = "点一周，回看那周的一个习惯。",
                        )
                    }
                    items(state.history.filter { it.weekStartEpochDay != report.weekStartEpochDay }) { past ->
                        HistoryRow(
                            report = past,
                            onClick = { vm.select(past) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportHero(report: WeeklyReport) {
    val palette = LocalYujianPalette.current
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(palette.surfaceElevated, palette.surface),
                ),
            ),
    ) {
        Column(Modifier.padding(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(
                    text = "本周只改一件事",
                    color = palette.accent,
                    background = palette.accentSoft,
                    icon = Icons.Rounded.AutoAwesome,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    report.weekLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            Spacer(Modifier.height(18.dp))
            Text(
                text = report.headline,
                style = MaterialTheme.typography.headlineLarge,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = report.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
            )
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TrendPill(report.trend.direction, report.trend.percentChange)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "只记录自己的变化",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun TrendPill(direction: TrendDirection, percent: Double?) {
    val palette = LocalYujianPalette.current
    val (color, icon, text) = when (direction) {
        TrendDirection.IMPROVING -> Triple(palette.positive, Icons.Rounded.TrendingDown, "在变好")
        TrendDirection.WORSENING -> Triple(palette.negative, Icons.Rounded.TrendingUp, "变多了")
        TrendDirection.STABLE -> Triple(palette.textSecondary, Icons.Rounded.ArrowForward, "基本持平")
        TrendDirection.UNKNOWN -> Triple(palette.textSecondary, Icons.Rounded.ArrowForward, "数据待积累")
    }
    Row(
        Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
        if (percent != null && percent.isFinite() && kotlin.math.abs(percent) >= 1.0) {
            Spacer(Modifier.width(5.dp))
            Text(
                "${if (percent > 0) "+" else ""}${percent.roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun MetricCard(metric: ReportMetric, modifier: Modifier = Modifier) {
    val palette = LocalYujianPalette.current
    YujianCard(modifier = modifier, contentPadding = PaddingValues(16.dp)) {
        Text(
            text = metric.label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = metric.valueText,
            style = MaterialTheme.typography.headlineSmall,
            color = palette.textPrimary,
        )
        metric.deltaText?.let {
            Spacer(Modifier.height(3.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = when (metric.direction) {
                    TrendDirection.IMPROVING -> palette.positive
                    TrendDirection.WORSENING -> palette.negative
                    else -> palette.textTertiary
                },
            )
        }
    }
}

@Composable
private fun TrendHistory(
    history: List<WeeklyReport>,
    selectedWeek: Long,
    onSelect: (WeeklyReport) -> Unit,
) {
    val palette = LocalYujianPalette.current
    val ordered = history.sortedBy { it.weekStartEpochDay }
    val values = ordered.mapNotNull { report ->
        report.metrics.firstOrNull { it.key == "count" }
            ?.valueText
            ?.filter { it.isDigit() }
            ?.toDoubleOrNull()
    }
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "最近几周",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                )
                Text(
                    "关注习惯出现次数",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            Pill(
                text = "不排名",
                color = palette.textSecondary,
                background = palette.surfaceElevated,
            )
        }
        Spacer(Modifier.height(14.dp))
        MiniBars(
            values = values,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            color = palette.accent,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ordered.takeLast(5).forEach { report ->
                val selected = report.weekStartEpochDay == selectedWeek
                Text(
                    text = report.weekLabel.take(6),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) palette.accent else palette.textTertiary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) palette.accentSoft else Color.Transparent)
                        .clickable { onSelect(report) }
                        .padding(horizontal = 5.dp, vertical = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun WinCard(win: ReportWin) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(palette.positiveSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.CheckCircle, null, tint = palette.positive, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    "一次成功",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.positive,
                )
                win.timestampMillis?.let {
                    Text(
                        formatDateWithWeekday(it),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = win.detail,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "不是成绩，是一次可以重复的动作。",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
    }
}

@Composable
private fun NextPlanCard(report: WeeklyReport) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.CalendarMonth, null, tint = palette.accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "下周，只练一个动作",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
            )
        }
        Spacer(Modifier.height(14.dp))
        PlanLine("if-then", report.nextPlan.ifThen, palette.accent)
        Spacer(Modifier.height(11.dp))
        PlanLine("练习", report.nextPlan.practice, palette.positive)
        Spacer(Modifier.height(11.dp))
        PlanLine("目标", report.nextPlan.targetText, palette.textSecondary)
        Spacer(Modifier.height(14.dp))
        ConfidenceMeter(
            value = report.confidence,
            modifier = Modifier.fillMaxWidth(),
            color = palette.accent,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            "本周数据置信度 ${formatPercent(report.confidence)}",
            style = MaterialTheme.typography.labelSmall,
            color = palette.textTertiary,
        )
    }
}

@Composable
private fun PlanLine(label: String, body: String, color: Color) {
    val palette = LocalYujianPalette.current
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
        Spacer(Modifier.height(3.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
    }
}

@Composable
private fun HistoryRow(report: WeeklyReport, onClick: () -> Unit) {
    val palette = LocalYujianPalette.current
    YujianCard(onClick = onClick, contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    report.weekLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    report.headline,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                report.metrics.firstOrNull { it.key == "count" }?.valueText ?: "",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textSecondary,
            )
        }
    }
}

private fun shareReport(context: android.content.Context, report: WeeklyReport) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, report.shareText)
    }
    context.startActivity(Intent.createChooser(intent, "分享周报"))
}
