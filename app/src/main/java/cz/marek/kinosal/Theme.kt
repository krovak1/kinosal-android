package cz.marek.kinosal

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

// Paleta převzatá z TV Watch (tmavý režim)
val AccentDark = Color(0xFF4C8DFF)
val BgDark = Color(0xFF0E1320)
val Surface1Dark = Color(0xFF161C2D)
val Surface2Dark = Color(0xFF1F2740)
val DimDark = Color(0xFF8A93AB)
val Ok = Color(0xFF3DDC84)
val Bad = Color(0xFFFF5C5C)
val Star = Color(0xFFFFC107)

private val DarkScheme = darkColorScheme(
    primary = AccentDark,
    onPrimary = Color.White,
    background = BgDark,
    onBackground = Color(0xFFE8ECF6),
    surface = Surface1Dark,
    onSurface = Color(0xFFE8ECF6),
    surfaceVariant = Surface2Dark,
    onSurfaceVariant = DimDark,
    secondaryContainer = Color(0xFF28365C),
    onSecondaryContainer = Color.White,
    surfaceContainer = Surface1Dark,
    surfaceContainerHigh = Surface2Dark,
    surfaceContainerLow = Surface1Dark,
    error = Bad,
)

// Světlý režim – stejná modrá, světlé plochy
private val LightScheme = lightColorScheme(
    primary = Color(0xFF2F6FE4),
    onPrimary = Color.White,
    background = Color(0xFFF3F5FA),
    onBackground = Color(0xFF141A2A),
    surface = Color.White,
    onSurface = Color(0xFF141A2A),
    surfaceVariant = Color(0xFFE4E9F3),
    onSurfaceVariant = Color(0xFF5B6478),
    secondaryContainer = Color(0xFFD5E1FA),
    onSecondaryContainer = Color(0xFF0E1A3A),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEDF1F8),
    surfaceContainerLow = Color.White,
    error = Color(0xFFD93B3B),
)

/** Tlumená barva textu (Dim z TV Watch). */
val Dim: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** Druhá plocha (Surface2 z TV Watch). */
val Surface2: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceVariant

val Accent: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary

@Composable
fun isDark(mode: String): Boolean = when (mode) {
    "dark" -> true
    "light" -> false
    else -> isSystemInDarkTheme()
}

@Composable
fun KinoTheme(mode: String, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isDark(mode)) DarkScheme else LightScheme, content = content)
}
