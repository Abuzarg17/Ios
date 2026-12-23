package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.printjet.MadeUpPhotos
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.ScanPanel
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.scan.DocFilter.Mode
import app.printjet.scan.Fix
import app.printjet.scan.PageSize
import app.printjet.scan.PageText
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import java.nio.file.Files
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The screens of Scan document, used as with a finger. PRINTJET_SHOTS=<folder> keeps pictures of them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class DocScanScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val dir = Files.createTempDirectory("screens").toFile()
    private lateinit var doc: DocScanModel
    private var dark by mutableStateOf(false)
    private var letters by mutableFloatStateOf(1f)
    private var left = 0
    private var scans = 0
    private var shown: String? = null
    private val opened = ArrayList<Tool>()
    private val given = ArrayList<Uri>()

    @Before
    fun setUp() {
        app.getSharedPreferences("printjet-docscan", 0).edit().clear().commit()
        File(app.noBackupFilesDir, "scans").deleteRecursively()
        doc = DocScanModel(app)
        doc.reader = TextReader { b, _ -> PageText(b.width, b.height, emptyList()) }
    }

    private fun start(pages: Int) {
        val pictures = listOf(
            MadeUpPhotos.lit(MadeUpPhotos.page(colours = true), warm = true),
            MadeUpPhotos.withFingers(MadeUpPhotos.lit(MadeUpPhotos.page(pencil = true), shadow = true)),
            MadeUpPhotos.page()
        )
        if (pages > 0) doc.addPages(List(pages) { Uri.fromFile(MadeUpPhotos.jpeg(pictures[it % 3], File(dir, "$it.jpg"))) })
        rule.until { doc.busy.value == null && list.size == pages }
        val host = ToolHost(back = { left++ }, print = {}, open = { t, files -> given += files; opened += t }, show = { shown = it })
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, letters)) {
                PrintJetTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        AdaptiveBox(Modifier.fillMaxSize()) { ProvideWindowLayout(it) { DocScanScreen(doc, host, onScanMore = { scans++ }) } }
                    }
                }
            }
        }
        ready()
    }

    private val list get() = doc.pages.pages.value

    private fun spinning() = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isNotEmpty()

    /**
     * Under Compose's test clock what a flow or a background job hands over is written on that
     * thread, not on the main one as on a phone, and the screen can miss it: it is told again here.
     */
    private fun ready() {
        rule.until { Snapshot.sendApplyNotifications(); doc.busy.value == null && !spinning() }
        rule.waitForIdle()
    }

    private fun picture(name: String) {
        ready()
        rule.shot(name)
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun tool(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun anEmptyScanOffersTheCameraAndPhotos() {
        start(0)
        picture("d0-empty")
        tap("Scan pages")
        assertEquals(1, scans)
        assertNotNull(rule.onNodeWithText("Use photos").fetchSemanticsNode())
    }

    @Test
    fun filtersWithTheirSliderAndApplyToAll() {
        start(3)
        picture("d1-pages")
        tool("Colour")
        picture("d2-colour")
        rule.onNodeWithText("Clear").performScrollTo().performClick()
        rule.until { list[0].look.mode == Mode.CLEAR }
        rule.onNode(hasContentDescription("Strength")).performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
        rule.until { list[0].look.strength == 80 }
        rule.mainClock.advanceTimeBy(500)
        picture("d3-clear")
        rule.until { Snapshot.sendApplyNotifications(); rule.onAllNodes(hasText("Apply to all")).fetchSemanticsNodes().isNotEmpty() }
        tap("Apply to all")
        picture("d4-question")
        assertEquals(Mode.ORIGINAL, list[1].look.mode)
        tap("Apply")
        rule.until { list.all { it.look.mode == Mode.CLEAR && it.look.strength == 80 } }
        rule.onNodeWithContentDescription("Close Colour").performClick()
        assertNull(doc.panel)
        dark = true
        picture("d5-dark")
        letters = 2f
        picture("d6-large-letters")
        tool("Colour")
        picture("d7-large-letters-colour")
    }

    @Test
    fun turnSizeRetakeAndDelete() {
        start(2)
        tool("Turn")
        rule.until { list[0].rotation == 90 }
        picture("e1-turned")
        tool("Size")
        picture("e2-size")
        rule.onNodeWithText("Business card").performClick()
        rule.until { list[0].size == PageSize.CARD }
        picture("e3-card")
        tool("Retake")
        assertEquals(1, scans)
        tool("Delete")
        tap("Cancel")
        assertEquals(2, list.size)
        tool("Delete")
        rule.onAllNodes(hasText("Delete")).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        rule.until { list.size == 1 }
    }

    @Test
    fun cleanUpComparesAndReverts() {
        start(2)
        rule.onNodeWithContentDescription("Page 1").performTouchInput { swipeLeft() }
        rule.until { rule.onAllNodes(hasText("2 of 2")).fetchSemanticsNodes().isNotEmpty() }
        tool("Clean up")
        tap("All")
        rule.until { list[1].fixes.containsAll(setOf(Fix.FINGERS, Fix.LIGHT)) }
        rule.onNodeWithText("Fingers").performScrollTo().assertIsOn()
        picture("f1-clean")
        tool("Revert")
        rule.onNodeWithText("Revert the clean-up?").fetchSemanticsNode()
        picture("f2-revert")
        rule.onAllNodes(hasText("Revert")).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        rule.until { list.all { it.fixes.isEmpty() } }
    }

    @Test
    fun cropWithExpandAutoUndoAndPreview() {
        start(2)
        tool("Crop")
        rule.until { doc.crop != null }
        picture("g1-crop")
        rule.onNodeWithText("Undo").assertIsNotEnabled()
        rule.onNodeWithText("Expand").assertIsEnabled().performClick()
        rule.onNodeWithText("Expand").assertIsNotEnabled()
        rule.onNodeWithText("Undo").assertIsEnabled()
        rule.onNodeWithText("Apply to all").fetchSemanticsNode()
        val s = doc.crop!!
        rule.runOnIdle {
            s.drag(s.pages[0], s.pages[0].whole.let { it.copy(topLeft = androidx.compose.ui.geometry.Offset(90f, 120f)) })
            s.dragged(s.pages[0])
        }
        picture("g2-dragged")
        rule.onNodeWithContentDescription("Preview").performClick()
        picture("g3-preview")
        rule.onNodeWithContentDescription("Preview").performClick()
        rule.onNodeWithContentDescription("Next page").performClick()
        rule.until { s.at == 1 }
        dark = true
        letters = 2f
        picture("g4-second-dark-large")
        rule.onNodeWithContentDescription("Close crop").performClick()
        picture("g5-discard")
        tap("Cancel")
        assertNotNull(doc.crop)
        tap("Done")
        rule.until { list[0].corners != null }
        assertNull(list[1].corners)
    }

    @Test
    fun pagesAreMovedInTheOverview() {
        start(3)
        val ids = list.map { it.id }
        rule.onNodeWithContentDescription("All pages, and their order").performClick()
        picture("h1-order")
        rule.onNodeWithContentDescription("Page 1").performTouchInput {
            down(center)
            advanceEventTime(800)
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(width * 0.115f, 0f)); advanceEventTime(16) }
            up()
        }
        rule.until { list.map { it.id } == listOf(ids[1], ids[0], ids[2]) }
        rule.onNodeWithContentDescription("Page 3").performClick()
        rule.until { rule.onAllNodes(hasText("3 of 3")).fetchSemanticsNodes().isNotEmpty() }
        assertNull(doc.panel)
    }

    @Test
    fun savingInMyFilesClearsTheDeskAndOpensTheDocumentAgain() {
        start(2)
        picture("i1-before")
        tap("Save")
        picture("i2-save")
        rule.onNode(hasText("My files", substring = true)).performClick()
        rule.until(30) { shown != null && list.isEmpty() }
        val library = Library.of(app)
        val made = library.tree[shown!!]!!
        assertTrue(made.scanned)
        assertTrue(library.fileOf(made).length() > 1000)
        rule.runOnIdle { doc.open(listOf(library.uriOf(made)), null) }
        rule.until { doc.editing.value != null && list.size == 2 }
        tool("Turn")
        rule.until { doc.isChanged }
        rule.onNodeWithContentDescription("Back").performClick()
        picture("i3-leave")
        assertEquals(0, left)
        tap("Leave")
        rule.until { doc.editing.value == null }
        assertEquals(1, left)
        assertFalse(doc.isChanged)
    }

    /** From the middle of [from] by [x] and [y] of its own width and height, in [steps]. */
    private fun drag(from: String, x: Float, y: Float, steps: Int = 10, hold: Int = 0) {
        // Through the root: the pages change their numbers on the way.
        val area = rule.onNodeWithContentDescription(from).fetchSemanticsNode().boundsInRoot
        val root = rule.onRoot()
        root.performTouchInput { down(area.center) }
        rule.mainClock.advanceTimeBy(800)
        repeat(steps) { root.performTouchInput { moveBy(Offset(area.width * x / steps, area.height * y / steps)) }; rule.mainClock.advanceTimeBy(32) }
        rule.mainClock.advanceTimeBy(hold.toLong())
        root.performTouchInput { up() }
        rule.waitForIdle()
    }

    @Test
    fun everyDragInTheOverviewWorksLikeTheFirst() {
        start(6)
        val ids = list.map { it.id }.toMutableList()
        rule.onNodeWithContentDescription("All pages, and their order").performClick()
        ready()
        fun order() = list.map { it.id }
        drag("Page 1", 1.15f, 0f)
        ids.add(1, ids.removeAt(0))
        rule.until { order() == ids }
        ready()
        drag("Page 1", 1.15f, 0f)
        ids.add(1, ids.removeAt(0))
        rule.until { order() == ids }
        ready()
        drag("Page 3", 0f, -1.15f)
        rule.until { order() != ids }
        assertEquals("the third is first now", ids[2], order()[0])
        ids.add(0, ids.removeAt(2))
        assertEquals(ids, order())
    }

    @Test
    fun theOverviewScrollsWhileAPageIsHeldAtItsEdge() {
        start(14)
        val first = list[0].id
        rule.onNodeWithContentDescription("All pages, and their order").performClick()
        ready()
        assertTrue(rule.onAllNodes(hasContentDescription("Page 14")).fetchSemanticsNodes().isEmpty())
        drag("Page 1", 0f, 2.25f, hold = 6000)
        rule.until { list[0].id != first }
        assertTrue("${list.indexOfFirst { it.id == first }}", list.indexOfFirst { it.id == first } >= 11)
        picture("h2-scrolled")
    }

    @Test
    fun aPageIsEnlargedWithTwoFingersAndThenMovedNotTurned() {
        start(2)
        val page = rule.onNodeWithContentDescription("Page 1")
        page.performTouchInput { down(0, center - Offset(40f, 0f)); down(1, center + Offset(40f, 0f)) }
        for (i in 1..10) {
            page.performTouchInput { val d = Offset(40f + 12f * i, 0f); updatePointerTo(0, center - d); updatePointerTo(1, center + d); move() }
            rule.waitForIdle()
        }
        page.performTouchInput { up(0); up(1) }
        ready()
        picture("e2-enlarged")
        page.performTouchInput { swipeLeft(startX = centerX + 60f, endX = centerX - 60f) }
        ready()
        rule.onNodeWithText("1 of 2").fetchSemanticsNode()
    }

    @Test
    fun backAsksWhileTheDocumentIsBeingSaved() {
        val reading = java.util.concurrent.CountDownLatch(1)
        start(2)
        doc.reader = TextReader { b, _ -> reading.await(); PageText(b.width, b.height, emptyList()) }
        try {
            tap("Save")
            rule.onNode(hasText("My files", substring = true)).performClick()
            rule.until { doc.saving && doc.busy.value != null }
            assertTrue(doc.back())
            rule.until { Snapshot.sendApplyNotifications(); rule.onAllNodes(hasText("Stop saving?")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("All pages, and their order").assertIsNotEnabled()
            tap("Stop")
            rule.until { left == 1 }
            assertNull(shown)
            assertEquals(2, list.size)
        } finally {
            reading.countDown()
        }
    }

    @Test
    fun deletingTheLastPageShowsTheOneBefore() {
        start(2)
        rule.onNodeWithContentDescription("Page 1").performTouchInput { swipeLeft() }
        rule.until { rule.onAllNodes(hasText("2 of 2")).fetchSemanticsNodes().isNotEmpty() }
        tool("Delete")
        rule.onAllNodes(hasText("Delete")).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        rule.until { list.size == 1 }
        ready()
        rule.onNodeWithContentDescription("Page 1").fetchSemanticsNode()
        rule.onNodeWithText("1 page").fetchSemanticsNode()
    }

    @Test
    fun theOnlyPageOfADocumentTakesItAlong() {
        start(1)
        tap("Save")
        rule.onNode(hasText("My files", substring = true)).performClick()
        rule.until(30) { shown != null && list.isEmpty() }
        val library = Library.of(app)
        rule.runOnIdle { doc.open(listOf(library.uriOf(library.tree[shown!!]!!)), null) }
        rule.until { doc.editing.value != null && list.size == 1 }
        ready()
        tool("Delete")
        picture("k1-delete-document")
        rule.onAllNodes(hasText("Delete")).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        rule.until { left == 1 }
        assertNotNull(library.tree[shown!!]!!.binned)
    }

    @Test
    fun theOfferStaysWhileSwipingAndAFingerIsOffered() {
        start(3)
        tool("Turn")
        rule.until { list[0].rotation == 90 }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Page 1").performTouchInput { swipeLeft() }
        rule.until { rule.onAllNodes(hasText("2 of 3")).fetchSemanticsNodes().isNotEmpty() }
        tap("Apply to all")
        tap("Apply")
        rule.until { list.all { it.rotation == 90 } }
        val b = MadeUpPhotos.jpeg(MadeUpPhotos.withFingers(MadeUpPhotos.page()), File(dir, "new.jpg"))
        rule.runOnIdle { doc.addPages(listOf(Uri.fromFile(b)), findPaper = true) }
        rule.until { list.size == 4 && doc.busy.value == null }
        rule.runOnIdle { doc.dropCrop() }
        rule.until { doc.finger.value != null }
        picture("k2-finger")
        tap("Remove")
        rule.until { Fix.FINGERS in list[3].fixes }
        ready()
        assertTrue(rule.onAllNodes(hasText("finger at the edge", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aFullPhoneAndGetText() {
        start(1)
        rule.runOnIdle { doc.noRoom = true }
        picture("k3-full")
        tap("Cancel")
        rule.onNodeWithContentDescription("More").performClick()
        tap("Get text")
        rule.until(30) { opened.isNotEmpty() }
        assertEquals(listOf(Tool.TEXT), opened)
    }

    /** How blue the paper is at the page's left edge: little in yellow light. */
    private fun blue(): Int {
        ready()
        val area = rule.onNodeWithContentDescription("Page 1").fetchSemanticsNode().boundsInRoot
        val view = rule.activity.window.decorView
        val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnIdle { view.draw(android.graphics.Canvas(b)) }
        return android.graphics.Color.blue(b.getPixel((area.left + area.width * 0.1f).toInt(), area.center.y.toInt()))
    }

    @Test
    fun compareEndsWithItsPanel() {
        start(1)
        val asTaken = blue()
        doc.pages.change { it.copy(fixes = setOf(Fix.LIGHT)) }
        tool("Clean up")
        rule.until { Snapshot.sendApplyNotifications(); blue() > asTaken + 40 }
        val compare = rule.onNodeWithText("Hold to compare").performScrollTo()
        compare.performTouchInput { down(center) }
        rule.until { Snapshot.sendApplyNotifications(); blue() == asTaken }
        rule.runOnIdle { doc.panel = null }
        rule.until { Snapshot.sendApplyNotifications(); blue() > asTaken + 40 }
    }

    @Test
    fun theStrengthFitsAt200Percent() {
        start(1)
        doc.pages.change { it.copy(look = it.look.copy(strength = 100)) }
        letters = 2f
        tool("Colour")
        picture("k4-100-large")
        val number = rule.onNodeWithText("100").getUnclippedBoundsInRoot()
        assertTrue("one line: $number", (number.bottom - number.top).value < 50)
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun innerScreenTurned() = onAFold("932x704", beside = true)

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun innerScreen() = onAFold("704x932", beside = false)

    @Test
    @Config(qualifiers = "w411dp-h659dp-xhdpi")
    fun coverScreen() = onAFold("411x659", beside = false)

    /** The picture keeps more than half of the window's height, and of its width where the tools are beside it. */
    private fun onAFold(name: String, beside: Boolean) {
        start(3)
        fun box(description: String) = rule.onNodeWithContentDescription(description).getUnclippedBoundsInRoot()
        val root = rule.activity.window.decorView.let { it.height / it.resources.displayMetrics.density }
        val tools = rule.onNodeWithText("Colour").getUnclippedBoundsInRoot()
        val page = box("Page 1")
        assertTrue("$page", (page.bottom - page.top).value > root * 0.5f)
        assertEquals(beside, tools.left > page.right)
        picture("fold-$name-pages")
        tool("Colour")
        picture("fold-$name-colour")
        rule.runOnIdle { doc.panel = ScanPanel.CLEAN_UP }
        picture("fold-$name-clean-up")
        rule.runOnIdle { doc.panel = null }
        tool("Crop")
        rule.until { doc.crop != null }
        ready()
        val frame = box("Page 1 with the crop frame")
        assertTrue("$frame", (frame.bottom - frame.top).value > root * 0.5f)
        picture("fold-$name-crop")
        rule.runOnIdle { doc.dropCrop(); doc.panel = ScanPanel.ORDER }
        picture("fold-$name-order")
    }

    @Test
    fun shareGoesToTheShareTool() {
        start(1)
        rule.onNodeWithContentDescription("Share").performClick()
        rule.until(30) { opened.isNotEmpty() }
        assertEquals(listOf(Tool.SHARE), opened)
        rule.onNodeWithContentDescription("More").performClick()
        picture("i4-more")
    }

    /** Begun with the + there: nothing of it may lie open, in this tool or in those that get its pages. */
    @Test
    fun aScanForTheSafeIsPrivateInOtherToolsToo() {
        doc.into = Library.SAFE
        start(1)
        for ((item, tool) in listOf("Get text" to Tool.TEXT, "Make an ID card page" to Tool.ID_CARD)) {
            rule.onNodeWithContentDescription("More").performClick()
            tap(item)
            rule.until(30) { opened.lastOrNull() == tool }
            assertTrue(item, Library.of(app).isPrivate(given.takeLast(1)))
            ready()
        }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("These pages are private", substring = true).assertExists()
        picture("i5-private")
        tap("Leave")
        assertEquals(1, left)
    }
}
