package com.yujian.drive.ui

import com.yujian.core.domain.model.TripSource

/**
 * Single user-facing vocabulary for trip sources.
 *
 * The persistence enum keeps its historical names (PREVIEW / IMPORTED /
 * PUBLIC_REPLAY) so existing data stays readable. Only the presentation is
 * unified here.
 */
fun TripSource.sourceLabel(): String = when (this) {
    TripSource.REAL -> "真实采集"
    TripSource.DEMO -> "模拟数据"
    TripSource.PREVIEW -> "模拟驾驶"
    TripSource.IMPORTED -> "导入回放"
    TripSource.PUBLIC_REPLAY -> "导入回放"
}

/** Detail-level label that keeps public replay distinguishable from other imports. */
fun TripSource.sourceDetailLabel(): String = when (this) {
    TripSource.PUBLIC_REPLAY -> "导入回放 · 公开回放"
    else -> sourceLabel()
}

/** A preview is shown, never counted as real driving. */
fun TripSource.countsAsReal(): Boolean = this == TripSource.REAL

fun TripSource.isPreview(): Boolean = this == TripSource.PREVIEW

fun TripSource.isImport(): Boolean = this == TripSource.IMPORTED || this == TripSource.PUBLIC_REPLAY

fun TripSource.isSimulation(): Boolean = this == TripSource.PREVIEW || this == TripSource.DEMO

val TripSource.nonCountingNote: String?
    get() = if (this == TripSource.PREVIEW) "预览，不计入统计" else null

/** Labels allowed in the statistics source switch. */
val statsSourceOptions: List<Pair<TripSource, String>> = listOf(
    TripSource.REAL to TripSource.REAL.sourceLabel(),
    TripSource.DEMO to TripSource.DEMO.sourceLabel(),
    TripSource.PUBLIC_REPLAY to TripSource.PUBLIC_REPLAY.sourceLabel(),
)
