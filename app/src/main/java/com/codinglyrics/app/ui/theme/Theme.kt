package com.codinglyrics.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val CodingLyricsColors = darkColorScheme(
    primary = Color(0xFF82AAFF),
    onPrimary = Color(0xFF06101F),
    primaryContainer = Color(0xFF1B2B4A),
    onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFFC792EA),
    onSecondary = Color(0xFF1B0F24),
    tertiary = Color(0xFFC3E88D),
    onTertiary = Color(0xFF0C1A06),
    background = Color(0xFF07090D),
    onBackground = Color(0xFFD6DEEB),
    surface = Color(0xFF0F131B),
    onSurface = Color(0xFFD6DEEB),
    surfaceVariant = Color(0xFF161C27),
    onSurfaceVariant = Color(0xFF9AA7BD),
    outline = Color(0xFF2A3445),
    outlineVariant = Color(0xFF1D2532),
    error = Color(0xFFFF6B81),
    onError = Color(0xFF2B0006)
)

@Composable
fun CodingLyricsTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CodingLyricsColors,
        content = content
    )
}
