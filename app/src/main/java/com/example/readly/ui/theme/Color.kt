package com.example.readly.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

enum class AppThemeMode { SYSTEM, LIGHT, DARK, BLACK }

enum class AppPalette { LIBRARY, PARCHMENT, ARCHIVE, INK }

data class AppThemeSettings(
    val mode: AppThemeMode = AppThemeMode.SYSTEM,
    val palette: AppPalette = AppPalette.LIBRARY,
)

internal fun AppThemeSettings.isDark(systemInDarkTheme: Boolean): Boolean = when (mode) {
    AppThemeMode.SYSTEM -> systemInDarkTheme
    AppThemeMode.LIGHT -> false
    AppThemeMode.DARK, AppThemeMode.BLACK -> true
}

internal fun AppThemeSettings.colorScheme(systemInDarkTheme: Boolean): ColorScheme {
    val scheme = if (isDark(systemInDarkTheme)) palette.darkColors else palette.lightColors
    return if (mode == AppThemeMode.BLACK) scheme.toAmoledScheme() else scheme
}

private val LightError = Color(0xFFB3261E)
private val LightOnError = Color(0xFFFFFFFF)
private val LightErrorContainer = Color(0xFFF9DEDC)
private val LightOnErrorContainer = Color(0xFF410E0B)

private val DarkError = Color(0xFFF2B8B5)
private val DarkOnError = Color(0xFF601410)
private val DarkErrorContainer = Color(0xFF8C1D18)
private val DarkOnErrorContainer = Color(0xFFF9DEDC)

private val LightTertiary = Color(0xFF9A5527)
private val LightOnTertiary = Color(0xFFFFFFFF)
private val LightTertiaryContainer = Color(0xFFFFDBC6)
private val LightOnTertiaryContainer = Color(0xFF341100)

private val DarkTertiary = Color(0xFFF2B48A)
private val DarkOnTertiary = Color(0xFF4E2600)
private val DarkTertiaryContainer = Color(0xFF6E3A10)
private val DarkOnTertiaryContainer = Color(0xFFFFDBC6)

internal val LightColors = lightColorScheme(
    background = Color(0xFFF6F1E7),
    surface = Color(0xFFFCF9F2),
    surfaceVariant = Color(0xFFECE4D6),
    onBackground = Color(0xFF211D17),
    onSurface = Color(0xFF211D17),
    onSurfaceVariant = Color(0xFF5E564B),
    outline = Color(0xFF8A8174),
    outlineVariant = Color(0xFFD8CFC0),
    primary = Color(0xFF2F5D4B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCCE8DA),
    onPrimaryContainer = Color(0xFF0B241A),
    secondary = Color(0xFF6B5B4A),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEFE0CE),
    onSecondaryContainer = Color(0xFF261A0E),
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    inverseSurface = Color(0xFF35302A),
    inverseOnSurface = Color(0xFFF8F0E6),
    inversePrimary = Color(0xFF95D3B7),
    surfaceContainerLowest = Color(0xFFFFFDF8),
    surfaceContainerLow = Color(0xFFFCF9F2),
    surfaceContainer = Color(0xFFF7F2E9),
    surfaceContainerHigh = Color(0xFFF1EBE0),
    surfaceContainerHighest = Color(0xFFEBE4D8),
)

