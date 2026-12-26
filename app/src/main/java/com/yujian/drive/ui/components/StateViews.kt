package com.yujian.drive.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yujian.drive.ui.theme.LocalYujianPalette

/** Shared loading placeholder used by tabs and detail pages. */
@Composable
fun LoadingState(
    modifier: Modifier = Modifier,
    text: String = "正在加载…",
) {
    val palette = LocalYujianPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(24.dp),
            strokeWidth = 2.dp,
            color = palette.accent,
        )
        Spacer(Modifier.height(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
    }
}

/** Shared failure state. It always exposes a retry action; it never renders a zero placeholder. */
@Composable
fun ErrorState(
    title: String,
    detail: String? = null,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryLabel: String = "重试",
) {
    val palette = LocalYujianPalette.current
    YujianCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(palette.negativeSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.ErrorOutline, null, tint = palette.negative, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                detail?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                }
                Spacer(Modifier.height(12.dp))
                GhostActionButton(text = retryLabel, onClick = onRetry, enabled = true)
            }
        }
    }
}

/** Shared no-permission / degraded state with a clear recovery entry. */
@Composable
fun PermissionState(
    title: String,
    detail: String? = null,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.Lock,
    color: Color = LocalYujianPalette.current.accent,
) {
    val palette = LocalYujianPalette.current
    YujianCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = color, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                detail?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
                }
                Spacer(Modifier.height(12.dp))
                GhostActionButton(text = actionLabel, onClick = onAction)
            }
        }
    }
}

/** Compact placeholder shown while a page-level state is still loading, without announcing zeros. */
@Composable
fun LoadingCard(
    modifier: Modifier = Modifier,
    text: String = "正在读取本机数据…",
) {
    val palette = LocalYujianPalette.current
    YujianCard(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = palette.accent,
            )
            Spacer(Modifier.width(10.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
        }
    }
}

/** Small readable badge for sources that are not counted as real driving. */
@Composable
fun NonCountingBadge(text: String, modifier: Modifier = Modifier) {
    val palette = LocalYujianPalette.current
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = palette.accent,
        textAlign = TextAlign.Center,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(palette.accentSoft)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}
