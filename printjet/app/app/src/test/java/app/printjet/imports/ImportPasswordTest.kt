package app.printjet.imports

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.ui.ImportScreen
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.ToolHost
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Locked PDFs from another app. In a class of its own, without a graphics mode or a screen size:
 * with those of ImportScreenTest a text field in a dialog never comes to rest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImportPasswordTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var other: OtherApp
    private lateinit var model: AppModel

    @Before
    fun setUp() {
        PdfTools.init(app)
        other = OtherApp.start()
        model = AppModel(app)
    }

    private val locked by lazy {
        PDDocument().use { d ->
            d.addPage(PDPage())
            d.protect(StandardProtectionPolicy("open", "open", AccessPermission()))
            ByteArrayOutputStream().also { d.save(it) }.toByteArray()
        }
    }

    private fun isThere(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aWrongPasswordIsSaidUntilSomethingElseIsTyped() {
        rule.setContent { PrintJetTheme { ImportScreen(model, ToolHost(back = {}, print = {}), open = null) } }
        Importer.of(app).start(Incoming(listOf(other.give("Pay slip.pdf", locked)), foreign = true))
        rule.until { isThere("Add") }
        rule.onNodeWithText("Add").performClick()
        rule.until { isThere("Pay slip.pdf is locked.") }
        rule.onNode(hasSetTextAction()).performTextInput("no")
        rule.onNodeWithText("Open").performClick()
        val wrong = "That password doesn't open Pay slip.pdf. Try again."
        rule.until { isThere(wrong) }
        rule.onNode(hasSetTextAction()).performTextInput("o")
        assertFalse(isThere(wrong))
        rule.onNode(hasSetTextAction()).performTextReplacement("open")
        rule.onNodeWithText("Open").performClick()
        rule.until { Library.of(app).docs.value.size == 1 }
        PDDocument.load(Library.of(app).run { fileOf(docs.value.single()) }).use { assertFalse(it.isEncrypted) }
    }

    @Test
    fun backIsTheSecondButton() {
        val importer = Importer.of(app)
        fun back() = rule.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.setContent { PrintJetTheme { ImportScreen(model, ToolHost(back = {}, print = {}), open = null) } }
        // Chosen in PrintJet: this file is left out, the other one comes.
        val both = listOf(other.give("Pay slip.pdf", locked), other.give("Note.txt", "a".toByteArray()))
        importer.start(Incoming(both))
        rule.until { isThere("Pay slip.pdf is locked.") }
        back()
        rule.until { Library.of(app).docs.value.isNotEmpty() }
        assertEquals(listOf("Note.txt"), Library.of(app).docs.value.map { it.fileName })
        rule.until { !importer.isBusy }
        // From another app: nothing comes.
        importer.start(Incoming(both, foreign = true))
        rule.until { isThere("Add") }
        rule.onNodeWithText("Add").performClick()
        rule.until { isThere("Pay slip.pdf is locked.") }
        back()
        rule.until { !importer.isBusy }
        assertFalse(isThere("Enter password"))
        assertEquals(1, Library.of(app).docs.value.size)
    }
}
