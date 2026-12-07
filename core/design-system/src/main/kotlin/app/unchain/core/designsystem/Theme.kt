package app.unchain.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.unchain.core.model.ThemeId

/** A theme is a curated set of colours; the full Material scheme and semantic tokens derive from them. */
@Immutable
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
    val success: Color = if (dark) Color(0xFF4ADE80) else Color(0xFF15803D),
    val warning: Color = if (dark) Color(0xFFFBBF24) else Color(0xFFB45309),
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
    error: Long = if (dark) 0xFFFF7A85 else 0xFFDC2626,
    success: Long = if (dark) 0xFF4ADE80 else 0xFF15803D,
    warning: Long = if (dark) 0xFFFBBF24 else 0xFFB45309,
) = Palette(
    dark = dark,
    background = Color(background),
    surface = Color(surface),
    text = Color(text),
    muted = Color(muted),
    primary = Color(primary),
    onPrimary = Color(onPrimary),
    accent = Color(accent),
    error = Color(error),
    success = Color(success),
    warning = Color(warning),
)

val Palettes: Map<ThemeId, Palette> = mapOf(
    // Light themes
    ThemeId.LIGHT to palette(
        dark = false,
        background = 0xFFF5F6FA,
        surface = 0xFFFFFFFF,
        text = 0xFF12141A,
        muted = 0xFF5A6070,
        primary = 0xFF3B5BDB,
        onPrimary = 0xFFFFFFFF,
        accent = 0xFF0CA678,
    ),
    ThemeId.SAKURA to palette(
        dark = false,
        background = 0xFFFFF5F8,
        surface = 0xFFFFFFFF,
        text = 0xFF2B1620,
        muted = 0xFF7D5868,
        primary = 0xFFD6336C,
        onPrimary = 0xFFFFFFFF,
        accent = 0xFFE8590C,
        success = 0xFF2B8A3E,
    ),
    ThemeId.LATTE to palette(
        dark = false,
        background = 0xFFEFF1F5,
        surface = 0xFFFAFBFD,
        text = 0xFF3C3F56,
        muted = 0xFF6C6F85,
        primary = 0xFF8839EF,
        onPrimary = 0xFFFFFFFF,
        accent = 0xFF179299,
        error = 0xFFD20F39,
        success = 0xFF40A02B,
        warning = 0xFFDF8E1D,
    ),
    ThemeId.SOLARIZED_LIGHT to palette(
        dark = false,
        background = 0xFFFDF6E3,
        surface = 0xFFF4ECDA,
        text = 0xFF073642,
        muted = 0xFF586E75,
        primary = 0xFF268BD2,
        onPrimary = 0xFFFFFFFF,
        accent = 0xFF2AA198,
        error = 0xFFDC322F,
        success = 0xFF859900,
        warning = 0xFFB58900,
    ),

    // Dark themes
    ThemeId.DARK to palette(
        dark = true,
        background = 0xFF0E1016,
        surface = 0xFF171A23,
        text = 0xFFECEEF4,
        muted = 0xFF9EA5B8,
        primary = 0xFF7C9CFF,
        onPrimary = 0xFF0A1940,
        accent = 0xFF4FD1C5,
    ),
    ThemeId.AMOLED to palette(
        dark = true,
        background = 0xFF000000,
        surface = 0xFF0D0E12,
        text = 0xFFF2F3F7,
        muted = 0xFF9B9EA8,
        primary = 0xFF84A1FF,
        onPrimary = 0xFF08163A,
        accent = 0xFF5CE1CA,
    ),
    ThemeId.NOSTR_PURPLE to palette(
        dark = true,
        background = 0xFF110B1C,
        surface = 0xFF1C132E,
        text = 0xFFF2EBFF,
        muted = 0xFFB4A4D4,
        primary = 0xFFB78BFF,
        onPrimary = 0xFF240B4D,
        accent = 0xFFFF80D0,
    ),
    ThemeId.SYNTHWAVE to palette(
        dark = true,
        background = 0xFF140924,
        surface = 0xFF211138,
        text = 0xFFF8EEFF,
        muted = 0xFFB59CD6,
        primary = 0xFFFF3B9A,
        onPrimary = 0xFF2C0018,
        accent = 0xFF00E5FF,
        error = 0xFFFF5C77,
        success = 0xFF39FF9C,
        warning = 0xFFFFD166,
    ),
    ThemeId.SUNSET to palette(
        dark = true,
        background = 0xFF190F15,
        surface = 0xFF271822,
        text = 0xFFFFF1E8,
        muted = 0xFFCBA9A6,
        primary = 0xFFFF7043,
        onPrimary = 0xFF2F0C00,
        accent = 0xFFFFCA58,
        error = 0xFFFF6B7A,
        success = 0xFF6EE7B7,
    ),
    ThemeId.OCEAN to palette(
        dark = true,
        background = 0xFF071320,
        surface = 0xFF0F2135,
        text = 0xFFE5F4FF,
        muted = 0xFF8FB4CF,
        primary = 0xFF22D3EE,
        onPrimary = 0xFF03232C,
        accent = 0xFF60A5FA,
        success = 0xFF34D399,
    ),
    ThemeId.FOREST to palette(
        dark = true,
        background = 0xFF0B1510,
        surface = 0xFF14241B,
        text = 0xFFE7F6EC,
        muted = 0xFF93B8A0,
        primary = 0xFF4ADE80,
        onPrimary = 0xFF062912,
        accent = 0xFF2DD4BF,
        warning = 0xFFFBBF24,
    ),
    ThemeId.ROSE_PINE to palette(
        dark = true,
        background = 0xFF191724,
        surface = 0xFF26233A,
        text = 0xFFE0DEF4,
        muted = 0xFF908CAA,
        primary = 0xFFEBBCBA,
        onPrimary = 0xFF2A191A,
        accent = 0xFF9CCFD8,
        error = 0xFFEB6F92,
        success = 0xFF31748F,
        warning = 0xFFF6C177,
    ),
    ThemeId.CATPPUCCIN to palette(
        dark = true,
        background = 0xFF1E1E2E,
        surface = 0xFF2B2B3F,
        text = 0xFFCDD6F4,
        muted = 0xFFA6ADC8,
        primary = 0xFFCBA6F7,
        onPrimary = 0xFF1E1E2E,
        accent = 0xFF94E2D5,
        error = 0xFFF38BA8,
        success = 0xFFA6E3A1,
        warning = 0xFFF9E2AF,
    ),
    ThemeId.TOKYO_NIGHT to palette(
        dark = true,
        background = 0xFF1A1B26,
        surface = 0xFF24283B,
        text = 0xFFC0CAF5,
        muted = 0xFF9AA5CE,
        primary = 0xFF7AA2F7,
        onPrimary = 0xFF13192C,
        accent = 0xFFBB9AF7,
        error = 0xFFF7768E,
        success = 0xFF9ECE6A,
        warning = 0xFFE0AF68,
    ),
    ThemeId.DRACULA to palette(
        dark = true,
        background = 0xFF21222C,
        surface = 0xFF2D2F3E,
        text = 0xFFF8F8F2,
        muted = 0xFFB8BAD0,
        primary = 0xFFBD93F9,
        onPrimary = 0xFF1F1630,
        accent = 0xFF50FA7B,
        error = 0xFFFF6E6E,
        success = 0xFF50FA7B,
        warning = 0xFFF1FA8C,
    ),
    ThemeId.NORD to palette(
        dark = true,
        background = 0xFF242933,
        surface = 0xFF2E3440,
        text = 0xFFECEFF4,
        muted = 0xFFBCC5D6,
        primary = 0xFF88C0D0,
        onPrimary = 0xFF1B2A32,
        accent = 0xFFA3BE8C,
        error = 0xFFBF616A,
        success = 0xFFA3BE8C,
        warning = 0xFFEBCB8B,
    ),
    ThemeId.GRUVBOX to palette(
        dark = true,
        background = 0xFF202020,
        surface = 0xFF32302F,
        text = 0xFFEBDBB2,
        muted = 0xFFBDAE93,
        primary = 0xFFFABD2F,
        onPrimary = 0xFF282008,
        accent = 0xFFFE8019,
        error = 0xFFFB4934,
        success = 0xFFB8BB26,
        warning = 0xFFFABD2F,
    ),
    ThemeId.GRAPHITE to palette(
        dark = true,
        background = 0xFF18181B,
        surface = 0xFF242429,
        text = 0xFFF4F4F5,
        muted = 0xFFA1A1AA,
        primary = 0xFFE4E4E7,
        onPrimary = 0xFF18181B,
        accent = 0xFF94A3B8,
    ),
    ThemeId.TERMINAL_GREEN to palette(
        dark = true,
        background = 0xFF040B04,
        surface = 0xFF0B170B,
        text = 0xFFC9F8C9,
        muted = 0xFF7BB87B,
        primary = 0xFF3DDC68,
        onPrimary = 0xFF00210A,
        accent = 0xFFB5E853,
        success = 0xFF3DDC68,
    ),
    ThemeId.AMBER to palette(
        dark = true,
        background = 0xFF110C03,
        surface = 0xFF1F1607,
        text = 0xFFFFE7B8,
        muted = 0xFFCBA96E,
        primary = 0xFFFFB000,
        onPrimary = 0xFF2B1B00,
        accent = 0xFFFF8C42,
        warning = 0xFFFFD166,
    ),
)

