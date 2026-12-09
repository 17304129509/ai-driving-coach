package com.yujian.drive.ui.screens.habits

import androidx.compose.runtime.LaunchedEffect
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.ui.components.ReplayStats
import com.yujian.drive.ui.components.StatsSources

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TrendingDown
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.TurnRight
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yujian.core.domain.model.HabitProfile
import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.TrendDirection
import com.yujian.core.domain.model.TrendSummary
import com.yujian.drive.data.AppContainer
import com.yujian.drive.ui.components.ConfidenceMeter
import com.yujian.drive.ui.components.EmptyState
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.components.ProgressRing
import com.yujian.drive.ui.components.SectionTitle
import com.yujian.drive.ui.components.YujianCard
import com.yujian.drive.ui.components.eventColor
import com.yujian.drive.ui.formatPercent
import com.yujian.drive.ui.formatRate
import com.yujian.drive.ui.theme.LocalYujianPalette
import com.yujian.drive.ui.vm.HabitsViewModel
import kotlin.math.roundToInt

fun habitIcon(type: HabitType): ImageVector = when (type) {
    HabitType.TAILGATING -> Icons.Rounded.DirectionsCar
    HabitType.HARSH_BRAKE -> Icons.Rounded.Speed
    HabitType.HARSH_CORNER -> Icons.Rounded.TurnRight
    HabitType.LANE_DEPARTURE -> Icons.Rounded.AltRoute
    HabitType.HARSH_ACCEL -> Icons.Rounded.TrendingUp
}

