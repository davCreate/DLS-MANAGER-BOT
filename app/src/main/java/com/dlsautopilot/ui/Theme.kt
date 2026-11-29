package com.dlsautopilot.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Palette {
    val Bg = Color(0xFF0B0F14)
    val Surface = Color(0xFF131A22)
    val SurfaceHi = Color(0xFF1B2530)
    val Green = Color(0xFF00E5A8)
    val Cyan = Color(0xFF22D3EE)
    val Amber = Color(0xFFFFB020)
    val Red = Color(0xFFFF4D5E)
    val Text = Color(0xFFE6EDF3)
    val Muted = Color(0xFF8B98A5)
}

private val Scheme = darkColorScheme(
    primary = Palette.Green,
    onPrimary = Color(0xFF00281D),
    secondary = Palette.Cyan,
    onSecondary = Color(0xFF00232A),
    background = Palette.Bg,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.SurfaceHi,
    onSurfaceVariant = Palette.Muted,
    error = Palette.Red,
)

@Composable
fun DlsTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Scheme, content = content)
