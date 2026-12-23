package app.printjet.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.printjet.Accent
import app.printjet.Appearance

// One brand blue on neutral greys, in the Material 3 tonal roles. The system font
// (Roboto on most phones) keeps PrintJet looking like part of Android. The other accents
// (AccentColors.kt) keep these greys and swap the blue roles.
internal val BlueLight = lightColorScheme(
    primary = Color(0xFF1F5EDC),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF00184F),
    inversePrimary = Color(0xFFB0C6FF),
    secondary = Color(0xFF575E71),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE2F5),
    onSecondaryContainer = Color(0xFF141B2C),
    tertiary = Color(0xFF6B5778),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF1DBFF),
    onTertiaryContainer = Color(0xFF261331),
    background = Color(0xFFF6F7FA),
    onBackground = Color(0xFF1A1C21),
    surface = Color(0xFFF6F7FA),
    onSurface = Color(0xFF1A1C21),
    surfaceVariant = Color(0xFFE1E3EA),
    onSurfaceVariant = Color(0xFF5A5F6B),
    inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFF0F0F7),
    surfaceBright = Color(0xFFF6F7FA),
    surfaceDim = Color(0xFFD8DAE0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEFF1F5),
    surfaceContainerHigh = Color(0xFFE9EBF0),
    surfaceContainerHighest = Color(0xFFE3E5EB),
    outline = Color(0xFF767B87),
    outlineVariant = Color(0xFFDDE0E6),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002)
)

internal val BlueDark = darkColorScheme(
    primary = Color(0xFFB0C6FF),
    onPrimary = Color(0xFF002B78),
    primaryContainer = Color(0xFF233D7A),
    onPrimaryContainer = Color(0xFFDCE6FF),
    inversePrimary = Color(0xFF1655D2),
    secondary = Color(0xFFBFC6DC),
    onSecondary = Color(0xFF293041),
    secondaryContainer = Color(0xFF3F4759),
    onSecondaryContainer = Color(0xFFDBE2F9),
    tertiary = Color(0xFFD7BDE4),
    onTertiary = Color(0xFF3C2948),
    tertiaryContainer = Color(0xFF533F60),
    onTertiaryContainer = Color(0xFFF1DBFF),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF44474F),
    onSurfaceVariant = Color(0xFFC4C6D0),
    inverseSurface = Color(0xFFE2E2E9),
    inverseOnSurface = Color(0xFF2F3036),
    surfaceBright = Color(0xFF37393E),
    surfaceDim = Color(0xFF111318),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceContainerLow = Color(0xFF1A1C21),
    surfaceContainer = Color(0xFF1E2025),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
    outline = Color(0xFF8E9099),
    outlineVariant = Color(0xFF44474F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

/** Status colours that Material's scheme doesn't name. The same for every accent. */
@Immutable
data class StatusColors(val ok: Color, val okContainer: Color, val warn: Color, val warnContainer: Color, val idle: Color)

private val LightStatus = StatusColors(Color(0xFF1B7F3B), Color(0xFFD7F5DD), Color(0xFF9A5B00), Color(0xFFFFE8C7), Color(0xFF8A8F9B))
private val DarkStatus = StatusColors(Color(0xFF7DD99A), Color(0xFF173D24), Color(0xFFF5C26B), Color(0xFF4A3510), Color(0xFF8E9099))

val LocalStatusColors = staticCompositionLocalOf { LightStatus }

/**
 * The accent at full strength, in light and dark alike: the logo's square (the launcher icon's
 * blue by default). White on it is at least 4.5:1 for every accent.
 */
val LocalBrandColor = staticCompositionLocalOf { BlueLight.primary }

/**
 * Whether [PrintJetTheme] is dark. Unlike `isSystemInDarkTheme()`, which answers it only in the
 * app's own window, this holds in sheets and dialogs too: each has a window, and a
 * configuration, of its own.
 */
val LocalDarkTheme = staticCompositionLocalOf { false }

private val Base = Typography()

/** Material defaults, with headings a step bolder so screens have a clear hierarchy. */
private val AppTypography = Base.copy(
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = Base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.SemiBold)
)

