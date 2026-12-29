package com.terryblossom.openshiftboard.ui.theme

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
    surfaceTint = Color(0xFF1565C0),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFDCE4ED),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFD),
    surfaceContainer = Color(0xFFF1F5FA),
    surfaceContainerHigh = Color(0xFFEAF0F6),
    surfaceContainerHighest = Color(0xFFE3EAF2),
    inverseSurface = Color(0xFF26313D),
    inverseOnSurface = Color(0xFFF0F4F8),
    inversePrimary = Color(0xFF9CC7FF),
    scrim = Color(0xFF000000),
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
    surfaceTint = Color(0xFF9CC7FF),
    surfaceBright = Color(0xFF2A3644),
    surfaceDim = Color(0xFF0B121A),
    surfaceContainerLowest = Color(0xFF0A1017),
    surfaceContainerLow = Color(0xFF131C26),
    surfaceContainer = Color(0xFF1B2632),
    surfaceContainerHigh = Color(0xFF24313F),
    surfaceContainerHighest = Color(0xFF2E3C4C),
    inverseSurface = Color(0xFFE2E8F0),
    inverseOnSurface = Color(0xFF1B2632),
    inversePrimary = Color(0xFF1565C0),
    scrim = Color(0xFF000000),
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
