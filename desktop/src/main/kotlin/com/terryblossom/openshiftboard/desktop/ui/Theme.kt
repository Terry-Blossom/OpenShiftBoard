package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1565C0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E7FF),
    onPrimaryContainer = Color(0xFF0B2B57),
    secondary = Color(0xFF00796B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFEFE9),
    onSecondaryContainer = Color(0xFF00332D),
    tertiary = Color(0xFFEF6C00),
    onTertiary = Color.White,
    background = Color(0xFFF5F7FB),
    onBackground = Color(0xFF17202B),
    surface = Color.White,
    onSurface = Color(0xFF17202B),
    surfaceVariant = Color(0xFFEDF2F8),
    onSurfaceVariant = Color(0xFF51606F),
    outline = Color(0xFFB4C0CE),
    outlineVariant = Color(0xFFDCE4ED),
    error = Color(0xFFC62828),
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9CC7FF),
    onPrimary = Color(0xFF003062),
    primaryContainer = Color(0xFF174B86),
    onPrimaryContainer = Color(0xFFD6E7FF),
    secondary = Color(0xFF7FD8CB),
    onSecondary = Color(0xFF00382F),
    secondaryContainer = Color(0xFF1F514A),
    onSecondaryContainer = Color(0xFFCFEFE9),
    tertiary = Color(0xFFFFB77C),
    onTertiary = Color(0xFF4A2800),
    background = Color(0xFF0F1720),
    onBackground = Color(0xFFE2E8F0),
    surface = Color(0xFF18222E),
    onSurface = Color(0xFFE2E8F0),
    surfaceVariant = Color(0xFF223041),
    onSurfaceVariant = Color(0xFFB8C5D3),
    outline = Color(0xFF6B7C8F),
    outlineVariant = Color(0xFF334255),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

@Composable
fun OpenShiftBoardTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
