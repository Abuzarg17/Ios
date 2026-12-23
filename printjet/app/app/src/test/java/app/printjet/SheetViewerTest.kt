package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.SheetZoom
import app.printjet.ui.sheetLabel
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * The owner: "When we attach any files… there is a small preview. When I click it, it should open
 * in a full screen. Let me zoom and see what it is." A tap on the preview opens every sheet full
 * screen; Back or the close button closes it, leaving the print screen open.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SheetViewerTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun photos(n: Int): List<Uri> = (0 until n).map { i ->
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 70f, 0.6f, 0.9f)))
        val f = File(app.cacheDir, "viewer-$i.png")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Uri.fromFile(f)
    }

    private fun openApp(pages: Int): AppModel {
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PrintJetApp(model, checkUpdates = false)
                }
            }
        }
        model.open(photos(pages))
        waitFor { model.document.value is DocState.Ready }
        settle(4)
        return model
    }

    private val viewer get() = rule.onNodeWithTag("sheet-viewer")

    /** What TalkBack says of the sheet [label] in the viewer: fitted, or how far zoomed. */
    private fun zoomState(label: String): String? =
        rule.onNodeWithContentDescription(label, useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun aTapOnThePreviewOpensTheViewerAndCloseShutsIt() {
        val model = openApp(3)
        val sheet = rule.onNodeWithContentDescription("Sheet 1")
        // TalkBack says what a tap does.
        assertEquals("Open full screen", sheet.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        sheet.performClick()
        settle()
        viewer.assertExists()
        rule.onNodeWithText("Sheet 1 of 3").assertIsDisplayed()
        rule.onNodeWithText("photo 1").assertExists()

        rule.onNodeWithContentDescription("Close full screen").performClick()
        settle()
        viewer.assertDoesNotExist()
        assertTrue("the print screen stays open", model.document.value is DocState.Ready)
    }

    @Test
    fun systemBackClosesTheViewerNotThePrintScreen() {
        val model = openApp(2)
        rule.onNodeWithContentDescription("Sheet 1").performClick()
        settle()
        viewer.assertExists()
        val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
        rule.runOnIdle { dialog.onBackPressedDispatcher.onBackPressed() }
        settle()
        viewer.assertDoesNotExist()
        assertTrue("the print screen stays open", model.document.value is DocState.Ready)
    }

    @Test
    fun swipeMovesBetweenSheetsOnlyWhileNotZoomed() {
        openApp(3)
        rule.onNodeWithContentDescription("Sheet 1").performClick()
        settle()
        viewer.performTouchInput { swipeLeft() }
        settle()
        rule.onNodeWithText("Sheet 2 of 3").assertExists()

        // Double tap zooms in where tapped…
        viewer.performTouchInput { doubleClick(center) }
        settle()
        assertEquals("Zoomed 2.5 times", zoomState("Sheet 2 of 3"))
        // …and a one-finger swipe then moves the sheet, not to the next sheet.
        viewer.performTouchInput { swipeLeft() }
        settle()
        rule.onNodeWithText("Sheet 2 of 3").assertExists()
        // Double tap again: fitted.
        viewer.performTouchInput { doubleClick(center) }
        settle()
        assertEquals("Fitted to the screen", zoomState("Sheet 2 of 3"))

        // Pinch out zooms, up to 5×.
        viewer.performTouchInput {
            pinch(center - Offset(20f, 0f), center - Offset(500f, 0f), center + Offset(20f, 0f), center + Offset(500f, 0f))
        }
        settle()
        val zoomed = zoomState("Sheet 2 of 3")
        assertNotNull(zoomed)
        assertTrue(zoomed, zoomed!!.startsWith("Zoomed"))
    }

    /** Found while making the screenshots: the new document was laid out with the old one's page sizes. */
    @Test
    fun aDocumentOpenedStraightOverAnotherShowsItsOwnSheets() {
        val model = openApp(2)
        val first = (model.document.value as DocState.Ready).doc
        model.open(photos(3))
        // No frame in between: the screen goes straight from the first document to the second.
        waitFor { (model.document.value as? DocState.Ready)?.doc.let { it != null && it !== first } }
        settle(3)
        rule.onNodeWithText("3 pages").assertExists()
        rule.onNodeWithContentDescription("Sheet 1").performClick()
        settle()
        rule.onNodeWithText("Sheet 1 of 3").assertExists()
    }

    @Test
    fun theSheetLabelSaysFrontAndBack() {
        assertEquals("Sheet 2 of 5 · back", sheetLabel(3, 10, twoSided = true))
        assertEquals("Sheet 1 of 3 · front", sheetLabel(0, 5, twoSided = true))
        assertEquals("Sheet 2 of 5", sheetLabel(1, 5, twoSided = false))
    }

    @Test
    fun zoomKeepsThePointUnderTheFingersAndTheSheetInView() {
        val z = SheetZoom().apply {
            area = androidx.compose.ui.geometry.Size(1000f, 2000f)
            sheet = androidx.compose.ui.geometry.Size(1000f, 1400f)
        }
        // Pinch 2× around a point 200 px right of the centre: that point stays put.
        z.transform(Offset(700f, 1000f), 2f, Offset.Zero)
        assertEquals(2f, z.scale)
        assertEquals(Offset(-200f, 0f), z.offset)
        // Never past 5×, never dragged off the edge.
        z.transform(Offset(500f, 1000f), 10f, Offset(99999f, 99999f))
        assertEquals(5f, z.scale)
        assertEquals(Offset((1000f * 5 - 1000f) / 2, (1400f * 5 - 2000f) / 2), z.offset)
        // Pinching in stops at fitted, centred.
        z.transform(Offset(500f, 1000f), 0.01f, Offset.Zero)
        assertEquals(1f, z.scale)
        assertEquals(Offset.Zero, z.offset)
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(30)
        }
    }

    private fun settle(rounds: Int = 2) {
        repeat(rounds) {
            rule.mainClock.advanceTimeBy(700)
            rule.waitForIdle()
            Thread.sleep(150)
            ShadowLooper.idleMainLooper()
        }
        rule.waitForIdle()
    }
}
