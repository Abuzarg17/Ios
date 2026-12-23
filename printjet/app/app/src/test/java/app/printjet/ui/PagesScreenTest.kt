package app.printjet.ui

import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.layout.size
import androidx.activity.compose.BackHandler
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pages.Background
import app.printjet.pages.Notice
import app.printjet.pages.NumberFormat
import app.printjet.pages.PageSize
import app.printjet.pages.PageTarget
import app.printjet.pages.PagesModel
import app.printjet.pages.Place
import app.printjet.pages.Side
import app.printjet.pages.keepObjects
import app.printjet.pages.scanIn
import app.printjet.pages.signed
import app.printjet.pages.wordPdf
import app.printjet.pages.wordsOf
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Pages tool as it is used: tapped, dragged, typed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class PagesScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val words = listOf("One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight")
    private lateinit var model: PagesModel
    private var left = 0
    private val shown = mutableListOf<String>()
    private val opened = mutableListOf<Pair<Tool, List<Uri>>>()
    private val printed = mutableListOf<File>()
    private var covered by mutableStateOf(false)
    private var there by mutableStateOf(false)
    private var size by mutableStateOf<DpSize?>(null)

    @After
    fun tearDown() = runBlocking { library.delete(library.docs.value.map { it.id }) }

    private fun show(dark: Boolean = false, large: Float = 1f) {
        model = PagesModel(app)
        val host = ToolHost(back = { left++ }, print = { printed += it }, open = { t, f -> opened += t to f }, show = { shown += it })
        rule.setContent {
            PrintJetTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, large)) {
                    AdaptiveBox(size?.let { Modifier.size(it) } ?: Modifier.fillMaxSize()) { layout ->
                        ProvideWindowLayout(layout) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box { if (there) PagesScreen(model, host) } } }
                        // As the print screen does over a tool.
                        if (covered) BackHandler { covered = false }
                    }
                }
            }
        }
    }

    private fun keep(name: String, pages: List<String> = words): Doc = runBlocking { library.add(wordPdf(app, name, pages, wide = setOf(3))) }

    /** As the app opens a tool: its files first, then its screen. */
    private fun start(files: List<Uri>, shortcut: Shortcut? = null) = rule.runOnUiThread { model.open(files, shortcut); there = true }

    private fun open(doc: Doc, shortcut: Shortcut? = null) {
        start(listOf(library.uriOf(doc)), shortcut)
        rule.until { model.edit.value != null && model.busy.value == null }
        rule.waitForIdle()
    }

    private val edit get() = model.edit.value!!
    private val order get() = edit.pages.map { words[it.part.index] }
    private fun page(n: Int) = rule.onNodeWithContentDescription("Page $n")
    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performClick()
    private fun action(text: String) = rule.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun icon(text: String) = rule.onNodeWithContentDescription(text).performClick()
    private fun pictures() = rule.until { edit.pages.take(3).all { model.pictures.ready(it, SMALL) != null } }
    private fun back() {
        // Idle first: the screen that was just opened takes Back only once it is there.
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** A finger held on page [from], then moved in steps to the middle of [to]; [then] while it is there. */
    private fun drag(from: Int, to: Int, then: () -> Unit = {}) {
        val a = page(from).fetchSemanticsNode().boundsInRoot.center
        val b = page(to).fetchSemanticsNode().boundsInRoot.center
        val root = rule.onRoot()
        root.performTouchInput { down(a) }
        rule.mainClock.advanceTimeBy(800)
        for (i in 1..10) {
            root.performTouchInput { moveTo(a + (b - a) * (i / 10f)) }
            rule.waitForIdle()
        }
        then()
        root.performTouchInput { up() }
        rule.waitForIdle()
    }

    /** A finger that rests on page [n], as still as fingers are; [then] while it is there. */
    private fun hold(n: Int, then: () -> Unit = {}) {
        val at = page(n).fetchSemanticsNode().boundsInRoot.center
        val root = rule.onRoot()
        root.performTouchInput { down(at) }
        rule.mainClock.advanceTimeBy(800)
        root.performTouchInput { moveBy(Offset(3f, 2f)) }
        rule.waitForIdle()
        then()
        root.performTouchInput { up() }
        rule.waitForIdle()
    }

    /** Runs [then] while something else in My files takes its time: whatever is to be written there has to wait. */
    private fun whileMyFilesAreBusy(doc: Doc, then: () -> Unit) {
        val began = CountDownLatch(1)
        val go = CountDownLatch(1)
        thread { runBlocking { library.update(doc.id) { began.countDown(); go.await(60, TimeUnit.SECONDS); it } } }
        try {
            assertTrue(began.await(20, TimeUnit.SECONDS))
            then()
        } finally {
            go.countDown()
        }
    }

    @Test
    fun pagesAreDraggedToAnotherPlace() {
        show()
        open(keep("Report"))
        pictures()
        rule.shot("pages-grid")
        rule.onNodeWithText("Hold a page and drag it to change the order.").assertExists()
        drag(1, 5) { rule.shot("pages-drag") }
        assertEquals(listOf("Two", "Three", "Four", "Five", "One", "Six", "Seven", "Eight"), order)
        assertTrue("dragging isn't choosing", model.chosen.value.isEmpty())
        rule.onAllNodesWithText("Hold a page and drag it to change the order.").assertCountEquals(0)

        // Two ticked, one of them dragged: both go, in their own order.
        page(1).performClick()
        page(6).performClick()
        page(6).assertIsOn()
        rule.onNodeWithText("2 chosen").assertExists()
        rule.onNodeWithText("8 pages").assertExists("Print and Save take all of them")
        drag(6, 4) { rule.shot("pages-drag-two") }
        assertEquals(listOf("Three", "Four", "Five", "Two", "Six", "One", "Seven", "Eight"), order)
        icon("Undo")
        icon("Undo")
        assertEquals(words, order)
    }

    @Test
    fun holdingAPageTicksItAndMovesNothing() {
        show()
        open(keep("Held"))
        hold(2)
        page(2).assertIsOn()
        // Far from the first one: they are together in the hand, and go back to their own places.
        hold(7) { rule.shot("pages-held-two") }
        page(7).assertIsOn()
        rule.onNodeWithText("2 chosen").assertExists()
        assertEquals(words, order)
        assertEquals("nothing to undo", false to false, model.history.value)
        hold(2)
        page(2).assertIsOn()
        // The only one that isn't ticked yet: with the others it has nowhere to go.
        rule.runOnUiThread { model.chooseAll(true); model.tap(edit.pages[4].id) }
        rule.waitForIdle()
        hold(5)
        rule.onNodeWithText("8 chosen").assertExists()
        assertEquals(words, order)
    }

    @Test
    fun everythingDraggingDoesHasAButtonAndAnActionForTalkBack() {
        show()
        open(keep("Buttons"))
        val labels = page(1).fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals("not to where it is", listOf("One place later", "To the end"), labels)
        rule.runOnUiThread { page(3).fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "To the start" }.action() }
        rule.waitForIdle()
        assertEquals("Three", order[0])
        page(1).performClick()
        action("Order")
        rule.shot("pages-order")
        rule.onNodeWithText("To the start").assertIsNotEnabled()
        tap("One place later")
        tap("One place later")
        assertEquals(listOf("One", "Two", "Three"), order.take(3))
        tap("To the end")
        assertEquals("Three", order.last())
    }

    @Test
    fun chosenPagesAreTurnedDuplicatedAndDeletedWithUndo() {
        show(dark = true)
        open(keep("Dark"))
        icon("Select all")
        rule.onNodeWithText("8 chosen").assertExists()
        icon("Deselect all")
        for (t in listOf("Move to", "Copy to", "Delete")) rule.onAllNodesWithText(t).assertCountEquals(0)
        page(2).performClick()
        page(4).performClick()
        action("Turn")
        assertEquals(listOf(0, 90, 0, 90), edit.pages.take(4).map { it.turn })
        pictures()
        rule.shot("pages-chosen-dark")
        action("Duplicate")
        assertEquals(listOf("One", "Two", "Two", "Three", "Four", "Four"), order.take(6))
        tap("Undo")
        action("Delete")
        assertEquals("at once, without a question", listOf("One", "Three", "Five", "Six", "Seven", "Eight"), order)
        rule.onNodeWithText("2 pages deleted").assertExists()
        rule.shot("pages-deleted-dark")
        tap("Undo")
        assertEquals(words, order)
        rule.onNodeWithText("Not saved yet").assertExists()
    }

    @Test
    fun deletingAllPagesDeletesTheDocument() {
        show()
        val doc = keep("Gone")
        open(doc)
        icon("Select all")
        action("Delete")
        rule.shot("pages-delete-all")
        rule.onNodeWithText("Delete “Gone”?").assertExists()
        rule.onAllNodesWithText("Delete").onLast().performClick()
        rule.until { left == 1 }
        assertNotNull(library.docs.value.first { it.id == doc.id }.binned)
    }

    @Test
    fun aFileFromElsewhereKeepsOnePage() {
        show()
        start(listOf(Uri.fromFile(wordPdf(app, "elsewhere", listOf("Only")))))
        rule.until { model.edit.value != null && model.busy.value == null }
        rule.onNode(hasText("Split") and hasClickAction()).performScrollTo().assertIsNotEnabled()
        page(1).performClick()
        action("Delete")
        rule.onNodeWithText("One page has to stay.").assertExists()
        assertEquals(1, edit.pages.size)
        assertEquals(0, left)
    }

    @Test
    fun leavingWithChangesAsks() {
        show()
        open(keep("Leave"))
        icon("Back")
        assertEquals(1, left)
        page(1).performClick()
        action("Turn")
        // First the tick goes.
        icon("Back")
        rule.onNodeWithText("8 pages").assertExists()
        icon("Back")
        rule.shot("pages-leave")
        tap("Stay")
        assertEquals(1, left)
        back()
        tap("Leave")
        assertEquals(2, left)
        // Under the print screen Back is for that one.
        covered = true
        rule.waitForIdle()
        rule.waitForIdle()
        back()
        assertFalse(covered)
        assertEquals(2, left)
        rule.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }

    @Test
    fun backTakesTheTicksAwayFirst() {
        show()
        open(keep("Ticked"))
        page(1).performClick()
        page(3).performClick()
        back()
        rule.onNodeWithText("8 pages").assertExists()
        page(1).performClick()
        icon("Back")
        rule.onNodeWithText("8 pages").assertExists()
        assertEquals(0, left)
        icon("Back")
        assertEquals("nothing was changed: no question", 1, left)
    }

    /** What is changed while the file is being written wouldn't be in it, and leaving would stop it. */
    @Test
    fun whileItIsSavedNothingChangesAndLeavingAsks() {
        show()
        val doc = keep("Slow")
        open(doc)
        rule.runOnUiThread { model.note(Notice("Something was done", stays = true) { error("not now") }) }
        whileMyFilesAreBusy(doc) {
            tap("Save")
            tap("Replace “Slow”")
            rule.until { rule.onAllNodesWithText("Saving…").fetchSemanticsNodes().isNotEmpty() }
            rule.shot("pages-saving")
            for (t in listOf("Save", "Add page", "Numbering", "Undo")) rule.onNode(hasText(t) and hasClickAction()).assertIsNotEnabled()
            page(1).assertIsNotEnabled()
            back()
            rule.onNodeWithText("The document is still being written.").assertExists()
            rule.shot("pages-leave-saving")
        }
        rule.until { shown == listOf(doc.id) }
        rule.waitForIdle()
        rule.onNodeWithText("Leave without saving?").assertDoesNotExist()
        assertEquals(0, left)
        page(1).assertIsEnabled()
    }

    /** What the camera took may exist nowhere else. */
    @Test
    fun leavingWhilePicturesAreStillBeingAddedAsks() {
        show()
        val doc = keep("Coming")
        open(doc)
        val photo = File(app.cacheDir, "photo.png")
        photo.outputStream().use { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        whileMyFilesAreBusy(doc) {
            // The pictures wait for the copy, which waits for My files.
            rule.runOnUiThread {
                model.send(setOf(edit.pages[0].id), PageTarget.Folder(null, "My files"), move = false) {}
                model.addPictures(listOf(photo))
            }
            rule.waitForIdle()
            back()
            rule.onNodeWithText("The new pages are still being added.").assertExists()
            tap("Stay")
        }
        rule.until { edit.pages.size == 9 && model.busy.value == null && model.coming.value == 0 }
        assertEquals(0, left)
        back()
        rule.onNodeWithText("The changes to these pages are lost.").assertExists()
    }

    @Test
    fun pagesAreAddedAtTheEnd() {
        show()
        open(keep("Add"), Shortcut.ADD_PAGE)
        rule.shot("pages-add")
        val sources = listOf("Camera", "Photos", "Another PDF", "Blank page").map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("camera, gallery, file, blank", sources.sorted(), sources)
        tap("Blank page")
        rule.onAllNodes(isSelected()).onFirst().assert(hasText("A4"))
        tap("Business card")
        rule.shot("pages-blank")
        rule.onAllNodesWithText("Add page").onLast().performClick()
        rule.until { edit.pages.size == 9 && model.busy.value == null }
        rule.waitForIdle()
        assertEquals(PageSize.CARD.width to PageSize.CARD.height, edit.pages.last().shown)
        page(9).assertExists()
        rule.shot("pages-added")
    }

    @Test
    fun onePageAfterTheOther() {
        show()
        open(keep("Pages"))
        page(2).performClick()
        action("Open")
        rule.until { model.pictures.ready(edit.pages[1], LARGE) != null }
        rule.shot("pages-one")
        rule.onNodeWithText("Page 2 of 8").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("9")
        rule.onNodeWithText("Go").assertIsNotEnabled()
        rule.shot("pages-go-to")
        rule.onNode(hasSetTextAction()).performTextReplacement("7")
        tap("Go")
        rule.onNodeWithText("Page 7 of 8").assertExists()
        assertEquals(Place.One(edit.pages[6].id), model.place.value)
        rule.shot("pages-went")
        tap("Back to page 2")
        rule.onNodeWithText("Page 2 of 8").assertExists()

        rule.onNodeWithContentDescription("Page 2").performTouchInput { swipeLeft() }
        rule.until { model.place.value == Place.One(edit.pages[2].id) }
        icon("Previous page")
        rule.until { model.place.value == Place.One(edit.pages[1].id) }

        action("Turn")
        action("Turn")
        tap("Turn all pages")
        assertTrue(edit.pages.all { it.turn == 180 })
        action("Delete")
        rule.shot("pages-delete-one")
        rule.onAllNodesWithText("Delete").onLast().performClick()
        assertEquals("Three", order[1])
        rule.onNodeWithText("Page 2 of 7").assertExists()
        back()
        assertEquals(Place.Grid, model.place.value)
    }

    @Test
    fun paperSizeOfOnePageAndOfAll() {
        show()
        open(keep("Sizes"))
        action("Page by page")
        action("Page size")
        val sizes = listOf("Original", "A4", "A5", "Business card", "Letter", "Legal").map { rule.onNodeWithText(it).fetchSemanticsNode().positionInRoot.x }
        assertEquals(sizes.sorted(), sizes)
        rule.onNodeWithText("Letter").performScrollTo().performClick()
        assertEquals(612f to 792f, edit.pages[0].shown)
        assertFalse("fills the paper", edit.pages[0].fit)
        assertNull("only this page", edit.pages[1].size)
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.shot("pages-size")
        tap("Keep its shape")
        assertTrue(edit.pages[0].fit)
        tap("Use for all pages")
        assertTrue(edit.pages.all { it.size == PageSize.LETTER && it.fit })
        assertEquals("the lying page stays so", 792f to 612f, edit.pages[3].shown)
        tap("Undo")
        assertNull(edit.pages[1].size)
        tap("Done")
        rule.onNodeWithText("Crop").assertExists()
    }

    @Test
    fun aBackgroundForOnePage() {
        show()
        open(keep("Paper"))
        action("Page by page")
        action("Background")
        tap("Vintage")
        assertEquals(listOf(Background.Paper.VINTAGE) + List(7) { null }, edit.pages.map { it.back })
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.shot("pages-background")
        rule.onNodeWithContentDescription("Green").performClick()
        assertEquals(Background.Plain(0xFF5E9D33.toInt()), edit.pages[0].back)
        icon("Another colour")
        rule.shot("pages-own-colour")
        tap("Cancel")
        tap("Original")
        assertNull(edit.pages[0].back)
    }

    @Test
    fun aFrameCutsThePage() {
        show()
        open(keep("Crop"))
        action("Page by page")
        action("Crop")
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.waitForIdle()
        rule.onNodeWithText("Done").assertIsNotEnabled()
        val frame = rule.onNodeWithContentDescription("Page 1 with a frame")
        val box = frame.fetchSemanticsNode().boundsInRoot
        val scale = minOf((box.width - 64) / 595, (box.height - 64) / 842)
        val left = (box.width - 595 * scale) / 2
        val top = (box.height - 842 * scale) / 2
        // The left side inwards, then a corner.
        frame.performTouchInput { swipe(Offset(left, height / 2f), Offset(left + 200, height / 2f), 300) }
        assertEquals(1, model.frames.value.values.single().size)
        rule.onNodeWithText("What is outside the frame is hidden, not deleted from the file.").assertExists()
        rule.shot("pages-crop")
        frame.performTouchInput { swipe(Offset(left + 200, top), Offset(left + 300, top + 120), 300) }
        rule.onNodeWithText("This frame is tilted", substring = true).assertExists()
        rule.shot("pages-crop-tilted")
        action("Preview")
        rule.until { rule.onAllNodesWithContentDescription("Page 1, cropped").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("pages-crop-preview")
        action("Frame")
        action("Make straight")
        assertEquals(3, model.frames.value.values.single().size)
        action("Undo")
        action("Undo")
        assertEquals(1, model.frames.value.values.single().size)
        action("Auto")
        rule.until { model.message.value != null }
        icon("Dismiss")

        // The next page in the same go, with TalkBack's actions.
        icon("Next page")
        rule.until { model.pictures.ready(edit.pages[1], LARGE) != null }
        rule.waitForIdle()
        rule.runOnUiThread {
            rule.onNodeWithContentDescription("Page 2 with a frame").fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Cut more at the top" }.action()
        }
        icon("Back")
        rule.shot("pages-crop-leave")
        tap("Stay")
        tap("Done")
        rule.until { model.busy.value == null && edit.pages[1].crop != null }
        assertEquals(842f * 0.95f, edit.pages[1].shown.second, 1f)
        assertTrue(edit.pages[0].shown.first < 540)
        assertNull(edit.pages[0].crop!!.flat)
        assertEquals(Place.One(edit.pages[1].id), model.place.value)
    }

    @Test
    fun numbersOnEveryPage() {
        show()
        open(keep("Numbers"), Shortcut.NUMBERING)
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.shot("pages-numbering")
        tap("Page 1 of 8")
        action("Top")
        action("Right")
        action("Also on the first page")
        icon("Red")
        val n = edit.numbering!!
        assertEquals(listOf(NumberFormat.OF, Side.RIGHT, true, false, 0xFFCB160D.toInt()), listOf(n.format, n.side, n.top, n.first, n.color))
        rule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(64f, 8f..240f))).performSemanticsAction(SemanticsActions.SetProgress) { it(150f) }
        assertEquals(150, edit.numbering!!.size)
        icon("Next page")
        rule.until { model.pictures.ready(edit.pages[1], LARGE) != null }
        rule.shot("pages-numbering-set")
        tap("Done")
        pictures()
        rule.shot("pages-grid-numbered")
        action("Numbering")
        action("Remove numbering")
        assertNull(edit.numbering)
        tap("Undo")
        assertNotNull(edit.numbering)
    }

    @Test
    fun aFooterOnEveryPage() {
        show(dark = true)
        open(keep("Footer"), Shortcut.FOOTER)
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.onNode(hasSetTextAction()).performTextInput("Made-up report for the garden club, spring edition")
        rule.shot("pages-footer-dark")
        action("Bold")
        action("Centre")
        assertTrue(edit.footer!!.bold)
        val frame = rule.onNode(hasContentDescription("Footer's frame", substring = true))
        // The frame has grown with the text. Its right side goes inwards, and its upper edge down to one line.
        val r = model.setter.on(0, 8, 595f, 842f, null, edit.footer).frame!!
        frame.performTouchInput { val k = width / 595f; swipe(Offset(r.right * k, r.centerY() * k), Offset(r.right * k - width * 0.2f, r.centerY() * k), 300) }
        assertEquals(0.7f, edit.footer!!.width, 0.01f)
        frame.performTouchInput { val k = width / 595f; swipe(Offset((r.left + edit.footer!!.width * 595 / 2) * k, r.top * k), Offset((r.left + edit.footer!!.width * 595 / 2) * k, r.bottom * k), 300) }
        assertEquals(1, edit.footer!!.lines)
        rule.onNodeWithText("The text doesn't fit", substring = true).assertExists()
        rule.shot("pages-footer-cut-dark")
        rule.onNode(hasSetTextAction()).performTextReplacement("")
        assertNull("no text, no footer, no question", edit.footer)
    }

    @Test
    fun pagesGoToAnotherDocument() {
        show()
        val folder = runBlocking { library.addFolder("Club") }
        val inside = runBlocking { library.add(wordPdf(app, "Minutes", listOf("Hello")), folder = folder.id) }
        val scan = runBlocking { scanIn(app, library, "Letter", listOf("Dear")) }
        val doc = keep("Source")
        open(doc)
        page(2).performClick()
        action("Move to")
        rule.shot("pages-move")
        rule.onNodeWithText("These pages are in it already").assertExists()
        rule.onAllNodes(hasText("Source") and hasClickAction()).assertCountEquals(0)
        tap("Letter")
        rule.shot("pages-into-scan")
        tap("Cancel")
        tap("Club")
        rule.shot("pages-move-folder")
        tap("Minutes")
        rule.until { edit.pages.size == 7 && model.busy.value == null }
        assertEquals(listOf("Hello", "Two"), wordsOf(library.fileOf(inside)))
        assertEquals(words - "Two", wordsOf(library.fileOf(doc)))
        assertTrue(library.docs.value.first { it.id == scan.id }.scanned)
        rule.onNodeWithText("1 page moved to “Minutes”").assertExists()

        page(1).performClick()
        action("Copy to")
        tap("New document")
        rule.until { library.docs.value.size == 5 && model.busy.value == null }
        assertEquals(listOf("One"), wordsOf(library.fileOf(library.docs.value.last())))
        assertEquals(7, edit.pages.size)
    }

    @Test
    fun splittingAsks() {
        show()
        val doc = keep("Split", words.take(3))
        open(doc)
        action("Split")
        rule.shot("pages-split")
        tap("Remove this document")
        rule.onAllNodesWithText("Split").onLast().performClick()
        rule.until { left == 1 }
        assertEquals(3, library.docs.value.count { it.binned == null })
        assertNotNull(library.docs.value.first { it.id == doc.id }.binned)
    }

    @Test
    fun allPagesChosenAreSplitLikeNoneChosen() {
        show()
        open(keep("Split", words.take(2)))
        page(1).performClick()
        page(2).performClick()
        action("Split off")
        rule.onNodeWithText("Split into 2 documents?").assertExists()
        rule.onNodeWithText("Remove this document").assertExists()
        rule.onAllNodesWithText("One document").assertCountEquals(0)
    }

    /** The document it is saved over stays the first one, whatever else was added. */
    @Test
    fun withPagesOfALockedDocumentTheNewOneIsLockedToo() {
        val pin = ItemLock("1", false)
        val other = keep("Diary", listOf("Six", "Seven")).let { d -> runBlocking { library.update(d.id) { it.copy(lock = pin) } }!! }
        val doc = keep("Plan", listOf("One", "Two"))
        show()
        open(doc)
        rule.runOnUiThread { model.add(listOf(library.uriOf(other)), single = false) }
        rule.until { edit.pages.size == 4 && model.busy.value == null }
        tap("Save")
        rule.onNodeWithText("Replace “Plan”", substring = true).assertExists()
        tap("In My files, as a new file")
        rule.until { shown.isNotEmpty() }
        assertEquals(pin, library.tree[shown.single()]?.lock)
        // Split and sent somewhere, too.
        rule.runOnUiThread { model.split(listOf(setOf(edit.pages.last().id)), remove = false) {} }
        rule.until { model.busy.value == null && library.docs.value.size == 4 }
        assertEquals(pin, library.docs.value.last().lock)
    }

    @Test
    fun savingInPlaceAsksWhenASignatureOrObjectsAreLost() {
        show()
        val doc = runBlocking { library.add(signed(wordPdf(app, "Contract", words))) }.also { keepObjects(library, it) }
        val before = library.fileOf(doc).readBytes()
        open(doc)
        page(1).performClick()
        action("Turn")
        tap("Save")
        tap("Replace “Contract”")
        rule.onNodeWithText("“Contract” is digitally signed. The signature won't be valid any more.", substring = true).assertExists()
        rule.onNodeWithText("What was added to “Contract” with Edit PDF stays, but can't be changed any more.", substring = true).assertExists()
        rule.shot("pages-replace-signed")
        tap("Cancel")
        assertTrue(before.contentEquals(library.fileOf(doc).readBytes()))
        tap("Save")
        tap("Replace “Contract”")
        tap("Replace")
        rule.until { shown.size == 1 }
        assertFalse(before.contentEquals(library.fileOf(doc).readBytes()))
    }

    @Test
    fun savingInPlaceOfAScanAsksWhenItsPagesCannotFollow() {
        show()
        val doc = runBlocking { scanIn(app, library, "Scan", words) }
        open(doc)
        page(1).performClick()
        action("Turn")
        tap("Save")
        tap("Replace “Scan”")
        rule.until { shown.size == 1 }
        assertTrue(library.docs.value.first { it.id == doc.id }.scanned)
        action("Duplicate")
        tap("Save")
        tap("Replace “Scan”")
        rule.shot("pages-replace-scan")
        rule.onNodeWithText("Replace the scan?").assertExists()
        tap("Replace")
        rule.until { shown.size == 2 }
        library.docs.value.first { it.id == doc.id }.let { assertFalse(it.scanned); assertEquals(9, it.pages) }
    }

    @Test
    fun sharingSendsTheChosenPages() {
        show()
        open(keep("Share"))
        page(2).performClick()
        page(3).performClick()
        action("Share")
        rule.until { opened.size == 1 && model.busy.value == null }
        assertEquals(Tool.SHARE, opened[0].first)
        File(opened[0].second.single().path!!).let { assertEquals("Share pages 2-3.pdf", it.name); assertEquals(listOf("Two", "Three"), wordsOf(it)) }
        // Off until the screen has heard that the sharing is done.
        rule.until { rule.onAllNodes(hasContentDescription("Print") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        icon("Print")
        rule.until { printed.size == 1 }
        assertEquals("the whole document", words, wordsOf(printed[0]))
    }

    @Test
    fun withoutAFileItAsksForOneAtOnce() {
        show()
        start(emptyList(), Shortcut.NUMBERING)
        rule.waitForIdle()
        // My files are empty: the phone's own picker comes.
        val asked = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, asked.intent.action)
        rule.runOnIdle { shadowOf(rule.activity).receiveResult(asked.intent, Activity.RESULT_CANCELED, null) }
        rule.onNodeWithText("Add numbering").assertExists()
        rule.onNodeWithText("Choose a file").assertIsEnabled()
        rule.shot("pages-empty")
        assertNull("only once", shadowOf(rule.activity).nextStartedActivityForResult)
    }

    @Test
    fun withoutAFileItOffersThoseOfMyFiles() {
        keep("Report")
        show()
        start(emptyList(), Shortcut.NUMBERING)
        rule.onNodeWithText("Report").performClick()
        rule.until { model.place.value == Place.Numbers && model.busy.value == null }
        assertNotNull(edit.numbering)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun largeTextOnASmallPhone() {
        show(large = 2f)
        open(keep("Large"))
        pictures()
        rule.shot("pages-large-grid")
        page(1).performClick()
        rule.shot("pages-large-chosen")
        action("Open")
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.shot("pages-large-one")
        action("Page size")
        rule.shot("pages-large-size")
        tap("Done")
        action("Crop")
        rule.shot("pages-large-crop")
        back()
        back()
        page(1).performClick()
        action("Numbering")
        rule.shot("pages-large-numbering")
        tap("Done")
        action("Split")
        rule.shot("pages-large-split")
        tap("Cancel")
        action("Add page")
        tap("Blank page")
        rule.shot("pages-large-blank")
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xhdpi")
    fun theFooterOnAPhoneThatLies() {
        show()
        open(keep("Lying"), Shortcut.FOOTER)
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.onNode(hasSetTextAction()).performTextInput("Garden club")
        rule.shot("pages-lying-footer")
        tap("Done")
        pictures()
        rule.shot("pages-lying-grid")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun theInnerScreenOfAFoldTurned() {
        everyScreen("932")
        val picture = rule.onNodeWithContentDescription("Page 1 with a frame").fetchSemanticsNode().size
        assertTrue("the page to crop is large: $picture", picture.height > 500 * 2)
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun theInnerScreenOfAFold() = everyScreen("704")

    /** The main screens on a wide window; ends in Crop. */
    private fun everyScreen(name: String) {
        show()
        open(keep("Wide"))
        pictures()
        val y = rule.onAllNodes(hasContentDescription("Page ", substring = true)).fetchSemanticsNodes().map { it.boundsInRoot.top }
        assertTrue("more than three to a row", y.count { it == y.first() } > 3)
        rule.shot("pages-$name-grid")
        page(1).performClick()
        page(2).performClick()
        rule.shot("pages-$name-chosen")
        drag(1, 7) { rule.shot("pages-$name-drag") }
        assertEquals("two pages leave seven places, and the finger is at the last", listOf("One", "Two"), order.takeLast(2))
        icon("Undo")
        rule.runOnUiThread { model.chooseAll(false) }
        rule.waitForIdle()
        action("Numbering")
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        rule.shot("pages-$name-numbering")
        tap("Done")
        action("Footer")
        rule.onNode(hasSetTextAction()).performTextInput("Garden club")
        rule.shot("pages-$name-footer")
        tap("Done")
        page(1).performClick()
        action("Open")
        rule.shot("pages-$name-one")
        action("Page size")
        rule.shot("pages-$name-size")
        tap("Done")
        action("Background")
        rule.shot("pages-$name-background")
        tap("Done")
        action("Crop")
        rule.waitForIdle()
        rule.shot("pages-$name-crop")
    }

    @Test
    @Config(qualifiers = "w932dp-h932dp-xhdpi")
    fun foldingAndUnfoldingKeepsWhatIsDone() {
        val cover = DpSize(411.dp, 659.dp)
        val inner = DpSize(932.dp, 704.dp)
        size = cover
        show()
        open(keep("Folded"), Shortcut.FOOTER)
        rule.onNode(hasSetTextAction()).performTextInput("Garden club")
        size = inner
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasText("Garden club")).assertExists()
        tap("Done")
        page(3).performClick()
        action("Open")
        action("Crop")
        rule.until { model.pictures.ready(edit.pages[2].copy(crop = null), LARGE) != null }
        val frame = rule.onNodeWithContentDescription("Page 3 with a frame")
        rule.runOnUiThread { frame.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Cut more at the top" }.action() }
        rule.waitForIdle()
        size = cover
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Page 3 with a frame").assertExists()
        assertEquals("the frame is kept", 1, model.frames.value.values.single().size)
        size = inner
        rule.waitForIdle()
        tap("Done")
        rule.until { model.busy.value == null && edit.pages[2].crop != null }
    }

    @Test
    fun threeHundredPages() {
        show()
        open(keep("Long", List(300) { "P$it" }))
        rule.waitForIdle()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(299)
        page(300).assertExists()
        assertTrue("only the pages on the screen are there", rule.onAllNodes(hasContentDescription("Page ", substring = true)).fetchSemanticsNodes().size < 30)
    }

    @Test
    fun aHeldPageThatIsNotTickedTakesTheTickedOnesAlong() {
        show()
        open(keep("Join"))
        pictures()
        page(1).performClick()
        page(2).performClick()
        drag(6, 8)
        assertEquals(listOf("Three", "Four", "Five", "Seven", "Eight", "One", "Two", "Six"), order)
        rule.onNodeWithText("3 chosen").assertExists()
    }

    @Test
    fun theWayBackAfterGoToPageGoes() {
        show()
        open(keep("Way"))
        fun go() {
            rule.onNodeWithText(" of 8", substring = true).performClick()
            rule.onNode(hasSetTextAction()).performTextReplacement("7")
            tap("Go")
            rule.onNodeWithText("Back to page", substring = true).assertExists()
        }
        page(2).performClick()
        action("Open")
        go()
        icon("Previous page")
        rule.until { model.place.value == Place.One(edit.pages[5].id) }
        rule.onAllNodesWithText("Back to page", substring = true).assertCountEquals(0)
        go()
        rule.mainClock.advanceTimeBy(11_000)
        rule.waitForIdle()
        rule.onAllNodesWithText("Back to page", substring = true).assertCountEquals(0)
    }

    @Test
    fun whereToIsSearchedAndGetsANewFolder() {
        show()
        val folder = runBlocking { library.addFolder("Club") }
        runBlocking { library.add(wordPdf(app, "Minutes", listOf("Hello")), folder = folder.id) }
        val hidden = runBlocking { library.addFolder("Private") { it.copy(lock = ItemLock("1", false)) } }
        runBlocking { library.add(wordPdf(app, "Minutes of nobody", listOf("Hush")), folder = hidden.id) }
        open(keep("Finding"))
        page(1).performClick()
        action("Copy to")
        rule.onNode(hasSetTextAction()).performTextInput("minu")
        rule.shot("pages-to-search")
        rule.onNodeWithText("Minutes").assertExists()
        rule.onAllNodesWithText("Minutes of nobody").assertCountEquals(0)
        rule.onNodeWithText("My files / Club", substring = true).assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement("nothing like it")
        rule.onNodeWithText("No PDF or folder with this name.").assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement("")
        icon("New folder")
        rule.shot("pages-to-new-folder")
        rule.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Garden")
        action("Create folder")
        rule.until { library.docs.value.any { it.name == "Garden" } }
        rule.until { rule.onAllNodesWithText("In Garden").fetchSemanticsNodes().isNotEmpty() }
        tap("New document")
        rule.until { library.docs.value.any { it.folder != null && it.folder == library.docs.value.first { f -> f.name == "Garden" }.id } }
    }

    @Test
    fun aDocumentWithLimitsAsksFirst() {
        show()
        val limited = File(app.cacheDir, "Rules.pdf")
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(wordPdf(app, "rules", listOf("Hello"))).use { d ->
            d.protect(com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner", "", com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()))
            d.save(limited)
        }
        val target = runBlocking { library.add(limited) }
        open(keep("Asking"))
        page(1).performClick()
        action("Copy to")
        tap("Rules")
        rule.until { model.unprotects.value != null && model.busy.value == null }
        rule.waitForIdle()
        rule.shot("pages-protection")
        tap("Go on")
        rule.until { model.unprotects.value == null && model.notice.value != null && model.busy.value == null }
        assertEquals(listOf("Hello", "One"), wordsOf(library.fileOf(library.docs.value.first { it.id == target.id })))
    }

    @Test
    fun theNumbersFrameIsPulled() {
        show()
        open(keep("Frame"), Shortcut.NUMBERING)
        rule.until { model.pictures.ready(edit.pages[0], LARGE) != null }
        val frame = rule.onNode(hasContentDescription("Number's frame", substring = true))
        fun box() = model.setter.on(0, 8, 595f, 842f, edit.numbering, null).numbers!!
        fun pull(from: Offset, x: Float, y: Float) = frame.performTouchInput { val k = width / 595f; swipe(from * k, (from + Offset(x, y)) * k, 300) }
        pull(box().run { Offset(left, centerY()) }, 595 * 0.1f, 0f)
        assertEquals(0.15f, edit.numbering!!.margin, 0.01f)
        pull(box().run { Offset(centerX(), top) }, 0f, -2 * box().height())
        assertEquals(3, edit.numbering!!.lines)
        rule.shot("pages-numbering-frame")
        action("Top")
        rule.waitForIdle()
        pull(box().run { Offset(centerX(), bottom) }, 0f, -box().height() / 3)
        assertEquals(2, edit.numbering!!.lines)
        rule.runOnUiThread { frame.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Further from the edge" }.action() }
        rule.waitForIdle()
        assertEquals(3, edit.numbering!!.lines)
    }
}
