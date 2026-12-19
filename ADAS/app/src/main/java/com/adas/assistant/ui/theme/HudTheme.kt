package com.adas.assistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object HudColors {
    val Background = Color(0xFF06090F)
    val SurfaceGlass = Color(0xC90B1320)
    val SurfaceElevated = Color(0xE0111B2E)
    val BorderSubtle = Color(0x4700E5FF)
    val BorderMuted = Color(0x33FFFFFF)
    val CyanAccent = Color(0xFF00E5FF)
    val EmeraldOk = Color(0xFF00E676)
    val YellowCaution = Color(0xFFFFD600)
    val AmberWarn = Color(0xFFFFB300)
    val CrimsonAlert = Color(0xFFFF3D57)
    val AdjacentLaneNeutral = Color(0xFF94A3B8)
    val TextPrimary = Color(0xFFF3F7FC)
    val TextSecondary = Color(0xFF9CB0C9)
}

private val AdasDarkColorScheme = darkColorScheme(
    primary = HudColors.CyanAccent,
    onPrimary = Color(0xFF001F26),
    secondary = HudColors.EmeraldOk,
    background = HudColors.Background,
    surface = HudColors.SurfaceElevated,
    onBackground = HudColors.TextPrimary,
    onSurface = HudColors.TextPrimary,
    error = HudColors.CrimsonAlert
)

@Composable
fun AdasHudTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AdasDarkColorScheme,
        content = content
    )
}