internal val DarkColors = darkColorScheme(
    background = Color(0xFF16130F),
    surface = Color(0xFF16130F),
    surfaceVariant = Color(0xFF353028),
    onBackground = Color(0xFFE9E1D6),
    onSurface = Color(0xFFE9E1D6),
    onSurfaceVariant = Color(0xFFCEC4B6),
    outline = Color(0xFF978F82),
    outlineVariant = Color(0xFF49443B),
    primary = Color(0xFF9CD4B9),
    onPrimary = Color(0xFF0C3A2A),
    primaryContainer = Color(0xFF1B4D3B),
    onPrimaryContainer = Color(0xFFB9F0D4),
    secondary = Color(0xFFD9C4AE),
    onSecondary = Color(0xFF3B2D1F),
    secondaryContainer = Color(0xFF534434),
    onSecondaryContainer = Color(0xFFF5E0CA),
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    inverseSurface = Color(0xFFE9E1D6),
    inverseOnSurface = Color(0xFF35302A),
    inversePrimary = Color(0xFF2F5D4B),
    surfaceContainerLowest = Color(0xFF0E0C09),
    surfaceContainerLow = Color(0xFF1A1713),
    surfaceContainer = Color(0xFF211D18),
    surfaceContainerHigh = Color(0xFF2A251F),
    surfaceContainerHighest = Color(0xFF353028),
)

private val ParchmentLightColors = lightColorScheme(
    background = Color(0xFFF3E7D2),
    surface = Color(0xFFF8EEDD),
    surfaceVariant = Color(0xFFE7D8BE),
    onBackground = Color(0xFF262018),
    onSurface = Color(0xFF262018),
    onSurfaceVariant = Color(0xFF5C5142),
    outline = Color(0xFF847765),
    outlineVariant = Color(0xFFD2C3AA),
    primary = Color(0xFF5A4E2F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE6DCBA),
    onPrimaryContainer = Color(0xFF1E1907),
    secondary = Color(0xFF6E5D46),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEDE0CB),
    onSecondaryContainer = Color(0xFF271C0D),
    tertiary = Color(0xFF87471D),
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    inverseSurface = Color(0xFF3A3227),
    inverseOnSurface = Color(0xFFF7EEDB),
    inversePrimary = Color(0xFFD2C599),
    surfaceContainerLowest = Color(0xFFFCF5E8),
    surfaceContainerLow = Color(0xFFF8EEDD),
    surfaceContainer = Color(0xFFF2E6D1),
    surfaceContainerHigh = Color(0xFFECE0C9),
    surfaceContainerHighest = Color(0xFFE5D7BE),
)

private val ParchmentDarkColors = darkColorScheme(
    background = Color(0xFF1D1812),
    surface = Color(0xFF1D1812),
    surfaceVariant = Color(0xFF3A3228),
    onBackground = Color(0xFFECE1CF),
    onSurface = Color(0xFFECE1CF),
    onSurfaceVariant = Color(0xFFCFC2AD),
    outline = Color(0xFF998B77),
    outlineVariant = Color(0xFF4D4336),
    primary = Color(0xFFD2C599),
    onPrimary = Color(0xFF332B10),
    primaryContainer = Color(0xFF4A4024),
    onPrimaryContainer = Color(0xFFEFE2B5),
    secondary = Color(0xFFD8C5A8),
    onSecondary = Color(0xFF3B2E1B),
    secondaryContainer = Color(0xFF53442F),
    onSecondaryContainer = Color(0xFFF5E3C7),
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    inverseSurface = Color(0xFFECE1CF),
    inverseOnSurface = Color(0xFF3A3227),
    inversePrimary = Color(0xFF5A4E2F),
    surfaceContainerLowest = Color(0xFF130F0B),
    surfaceContainerLow = Color(0xFF221D16),
    surfaceContainer = Color(0xFF28221A),
    surfaceContainerHigh = Color(0xFF322A21),
    surfaceContainerHighest = Color(0xFF3D3429),
)

private val ArchiveLightColors = lightColorScheme(
    background = Color(0xFFF2F4F6),
    surface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFFE3E8ED),
    onBackground = Color(0xFF1C2126),
    onSurface = Color(0xFF1C2126),
    onSurfaceVariant = Color(0xFF4F5963),
    outline = Color(0xFF75808B),
    outlineVariant = Color(0xFFCBD3DB),
    primary = Color(0xFF2E4E6B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFE2F4),
    onPrimaryContainer = Color(0xFF0A1F33),
    secondary = Color(0xFF52606D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE4EC),
    onSecondaryContainer = Color(0xFF141E27),
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    inverseSurface = Color(0xFF2E343B),
    inverseOnSurface = Color(0xFFEEF2F5),
    inversePrimary = Color(0xFF9CC0E2),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFEFF2F5),
    surfaceContainerHigh = Color(0xFFE8EDF1),
    surfaceContainerHighest = Color(0xFFE1E7EC),
)

