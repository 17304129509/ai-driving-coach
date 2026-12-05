package com.yujian.core.domain.model

data class ReportMetric(
    val key: String,
    val label: String,
    val valueText: String,
    val deltaText: String? = null,
    val direction: TrendDirection = TrendDirection.UNKNOWN,
)

data class ReportWin(
    val title: String,
    val detail: String,
    val timestampMillis: Long? = null,
)

data class NextPlan(
    val ifThen: String,
    val practice: String,
    val targetText: String,
)

data class WeeklyReport(
    val weekStartEpochDay: Long,
    val weekEndEpochDay: Long,
    val generatedAtMillis: Long,
    val focusHabit: HabitType,
    val headline: String,
    val summary: String,
    val metrics: List<ReportMetric>,
    val trend: TrendSummary,
    val win: ReportWin,
    val nextPlan: NextPlan,
    val totalDistanceKm: Double,
    val tripCount: Int,
    val quietPromptCount: Int,
    val acceptedPromptRate: Double?,
    val confidence: Double,
    val isBaseline: Boolean,
    val shareText: String,
) {
    val weekLabel: String
        get() {
            val start = java.time.LocalDate.ofEpochDay(weekStartEpochDay)
            val end = java.time.LocalDate.ofEpochDay(weekEndEpochDay)
            return "${start.monthValue}月${start.dayOfMonth}日 – ${end.monthValue}月${end.dayOfMonth}日"
        }
}
