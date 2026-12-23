package app.printjet.ui

import android.app.Application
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.SplitBy
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.GraphicsMode

/** Merge, Split and Protect as the user sees them, and what happens to the originals. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class MergeSplitScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library get() = Library.of(app)
    private lateinit var model: PdfToolsModel
    private val shown = mutableListOf<String>()
    private val around = mutableListOf<String>()
    private var left = 0
    private var dark by mutableStateOf(false)
    private var textSize by mutableStateOf(1f)

    @Before
    fun setUp() {
        PdfTools.init(app)
        FilePrefs.setBin(app, true)
        model = ViewModelProvider(rule.activity)[PdfToolsModel::class.java]
    }

    private fun pdf(name: String, pages: Int): File = File(app.filesDir, "$name.pdf").also { f ->
        PDDocument().use { d ->
            repeat(pages) { n ->
                val page = PDPage().also(d::addPage)
                PDPageContentStream(d, page).use { c ->
                    c.beginText()
                    c.setFont(PDType1Font.HELVETICA_BOLD, 60f)
                    c.newLineAtOffset(80f, 620f)
                    c.showText("$name ${n + 1}")
                    c.endText()
                    repeat(12) { c.addRect(80f, 540f - it * 36, 450f, 10f) }
                    c.fill()
                }
            }
            d.save(f)
        }
    }

    private fun kept(name: String, pages: Int, set: (Doc) -> Doc = { it }): Doc = runBlocking { library.add(pdf(name, pages), set = set) }

    private fun show(task: PdfTask, vararg files: Uri) {
        // As Tools.open does it: the files come first. Without any, the tool asks for them at once.
        rule.runOnUiThread { model.add(files.toList(), single = task != PdfTask.MERGE) }
        rule.setContent {
            PrintJetTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, textSize)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Box { PdfToolScreen(task, model, ToolHost({ left++ }, {}, show = { shown += it }, showAround = { around += it })) }
                    }
                }
            }
        }
        rule.until { model.busy.value == null }
        rule.waitForIdle()
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun tapPage(text: String) = rule.onNodeWithContentDescription(text).performClick()
    private fun save() {
        tap("Save")
        rule.onNodeWithText("In My files").performClick()
    }
    private fun doc(name: String) = library.docs.value.single { it.name == name }
    private fun pictures(name: String) {
        rule.until { rule.mainClock.advanceTimeBy(50); true }
        Thread.sleep(400)
        rule.shot(name)
        dark = true
        rule.shot("$name-dark")
        dark = false
        rule.waitForIdle()
    }

    @Test
    fun pagesAreTakenOutAsOneFileOrSeparately() {
        val original = kept("Report", 7)
        show(PdfTask.SPLIT, library.uriOf(original))
        tapPage("Page 2")
        tapPage("Page 4")
        rule.onNodeWithText("2 of 7 chosen").assertExists()
        rule.onNodeWithText("1 new file").assertExists()
        rule.onNodeWithContentDescription("Print").assertIsEnabled()
        tap("Separately")
        rule.onNodeWithText("2 new files").assertExists()
        rule.onNodeWithContentDescription("Page 4").assertIsOn()
        pictures("split-pages")
        tap("Save")
        assertTrue("some pages don't take the place of all", rule.onAllNodesWithText("Replace", substring = true).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("In My files").performClick()
        rule.until { library.docs.value.size == 3 }
        assertEquals(listOf("Report", "Report page 2", "Report page 4"), library.docs.value.map { it.name })
        assertNull("the original stays", library.tree[original.id]!!.binned)
        assertEquals(7, library.tree[original.id]!!.pages)

        tap("None")
        rule.onNodeWithText("No pages chosen").assertExists()
        tap("All")
        rule.onNodeWithText("7 of 7 chosen").assertExists()
    }

    @Test
    fun withoutAChoiceEveryPageBecomesAFileAfterAQuestion() {
        val original = kept("Report", 5)
        show(PdfTask.SPLIT, library.uriOf(original))
        rule.onNodeWithText("Every page a file").assertExists()
        rule.onNodeWithText("5 new files").assertExists()
        save()
        rule.onNodeWithText("Make every page a file?").assertExists()
        rule.shot("split-every-page")
        tap("Cancel")
        rule.waitForIdle()
        assertEquals("nothing was made", 1, library.docs.value.size)
        save()
        tap("Make 5 files")
        rule.until { library.docs.value.size == 6 }
        assertEquals((1..5).map { "Report page $it" }, library.docs.value.drop(1).map { it.name })
        assertTrue(library.docs.value.drop(1).all { it.pages == 1 })
        assertNull(library.tree[original.id]!!.binned)
        // It stays chosen, and goes on from there.
        rule.onNodeWithText("5 of 5 chosen").assertExists()
        tapPage("Page 1")
        rule.onNodeWithText("4 new files").assertExists()
    }

    @Test
    fun aTapBetweenTwoPagesCutsAndJoins() {
        show(PdfTask.SPLIT, Uri.fromFile(pdf("Report", 7)))
        assertTrue("not a document of My files", rule.onAllNodesWithText("Move", substring = true).fetchSemanticsNodes().isEmpty())
        tap("By ranges")
        rule.onNodeWithText("File 1  Pages 1–7").assertExists()
        rule.onNodeWithText("Not cut yet").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        pictures("split-ranges-none")
        tapPage("Cut after page 2")
        rule.onNodeWithText("File 1  Pages 1–2").assertExists()
        rule.onNodeWithText("File 2  Pages 3–7").assertExists()
        tapPage("Cut after page 3")
        rule.onNodeWithText("File 2  Page 3").assertExists()
        rule.onNodeWithText("File 3  Pages 4–7").assertExists()
        rule.onNodeWithContentDescription("Cut after page 3").assertIsOn()
        rule.onNodeWithText("3 new files").assertExists()
        pictures("split-ranges")
        tapPage("Cut after page 2")
        rule.onNodeWithText("File 1  Pages 1–3").assertExists()
        assertEquals(setOf(3), model.split.value.cuts)
        // The other tab keeps its own choice.
        tap("Take out pages")
        rule.onNodeWithText("No pages chosen").assertExists()
        tap("By ranges")
        save()
        rule.until { library.docs.value.size == 2 }
        assertEquals(listOf("Report pages 1-3" to 3, "Report pages 4-7" to 4), library.docs.value.map { it.name to it.pages })
    }

    @Test
    fun aFileOfOnePageHasNothingToSplit() {
        show(PdfTask.SPLIT, Uri.fromFile(pdf("Note", 1)))
        rule.onNodeWithText("This PDF has only one page, so there is nothing to split.").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        tap("By ranges")
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.shot("split-one-page")
    }

    @Test
    fun ofThreeHundredPagesOnlyThoseOnTheScreenAreDrawn() {
        val drawn: MutableSet<Int> = ConcurrentHashMap.newKeySet()
        val before = PdfPictures.opener
        PdfPictures.opener = { f -> before(f).let { p -> object : PdfPages by p { override fun draw(page: Int, scale: Float) = p.draw(page, scale).also { drawn += page } } } }
        show(PdfTask.SPLIT, Uri.fromFile(pdf("Book", 300)))
        rule.until { drawn.size >= 6 }
        assertTrue("$drawn", drawn.size < 40)
        tap("By ranges")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(300)
        rule.until { 299 in drawn }
        assertTrue("$drawn", drawn.size < 100)
        tapPage("Cut after page 299")
        rule.onNodeWithText("2 new files").assertExists()
        rule.shot("split-300")
    }

    @Test
    fun theOriginalGoesToTheBinOnlyWhenAskedAndOnlyWhenTheNewFileIsKept() {
        val a = kept("Bill", 1) { it.copy(scanned = true) }
        val b = kept("Letter", 2)
        val elsewhere = Uri.fromFile(pdf("Phone", 1))
        show(PdfTask.MERGE, library.uriOf(a), library.uriOf(b), elsewhere)
        rule.onNode(isToggleable()).assertIsOff()
        pictures("merge")
        rule.onNodeWithText("Move the 2 originals to the bin").performScrollTo().performClick()
        rule.onNode(isToggleable()).assertIsOn()
        rule.shot("merge-bin")
        rule.onNodeWithContentDescription("Share").performClick()
        // Android's FileProvider remembers the folders of the first test in the process: then it says so.
        rule.until { shadowOf(app).nextStartedActivity != null || model.message.value != null }
        rule.waitForIdle()
        assertTrue("sharing keeps nothing, so nothing goes", library.tree.bin.isEmpty())
        save()
        rule.until { shown.isNotEmpty() }
        val new = doc("Bill (merged)")
        assertEquals(4, new.pages)
        assertEquals(listOf(new.id), shown)
        assertEquals(setOf(a.id, b.id), library.tree.bin.map { it.id }.toSet())
        runBlocking { library.restore(listOf(a.id)) }
        assertNull("it can be brought back", library.tree[a.id]!!.binned)
    }

    @Test
    fun withoutTheBinItAsksBeforeDeletingForGood() {
        FilePrefs.setBin(app, false)
        val a = kept("Report", 2)
        show(PdfTask.SPLIT, library.uriOf(a))
        tap("Delete the original")
        tap("By ranges")
        tapPage("Cut after page 1")
        save()
        rule.until { rule.onAllNodesWithText("Delete the original for good?").fetchSemanticsNodes().isNotEmpty() }
        assertNotNull("the new files are there first", doc("Report page 1"))
        rule.shot("originals-no-bin")
        tap("Keep")
        rule.until { around.size == 1 }
        assertNotNull(library.tree[a.id])
        save()
        rule.until { rule.onAllNodesWithText("Delete the original for good?").fetchSemanticsNodes().isNotEmpty() }
        tap("Delete")
        rule.until { around.size == 2 }
        assertNull(library.tree[a.id])
        assertEquals(4, library.docs.value.size)
    }

    @Test
    fun aLockedDocumentAddedLaterTakesTheChoiceBack() {
        val a = kept("Bill", 1)
        val b = kept("Letter", 1)
        val secret = kept("Diary", 1) { it.copy(lock = ItemLock("x", false)) }
        show(PdfTask.MERGE, library.uriOf(a), library.uriOf(b))
        tap("Move the 2 originals to the bin")
        rule.onNode(isToggleable()).assertIsOn()
        rule.runOnIdle { model.add(listOf(library.uriOf(secret)), single = false) }
        rule.until { model.files.value.size == 3 }
        rule.onNode(isToggleable()).assertIsOff()
    }

    @Test
    fun mergeNeedsTwoFilesAndIsPutInOrderWithTheMenu() {
        show(PdfTask.MERGE, Uri.fromFile(pdf("One", 1)))
        rule.onNodeWithText("Add another file: there is nothing to join yet.").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.shot("merge-one")
        rule.runOnIdle { model.add(listOf(Uri.fromFile(pdf("Two", 2)), Uri.fromFile(pdf("Three", 3))), single = false) }
        rule.until { model.files.value.size == 3 }
        fun menu(file: String, entry: String) {
            tapPage("Options for $file")
            if (file == "Two" ) rule.shot("merge-menu")
            tap(entry)
            rule.waitForIdle()
        }
        menu("Two", "Move down")
        assertEquals(listOf("One", "Three", "Two"), model.files.value.map { it.name })
        menu("Three", "Move up")
        assertEquals(listOf("Three", "One", "Two"), model.files.value.map { it.name })
        menu("One", "Leave out")
        assertEquals(listOf("Three", "Two"), model.files.value.map { it.name })
        rule.onNodeWithText("5 pages").assertExists()
    }

    @Test
    fun aFileDraggedToTheEdgeOfALongListScrollsIt() {
        show(PdfTask.MERGE, *(1..20).map { Uri.fromFile(pdf("F$it", 1)) }.toTypedArray())
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Move F2").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, 50f)) }
        }
        // What a touch changed is drawn once the main thread is idle: the clock goes on in small steps.
        repeat(60) {
            rule.mainClock.advanceTimeBy(100)
            rule.waitForIdle()
        }
        rule.onNodeWithContentDescription("Move F2").performTouchInput { up() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals("F2", model.files.value.last().name)
    }

    @Test
    fun leavingAsksOnlyWhenSomethingWouldBeLost() {
        show(PdfTask.SPLIT, Uri.fromFile(pdf("Report", 4)))
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals(1, left) }
        tapPage("Page 2")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Nothing saved yet").assertExists()
        rule.shot("leave")
        tap("Stay")
        rule.runOnIdle { assertEquals(1, left) }
        save()
        rule.until { shown.size == 1 }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals("it was saved", 2, left) }
        tapPage("Page 3")
        rule.onNodeWithContentDescription("Back").performClick()
        tap("Leave")
        rule.runOnIdle { assertEquals(3, left) }
    }

    @Test
    fun protectAsksTwiceAndCanTakeAKnownPasswordAway() {
        val open = pdf("Contract", 3)
        val locked = File(app.filesDir, "Locked.pdf").also { PdfTools.protect(open, it, "old") }
        show(PdfTask.PROTECT, Uri.fromFile(open))
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Password")).performTextInput("new-1")
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Password again")).performTextInput("new-2")
        rule.onNodeWithText("The passwords don't match.").assertExists()
        rule.onNodeWithText("Save").assertIsNotEnabled()
        pictures("protect")

        rule.runOnIdle { model.add(listOf(Uri.fromFile(locked)), single = true) }
        rule.until { model.locked.value != null && model.busy.value == null }
        // The dialog has a text field, with which Compose is never idle in tests.
        rule.runOnUiThread { model.unlock("old") }
        rule.until { model.files.value.isNotEmpty() && model.busy.value == null }
        rule.onNodeWithText("Save").assertIsNotEnabled()
        rule.shot("protect-known")
        tap("Remove")
        rule.onNodeWithText("The new file has no password: anyone can open it.").assertExists()
        rule.shot("protect-remove")
        save()
        rule.until { shown.size == 1 }
        assertEquals("readable again", 3, doc("Locked (unlocked)").pages)
    }

    @Test
    fun largeTextStillFits() {
        textSize = 2f
        val original = kept("Report of the year", 7) { it.copy(scanned = true) }
        show(PdfTask.SPLIT, library.uriOf(original))
        rule.shot("large-split-top")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Page 1"))
        tapPage("Page 1")
        rule.shot("large-split")
        tap("By ranges")
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Cut after page 1"))
        tapPage("Cut after page 1")
        rule.shot("large-ranges")
        assertEquals(SplitBy.RANGES, model.split.value.by)
        assertFalse(model.split.value.groups(7).isEmpty())
    }

    @Test
    fun largeTextStillFitsInMerge() {
        textSize = 2f
        val original = kept("Report of the year", 7) { it.copy(scanned = true) }
        show(PdfTask.MERGE, library.uriOf(original), Uri.fromFile(pdf("Letter", 1)))
        rule.shot("large-merge")
    }

    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theOriginalStaysWhenSomeOfItsPagesAreInNoNewFile() {
        FilePrefs.setBin(app, false)
        val a = kept("Report", 3)
        show(PdfTask.SPLIT, library.uriOf(a))
        tap("Delete the original")
        rule.onNodeWithText("Delete the original").assertIsOn()
        tapPage("Page 1")
        rule.onNodeWithText("Delete the original").assertIsOff().assertIsNotEnabled()
        rule.onNodeWithText("It stays: not every page is in a new file.").assertExists()
        pictures("split-original-stays")
        save()
        rule.until { shown.size == 1 }
        assertFalse(sees("for good?"))
        assertNotNull(library.tree[a.id])
        tap("All")
        rule.onNodeWithText("Delete the original").assertIsOn().assertIsEnabled()
        save()
        rule.until { sees("Delete the original for good?") }
        tap("Delete")
        rule.until { shown.size == 2 }
        assertNull(library.tree[a.id])
    }

    @Test
    fun severalNewFilesLeadToWhereTheyAre() {
        show(PdfTask.SPLIT, library.uriOf(kept("Report", 3)))
        save()
        assertTrue("they go into My files", rule.onAllNodesWithText("Move the original to the bin").fetchSemanticsNodes().size == 2)
        tap("Make 3 files")
        rule.until { around.isNotEmpty() }
        assertEquals("Report page 1", library.tree[around.single()]!!.name)
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals("saved: nothing to ask", 1, left) }
    }

    @Test
    fun theOriginalIsNoQuestionWhenTheNewFilesGoElsewhere() {
        show(PdfTask.SPLIT, library.uriOf(kept("Report", 3)))
        rule.onNodeWithContentDescription("Share").performClick()
        rule.onNodeWithText("Make every page a file?").assertExists()
        assertEquals("only behind the question", 1, rule.onAllNodesWithText("Move the original to the bin").fetchSemanticsNodes().size)
        tap("Make 3 files")
        rule.until { shadowOf(app).nextStartedActivity != null || model.message.value != null }
        rule.waitForIdle()
        back()
        rule.onNodeWithText("Nothing saved yet").assertExists()
        assertEquals("shared is not saved", 0, left)
    }

    @Test
    fun backAsksWhileTheNewFilesAreStillBeingSaved() {
        val doc = kept("Book", 5)
        val hold = CountDownLatch(1)
        show(PdfTask.SPLIT, library.uriOf(doc))
        tap("By ranges")
        tapPage("Cut after page 2")
        // My files is busy with something else, so they are made but wait there.
        val other = CoroutineScope(Dispatchers.Default).launch { library.add(pdf("Other", 1), set = { hold.await(); it }) }
        Thread.sleep(300)
        save()
        rule.until { sees("Saving…") }
        back()
        rule.onNodeWithText("Still working").assertExists()
        rule.shot("leave-saving")
        assertEquals(0, left)
        hold.countDown()
        rule.until { around.isNotEmpty() && other.isCompleted }
        rule.waitForIdle()
        assertFalse("the question has gone by itself", sees("Still working"))
        assertEquals(4, library.docs.value.size)
    }

    @Test
    fun aProblemIsSeenWhereverTheUserHasScrolledTo() {
        show(PdfTask.SPLIT, Uri.fromFile(pdf("Book", 100)))
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(90)
        rule.runOnIdle { model.say("There is no room left on this phone.") }
        rule.onNodeWithText("There is no room left on this phone.").assertIsDisplayed()
        rule.shot("split-problem")
    }

    @Test
    fun aProblemIsSeenBelowALongListToo() {
        show(PdfTask.MERGE, *(1..12).map { Uri.fromFile(pdf("F$it", 1)) }.toTypedArray())
        rule.onNodeWithText("Add files").performScrollTo()
        rule.runOnIdle { model.say("bad can't be read.") }
        rule.onNodeWithText("bad can't be read.").assertIsDisplayed()
        rule.shot("merge-problem")
    }

    @Test
    fun twoTapsBeforeTheScreenIsDrawnAgainBothCount() {
        show(PdfTask.SPLIT, Uri.fromFile(pdf("Report", 6)))
        fun both(a: String, b: String) {
            val taps = listOf(a, b).map { rule.onNodeWithContentDescription(it).fetchSemanticsNode().config[SemanticsActions.OnClick].action!! }
            rule.runOnUiThread { taps.forEach { it() } }
            rule.waitForIdle()
        }
        both("Page 1", "Page 4")
        assertEquals(setOf(0, 3), model.split.value.picked)
        tap("By ranges")
        both("Cut after page 1", "Cut after page 4")
        assertEquals(setOf(1, 4), model.split.value.cuts)
    }

    @Test
    fun aPrivateDocumentAsTheSecondFileMakesTheResultPrivate() {
        val lock = ItemLock("x", false)
        val open = kept("Bill", 1)
        val secret = runBlocking { library.add(pdf("Diary", 1), folder = Library.SAFE, set = { it.copy(lock = lock) }) }
        show(PdfTask.MERGE, library.uriOf(open), library.uriOf(secret))
        save()
        rule.until { shown.isNotEmpty() || around.isNotEmpty() }
        val new = doc("Bill (merged)")
        assertEquals(lock, new.lock)
        assertEquals(Library.SAFE, new.folder)
    }

    @Test
    fun thatTheNewFileHasNoPasswordIsSaidInFull() {
        textSize = 2f
        val open = pdf("Contract", 2)
        val locked = File(app.filesDir, "Locked.pdf").also { PdfTools.protect(open, it, "old") }
        show(PdfTask.MERGE, Uri.fromFile(open))
        rule.runOnIdle { model.add(listOf(Uri.fromFile(locked)), single = false) }
        rule.until { model.locked.value != null && model.busy.value == null }
        rule.runOnUiThread { model.unlock("old") }
        rule.until { model.files.value.size == 2 && model.busy.value == null }
        rule.onNodeWithText("The new file has no password: anyone can open it.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("4 pages").assertExists()
        rule.shot("large-merge-password")
    }

    @Test
    fun aPageIsOneStopForAScreenReader() {
        show(PdfTask.SPLIT, Uri.fromFile(pdf("Report", 4)))
        rule.onNodeWithContentDescription("Page 3").assertExists()
        assertTrue(rule.onAllNodesWithText("3").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun splitStartsAtThePageThatWasRead() {
        val doc = kept("Book", 60)
        PageInView.leave(library.uriOf(doc), 40)
        show(PdfTask.SPLIT, library.uriOf(doc))
        rule.onNodeWithContentDescription("Page 41").assertIsDisplayed()
    }

    @Test
    fun longNamesAreToldApartInMerge() {
        show(PdfTask.MERGE, Uri.fromFile(pdf("Contract Smith 2026-11-12", 1)), Uri.fromFile(pdf("Contract Smith 2026-11-30", 1)))
        pictures("merge-names")
    }

    @Test
    @Config(qualifiers = "w659dp-h411dp-land-xhdpi")
    fun onAPhoneTurnedSidewaysAWholePageIsSeen() {
        show(PdfTask.SPLIT, library.uriOf(kept("Report", 20)))
        rule.shot("low-split-top")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        rule.onNodeWithContentDescription("Page 1").assertIsDisplayed()
        // As high as the page itself: nothing of it is cut off.
        val page = rule.onNodeWithContentDescription("Page 1").fetchSemanticsNode()
        assertEquals(page.size.height.toFloat(), page.boundsInRoot.height, 1f)
        tapPage("Page 2")
        rule.shot("low-split")
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        tap("Separately")
        assertTrue(model.split.value.separate)
    }

    private fun wide(name: String) {
        show(PdfTask.SPLIT, library.uriOf(kept("Report", 40)))
        tapPage("Page 2")
        pictures("$name-pages")
        tap("By ranges")
        tapPage("Cut after page 3")
        pictures("$name-ranges")
        tapPage("Cut after page 3")
        rule.onNodeWithText("Not cut yet").assertExists()
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun splitOnTheInnerScreenTurned() = wide("wide-split")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun splitOnTheInnerScreen() = wide("inner-split")

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun mergeOnTheInnerScreen() {
        show(PdfTask.MERGE, library.uriOf(kept("Bill", 1)), library.uriOf(kept("Letter", 2)))
        pictures("wide-merge")
    }
}
