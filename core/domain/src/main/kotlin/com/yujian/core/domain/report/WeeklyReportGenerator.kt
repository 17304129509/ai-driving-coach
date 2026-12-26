package com.yujian.core.domain.report

import com.yujian.core.domain.model.AnalyzedTrip
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.FeedbackVerdict
import com.yujian.core.domain.model.FocusHabit
import com.yujian.core.domain.model.HabitPortfolio
import com.yujian.core.domain.model.HabitType
import com.yujian.core.domain.model.NextPlan
import com.yujian.core.domain.model.PromptAction
import com.yujian.core.domain.model.PromptRecord
import com.yujian.core.domain.model.ReportMetric
import com.yujian.core.domain.model.ReportWin
import com.yujian.core.domain.model.TrendDirection
import com.yujian.core.domain.model.TrendSummary
import com.yujian.core.domain.model.WeeklyReport
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class WeeklyReportInput(
    val weekStartEpochDay: Long,
    val nowMillis: Long,
    val trips: List<AnalyzedTrip>,
    val previousTrips: List<AnalyzedTrip>,
    val portfolio: HabitPortfolio,
    val prompts: List<PromptRecord> = emptyList(),
)

/**
 * Generates the weekly review.
 *
 * Rules that shape the copy:
 * - one focus habit, never a dashboard of ten scores;
 * - compare with the user's own previous week, never with other people;
 * - always find one concrete success, even in a bad week;
 * - end with one if-then plan for next week.
 */