/** Small all-caps section label style, e.g. "PRINT" above the action grid. */
val SectionLabel = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp)

/**
 * PrintJet's look: [accent] (or, with [wallpaper] on Android 12+, the wallpaper's colours) on
 * PrintJet's greys, light or dark. Status and error colours stay fixed.
 *
 * Inside, Compose's `isSystemInDarkTheme()` answers [darkTheme]: Material's bottom sheets ask
 * it to colour the status and navigation bar icons of their own window when they open (and
 * [PrintJetSheet] keeps them in step while one is open). [LocalDarkTheme] says it everywhere.
 */
@Composable
fun PrintJetTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accent: Accent = Accent.BLUE,
    wallpaper: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val chosen = Appearance(accent = accent, wallpaper = wallpaper)
    val sdk = Build.VERSION.SDK_INT
    // The wallpaper's colours are resources that change with the configuration.
    val wallpaperKey = if (chosen.usesWallpaper(sdk)) configuration else null
    val colors = remember(darkTheme, chosen, wallpaperKey) { schemeFor(chosen, darkTheme, sdk, dynamicSchemes(context)) }
    val brand = remember(chosen, wallpaperKey) { brandFor(chosen, sdk, dynamicSchemes(context)) }
    val nightConfiguration = remember(configuration, darkTheme) { configuration.withNight(darkTheme) }
    CompositionLocalProvider(
        LocalConfiguration provides nightConfiguration,
        LocalDarkTheme provides darkTheme,
        LocalStatusColors provides if (darkTheme) DarkStatus else LightStatus,
        LocalBrandColor provides brand
    ) {
        MaterialTheme(colorScheme = colors, typography = AppTypography, content = content)
    }
}

/**
 * The scheme to draw with: the wallpaper's (from [dynamic], which is null before Android 12)
 * with PrintJet's error reds, or the accent's.
 */
internal fun schemeFor(appearance: Appearance, darkTheme: Boolean, sdk: Int, dynamic: ((Boolean) -> ColorScheme)?): ColorScheme =
    if (appearance.usesWallpaper(sdk) && dynamic != null) dynamic(darkTheme).withFixedErrors(darkTheme)
    else AccentSchemes.of(appearance.accent, darkTheme)

/**
 * The logo's colour for [appearance] outside Compose, such as the print's Live Update on
 * Android 16: Blue is the launcher icon's #1F5EDC.
 */
fun brandColor(context: Context, appearance: Appearance): Color =
    brandFor(appearance, Build.VERSION.SDK_INT, dynamicSchemes(context))

/** The logo's colour: the light theme's primary, in light and dark alike, like the launcher icon. */
internal fun brandFor(appearance: Appearance, sdk: Int, dynamic: ((Boolean) -> ColorScheme)?): Color =
    if (appearance.usesWallpaper(sdk) && dynamic != null) dynamic(false).primary
    else AccentSchemes.brand(appearance.accent)

/** Material You's schemes from the wallpaper, on Android 12 and later. */
private fun dynamicSchemes(context: Context): ((Boolean) -> ColorScheme)? =
    if (Build.VERSION.SDK_INT >= 31) { dark -> dynamicScheme(context, dark) } else null

@RequiresApi(31)
private fun dynamicScheme(context: Context, darkTheme: Boolean): ColorScheme =
    if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

/** PrintJet's error reds on the wallpaper's scheme, so errors look the same in every theme. */
private fun ColorScheme.withFixedErrors(darkTheme: Boolean): ColorScheme {
    val fixed = if (darkTheme) BlueDark else BlueLight
    return copy(error = fixed.error, onError = fixed.onError, errorContainer = fixed.errorContainer, onErrorContainer = fixed.onErrorContainer)
}

/** This configuration with its night bit set to [dark]; itself when it already says so. */
private fun Configuration.withNight(dark: Boolean): Configuration {
    val night = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    if ((uiMode and Configuration.UI_MODE_NIGHT_MASK) == night) return this
    return Configuration(this).also { it.uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night }
}
