package com.shadowquest.pedsstudio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkPalette = darkColorScheme(
    primary = Color(0xFF9B7BFF),
    onPrimary = Color(0xFF100C1F),
    secondary = Color(0xFF38D399),
    background = Color(0xFF0D0C14),
    onBackground = Color(0xFFF3F1FF),
    surface = Color(0xFF171524),
    onSurface = Color(0xFFF3F1FF),
    surfaceVariant = Color(0xFF211E33),
    onSurfaceVariant = Color(0xFFA59EC4),
    error = Color(0xFFF87171)
)

@Composable
fun PedsStudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkPalette,
        content = content
    )
}