class WeeklyReportGenerator(
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {

    fun weekStartEpochDay(timestampMillis: Long): Long {
        val date = Instant.ofEpochMilli(timestampMillis).atZone(zoneId).toLocalDate()
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toEpochDay()
    }

    fun generate(input: WeeklyReportInput): WeeklyReport {
        val weekStart = input.weekStartEpochDay
        val weekEnd = weekStart + 6
        val focusType = input.portfolio.focus?.type ?: HabitType.TAILGATING
        val focusHabit = input.portfolio.habit(focusType)
        val focus = input.portfolio.focus

        val currentKm = input.trips.sumOf { it.distanceKm }
        val previousKm = input.previousTrips.sumOf { it.distanceKm }
        val currentEvents = input.trips.flatMap { trip -> trip.events.filter { it.type == focusType.eventType && !it.corrected } }
        val previousEvents = input.previousTrips.flatMap { trip -> trip.events.filter { it.type == focusType.eventType && !it.corrected } }
        val currentRate = if (currentKm >= 0.5) currentEvents.size / currentKm * 100.0 else 0.0
        val previousRate = if (previousKm >= 0.5) previousEvents.size / previousKm * 100.0 else 0.0
        val isBaseline = input.trips.size < 2 || currentKm < 5.0
        val trend = trend(
            currentRate = currentRate,
            previousRate = previousRate,
            currentKm = currentKm,
            previousKm = previousKm,
            currentCount = currentEvents.size,
            previousCount = previousEvents.size,
            label = focusType.labelZh,
        )
        val quietCount = input.prompts.count {
            it.action == PromptAction.DEFER || it.action == PromptAction.SILENT
        }
        val feedbackPrompts = input.prompts.filter { it.feedback != null }
        val accepted = feedbackPrompts.count { it.feedback?.verdict == FeedbackVerdict.RIGHT }
        val acceptanceRate = if (feedbackPrompts.isEmpty()) null else accepted.toDouble() / feedbackPrompts.size

        val headline = headline(isBaseline, trend, currentEvents.size, focusType)
        val summary = summary(
            input = input,
            focusType = focusType,
            currentEvents = currentEvents.size,
            currentKm = currentKm,
            currentRate = currentRate,
            previousRate = previousRate,
            trend = trend,
            quietCount = quietCount,
        )
        val win = findWin(input.trips, focusType)
        val plan = nextPlan(focus, focusHabit?.card?.ifThenPlan, focusHabit?.card?.practice)
        val confidence = (
            (0.5 * min(1.0, currentKm / 40.0) +
                0.3 * min(1.0, input.trips.size / 4.0) +
                0.2 * (input.portfolio.habits.firstOrNull()?.confidence ?: 0.0))
            ).coerceIn(0.0, 1.0)

        val metrics = buildList {
            add(
                ReportMetric(
                    key = "focus",
                    label = "本周只改一件事",
                    valueText = focusType.labelZh,
                ),
            )
            add(
                ReportMetric(
                    key = "count",
                    label = "本周${focusType.labelZh}",
                    valueText = "${currentEvents.size} 次",
                    deltaText = null,
                    direction = TrendDirection.UNKNOWN,
                ),
            )
            add(
                ReportMetric(
                    key = "rate",
                    label = "每百公里",
                    valueText = "${oneDecimal(currentRate)} 次",
                    deltaText = if (previousKm >= 1.0) "${oneDecimal(currentRate - previousRate)} 次" else null,
                    direction = trend.direction,
                ),
            )
            add(
                ReportMetric(
                    key = "distance",
                    label = "本周里程",
                    valueText = "${oneDecimal(currentKm)} 公里",
                ),
            )
            add(
                ReportMetric(
                    key = "quiet",
                    label = "安静处理",
                    valueText = "$quietCount 次",
                ),
            )
            acceptanceRate?.let {
                add(
                    ReportMetric(
                        key = "acceptance",
                        label = "提醒接受率",
                        valueText = "${(it * 100).toInt()}%",
                    ),
                )
            }
        }

        val shareText = buildString {
            append("驭见 · ").append(weekLabel(weekStart, weekEnd)).append("\n")
            append("本周只改一件事：").append(focusType.labelZh).append("\n")
            append(focusType.labelZh).append(" ").append(currentEvents.size).append(" 次")
            if (previousKm >= 1.0) {
                append("（上周 ").append(previousEvents.size).append(" 次）")
            }
            append("\n一次成功：").append(win.detail).append("\n")
            append("下周：").append(plan.ifThen)
        }

        return WeeklyReport(
            weekStartEpochDay = weekStart,
            weekEndEpochDay = weekEnd,
            generatedAtMillis = input.nowMillis,
            focusHabit = focusType,
            headline = headline,
            summary = summary,
            metrics = metrics,
            trend = trend,
            win = win,
            nextPlan = plan,
            totalDistanceKm = currentKm,
            tripCount = input.trips.size,
            quietPromptCount = quietCount,
            acceptedPromptRate = acceptanceRate,
            confidence = confidence,
            isBaseline = isBaseline,
            shareText = shareText,
        )
    }

    private fun headline(
        isBaseline: Boolean,
        trend: TrendSummary,
        currentCount: Int,
        focus: HabitType,
    ): String = when {
        isBaseline -> "这周先记录，下一周再比较"
        currentCount == 0 -> "这周，${focus.labelZh}没有出现"
        trend.direction == TrendDirection.IMPROVING -> "这周，${focus.labelZh}变少了"
        trend.direction == TrendDirection.WORSENING -> "这周车距偏紧，先把原因看清楚"
        else -> "这周，先把一个动作练稳"
    }

    private fun summary(
        input: WeeklyReportInput,
        focusType: HabitType,
        currentEvents: Int,
        currentKm: Double,
        currentRate: Double,
        previousRate: Double,
        trend: TrendSummary,
        quietCount: Int,
    ): String = buildString {
        if (input.trips.isEmpty()) {
            append("这一周还没有行程。等你跑完第一段路，我们再用真实数据说话。")
            return@buildString
        }
        append("本周 ").append(input.trips.size).append(" 次行程、")
        append(oneDecimal(currentKm)).append(" 公里。")
        when (trend.direction) {
            TrendDirection.IMPROVING ->
                append("每百公里 ${focusType.labelZh} ").append(oneDecimal(currentRate))
                    .append(" 次，比上周的 ").append(oneDecimal(previousRate)).append(" 次更少。")
            TrendDirection.WORSENING ->
                append("每百公里 ${focusType.labelZh} ").append(oneDecimal(currentRate))
                    .append(" 次，比上周的 ").append(oneDecimal(previousRate)).append(" 次更多。先不急着改，先看看它集中在哪个场景。")
            TrendDirection.STABLE ->
                append("每百公里 ${focusType.labelZh} ").append(oneDecimal(currentRate))
                    .append(" 次，与上周基本持平。")
            TrendDirection.UNKNOWN ->
                append("${focusType.labelZh}出现 ").append(currentEvents).append(" 次，先把基线建立起来。")
        }
        if (quietCount > 0) {
            append("有 ").append(quietCount).append(" 次我们选择不打扰，留在停车后复盘。")
        }
        append("这周不讲分数，只讲这一个习惯。")
    }

    private fun trend(
        currentRate: Double,
        previousRate: Double,
        currentKm: Double,
        previousKm: Double,
        currentCount: Int,
        previousCount: Int,
        label: String,
    ): TrendSummary {
        if (currentKm < 2.0 || previousKm < 2.0) {
            return TrendSummary(
                direction = TrendDirection.UNKNOWN,
                percentChange = null,
                confidence = ((currentKm + previousKm) / 40.0).coerceIn(0.0, 0.4),
                description = "两周的里程还不够，先把基线建立起来。",
            )
        }
        val change = when {
            previousRate < 1e-6 && currentRate < 1e-6 -> 0.0
            previousRate < 1e-6 -> 1.0
            else -> (currentRate - previousRate) / previousRate
        }
        val direction = when {
            abs(change) < 0.10 -> TrendDirection.STABLE
            change < 0 -> TrendDirection.IMPROVING
            else -> TrendDirection.WORSENING
        }
        val description = when (direction) {
            TrendDirection.IMPROVING ->
                "$label 从每百公里 ${oneDecimal(previousRate)} 次降到 ${oneDecimal(currentRate)} 次。"
            TrendDirection.WORSENING ->
                "$label 从每百公里 ${oneDecimal(previousRate)} 次升到 ${oneDecimal(currentRate)} 次。"
            TrendDirection.STABLE ->
                "$label 维持在每百公里 ${oneDecimal(currentRate)} 次左右。"
            TrendDirection.UNKNOWN -> "数据还不够。"
        }
        return TrendSummary(
            direction = direction,
            percentChange = if (previousRate < 1e-6) null else change * 100.0,
            confidence = ((currentKm + previousKm) / 50.0).coerceIn(0.0, 1.0),
            description = description,
        )
    }

    private fun findWin(trips: List<AnalyzedTrip>, focus: HabitType): ReportWin {
        // First choice: a real stretch of good following distance in the telemetry.
        if (focus == HabitType.TAILGATING) {
            var bestDuration = 0.0
            var bestTimestamp: Long? = null
            trips.forEach { trip ->
                var runStart: Double? = null
                var lastGood = 0.0
                trip.telemetry.forEach { point ->
                    val good = point.timeHeadwaySeconds != null &&
                        point.timeHeadwaySeconds >= 1.5 &&
                        point.speedMps > 8.0
                    if (good) {
                        if (runStart == null) runStart = point.elapsedSeconds
                        lastGood = point.elapsedSeconds
                    } else {
                        val start = runStart
                        if (start != null) {
                            val duration = lastGood - start
                            if (duration > bestDuration) {
                                bestDuration = duration
                                bestTimestamp = trip.startedAtMillis + (start * 1000).toLong()
                            }
                        }
                        runStart = null
                    }
                }
                val start = runStart
                if (start != null) {
                    val duration = lastGood - start
                    if (duration > bestDuration) {
                        bestDuration = duration
                        bestTimestamp = trip.startedAtMillis + (start * 1000).toLong()
                    }
                }
            }
            if (bestDuration >= 45.0) {
                return ReportWin(
                    title = "一次成功",
                    detail = "你连续 ${formatDuration(bestDuration)} 把车距保持在 1.5 秒以上。",
                    timestampMillis = bestTimestamp,
                )
            }
        }

        val cleanTrip = trips
            .filter { trip -> trip.events.none { it.type == focus.eventType && !it.corrected } }
            .filter { it.distanceKm >= 1.0 }
            .maxByOrNull { it.distanceKm }
        if (cleanTrip != null) {
            return ReportWin(
                title = "一次成功",
                detail = "${weekdayTime(cleanTrip.startedAtMillis)}的 ${oneDecimal(cleanTrip.distanceKm)} 公里行程里，${focus.labelZh}没有出现。",
                timestampMillis = cleanTrip.startedAtMillis,
            )
        }

        if (trips.isNotEmpty()) {
            return ReportWin(
                title = "一次成功",
                detail = "你完成了本周的 ${trips.size} 次行程，基线已经建立。",
                timestampMillis = trips.maxByOrNull { it.endedAtMillis }?.startedAtMillis,
            )
        }

        return ReportWin(
            title = "一次成功",
            detail = "还没有行程，下一次记录就是开始。",
            timestampMillis = null,
        )
    }

    private fun nextPlan(focus: FocusHabit?, ifThen: String?, practice: String?): NextPlan {
        val fallbackIfThen = "如果 前车减速，那么 先松油，把车距留到 2 秒。"
        val fallbackPractice = "本周遇到 3 次前车减速，每次先松油，再看距离。"
        return NextPlan(
            ifThen = ifThen ?: fallbackIfThen,
            practice = practice ?: focus?.practiceText ?: fallbackPractice,
            targetText = focus?.targetText ?: "四周内把跟车过近降到每百公里 2 次以内。",
        )
    }

    private fun deltaText(current: Int, previous: Int): String? {
        if (previous == 0 && current == 0) return "持平"
        val delta = current - previous
        return when {
            delta > 0 -> "+$delta 次"
            delta < 0 -> "$delta 次"
            else -> "持平"
        }
    }

    private fun weekdayTime(timestampMillis: Long): String {
        val zoned = Instant.ofEpochMilli(timestampMillis).atZone(zoneId)
        val weekday = when (zoned.dayOfWeek) {
            DayOfWeek.MONDAY -> "周一"
            DayOfWeek.TUESDAY -> "周二"
            DayOfWeek.WEDNESDAY -> "周三"
            DayOfWeek.THURSDAY -> "周四"
            DayOfWeek.FRIDAY -> "周五"
            DayOfWeek.SATURDAY -> "周六"
            DayOfWeek.SUNDAY -> "周日"
        }
        return "$weekday ${"%.2d".format(zoned.hour)}:${"%.2d".format(zoned.minute)}"
    }

    private fun weekLabel(startEpochDay: Long, endEpochDay: Long): String {
        val start = LocalDate.ofEpochDay(startEpochDay)
        val end = LocalDate.ofEpochDay(endEpochDay)
        return "${start.monthValue}月${start.dayOfMonth}日–${end.monthValue}月${end.dayOfMonth}日"
    }

    private fun formatDuration(seconds: Double): String {
        val total = seconds.toInt()
        val minutes = total / 60
        val secs = total % 60
        return if (minutes > 0) "$minutes 分 $secs 秒" else "$secs 秒"
    }

    private fun oneDecimal(value: Double): String = String.format(Locale.CHINA, "%.1f", value)
}
