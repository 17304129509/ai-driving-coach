package com.yujian.drive.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.yujian.core.domain.model.EventType
import com.yujian.core.domain.model.RoadScene
import com.yujian.drive.ui.theme.LocalYujianPalette

fun eventColor(type: EventType): Color = when (type) {
    EventType.HARSH_BRAKE -> Color(0xFFFF6F61)
    EventType.TAILGATING -> Color(0xFFF2B544)
    EventType.HARSH_CORNER -> Color(0xFFB79CFF)
    EventType.LANE_DEPARTURE -> Color(0xFF5BD6AE)
    EventType.HARSH_ACCEL -> Color(0xFF7EB8FF)
}

fun eventIcon(type: EventType): ImageVector = when (type) {
    EventType.HARSH_BRAKE -> Icons.Rounded.Speed
    EventType.TAILGATING -> Icons.Rounded.DirectionsCar
    EventType.HARSH_CORNER -> Icons.Rounded.TurnRight
    EventType.LANE_DEPARTURE -> Icons.Rounded.AltRoute
    EventType.HARSH_ACCEL -> Icons.Rounded.TrendingUp
}

fun eventIconFallback(): ImageVector = Icons.Rounded.WarningAmber

fun sceneColor(scene: RoadScene): Color = when (scene) {
    RoadScene.HIGHWAY -> Color(0xFF7EB8FF)
    RoadScene.URBAN -> Color(0xFF9AA6B5)
    RoadScene.RAMP -> Color(0xFFF2B544)
    RoadScene.INTERSECTION -> Color(0xFFFF6F61)
    RoadScene.CONGESTION -> Color(0xFFB79CFF)
    RoadScene.PARKING -> Color(0xFF6F7A88)
    RoadScene.UNKNOWN -> Color(0xFF4A5563)
}

@Suppress("unused")
private val paletteAnchor = LocalYujianPalette
