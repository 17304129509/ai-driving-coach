package com.yujian.drive.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.yujian.core.data.repository.ReplaySummary
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.ui.theme.LocalYujianPalette

@Composable
fun StatsSources(selected: TripSource, onSelect: (TripSource) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(TripSource.REAL to "真实采集", TripSource.DEMO to "演示", TripSource.PUBLIC_REPLAY to "公开回放")
            .forEach { (source, label) ->
                FilterChip(selected == source, { onSelect(source) }, { Text(label) })
            }
    }
}

@Composable
fun ReplayStats(summary: ReplaySummary) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Text("公开回放 · 本周", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
        Text("${summary.trips} 段 · ${summary.suspected} 条疑似事件 · ${summary.pending} 条待复核",
            color = palette.textPrimary)
        Text("有效主线跟车时间 %.1f 秒".format(summary.eligibleMs / 1000.0), color = palette.textSecondary)
        summary.feedback.forEach { (verdict, count) -> Text("${verdict.labelZh} · $count 条", color = palette.textSecondary) }
        if (summary.currentRate != null && summary.priorRate != null) {
            Text("每 10 分钟有效跟车 · 本周 %.1f 条 · 上周 %.1f 条".format(summary.currentRate, summary.priorRate),
                color = palette.textPrimary)
        } else {
            Text("样本不足，趋势待观察。每期比较需要至少两段回放和三分钟有效跟车。",
                color = palette.textSecondary)
        }
        Text(
            if (summary.confirmedExample) "本周练习 · 回看一条已认可记录，找出间距开始缩短和提示出现的时刻。"
            else "本周练习 · 选一条事件核对前车、车速和净间距。",
            color = palette.textSecondary,
        )
    }
}
