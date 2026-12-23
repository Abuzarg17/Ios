package app.printjet.ui

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.DocState
import app.printjet.PrintJetApp
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.lock.Safe
import app.printjet.markup.MarkupModel
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** Choosing the files a tool works on: from My files, or from the phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FilePickerTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val lock = ItemLock("made up", false)
    private var time = 1_766_000_000_000

    private fun add(name: String, folder: String? = null, set: (Doc) -> Doc = { it }) = offMain {
        val f = File(app.cacheDir, name)
        if (name.endsWith(".pdf")) {
            PdfTools.init(app)
            PDDocument().use { d ->
                val page = PDPage().also(d::addPage)
                PDPageContentStream(d, page).use { it.setNonStrokingColor(30, 90, 160); it.addRect(60f, 500f, 400f, 200f); it.fill() }
                d.save(f)
            }
        } else f.writeText("made up")
        time += 86_400_000
        library.add(f, folder = folder) { set(it.copy(changed = time)) }
    }

    private fun folder(name: String, inside: String? = null, set: (Doc) -> Doc = { it }) = offMain { library.addFolder(name, inside, set) }

    private fun screen(content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        PrintJetTheme(darkTheme = false) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box { content() } } }
    }

    @Test
    fun onlyWhatTheToolTakesTheNewestFirst() {
        add("Old.pdf")
        add("Table.xlsx")
        val bills = folder("Bills")
        val deep = folder("Deep", bills.id)
        add("March.pdf", deep.id)
        val photos = folder("Photos")
        add("Photo.jpg", photos.id)
        val private = folder("Private") { it.copy(lock = lock) }
        add("Hidden.pdf", private.id)
        add("Safe.pdf", Library.SAFE)
        val binned = add("Binned.pdf")
        offMain { library.bin(listOf(binned.id)) }
        val tree = library.tree
        val pdf = setOf(Kind.PDF)
        fun names(docs: List<Doc>) = docs.map { it.name }
        assertEquals(listOf("March", "Old"), names(tree.choice(pdf, null, "")))
        assertEquals(listOf("March"), names(tree.choice(pdf, null, "mar")))
        assertEquals(listOf("March"), names(tree.choice(pdf, bills.id, "")))
        assertEquals("after its PIN", listOf("Hidden"), names(tree.choice(pdf, private.id, "")))
        assertEquals(listOf("Safe"), names(tree.choice(pdf, Library.SAFE, "")))
        assertEquals("anything", listOf("Photo", "March", "Table", "Old"), names(tree.choice(Kind.entries.toSet(), null, "")))
        assertEquals(listOf("Bills", "Private"), names(tree.choiceFolders(pdf, null)))
        assertEquals(listOf("Deep"), names(tree.choiceFolders(pdf, bills.id)))
        assertTrue(tree.offers(pdf))
        assertFalse(tree.offers(setOf(Kind.WORD)))
    }

    @Test
    fun withNothingThatFitsThePhonesPickerOpensAtOnce() {
        add("Table.xlsx")
        add("Safe.pdf", Library.SAFE)
        val got = mutableListOf<List<Uri>>()
        lateinit var choose: () -> Unit
        screen { choose = rememberFilePicker(setOf(Kind.PDF)) { got += it } }
        rule.runOnIdle { choose() }
        val asked = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action)
        assertEquals(listOf("application/pdf"), asked.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toList())
        rule.onNodeWithText("Choose a file").assertDoesNotExist()
        rule.runOnIdle { shadowOf(rule.activity).receiveResult(asked.intent, Activity.RESULT_CANCELED, null) }
        assertEquals(0, got.size)
        rule.runOnIdle { choose() }
        val again = shadowOf(rule.activity).nextStartedActivityForResult
        val uri = Uri.parse("content://made.up/1")
        rule.runOnIdle { shadowOf(rule.activity).receiveResult(again.intent, Activity.RESULT_OK, Intent().setData(uri)) }
        rule.until { got == listOf(listOf(uri)) }
    }

    @Test
    fun oneFileIsTakenWithATap() {
        val report = add("Report.pdf")
        val got = mutableListOf<List<Uri>>()
        lateinit var choose: () -> Unit
        screen { choose = rememberFilePicker(setOf(Kind.PDF)) { got += it } }
        rule.runOnIdle { choose() }
        rule.onNodeWithText("Choose a file").assertExists()
        rule.onNodeWithText("Photos").assertDoesNotExist()
        rule.onNodeWithText("Report").performClick()
        rule.until { got.size == 1 }
        assertEquals(listOf(library.uriOf(report)), got[0])
        rule.onNodeWithText("Choose a file").assertDoesNotExist()
        assertNull(shadowOf(rule.activity).nextStartedActivityForResult)
    }

    @Test
    fun severalComeInTheOrderTheyWereTickedBeforeThoseFromThePhone() {
        val a = add("Contract with a rather long name for a small phone.pdf")
        val b = add("Photo.jpg")
        val bills = folder("Bills")
        val c = add("March.pdf", bills.id)
        folder("Private") { it.copy(lock = lock) }
        val got = mutableListOf<List<Uri>>()
        lateinit var choose: () -> Unit
        screen { choose = rememberFilePicker(setOf(Kind.PDF, Kind.PICTURE), several = true) { got += it } }
        rule.runOnIdle { choose() }
        rule.onNodeWithText("Choose").assertIsNotEnabled()
        rule.onNodeWithText("Photo").performClick()
        rule.onNodeWithText("Bills").performClick()
        rule.onNodeWithText("Photo").assertDoesNotExist()
        rule.onNodeWithText("March").performClick()
        rule.onNodeWithContentDescription("Back to My files").performClick()
        rule.onNodeWithText(a.name).performClick()
        rule.onNodeWithText("Photo").performClick()
        rule.onNodeWithText("Photo").performClick()
        rule.until { rule.onAllNodesWithText("Choose 3 files").fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(1500)
        rule.shot("picker-several")
        rule.onNodeWithText("Choose 3 files").performClick()
        rule.until { got.size == 1 }
        assertEquals(listOf(c, a, b).map(library::uriOf), got[0])

        rule.runOnIdle { choose() }
        rule.onNodeWithText("Choose").assertIsNotEnabled()
        rule.onNodeWithText("March").performClick()
        rule.onNodeWithText("On this phone").performClick()
        val asked = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(listOf("application/pdf", "image/*"), asked.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toList())
        val uri = Uri.parse("content://made.up/1")
        rule.runOnIdle { shadowOf(rule.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().apply { clipData = ClipData.newRawUri("", uri) }) }
        rule.until { got.size == 2 }
        assertEquals(listOf(library.uriOf(c), uri), got[1])

        rule.runOnIdle { choose() }
        rule.onNodeWithText("Photos").performClick()
        assertTrue(shadowOf(rule.activity).nextStartedActivityForResult.intent.action.orEmpty().contains("PICK_IMAGES"))
    }

    @Test
    fun lockedDocumentsAndFoldersAskForTheirPin() {
        val secret = add("Secret.pdf") { it.copy(lock = lock) }
        val private = folder("Private") { it.copy(lock = lock) }
        add("Inside.pdf", private.id)
        add("In the Safe.pdf", Library.SAFE)
        val asked = mutableListOf<String>()
        var right = false
        val chosen = mutableListOf<Doc>()
        screen {
            FileChooser(
                library, setOf(Kind.PDF), false, emptyList(), { null }, {}, { chosen += it }, {}, {}, null, {},
                Unlock { docs, then -> asked += docs.map { it.name }; if (right) then() }, Safe(true, { it(Library.SAFE) }, {})
            )
        }
        rule.shot("picker-locked")
        rule.onNodeWithContentDescription("Locked").assertExists()
        rule.onNodeWithText("Secret").performClick()
        rule.onNodeWithText("Private").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Secret", "Private"), asked)
        assertEquals(0, chosen.size)
        right = true
        rule.onNodeWithText("Private").performClick()
        rule.onNodeWithText("Inside").assertExists()
        rule.onNodeWithContentDescription("Back to My files").performClick()
        rule.onNodeWithText("Safe").performClick()
        rule.onNodeWithText("In the Safe").assertExists()
        rule.onNodeWithContentDescription("Back to My files").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("nothing like it")
        rule.onNodeWithText("No file with this name.").assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement("sec")
        rule.onNodeWithText("Secret").performClick()
        assertEquals(listOf(secret.id), chosen.map { it.id })
    }

    @Test
    fun backGoesUpAFolderBeforeItClosesTheSheet() {
        val bills = folder("Bills")
        add("March.pdf", bills.id)
        add("Report.pdf")
        lateinit var choose: () -> Unit
        screen { choose = rememberFilePicker(setOf(Kind.PDF)) {} }
        rule.runOnIdle { choose() }
        rule.onNodeWithText("Bills").performClick()
        rule.onNodeWithText("Report").assertDoesNotExist()
        fun back() = rule.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        back()
        rule.onNodeWithText("Report").assertExists()
        back()
        rule.until { rule.onAllNodesWithText("Choose a file").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun largeTextFitsASmallPhone() {
        RuntimeEnvironment.setFontScale(2f)
        val bills = folder("Bills of this and last year")
        add("March.pdf", bills.id)
        add("Contract with a rather long name for a small phone.pdf")
        lateinit var choose: () -> Unit
        rule.setContent {
            PrintJetTheme(darkTheme = true) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box { choose = rememberFilePicker(setOf(Kind.PDF, Kind.PICTURE), several = true) {} } }
            }
        }
        rule.runOnIdle { choose() }
        rule.shot("picker-large-dark")
        for (t in listOf("On this phone", "Photos", "March", "Choose")) rule.onNodeWithText(t).assertIsDisplayed()
    }

    @Test
    fun aPdfToolOpenedWithoutAFileAsksForOneAtOnce() {
        add("Report.pdf")
        val given = add("Letter.pdf")
        val model = PdfToolsModel(app)
        var open by mutableStateOf(true)
        screen { if (open) PdfToolScreen(PdfTask.PROTECT, model, ToolHost({}, {})) }
        rule.onNodeWithText("On this phone").assertExists()
        rule.onNodeWithText("Report").performClick()
        rule.until { model.files.value.singleOrNull()?.name == "Report" }
        rule.onNodeWithText("On this phone").assertDoesNotExist()
        // Opened with one, it goes straight to work.
        rule.runOnIdle { open = false; model.close() }
        rule.waitForIdle()
        rule.runOnIdle { model.open(listOf(library.uriOf(given))); open = true }
        rule.until { model.files.value.singleOrNull()?.name == "Letter" }
        rule.onNodeWithText("On this phone").assertDoesNotExist()
    }

    private fun closeSheet() {
        rule.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.until { rule.onAllNodesWithText("On this phone").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun editPdfAsksAtOnceTooButNotAgain() {
        add("Report.pdf")
        val model = MarkupModel(app)
        screen { MarkupScreen(model, ToolHost({}, {})) }
        rule.onNodeWithText("On this phone").assertExists()
        closeSheet()
        // Whoever comes back without one finds the button.
        rule.onNodeWithText("Choose a file").performClick()
        rule.onNodeWithText("Report").performClick()
        rule.until { model.files.value.singleOrNull()?.name == "Report" }
    }

    @Test
    fun itWaitsWhileAnotherScreenLiesOverItsOwn() {
        add("Report.pdf")
        var covered by mutableStateOf(false)
        lateinit var choose: () -> Unit
        screen { BackLayer(covered) { choose = rememberFilePicker(setOf(Kind.PDF)) {} } }
        rule.runOnIdle { choose() }
        rule.onNodeWithText("Report").assertExists()
        rule.runOnIdle { covered = true }
        rule.onNodeWithText("Report").assertDoesNotExist()
        rule.runOnIdle { covered = false }
        rule.onNodeWithText("Report").assertExists()
    }

    @Test
    fun whatPrintJetCantReadIsOnlyForToolsThatTakeAnything() {
        add("Draft.odt")
        add("Letter.doc")
        var takes by mutableStateOf(Tool.LISTEN.takes)
        lateinit var choose: () -> Unit
        screen { choose = rememberFilePicker(takes) {} }
        rule.runOnIdle { choose() }
        rule.onNodeWithText("Letter").assertExists()
        rule.onNodeWithText("Draft").assertDoesNotExist()
        rule.onNodeWithText("On this phone").performClick()
        val types = shadowOf(rule.activity).nextStartedActivityForResult.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toList()
        assertTrue("$types", types.containsAll(listOf("application/pdf", "application/msword", "text/rtf", "application/vnd.ms-word.document.macroenabled.12")))
        rule.runOnIdle { takes = Kind.entries.toSet() }
        rule.onNodeWithText("Draft").assertExists()
    }

    /** Print and Word to PDF, like every other tile: My files first, and only what they take. */
    @Test
    fun theTilesThatPrintAskInMyFilesToo() {
        add("Table.xlsx")
        add("Draft.odt")
        add("Letter.docx")
        val photo = offMain {
            val f = File(app.cacheDir, "Photo.png")
            f.outputStream().use { Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
            library.add(f)
        }
        val model = AppModel(app).also { it.setDemo(true) }
        LastSection.set(app, Section.CONVERT)
        screen { PrintJetApp(model, checkUpdates = false) }
        fun press(text: String) = rule.onNode(hasText(text) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        fun offered() = listOf("Table", "Draft", "Letter", "Photo").filter { rule.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("All tools").performClick()
        press("Word to PDF")
        rule.onNodeWithText("On this phone").assertExists()
        assertEquals(listOf("Letter"), offered())
        closeSheet()
        press("Edit")
        press("Print")
        rule.onNodeWithText("On this phone").assertExists()
        assertEquals(listOf("Letter", "Photo"), offered())
        press("Photo")
        rule.until { model.document.value is DocState.Ready }
        assertEquals(listOf(photo.id), (model.document.value as DocState.Ready).doc.from.map { it.id })
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onAnUnfoldedFoldTurned() = onAFold("fold-wide")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun onAnUnfoldedFold() = onAFold("fold")

    private fun onAFold(name: String) {
        for (n in 1..12) add("Report $n.pdf")
        folder("Bills").let { add("March.pdf", it.id) }
        lateinit var choose: () -> Unit
        screen { choose = rememberFilePicker(setOf(Kind.PDF), several = true) {} }
        rule.runOnIdle { choose() }
        rule.shot("$name-picker")
        for (t in listOf("On this phone", "Bills", "Report 12", "Choose")) rule.onNodeWithText(t).assertIsDisplayed()
    }

    @Test
    fun whatIsTickedBehindAPinIsNotTickedAnyMoreAfterARestart() {
        add("Open.pdf")
        add("Secret.pdf") { it.copy(lock = lock) }
        val tester = StateRestorationTester(rule)
        val got = mutableListOf<List<Uri>>()
        lateinit var choose: () -> Unit
        // Ticked as if the PIN had been entered: the chooser is a screen of its own here.
        tester.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface { Box { choose = rememberFilePicker(setOf(Kind.PDF), several = true, unlock = Unlock { _, then -> then() }) { got += it } } }
            }
        }
        rule.runOnIdle { choose() }
        rule.onNodeWithText("Open").performClick()
        rule.onNodeWithText("Secret").performClick()
        rule.onNodeWithText("Choose 2 files").assertExists()
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Choose 1 file").performClick()
        rule.until { got.size == 1 }
        assertEquals(listOf("Open.pdf"), got[0].map { File(it.path!!).name })
    }

    @Test
    fun aPdfWithOnePageCantBeChosenForSplit() {
        add("One.pdf")
        val two = add("Two.pdf")
        offMain { library.update(two.id) { it.copy(pages = 2) } }
        val model = PdfToolsModel(app)
        screen { PdfToolScreen(PdfTask.SPLIT, model, ToolHost({}, {})) }
        rule.onNodeWithText("Only one page").assertExists()
        rule.shot("picker-split")
        rule.onNodeWithText("One").performClick()
        rule.waitForIdle()
        assertEquals(0, model.files.value.size)
        rule.onNodeWithText("Two").performClick()
        rule.until { model.files.value.size == 1 }
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun onALowScreenThereIsRoomForTheList() {
        for (n in 1..9) add("Report $n.pdf")
        lateinit var choose: () -> Unit
        screen { choose = rememberFilePicker(setOf(Kind.PDF), several = true) {} }
        rule.runOnIdle { choose() }
        rule.shot("picker-low")
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Report 1"))
        for (t in listOf("Report 1", "Report 2", "Choose")) rule.onNodeWithText(t).assertIsDisplayed()
    }
}
