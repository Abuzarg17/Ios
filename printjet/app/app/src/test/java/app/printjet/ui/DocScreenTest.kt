package app.printjet.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.Claude
import app.printjet.ai.FakeClaude
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pages.signed
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The screen of an open document, as it is touched. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xhdpi")
class DocScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val files by lazy { FilesModel(app) }
    private val library get() = files.library
    private val calls = mutableListOf<String>()

    /** The files that the last tool was opened with. */
    private var given = emptyList<Uri>()
    private val covered = mutableStateOf(false)

    /** Another size of the window than the test's: the phone is folded or turned. */
    private val window = mutableStateOf<DpSize?>(null)
    private val player = DocPlayer.open

    private val host = ToolHost(
        back = {},
        print = { calls += "print ${it.name}" },
        open = { t, f -> given = f; calls += "$t ${f.joinToString { it.lastPathSegment!! }}" },
        start = { s, f -> calls += "$s ${f.joinToString { it.lastPathSegment!! }}" },
        show = { calls += "show ${library.tree[it]?.name}" }
    )

    @Before
    fun pdfBox() = PdfTools.init(app)

    @After
    fun after() {
        DocPlayer.open = player
    }

    private fun pdf(name: String, pages: Int) = File(tmp.root, "$name.pdf").also { f ->
        PDDocument().use { d ->
            repeat(pages) { n ->
                val p = PDPage().also(d::addPage)
                PDPageContentStream(d, p).use {
                    fun line(size: Float, y: Float, text: String) {
                        it.beginText(); it.setFont(PDType1Font.HELVETICA, size); it.newLineAtOffset(72f, y); it.showText(text); it.endText()
                    }
                    line(30f, 690f, "Garden plan ${n + 1}")
                    for (i in 0 until 20) line(13f, 640f - i * 26, "Row ${i + 1}: carrots, beans and a little parsley beside the path.")
                }
            }
            d.save(f)
        }
    }

    private fun photo() = File(tmp.root, "Photo.png").also { f ->
        Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).run { eraseColor(0xFF7FA37F.toInt()); f.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun keep(f: File, change: (Doc) -> Doc = { it }) = runBlocking { library.add(f, set = change) }

    /** As if it had been in My files for an hour. */
    private fun keepOld(f: File) = keep(f) { it.copy(changed = it.changed - 3_600_000) }
    private val listenHint = hasText("reads this document to you", substring = true)

    /** Shows My files with [doc] open. */
    private fun open(doc: Doc, dark: Boolean = false, text: Float = 1f): DocModel {
        // Its own: the factory of view models remembers the application of the first test.
        val viewer = DocModel(app)
        files.show(doc.id)
        rule.setContent {
            PrintJetTheme(darkTheme = dark) {
                BackLayer(covered.value) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, text)) {
                    Surface(color = MaterialTheme.colorScheme.background) { Box(window.value?.let { Modifier.requiredSize(it) } ?: Modifier) {
                        val docs by library.docs.collectAsState()
                        val shown by files.shown.collectAsState()
                        docs.firstOrNull { it.id == shown }?.let { DocScreen(it, files, host, viewer) { files.show(null) } }
                    } }
                } }
            }
        }
        rule.until { viewer.view.value !is DocView.Opening }
        return viewer
    }

    private fun there(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().isNotEmpty()
    private fun pageDrawn(viewer: DocModel) = rule.until { (viewer.view.value as DocView.Pages).pages.kept(viewer.page) != null }
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun tapIcon(name: String) = rule.onNodeWithContentDescription(name).performClick()

    @Test
    fun theToolsStandInOrderAndGetTheDocument() {
        val viewer = open(keep(pdf("Garden", 3)) { it.copy(scanned = true) })
        pageDrawn(viewer)
        rule.shot("doc-pdf")
        val row = listOf("Sign", "Text", "Adjust", "Image", "Select", "Forms", "Listen", "Translate", "Hide", "Mark up", "Blur", "Shapes", "Watermark", "Footer", "Numbering")
        val x = row.map { rule.onNodeWithText(it).fetchSemanticsNode().positionInRoot.x }
        assertEquals(x.sorted(), x)
        for (t in row) {
            rule.onNodeWithText(t).performScrollTo().performClick()
            if (t == "Listen") tap("Full text")
        }
        for (t in listOf("Add page", "Get text", "Ask AI")) rule.onAllNodesWithText(t)[0].performScrollTo().performClick()
        tapIcon("Print")
        tapIcon("Share")
        val expected = listOf(
            "SIGN", "ADD_TEXT", "DOC_SCAN", "ADD_IMAGE", "EDIT", "FORMS", "LISTEN", "TRANSLATE", "HIDE", "MARK_UP", "BLUR", "SHAPES", "WATERMARK", "FOOTER", "NUMBERING",
            "ADD_PAGE", "TEXT", "ASK", "print", "SHARE"
        )
        assertEquals(expected.map { "$it Garden.pdf" }, calls)
    }

    @Test
    fun withoutAiOrAScanTheirToolsAreLeftOut() {
        Claude.available = false
        open(keep(pdf("Garden", 1)))
        for (t in listOf("Adjust", "Translate", "Ask AI")) assertFalse(t, there(hasText(t)))
        tapIcon("More")
        rule.waitForIdle()
        assertFalse("one page: nowhere to go", there(hasText("Go to page")))
    }

    @Test
    fun aHintTellsOfListeningUntilThatWasUsed() {
        open(keepOld(pdf("Garden", 1)))
        assertTrue(there(listenHint))
        rule.shot("doc-listen-hint")
        rule.onNodeWithText("Listen").performScrollTo().performClick()
        tap("Full text")
        assertEquals(listOf("LISTEN Garden.pdf"), calls)
        // The reader lies over it for a while.
        rule.runOnIdle { covered.value = true }
        rule.waitForIdle()
        rule.runOnIdle { covered.value = false }
        rule.waitForIdle()
        assertFalse(there(listenHint))
    }

    @Test
    fun theHintOfListeningIsClosedForGoodAndNotShownOnANewDocument() {
        val old = keepOld(pdf("Garden", 1))
        val viewer = open(keep(pdf("Scan", 1)))
        assertFalse("it opened by itself", there(listenHint))
        rule.runOnIdle { files.show(old.id) }
        rule.until { there(listenHint) }
        tapIcon("Close hint")
        rule.waitForIdle()
        assertFalse(there(listenHint))
        rule.runOnIdle { files.show(null) }
        rule.waitForIdle()
        rule.runOnIdle { files.show(old.id) }
        rule.until { viewer.view.value is DocView.Pages }
        assertFalse(there(listenHint))
    }

    /** The dialog itself: DocDialogsTest. */
    @Test
    fun goToPageAndBack() {
        assertEquals(listOf(0, 11, null, null, null), listOf("1", "12", "13", "0", "").map { pageOf(it, 12) })
        val viewer = open(keep(pdf("Garden", 12)))
        tapIcon("More")
        rule.onNodeWithText("Go to page").assertExists()
        rule.shot("doc-menu")
        tap("Share")
        rule.runOnIdle { viewer.go(6) }
        rule.until { viewer.page == 6 && there(hasText("Back to page 1")) }
        tap("Back to page 1")
        rule.until { viewer.page == 0 }
        assertFalse(there(hasText("Back to page 1")))
        // It goes by itself, and as soon as the user scrolls.
        rule.runOnIdle { viewer.go(6) }
        rule.until { viewer.before == 0 && viewer.page == 6 }
        pageDrawn(viewer)
        rule.onNodeWithTag("pages").performTouchInput { swipeUp() }
        rule.until { viewer.before == null }
    }

    @Test
    fun theHandleGoesFarInALongDocument() {
        val viewer = open(keep(pdf("Garden", 40)))
        pageDrawn(viewer)
        rule.onNodeWithTag("pages").performTouchInput { swipeUp() }
        rule.until { there(hasTestTag("quick scroll")) }
        rule.shot("doc-scrolling")
        rule.onNodeWithTag("quick scroll").performTouchInput { down(center); moveBy(Offset(0f, 200f)); moveBy(Offset(0f, 5000f)); up() }
        rule.until { viewer.page == 39 }
    }

    @Test
    fun enlargedPagesAreDrawnSharpAndMoveInAllDirections() {
        val viewer = open(keep(pdf("Garden", 3)))
        pageDrawn(viewer)
        rule.onNodeWithTag("pages").performTouchInput { doubleClick(Offset(centerX, 200f)) }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
        Thread.sleep(500)
        rule.shot("doc-zoomed")
        assertFalse("a double tap is no tap", viewer.reading)
        rule.onNodeWithTag("pages").performTouchInput { swipeUp(); swipeLeft() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(2000)
        Thread.sleep(500)
        rule.shot("doc-zoomed-moved")
    }

    @Test
    fun readingFullScreen() {
        val viewer = open(keep(pdf("Garden", 4)))
        pageDrawn(viewer)
        rule.onNodeWithTag("pages").performTouchInput { click(Offset(centerX, 300f)) }
        rule.until { viewer.reading && there(hasText("1 of 4")) }
        pageDrawn(viewer)
        rule.shot("reading")
        assertTrue(rule.activity.window.decorView.let { v -> generateSequence(listOf(v)) { l -> l.flatMap { (it as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty() }.ifEmpty { null } }.flatten().any { it.keepScreenOn } })

        // Under each other a tap hides the buttons.
        rule.onNodeWithTag("pages").performTouchInput { click(Offset(centerX, 300f)) }
        rule.until { !there(hasText("1 of 4")) }
        rule.onNodeWithTag("pages").performTouchInput { click(Offset(centerX, 300f)) }
        rule.until { there(hasText("1 of 4")) }

        tapIcon("Page by page, sideways")
        rule.until { there(hasContentDescription("Page 1 of 4")) }
        rule.onNodeWithContentDescription("Page 1 of 4").performTouchInput { swipeLeft() }
        rule.until { viewer.page == 1 && there(hasText("2 of 4")) }
        pageDrawn(viewer)
        rule.shot("reading-sideways")
        assertTrue("remembered", ReadingPrefs.of(app).sideways)

        tapIcon("Brightness and screen")
        rule.until { there(hasText("Keep screen on")) }
        rule.shot("reading-settings")
        tap("Keep screen on")
        tap("Done")
        rule.until { !there(hasText("Keep screen on")) }
        assertEquals(ReadingPrefs(sideways = true, keepOn = false), ReadingPrefs.of(app))
        // Beside the page: a tap hides the buttons there, too.
        rule.onNodeWithContentDescription("Page 2 of 4").performTouchInput { click(Offset(centerX, height * 0.97f)) }
        rule.until { !there(hasText("2 of 4")) }
        rule.onNodeWithContentDescription("Page 2 of 4").performTouchInput { click(Offset(centerX, height * 0.97f)) }
        rule.until { there(hasText("2 of 4")) }

        tapIcon("Close")
        rule.until { !viewer.reading }
        assertEquals("the page is kept", 1, viewer.page)
        rule.until { rule.activity.window.attributes.screenBrightness == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    @Test
    fun theBrightnessHoldsWhileReadingOnly() {
        ReadingPrefs(brightness = 0).save(app)
        val viewer = open(keep(pdf("Garden", 2)))
        rule.runOnIdle { viewer.reading = true }
        rule.until { rule.activity.window.attributes.screenBrightness == 0.01f }
        back()
        rule.until { rule.activity.window.attributes.screenBrightness == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        assertFalse(viewer.reading)
        assertEquals(files.shown.value, viewer.id)
    }

    @Test
    fun aLongPressMarksTheWord() {
        val viewer = open(keep(pdf("Garden", 2)))
        pageDrawn(viewer)
        // "Garden" of the title: 72 to 165 points from the left, 690 from the bottom of 792.
        val page = rule.onNodeWithContentDescription("Page 1 of 2")
        page.performTouchInput { longClick(Offset(width * 110f / 612, height * (792 - 698f) / 792)) }
        rule.until { viewer.marks != null }
        assertEquals("Garden", viewer.marks?.text)
        rule.until { there(hasContentDescription("End of the marked text")) }
        rule.shot("doc-marked")
        rule.onNodeWithContentDescription("End of the marked text").performTouchInput { down(center); moveBy(Offset(50f, 0f)); moveBy(Offset(50f, 0f)); up() }
        rule.until { viewer.marks?.text == "Garden plan" }
        // A tap ends it, and only that.
        page.performTouchInput { click(Offset(width / 2f, height * 0.95f)) }
        rule.until { viewer.marks == null }
        assertFalse(viewer.reading)
    }

    @Test
    fun pagesAreTickedAndDeletedAndBroughtBack() {
        val doc = keep(pdf("Garden", 5))
        val viewer = open(doc)
        tap("Select pages")
        rule.until { there(hasText("Select all")) }
        rule.onNodeWithText("Delete").assertIsNotEnabled()
        rule.onNodeWithText("Split").assertIsEnabled()
        rule.onNodeWithContentDescription("Page 2").performClick().assertIsOn()
        rule.onNodeWithContentDescription("Page 4").performClick()
        rule.until { there(hasText("Pages selected: 2")) }
        Thread.sleep(400)
        rule.shot("select")
        tap("Share")
        rule.until { calls.any { it.startsWith("SHARE") } }
        assertEquals("SHARE Garden, 2 pages.pdf", calls.last())
        rule.until { viewer.busy.value == null }
        tap("Split")
        rule.until { there(hasText("One for each page")) }
        rule.shot("select-split")
        tap("Cancel")
        tap("Delete")
        rule.until { there(hasText("2 pages deleted.")) && library.tree[doc.id]!!.pages == 3 }
        val left = (viewer.view.value as DocView.Pages).pages
        assertEquals(3, left.count)
        // What stands in the first two places now is what the new file has there.
        tilesDrawn()
        rule.shot("select-deleted")
        assertTrue("the selection stays", there(hasText("Select pages")) && there(hasText("Select all")))
        tap("Undo")
        rule.until { library.tree[doc.id]!!.pages == 5 }
    }

    @Test
    fun aSignatureThatIsLostIsAskedAbout() {
        val doc = keep(signed(pdf("Contract", 3)))
        val other = keep(signed(pdf("Orchard", 2)))
        open(doc)
        tap("Select pages")
        rule.onNodeWithContentDescription("Page 1").performClick()
        tap("Copy")
        rule.until { there(hasText("Copy 1 page to")) }
        tap("Orchard")
        rule.until { there(hasText("“Orchard” is digitally signed. The signature won't be valid any more.")) }
        assertEquals(2, library.tree[other.id]!!.pages)
        tap("Add")
        rule.until { library.tree[other.id]!!.pages == 3 && there(hasText("Select pages")) }
        tap("Select pages")
        rule.onNodeWithContentDescription("Page 1").performClick()
        tap("Delete")
        rule.until { there(hasText("“Contract” is digitally signed. The signature won't be valid any more.")) }
        rule.shot("select-signed")
        assertEquals(3, library.tree[doc.id]!!.pages)
        rule.onAllNodesWithText("Delete").let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        rule.until { library.tree[doc.id]!!.pages == 2 }
    }

    @Test
    fun deletingAllPagesAsksAndLeaves() {
        val doc = keep(pdf("Garden", 2))
        open(doc)
        tap("Select pages")
        tap("Select all")
        tap("Delete")
        rule.until { there(hasText("Delete “Garden”?")) }
        rule.onAllNodesWithText("Delete").let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        rule.until { files.shown.value == null }
        assertTrue(library.tree[doc.id]?.binned != null)
    }

    @Test
    fun allPagesSharedAreTheDocumentItself() {
        val doc = keep(pdf("Garden", 3))
        open(doc)
        tap("Select pages")
        tap("Select all")
        tap("Share")
        rule.until { calls.isNotEmpty() }
        assertEquals("not a copy without what it has besides its pages", listOf(library.uriOf(doc)), given)
    }

    @Test
    fun aPlaceForThePagesIsChosen() {
        val doc = keep(pdf("Garden", 3))
        val other = keep(pdf("Orchard", 2))
        runBlocking { library.addFolder("Letters") }
        open(doc)
        tap("Select pages")
        rule.onNodeWithContentDescription("Page 1").performClick()
        tap("Move to")
        rule.until { there(hasText("Move 1 page to")) }
        rule.shot("select-target")
        assertEquals("not into itself", 0, rule.onAllNodesWithText("Garden").fetchSemanticsNodes().size)
        tap("Letters")
        rule.until { there(hasContentDescription("Folder above")) }
        tapIcon("Folder above")
        tap("Orchard")
        rule.until { library.tree[other.id]!!.pages == 3 && library.tree[doc.id]!!.pages == 2 }
    }

    @Test
    fun backLeavesTheSelectionThenTheDocumentButNotFromUnderATool() {
        val viewer = open(keep(pdf("Garden", 2)))
        tap("Select pages")
        rule.until { viewer.picked != null }
        back()
        rule.until { viewer.picked == null }
        covered.value = true
        rule.waitForIdle()
        assertFalse("another screen is over it", rule.runOnUiThread<Boolean> { rule.activity.onBackPressedDispatcher.hasEnabledCallbacks() })
        covered.value = false
        rule.waitForIdle()
        back()
        rule.until { files.shown.value == null }
        rule.until { viewer.id == null }
    }

    @Test
    fun aPictureHasItsOwnRow() {
        val viewer = open(keep(photo()) { it.copy(lock = ItemLock("x", false)) })
        pageDrawn(viewer)
        rule.shot("doc-picture")
        rule.onNodeWithText("Unlock").assertExists()
        for (t in listOf("Select pages", "Add page", "Sign", "Unpack")) assertFalse(t, there(hasText(t)))
        rule.onNodeWithText("PNG · ", substring = true).assertExists()
        for (t in listOf("Share", "Listen", "Full text", "Convert")) tap(t)
        assertEquals(listOf("SHARE Photo.png", "LISTEN Photo.png", "CONVERT Photo.png"), calls)
    }

    /** Into the bin at once, with the message that brings it back; asked is only before it goes for good. */
    @Test
    fun deleteInTheRowIsThatOfTheMenu() {
        FilePrefs.setBin(app, false)
        val doc = keep(photo())
        pageDrawn(open(doc))
        tap("Delete")
        rule.until { there(hasText("This can't be undone.")) }
        rule.shot("doc-delete")
        tap("Cancel")
        rule.until { !there(hasText("This can't be undone.")) }
        FilePrefs.setBin(app, true)
        tap("Delete")
        rule.until { binned.value.map { it.id } == listOf(doc.id) }
        assertTrue(library.tree[doc.id]?.binned != null)
        assertNull("the document is left", files.shown.value)
    }

    @Test
    fun anArchiveIsListedAndUnpacked() {
        val f = File(tmp.root, "Holiday.zip")
        java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
            for (n in listOf("tickets.pdf", "photos/beach.jpg", "photos/town.jpg", "budget.xlsx")) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(ByteArray(2048)) }
        }
        open(keep(f))
        rule.until { there(hasText("beach.jpg")) }
        rule.onNodeWithText("4 files").assertExists()
        rule.shot("doc-archive")
        tap("Unpack")
        assertEquals("ZIP Holiday.zip", calls.last())
    }

    @Test
    fun aFileThatIsOnlyKeptHasNoToolsThatReadIt() {
        open(keep(File(tmp.root, "Draft.odt").apply { writeText("?") }))
        rule.until { there(hasText("Open in another app")) }
        rule.onNodeWithText("Share").assertExists()
        for (t in listOf("Listen", "Ask AI", "Convert")) assertFalse(t, there(hasText(t)))
    }

    private class Tape(override val shape: Float?) : DocPlayer {
        override val length = 187_000
        override var at = 0
        override var playing = false
        var closed = false
        var why: String? = null
        override fun problem() = why.also { why = null }
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun seek(to: Int) { at = to }
        override fun show(on: Surface?) = Unit
        override fun close() { closed = true }
    }

    @Test
    fun aSoundPlaysAndStopsWhenItIsCoveredOrLeft() {
        val tape = Tape(null)
        DocPlayer.open = { _: Context, _: File -> tape }
        open(keep(File(tmp.root, "Memo.m4a").apply { writeText("sound") }))
        tapIcon("Play")
        rule.until { tape.playing }
        tape.at = 63_000
        rule.until { rule.mainClock.advanceTimeBy(300); there(hasText("1:03")) }
        rule.shot("doc-sound")
        covered.value = true
        rule.until { !tape.playing }
        covered.value = false
        rule.until { rule.mainClock.advanceTimeBy(300); there(hasContentDescription("Play")) }
        back()
        rule.until { tape.closed }
    }

    @Test
    fun whatCannotBeShownGoesToAnotherApp() {
        val doc = keep(File(tmp.root, "Drawing.dwg").apply { writeText("?") })
        open(doc)
        rule.until { there(hasText("This file can't be shown here.")) }
        rule.shot("doc-other")
        rule.onNodeWithText("Open in another app").assertExists()
        assertFalse(there(hasContentDescription("Print")))
    }

    @Test
    fun aDamagedOfficeFileGoesToAnotherAppToo() {
        open(keep(File(tmp.root, "Letter.docx").apply { writeBytes(ByteArray(300) { it.toByte() }) }))
        rule.until { there(hasText("This file can't be opened")) }
        rule.shot("doc-office-damaged")
        rule.onNodeWithText("Open in another app").assertExists()
    }

    @Test
    fun whatIsSaidWhenItOpens() {
        val doc = keep(pdf("Garden", 1))
        DocNotes.say(doc.id, "File imported.")
        open(doc)
        rule.until { there(hasText("File imported.")) }
        assertNull(DocNotes.take(doc.id))
    }

    @Test
    fun darkAndLarge() {
        val viewer = open(keep(pdf("Garden plan of the whole neighbourhood", 5)), dark = true, text = 2f)
        pageDrawn(viewer)
        rule.shot("dark-large")
        tap("Select pages")
        rule.onNodeWithContentDescription("Page 1").performClick()
        Thread.sleep(400)
        rule.shot("dark-large-select")
        rule.runOnIdle { viewer.picked = null; viewer.reading = true }
        pageDrawn(viewer)
        tapIcon("Brightness and screen")
        rule.shot("dark-large-settings")
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun lyingDown() {
        val viewer = open(keep(pdf("Garden", 5)))
        pageDrawn(viewer)
        rule.shot("wide")
        tapIcon("Select pages")
        rule.until { viewer.picked != null }
        tilesDrawn()
        rule.shot("wide-select")
    }

    /** Until no tile of "Select pages" waits for its picture any more. */
    private fun tilesDrawn() = rule.until { rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNodes().isEmpty() }

    private fun atPage(viewer: DocModel, page: Int) {
        rule.runOnIdle { viewer.go(page) }
        rule.until { viewer.page == page }
        rule.runOnIdle { viewer.before = null }
        pageDrawn(viewer)
    }

    private fun shapeOf(page: Int, of: Int) = rule.onNodeWithContentDescription("Page $page of $of").fetchSemanticsNode().boundsInRoot

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun theInnerScreenTurnedShowsAWholePageAndFoldingKeepsThePlace() {
        val viewer = open(keep(pdf("Garden", 12)))
        atPage(viewer, 6)
        rule.shot("fold-wide")
        assertEquals("the whole page", 792f / 612, shapeOf(7, 12).run { height / width }, 0.02f)
        // Folded, unfolded again: the page stays, also enlarged.
        for (size in listOf(DpSize(411.dp, 659.dp), DpSize(704.dp, 704.dp), null)) {
            window.value = size
            rule.waitForIdle()
            assertEquals("$size", 6, viewer.page)
        }
        rule.onNodeWithTag("pages").performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        val enlarged = shapeOf(7, 12).width
        window.value = DpSize(411.dp, 659.dp)
        rule.waitForIdle()
        assertEquals(6, viewer.page)
        assertTrue("still enlarged, $enlarged before", shapeOf(7, 12).width > 411 * 2 - 24)
        window.value = null
        tapIcon("Select pages")
        rule.until { viewer.picked != null }
        tilesDrawn()
        rule.shot("fold-wide-select")
        rule.runOnIdle { viewer.picked = null; viewer.reading = true }
        pageDrawn(viewer)
        rule.shot("fold-wide-reading")
        assertEquals("reading goes on there", 6, viewer.page)
        tapIcon("Page by page, sideways")
        rule.until { there(hasContentDescription("Page 7 of 12")) }
        window.value = DpSize(411.dp, 659.dp)
        rule.waitForIdle()
        assertEquals(6, viewer.page)
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun theInnerScreenUpright() {
        val viewer = open(keep(pdf("Garden", 5)))
        pageDrawn(viewer)
        rule.shot("fold-tall")
        tapIcon("Select pages")
        rule.until { viewer.picked != null }
        tilesDrawn()
        rule.shot("fold-tall-select")
    }

    /** A sound, an archive and a damaged file, one after the other. */
    private fun others(shape: String) {
        DocPlayer.open = { _: Context, _: File -> Tape(null) }
        val zip = File(tmp.root, "Holiday.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z -> for (n in listOf("tickets.pdf", "photos/beach.jpg")) { z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(ByteArray(2048)) } }
        val archive = keep(zip)
        val broken = keep(File(tmp.root, "Broken.pdf").apply { writeText("no PDF") })
        open(keep(File(tmp.root, "Memo.m4a").apply { writeText("sound") }))
        rule.until { there(hasContentDescription("Play")) }
        rule.shot("fold-$shape-sound")
        rule.runOnIdle { files.show(archive.id) }
        rule.until { there(hasText("beach.jpg")) }
        rule.shot("fold-$shape-archive")
        rule.runOnIdle { files.show(broken.id) }
        rule.until { there(hasText("Open in another app")) }
        rule.shot("fold-$shape-not")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun otherKindsOnTheInnerScreenTurned() = others("wide")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun otherKindsOnTheInnerScreenUpright() = others("tall")

    @Test
    fun aSoundThatStopsByItselfSaysWhy() {
        val tape = Tape(null)
        DocPlayer.open = { _: Context, _: File -> tape }
        open(keep(File(tmp.root, "Memo.m4a").apply { writeText("sound") }))
        tape.why = "It can't be played."
        rule.until { rule.mainClock.advanceTimeBy(300); there(hasText("It can't be played.")) }
        assertNull("said once", tape.why)
    }

    private fun landscapes(count: Int, high: Float = 400f) = File(tmp.root, "Slides.pdf").also { f ->
        PDDocument().use { d -> repeat(count) { d.addPage(PDPage(PDRectangle(600f, high))) }; d.save(f) }
    }

    @Test
    fun theTappedPageOpensNotTheLargest() {
        val viewer = open(keep(landscapes(6)))
        pageDrawn(viewer)
        rule.onNodeWithContentDescription("Page 3 of 6").performClick()
        rule.until { viewer.reading }
        // The list ends before the third page can stand at the top? Then it is in view at least.
        rule.until { there(hasContentDescription("Page 3 of 6")) && viewer.page == 2 }
    }

    @Test
    fun theButtonsGoOnTheWayDownAndComeBackOnTheWayUp() {
        val viewer = open(keep(pdf("Garden", 20)))
        rule.runOnIdle { viewer.reading = true }
        rule.until { there(hasText("1 of 20")) }
        pageDrawn(viewer)
        rule.onNodeWithTag("pages").performTouchInput { swipeUp() }
        rule.until { !there(hasContentDescription("Close")) }
        rule.mainClock.advanceTimeBy(3000)
        rule.waitForIdle()
        pageDrawn(viewer)
        assertFalse("standing still doesn't bring them back", there(hasContentDescription("Close")))
        rule.onNodeWithTag("pages").performTouchInput { swipeDown() }
        rule.until { there(hasContentDescription("Close")) }
        rule.shot("reading-back-up")
        // The quick scroll handle goes from below Close to above the button at the bottom right.
        fun bounds(name: String) = rule.onNodeWithContentDescription(name).fetchSemanticsNode().boundsInRoot
        fun handle() = rule.onNodeWithTag("quick scroll").fetchSemanticsNode().boundsInRoot
        val turn = bounds("Page by page, sideways")
        assertTrue("under Close", handle().top >= bounds("Close").bottom)
        rule.onNodeWithTag("quick scroll").performTouchInput { down(center); moveBy(Offset(0f, 200f)); moveBy(Offset(0f, 5000f)); up() }
        rule.until { viewer.page == 19 }
        assertTrue("on the button at the bottom", handle().bottom <= turn.top)
    }

    @Test
    fun onlyBackDropsWhatWasChosenForReading() {
        val viewer = open(keep(pdf("Garden", 2)))
        rule.runOnIdle { viewer.reading = true }
        tapIcon("Brightness and screen")
        rule.until { there(hasText("Keep screen on")) }
        tap("Keep screen on")
        // Android's back key, to the window of the sheet.
        rule.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.until { !there(hasText("Keep screen on")) }
        assertTrue("dropped", ReadingPrefs.of(app).keepOn)
        assertTrue(viewer.reading)
        tapIcon("Brightness and screen")
        rule.until { there(hasText("Keep screen on")) }
        tap("Keep screen on")
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        rule.until { !there(hasText("Keep screen on")) }
        assertFalse("kept", ReadingPrefs.of(app).keepOn)
    }

    @Test
    fun brightnessDoesNotHoldForAScreenOverIt() {
        ReadingPrefs(brightness = 0).save(app)
        val viewer = open(keep(pdf("Garden", 2)))
        rule.runOnIdle { viewer.reading = true }
        rule.until { rule.activity.window.attributes.screenBrightness == 0.01f }
        covered.value = true
        rule.until { rule.activity.window.attributes.screenBrightness == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        covered.value = false
        rule.until { rule.activity.window.attributes.screenBrightness == 0.01f }
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-420dpi")
    fun aLongReceiptIsEnlargedAsFarAsItGoes() {
        val viewer = open(keep(landscapes(2, high = 6000f)))
        window.value = DpSize(932.dp, 390.dp)
        rule.waitForIdle()
        pageDrawn(viewer)
        val before = shapeOf(1, 2).width
        repeat(4) {
            rule.onNodeWithTag("pages").performTouchInput { pinch(Offset(centerX - 20, centerY), Offset(20f, centerY), Offset(centerX + 20, centerY), Offset(right - 20, centerY)) }
            rule.waitForIdle()
        }
        assertTrue("$before, then ${shapeOf(1, 2).width}", viewer.view.value is DocView.Pages)
        assertTrue(rule.onNodeWithContentDescription("Page 1 of 2").fetchSemanticsNode().size.width > before * 2)
    }

    @Test
    fun aToolStartsAtThePageInView() {
        val doc = keep(pdf("Garden", 12))
        val viewer = open(doc)
        atPage(viewer, 6)
        tap("Sign")
        assertEquals(6, PageInView.take(library.uriOf(doc)))
        tapIcon("More")
        rule.onNodeWithText("Edit PDF").performClick()
        assertEquals("from the menu, too", 6, PageInView.take(library.uriOf(doc)))
    }

    @Test
    fun aReceiptThatWasReadHasItsButton() {
        val doc = keep(pdf("Garden", 1))
        File(library.side(doc).apply { mkdirs() }, "receipt.json").writeText("{\"pages\":[]}")
        open(doc)
        rule.onNodeWithText("Receipt data").performScrollTo().performClick()
        assertEquals("RECEIPT Garden.pdf", calls.last())
    }

    @Test
    fun allPagesAreSplitAndTheDocumentGoes() {
        val doc = keep(pdf("Garden", 3))
        open(doc)
        tap("Select pages")
        tap("Split")
        rule.until { there(hasText("Move this document to the bin afterwards")) }
        tap("Move this document to the bin afterwards")
        rule.shot("select-split-all")
        rule.onAllNodesWithText("Split").let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        rule.until { files.shown.value == null && library.tree[doc.id]?.binned != null }
        assertEquals(3, library.docs.value.count { it.name.startsWith("Garden, page") })
    }

    @Test
    fun allPagesTickedAreSplitLikeNoneTicked() {
        open(keep(pdf("Garden", 3)))
        tap("Select pages")
        tap("Select all")
        rule.until { there(hasText("Pages selected: 3")) }
        tap("Split")
        rule.until { there(hasText("Split all pages?")) }
        assertTrue(there(hasText("Move this document to the bin afterwards")))
        assertFalse("one document of all pages is what there is already", there(hasText("One document")))
    }

    @Test
    fun pagesOfTheSafeStayThereUnlessTheUserGoesOut() {
        val doc = keep(pdf("Garden", 2)) { it.copy(folder = Library.SAFE) }
        open(doc)
        tap("Select pages")
        rule.onNodeWithContentDescription("Page 1").performClick()
        tap("Copy")
        rule.until { there(hasText("Copy 1 page to")) }
        rule.onNodeWithText("Safe").assertExists()
        rule.shot("select-target-safe")
        tap("A new document here")
        rule.until { library.docs.value.size == 2 }
        assertEquals(listOf(Library.SAFE, Library.SAFE), library.docs.value.map { it.folder })
    }

    @Test
    fun theHandlesAreLargeEnough() {
        val viewer = open(keep(pdf("Garden", 2)))
        pageDrawn(viewer)
        rule.onNodeWithContentDescription("Page 1 of 2").performTouchInput { longClick(Offset(width * 110f / 612, height * (792 - 698f) / 792)) }
        rule.until { there(hasContentDescription("End of the marked text")) }
        val size = with(rule.density) { rule.onNodeWithContentDescription("End of the marked text").fetchSemanticsNode().size.let { it.width.toDp() to it.height.toDp() } }
        assertTrue("$size", size.first >= 48.dp && size.second >= 48.dp)
    }
}