@Composable
fun HabitsScreen(
    container: AppContainer,
    onOpenHabit: (HabitType, TripSource) -> Unit,
) {
    val vm: HabitsViewModel = viewModel(factory = HabitsViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val portfolio = state.portfolio
    val focus = portfolio.focus
    val focusHabit = focus?.let { portfolio.habit(it.type) }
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
            Text(
                text = "习惯画像",
                style = MaterialTheme.typography.displaySmall,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "不是给你打分，而是找出重复出现的触发场景，一次只改一个。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
            )
        }

        item { StatsSources(state.source ?: TripSource.REAL, vm::refresh) }

        if (replay != null) {
            item { ReplayStats(replay) }
        } else if (state.isLoading && portfolio.habits.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 60.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = palette.accent)
                }
            }
        } else if (portfolio.habits.isEmpty()) {
            item {
                EmptyState(
                    title = "还没有足够的行程",
                    body = "至少跑完几次，才能区分「一次意外」和「一个习惯」。",
                    icon = Icons.Rounded.Insights,
                )
            }
        } else {
            if (focus != null && focusHabit != null) {
                item {
                    FocusHabitHero(
                        habit = focusHabit,
                        targetText = focus.targetText,
                        practiceText = focus.practiceText,
                    )
                }
            }

            item {
                SectionTitle(
                    title = "所有习惯",
                    subtitle = "主攻习惯之外，其余只记录、不打扰。",
                )
            }

            items(portfolio.habits, key = { it.type.name }) { habit ->
                HabitRow(
                    habit = habit,
                    isFocus = habit.type == focus?.type,
                    onClick = { onOpenHabit(habit.type, state.source ?: TripSource.REAL) },
                )
            }

            item {
                YujianCard {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(Icons.Rounded.Tune, null, tint = palette.accent, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                "为什么一次只改一个",
                                style = MaterialTheme.typography.titleSmall,
                                color = palette.textPrimary,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "同时给出十个指标，用户通常一个都不改。我们把提醒额度集中在一个能证明的习惯上，四周一个周期，用周报验证。",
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

@Composable
private fun FocusHabitHero(
    habit: HabitProfile,
    targetText: String,
    practiceText: String,
) {
    val palette = LocalYujianPalette.current
    val color = eventColor(habit.type.eventType)
    YujianCard(contentPadding = PaddingValues(22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(
                text = "本周主攻",
                color = palette.accent,
                background = palette.accentSoft,
                icon = Icons.Rounded.Insights,
            )
            Spacer(Modifier.weight(1f))
            TrendBadge(habit.trend)
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(habitIcon(habit.type), null, tint = color, modifier = Modifier.size(23.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    habit.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary,
                )
                Text(
                    habit.oneLiner,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
            ProgressRing(
                progress = (habit.strength / 100.0).toFloat(),
                modifier = Modifier.size(62.dp),
                strokeWidth = 6.dp,
                color = color,
            ) {
                Text(
                    text = habit.strength.roundToInt().toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.textPrimary,
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            targetText,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.accent,
        )
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surfaceSunken)
                .padding(14.dp),
        ) {
            Icon(Icons.Rounded.Tune, null, tint = palette.positive, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    "本周练习",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.positive,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    practiceText,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun HabitRow(habit: HabitProfile, isFocus: Boolean, onClick: () -> Unit) {
    val palette = LocalYujianPalette.current
    val color = eventColor(habit.type.eventType)
    YujianCard(onClick = onClick, contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(habitIcon(habit.type), null, tint = color, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        habit.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                    )
                    if (isFocus) {
                        Spacer(Modifier.width(6.dp))
                        Pill(
                            text = "主攻",
                            color = palette.accent,
                            background = palette.accentSoft,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    habit.oneLiner,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    "${habit.strength.roundToInt()}",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (habit.strength > 55) color else palette.textSecondary,
                )
                Text(
                    "强度",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Rounded.ChevronRight, null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.height(12.dp))
        ConfidenceMeter(
            value = habit.strength / 100.0,
            modifier = Modifier.fillMaxWidth(),
            color = color,
            height = 4.dp,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "每百公里 ${formatRate(habit.ratePer100Km)} 次",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textSecondary,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                "置信度 ${formatPercent(habit.confidence)}",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
            )
            Spacer(Modifier.weight(1f))
            TrendMini(habit.trend.direction)
        }
    }
}

@Composable
private fun TrendBadge(trend: TrendSummary) {
    val palette = LocalYujianPalette.current
    val (color, icon, label) = when (trend.direction) {
        TrendDirection.IMPROVING -> Triple(palette.positive, Icons.Rounded.TrendingDown, "在变好")
        TrendDirection.WORSENING -> Triple(palette.negative, Icons.Rounded.TrendingUp, "变多")
        TrendDirection.STABLE -> Triple(palette.textSecondary, Icons.Rounded.ChevronRight, "持平")
        TrendDirection.UNKNOWN -> Triple(palette.textTertiary, Icons.Rounded.ChevronRight, "待观察")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
        trend.percentChange?.takeIf { it.isFinite() && kotlin.math.abs(it) >= 1.0 }?.let {
            Spacer(Modifier.width(4.dp))
            Text(
                text = "${if (it > 0) "+" else ""}${it.roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
        }
    }
}

@Composable
private fun TrendMini(direction: TrendDirection) {
    val palette = LocalYujianPalette.current
    val (color, icon, label) = when (direction) {
        TrendDirection.IMPROVING -> Triple(palette.positive, Icons.Rounded.TrendingDown, "在变好")
        TrendDirection.WORSENING -> Triple(palette.negative, Icons.Rounded.TrendingUp, "变多")
        TrendDirection.STABLE -> Triple(palette.textSecondary, Icons.Rounded.ChevronRight, "持平")
        TrendDirection.UNKNOWN -> Triple(palette.textTertiary, Icons.Rounded.ChevronRight, "待观察")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(3.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
fun HabitDetailScreen(
    container: AppContainer,
    type: HabitType,
    source: TripSource,
    onBack: () -> Unit,
) {
    val vm: HabitsViewModel = viewModel(factory = HabitsViewModel.factory(container))
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = LocalYujianPalette.current
    val habit = state.portfolio.habit(type)
    val focusType = state.portfolio.focus?.type
    LaunchedEffect(source) { vm.refresh(source) }

    Column(Modifier.fillMaxSize().background(palette.background)) {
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
                Text("习惯卡", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                Text(
                    type.labelZh,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                )
            }
        }

        if (habit == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = palette.accent)
            }
            return@Column
        }

        val color = eventColor(habit.type.eventType)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            YujianCard(contentPadding = PaddingValues(22.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(color.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(habitIcon(habit.type), null, tint = color, modifier = Modifier.size(25.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            habit.title,
                            style = MaterialTheme.typography.headlineMedium,
                            color = palette.textPrimary,
                        )
                        Text(
                            if (habit.type == focusType) "本周主攻 · 会打扰，也会复盘" else "当前只记录 · 不打扰",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (habit.type == focusType) palette.accent else palette.textSecondary,
                        )
                    }
                    ProgressRing(
                        progress = (habit.strength / 100.0).toFloat(),
                        modifier = Modifier.size(68.dp),
                        strokeWidth = 6.dp,
                        color = color,
                    ) {
                        Text(
                            "${habit.strength.roundToInt()}",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    habit.oneLiner,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    DetailStat("每百公里", "${formatRate(habit.ratePer100Km)} 次")
                    DetailStat("置信度", formatPercent(habit.confidence))
                    DetailStat("趋势", when (habit.trend.direction) {
                        TrendDirection.IMPROVING -> "在变好"
                        TrendDirection.WORSENING -> "变多"
                        TrendDirection.STABLE -> "持平"
                        TrendDirection.UNKNOWN -> "待观察"
                    })
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    habit.trend.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
            }

            YujianCard {
                SectionTitle("触发场景", subtitle = "画像不是标签，是找出重复出现的上下文。")
                Spacer(Modifier.height(14.dp))
                if (habit.triggers.isEmpty()) {
                    Text(
                        "还没有足够的事件来定位触发场景。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                } else {
                    habit.triggers.forEach { trigger ->
                        Column(Modifier.padding(bottom = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    trigger.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = palette.textPrimary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${trigger.count} 次 · ${(trigger.share * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            ConfidenceMeter(
                                value = trigger.share,
                                modifier = Modifier.fillMaxWidth(),
                                color = color,
                                height = 4.dp,
                            )
                        }
                    }
                }
                if (habit.baselineValue != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        habit.baselineLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textTertiary,
                    )
                }
            }

            YujianCard {
                SectionTitle(
                    "一张习惯卡",
                    subtitle = "把「别这样」翻译成一个可以练的动作。",
                )
                Spacer(Modifier.height(16.dp))
                HabitCardBlock("触发", habit.card.trigger, color)
                HabitCardBlock("旧 routine", habit.card.oldRoutine, color)
                HabitCardBlock("替换行为", habit.card.replacement, palette.positive)
                HabitCardBlock("if-then 计划", habit.card.ifThenPlan, palette.accent)
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surfaceSunken)
                        .padding(14.dp),
                ) {
                    Icon(Icons.Rounded.Info, null, tint = palette.textSecondary, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        habit.card.practice,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                }
            }

            YujianCard {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Rounded.Insights, null, tint = palette.accent, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            "这个判断有多可靠",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "强度 ${habit.strength.roundToInt()} 表示这个模式有多稳固；置信度 ${formatPercent(habit.confidence)} 表示我们有多少数据。两者分开，避免一次坏行程就被当成习惯。",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailStat(label: String, value: String) {
    val palette = LocalYujianPalette.current
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
        Text(label, style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
    }
}

@Composable
private fun HabitCardBlock(label: String, body: String, color: Color) {
    val palette = LocalYujianPalette.current
    Column(Modifier.padding(bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(7.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = palette.textTertiary)
        }
        Spacer(Modifier.height(5.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
    }
}
