package com.yujian.drive.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

@Immutable
data class YujianPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceSunken: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accent: Color,
    val accentSoft: Color,
    val positive: Color,
    val positiveSoft: Color,
    val negative: Color,
    val negativeSoft: Color,
    val warning: Color,
    val hairline: Color,
    val scrim: Color,
)

private val DarkPalette = YujianPalette(
    isDark = true,
    background = Ink,
    surface = Surface,
    surfaceElevated = SurfaceHigh,
    surfaceSunken = Color(0xFF0F141C),
    textPrimary = Color(0xFFF3F5F7),
    textSecondary = Mist,
    textTertiary = Color(0xFF687382),
    accent = Amber,
    accentSoft = Color(0x33F2B544),
    positive = Jade,
    positiveSoft = Color(0x2E5BD6AE),
    negative = Coral,
    negativeSoft = Color(0x2EFF6F61),
    warning = Amber,
    hairline = Hairline,
    scrim = Color(0xCC000000),
)

private val LightPalette = YujianPalette(
    isDark = false,
    background = LightBackground,
    surface = LightSurface,
    surfaceElevated = Color(0xFFFFFCF5),
    surfaceSunken = Color(0xFFEFEAE0),
    textPrimary = PaperInk,
    textSecondary = LightMuted,
    textTertiary = Color(0xFF9A9284),
    accent = Color(0xFFB07412),
    accentSoft = Color(0x26C98A1E),
    positive = Color(0xFF1C7A5E),
    positiveSoft = Color(0x1F1C7A5E),
    negative = Color(0xFFB94335),
    negativeSoft = Color(0x1FB94335),
    warning = Color(0xFFB07412),
    hairline = LightHairline,
    scrim = Color(0x66000000),
)

val LocalYujianPalette = staticCompositionLocalOf { DarkPalette }

val YujianPalette.isDarkTheme: Boolean get() = isDark

private val DarkScheme = darkColorScheme(
    primary = Amber,
    onPrimary = Ink,
    primaryContainer = AmberDeep,
    onPrimaryContainer = Paper,
    secondary = Jade,
    onSecondary = Ink,
    tertiary = Coral,
    background = Ink,
    onBackground = Color(0xFFF3F5F7),
    surface = Surface,
    onSurface = Color(0xFFF3F5F7),
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = Mist,
    outline = Hairline,
    outlineVariant = Color(0xFF202A36),
    error = Coral,
    onError = Ink,
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFFB07412),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF7DFB0),
    onPrimaryContainer = Color(0xFF3A2600),
    secondary = Color(0xFF1C7A5E),
    onSecondary = Color.White,
    tertiary = Color(0xFFB94335),
    background = LightBackground,
    onBackground = PaperInk,
    surface = LightSurface,
    onSurface = PaperInk,
    surfaceVariant = LightSurfaceHigh,
    onSurfaceVariant = LightMuted,
    outline = LightHairline,
    outlineVariant = Color(0xFFEAE3D6),
    error = Color(0xFFB94335),
    onError = Color.White,
)

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun YujianTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalYujianPalette provides palette) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = YujianTypography,
            content = content,
        )
    }
}
