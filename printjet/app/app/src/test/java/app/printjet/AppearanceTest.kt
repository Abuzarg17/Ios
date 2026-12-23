package app.printjet

import android.app.Application
import android.app.UiModeManager
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.glance.color.ColorProvider
import androidx.glance.unit.ColorProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.AccentSchemes
import app.printjet.ui.BlueDark
import app.printjet.ui.BlueLight
import app.printjet.ui.brandFor
import app.printjet.ui.schemeFor
import app.printjet.widget.WidgetAccent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Settings → Appearance without the screen: what is saved and read back, the scheme each
 * choice draws with on each Android version, what Android is told about light and dark, and
 * the widgets' colours.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppearanceTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun clean() {
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        AppearanceStore.clear(app)
        PrintJobs.reset()
    }

    @After
    fun forget() = AppearanceStore.clear(app)

    private fun every(): List<Appearance> =
        ThemeMode.entries.flatMap { mode ->
            Accent.entries.flatMap { accent -> listOf(false, true).map { Appearance(mode, accent, it) } }
        }

    // ---- saved and restored ----

    @Test
    fun nothingSavedIsSystemDefaultInBlue() {
        assertEquals(Appearance(ThemeMode.SYSTEM, Accent.BLUE, wallpaper = false), AppearanceStore.read(app))
        assertEquals(Appearance(), AppModel(app).appearance.value)
    }

    @Test
    fun everyChoiceIsSavedToDiskAndReadBack() {
        val prefs = app.getSharedPreferences("printjet-appearance", 0)
        for (a in every()) {
            AppearanceStore.write(app, a)
            // On disk, by name, so a reordered enum doesn't change anyone's choice.
            assertEquals(a.mode.name, prefs.getString("mode", null))
            assertEquals(a.accent.name, prefs.getString("accent", null))
            assertEquals(a.wallpaper, prefs.getBoolean("wallpaper", !a.wallpaper))
            assertEquals(a, AppearanceStore.read(app))
        }
    }

    @Test
    fun theChoiceSurvivesARestart() {
        val before = AppModel(app)
        before.setAppearance(Appearance(ThemeMode.DARK, Accent.GREEN))
        before.setAppearance(Appearance(ThemeMode.DARK, Accent.ORANGE))
        // The next start: a new model has the last choice as soon as it exists, before the
        // first frame is drawn.
        assertEquals(Appearance(ThemeMode.DARK, Accent.ORANGE), AppModel(app).appearance.value)
    }

    @Test
    fun theModelSavesWhatItIsGiven() {
        val model = AppModel(app)
        for (a in every()) {
            model.setAppearance(a)
            assertEquals(a, model.appearance.value)
            assertEquals(a, AppearanceStore.read(app))
            assertEquals(a, AppModel(app).appearance.value)
        }
    }

    @Test
    fun anythingUnknownReadsAsTheDefault() {
        val prefs = app.getSharedPreferences("printjet-appearance", 0)
        prefs.edit().putString("mode", "SEPIA").putString("accent", "PURPLE").putBoolean("wallpaper", true).commit()
        assertEquals(Appearance(ThemeMode.SYSTEM, Accent.BLUE, wallpaper = true), AppearanceStore.read(app))
        prefs.edit().putString("mode", "DARK").putString("accent", "Teal").commit()
        assertEquals(Appearance(ThemeMode.DARK, Accent.BLUE, wallpaper = true), AppearanceStore.read(app))
        prefs.edit().putString("mode", null).putString("accent", "TEAL").remove("wallpaper").commit()
        assertEquals(Appearance(ThemeMode.SYSTEM, Accent.TEAL), AppearanceStore.read(app))
    }

    @Test
    fun theWidgetsHearEveryChange() {
        val model = AppModel(app)
        assertEquals(Appearance(), AppearanceStore.state.value)
        model.setAppearance(Appearance(accent = Accent.PINK))
        assertEquals(Appearance(accent = Accent.PINK), AppearanceStore.state.value)
        model.setAppearance(Appearance(accent = Accent.PINK, wallpaper = true))
        assertEquals(Appearance(accent = Accent.PINK, wallpaper = true), AppearanceStore.state.value)
    }

    // ---- light or dark ----

    @Test
    fun onlySystemDefaultFollowsThePhone() {
        for (phoneDark in listOf(false, true)) {
            assertEquals(phoneDark, Appearance(mode = ThemeMode.SYSTEM).isDark(phoneDark))
            assertFalse(Appearance(mode = ThemeMode.LIGHT).isDark(phoneDark))
            assertTrue(Appearance(mode = ThemeMode.DARK).isDark(phoneDark))
        }
    }

    /** Android 12+ is told, for the launch screen; System default hands it back to the phone. */
    @Test
    fun androidIsToldTheAppsLightOrDark() {
        val ui = shadowOf(app.getSystemService(UiModeManager::class.java))
        val model = AppModel(app)
        model.setAppearance(Appearance(mode = ThemeMode.DARK))
        assertEquals(UiModeManager.MODE_NIGHT_YES, ui.applicationNightMode)
        model.setAppearance(Appearance(mode = ThemeMode.DARK, accent = Accent.INDIGO))
        assertEquals(UiModeManager.MODE_NIGHT_YES, ui.applicationNightMode)
        model.setAppearance(Appearance(mode = ThemeMode.LIGHT, accent = Accent.INDIGO))
        assertEquals(UiModeManager.MODE_NIGHT_NO, ui.applicationNightMode)
        model.setAppearance(Appearance(mode = ThemeMode.SYSTEM, accent = Accent.INDIGO))
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, ui.applicationNightMode)
    }

    // ---- the scheme drawn ----

    /** A stand-in for Material You: magenta, with red errors that PrintJet replaces. */
    private val wallpaperLight = lightColorScheme(primary = Color(0xFF8E2A8E), error = Color.Red, errorContainer = Color.Red)
    private val wallpaperDark = darkColorScheme(primary = Color(0xFFF0B0F0), error = Color.Red, errorContainer = Color.Red)
    private val dynamic: (Boolean) -> ColorScheme = { dark -> if (dark) wallpaperDark else wallpaperLight }

    @Test
    fun eachChoiceDrawsWithItsAccentOrTheWallpaperOnEachAndroid() {
        for (sdk in listOf(26, 29, 30, 31, 33, 34, 35)) for (a in every()) for (dark in listOf(false, true)) {
            val drawn = schemeFor(a, dark, sdk, if (sdk >= 31) dynamic else null)
            val expected = if (a.wallpaper && sdk >= 31) (if (dark) wallpaperDark else wallpaperLight) else AccentSchemes.of(a.accent, dark)
            assertEquals("$a on $sdk, dark=$dark", expected.primary, drawn.primary)
            assertEquals("$a on $sdk, dark=$dark", expected.background, drawn.background)
            if (!(a.wallpaper && sdk >= 31)) assertSame(AccentSchemes.of(a.accent, dark), drawn)
        }
    }

    /** The logo keeps the light theme's strong colour in dark too, like the launcher icon. */
    @Test
    fun theLogoIsTheLightThemesPrimary() {
        for (a in every()) {
            val expected = if (a.wallpaper) wallpaperLight.primary else AccentSchemes.light(a.accent).primary
            assertEquals("$a", expected, brandFor(a, 34, dynamic))
            assertEquals("$a", AccentSchemes.light(a.accent).primary, brandFor(a, 30, null))
        }
    }

    @Test
    fun wallpaperColoursKeepPrintJetsErrorReds() {
        for (dark in listOf(false, true)) {
            val drawn = schemeFor(Appearance(wallpaper = true), dark, 31, dynamic)
            val fixed = if (dark) BlueDark else BlueLight
            assertEquals(fixed.error, drawn.error)
            assertEquals(fixed.onError, drawn.onError)
            assertEquals(fixed.errorContainer, drawn.errorContainer)
            assertEquals(fixed.onErrorContainer, drawn.onErrorContainer)
            assertEquals((if (dark) wallpaperDark else wallpaperLight).primary, drawn.primary)
        }
    }

    @Test
    fun wallpaperColoursNeedAndroid12() {
        assertFalse(Appearance.wallpaperColorsAvailable(30))
        assertTrue(Appearance.wallpaperColorsAvailable(31))
        // Restored from a newer phone's backup onto Android 11: the accent, not a blank.
        assertFalse(Appearance(accent = Accent.TEAL, wallpaper = true).usesWallpaper(30))
        assertTrue(Appearance(accent = Accent.TEAL, wallpaper = true).usesWallpaper(31))
        assertFalse(Appearance(accent = Accent.TEAL, wallpaper = false).usesWallpaper(34))
        assertSame(AccentSchemes.light(Accent.TEAL), schemeFor(Appearance(accent = Accent.TEAL, wallpaper = true), false, 30, null))
    }

    @Test
    fun darkAndLightAreDifferentSchemesForEveryAccent() {
        for (accent in Accent.entries) {
            val light = AccentSchemes.light(accent)
            val dark = AccentSchemes.dark(accent)
            assertEquals(BlueLight.background, light.background)
            assertEquals(BlueDark.background, dark.background)
            assertNotEquals(light.primary, dark.primary)
        }
    }

    // ---- the print's notification ----

    @Test
    fun blueNotificationsLookAsTheyDid() {
        assertEquals(app.getColor(R.color.brand), LiveUpdate.accentColor(app))
        assertEquals(0xFF1F5EDC.toInt(), LiveUpdate.accentColor(app))
    }

    @Test
    fun notificationsTakeTheChosenAccent() {
        for (accent in Accent.entries) for (mode in ThemeMode.entries) {
            AppearanceStore.write(app, Appearance(mode = mode, accent = accent))
            // The logo's colour, light or dark alike: Android draws the notification itself.
            assertEquals("$mode $accent", AccentSchemes.brand(accent).toArgb(), LiveUpdate.accentColor(app))
        }
        AppearanceStore.write(app, Appearance(accent = Accent.GREEN))
        assertNotEquals(app.getColor(R.color.brand), LiveUpdate.accentColor(app))
    }

    @Test
    fun wallpaperNotificationsTakeTheWallpapersColour() {
        AppearanceStore.write(app, Appearance(accent = Accent.PINK, wallpaper = true))
        assertEquals(dynamicLightColorScheme(app).primary.toArgb(), LiveUpdate.accentColor(app))
    }

    // ---- widgets ----

    @Test
    fun blueWidgetsLookAsTheyDid() {
        val blue = WidgetAccent.of(Appearance())
        assertEquals(ColorProvider(day = Color(0xFF1F5EDC), night = Color(0xFFB0C6FF)), blue.primary)
        assertEquals(ColorProvider(day = Color(0xFFDCE6FF), night = Color(0xFF233D7A)), blue.primaryContainer)
        assertEquals(ColorProvider(day = Color(0xFF00184F), night = Color(0xFFDCE6FF)), blue.onPrimaryContainer)
    }

    @Test
    fun widgetsTakeTheAccentDayAndNight() {
        val blue = WidgetAccent.of(Appearance())
        for (accent in Accent.entries - Accent.BLUE) {
            val w = WidgetAccent.of(Appearance(mode = ThemeMode.DARK, accent = accent))
            val day = AccentSchemes.light(accent)
            val night = AccentSchemes.dark(accent)
            assertEquals(ColorProvider(day = day.primary, night = night.primary), w.primary)
            assertEquals(ColorProvider(day = day.primaryContainer, night = night.primaryContainer), w.primaryContainer)
            assertEquals(ColorProvider(day = day.onPrimaryContainer, night = night.onPrimaryContainer), w.onPrimaryContainer)
            assertNotEquals(blue, w)
            // The app's own light or dark doesn't decide: the launcher draws widgets.
            assertEquals(w, WidgetAccent.of(Appearance(mode = ThemeMode.LIGHT, accent = accent)))
        }
    }

    @Test
    fun wallpaperWidgetsUseTheSystemsColoursFromAndroid12() {
        val w = WidgetAccent.of(Appearance(accent = Accent.PINK, wallpaper = true), sdk = 31)
        assertEquals(ColorProvider(R.color.widget_wallpaper_primary), w.primary)
        assertEquals(ColorProvider(R.color.widget_wallpaper_primary_container), w.primaryContainer)
        assertEquals(ColorProvider(R.color.widget_wallpaper_on_primary_container), w.onPrimaryContainer)
        assertEquals(WidgetAccent.of(Appearance(accent = Accent.PINK)), WidgetAccent.of(Appearance(accent = Accent.PINK, wallpaper = true), sdk = 30))
    }
}