/** Extra semantic colours and accents that adapt to every theme. */
@Immutable
data class UnchainExtras(
    val palette: Palette,
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val cardBorder: Color,
    val heroStart: Color,
    val heroEnd: Color,
)

val LocalUnchainExtras = staticCompositionLocalOf<UnchainExtras> {
    Palettes.getValue(ThemeId.DARK).extras()
}

val MaterialTheme.extras: UnchainExtras
    @Composable
    @ReadOnlyComposable
    get() = LocalUnchainExtras.current

private fun Palette.extras(): UnchainExtras {
    val border = if (dark) lerp(surface, text, 0.11f) else lerp(surface, text, 0.09f)
    return UnchainExtras(
        palette = this,
        success = success,
        onSuccess = if (dark) background else Color.White,
        successContainer = lerp(surface, success, if (dark) 0.22f else 0.14f),
        warning = warning,
        onWarning = if (dark) background else Color.White,
        warningContainer = lerp(surface, warning, if (dark) 0.22f else 0.15f),
        cardBorder = border,
        heroStart = lerp(surface, primary, if (dark) 0.18f else 0.10f),
        heroEnd = lerp(surface, accent, if (dark) 0.16f else 0.08f),
    )
}

private fun Palette.scheme(): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    fun mix(fraction: Float) = lerp(surface, text, fraction)
    val primaryContainer = lerp(surface, primary, if (dark) 0.24f else 0.15f)
    val accentContainer = lerp(surface, accent, if (dark) 0.22f else 0.14f)
    val surfaceHigh = if (dark) mix(0.06f) else lerp(surface, primary, 0.03f)
    val surfaceHighest = if (dark) mix(0.11f) else lerp(surface, text, 0.05f)
    return base.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = if (dark) text else lerp(text, primary, 0.35f),
        secondary = accent,
        onSecondary = if (dark) background else Color.White,
        secondaryContainer = accentContainer,
        onSecondaryContainer = if (dark) text else lerp(text, accent, 0.35f),
        tertiary = accent,
        onTertiary = if (dark) background else Color.White,
        tertiaryContainer = accentContainer,
        onTertiaryContainer = text,
        background = background,
        onBackground = text,
        surface = background,
        onSurface = text,
        surfaceVariant = if (dark) mix(0.09f) else lerp(background, text, 0.06f),
        onSurfaceVariant = muted,
        surfaceContainerLowest = background,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceHigh,
        surfaceContainerHighest = surfaceHighest,
        outline = lerp(background, muted, 0.65f),
        outlineVariant = if (dark) mix(0.14f) else lerp(surface, text, 0.11f),
        error = error,
        onError = if (dark) background else Color.White,
        errorContainer = lerp(surface, error, if (dark) 0.24f else 0.14f),
        onErrorContainer = if (dark) text else lerp(text, error, 0.35f),
        inverseSurface = text,
        inverseOnSurface = background,
        inversePrimary = lerp(primary, background, 0.4f),
        surfaceTint = primary,
    )
}

