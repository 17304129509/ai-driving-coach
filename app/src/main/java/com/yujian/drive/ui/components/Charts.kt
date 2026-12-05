package com.yujian.drive.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yujian.core.domain.model.DrivingEvent
import com.yujian.core.domain.model.RoadScene
import com.yujian.core.domain.model.RoutePoint
import com.yujian.core.domain.model.SceneSegment
import com.yujian.drive.ui.theme.LocalYujianPalette
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Composable
fun ProgressRing(
    progress: Float,
    modifier: Modifier = Modifier.size(112.dp),
    strokeWidth: Dp = 10.dp,
    color: Color = LocalYujianPalette.current.accent,
    trackColor: Color = LocalYujianPalette.current.surfaceSunken,
    content: @Composable () -> Unit = {},
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = strokeWidth.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke),
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 360f * progress.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        content()
    }
}

@Composable
fun Sparkline(
    values: List<Double>,
    modifier: Modifier = Modifier,
    color: Color = LocalYujianPalette.current.accent,
    fill: Boolean = true,
) {
    val palette = LocalYujianPalette.current
    Canvas(modifier = modifier) {
        if (values.isEmpty()) {
            drawLine(palette.hairline, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2f)
            return@Canvas
        }
        val maxValue = values.max()
        val minValue = values.min()
        val range = (maxValue - minValue).takeIf { abs(it) > 1e-6 } ?: 1.0
        val stepX = if (values.size == 1) 0f else size.width / (values.size - 1)
        val points = values.mapIndexed { index, value ->
            Offset(
                x = index * stepX,
                y = size.height - ((value - minValue) / range * size.height * 0.78 + size.height * 0.11).toFloat(),
            )
        }
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (index in 1 until points.size) {
                val previous = points[index - 1]
                val current = points[index]
                val controlX = (previous.x + current.x) / 2f
                cubicTo(controlX, previous.y, controlX, current.y, current.x, current.y)
            }
        }
        if (fill && points.size > 1) {
            val area = Path().apply {
                addPath(path)
                lineTo(points.last().x, size.height)
                lineTo(points.first().x, size.height)
                close()
            }
            drawPath(
                area,
                Brush.verticalGradient(
                    colors = listOf(color.copy(alpha = 0.28f), Color.Transparent),
                    startY = 0f,
                    endY = size.height,
                ),
            )
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawCircle(color, radius = 3.2.dp.toPx(), center = points.last())
        drawCircle(color.copy(alpha = 0.22f), radius = 7.dp.toPx(), center = points.last())
    }
}

/**
 * Stylised route map. We deliberately do not ship a map SDK: the shape of the drive
 * is enough context, and it keeps the app free of a third-party map key and network
 * dependency. The event dots use the same colour language as the event cards.
 */
