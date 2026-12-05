package com.yujian.drive.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val zone: ZoneId get() = ZoneId.systemDefault()
private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val dateFormatter = DateTimeFormatter.ofPattern("M月d日")

fun formatDistanceMeters(meters: Double): String = when {
    meters < 1000.0 -> "${meters.roundToInt()} 米"
    else -> String.format(Locale.CHINA, "%.1f 公里", meters / 1000.0)
}

fun formatDistanceKm(km: Double): String = String.format(Locale.CHINA, "%.1f", km)

fun formatDuration(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return when {
        h > 0 -> "${h} 小时 ${m} 分"
        m > 0 -> "${m} 分 ${s.toString().padStart(2, '0')} 秒"
        else -> "${s} 秒"
    }
}

fun formatDurationCompact(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val m = total / 60
    return if (m > 0) "${m} 分钟" else "${total} 秒"
}

fun formatSpeedKph(speedMps: Double): String = "${(speedMps * 3.6).roundToInt()}"

fun formatTime(timestampMillis: Long): String =
    Instant.ofEpochMilli(timestampMillis).atZone(zone).format(timeFormatter)

fun formatDate(timestampMillis: Long): String =
    Instant.ofEpochMilli(timestampMillis).atZone(zone).format(dateFormatter)

fun formatWeekday(timestampMillis: Long): String {
    val day = Instant.ofEpochMilli(timestampMillis).atZone(zone).dayOfWeek
    return when (day.value) {
        1 -> "周一"
        2 -> "周二"
        3 -> "周三"
        4 -> "周四"
        5 -> "周五"
        6 -> "周六"
        else -> "周日"
    }
}

fun formatDateWithWeekday(timestampMillis: Long): String =
    "${formatDate(timestampMillis)} ${formatWeekday(timestampMillis)}"

fun formatElapsed(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val m = total / 60
    val s = total % 60
    return "${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
}

fun formatClockWithSeconds(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    } else {
        "${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    }
}

fun formatPercent(value: Double): String = "${(value * 100).roundToInt()}%"

fun formatSignedPercent(value: Double?): String? {
    if (value == null || !value.isFinite()) return null
    val sign = if (value > 0) "+" else ""
    return "$sign${value.roundToInt()}%"
}

fun formatRate(value: Double): String = String.format(Locale.CHINA, "%.1f", value)

fun formatNumber(value: Double): String = String.format(Locale.CHINA, "%.1f", value)

fun timeOfDayGreeting(timestampMillis: Long): String {
    val hour = Instant.ofEpochMilli(timestampMillis).atZone(zone).hour
    return when (hour) {
        in 5..10 -> "早上好"
        in 11..13 -> "中午好"
        in 14..18 -> "下午好"
        else -> "晚上好"
    }
}

fun isSameWeek(timestampMillis: Long, nowMillis: Long): Boolean {
    val date = Instant.ofEpochMilli(timestampMillis).atZone(zone).toLocalDate()
    val now = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val weekStart = now.minusDays((now.dayOfWeek.value - 1).toLong())
    return !date.isBefore(weekStart) && !date.isAfter(now)
}

fun formatMinutes(minutes: Int): String = if (minutes >= 60) {
    "${minutes / 60} 小时 ${minutes % 60} 分"
} else {
    "$minutes 分钟"
}

fun formatDelta(current: Double, previous: Double, unit: String = ""): String {
    val diff = current - previous
    if (abs(diff) < 0.05) return "持平"
    val sign = if (diff > 0) "+" else "−"
    return "$sign${String.format(Locale.CHINA, "%.1f", abs(diff))}$unit"
}

@Suppress("unused")
private val dateAnchor = LocalDate.of(2026, 1, 1)
