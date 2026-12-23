package app.printjet

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Light or dark: what the phone is set to, or always one of them. */
enum class ThemeMode(val label: String) {
    SYSTEM("System default"),
    LIGHT("Light"),
    DARK("Dark")
}

/**
 * The colour of buttons, switches, ticks and highlights. [BLUE] is PrintJet's own blue and the
 * default; the others are built from [seed] in the same tonal steps (ui/AccentColors.kt).
 * [lightTone] is how light the light theme's buttons are (CIE L*): Graphite goes darker so its
 * buttons read as charcoal, not as greyed out.
 */
enum class Accent(val label: String, val seed: Long, val lightTone: Double = 42.0) {
    BLUE("Blue", 0xFF1F5EDC),
    INDIGO("Indigo", 0xFF4F46E5),
    TEAL("Teal", 0xFF00897B),
    GREEN("Green", 0xFF2E7D32),
    ORANGE("Orange", 0xFFE65F0A),
    PINK("Pink", 0xFFD81B60),
    GRAPHITE("Graphite", 0xFF5F6368, lightTone = 30.0)
}

/** Settings → Appearance. */
data class Appearance(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val accent: Accent = Accent.BLUE,
    /** Material You: the wallpaper's colours instead of [accent], on Android 12 and later. */
    val wallpaper: Boolean = false
) {
    /** Dark or light right now, given whether the phone is in dark theme. */
    fun isDark(systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    /**
     * Whether the wallpaper's colours are drawn: chosen, and this Android has them. A choice
     * restored from a newer phone's backup onto Android 8-11 falls back to [accent].
     */
    fun usesWallpaper(sdk: Int = Build.VERSION.SDK_INT): Boolean = wallpaper && wallpaperColorsAvailable(sdk)

    companion object {
        /** Android 12 (API 31) brought wallpaper colours (Material You). */
        fun wallpaperColorsAvailable(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= 31
    }
}

/**
 * Keeps [Appearance] in its own SharedPreferences file, like the app's other settings. Read
 * synchronously when the app starts, so the first frame is already in the chosen theme.
 */
object AppearanceStore {
    private const val PREFS = "printjet-appearance"
    private const val MODE = "mode"
    private const val ACCENT = "accent"
    private const val WALLPAPER = "wallpaper"

    private val _state = MutableStateFlow(Appearance())

    /** The appearance last read or written in this process; the widgets redraw when it changes. */
    val state: StateFlow<Appearance> = _state

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The saved choice; anything unknown (an older or newer build wrote it) reads as the default. */
    fun read(context: Context): Appearance {
        val p = prefs(context)
        val a = Appearance(
            mode = enumOr(p.getString(MODE, null), ThemeMode.SYSTEM),
            accent = enumOr(p.getString(ACCENT, null), Accent.BLUE),
            wallpaper = p.getBoolean(WALLPAPER, false)
        )
        _state.value = a
        return a
    }

    fun write(context: Context, a: Appearance) {
        prefs(context).edit()
            .putString(MODE, a.mode.name)
            .putString(ACCENT, a.accent.name)
            .putBoolean(WALLPAPER, a.wallpaper)
            .apply()
        _state.value = a
    }

    /** Forgets the choice (tests). */
    fun clear(context: Context) {
        prefs(context).edit().clear().commit()
        _state.value = Appearance()
    }

    /**
     * Android 12+: tells Android PrintJet's own light or dark choice, so its launch screen, the
     * system's text-selection menus and the activity's resources are drawn the same way.
     * SYSTEM clears it (MODE_NIGHT_AUTO), so the app follows the phone again. Android keeps
     * this across restarts; MainActivity sets it again at every start in case it was lost
     * (data cleared, restored from a backup). Nothing to do before Android 12.
     */
    fun applyNightMode(context: Context, mode: ThemeMode) {
        if (Build.VERSION.SDK_INT < 31) return
        val ui = context.getSystemService(UiModeManager::class.java) ?: return
        runCatching { ui.setApplicationNightMode(nightModeFor(mode)) }
            .onFailure { Log.w("PrintJet", "couldn't set the app's night mode: ${it.message}") }
    }

    /** UiModeManager's value for [mode]. */
    fun nightModeFor(mode: ThemeMode): Int = when (mode) {
        ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
        ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
        ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: default
}
