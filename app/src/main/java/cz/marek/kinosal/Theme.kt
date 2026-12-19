package cz.marek.kinosal

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** Motivy jako TV Watch 4.0 (a Stahovač, Strážce, Čistič): Tmavý, Světlý, Mušle. */
class Pal(
    val key: String, val label: String, val dark: Boolean,
    val bg: Color, val side: Color, val surface: Color, val surface2: Color, val hover: Color, val border: Color,
    val text: Color, val muted: Color, val accent: Color, val accent2: Color, val ok: Color, val bad: Color, val sel: Color,
)

private fun c(h: Long) = Color(0xFF000000 or h)

val PALETTES = listOf(
    Pal("dark", "Tmavý", true, c(0x0D1014), c(0x11151A), c(0x161B21), c(0x1C222A), c(0x232A33), c(0x262D36),
        c(0xE8EBF0), c(0x8A94A3), c(0x14B8A6), c(0x0EA5E9), c(0x22C55E), c(0xEF4444), c(0x123A3A)),
    Pal("light", "Světlý", false, c(0xF3F5F8), c(0xFFFFFF), c(0xFFFFFF), c(0xF0F3F6), c(0xE8EDF2), c(0xDDE3EA),
        c(0x141A22), c(0x5F6B7A), c(0x0D9488), c(0x0284C7), c(0x16A34A), c(0xDC2626), c(0xD5F0EC)),
    Pal("mussel", "Mušle", false, c(0xF4F2F8), c(0xECE9F4), c(0xFFFFFF), c(0xF4F1F9), c(0xE8E3F2), c(0xDDD7E8),
        c(0x1C1E35), c(0x6A6782), c(0x3D4A8F), c(0x7B5AA6), c(0x17876A), c(0xC0334F), c(0xE1DDF3)),
)

private var pal by mutableStateOf(PALETTES[0])

val Ok: Color get() = pal.ok
val Bad: Color get() = pal.bad
val Star = Color(0xFFFFC107)
val Border: Color get() = pal.border
val Sel: Color get() = pal.sel
val Accent2: Color get() = pal.accent2

/** Tlumená barva textu. */
val Dim: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** Druhá plocha (karty, zástupné plakáty). */
val Surface2: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceVariant

val Accent: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary

/** Přechod tlačítek a zvýraznění jako v ostatních aplikacích. */
fun accentBrush() = Brush.linearGradient(listOf(pal.accent, pal.accent2))

/** Pozadí: u Mušle jemný perleťový přechod, jinak plná barva. */
fun bgBrush(): Brush = if (pal.key == "mussel")
    Brush.linearGradient(listOf(c(0xF6F3FA), c(0xF2F4F9), c(0xF6F1F6)))
else Brush.linearGradient(listOf(pal.bg, pal.bg))

fun nextTheme(key: String): String {
    val i = PALETTES.indexOfFirst { it.key == key }.coerceAtLeast(0)
    return PALETTES[(i + 1) % PALETTES.size].key
}

@Composable
fun resolvePal(mode: String): Pal = when (mode) {
    "system" -> if (isSystemInDarkTheme()) PALETTES[0] else PALETTES[1]
    else -> PALETTES.firstOrNull { it.key == mode } ?: PALETTES[0]
}

@Composable
fun isDark(mode: String): Boolean = resolvePal(mode).dark

@Composable
fun KinoTheme(mode: String, content: @Composable () -> Unit) {
    val p = resolvePal(mode)
    if (pal !== p) pal = p
    val scheme = if (p.dark) darkColorScheme(
        primary = p.accent, onPrimary = Color.White, background = p.bg, onBackground = p.text,
        surface = p.surface, onSurface = p.text, surfaceVariant = p.surface2, onSurfaceVariant = p.muted,
        secondaryContainer = p.sel, onSecondaryContainer = p.text, error = p.bad,
        outline = p.border, outlineVariant = p.border,
        surfaceContainerLowest = p.surface, surfaceContainerLow = p.surface, surfaceContainer = p.surface2,
        surfaceContainerHigh = p.surface, surfaceContainerHighest = p.surface2,
    ) else lightColorScheme(
        primary = p.accent, onPrimary = Color.White, background = p.bg, onBackground = p.text,
        surface = p.surface, onSurface = p.text, surfaceVariant = p.surface2, onSurfaceVariant = p.muted,
        secondaryContainer = p.sel, onSecondaryContainer = p.text, error = p.bad,
        outline = p.border, outlineVariant = p.border,
        surfaceContainerLowest = p.surface, surfaceContainerLow = p.surface, surfaceContainer = p.surface2,
        surfaceContainerHigh = p.surface, surfaceContainerHighest = p.surface2,
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides p.text, content = content)
    }
}
