package com.medyastudyosu.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val StudioBg = Color(0xFF0B0F19)
val StudioSurface = Color(0xFF111827)
val StudioCard = Color(0xFF151D2E)
val StudioBorder = Color(0xFF253149)
val StudioAccent = Color(0xFF6366F1)
val StudioAccentLight = Color(0xFF818CF8)
val StudioCyan = Color(0xFF06B6D4)
val StudioGreen = Color(0xFF10B981)
val StudioAmber = Color(0xFFF59E0B)
val StudioRed = Color(0xFFEF4444)
val StudioText = Color(0xFFEEF2FF)
val StudioMuted = Color(0xFF94A3B8)

private val StudioColors = darkColorScheme(
    primary = StudioAccent,
    onPrimary = Color.White,
    secondary = StudioCyan,
    background = StudioBg,
    onBackground = StudioText,
    surface = StudioSurface,
    onSurface = StudioText,
    surfaceVariant = StudioCard,
    onSurfaceVariant = StudioMuted,
    outline = StudioBorder,
    error = StudioRed,
)

@Composable
fun MedyaStudyosuTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = StudioColors, content = content)
}
