package com.yujian.drive.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.yujian.drive.ui.theme.LocalYujianPalette

@Composable
fun BrandMark(
    modifier: Modifier = Modifier,
    lineColor: Color = LocalYujianPalette.current.accent,
    dotColor: Color = LocalYujianPalette.current.positive,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.075f
        drawLine(
            color = lineColor,
            start = Offset(w * 0.20f, h * 0.88f),
            end = Offset(w * 0.46f, h * 0.30f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = lineColor,
            start = Offset(w * 0.80f, h * 0.88f),
            end = Offset(w * 0.54f, h * 0.30f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawCircle(dotColor, radius = w * 0.085f, center = Offset(w * 0.5f, h * 0.19f))
        drawLine(
            color = dotColor.copy(alpha = 0.45f),
            start = Offset(w * 0.42f, h * 0.25f),
            end = Offset(w * 0.58f, h * 0.25f),
            strokeWidth = stroke * 0.45f,
            cap = StrokeCap.Round,
        )
    }
}

/** The brand's signature horizon: a road at dusk, drawn without any bitmap assets. */
@Composable
fun RoadBackdrop(
    modifier: Modifier = Modifier,
    night: Boolean = true,
    accent: Color = LocalYujianPalette.current.accent,
) {
    val palette = LocalYujianPalette.current
    Canvas(modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val horizon = h * 0.46f
        val top = if (night) Color(0xFF070A0F) else Color(0xFFF3EBDD)
        val bottom = if (night) Color(0xFF101722) else Color(0xFFE4D9C7)
        drawRect(Brush.verticalGradient(listOf(top, bottom)))
        // Sun / moon glow.
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.35f), Color.Transparent),
                center = Offset(w * 0.72f, horizon * 0.72f),
                radius = w * 0.42f,
            ),
            radius = w * 0.42f,
            center = Offset(w * 0.72f, horizon * 0.72f),
        )
        drawCircle(
            color = accent.copy(alpha = 0.8f),
            radius = w * 0.045f,
            center = Offset(w * 0.72f, horizon * 0.72f),
        )
        // Horizon hairline.
        drawLine(
            color = palette.hairline.copy(alpha = 0.6f),
            start = Offset(0f, horizon),
            end = Offset(w, horizon),
            strokeWidth = 1f,
        )
        // Lane edges converging to the horizon.
        val vanish = Offset(w * 0.52f, horizon)
        drawLine(
            color = accent.copy(alpha = 0.55f),
            start = Offset(w * 0.02f, h * 1.05f),
            end = vanish,
            strokeWidth = w * 0.006f,
        )
        drawLine(
            color = accent.copy(alpha = 0.55f),
            start = Offset(w * 0.98f, h * 1.05f),
            end = vanish,
            strokeWidth = w * 0.006f,
        )
        // Dashed centre line.
        repeat(7) { index ->
            val t0 = index / 7f
            val t1 = t0 + 0.055f
            val start = Offset(
                w * (0.52f - 0.5f * t0),
                horizon + (h - horizon) * t0,
            )
            val end = Offset(
                w * (0.52f - 0.5f * t1),
                horizon + (h - horizon) * t1,
            )
            drawLine(
                color = palette.textPrimary.copy(alpha = 0.20f),
                start = start,
                end = end,
                strokeWidth = w * 0.005f,
                cap = StrokeCap.Round,
            )
        }
        // A faint grid suggests instrumentation, not a stock photo.
        val gridColor = palette.textPrimary.copy(alpha = if (night) 0.035f else 0.05f)
        repeat(6) { index ->
            val x = w * index / 5f
            drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
        }
        repeat(5) { index ->
            val y = h * index / 4f
            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        }
    }
}

@Composable
fun RecordingPulse(
    modifier: Modifier = Modifier,
    color: Color = LocalYujianPalette.current.negative,
) {
    Canvas(modifier.size(10.dp)) {
        drawCircle(color.copy(alpha = 0.25f), radius = size.minDimension / 2f)
        drawCircle(color, radius = size.minDimension / 4.5f)
    }
}

@Composable
fun ScoreArcBackdrop(modifier: Modifier = Modifier, color: Color, progress: Float) {
    Canvas(modifier.fillMaxSize()) {
        val stroke = Stroke(width = size.minDimension * 0.06f)
        drawArc(
            color = color.copy(alpha = 0.12f),
            startAngle = 150f,
            sweepAngle = 240f,
            useCenter = false,
            style = stroke,
            topLeft = Offset(size.width * 0.1f, size.height * 0.1f),
            size = androidx.compose.ui.geometry.Size(size.width * 0.8f, size.height * 0.8f),
        )
        drawArc(
            color = color,
            startAngle = 150f,
            sweepAngle = 240f * progress.coerceIn(0f, 1f),
            useCenter = false,
            style = Stroke(width = stroke.width, cap = StrokeCap.Round),
            topLeft = Offset(size.width * 0.1f, size.height * 0.1f),
            size = androidx.compose.ui.geometry.Size(size.width * 0.8f, size.height * 0.8f),
        )
    }
}

@Composable
fun GradientSurface(
    modifier: Modifier = Modifier,
    colors: List<Color>,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier.background(
            Brush.linearGradient(colors),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        ),
    ) { content() }
}


