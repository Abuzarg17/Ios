package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.PrintJetRoot
import app.printjet.PrintJobs
import app.printjet.files.FilesModel
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An open document within the whole app: it has the screen for itself, and Back goes one step at a time. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xhdpi")
class DocInAppTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun there(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }

    /** The running job is one for the whole process: what another test left would lie over the app. */
    @Before
    fun noJobFromAnotherTest() = PrintJobs.reset()

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onTheInnerScreenTheRailGoesToo() = backClosesTheToolThenTheDocument()

    @Test
    fun backClosesTheToolThenTheDocument() {
        val f = File(tmp.root, "Plan.pdf")
        PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) }
        val model = AppModel(app)
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        val files = ViewModelProvider(rule.activity)[FilesModel::class.java]
        val doc = runBlocking { files.library.add(f) }

        rule.onNodeWithText("Files").performClick()
        rule.runOnIdle { files.show(doc.id) }
        rule.until { rule.onAllNodes(hasContentDescription("Page 1 of 2")).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("no tabs under a document", there("Printers"))
        rule.shot("app-document-${rule.activity.resources.configuration.screenWidthDp}")

        rule.onNodeWithText("Sign").performClick()
        rule.until { there("Sign PDF") }
        back()
        rule.until { !there("Sign PDF") }
        assertEquals("the document is still open", doc.id, files.shown.value)
        back()
        rule.until { there("Printers") }
        assertNull(files.shown.value)
    }

    @Test
    fun aFolderIsShownInPlaceOfTheOpenDocument() {
        val f = File(tmp.root, "Plan.pdf")
        PDDocument().use { d -> d.addPage(PDPage()); d.save(f) }
        val model = AppModel(app)
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        val files = ViewModelProvider(rule.activity)[FilesModel::class.java]
        val (doc, folder) = runBlocking { files.library.add(f) to files.library.addFolder("Pages of it") }
        rule.runOnIdle { files.show(doc.id) }
        rule.runOnIdle { model.openDoc.value = folder.id }
        rule.until { files.folder.value == folder.id }
        assertNull(files.shown.value)
        // Found by a search: the folder shows, not the list of what was found.
        rule.runOnIdle { files.openFolder(null); files.search("plan"); files.show(doc.id) }
        rule.runOnIdle { model.openDoc.value = folder.id }
        rule.until { files.folder.value == folder.id }
        assertNull(files.search.value)
    }
}
