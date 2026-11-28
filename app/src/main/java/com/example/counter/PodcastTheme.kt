package com.example.counter

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

private val LightColors = lightColorScheme(
    primary = Color(0xFF006B62), onPrimary = Color.White,
    primaryContainer = Color(0xFFD4EEE6), onPrimaryContainer = Color(0xFF073D36),
    secondary = Color(0xFF48645E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0EBE4), onSecondaryContainer = Color(0xFF233C35),
    tertiary = Color(0xFF55647A),
    background = Color(0xFFFAFAF6), onBackground = Color(0xFF1A2826),
    surface = Color(0xFFFAFAF6), onSurface = Color(0xFF1A2826),
    surfaceVariant = Color(0xFFE6EBE5), onSurfaceVariant = Color(0xFF50615B),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F3ED),
    surfaceContainer = Color(0xFFEBEFE8), surfaceContainerHigh = Color(0xFFE5EAE3),
    surfaceContainerHighest = Color(0xFFDFE5DE),
    outline = Color(0xFF73827C), outlineVariant = Color(0xFFD4DDD5),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8AD6C4), onPrimary = Color(0xFF003A32),
    primaryContainer = Color(0xFF164D43), onPrimaryContainer = Color(0xFFC5F1E5),
    secondary = Color(0xFFB1CEC0), onSecondary = Color(0xFF1E352B),
    secondaryContainer = Color(0xFF263D34), onSecondaryContainer = Color(0xFFD8ECE0),
    tertiary = Color(0xFFB9C8DF),
    background = Color(0xFF111A19), onBackground = Color(0xFFE3EBE3),
    surface = Color(0xFF111A19), onSurface = Color(0xFFE3EBE3),
    surfaceVariant = Color(0xFF28352F), onSurfaceVariant = Color(0xFFB4C4BA),
    surfaceContainerLowest = Color(0xFF0B1412),
    surfaceContainerLow = Color(0xFF17221E), surfaceContainer = Color(0xFF1D2824),
    surfaceContainerHigh = Color(0xFF27332D), surfaceContainerHighest = Color(0xFF313E37),
    outline = Color(0xFF82958A), outlineVariant = Color(0xFF35483D),
)

@Composable
internal fun PodcastTheme(content: @Composable () -> Unit) {
    val type = Typography()
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = type.copy(
            headlineMedium = type.headlineMedium.copy(fontWeight = FontWeight.Bold),
            titleMedium = type.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            titleSmall = type.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        ),
        content = content,
    )
}