private val UnchainShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val UnchainTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.25).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.25.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.25.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.35.sp,
    ),
)

@Composable
fun resolvePalette(theme: ThemeId): Palette = previewPalette(theme, isSystemInDarkTheme())

fun previewPalette(theme: ThemeId, systemDark: Boolean): Palette = when (theme) {
    ThemeId.SYSTEM -> Palettes.getValue(if (systemDark) ThemeId.DARK else ThemeId.LIGHT)
    else -> Palettes.getValue(theme)
}

@Composable
private fun animateColor(target: Color): Color =
    animateColorAsState(targetValue = target, animationSpec = tween(durationMillis = 280), label = "themeColor").value

@Composable
private fun ColorScheme.animated(): ColorScheme = copy(
    primary = animateColor(primary),
    onPrimary = animateColor(onPrimary),
    primaryContainer = animateColor(primaryContainer),
    onPrimaryContainer = animateColor(onPrimaryContainer),
    secondary = animateColor(secondary),
    onSecondary = animateColor(onSecondary),
    secondaryContainer = animateColor(secondaryContainer),
    onSecondaryContainer = animateColor(onSecondaryContainer),
    tertiary = animateColor(tertiary),
    onTertiary = animateColor(onTertiary),
    tertiaryContainer = animateColor(tertiaryContainer),
    onTertiaryContainer = animateColor(onTertiaryContainer),
    background = animateColor(background),
    onBackground = animateColor(onBackground),
    surface = animateColor(surface),
    onSurface = animateColor(onSurface),
    surfaceVariant = animateColor(surfaceVariant),
    onSurfaceVariant = animateColor(onSurfaceVariant),
    surfaceContainerLowest = animateColor(surfaceContainerLowest),
    surfaceContainerLow = animateColor(surfaceContainerLow),
    surfaceContainer = animateColor(surfaceContainer),
    surfaceContainerHigh = animateColor(surfaceContainerHigh),
    surfaceContainerHighest = animateColor(surfaceContainerHighest),
    outline = animateColor(outline),
    outlineVariant = animateColor(outlineVariant),
    error = animateColor(error),
    onError = animateColor(onError),
    errorContainer = animateColor(errorContainer),
    onErrorContainer = animateColor(onErrorContainer),
)

/** [textScale] multiplies the system font size, so accessibility settings still apply. */
@Composable
fun UnchainTheme(theme: ThemeId, textScale: Float, content: @Composable () -> Unit) {
    val palette = resolvePalette(theme)
    val scheme = palette.scheme().animated()
    val rawExtras = palette.extras()
    val extras = rawExtras.copy(
        success = animateColor(rawExtras.success),
        onSuccess = animateColor(rawExtras.onSuccess),
        successContainer = animateColor(rawExtras.successContainer),
        warning = animateColor(rawExtras.warning),
        onWarning = animateColor(rawExtras.onWarning),
        warningContainer = animateColor(rawExtras.warningContainer),
        cardBorder = animateColor(rawExtras.cardBorder),
        heroStart = animateColor(rawExtras.heroStart),
        heroEnd = animateColor(rawExtras.heroEnd),
    )
    val density = LocalDensity.current
    val scaled = Density(density.density, density.fontScale * textScale.coerceIn(0.8f, 1.6f))
    CompositionLocalProvider(LocalDensity provides scaled, LocalUnchainExtras provides extras) {
        MaterialTheme(
            colorScheme = scheme,
            typography = UnchainTypography,
            shapes = UnchainShapes,
            content = content,
        )
    }
}
