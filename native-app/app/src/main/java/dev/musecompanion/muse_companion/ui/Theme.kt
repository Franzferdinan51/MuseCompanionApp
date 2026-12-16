package dev.musecompanion.muse_companion.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Port of muse_theme.dart — the exact palette of the Flutter build:
 * Meta-blue primary, deep-blue accent, ink backdrop, night surfaces,
 * mist light surfaces.
 */
val MuseIndigo = Color(0xFF1877F2)
val MuseIndigoDeep = Color(0xFF0A3F86)
val MuseGold = Color(0xFF1877F2)
val MuseInk = Color(0xFF07101C)
val MuseNight = Color(0xFF0C1828)
val MuseCardDark = Color(0xFF14305A)
val MuseMist = Color(0xFFF4F8FF)
val MuseInputDark = Color(0xFF13233C)
val MuseLavender = Color(0xFFA9C3F5)
val MuseIndigoLight = Color(0xFFA9C3F5)

private val DarkColors = darkColorScheme(
    primary = MuseIndigo,
    onPrimary = Color.White,
    secondary = MuseGold,
    onSecondary = Color(0xFF06182E),
    background = MuseInk,
    onBackground = MuseMist,
    surface = MuseNight,
    onSurface = MuseMist,
    surfaceVariant = MuseCardDark,
    onSurfaceVariant = Color(0xFFC9D9F2),
)

private val LightColors = lightColorScheme(
    primary = MuseIndigo,
    onPrimary = Color.White,
    secondary = MuseGold,
    background = MuseMist,
    onBackground = Color(0xFF10233D),
    surface = Color.White,
    onSurface = Color(0xFF10233D),
    surfaceVariant = Color(0xFFDCE9FB),
    onSurfaceVariant = Color(0xFF44597A),
)

@Composable
fun MuseTheme(themeSetting: String?, content: @Composable () -> Unit) {
    // The glossy backdrop is dark in both Flutter themes and every
    // screen renders over it, so the port defaults to the dark palette
    // unless the user explicitly picks the light theme in Settings.
    val dark = themeSetting != "light"
    val scheme = if (dark) DarkColors else LightColors
    MaterialTheme(
        colorScheme = scheme,
    ) {
        // Material3 does not seed LocalContentColor from the scheme;
        // without this, plain Text() renders black on the dark
        // backdrop. Mirror the Flutter theme's on-background color.
        androidx.compose.runtime.CompositionLocalProvider(
            LocalContentColor provides scheme.onBackground,
            content = content,
        )
    }
}
