package com.yujian.drive.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yujian.core.domain.model.QuietMode
import com.yujian.drive.camera.VideoRecordingProfile
import com.yujian.drive.ui.components.Pill
import com.yujian.drive.ui.theme.LocalYujianPalette

/**
 * Reusable settings building blocks owned by role 1.
 *
 * The old "我的 / 设置" screen used to live in this file. The bottom "我的"
 * destination is now [com.yujian.drive.ui.screens.profile.ProfileScreen]; this
 * file deliberately no longer exposes a page entry so the old page cannot be
 * mounted by navigation again.
 */

@Composable
internal fun GroupLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = LocalYujianPalette.current.textTertiary,
        modifier = Modifier
            .padding(start = 4.dp, top = 6.dp)
            .semantics { heading() },
    )
}

@Composable
internal fun SubGroupLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = LocalYujianPalette.current.textSecondary,
        modifier = Modifier
            .padding(start = 4.dp, top = 4.dp)
            .semantics { heading() },
    )
}

@Composable
internal fun QuietModeSelector(
    selected: QuietMode,
    enabled: Boolean,
    onSelect: (QuietMode) -> Unit,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surfaceSunken)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        QuietMode.entries.forEach { mode ->
            val selectedMode = selected == mode
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (selectedMode) palette.accent else Color.Transparent)
                    .selectable(
                        selected = selectedMode,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(mode) },
                    )
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = mode.labelZh,
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        !enabled -> palette.textTertiary
                        selectedMode -> Color(0xFF201607)
                        else -> palette.textSecondary
                    },
                    fontWeight = if (selectedMode) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
internal fun VideoQualityProfileSelector(
    selected: VideoRecordingProfile,
    enabled: Boolean,
    onSelect: (VideoRecordingProfile) -> Unit,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(palette.surfaceSunken)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        VideoRecordingProfile.entries.forEach { profile ->
            val isSelected = selected == profile
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (isSelected) palette.accent else Color.Transparent)
                    .selectable(
                        selected = isSelected,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { onSelect(profile) },
                    )
                    .padding(vertical = 9.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = profile.labelZh,
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        !enabled -> palette.textTertiary
                        isSelected -> Color(0xFF201607)
                        else -> palette.textSecondary
                    },
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                )
                Text(
                    text = profile.shortSpec,
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        !enabled -> palette.textTertiary.copy(alpha = 0.7f)
                        isSelected -> Color(0xFF201607).copy(alpha = 0.8f)
                        else -> palette.textTertiary
                    },
                )
            }
        }
    }
}

@Composable
internal fun SettingSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon, if (enabled) palette.accent else palette.textTertiary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) palette.textPrimary else palette.textSecondary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = title },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF201607),
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textSecondary,
                uncheckedTrackColor = palette.surfaceSunken,
            ),
        )
    }
}

@Composable
internal fun PermissionRow(
    icon: ImageVector,
    title: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.textPrimary)
        }
        Pill(
            text = if (granted) "已开启" else "去开启",
            color = if (granted) palette.positive else palette.accent,
            background = if (granted) palette.positiveSoft else palette.accentSoft,
        )
    }
}

@Composable
internal fun SettingActionRow(
    icon: ImageVector,
    title: String,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalYujianPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingIcon(
            icon = icon,
            color = when {
                !enabled -> palette.textTertiary
                danger -> palette.negative
                else -> palette.accent
            },
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = when {
                    !enabled -> palette.textTertiary
                    danger -> palette.negative
                    else -> palette.textPrimary
                },
            )
        }
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = if (enabled) palette.textTertiary else palette.textTertiary.copy(alpha = 0.4f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SettingIcon(icon: ImageVector, color: Color = LocalYujianPalette.current.accent) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(17.dp))
    }
}
