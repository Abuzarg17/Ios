package app.printjet.ui

import android.app.Application
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.convert.Format
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.onMain
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.translate.Languages
import app.printjet.translate.TranslateModel
import app.printjet.translate.TranslateModelTest
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/** Translate as the user sees it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class TranslateScreenTest {

    @get:Rule(order = 0)
    val ai = FakeClaude.Rule()

    @get:Rule(order = 1)
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private lateinit var model: TranslateModel
    private var dark by mutableStateOf(false)
    private var fontScale by mutableStateOf(1f)
    private var left = 0
    private var printed: File? = null
    private var shown: String? = null
    private val opened = mutableListOf<Pair<Tool, List<Uri>>>()

    @Before
    fun setUp() {
        PdfTools.init(app)
        app.getSharedPreferences("printjet-translate", 0).edit().clear().commit()
        ai.whileAsking = { TranslateModelTest.echo(ai) }
    }

    @After
    fun tearDown() {
        DocText.reader = TextReader.MlKit
        model.forget()
    }

    private fun start(vararg files: Uri) {
        // Not from a ViewModelProvider: Android's factory keeps the application of the first test.
        model = TranslateModel(app)
        val host = ToolHost({ left++ }, { printed = it }, { t, f -> opened += t to f }, show = { shown = it })
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                PrintJetTheme(darkTheme = dark) { Surface(color = MaterialTheme.colorScheme.background) { TranslateScreen(model, host) } }
            }
        }
        rule.until { !model.opening }
        if (files.isNotEmpty()) {
            rule.runOnIdle { model.open(files.toList()) }
            rule.until { !model.opening }
        }
    }

    private fun kept(name: String, text: String) = runBlocking { library.add(File(app.cacheDir, "$name.txt").apply { writeText(text) }) }
    private fun click(text: String) = rule.onNodeWithText(text).performClick()
    private fun shots(name: String) {
        rule.shot("$name-light")
        dark = true
        rule.shot("$name-dark")
        dark = false
    }

    private val letter = "Rental agreement\n\nThe rent of € 700 is due on the first day of each month.\n\n• Pets are not allowed.\n• The garden may be used."

    @Test
    fun fromTheDocumentToTheSavedTranslation() {
        val doc = kept("Lease", letter)
        start(library.uriOf(doc))
        rule.onNodeWithText("Translate").assertIsNotEnabled()
        shots("translate-languages")
        rule.onNode(hasSetTextAction()).performTextInput("urd")
        rule.onNodeWithText("Kurdish").assertExists()
        rule.shot("translate-search")
        click("Urdu")
        rule.onNodeWithText("Translate").assertIsEnabled()

        ai.whileAsking = {}
        ai.answers += JSONObject().put("translations", JSONArray(listOf("کرایہ نامہ\n\n۷۰۰ یورو کرایہ ہر مہینے کی پہلی تاریخ کو واجب الادا ہے۔\n\n• پالتو جانوروں کی اجازت نہیں ہے۔\n• باغ استعمال کیا جا سکتا ہے۔"))).toString()
        click("Translate")
        rule.until { model.work == null }
        shots("translate-result")
        rule.onNodeWithText("Lease Urdu").assertExists()
        click("Original")
        rule.onNodeWithText(letter).assertExists()

        // Copy takes the side that shows.
        rule.onNodeWithContentDescription("Copy").performClick()
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals(letter, clip.getItemAt(0).text.toString())
        assertEquals("from Android 13 on the phone says so itself", 0, ShadowToast.shownToastCount())
        click("Read aloud")
        rule.until { opened.isNotEmpty() }
        assertEquals(Tool.LISTEN, opened.single().first)
        assertEquals(letter, File(opened.single().second.single().path!!).readText())

        rule.onNodeWithContentDescription("Print").performClick()
        rule.until { printed != null }
        val text = PDDocument.load(printed!!).use { PDFTextStripper().getText(it) }
        assertTrue(text, text.indexOf("Translation") in 0 until text.indexOf("Original"))

        click("As PDF")
        click("Word")
        click("Save")
        rule.shot("translate-save")
        assertTrue("never in the place of the document", rule.onAllNodesWithText("Replace", substring = true).fetchSemanticsNodes().isEmpty())
        click("In My files")
        rule.until { shown != null }
        assertEquals(listOf("Lease", "Lease Urdu"), library.docs.value.map { it.name })
        val saved = library.tree[shown]!!
        assertEquals("Lease Urdu.docx", saved.fileName)
        assertEquals(doc.folder, saved.folder)
        assertTrue(library.fileOf(doc).isFile)
    }

    @Test
    fun whatIsFoundStartsAtTheTopWhereverTheListWas() {
        start(library.uriOf(kept("Note", "Hello")))
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("isiZulu"))
        rule.onNode(hasSetTextAction()).performTextInput("a")
        rule.onNodeWithText("Deutsch").assertIsDisplayed()
    }

    /** The phone's keyboard, [height] dp high. */
    private fun keyboard(height: Int) = rule.runOnUiThread {
        val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (height * rule.activity.resources.displayMetrics.density).toInt())).build()
        val content = rule.activity.findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { _, _ -> insets }
        ViewCompat.dispatchApplyWindowInsets(content, insets)
    }

    /** What the list has of the screen. */
    private fun view() = rule.onNode(hasScrollToNodeAction()).fetchSemanticsNode().boundsInRoot

    private fun assertTheCursorIsInSight() {
        val field = rule.onNodeWithContentDescription("Translation").fetchSemanticsNode()
        val lines = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { field.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(lines) }
        val line = lines.single().getCursorRect(field.config[SemanticsProperties.TextSelectionRange].end).translate(field.positionInRoot)
        assertTrue("$line in ${view()}", line.top >= view().top && line.bottom <= view().bottom)
    }

    @Test
    fun theLineBeingWrittenStaysAboveTheKeyboard() {
        start(library.uriOf(kept("Letter", List(40) { "Paragraph ${it + 1} of the letter." }.joinToString("\n\n"))))
        rule.runOnIdle { model.translate(Languages.of("de")!!) }
        rule.until { model.work == null }
        assertEquals("one field, much higher than the screen", 1, model.pieces.size)
        // The list is a new one for this translation: it has to be on the screen before it can be scrolled.
        rule.waitForIdle()
        onMain { model.list.scrollToItem(1, 800) }
        val field = rule.onNodeWithContentDescription("Translation")
        val tapped = view().run { top + height * 0.9f }
        field.performTouchInput { click(Offset(centerX, height * 0.9f)) }
        keyboard(300)
        rule.waitForIdle()
        rule.shot("translate-keyboard")
        assertTrue("the keyboard lies over the line that was tapped", view().bottom < tapped)
        assertTheCursorIsInSight()
        field.performTextInput("\n\nOne line more.".repeat(5))
        assertTrue(model.pieces.single().translation!!.contains("One line more."))
        assertTheCursorIsInSight()
        // What is typed next doesn't go on in the other text.
        click("Original")
        rule.onNodeWithContentDescription("Original").assertIsNotFocused()
    }

    @Test
    fun aTapBesideTheTextPutsTheKeyboardAway() {
        start(library.uriOf(kept("Note", "Hello")))
        rule.runOnIdle { model.translate(Languages.of("de")!!) }
        rule.until { model.work == null }
        val field = rule.onNodeWithContentDescription("Translation")
        field.performClick()
        field.assertIsFocused()
        rule.onNode(hasScrollToNodeAction()).performTouchInput { click(Offset(centerX, height - 20f)) }
        field.assertIsNotFocused()
        assertEquals("German: Hello", model.pieces.single().translation)
        assertFalse("a tap changes nothing", model.pieces.single().edited)
    }

    @Test
    fun anEditedOriginalIsTranslatedAgainAndLeavingAsks() {
        start(library.uriOf(kept("Note", "Hello")))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        rule.onNodeWithText("German: Hello").performTextReplacement("Hallo")
        click("Original")
        rule.onNodeWithText("Hello").performTextReplacement("Hello there")
        shots("translate-again")
        click("Translate again")
        rule.onNodeWithText("Replace your changes?").assertExists()
        rule.onNode(hasText("Translate") and hasAnyAncestor(isDialog())).performClick()
        rule.until { model.work == null }
        click("Translation")
        rule.onNodeWithText("German: Hello there").assertExists()

        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("This translation isn't saved yet.").assertExists()
        shots("translate-leave")
        click("Cancel")
        assertEquals(0, left)
        rule.onNodeWithContentDescription("Back").performClick()
        click("Leave without saving")
        assertEquals(1, left)
    }

    @Test
    fun aSavedOneIsListedOpensAgainAndCanBeSavedInItsPlace() {
        start(library.uriOf(kept("Letter", "Hello")))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        click("Save")
        click("In My files")
        rule.until { shown != null }
        val doc = library.tree[shown]!!
        rule.runOnIdle { model.forget() }
        rule.until { rule.onAllNodesWithText("Letter German").fetchSemanticsNodes().isNotEmpty() }
        shots("translate-start")
        click("Letter German")
        rule.until { model.language != null && !model.opening }
        rule.onNodeWithText("Saved").assertExists()
        rule.onNodeWithText("German: Hello").performTextReplacement("Guten Tag")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Save as another file").assertExists()
        rule.shot("translate-leave-saved")
        shown = null
        click("Replace the saved one")
        rule.until { shown != null }
        assertEquals(doc.id, shown)
        assertTrue(File(library.side(library.tree[doc.id]!!), "translation.json").readText().contains("Guten Tag"))
        assertEquals(0, left)
    }

    @Test
    fun theWorkShowsHowFarItIsAndAPartThatFailedCanBeDoneLater() {
        start(library.uriOf(kept("Long", List(40) { "Paragraph $it. " + "word ".repeat(70).trim() }.joinToString("\n\n"))))
        click("Deutsch")
        val second = CountDownLatch(1)
        val go = CountDownLatch(1)
        ai.whileAsking = {
            TranslateModelTest.echo(ai)
            if (ai.asked.size == 2) {
                second.countDown()
                go.await()
                ai.problem = AiException("The AI is busy. Try again in a minute.")
            }
        }
        click("Translate")
        rule.until { second.count == 0L }
        rule.onNodeWithText("Translating into German…").assertExists()
        shots("translate-working")
        go.countDown()
        rule.until { model.work == null }
        shots("translate-part-failed")
        rule.onNodeWithText("The AI is busy. Try again in a minute.").assertExists()
        click("Translate the rest")
        rule.until { model.work == null }
        assertEquals(0, model.missing)
        assertNull(model.message)
        rule.onNodeWithText("Translate the rest").assertDoesNotExist()
    }

    @Test
    fun noTextSaysSoAndAPictureCanGoToTheAi() {
        val picture = File(app.cacheDir, "note.jpg").also { f ->
            val b = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        DocText.reader = object : TextReader {
            override fun read(picture: Bitmap, script: OcrScript) = PageText(1, 1, emptyList())
        }
        start(Uri.fromFile(picture))
        rule.onNodeWithText("Handwriting or another script").assertExists()
        shots("translate-picture")
        click("Deutsch")
        click("Translate")
        rule.until { model.noText }
        rule.onNodeWithText("Nothing to translate").assertExists()
        shots("translate-no-text")
        ai.whileAsking = {}
        ai.answers += """{"original":"Dear Ann","translation":"Liebe Ann"}"""
        click("Let the AI read it")
        rule.until { model.work == null && model.language != null }
        rule.onNodeWithText("Liebe Ann").assertExists()
    }

    @Test
    fun aDocumentThatIsTooLongOffersItsParts() {
        start(library.uriOf(kept("Book", List(3000) { "Paragraph $it. " + "word ".repeat(18).trim() }.joinToString("\n\n"))))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        shots("translate-part")
        rule.onNodeWithText("Choose another file").assertExists()
        click("Clear")
        rule.onNodeWithText("Translate").assertIsNotEnabled()
        rule.onAllNodesWithText("Paragraph", substring = true).onFirst().performClick()
        click("Translate")
        rule.until { model.work == null }
        assertEquals(1, model.pieces.size)
    }

    @Test
    fun thePhonesBackAsksTooAndOnlyThenLeavesTheTool() {
        lateinit var tools: Tools
        rule.setContent {
            tools = rememberTools()
            val app = remember { AppModel(app) }
            PrintJetTheme(darkTheme = false) { ToolScreens(tools, app, rememberHost(tools, app) { _, _ -> }, onPrinters = {}) }
        }
        model = ViewModelProvider(rule.activity)[TranslateModel::class.java]
        rule.runOnIdle { tools.open(Tool.TRANSLATE, listOf(Uri.fromFile(File(app.filesDir, "Note.txt").apply { writeText("Hello") }))) }
        rule.until { !model.opening }
        rule.runOnIdle { model.translate(Languages.of("de")!!) }
        rule.until { model.work == null }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(Tool.TRANSLATE, tools.current)
        click("Leave without saving")
        rule.waitForIdle()
        assertNull(tools.current)
        rule.until { model.language == null }
    }

    @Test
    fun itFitsWithLargeText() {
        fontScale = 2f
        start(library.uriOf(kept("A document with quite a long name", letter)))
        rule.shot("translate-languages-large")
        rule.runOnIdle { model.translate(Languages.of("zh-Hant")!!) }
        rule.until { model.work == null }
        rule.shot("translate-result-large")
        rule.onNodeWithText("Save").assertExists()
        rule.runOnIdle { model.back() }
        rule.shot("translate-leave-large")
        assertFalse(model.reopened)
    }

    @Test
    fun aSavedOneCanBeReplacedWhateverTypeIsChosen() {
        start(library.uriOf(kept("Letter", "Hello")))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        click("Save")
        click("In My files")
        rule.until { shown != null }
        val pdf = shown!!
        rule.runOnIdle { model.close() }
        rule.until { !model.opening && model.language == null }
        rule.runOnIdle { model.openSaved(library.tree[pdf]!!) }
        rule.until { model.language != null && !model.opening }
        rule.onNodeWithText("German: Hello").performTextReplacement("Guten Tag")
        rule.runOnIdle { model.format = Format.TEXT }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("“Letter German” has changes that aren't saved.").assertExists()
        shown = null
        click("Replace the saved one")
        rule.until { shown != null }
        assertEquals(pdf, shown)
        assertEquals("pdf", library.tree[pdf]!!.extension)
    }

    @Test
    fun anotherDocumentAsksAboutTheUnsavedOne() {
        start(library.uriOf(kept("Letter", "Hello")))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        val other = library.uriOf(kept("Other", "Bye"))
        rule.runOnIdle { model.open(listOf(other)) }
        rule.onNodeWithText("Save the last translation?").assertExists()
        shots("translate-next")
        click("Cancel")
        assertEquals("Letter", model.name)
        rule.runOnIdle { model.open(listOf(other)) }
        click("Save in My files")
        rule.until { model.name == "Other" && !model.opening }
        assertTrue(library.docs.value.any { it.name == "Letter German" })
        assertNull(model.language)
    }

    @Test
    fun photosAreNotDeletedWithoutAQuestion() {
        start()
        val photo = File(app.cacheDir, "photo.jpg").also { f -> f.outputStream().use { Bitmap.createBitmap(30, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        rule.runOnIdle { model.openPhotos(listOf(photo)) }
        rule.until { !model.opening }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Keep the photos?").assertExists()
        shots("translate-photos")
        click("Cancel")
        assertEquals(0, left)
        rule.onNodeWithContentDescription("Back").performClick()
        click("Delete photos")
        assertEquals(1, left)
        assertNull(model.loss)
    }

    @Test
    fun theTabStaysWhileAnotherToolLiesOverThisOne() {
        start(Uri.fromFile(File(app.filesDir, "Note.txt").apply { writeText("Hello") }))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        click("Original")
        click("Read aloud")
        rule.until { opened.isNotEmpty() }
        val (tool, files) = opened.single()
        assertEquals(Tool.LISTEN, tool)
        assertEquals("Hello", File(files.single().path!!).readText())
        assertEquals(1, model.tab)
    }

    @Test
    fun theCardsFitWithLargeText() {
        fontScale = 2f
        start(library.uriOf(kept("Long", List(40) { "Paragraph $it. " + "word ".repeat(70).trim() }.joinToString("\n\n"))))
        ai.whileAsking = {
            TranslateModelTest.echo(ai)
            if (ai.asked.size == 2) ai.problem = AiException("The AI is busy. Try again in a minute.")
        }
        rule.runOnIdle { model.translate(Languages.of("de")!!) }
        rule.until { model.work == null }
        rule.shot("translate-part-failed-large")
        val card = rule.onNodeWithText("Not all of it is translated yet.").getUnclippedBoundsInRoot()
        assertTrue("the words have the width of the card", (card.right - card.left).value > 200)
    }

    @Test
    fun theMessageIsSeenWhereverTheListStands() {
        start(library.uriOf(kept("Letter", "Hello")))
        rule.runOnIdle { model.search = "Polish" }
        click("Polski")
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        click("Translate")
        rule.onNodeWithText("No connection to the AI. Check the internet and try again.").assertIsDisplayed()
        shots("translate-offline")
    }

    @Test
    fun aChangedOneCanBeReplacedBeforeAnotherOpens() {
        start(library.uriOf(kept("Letter", "Hello")))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        click("Save")
        click("In My files")
        rule.until { shown != null }
        val doc = library.tree[shown]!!
        rule.runOnIdle { model.close(); model.openSaved(doc) }
        rule.until { model.language != null && !model.opening }
        rule.onNodeWithText("German: Hello").performTextReplacement("Guten Tag")
        val other = library.uriOf(kept("Other", "Bye"))
        rule.runOnIdle { model.open(listOf(other)) }
        rule.onNodeWithText("has changes that aren't saved", substring = true).assertExists()
        shots("translate-next-saved")
        val before = library.docs.value.size
        click("Replace the saved one")
        rule.until { model.name == "Other" && !model.opening }
        assertEquals(before, library.docs.value.size)
        assertTrue(File(library.side(library.tree[doc.id]!!), "translation.json").readText().contains("Guten Tag"))
    }

    @Test
    fun aSavedOneIsReplacedAgainButNotOnceAnotherToolChangedIt() {
        start(library.uriOf(kept("Letter", "Hello")))
        click("Deutsch")
        click("Translate")
        rule.until { model.work == null }
        click("Save")
        click("In My files")
        rule.until { shown != null }
        val doc = library.tree[shown]!!
        rule.runOnIdle { model.forget(); model.openSaved(doc) }
        rule.until { model.language != null && !model.opening }
        var text = "German: Hello"
        for (new in listOf("Guten Tag", "Hallo")) {
            rule.onNodeWithText(text).performTextReplacement(new)
            text = new
            shown = null
            click("Save")
            click("Replace “Letter German”")
            rule.until { shown != null }
        }
        rule.onNodeWithText(text).performTextReplacement("Servus")
        runBlocking { library.replace(doc.id, library.fileOf(doc).copyTo(File(app.cacheDir, "signed.pdf"), true)) }
        click("Save")
        rule.onNodeWithText("Replace “Letter German”").assertDoesNotExist()
        rule.onNodeWithText("In My files").performClick()
        rule.until { library.docs.value.size == 3 }
    }

    @Test
    fun aHalfDoneTranslationIntoAnotherLanguageIsNotDroppedUnasked() {
        start(library.uriOf(kept("Long", List(40) { "Paragraph $it. " + "word ".repeat(70).trim() }.joinToString("\n\n"))))
        rule.runOnIdle { model.translate(Languages.of("de")!!) }
        rule.until { model.work == null }
        onMain { model.write(Format.TEXT) }
        rule.runOnIdle { model.saved() }
        val asked = ai.asked.size
        ai.whileAsking = {
            TranslateModelTest.echo(ai)
            if (ai.asked.size == asked + 2) ai.problem = AiException("The AI is busy. Try again in a minute.")
        }
        rule.runOnIdle { model.translate(Languages.of("fr")!!) }
        rule.until { model.work == null }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(0, left)
        rule.onNodeWithText("Finish the translation into French?").assertExists()
        shots("translate-attempt")
        click("Finish it")
        rule.until { model.work == null }
        assertEquals("fr", model.language!!.code)
        assertEquals(0, model.missing)
    }

    @Test
    fun photosCanBeKeptOnLeaving() {
        start()
        val photo = File(app.cacheDir, "photo.jpg").also { f -> f.outputStream().use { Bitmap.createBitmap(30, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        rule.runOnIdle { model.openPhotos(listOf(photo)) }
        rule.until { !model.opening }
        rule.onNodeWithContentDescription("Back").performClick()
        click("Keep in My files")
        rule.until { left == 1 }
        assertEquals("pdf", library.docs.value.single { !it.isFolder }.extension)
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun aWideWindowKeepsAColumnInTheMiddle() = column("932x704", left = 146f)

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun anUnfoldedPhoneToo() = column("704x932", left = 32f)

    /** What the screens show starts at [left], as in the other tools. */
    private fun column(name: String, left: Float) {
        fun at(words: String) = rule.onNodeWithText(words).getUnclippedBoundsInRoot().left.value
        start()
        rule.shot("translate-start-$name")
        rule.runOnIdle { model.open(listOf(library.uriOf(kept("Lease", letter)))) }
        rule.until { !model.opening }
        assertEquals(left, at("Popular"), 1f)
        rule.shot("translate-languages-$name")
        rule.runOnIdle { model.translate(Languages.of("fr")!!) }
        rule.until { model.work == null }
        val text = rule.onNodeWithContentDescription("Translation").getUnclippedBoundsInRoot()
        assertEquals(left, text.left.value, 1f)
        assertEquals(640f, (text.right - text.left).value, 1f)
        rule.shot("translate-result-$name")
    }
}
