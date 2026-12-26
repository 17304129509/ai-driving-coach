package com.yujian.drive.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.yujian.core.data.repository.ReplaySummary
import com.yujian.core.domain.model.TripSource
import com.yujian.drive.ui.sourceLabel
import com.yujian.drive.ui.statsSourceOptions
import com.yujian.drive.ui.theme.LocalYujianPalette

@Composable
fun StatsSources(selected: TripSource, onSelect: (TripSource) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        statsSourceOptions.forEach { (source, _) ->
            FilterChip(
                selected = selected == source,
                onClick = { onSelect(source) },
                label = { Text(source.sourceLabel()) },
            )
        }
    }
}

@Composable
fun ReplayStats(summary: ReplaySummary) {
    val palette = LocalYujianPalette.current
    YujianCard {
        Text(
            text = "导入回放 · 本周",
            style = MaterialTheme.typography.titleMedium,
            color = palette.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Text("${summary.trips} 段 · ${summary.suspected} 条疑似事件 · ${summary.pending} 条待复核",
            color = palette.textPrimary)
        Text("有效主线跟车时间 %.1f 秒".format(summary.eligibleMs / 1000.0), color = palette.textSecondary)
        summary.feedback.forEach { (verdict, count) -> Text("${verdict.labelZh} · $count 条", color = palette.textSecondary) }
        if (summary.currentRate != null && summary.priorRate != null) {
            Text("每 10 分钟有效跟车 · 本周 %.1f 条 · 上周 %.1f 条".format(summary.currentRate, summary.priorRate),
                color = palette.textPrimary)
        }
    }
}
