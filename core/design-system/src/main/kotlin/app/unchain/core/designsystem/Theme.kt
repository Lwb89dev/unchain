package app.unchain.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import app.unchain.core.model.ThemeId

/** A theme is a handful of colours; everything else in the Material scheme derives from them. */
data class Palette(
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val text: Color,
    val muted: Color,
    val primary: Color,
    val onPrimary: Color,
    val accent: Color,
    val error: Color,
)

private fun palette(
    dark: Boolean,
    background: Long,
    surface: Long,
    text: Long,
    muted: Long,
    primary: Long,
    onPrimary: Long,
    accent: Long,
    error: Long = if (dark) 0xFFFF8A80 else 0xFFB3261E,
) = Palette(dark, Color(background), Color(surface), Color(text), Color(muted), Color(primary), Color(onPrimary), Color(accent), Color(error))

val Palettes: Map<ThemeId, Palette> = mapOf(
    ThemeId.LIGHT to palette(false, 0xFFFAFAF8, 0xFFFFFFFF, 0xFF17181A, 0xFF55585E, 0xFF2F5BD8, 0xFFFFFFFF, 0xFF0E7C6B),
    ThemeId.DARK to palette(true, 0xFF121316, 0xFF1B1D21, 0xFFE7E8EA, 0xFFABAFB7, 0xFF8FAEFF, 0xFF0B1B45, 0xFF63D2BE),
    ThemeId.AMOLED to palette(true, 0xFF000000, 0xFF0C0C0D, 0xFFEDEDED, 0xFFA5A5A8, 0xFF8FAEFF, 0xFF0B1B45, 0xFF63D2BE),
    ThemeId.GRAPHITE to palette(true, 0xFF1C1C1E, 0xFF2A2A2D, 0xFFE5E5E7, 0xFFB0B0B5, 0xFFD6D6DB, 0xFF1C1C1E, 0xFF9AB0C4),
    ThemeId.TERMINAL_GREEN to palette(true, 0xFF030A03, 0xFF0A150A, 0xFFC8F7C8, 0xFF86C286, 0xFF3DDC68, 0xFF00210A, 0xFFB5E853),
    ThemeId.AMBER to palette(true, 0xFF120D03, 0xFF1F1707, 0xFFFFE7B8, 0xFFCFB27A, 0xFFFFB000, 0xFF2B1B00, 0xFFFFD166),
    ThemeId.NOSTR_PURPLE to palette(true, 0xFF130D1F, 0xFF1E1530, 0xFFEDE7F8, 0xFFB7A9D1, 0xFFB794FF, 0xFF26114F, 0xFFFF9EDB),
    ThemeId.NORD to palette(true, 0xFF2E3440, 0xFF3B4252, 0xFFECEFF4, 0xFFC3CAD7, 0xFF88C0D0, 0xFF20303A, 0xFFA3BE8C, 0xFFE8939B),
    ThemeId.CATPPUCCIN to palette(true, 0xFF1E1E2E, 0xFF313244, 0xFFCDD6F4, 0xFFA6ADC8, 0xFFCBA6F7, 0xFF1E1E2E, 0xFF94E2D5, 0xFFF38BA8),
    ThemeId.GRUVBOX to palette(true, 0xFF282828, 0xFF3C3836, 0xFFEBDBB2, 0xFFBDAE93, 0xFFFABD2F, 0xFF282828, 0xFFB8BB26, 0xFFFB6A5C),
    ThemeId.DRACULA to palette(true, 0xFF282A36, 0xFF343746, 0xFFF8F8F2, 0xFFBFC0CF, 0xFFBD93F9, 0xFF21222C, 0xFF50FA7B, 0xFFFF7B7B),
    ThemeId.TOKYO_NIGHT to palette(true, 0xFF1A1B26, 0xFF24283B, 0xFFC0CAF5, 0xFF9AA5CE, 0xFF7AA2F7, 0xFF1A1B26, 0xFF9ECE6A, 0xFFF7768E),
)

private fun Palette.scheme(): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    fun mix(fraction: Float) = lerp(surface, text, fraction)
    val primaryContainer = lerp(surface, primary, 0.22f)
    val accentContainer = lerp(surface, accent, 0.20f)
    return base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = text,
        secondary = accent,
        onSecondary = background,
        secondaryContainer = accentContainer,
        onSecondaryContainer = text,
        tertiary = accent,
        onTertiary = background,
        tertiaryContainer = accentContainer,
        onTertiaryContainer = text,
        background = background,
        onBackground = text,
        surface = background,
        onSurface = text,
        surfaceVariant = mix(0.08f),
        onSurfaceVariant = muted,
        surfaceContainerLowest = background,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = mix(0.05f),
        surfaceContainerHighest = mix(0.09f),
        outline = lerp(background, muted, 0.7f),
        outlineVariant = mix(0.14f),
        error = error,
        onError = if (dark) background else Color.White,
        errorContainer = lerp(surface, error, 0.22f),
        onErrorContainer = text,
        inverseSurface = text,
        inverseOnSurface = background,
        inversePrimary = lerp(primary, background, 0.4f),
        surfaceTint = primary,
    )
}

private val UnchainShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun resolvePalette(theme: ThemeId): Palette = when (theme) {
    ThemeId.SYSTEM -> Palettes.getValue(if (isSystemInDarkTheme()) ThemeId.DARK else ThemeId.LIGHT)
    else -> Palettes.getValue(theme)
}

/** [textScale] multiplies the system font size, so accessibility settings still apply. */
@Composable
fun UnchainTheme(theme: ThemeId, textScale: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val scaled = Density(density.density, density.fontScale * textScale.coerceIn(0.8f, 1.6f))
    CompositionLocalProvider(LocalDensity provides scaled) {
        MaterialTheme(colorScheme = resolvePalette(theme).scheme(), shapes = UnchainShapes, content = content)
    }
}
