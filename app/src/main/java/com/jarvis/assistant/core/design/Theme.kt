package com.jarvis.assistant.core.design

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class JarvisExtendedColors(
    val panelStroke: Color = SurfaceStroke,
    val cyanStroke: Color = ElectricCyan.copy(alpha = 0.42f),
    val blueGlow: Color = HolographicBlue.copy(alpha = 0.16f),
    val goldAccent: Color = MetallicGold,
    val goldMuted: Color = GoldMuted,
    val goldSurface: Color = GoldSurface,
    val statusStandby: Color = StatusStandby,
    val statusOffline: Color = StatusOffline,
    val statusAmber: Color = StatusAmber,
    val statusDanger: Color = StatusDanger,
    val statusComplete: Color = StatusComplete,
    val textMuted: Color = SlateMuted,
    val backgroundTop: Color = DeepNavy,
    val backgroundBottom: Color = VoidBlack,
)

val LocalJarvisColors = staticCompositionLocalOf { JarvisExtendedColors() }

private val JarvisDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = VoidBlack,
    primaryContainer = CyanDim,
    onPrimaryContainer = CyanSoft,
    secondary = HolographicBlue,
    onSecondary = VoidBlack,
    secondaryContainer = DeepHoloBlue,
    onSecondaryContainer = IceWhite,
    tertiary = MetallicGold,
    onTertiary = VoidBlack,
    tertiaryContainer = GoldSurface,
    onTertiaryContainer = MetallicGold,
    background = VoidBlack,
    onBackground = IceWhite,
    surface = DeepNavy,
    onSurface = IceWhite,
    surfaceVariant = PanelNavy,
    onSurfaceVariant = SlateMist,
    surfaceContainerLowest = VoidBlack,
    surfaceContainerLow = DeepNavy,
    surfaceContainer = PanelNavy,
    surfaceContainerHigh = PanelNavyElevated,
    surfaceContainerHighest = PanelNavyElevated,
    outline = SurfaceStroke,
    outlineVariant = SurfaceStroke.copy(alpha = 0.65f),
    error = StatusDanger,
    onError = VoidBlack,
)

object JarvisThemeTokens {
    val extended: JarvisExtendedColors
        @Composable get() = LocalJarvisColors.current
}

@Composable
fun JarvisTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalJarvisColors provides JarvisExtendedColors()) {
        MaterialTheme(
            colorScheme = JarvisDarkColorScheme,
            typography = JarvisTypography,
            shapes = JarvisShapes,
            content = content,
        )
    }
}
