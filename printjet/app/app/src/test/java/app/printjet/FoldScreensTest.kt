package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.LocalWindowFolds
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.WindowFold
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * The screens at the Galaxy Z Fold8's and Fold8 Ultra's window sizes, saved as PNGs to
 * $PRINTJET_SHOTS/fold (default /tmp/printjet-shots/fold): Home, Printers, Settings, the print
 * screen with a document, the Paper and quality sheet and the job screen; on the cover screen
 * also at 200 % text, and on the inner screen half open (book and tabletop). Each run also checks
 * that Print is on screen and inside the window.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FoldScreensTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w411dp-h659dp-xxhdpi")
    fun fold8Cover() = capture("cover")

    @Test
    @Config(qualifiers = "w411dp-h659dp-xxhdpi")
    fun fold8CoverLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        capture("cover-200")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun fold8InnerLandscape() = capture("inner-landscape")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun fold8InnerPortrait() = capture("inner-portrait")

    @Test
    @Config(qualifiers = "w841dp-h757dp-xhdpi")
    fun ultraInner() = capture("ultra-inner")

    /** Half open like a book: the hinge down the middle of the portrait inner screen. */
    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun fold8Book() = capture("book", short = true) { w, _ -> listOf(WindowFold(w / 2, 0, w / 2, 4000, vertical = true, separating = true)) }

    /** Half open on a table: the hinge across the middle of the landscape inner screen. */
    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun fold8Tabletop() = capture("tabletop", short = true, viewer = true) { _, h -> listOf(WindowFold(0, h / 2, 4000, h / 2, vertical = false, separating = true)) }

    private fun capture(
        prefix: String,
        short: Boolean = false,
        viewer: Boolean = false,
        folds: (windowWidth: Int, windowHeight: Int) -> List<WindowFold> = { _, _ -> emptyList() }
    ) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        val window = rule.activity.window.decorView
        rule.waitForIdle()
        val reported = folds(window.width.takeIf { it > 0 } ?: 1, window.height.takeIf { it > 0 } ?: 1)
        rule.setContent {
            CompositionLocalProvider(LocalWindowFolds provides reported) {
                PrintJetTheme(darkTheme = false) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PrintJetApp(model, checkUpdates = false)
                    }
                }
            }
        }
        settle()
        save("$prefix-01-home")
        if (!short) {
            tab("Printers")
            save("$prefix-02-printers")
            tab("Settings")
            save("$prefix-03-settings")
            tab("Home")
        }

        val photos = listOf(
            samplePhoto(app, "f-beach.png", 1600, 1100, 0xFF1EA7C8.toInt(), 0xFFFFD27A.toInt()),
            samplePhoto(app, "f-hills.png", 1200, 1600, 0xFF7C4DFF.toInt(), 0xFFFF8A65.toInt()),
            samplePhoto(app, "f-city.png", 1600, 1000, 0xFF101A3A.toInt(), 0xFFE23D8C.toInt())
        )
        model.open(photos.map { Uri.fromFile(it) })
        waitFor { model.document.value is DocState.Ready }
        settle(rounds = 6)
        save("$prefix-04-print")
        // Print is on screen, inside the window, without scrolling.
        val print = rule.onNode(hasText("Print") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("Print $print inside $root", print.bottom <= root.bottom + 1 && print.top >= root.top && print.right <= root.right + 1)

        if (viewer) {
            rule.onNodeWithContentDescription("Sheet 1").performClick()
            settle(rounds = 4)
            save("$prefix-05-viewer")
            rule.onNodeWithContentDescription("Close full screen").performClick()
            settle()
        }
        if (short) return

        rule.onNodeWithText("Paper and quality").performScrollTo().performClick()
        settle()
        save("$prefix-05-paper-sheet")
        rule.onNodeWithText("Done").performClick()
        settle()

        // The printer picker, from the print screen's printer row.
        rule.onNodeWithContentDescription("Change printer").performScrollTo().performClick()
        settle()
        save("$prefix-05b-printer-picker")
        rule.onAllNodesWithText("EPSON XP-4100 Series").onLast().performClick()
        settle()

        model.print(listOf(0, 1, 2))
        runPrintService(app)
        waitFor { model.job.value?.stage is JobStage.Done }
        settle()
        save("$prefix-06-job-done")
    }

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onRoot() =
        onNode(androidx.compose.ui.test.isRoot())

    private fun tab(name: String) {
        rule.onNode(hasText(name) and hasClickAction()).performClick()
        settle()
    }

    private fun runPrintService(app: Application) {
        val intent = org.robolectric.Shadows.shadowOf(app).nextStartedService
        org.robolectric.Robolectric.buildService(PrintJobService::class.java, intent).create().startCommand(0, 1)
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(50)
        }
    }

    private fun settle(rounds: Int = 3) {
        repeat(rounds) {
            rule.mainClock.advanceTimeBy(700)
            rule.waitForIdle()
            Thread.sleep(250)
            ShadowLooper.idleMainLooper()
        }
        rule.waitForIdle()
    }

    private fun samplePhoto(app: Application, name: String, w: Int, h: Int, sky: Int, glow: Int): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), sky, glow, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = 0xFFFFF3C4.toInt()
        c.drawCircle(w * 0.7f, h * 0.38f, minOf(w, h) * 0.12f, p)
        val f = File(app.cacheDir, name)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return f
    }

    /** The window, with an open sheet or dialog drawn over it. */
    private fun save(name: String) {
        val host = rule.activity.window.decorView
        rule.waitForIdle()
        val width = host.width.takeIf { it > 0 } ?: 1080
        val height = host.height.takeIf { it > 0 } ?: 2340
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        host.draw(canvas)
        val dialog = ShadowDialog.getLatestDialog()
        val sheet = dialog?.window?.decorView
        if (dialog?.isShowing == true && sheet != null) {
            if (sheet.width == 0 || sheet.height == 0) {
                sheet.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                sheet.layout(0, 0, width, height)
            }
            sheet.draw(canvas)
        }
        val dir = File(System.getenv("PRINTJET_SHOTS") ?: "/tmp/printjet-shots", "fold")
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("saved $name ${bitmap.width}x${bitmap.height}")
    }
}
