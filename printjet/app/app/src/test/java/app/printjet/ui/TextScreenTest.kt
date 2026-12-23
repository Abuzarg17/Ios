package app.printjet.ui

import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.FakeClaude
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.text.Language
import app.printjet.text.Languages
import app.printjet.text.Letters
import app.printjet.text.TextModel
import app.printjet.text.TextPiece
import app.printjet.text.TextTable
import app.printjet.until
import app.printjet.word.HtmlPdf
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/** Get text on the screen: every step a user takes, and what it looks like. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TextScreenTest {

    @get:Rule(order = 0)
    val tmp = TemporaryFolder()

    @get:Rule(order = 1)
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val letters = Letters(Letters.INVOICE, Letters.LETTER, Letters.NOTE)
    // The activity's own factory keeps the application of the first test in the process.
    private val model get() = ViewModelProvider(rule.activity, ViewModelProvider.AndroidViewModelFactory(app))[TextModel::class.java]
    private val shown = mutableListOf<String>()
    private var left = 0
    private var dark by mutableStateOf(false)

    @Before
    fun before() {
        PdfTools.init(app)
        DocText.reader = letters
        app.getSharedPreferences("printjet-text", 0).edit().putBoolean("offered", true).commit()
        Languages.choose(app, Languages(setOf(Language.ENGLISH)))
    }

    @After
    fun after() {
        DocText.reader = TextReader.MlKit
        for (p in listOf("printjet-text", "printjet-docscan")) app.getSharedPreferences(p, 0).edit().clear().commit()
    }

    private fun start(open: Boolean = true) {
        val host = ToolHost({ left++ }, {}, show = { shown += it })
        rule.setContent {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { AdaptiveBox { ProvideWindowLayout(it) { TextScreen(model, host) } } }
            }
        }
        if (open) open()
    }

    private fun open() {
        val doc = runBlocking { library.add(letters.scan(File(tmp.root, "Invoice and letters.pdf"))) }
        rule.runOnIdle { model.open(listOf(library.uriOf(doc)), null) }
        ready()
    }

    private fun ready() {
        rule.until(30) { model.work.value != null && model.busy.value == null && model.reading.value == null }
        // Details are looked for a moment after the last change.
        rule.until { shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS); model.details.value.isNotEmpty() || model.pages.value.any { it == null } }
        rule.waitForIdle()
        // The page's picture is drawn on another thread.
        Thread.sleep(400)
        rule.waitForIdle()
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun button(name: String) = rule.onNodeWithContentDescription(name)
    private fun cell(name: String) = rule.onNode(hasStateDescription(name))
    private fun list() = rule.onNode(hasScrollToNodeAction())

    /** The picture of page 1, once it is drawn. */
    private fun picture() = hasContentDescription("Page 1. Tap", substring = true).let { page ->
        rule.until { rule.onAllNodes(page).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(page)
    }

    private fun clip() = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

    @Test
    fun startsWithAPhotoOrAFile() {
        start(open = false)
        rule.shot("text-start")
        for (t in listOf("Take a photo", "Choose a file", "From the gallery")) rule.onNodeWithText(t).assertIsEnabled()
        rule.runOnIdle { model.open(listOf(Uri.fromFile(File(tmp.root, "gone.pdf"))), null) }
        rule.until { model.message.value != null }
        rule.shot("text-problem")
        rule.onNodeWithText("This file can't be read. It may be damaged, or not a picture or PDF.").assertExists()
    }

    @Test
    fun showsHowFarItIsAndStops() {
        val waits = CountDownLatch(1)
        letters.before = { if (it == 1) waits.await() }
        start(open = false)
        rule.runOnIdle { model.open(listOf(Uri.fromFile(letters.scan(File(tmp.root, "Letters.pdf")))), null) }
        rule.until { model.reading.value?.page == 2 }
        rule.onNodeWithText("Reading page 2 of 3").assertExists()
        rule.onNodeWithText("33 %").assertExists()
        rule.shot("text-reading")
        tap("Stop")
        // At once, though the phone's reader is still at that page.
        rule.onNodeWithText("Garden Tools Ltd").assertExists()
        waits.countDown()
        ready()
        button("Next page").performClick()
        rule.onNodeWithText("This page isn't read yet.").assertExists()
        rule.shot("text-unread")
        letters.before = {}
        tap("Read the rest")
        ready()
        rule.onNodeWithText("Dear Ms Carter,").assertExists()
    }

    @Test
    fun correctsCopiesAndSaves() {
        start()
        button("Next page").performClick()
        ready()
        rule.onNode(hasSetTextAction() and hasText("Dear Ms Carter,")).performClick().performTextReplacement("Dear Ms Carver,")
        rule.waitForIdle()
        rule.shot("text-editor")
        button("Undo").performClick()
        rule.onNodeWithText("Dear Ms Carter,").assertExists()
        button("Redo").performClick()
        rule.onNodeWithText("Dear Ms Carver,").assertExists()
        tap("Copy")
        assertTrue(clip().startsWith("Garden Tools Ltd") && "Leeds" in clip() && "\n\nDear Ms Carver,\n" in clip())

        // Leaving asks first.
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Leave without saving?").assertExists()
        rule.shot("text-leave")
        tap("Stay")
        assertEquals(0, left)

        tap("Save")
        rule.waitForIdle()
        rule.shot("text-save")
        rule.onNodeWithText("Replace “Invoice and letters”").performScrollTo().performClick()
        rule.until { shown.isNotEmpty() }
        assertEquals("Dear Ms Carver,", DocText.known(library, library.docs.value.single())!![1].lines()[0])
    }

    @Test
    fun undoGoesToThePageThatChanges() {
        start()
        rule.onNode(hasSetTextAction() and hasText("Garden Tools Ltd")).performClick().performTextReplacement("Garden Tools Inc")
        rule.waitForIdle()
        button("Next page").performClick()
        rule.onNodeWithText("Dear Ms Carter,").assertExists()
        button("Undo").performClick()
        rule.onNodeWithText("Garden Tools Ltd").assertExists()
        button("Next page").performClick()
        rule.onNodeWithText("Dear Ms Carter,").assertExists()
        button("Redo").performClick()
        rule.onNodeWithText("Garden Tools Inc").assertExists()
    }

    @Test
    @Config(qualifiers = "w411dp-h659dp-xhdpi")
    fun aTapOnThePageGoesToItsTextEachTime() {
        start()
        fun firstLine() = rule.onAllNodesWithText("Garden Tools Ltd").fetchSemanticsNodes().any { it.boundsInRoot.height > 0 }
        repeat(2) { n ->
            list().performScrollToIndex(0)
            assertTrue(firstLine())
            // The table is there on the whole page, and also once it was brought near.
            picture().performTouchInput { click(Offset(centerX, height * 0.42f)) }
            // Until then it could become a double tap.
            rule.mainClock.advanceTimeBy(1000)
            rule.waitForIdle()
            assertFalse("tap ${n + 1}", firstLine())
        }
    }

    @Test
    fun noLetterIsLostWhenTypingFast() {
        start()
        val line = rule.onNode(hasSetTextAction() and hasText("Garden Tools Ltd"))
        val cell = { rule.onNode(hasSetTextAction() and hasText("Spade")) }
        line.performClick()
        rule.waitForIdle()
        // One letter right after the other, before anything a flow tells reaches the screen.
        rule.runOnUiThread { rule.activity.window.decorView.findFocus().onCreateInputConnection(EditorInfo())!!.run { for (c in "COPY") commitText("$c", 1) } }
        rule.waitForIdle()
        assertTrue(model.pages.value[0]!!.text, "COPY" in model.pages.value[0]!!.text)
        list().performScrollToNode(hasContentDescription("Whole table"))
        cell().performScrollTo().performClick()
        rule.runOnUiThread { rule.activity.window.decorView.findFocus().onCreateInputConnection(EditorInfo())!!.run { for (c in "COPY") commitText("$c", 1) } }
        rule.waitForIdle()
        assertEquals(2, "COPY".toRegex().findAll(model.pages.value[0]!!.text).count())
    }

    @Test
    fun savesTheTextAsANewDocument() {
        start()
        tap("Save")
        rule.onNodeWithText("Word").performScrollTo().performClick()
        rule.onNodeWithText("Print").assertDoesNotExist()
        rule.onNodeWithText("Replace “Invoice and letters”").assertDoesNotExist()
        rule.onNodeWithText("Save in My files").performScrollTo().performClick()
        rule.until { shown.isNotEmpty() }
        assertEquals(listOf("docx", "pdf"), library.docs.value.map { it.extension }.sorted())
    }

    @Test
    fun aDocumentThatChangedMeanwhileIsntReplaced() {
        start()
        val doc = library.docs.value.single()
        Thread.sleep(5)
        val newer = runBlocking { library.replace(doc.id, letters.scan(File(tmp.root, "newer.pdf"))) }!!
        val bytes = library.fileOf(newer).readBytes()
        tap("Save")
        rule.waitForIdle()
        rule.onNodeWithText("Pages").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Replace “Invoice and letters”").performClick()
        rule.until { rule.onAllNodesWithText("This document was changed or is gone. Save it as a new one.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(newer), library.docs.value)
        assertArrayEquals(bytes, library.fileOf(newer).readBytes())
    }

    /** Opens a PDF that needs a password, or whose owner doesn't allow changing it. */
    private fun openProtected(password: String) {
        val may = AccessPermission().apply { if (password.isEmpty()) { setCanModify(false); setCanAssembleDocument(false) } }
        val file = File(tmp.root, "Contract.pdf")
        PDDocument.load(letters.scan(File(tmp.root, "open.pdf"))).use { d ->
            d.protect(StandardProtectionPolicy("owner", password, may).apply { encryptionKeyLength = 256 })
            d.save(file)
        }
        val doc = runBlocking { library.add(file) }
        rule.runOnIdle { model.open(listOf(library.uriOf(doc)), null) }
        // Before there is a screen: it wouldn't come to rest with the cursor in the password's field.
        if (password.isNotEmpty()) {
            rule.until { model.locked.value != null }
            rule.runOnIdle { model.unlock(password) }
        }
        rule.until { model.work.value != null }
        start(open = false)
        ready()
    }

    @Test
    fun saysThatThePasswordGoesAndAsksBeforeReplacing() {
        openProtected("1234")
        tap("Save")
        rule.waitForIdle()
        rule.shot("text-save-password")
        rule.onNodeWithText("New file has no password.").performScrollTo().assertExists()
        rule.onNodeWithText("Replace “Contract”").performScrollTo().performClick()
        rule.waitForIdle()
        rule.shot("text-replace-password")
        val before = library.docs.value.single().changed
        rule.onNodeWithText("Replace the document?").assertExists()
        assertEquals(before, library.docs.value.single().changed)
        tap("Replace")
        rule.until { library.docs.value.single().changed != before }
    }

    @Test
    fun aPdfThatMayNotBeChangedHasNoPagesToSave() {
        openProtected("")
        tap("Save")
        rule.waitForIdle()
        rule.shot("text-save-fixed")
        rule.onNodeWithText("Pages").assertDoesNotExist()
        rule.onNodeWithText("The owner of this PDF doesn't allow changing its pages.").performScrollTo().assertExists()
        rule.onNodeWithText("Replace “Contract”").assertDoesNotExist()
    }

    @Test
    fun aPhotoIsntLeftWithoutAQuestion() {
        start(open = false)
        val photo = File(tmp.root, "Note.jpg").also { f -> f.outputStream().use { letters.picture(0).compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        rule.runOnIdle { model.openPhotos(listOf(photo)) }
        ready()
        button("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("The photo is saved nowhere else.").assertExists()
        assertEquals(0, left)
        tap("Leave")
        assertEquals(1, left)
    }

    @Test
    fun backEndsTheMakingOfAFile() {
        val before = HtmlPdf.writer
        val began = CountDownLatch(1)
        HtmlPdf.writer = { _, _, _ -> began.countDown(); awaitCancellation() }
        try {
            start()
            tap("Save")
            rule.onNodeWithText("Text as PDF").performScrollTo().performClick()
            rule.onNodeWithText("Save in My files").performScrollTo().performClick()
            rule.until { began.count == 0L }
            button("Back").performClick()
            rule.until { model.busy.value == null }
            rule.waitForIdle()
            assertEquals(0, left)
            rule.onNodeWithText("Garden Tools Ltd").assertExists()
            assertEquals(1, library.docs.value.size)
        } finally {
            HtmlPdf.writer = before
        }
    }

    @Test
    fun aMessageIsSeenAfterScrolling() {
        start()
        list().performScrollToNode(hasContentDescription("Whole table"))
        rule.runOnIdle { model.say("The file couldn't be made.") }
        rule.waitForIdle()
        rule.onNodeWithText("The file couldn't be made.").assertIsDisplayed()
        rule.shot("text-message")
    }

    @Test
    fun hidesThePageAndRemembersThat() {
        start()
        assertTrue(rule.onAllNodes(hasContentDescription("Page 1. Tap", substring = true)).fetchSemanticsNodes().isNotEmpty())
        button("Show the page").performClick()
        rule.waitForIdle()
        rule.shot("text-only")
        assertTrue(rule.onAllNodes(hasContentDescription("Page 1. Tap", substring = true)).fetchSemanticsNodes().isEmpty())
        val doc = library.docs.value.single()
        rule.until { File(library.side(doc), "text-only").exists() }
        rule.runOnIdle { model.open(listOf(library.uriOf(doc)), null) }
        ready()
        assertFalse(model.showPage.value)
    }

    @Test
    fun aTableIsCorrectedInItsCells() {
        start()
        fun table() = model.pages.value[0]!!.parts.filterIsInstance<TextTable>().single()
        list().performScrollToNode(hasContentDescription("Whole table"))
        rule.onNode(hasSetTextAction() and hasText("18.00")).performScrollTo().performClick().performTextReplacement("19.00")
        rule.waitForIdle()
        rule.shot("text-table-cell")
        assertEquals("19.00", table().cellAt(1, 2).text)
        button("Row 2").performScrollTo().performClick()
        rule.shot("text-table-row")
        rule.onNodeWithText("Delete row").performScrollTo().performClick()
        assertEquals(3, table().rowCount)
        button("Undo").performClick()
        assertEquals(4, table().rowCount)
        button("Column B").performScrollTo().performClick()
        rule.onNodeWithText("Insert column").performScrollTo().performClick()
        assertEquals(4, table().columnCount)
        rule.onNodeWithText("Mark several").performScrollTo().performClick()
        cell("Cell A1").performScrollTo().performClick()
        cell("Cell B2").performScrollTo().performClick()
        rule.waitForIdle()
        rule.shot("text-table-several")
        rule.onNodeWithText("Merge cells").performScrollTo().performClick()
        assertEquals(listOf(2, 2), table().cellAt(0, 0).run { listOf(down, across) })
        // Marked with others, it can be split, too; and any marking can be cut.
        button("Whole table").performScrollTo().performClick()
        rule.onNodeWithText("Split cell").performScrollTo().performClick()
        assertEquals(1, table().cellAt(0, 0).across)
        button("Undo").performClick()
        button("Row 3").performScrollTo().performClick()
        rule.onNodeWithText("Cut").performScrollTo().performClick()
        assertTrue(clip(), clip().isNotBlank() && clip().lines().size == 1)
        assertTrue(table().cells.filter { it.row == 2 }.all { it.text.isEmpty() })
        button("Undo").performClick()
        rule.onNodeWithText("Mark several").performScrollTo().performClick()
        rule.shot("text-table-merged")
        cell("Cell A1").performScrollTo().performClick()
        rule.onNodeWithText("Split cell").performScrollTo().performClick()
        assertEquals(1, table().cellAt(0, 0).across)
        button("Whole table").performScrollTo().performClick()
        rule.onNodeWithText("Delete table").performScrollTo().performClick()
        assertTrue(model.pages.value[0]!!.parts.none { it is TextTable })
    }

    @Test
    fun choosesLanguages() {
        start()
        letters.read.clear()
        tap("English")
        list().performScrollToNode(hasText("Deutsch"))
        tap("Deutsch")
        rule.shot("text-languages")
        list().performScrollToNode(hasText("日本語"))
        tap("日本語")
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Only English goes with Japanese. The others were taken off.").assertExists()
        rule.shot("text-languages-note")
        list().performScrollToNode(hasText("Русский"))
        rule.onNode(hasText("Русский")).assertIsNotEnabled()
        // Back forgets the choice.
        button("Back").performClick()
        rule.waitForIdle()
        assertEquals(setOf(Language.ENGLISH), model.languages.value.chosen)
        tap("English")
        list().performScrollToNode(hasText("Deutsch"))
        tap("Deutsch")
        button("Use these languages").performClick()
        ready()
        rule.onNodeWithText("English +1").assertExists()
        assertEquals("read again without a question", 3, letters.read.size)
    }

    @Test
    fun showsTheDetails() {
        start()
        button("Details in the text").performClick()
        rule.waitForIdle()
        rule.shot("text-details")
        rule.onNode(hasText("E-mails") and hasClickAction()).performClick()
        rule.onNodeWithText("+44 113 496 0123").assertDoesNotExist()
        button("New mail to office@gardentools.example.com").performClick()
        val mail = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO to "mailto:office%40gardentools.example.com", mail.action to mail.dataString)
        button("Copy office@gardentools.example.com").performClick()
        assertEquals("office@gardentools.example.com", clip())
        rule.onNode(hasText("Dates") and hasClickAction()).performClick()
        button("Add 14 March 2026 to the calendar").performClick()
        assertEquals(Intent.ACTION_INSERT, shadowOf(rule.activity).nextStartedActivity.action)
    }

    @Test
    fun readingAgainAsks() {
        start()
        letters.read.clear()
        button("More").performClick()
        rule.shot("text-menu")
        tap("Read again")
        assertTrue(letters.read.isEmpty())
        rule.onNode(hasText("Read again") and !hasText("Read again?")).performClick()
        rule.until { letters.read.size == 3 }
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 2f)
    fun largeLettersOnASmallPhone() {
        start()
        dark = true
        rule.waitForIdle()
        rule.shot("text-large-editor")
        list().performScrollToNode(hasContentDescription("Whole table"))
        rule.shot("text-large-table")
        tap("Save")
        rule.waitForIdle()
        rule.shot("text-large-save")
    }

    @Test
    @Config(qualifiers = "w411dp-h659dp-xhdpi")
    fun onTheCover() = wide("cover", beside = false)

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun unfolded() = wide("upright", beside = false)

    @Test
    @Config(qualifiers = "w932dp-h704dp-land-xhdpi")
    fun unfoldedAndTurned() = wide("turned", beside = true)

    private fun wide(name: String, beside: Boolean) {
        start()
        rule.shot("text-fold-$name")
        assertEquals(beside, textIsBeside())
        button("Show the page").performClick()
        rule.shot("text-fold-$name-only")
        tap("English")
        rule.shot("text-fold-$name-languages")
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun sideBySideOnItsSide() {
        start()
        dark = true
        rule.waitForIdle()
        rule.shot("text-landscape")
        assertTrue(textIsBeside())
    }

    /** Whether the text stands beside the picture of the page; otherwise it is below it. */
    private fun textIsBeside(): Boolean {
        val page = picture().fetchSemanticsNode().boundsInRoot
        val text = rule.onNodeWithText("Garden Tools Ltd").fetchSemanticsNode().boundsInRoot
        assertTrue("$page, $text", text.left >= page.right || text.top >= page.bottom)
        return text.left >= page.right
    }

    /** Android tells every view that the keyboard is there, [high] dp. */
    private fun keyboard(high: Int) = rule.runOnUiThread {
        val d = rule.activity.resources.displayMetrics.density
        val there = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (high * d).toInt())).build()
        fun tell(v: View) {
            ViewCompat.dispatchApplyWindowInsets(v, there)
            if (v is ViewGroup) for (n in 0 until v.childCount) tell(v.getChildAt(n))
        }
        tell(rule.activity.findViewById(android.R.id.content))
    }

    /** On the unfolded Fold, what the keyboard leaves is wider than it is high. */
    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun theCursorStaysWhenTheKeyboardComes() {
        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        start()
        val line = rule.onNode(hasSetTextAction() and hasText("Garden Tools Ltd"))
        line.performClick()
        line.assertIsFocused()
        keyboard(400)
        rule.waitForIdle()
        rule.shot("text-fold-keyboard")
        rule.onNodeWithText("Save").assertDoesNotExist()
        line.assertIsFocused()
        assertFalse(textIsBeside())
    }
}

/** The same in a build with AI. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class TextScreenAiTest {

    @get:Rule(order = 0)
    val tmp = TemporaryFolder()

    @get:Rule(order = 1)
    val ai = FakeClaude.Rule()

    @get:Rule(order = 2)
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val letters = Letters(Letters.NOTE)

    @After
    fun after() {
        DocText.reader = TextReader.MlKit
        for (p in listOf("printjet-text", "printjet-docscan")) app.getSharedPreferences(p, 0).edit().clear().commit()
    }

    /** Opens a photo of a note that the phone reads badly. */
    private fun start(): TextModel {
        PdfTools.init(app)
        DocText.reader = letters.apply { sure = 0.3f }
        app.getSharedPreferences("printjet-text", 0).edit().putBoolean("offered", true).commit()
        Languages.choose(app, Languages(setOf(Language.ENGLISH)))
        val model = ViewModelProvider(rule.activity, ViewModelProvider.AndroidViewModelFactory(app))[TextModel::class.java]
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { TextScreen(model, ToolHost({}, {})) }
            }
        }
        val photo = File(tmp.root, "Note.jpg").also { f -> f.outputStream().use { letters.picture(0).compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        rule.runOnIdle { model.open(listOf(Uri.fromFile(photo)), null) }
        rule.until(30) { model.work.value != null && model.busy.value == null && model.reading.value == null }
        return model
    }

    @Test
    fun theDetailsAlwaysSayWhatIsSent() {
        val model = start()
        rule.runOnIdle { model.say("No connection to the AI.") }
        rule.onNodeWithContentDescription("Details in the text").performClick()
        rule.waitForIdle()
        rule.shot("text-ai-details")
        rule.onNodeWithText("The text is sent to Anthropic for this.").assertExists()
        // Said once, in the sheet, and gone with it.
        rule.onNodeWithText("No connection to the AI.").assertExists()
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        rule.waitForIdle()
        rule.onNodeWithText("No connection to the AI.").assertDoesNotExist()
        assertNull(model.message.value)
    }

    @Test
    fun readingWithClaudeAsksWhenSomethingWasCorrected() {
        val model = start()
        rule.runOnIdle { model.edit(0, null) { p -> p.with((p.parts[0] as TextPiece).copy(text = "Corrected")) } }
        rule.waitForIdle()
        val ask = "The page is read again. Your corrections there are lost."
        // The button in the hint and the one in the menu ask the same.
        rule.onNodeWithText("Read with Claude").performClick()
        rule.onNodeWithText(ask).assertExists()
        rule.shot("text-ai-corrected")
        assertNull(model.askAi.value)
        rule.onNodeWithText("Cancel").performClick()
        assertTrue("Corrected" in model.pages.value[0]!!.text)
        rule.onNodeWithContentDescription("More").performClick()
        rule.onAllNodesWithText("Read with Claude").onLast().performClick()
        rule.onNodeWithText(ask).assertExists()
        rule.onNodeWithText("Read again").performClick()
        assertEquals(listOf(0), model.askAi.value)
        assertTrue(ai.asked.isEmpty())
    }

    @Test
    fun handwritingIsTypedAndShown() {
        ai.answers += """{"parts":[{"text":"Bring the keys to the front desk","rows":null,"handwritten":true,"left":100,"top":120,"right":600,"bottom":150},{"text":"before Friday","rows":null,"handwritten":true,"left":100,"top":170,"right":350,"bottom":200}]}"""
        val model = start()
        Thread.sleep(400)
        rule.shot("text-ai-hint")
        rule.onNodeWithText("Read with Claude").performClick()
        rule.shot("text-ai-consent")
        assertTrue("nothing is sent yet", ai.asked.isEmpty())
        rule.onNodeWithText("Send").performClick()
        rule.until(30) { model.askTyped.value }
        rule.shot("text-ai-handwriting")
        rule.onNodeWithText("Convert").performClick()
        rule.until(30) { model.converted.value != null && model.busy.value == null }
        rule.until { rule.onAllNodes(hasContentDescription("Page 1")).fetchSemanticsNodes().isNotEmpty() }
        rule.shot("text-ai-converted")
        rule.onNodeWithText("Handwriting converted").assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.shot("text-ai-leave")
        rule.onNodeWithText("Discard").performClick()
        rule.until { model.converted.value == null }
        assertNotNull(model.pages.value.single())
        // "Not now" isn't for ever.
        rule.onNodeWithContentDescription("More").performClick()
        rule.shot("text-ai-menu")
        rule.onNodeWithText("Type the handwriting").performClick()
        assertTrue(model.askTyped.value)
        // Once it is on the phone, nothing is lost: Back asks nothing.
        rule.onNodeWithText("Convert").performClick()
        rule.until(30) { model.converted.value != null && model.busy.value == null }
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("On the phone or Drive").performClick()
        val place = Uri.parse("content://app.printjet.drive/1")
        val out = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(place, out)
        val asked = shadowOf(rule.activity).nextStartedActivityForResult
        rule.runOnUiThread { shadowOf(rule.activity).receiveResult(asked.intent, Activity.RESULT_OK, Intent().setData(place)) }
        // Not with its first bytes: Back would come while it is still being saved.
        rule.until { ShadowToast.getTextOfLatestToast() == "Saved" }
        assertTrue(out.size() > 0)
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.until { model.converted.value == null }
    }
}
