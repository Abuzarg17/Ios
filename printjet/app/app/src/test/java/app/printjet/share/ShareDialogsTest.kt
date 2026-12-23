package app.printjet.share

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.convert.Format
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.share.FakeShareTools.Companion.pdf
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.ShareScreen
import app.printjet.ui.ToolHost
import app.printjet.until
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The dialogs with a field to type in. In a class of its own, without a graphics mode or a screen
 * size: with those of ShareScreenTest they never come to rest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareDialogsTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val model get() = ViewModelProvider(rule.activity)[ShareModel::class.java]
    private lateinit var media: FakeMedia

    @Before
    fun setUp() {
        ShareTools.current = FakeShareTools()
        media = Robolectric.buildContentProvider(FakeMedia::class.java).create("media").get()
    }

    @After
    fun tearDown() {
        ShareTools.current = object : ShareTools {}
    }

    private fun show(file: File) {
        rule.setContent {
            PrintJetTheme(darkTheme = false) { Surface(color = MaterialTheme.colorScheme.background) { ShareScreen(model, ToolHost({}, {})) } }
        }
        rule.runOnIdle { model.open(listOf(Uri.fromFile(file)), null) }
        done()
    }

    private fun done() {
        rule.until { model.work.value == null }
        rule.waitForIdle()
    }

    private fun type(field: String, text: String) = rule.onNode(hasText(field) and hasSetTextAction()).performTextReplacement(text)

    @Test
    fun aPasswordIsSetAndALetterThatCantBeUsedIsNamedAtOnce() {
        show(pdf(File(app.filesDir, "Contract.pdf"), 2))
        rule.onNodeWithText("Set password").performScrollTo().performClick()
        rule.onNodeWithText("The PDF opens only with it. Keep it somewhere safe.").assertExists()
        type("Password", "пароль")
        rule.onNodeWithText("Use English letters, numbers and signs.").assertExists("while the first field is typed")
        type("Password", "my key 7")
        type("Password again", "my key")
        rule.onNodeWithText("The passwords don't match.").assertExists()
        rule.onNodeWithText("Set").assertIsNotEnabled()
        type("Password again", "my key 7")
        rule.onNodeWithText("Set").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(ShareOptions(Format.PDF, password = "my key 7"), model.options.value)
        rule.onNodeWithText("The PDF opens only with it").assertExists()
    }

    @Test
    fun withoutFilesNothingIsAskedNorOverTheNextOnes() {
        val file = pdf(File(app.filesDir, "Contract.pdf"), 1)
        show(file)
        rule.onNodeWithText("Set password").performScrollTo().performClick()
        rule.onNodeWithText("Password again").assertExists()
        rule.runOnIdle { model.close() }
        rule.waitForIdle()
        rule.onNodeWithText("Password again").assertDoesNotExist()
        rule.runOnIdle { model.open(listOf(Uri.fromFile(file)), null) }
        done()
        rule.onNodeWithText("Set password").assertExists()
        rule.onNodeWithText("Password again").assertDoesNotExist()
    }

    @Test
    fun picturesOfOneDocumentAreNamedOnceForAll() {
        Recents.add(app, Recent("JPG", ShareTarget.SAVE))
        show(pdf(File(app.filesDir, "Contract.pdf"), 2))
        rule.until { rule.onAllNodesWithText("Save to…").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Save to…").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Name the pictures").assertExists()
        type("Contract", " ")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        type("Name", "My flat")
        rule.onNodeWithText("Save").performClick()
        done()
        rule.until { media.entries.size == 2 }
        assertNull(model.message.value)
        assertEquals(listOf("My flat_1.jpg", "My flat_2.jpg"), media.entries.values.map { it.getAsString("_display_name") })
        assertEquals("Contract", model.rules.value.items.single().title)
    }

    @Test
    fun aLockedPdfIsOpenedWithItsPassword() {
        show(File(app.filesDir, "Bank.pdf").also { PdfTools.protect(pdf(File(app.filesDir, "p.pdf"), 2), it, "1234") })
        rule.runOnIdle { model.set(model.options.value.copy(format = Format.TEXT)); model.start(ShareTarget.MORE) }
        rule.until { model.locked.value != null }
        rule.waitForIdle()
        type("Password", "no")
        rule.onNodeWithText("Open").performClick()
        rule.until { model.locked.value?.wrong == true }
        rule.waitForIdle()
        rule.onNodeWithText("That password doesn't open Bank. Try again.").assertExists()
        type("Password", "1234")
        rule.onNodeWithText("Open").performClick()
        done()
        assertNull(model.message.value)
    }
}