@Composable
fun RouteCanvas(
    route: List<RoutePoint>,
    events: List<DrivingEvent>,
    modifier: Modifier = Modifier,
) {
    val palette = LocalYujianPalette.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .fillMaxSize()
            .background(palette.surfaceSunken),
    ) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(palette.surfaceSunken)
        // Instrument grid.
        val grid = palette.textPrimary.copy(alpha = 0.04f)
        var gx = 0f
        while (gx < size.width) {
            drawLine(grid, Offset(gx, 0f), Offset(gx, size.height), 1f)
            gx += 28.dp.toPx()
        }
        var gy = 0f
        while (gy < size.height) {
            drawLine(grid, Offset(0f, gy), Offset(size.width, gy), 1f)
            gy += 28.dp.toPx()
        }

        if (route.size < 2) {
            val horizon = size.height * 0.50f
            drawLine(
                color = palette.textTertiary.copy(alpha = 0.28f),
                start = Offset(0f, horizon),
                end = Offset(size.width, horizon),
                strokeWidth = 1.5.dp.toPx(),
            )
            repeat(5) { index ->
                val y = horizon + (size.height - horizon) * (index / 5f)
                drawCircle(
                    palette.accent.copy(alpha = 0.18f),
                    1.2.dp.toPx(),
                    Offset(size.width / 2, y),
                )
            }
            return@Canvas
        }

        val minLat = route.minOf { it.latitude }
        val maxLat = route.maxOf { it.latitude }
        val minLon = route.minOf { it.longitude }
        val maxLon = route.maxOf { it.longitude }
        val rangeLat = (maxLat - minLat).takeIf { abs(it) > 1e-9 } ?: 1e-5
        val rangeLon = (maxLon - minLon).takeIf { abs(it) > 1e-9 } ?: 1e-5
        val padding = 26.dp.toPx()
        val scale = min(
            (size.width - padding * 2) / rangeLon,
            (size.height - padding * 2) / rangeLat,
        )
        val offsetX = (size.width - rangeLon * scale) / 2
        val offsetY = (size.height - rangeLat * scale) / 2
        fun project(point: RoutePoint): Offset = Offset(
            x = (offsetX + (point.longitude - minLon) * scale).toFloat(),
            y = (size.height - offsetY - (point.latitude - minLat) * scale).toFloat(),
        )

        val points = route.map(::project)
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (index in 1 until points.size) {
                val previous = points[index - 1]
                val current = points[index]
                val midX = (previous.x + current.x) / 2f
                val midY = (previous.y + current.y) / 2f
                quadraticBezierTo(previous.x, previous.y, midX, midY)
            }
            lineTo(points.last().x, points.last().y)
        }
        drawPath(
            path,
            palette.background.copy(alpha = 0.55f),
            style = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path,
            Brush.horizontalGradient(listOf(palette.accent, palette.positive)),
            style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        events.forEach { event ->
            val nearest = route.minByOrNull { abs(it.timestampMillis - event.startMillis) } ?: return@forEach
            val point = project(nearest)
            val color = eventColor(event.type)
            drawCircle(color.copy(alpha = 0.22f), 8.dp.toPx(), point)
            drawCircle(color, 3.4.dp.toPx(), point)
        }

        drawCircle(palette.positive.copy(alpha = 0.25f), 9.dp.toPx(), points.first())
        drawCircle(palette.positive, 4.2.dp.toPx(), points.first())
        drawCircle(palette.accent.copy(alpha = 0.25f), 9.dp.toPx(), points.last())
        drawCircle(palette.accent, 4.2.dp.toPx(), points.last())
    }
        if (route.size < 2) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "等待轨迹",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.textSecondary,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "定位开启后，这里会画出这一段路",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textTertiary,
                )
            }
        }
    }
}

@Composable
fun SceneTimeline(
    segments: List<SceneSegment>,
    modifier: Modifier = Modifier,
) {
    val palette = LocalYujianPalette.current
    if (segments.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(CircleShape)
                .background(palette.surfaceSunken),
        )
        return
    }
    val total = segments.sumOf { max(1L, it.endMillis - it.startMillis) }.toFloat()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(CircleShape),
        ) {
            segments.forEach { segment ->
                val weight = max(1L, segment.endMillis - segment.startMillis).toFloat() / total
                Box(
                    modifier = Modifier
                        .weight(weight)
                        .height(10.dp)
                        .padding(horizontal = 0.5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(sceneColor(segment.scene)),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        val distinct = segments.distinctBy { it.scene }.take(4)
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)) {
            distinct.forEach { segment ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(sceneColor(segment.scene)),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = segment.scene.labelZh,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
fun SceneChip(scene: RoadScene, modifier: Modifier = Modifier) {
    val color = sceneColor(scene)
    Pill(
        text = scene.labelZh,
        modifier = modifier,
        color = color,
        background = color.copy(alpha = 0.13f),
    )
}

@Composable
fun MiniBars(
    values: List<Double>,
    modifier: Modifier = Modifier,
    color: Color = LocalYujianPalette.current.accent,
) {
    val palette = LocalYujianPalette.current
    Canvas(modifier = modifier) {
        if (values.isEmpty()) return@Canvas
        val maxValue = max(values.max(), 1e-6)
        val gap = size.width * 0.08f / values.size.coerceAtLeast(1)
        val barWidth = (size.width - gap * (values.size - 1)) / values.size
        values.forEachIndexed { index, value ->
            val barHeight = (value / maxValue * size.height).toFloat().coerceAtLeast(2f)
            drawRoundRect(
                color = if (index == values.lastIndex) color else palette.textSecondary.copy(alpha = 0.24f),
                topLeft = Offset(index * (barWidth + gap), size.height - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2.5f),
            )
        }
    }
}