private val ArchiveDarkColors = darkColorScheme(
    background = Color(0xFF121518),
    surface = Color(0xFF121518),
    surfaceVariant = Color(0xFF2C333A),
    onBackground = Color(0xFFE1E6EB),
    onSurface = Color(0xFFE1E6EB),
    onSurfaceVariant = Color(0xFFBDC6CF),
    outline = Color(0xFF88929C),
    outlineVariant = Color(0xFF3E464E),
    primary = Color(0xFF9CC0E2),
    onPrimary = Color(0xFF0E2A42),
    primaryContainer = Color(0xFF1E3E59),
    onPrimaryContainer = Color(0xFFCFE5FA),
    secondary = Color(0xFFBCC8D4),
    onSecondary = Color(0xFF25313C),
    secondaryContainer = Color(0xFF3B4854),
    onSecondaryContainer = Color(0xFFDAE4EE),
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    inverseSurface = Color(0xFFE1E6EB),
    inverseOnSurface = Color(0xFF2E343B),
    inversePrimary = Color(0xFF2E4E6B),
    surfaceContainerLowest = Color(0xFF0A0C0E),
    surfaceContainerLow = Color(0xFF171B1F),
    surfaceContainer = Color(0xFF1D2227),
    surfaceContainerHigh = Color(0xFF252C32),
    surfaceContainerHighest = Color(0xFF2F373E),
)

private val InkLightColors = lightColorScheme(
    background = Color(0xFFF6F5F1),
    surface = Color(0xFFFCFBF8),
    surfaceVariant = Color(0xFFE9E7E1),
    onBackground = Color(0xFF1F1E1C),
    onSurface = Color(0xFF1F1E1C),
    onSurfaceVariant = Color(0xFF57544F),
    outline = Color(0xFF827F79),
    outlineVariant = Color(0xFFCFCDC7),
    primary = Color(0xFF2B2926),
    onPrimary = Color(0xFFFAF9F6),
    primaryContainer = Color(0xFFDFDDD6),
    onPrimaryContainer = Color(0xFF1A1917),
    secondary = Color(0xFF5A5751),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE5E3DC),
    onSecondaryContainer = Color(0xFF1E1D1A),
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer,
    inverseSurface = Color(0xFF302E2B),
    inverseOnSurface = Color(0xFFF4F2ED),
    inversePrimary = Color(0xFFD9D5CD),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFCFBF8),
    surfaceContainer = Color(0xFFF1F0EC),
    surfaceContainerHigh = Color(0xFFEBEAE5),
    surfaceContainerHighest = Color(0xFFE4E2DC),
)

private val InkDarkColors = darkColorScheme(
    background = Color(0xFF121211),
    surface = Color(0xFF121211),
    surfaceVariant = Color(0xFF2E2D2A),
    onBackground = Color(0xFFE7E5DF),
    onSurface = Color(0xFFE7E5DF),
    onSurfaceVariant = Color(0xFFC6C3BC),
    outline = Color(0xFF8F8C86),
    outlineVariant = Color(0xFF44423D),
    primary = Color(0xFFD9D5CD),
    onPrimary = Color(0xFF23211E),
    primaryContainer = Color(0xFF3B3935),
    onPrimaryContainer = Color(0xFFEFEDE8),
    secondary = Color(0xFFC9C5BD),
    onSecondary = Color(0xFF2F2D29),
    secondaryContainer = Color(0xFF45433E),
    onSecondaryContainer = Color(0xFFE7E4DC),
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer,
    inverseSurface = Color(0xFFE7E5DF),
    inverseOnSurface = Color(0xFF302E2B),
    inversePrimary = Color(0xFF2B2926),
    surfaceContainerLowest = Color(0xFF0A0A09),
    surfaceContainerLow = Color(0xFF181816),
    surfaceContainer = Color(0xFF1E1E1C),
    surfaceContainerHigh = Color(0xFF272624),
    surfaceContainerHighest = Color(0xFF31302D),
)

