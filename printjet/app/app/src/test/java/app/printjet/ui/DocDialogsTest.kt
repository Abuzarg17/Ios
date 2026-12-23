package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.FilesModel
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.text.DocText
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The dialogs of an open document that have a text field. In a class of its own, without a
 * graphics mode or a screen size: with those of DocScreenTest such a dialog never comes to rest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocDialogsTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val files by lazy { FilesModel(app) }
    private val printed = mutableListOf<File>()

    private fun pdf(pages: Int, password: String? = null) = File(tmp.root, "Garden.pdf").also { f ->
        PdfTools.init(app)
        PDDocument().use { d ->
            repeat(pages) { d.addPage(PDPage()) }
            if (password != null) d.protect(StandardProtectionPolicy("owner", password, AccessPermission()))
            d.save(f)
        }
    }

    private fun open(file: File): DocModel {
        val doc = runBlocking { files.library.add(file) }
        val viewer = DocModel(app)
        files.show(doc.id)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(color = MaterialTheme.colorScheme.background) { Box {
                    val docs by files.library.docs.collectAsState()
                    val shown by files.shown.collectAsState()
                    docs.firstOrNull { it.id == shown }?.let { DocScreen(it, files, ToolHost({}, { f -> printed += f }), viewer) { files.show(null) } }
                } }
            }
        }
        return viewer
    }

    private fun there(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aPageIsGoneToFromTheMenuAndFromThePlace() {
        val viewer = open(pdf(12))
        rule.until { viewer.view.value is DocView.Pages }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Go to page").performScrollTo().performClick()
        rule.onNodeWithText("Go").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("13")
        rule.onNodeWithText("Go").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("7")
        rule.onNodeWithText("Go").performClick()
        rule.until { viewer.page == 6 }

        rule.onNodeWithTag("pages").performTouchInput { swipeUp() }
        rule.until { rule.onAllNodes(hasText(" of 12", substring = true) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasText(" of 12", substring = true) and hasClickAction()).performClick()
        rule.until { there("1 to 12") }
    }

    @Test
    fun aPlaceFoundInTheOpenDocumentComesIntoView() {
        val viewer = open(pdf(6))
        rule.until { viewer.view.value is DocView.Pages }
        // As if it had been read before.
        DocText.keep(files.library, files.library.docs.value.single(), List(6) { "Parsley and carrots in bed ${it + 1}" })
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Search in document").performScrollTo().performClick()
        rule.until { there("Type a word.") }
        rule.onNode(hasSetTextAction()).performTextReplacement("bed 3")
        rule.until { there("Found once") }
        // Without a graphics mode no touch gets to what is in a sheet; FileDialogsTest taps on the same line.
        rule.onNodeWithText("Page 3").performSemanticsAction(SemanticsActions.OnClick)
        rule.until { viewer.page == 2 }
        assertFalse("the search has gone", there("Found once"))
    }

    @Test
    fun aLockedPdfAsksForItsPassword() {
        val viewer = open(pdf(3, "1234"))
        rule.until { there("Enter password") }
        rule.onNode(hasSetTextAction()).performTextInput("4321")
        rule.onNodeWithText("Open").performClick()
        rule.until { there("That password doesn't open Garden. Try again.") }
        rule.onNode(hasSetTextAction()).performTextReplacement("1234")
        rule.onNodeWithText("Open").performClick()
        rule.until { viewer.view.value is DocView.Pages }
        assertFalse(there("Enter password"))

        // Once is enough: the menu prints what is open.
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Print").performScrollTo().performClick()
        rule.until { printed.isNotEmpty() }
        assertFalse(PDDocument.load(printed.single()).use { it.isEncrypted })
    }

    @Test
    fun theNameInTheBarRenames() {
        open(pdf(1)).let { v -> rule.until { v.view.value is DocView.Pages } }
        rule.onNodeWithText("Garden").performClick()
        rule.until { there("Rename file") }
    }
}
