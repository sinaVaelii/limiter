package com.limiter.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Three distinct user-selectable application themes:
 * 1. MATRIX: Terminal phosphor green on pitch black.
 * 2. CYBERPUNK: High-tech neon cyan and magenta pink on deep cyber-violet.
 * 3. DARK: Clean minimalist OLED pure black and subtle steel/white.
 */
enum class AppTheme {
    DARK,
    MATRIX,
    CYBERPUNK
}

// 1. Matrix Theme (Green Terminal)
private val MatrixColorScheme = darkColorScheme(
    primary = Color(0xFF00FF66),
    onPrimary = Color(0xFF001F0A),
    primaryContainer = Color(0xFF003814),
    onPrimaryContainer = Color(0xFF66FF99),
    secondary = Color(0xFF76FF03),
    onSecondary = Color(0xFF102000),
    secondaryContainer = Color(0xFF1B3800),
    onSecondaryContainer = Color(0xFFB8FF7A),
    tertiary = Color(0xFF00E676),
    onTertiary = Color(0xFF00210E),
    background = Color(0xFF060B08),
    onBackground = Color(0xFFC7F9D4),
    surface = Color(0xFF0D140F),
    onSurface = Color(0xFFE0FBE6),
    surfaceVariant = Color(0xFF142419),
    onSurfaceVariant = Color(0xFFA0C6AB),
    outline = Color(0xFF00FF66).copy(alpha = 0.4f),
    error = Color(0xFFFF3344),
    onError = Color(0xFF370007),
    errorContainer = Color(0xFF4A000A),
    onErrorContainer = Color(0xFFFFB3B8)
)

// 2. Cyberpunk Theme (Neon Cyan & Pink on Deep Night)
private val CyberpunkColorScheme = darkColorScheme(
    primary = Color(0xFF00F0FF),
    onPrimary = Color(0xFF00222B),
    primaryContainer = Color(0xFF003E4D),
    onPrimaryContainer = Color(0xFF70F7FF),
    secondary = Color(0xFFFF0055),
    onSecondary = Color(0xFF380010),
    secondaryContainer = Color(0xFF5C001E),
    onSecondaryContainer = Color(0xFFFF80AA),
    tertiary = Color(0xFFFFD600),
    onTertiary = Color(0xFF262000),
    background = Color(0xFF0A0915),
    onBackground = Color(0xFFF2F0FF),
    surface = Color(0xFF121024),
    onSurface = Color(0xFFEAE8FF),
    surfaceVariant = Color(0xFF1C1936),
    onSurfaceVariant = Color(0xFFB5B0D6),
    outline = Color(0xFF00F0FF).copy(alpha = 0.45f),
    error = Color(0xFFFF3838),
    onError = Color(0xFF3E0000),
    errorContainer = Color(0xFF540000),
    onErrorContainer = Color(0xFFFFB4A9)
)

// 3. Dark Theme (Minimalist Pure Black OLED)
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFB3C5FF),
    onPrimary = Color(0xFF142C60),
    primaryContainer = Color(0xFF2C4378),
    onPrimaryContainer = Color(0xFFDBE2FF),
    secondary = Color(0xFFCBC4CE),
    onSecondary = Color(0xFF332D37),
    secondaryContainer = Color(0xFF4A434E),
    onSecondaryContainer = Color(0xFFE8E0EC),
    tertiary = Color(0xFFE5BDE6),
    onTertiary = Color(0xFF442749),
    background = Color(0xFF000000),
    onBackground = Color(0xFFE4E4E6),
    surface = Color(0xFF121214),
    onSurface = Color(0xFFE4E4E6),
    surfaceVariant = Color(0xFF1F1F24),
    onSurfaceVariant = Color(0xFFA6A6B0),
    outline = Color(0xFF44444C),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

@Composable
fun LimiterTheme(
    appTheme: AppTheme = AppTheme.MATRIX,
    content: @Composable () -> Unit
) {
    val colorScheme: ColorScheme = when (appTheme) {
        AppTheme.MATRIX -> MatrixColorScheme
        AppTheme.CYBERPUNK -> CyberpunkColorScheme
        AppTheme.DARK -> DarkColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
