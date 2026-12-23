package app.printjet

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.pages.PagesModel
import app.printjet.pdftools.PdfTools
import app.printjet.scan.ScanModel
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** What PrintJet does with a widget button or Quick Settings tile once it's open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickActionTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var model: AppModel

    @Before
    fun setUp() {
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        // No scan runs here, so no printer is ever found: a cold start that finds nothing.
        model = AppModel(app)
        rule.setContent { PrintJetApp(model, checkUpdates = false) }
        rule.waitForIdle()
    }

    private fun advance(ms: Long) {
        rule.mainClock.advanceTimeBy(ms)
        ShadowLooper.idleMainLooper()
        rule.waitForIdle()
    }

    /** The Scan screen's hint before the first page: only shown by the Scan screen. */
    private val scanHint = "Put the page face down on the glass"

    @Test
    fun scanOpensTheScanScreenOverAnOpenPrintScreen() {
        // A cold start that found no printer, with the test page open in the print screen.
        model.openTestPage()
        advance(1_000)
        assertNotNull(model.document.value)
        model.quickAction.value = QuickAction.SCAN
        advance(1_000)
        // PrintJet's own Scan screen, looking for scanners. It sits under the print screen, so
        // that was closed; before this merge Scan opened the printer's web page (or Printers).
        assertNull("the print screen made way", model.document.value)
        rule.onNodeWithText(scanHint, substring = true).assertExists()
        assertTrue("looking for scanners", ViewModelProvider(rule.activity)[ScanModel::class.java].isLooking)
        rule.onNodeWithContentDescription("Add printer by IP address").assertDoesNotExist()
        assertNull(model.quickAction.value)
    }

    @Test
    fun photosOpensThePickerAndTestPageThePreview() {
        model.quickAction.value = QuickAction.PHOTOS
        advance(100)
        assertNotNull("the photo picker was asked for", shadowOf(rule.activity).nextStartedActivityForResult)

        model.quickAction.value = QuickAction.TEST_PAGE
        advance(100)
        assertNotNull("the test page opens in the print screen", model.document.value)
    }

    @Test
    fun aShortcutClosesThePassportMaker() {
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Passport photo"))
        rule.onNodeWithText("Passport photo").performClick()
        advance(1_000)
        rule.onNodeWithText("Tap to upload").assertExists()

        // Scan from a widget or tile while the passport maker is open: it gets out of the way, so
        // Back from the Scan screen goes Home rather than back into it.
        model.quickAction.value = QuickAction.SCAN
        advance(1_000)
        rule.onNodeWithText("Tap to upload").assertDoesNotExist()
        rule.onNodeWithText(scanHint, substring = true).assertExists()
        assertNull(model.quickAction.value)
    }

    @Test
    fun aShortcutLeavesTheToolScreens() {
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Web page"))
        rule.onNodeWithText("Web page").performClick()
        advance(1_000)
        rule.onNodeWithText("Simplify page").assertExists()

        // The test page from a tile: the print screen opens, and Back from it goes Home rather
        // than to the Web page screen that was open under it.
        model.quickAction.value = QuickAction.TEST_PAGE
        advance(1_000)
        assertNotNull("the test page opens in the print screen", model.document.value)
        rule.onNodeWithText("Simplify page").assertDoesNotExist()
        assertNull(model.quickAction.value)
    }

    @Test
    fun aShortcutComesOverPagesThatArentSaved() {
        PdfTools.init(app)
        val file = File(app.filesDir, "Letter.pdf").also { f -> PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) } }
        rule.onNodeWithContentDescription("All tools").performClick()
        advance(1_000)
        rule.onNode(hasText("Edit") and isSelectable()).performClick()
        advance(1_000)
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Pages"))
        rule.onNodeWithText("Pages").performScrollTo().performClick()
        advance(1_000)
        val pages = ViewModelProvider(rule.activity)[PagesModel::class.java]
        rule.runOnIdle { pages.open(listOf(Uri.fromFile(file))) }
        rule.until { pages.busy.value == null && pages.edit.value != null }
        rule.runOnIdle { pages.delete(setOf(pages.edit.value!!.pages.first().id)) }

        model.quickAction.value = QuickAction.TEST_PAGE
        advance(1_000)
        assertNotNull("the test page opens in the print screen", model.document.value)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        advance(1_000)
        assertNull(model.document.value)
        rule.onNodeWithText("Not saved yet").assertExists()
        assertEquals("Back comes to the pages as they were", 1, pages.edit.value?.pages?.size)
    }
}