internal val AppPalette.lightColors: ColorScheme
    get() = when (this) {
        AppPalette.LIBRARY -> LightColors
        AppPalette.PARCHMENT -> ParchmentLightColors
        AppPalette.ARCHIVE -> ArchiveLightColors
        AppPalette.INK -> InkLightColors
    }

internal val AppPalette.darkColors: ColorScheme
    get() = when (this) {
        AppPalette.LIBRARY -> DarkColors
        AppPalette.PARCHMENT -> ParchmentDarkColors
        AppPalette.ARCHIVE -> ArchiveDarkColors
        AppPalette.INK -> InkDarkColors
    }

private fun ColorScheme.toAmoledScheme(): ColorScheme = copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0C0C0C),
    surfaceContainer = Color(0xFF141414),
    surfaceContainerHigh = Color(0xFF1C1C1C),
    surfaceContainerHighest = Color(0xFF262626),
)

/** Оверлеи затемнения и тёплого фильтра поверх страниц комикса и PDF. */
val ComicDimOverlay = Color(0xFF000000)
val ComicWarmFilter = Color(0xFFD99A4E)

/** Медная заливка найденных совпадений поиска поверх страниц и сниппетов PDF. */
val PdfSearchHighlight = Color(0xFFC27A4B)

enum class ReaderPalette(
    val background: Color,
    val ink: Color,
    val mutedInk: Color,
    val accent: Color,
    val isDark: Boolean,
) {
    PAPER(Color(0xFFFAF6EC), Color(0xFF24211C), Color(0xFF6E665B), Color(0xFF9A5527), isDark = false),
    SEPIA(Color(0xFFF2E3C8), Color(0xFF3A2E20), Color(0xFF71614C), Color(0xFF9A5527), isDark = false),
    NIGHT(Color(0xFF1C1A17), Color(0xFFC8C1B5), Color(0xFF8C857A), Color(0xFFF2B48A), isDark = true),
    BLACK(Color(0xFF000000), Color(0xFFB5AFA5), Color(0xFF7C766C), Color(0xFFF2B48A), isDark = true),
}

/** Изолирует Material-компоненты внутри читалки от темы приложения. */
internal fun readerColorScheme(palette: ReaderPalette): ColorScheme {
    val base = if (palette.isDark) DarkColors else LightColors
    val bg = palette.background
    val ink = palette.ink
    fun mix(color: Color, alpha: Float) = color.copy(alpha = alpha).compositeOver(bg)
    return base.copy(
        background = bg,
        surface = bg,
        surfaceVariant = mix(ink, 0.08f),
        onBackground = ink,
        onSurface = ink,
        onSurfaceVariant = palette.mutedInk,
        outline = palette.mutedInk,
        outlineVariant = mix(ink, 0.20f),
        primary = palette.accent,
        onPrimary = bg,
        primaryContainer = mix(palette.accent, 0.16f),
        onPrimaryContainer = ink,
        secondary = ink,
        onSecondary = bg,
        secondaryContainer = mix(ink, 0.10f),
        onSecondaryContainer = ink,
        tertiary = palette.accent,
        onTertiary = bg,
        tertiaryContainer = mix(palette.accent, 0.16f),
        onTertiaryContainer = ink,
        surfaceContainerLowest = bg,
        surfaceContainerLow = mix(ink, 0.03f),
        surfaceContainer = mix(ink, 0.05f),
        surfaceContainerHigh = mix(ink, 0.08f),
        surfaceContainerHighest = mix(ink, 0.12f),
    )
}
