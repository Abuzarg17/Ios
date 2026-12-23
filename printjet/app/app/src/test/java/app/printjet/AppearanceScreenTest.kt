package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.AccentSchemes
import app.printjet.ui.AppearancePanel
import app.printjet.ui.BlueDark
import app.printjet.ui.BlueLight
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.PrinterPickerSheet
import app.printjet.widget.GlanceState
import app.printjet.widget.LocalWidgetAccent
import app.printjet.widget.StatusWidgetContent
import app.printjet.widget.WidgetAccent
import app.printjet.widget.WidgetSnapshot
import app.printjet.widget.WidgetTheme
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Settings → Appearance on screen: the choice is drawn from the first frame, a change in
 * Settings redraws the app at once and is saved, System default follows the phone, sheets and
 * the system bars match the app, the swatches are labelled radio buttons, and the widgets
 * take the accent. Colours are checked in the drawn pixels.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AppearanceScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun clean() {
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        AppearanceStore.clear(app)
        PrintJobs.reset()
    }

    @After
    fun forget() = AppearanceStore.clear(app)

    /** The app as MainActivity starts it, with [saved] already chosen in an earlier run. */
    private fun model(saved: Appearance? = null): AppModel {
        saved?.let { AppearanceStore.write(app, it) }
        return AppModel(app).also {
            it.setDemo(true)
            it.choose(DemoPrinters.list[1])
        }
    }

    /** The window as drawn. */
    private fun screen(): Bitmap {
        rule.waitForIdle()
        val host = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(bitmap))
        return bitmap
    }

    private fun near(a: Int, b: Int) =
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)) <= 1 &&
            abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)) <= 1 &&
            abs((a and 0xFF) - (b and 0xFF)) <= 1

    /** How many pixels are [color]. */
    private fun Bitmap.count(color: Color): Int {
        val want = color.toArgb()
        val px = IntArray(width * height)
        getPixels(px, 0, width, 0, 0, width, height)
        return px.count { near(it, want) }
    }

    /** The colour behind everything, from a corner of the screen. */
    private fun Bitmap.background(): Int = getPixel(4, 4)

    private fun hex(argb: Int) = "#%08X".format(argb)

    /** Many pixels of [color]: a filled shape, not stray edge pixels. */
    private fun assertDrawn(what: String, color: Color, shot: Bitmap, atLeast: Int) {
        val n = shot.count(color)
        assertTrue("$what: $n pixels of ${hex(color.toArgb())}", n >= atLeast)
    }

    /** No filled shape in [color] (a few antialiased edge pixels may match by chance). */
    private fun assertNotDrawn(what: String, color: Color, shot: Bitmap) {
        val n = shot.count(color)
        assertTrue("$what: $n pixels of ${hex(color.toArgb())}", n < 100)
    }

    private fun assertBackground(expected: Color, shot: Bitmap) =
        assertTrue("background ${hex(shot.background())}, expected ${hex(expected.toArgb())}", near(expected.toArgb(), shot.background()))

    @Test
    fun theSavedThemeIsDrawnFromTheFirstFrame() {
        val model = model(Appearance(ThemeMode.DARK, Accent.GREEN))
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        val shot = screen()
        assertBackground(BlueDark.background, shot)
        val green = AccentSchemes.dark(Accent.GREEN)
        // Home's tiles (container colour) and logo (the accent at full strength) are green…
        assertDrawn("green tiles", green.primaryContainer, shot, 5_000)
        assertDrawn("green logo", AccentSchemes.light(Accent.GREEN).primary, shot, 2_000)
        // …and nothing is in PrintJet's blue.
        assertNotDrawn("blue tiles", BlueDark.primaryContainer, shot)
        assertNotDrawn("blue logo", BlueLight.primary, shot)
    }

    @Test
    fun settingsChangesTheThemeAtOnceAndSavesIt() {
        val model = model()
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        assertBackground(BlueLight.background, screen())

        rule.onNodeWithText("Settings").performClick()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Dark"))
        rule.onNodeWithText("Dark").performClick()
        rule.onNode(hasText("Dark") and isSelectable()).assertIsSelected()
        rule.onNode(hasText("System default") and isSelectable()).assertIsNotSelected()
        assertEquals(Appearance(mode = ThemeMode.DARK), model.appearance.value)
        assertEquals(Appearance(mode = ThemeMode.DARK), AppearanceStore.read(app))
        assertBackground(BlueDark.background, screen())

        rule.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Green"))
        rule.onNodeWithContentDescription("Green").performClick()
        rule.onNodeWithContentDescription("Green").assertIsSelected()
        rule.onNodeWithContentDescription("Blue").assertIsNotSelected()
        rule.onNodeWithText("Green").assertExists() // "Accent colour: Green"
        assertEquals(Appearance(ThemeMode.DARK, Accent.GREEN), model.appearance.value)
        assertEquals(Appearance(ThemeMode.DARK, Accent.GREEN), AppearanceStore.read(app))
        // The selected tab's pill, under the list, is now green's.
        val shot = screen()
        assertDrawn("green tab", AccentSchemes.dark(Accent.GREEN).secondaryContainer, shot, 2_000)
        assertNotDrawn("blue tab", BlueDark.secondaryContainer, shot)
    }

    /** The phone is dark here. Light overrides it; System default follows it again. */
    @Test
    @Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
    fun systemDefaultFollowsThePhoneAgain() {
        val model = model()
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        assertBackground(BlueDark.background, screen())
        model.setAppearance(Appearance(mode = ThemeMode.LIGHT))
        assertBackground(BlueLight.background, screen())
        model.setAppearance(Appearance(mode = ThemeMode.SYSTEM))
        assertBackground(BlueDark.background, screen())
    }

    @Test
    fun systemBarIconsAndWindowFollowTheAppsTheme() {
        val model = model(Appearance(mode = ThemeMode.DARK))
        rule.setContent { PrintJetRoot(model, checkUpdates = false, onTheme = { dark, bg -> rule.activity.systemBars(dark, bg) }) }
        rule.waitForIdle()
        val window = rule.activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertFalse(bars.isAppearanceLightStatusBars)
        assertFalse(bars.isAppearanceLightNavigationBars)
        assertEquals(BlueDark.background.toArgb(), (window.decorView.background as ColorDrawable).color)

        model.setAppearance(Appearance(mode = ThemeMode.LIGHT, accent = Accent.PINK))
        rule.waitForIdle()
        assertTrue(bars.isAppearanceLightStatusBars)
        assertTrue(bars.isAppearanceLightNavigationBars)
        assertEquals(BlueLight.background.toArgb(), (window.decorView.background as ColorDrawable).color)
    }

    /** Material's bottom sheets colour their own bar icons by isSystemInDarkTheme(). */
    @Test
    fun sheetsFollowTheAppsThemeNotThePhones() {
        val model = model()
        var phone: Boolean? = null
        var inside: Boolean? = null
        var widths = 0 to 0
        rule.setContent {
            phone = isSystemInDarkTheme()
            val outer = LocalConfiguration.current.screenWidthDp
            PrintJetTheme(darkTheme = true) {
                inside = isSystemInDarkTheme()
                widths = outer to LocalConfiguration.current.screenWidthDp
                PrinterPickerSheet(model, onDismiss = {})
            }
        }
        rule.waitForIdle()
        assertEquals(false, phone)
        assertEquals(true, inside)
        assertEquals(widths.first, widths.second)
        val window = ShadowDialog.getLatestDialog().window!!
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertFalse(bars.isAppearanceLightStatusBars)
        assertFalse(bars.isAppearanceLightNavigationBars)
    }

    /**
     * The theme changes while a sheet is open: System default when the phone turns dark at
     * sunset, or the quick-settings toggle. MainActivity redraws instead of restarting
     * (configChanges="uiMode"), so the sheet stays open. Material sets its window's bar icons
     * once, when it opens; they must follow the theme, or they're dark on the dark sheet.
     */
    @Test
    fun anOpenSheetsBarIconsFollowAThemeChange() {
        val model = model()
        var dark by mutableStateOf(false)
        rule.setContent { PrintJetTheme(darkTheme = dark) { PrinterPickerSheet(model, onDismiss = {}) } }
        rule.waitForIdle()
        val window = ShadowDialog.getLatestDialog().window!!
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertTrue("light: dark status bar icons", bars.isAppearanceLightStatusBars)
        assertTrue("light: dark navigation bar icons", bars.isAppearanceLightNavigationBars)

        dark = true
        rule.waitForIdle()
        assertFalse("dark: light status bar icons", bars.isAppearanceLightStatusBars)
        assertFalse("dark: light navigation bar icons", bars.isAppearanceLightNavigationBars)

        dark = false
        rule.waitForIdle()
        assertTrue("light again", bars.isAppearanceLightStatusBars)
        assertTrue("light again", bars.isAppearanceLightNavigationBars)
    }

    @Test
    fun swatchesAndRowsAreLabelledRadioButtons() {
        var chosen by mutableStateOf(Appearance(accent = Accent.TEAL))
        rule.setContent { PrintJetTheme { AppearancePanel(chosen, onChange = { chosen = it }, wallpaperAvailable = true) } }
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        for (accent in Accent.entries) {
            val swatch = rule.onNodeWithContentDescription(accent.label)
                .assert(radio)
                .assertHasClickAction()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            if (accent == Accent.TEAL) swatch.assertIsSelected() else swatch.assertIsNotSelected()
        }
        for (mode in ThemeMode.entries) {
            val row = rule.onNode(hasText(mode.label) and isSelectable()).assert(radio).assertHeightIsAtLeast(48.dp)
            if (mode == ThemeMode.SYSTEM) row.assertIsSelected() else row.assertIsNotSelected()
        }
        rule.onNodeWithContentDescription("Orange").performClick()
        assertEquals(Appearance(accent = Accent.ORANGE), chosen)
        rule.onNodeWithContentDescription("Orange").assertIsSelected()
        rule.onNodeWithContentDescription("Teal").assertIsNotSelected()
        rule.onNodeWithText("Light").performClick()
        assertEquals(Appearance(ThemeMode.LIGHT, Accent.ORANGE), chosen)
    }

    @Test
    fun wallpaperColoursTurnOnAndATappedColourTurnsThemOff() {
        var chosen by mutableStateOf(Appearance(accent = Accent.TEAL))
        rule.setContent { PrintJetTheme { AppearancePanel(chosen, onChange = { chosen = it }, wallpaperAvailable = true) } }
        rule.onNodeWithText("Match the colours of your wallpaper").assertExists()
        rule.onNode(isToggleable()).assertIsEnabled().assertIsOff().performClick()
        assertEquals(Appearance(accent = Accent.TEAL, wallpaper = true), chosen)
        rule.onNode(isToggleable()).assertIsOn()
        rule.onNodeWithText("From your wallpaper. Tap a colour to use it instead.").assertExists()
        for (accent in Accent.entries) rule.onNodeWithContentDescription(accent.label).assertIsNotSelected()
        rule.onNodeWithContentDescription("Pink").performClick()
        assertEquals(Appearance(accent = Accent.PINK), chosen)
        rule.onNode(isToggleable()).assertIsOff()
    }

    /** Android 8-11: no wallpaper colours. Off, greyed, saying why; the accent still chosen. */
    @Test
    fun wallpaperColoursAreOffWithANoteBeforeAndroid12() {
        var changed: Appearance? = null
        rule.setContent {
            PrintJetTheme { AppearancePanel(Appearance(accent = Accent.INDIGO, wallpaper = true), onChange = { changed = it }, wallpaperAvailable = false) }
        }
        rule.onNodeWithText("Needs Android 12 or later").assertExists()
        rule.onNode(isToggleable()).assertIsNotEnabled().assertIsOff().performClick()
        assertNull(changed)
        rule.onNodeWithContentDescription("Indigo").assertIsSelected()
        rule.onNodeWithText("Indigo").assertExists()
    }

    /** The real Status widget content in [accent], as the launcher would get it. */
    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    private fun widget(accent: WidgetAccent): Bitmap {
        val snapshot = WidgetSnapshot(
            printerKey = "epson", printerName = "EPSON XP-4100 Series", host = "192.168.1.58",
            state = GlanceState.PRINTING, job = "Printing Holiday photos · 1/2", jobRunning = true
        )
        val result = runBlocking {
            GlanceRemoteViews().compose(app, DpSize(170.dp, 170.dp)) {
                CompositionLocalProvider(LocalWidgetAccent provides accent) { StatusWidgetContent(snapshot, app) }
            }
        }
        val view = result.remoteViews.apply(app, android.widget.FrameLayout(app))
        val size = (170 * app.resources.displayMetrics.density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, size, size)
        return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    /** The widgets take the accent saved in Settings, and change with it. */
    @Test
    fun widgetsAreDrawnInTheSavedAccent() {
        var seen: WidgetAccent? = null
        rule.setContent { WidgetTheme { seen = LocalWidgetAccent.current } }
        rule.waitForIdle()
        assertEquals(WidgetAccent.of(Appearance()), seen)
        assertDrawn("blue badge", BlueLight.primaryContainer, widget(seen!!), 1_000)

        AppModel(app).setAppearance(Appearance(mode = ThemeMode.DARK, accent = Accent.GREEN))
        rule.waitForIdle()
        assertEquals(WidgetAccent.of(Appearance(accent = Accent.GREEN)), seen)
        val green = widget(seen!!)
        // The phone is light: the widget's light side, whatever the app's own choice.
        assertDrawn("green badge", AccentSchemes.light(Accent.GREEN).primaryContainer, green, 1_000)
        assertNotDrawn("blue badge", BlueLight.primaryContainer, green)
    }
}
