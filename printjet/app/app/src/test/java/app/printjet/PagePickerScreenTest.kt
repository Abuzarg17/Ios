package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.PagePickerSheet
import app.printjet.ui.PagesCard
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.PrintScreen
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The page picker on the print screen: the strip under the preview, the See all grid and the
 * Pages sheet tick the same pages, and exactly those are counted and sent to print.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class PagePickerScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** [n] small portrait photos, each a different colour. */
    private fun photos(n: Int, tag: String = "p"): List<Uri> = (0 until n).map { i ->
        val bmp = Bitmap.createBitmap(90, 160, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 47f % 360, 0.5f, 0.9f)))
            drawCircle(45f, 60f, 20f, Paint().apply { color = android.graphics.Color.WHITE })
        }
        val f = File(app.cacheDir, "$tag-$i.png")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Uri.fromFile(f)
    }

    /** A model with a printer chosen (so the button says Print) and [pages] photos open. */
    private fun open(pages: Int, settings: PrintSettings = PrintSettings()): Pair<AppModel, PrintDocument> {
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        PrintJobs.reset()
        val model = AppModel(app)
        model.setDemo(true)
        model.choose(DemoPrinters.list[1])
        model.update(settings)
        model.open(photos(pages))
        waitFor { model.document.value is DocState.Ready }
        return model to (model.document.value as DocState.Ready).doc
    }

    private fun printScreen(model: AppModel, onPrint: (List<Int>) -> Unit = {}) {
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    val state by model.document.collectAsState()
                    state?.let { PrintScreen(model, it, onBack = {}, onPrinters = {}, onPrint = onPrint) }
                }
            }
        }
        settle()
    }

    private fun tap(description: String) {
        rule.onNodeWithContentDescription(description).performScrollTo().performClick()
        settle()
    }

    @Test
    fun aTapSkipsAPageEverywhere() {
        val (model, _) = open(6)
        var printed: List<Int>? = null
        printScreen(model) { printed = it }
        rule.onNodeWithText("Photos  6 of 6 will print").assertExists()
        rule.onNodeWithText("6 sheets of paper").assertExists()

        tap("Photo 2, will print")
        rule.onNodeWithContentDescription("Photo 2, skipped").assertExists()
        rule.onNodeWithText("Photos  5 of 6 will print").assertExists()
        assertEquals(PageChoice(PageSet.SELECTED, selected = setOf(0, 2, 3, 4, 5)), model.pageChoice)
        // The Pages row, the sheet count and what Print sends follow.
        rule.onNodeWithText("5 of 6 chosen").assertExists()
        rule.onNodeWithText("5 sheets of paper").assertExists()
        rule.onNodeWithText("Print").performClick()
        assertEquals(listOf(0, 2, 3, 4, 5), printed)

        tap("Photo 2, skipped")
        rule.onNodeWithText("6 sheets of paper").assertExists()
        assertEquals(setOf(0, 1, 2, 3, 4, 5), PagePicker.ticked(6, model.pageChoice))
    }

    @Test
    fun theFirstTapStartsFromOddPages() {
        val (model, doc) = open(6)
        model.choosePages(doc) { it.copy(set = PageSet.ODD) }
        printScreen(model)
        rule.onNodeWithText("Photos  3 of 6 will print").assertExists()
        rule.onNodeWithContentDescription("Photo 1, will print").assertExists()
        rule.onNodeWithContentDescription("Photo 2, skipped").assertExists()
        rule.onNodeWithContentDescription("Photo 3, will print").assertExists()

        tap("Photo 3, will print")
        assertEquals(PageChoice(PageSet.SELECTED, selected = setOf(0, 4)), model.pageChoice)
        rule.onNodeWithText("Photos  2 of 6 will print").assertExists()
        rule.onNodeWithText("2 sheets of paper").assertExists()
    }

    @Test
    fun noneLeavesNothingToPrintAndSaysWhy() {
        val (model, _) = open(4)
        var printed: List<Int>? = null
        printScreen(model) { printed = it }
        rule.onNodeWithText("None").performScrollTo().performClick()
        settle()
        rule.onNodeWithText("Photos  0 of 4 will print").assertExists()
        // In the preview and in the footer, by the disabled button.
        rule.onAllNodesWithText("Nothing to print").assertCountEquals(2)
        rule.onAllNodesWithText("Tick at least one photo").assertCountEquals(2)
        rule.onNodeWithText("Print").assertIsNotEnabled().performClick()
        assertEquals(null, printed)

        rule.onNodeWithText("All").performScrollTo().performClick()
        settle()
        rule.onNodeWithText("4 sheets of paper").assertExists()
        rule.onNodeWithText("Print").assertIsEnabled().performClick()
        assertEquals(listOf(0, 1, 2, 3), printed)
    }

    @Test
    fun aOnePageDocumentHasNoStrip() {
        val (model, _) = open(1)
        printScreen(model)
        rule.onNodeWithText("1 sheet of paper").assertExists()
        rule.onNodeWithText("See all photos larger").assertDoesNotExist()
        rule.onNodeWithContentDescription("Photo 1, will print").assertDoesNotExist()
    }

    /** The plan sent and the sheets counted carry exactly the ticked pages, however they are laid out. */
    @Test
    fun theTickedPagesAreWhatPrints() {
        val (model, doc) = open(7)
        var printed: List<Int>? = null
        printScreen(model) { printed = it }
        tap("Photo 2, will print")
        tap("Photo 4, will print")
        val ticked = listOf(0, 2, 4, 5, 6)
        for (settings in listOf(
            PrintSettings(),
            PrintSettings(layout = Layout.UP4, borderLines = true),
            PrintSettings(layout = Layout.BOOKLET),
            PrintSettings(sides = TwoSided.MANUAL),
            PrintSettings(copies = 3, collate = false),
            PrintSettings(layout = Layout.UP2, sides = TwoSided.MANUAL, copies = 2)
        )) {
            model.update(settings)
            settle()
            printed = null
            rule.onNodeWithText("Print").performClick()
            assertEquals("$settings", ticked, printed)
            val plan = PrintRunner.plan(doc, printed!!, settings, null, duplex = false, format = null)
            val each = settings.copies / plan.printerCopies
            val placed = plan.passes.flatten().flatMap { face -> face.placements.map { it.item } }
            assertEquals("$settings", ticked.flatMap { p -> List(each) { p } }, placed.sorted())
            rule.onNodeWithText("${plan.sheets} ${if (plan.sheets == 1) "sheet" else "sheets"} of paper").assertExists()
        }
        // Reverse order prints the same pages last first.
        model.update(PrintSettings())
        model.choosePages(doc) { it.copy(reverse = true) }
        settle()
        rule.onNodeWithText("Print").performClick()
        assertEquals(ticked.reversed(), printed)
    }

    @Test
    fun theGridAndThePagesSheetTickTheSamePages() {
        val (model, _) = open(6)
        printScreen(model)
        rule.onNodeWithText("See all photos larger").performScrollTo().performClick()
        settle()
        rule.onNodeWithText("Choose photos").assertExists()
        rule.onNodeWithText("6 of 6 photos will print").assertExists()
        rule.onNodeWithText("Odd").performClick()
        settle()
        assertEquals(PageSet.ODD, model.pageChoice.set)
        // The grid and the strip behind it agree.
        rule.onAllNodesWithContentDescription("Photo 2, skipped").assertCountEquals(2)
        rule.onAllNodesWithContentDescription("Photo 1, will print").assertCountEquals(2)
        rule.onNodeWithText("Picked").performClick()
        settle()
        assertEquals(PageChoice(PageSet.SELECTED, selected = setOf(0, 2, 4)), model.pageChoice)
        rule.onNodeWithText("Done").performClick()
        settle()
        rule.onNodeWithText("Choose photos").assertDoesNotExist()

        // The Pages sheet shows the same choice and ticks.
        rule.onNodeWithText("Pages").performScrollTo().performClick()
        settle()
        rule.onAllNodesWithContentDescription("Photo 3, will print").assertCountEquals(2)
        rule.onAllNodesWithContentDescription("Photo 4, skipped").assertCountEquals(2)
        rule.onNodeWithText("3 of 6 will print").assertExists()
        rule.onNodeWithText("Even pages").performClick()
        settle()
        assertEquals(PageSet.EVEN, model.pageChoice.set)
        rule.onNodeWithText("Choose pages").performClick()
        settle()
        assertEquals("the pages picked before come back", PageChoice(PageSet.SELECTED, selected = setOf(0, 2, 4)), model.pageChoice)
    }

    @Test
    fun aTapInTheGridTicksThePage() {
        val (model, doc) = open(6)
        rule.setContent {
            PrintJetTheme(darkTheme = true) {
                PagePickerSheet(
                    doc, doc.pageSizes(), model.pageChoice, model.thumbnails,
                    onToggle = { i -> model.choosePages(doc) { PagePicker.toggle(it, 6, i) } },
                    onSet = { set -> model.choosePages(doc) { PagePicker.show(it, 6, set) } },
                    onDismiss = {}
                )
            }
        }
        settle()
        rule.onNodeWithContentDescription("Photo 5, will print").performClick()
        settle()
        assertEquals(PageChoice(PageSet.SELECTED, selected = setOf(0, 1, 2, 3, 5)), model.pageChoice)
        rule.onNodeWithContentDescription("Photo 5, skipped").assertExists()
        rule.onNodeWithText("Even").performClick()
        settle()
        assertEquals(setOf(1, 3, 5), PagePicker.ticked(6, model.pageChoice))
        rule.onNodeWithContentDescription("Photo 1, skipped").assertExists()
    }

    @Test
    fun turningThePhoneKeepsTheChoiceAndTheGrid() {
        val (model, _) = open(5)
        val restore = StateRestorationTester(rule)
        restore.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize()) {
                    val state by model.document.collectAsState()
                    state?.let { PrintScreen(model, it, onBack = {}, onPrinters = {}) }
                }
            }
        }
        settle()
        tap("Photo 3, will print")
        rule.onNodeWithText("See all photos larger").performScrollTo().performClick()
        settle()
        restore.emulateSavedInstanceStateRestore()
        settle()
        rule.onNodeWithText("Choose photos").assertExists()
        rule.onAllNodesWithContentDescription("Photo 3, skipped").assertCountEquals(2)
        assertEquals(PageChoice(PageSet.SELECTED, selected = setOf(0, 1, 3, 4)), model.pageChoice)
    }

    /** Hundreds of pages: only those on screen are drawn, and never on the main thread. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pagePicturesAreDrawnOffTheMainThreadAndOnlyWhenShown() {
        val doc = PrintDocument.open(app, photos(300, tag = "many"), "image/png")
        val sizes = doc.pageSizes()
        val drawn = Collections.synchronizedList(mutableListOf<Pair<Int, Boolean>>())
        val thumbs = PageThumbnails(Dispatchers.IO.limitedParallelism(1)) { _, page, edge ->
            drawn += page to Looper.getMainLooper().isCurrentThread
            Bitmap.createBitmap(edge * 9 / 16, edge, Bitmap.Config.ARGB_8888)
        }
        thumbs.show(doc)
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                PagesCard(doc, sizes, (0 until 300).toSet(), thumbs, onToggle = {}, onAll = {}, onNone = {}, onSeeAll = {})
            }
        }
        settle()
        waitFor { drawn.size >= 4 }
        assertTrue("drew ${drawn.size}", drawn.size in 4..20)
        assertTrue("nothing drawn on the main thread", drawn.none { it.second })

        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(299)
        settle()
        waitFor { drawn.any { it.first == 299 } }
        assertTrue(drawn.any { it.first == 299 })
        assertTrue("drew ${drawn.size} of 300", drawn.size < 40)
        assertTrue(drawn.none { it.second })
        doc.close()
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(30)
        }
    }

    private fun settle(rounds: Int = 2) {
        repeat(rounds) {
            rule.mainClock.advanceTimeBy(700)
            rule.waitForIdle()
            Thread.sleep(150)
            ShadowLooper.idleMainLooper()
        }
        rule.waitForIdle()
    }
}
