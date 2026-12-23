package app.printjet

import android.app.Application
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performScrollTo
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.imports.OtherApp
import app.printjet.ui.LocalWindowFolds
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.WindowFold
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Folding and unfolding a Galaxy Z Fold resizes the window: MainActivity handles that itself, so
 * the open document, its settings and the screen stay as they were. And a half-open hinge puts
 * the print screen's two panes either side of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FoldContinuityTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @Test
    fun manifestHandlesFoldingItself() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val info = app.packageManager.getActivityInfo(android.content.ComponentName(app, MainActivity::class.java), 0)
        val handled = info.configChanges
        for ((name, bit) in listOf(
            "orientation" to android.content.pm.ActivityInfo.CONFIG_ORIENTATION,
            "screenSize" to android.content.pm.ActivityInfo.CONFIG_SCREEN_SIZE,
            "smallestScreenSize" to android.content.pm.ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE,
            "screenLayout" to android.content.pm.ActivityInfo.CONFIG_SCREEN_LAYOUT,
            "uiMode" to android.content.pm.ActivityInfo.CONFIG_UI_MODE,
            "navigation" to android.content.pm.ActivityInfo.CONFIG_NAVIGATION,
            "keyboard" to android.content.pm.ActivityInfo.CONFIG_KEYBOARD
        )) assertTrue("configChanges lacks $name", handled and bit != 0)
        // Density changes still recreate the activity (resources are reloaded then).
        assertEquals(0, handled and android.content.pm.ActivityInfo.CONFIG_DENSITY)
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, info.screenOrientation)
    }

    @Test
    @Config(qualifiers = "w411dp-h659dp-xxhdpi")
    fun unfoldingKeepsTheActivityTheDocumentAndItsSettings() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val photo = File(app.cacheDir, "fold.png").also { f ->
            val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(0xFF7C4DFF.toInt())
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // Opened from the cover screen, as Share → PrintJet does.
        val share = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, OtherApp.start().give("fold.png", photo.readBytes(), "image/png"))
        val controller = Robolectric.buildActivity(MainActivity::class.java, share).setup()
        val activity = controller.get()
        val model = ViewModelProvider(activity)[AppModel::class.java]
        waitFor { model.document.value is DocState.Ready }
        val doc = (model.document.value as DocState.Ready).doc
        model.update(model.settings.value.copy(copies = 2, color = false))
        val settings = model.settings.value

        // Unfold: the inner screen, landscape.
        controller.configurationChange(resized(activity, 932, 704))
        ShadowLooper.idleMainLooper()

        assertSame("the activity was recreated", activity, controller.get())
        assertTrue(!activity.isFinishing && !activity.isDestroyed)
        assertSame(model, ViewModelProvider(controller.get())[AppModel::class.java])
        assertSame(doc, (model.document.value as DocState.Ready).doc)
        assertEquals(settings, model.settings.value)
        assertEquals(932, controller.get().resources.configuration.screenWidthDp)

        // Fold again: the cover screen.
        controller.configurationChange(resized(activity, 411, 659))
        ShadowLooper.idleMainLooper()
        assertSame(activity, controller.get())
        assertSame(doc, (model.document.value as DocState.Ready).doc)
        assertEquals(2, model.settings.value.copies)

        // A density change (Display size in Android's settings) still recreates the activity, and
        // the document comes through that as before (the model outlives the activity).
        controller.configurationChange(Configuration(activity.resources.configuration).apply { densityDpi = 360 })
        ShadowLooper.idleMainLooper()
        val recreated = controller.get()
        assertTrue(recreated !== activity)
        val again = ViewModelProvider(recreated)[AppModel::class.java]
        assertSame(model, again)
        assertSame(doc, (again.document.value as DocState.Ready).doc)
        assertEquals(2, again.settings.value.copies)
        controller.pause().stop().destroy()
    }

    /** [activity]'s configuration in a window of [w] × [h] dp, as folding or unfolding gives it. */
    private fun resized(activity: android.app.Activity, w: Int, h: Int): Configuration =
        Configuration(activity.resources.configuration).apply {
            screenWidthDp = w
            screenHeightDp = h
            smallestScreenWidthDp = minOf(w, h)
            orientation = if (w > h) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            screenLayout = (screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK.inv()) or
                if (minOf(w, h) >= 600) Configuration.SCREENLAYOUT_SIZE_LARGE else Configuration.SCREENLAYOUT_SIZE_NORMAL
        }

    /** Book posture on the inner screen: the preview ends at the hinge and the controls start after it. */
    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun panesSitEitherSideOfAVerticalHinge() {
        val density = 2f
        val hingeDp = 352f
        val panes = printScreenPanes(listOf(WindowFold((hingeDp * density).toInt(), 0, (hingeDp * density).toInt(), 2000, vertical = true, separating = true)))
        val (preview, controls) = panes
        assertTrue("preview $preview ends at the hinge", preview.right <= hingeDp * density + 1)
        assertTrue("controls $controls start at the hinge", controls.left >= hingeDp * density - 1)
        assertTrue(preview.width > 300 * density && controls.width > 300 * density)
    }

    /** Tabletop: the preview above the hinge, the controls below it. */
    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun panesSitAboveAndBelowAHorizontalHinge() {
        val density = 2f
        // The hinge in window pixels, half way down the window (status bar included).
        val window = rule.activity.window.decorView
        rule.waitForIdle()
        val y = (window.height.takeIf { it > 0 } ?: (704 * 2)) / 2
        val (preview, controls) = printScreenPanes(listOf(WindowFold(0, y, 4000, y, vertical = false, separating = true)))
        val compose = composeTopInWindow()
        assertTrue("preview $preview above the hinge at $y", preview.bottom + compose <= y + 1)
        assertTrue("controls $controls below the hinge at $y", controls.top + compose >= y - 1)
        assertTrue(preview.width > 900 * density - 2)
    }

    /** The print screen's two panes' bounds in the root, with [folds] reported for the window. */
    /**
     * Rotating the unfolded inner screen switches the print screen between two panes and one
     * column: the controls stay scrolled where they were and an open option sheet stays open.
     */
    @Test
    @Config(qualifiers = "w932dp-h932dp-xhdpi")
    fun switchingPanesKeepsTheControlsWhereTheyWere() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        var size by mutableStateOf(DpSize(932.dp, 704.dp))
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize()) {
                    Surface(Modifier.size(size), color = MaterialTheme.colorScheme.background) {
                        PrintJetApp(model, checkUpdates = false)
                    }
                }
            }
        }
        val photos = (1..3).map { i ->
            File(app.cacheDir, "turn-$i.png").also { f ->
                val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(0xFF1EA7C8.toInt())
                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        model.open(photos.map { Uri.fromFile(it) })
        waitFor { model.document.value is DocState.Ready }
        settle()
        val paperRow = hasText("Paper and quality") and hasClickAction()
        // Landscape: two panes. Scroll the controls to their end and open Paper and quality.
        rule.onNode(paperRow).performScrollTo()
        settle()
        rule.onNode(paperRow).assertIsDisplayed().performClick()
        settle()
        rule.onNodeWithText("Paper size").assertExists()

        // Portrait: one column, the preview above the controls.
        size = DpSize(704.dp, 932.dp)
        settle()
        rule.onNodeWithText("Paper size").assertExists()
        // (Done's own action: Robolectric doesn't move the sheet's window with the test's size.)
        rule.onNodeWithText("Done").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        rule.onNodeWithText("Paper size").assertDoesNotExist()
        rule.onNode(paperRow).assertIsDisplayed()
        val preview = rule.onNodeWithTag("print-preview-pane").fetchSemanticsNode().boundsInRoot
        val controls = rule.onNodeWithTag("print-controls-pane").fetchSemanticsNode().boundsInRoot
        assertTrue("one column: preview $preview above controls $controls", preview.bottom <= controls.top + 1)
        assertTrue("the preview has scrolled up, out of the way: $preview", preview.bottom < 380 * 2f)

        // And back: still at the end.
        size = DpSize(932.dp, 704.dp)
        settle()
        rule.onNode(paperRow).assertIsDisplayed()
    }

    private fun settle() {
        repeat(4) {
            rule.mainClock.advanceTimeBy(500)
            rule.waitForIdle()
            ShadowLooper.idleMainLooper()
        }
    }

    private fun printScreenPanes(folds: List<WindowFold>): Pair<Rect, Rect> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        rule.setContent {
            CompositionLocalProvider(LocalWindowFolds provides folds) {
                PrintJetTheme(darkTheme = false) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PrintJetApp(model, checkUpdates = false)
                    }
                }
            }
        }
        val photo = File(app.cacheDir, "hinge.png").also { f ->
            val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(0xFF1EA7C8.toInt())
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        model.open(listOf(Uri.fromFile(photo)))
        waitFor { model.document.value is DocState.Ready }
        repeat(3) {
            rule.mainClock.advanceTimeBy(700)
            rule.waitForIdle()
            ShadowLooper.idleMainLooper()
        }
        val preview = rule.onNodeWithTag("print-preview-pane").fetchSemanticsNode().boundsInRoot
        val controls = rule.onNodeWithTag("print-controls-pane").fetchSemanticsNode().boundsInRoot
        return preview to controls
    }

    /** Where the Compose content starts in the window (under the status bar in this test activity). */
    private fun composeTopInWindow(): Float {
        val loc = IntArray(2)
        rule.activity.findViewById<android.view.View>(android.R.id.content).getLocationInWindow(loc)
        return loc[1].toFloat()
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
    }
}
