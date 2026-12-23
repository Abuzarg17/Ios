package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.printjet.compress.CompressModel
import app.printjet.compress.Level
import app.printjet.compress.sizeText
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Compress tool with a document of My files, from the choice of a level to where the result goes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class CompressScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library.of(app) }
    private val shown = mutableListOf<String>()
    private var left = 0
    private lateinit var model: CompressModel

    @Before
    fun setUp() {
        PdfTools.init(app)
        // Not from a ViewModelProvider: it keeps the application of the first test, with its folders.
        model = CompressModel(app)
    }

    private fun show(dark: Boolean = false) = rule.setContent {
        PrintJetTheme(darkTheme = dark) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { CompressScreen(model, ToolHost({ left++ }, {}, show = { shown += it })) }
        }
    }

    private fun jpeg(w: Int = 1000, h: Int = 1400): ByteArray {
        val random = Random(3)
        val b = Bitmap.createBitmap(IntArray(w * h) { i -> (200 - i / w * 120 / h + random.nextInt(-9, 9)).let { Color.rgb(it, it, it - 20) } }, w, h, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    }

    private fun pdf(name: String, pages: Int, pictures: Boolean = true): File = File(app.cacheDir, "made/$name.pdf").apply { parentFile!!.mkdirs() }.also { f ->
        PDDocument().use { d ->
            repeat(pages) {
                val page = PDPage(PDRectangle.A4).also(d::addPage)
                if (pictures) PDPageContentStream(d, page).use { c -> c.drawImage(PDImageXObject.createFromByteArray(d, jpeg(), "p"), 40f, 60f, 500f, 700f) }
            }
            d.save(f)
        }
    }

    /** The file first: without one the screen asks for it at once. */
    private fun open(doc: Doc, dark: Boolean = false) {
        rule.runOnUiThread { model.open(listOf(library.uriOf(doc))) }
        rule.until { model.busy.value == null }
        show(dark)
        rule.until { rule.onAllNodesWithText("About ", substring = true).fetchSemanticsNodes().isNotEmpty() || rule.onAllNodesWithText("too big", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun compress() {
        rule.onNodeWithText("Compress").performClick()
        rule.until { model.work.value == null && (model.result.value != null || model.message.value != null) }
    }

    @Test
    fun aSmallerPdfIsMadeAndKeptBesideTheOldOne() {
        val folder = runBlocking { library.addFolder("Trips") }
        val doc = runBlocking { library.add(pdf("Report", 2), folder = folder.id) }
        open(doc)
        rule.onNodeWithText("Optimal").assertIsSelected()
        rule.shot("compress-levels")
        rule.onNodeWithContentDescription("Share").assertIsNotEnabled()
        compress()
        assertNull(model.message.value)
        val size = model.result.value!!.length()
        assertTrue("$size of ${doc.size}", size < doc.size / 2)
        // Its row and the bar both say what it really came to.
        assertEquals(2, rule.onAllNodesWithText(sizeText(size)).fetchSemanticsNodes().size)
        assertEquals(2, rule.onAllNodesWithText("−${((1 - size.toDouble() / doc.size) * 100).roundToInt()}%").fetchSemanticsNodes().size)
        rule.onNodeWithContentDescription("Share").assertIsEnabled()
        rule.onNodeWithText("Save").performClick()
        rule.shot("compress-save")
        rule.onNodeWithText("In My files, as a new file").performClick()
        rule.until { shown.isNotEmpty() }
        val new = library.tree[shown.single()]!!
        assertEquals(listOf("Report (1)", folder.id, 2, size), listOf(new.name, new.folder, new.pages, new.size))
        assertEquals("the old one is as it was", doc, library.tree[doc.id])

        // Another level: the result no longer fits.
        rule.onNodeWithText("High").performClick()
        assertNull(model.result.value)
        compress()
        assertTrue(model.result.value!!.length() < size)
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Replace “Report”").performClick()
        rule.until { shown.size == 2 }
        val replaced = library.tree[doc.id]!!
        assertEquals(listOf("Report", folder.id, 2), listOf(replaced.name, replaced.folder, replaced.pages))
        assertTrue(replaced.size < size)
        assertEquals(3, library.docs.value.size)
    }

    @Test
    fun aScanStaysOneWithSmallerPages() {
        val side = File(app.cacheDir, "made/side").apply { File(this, Library.SCAN).mkdirs() }
        File(side, "${Library.SCAN}/p1.jpg").writeBytes(jpeg())
        val doc = runBlocking { library.add(pdf("Scan", 1), side = side) }
        val was = File(library.side(doc), "${Library.SCAN}/p1.jpg").length()
        open(doc, dark = true)
        rule.shot("compress-scan-dark")
        compress()
        rule.shot("compress-done-dark")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Replace “Scan”").performClick()
        rule.until { shown.isNotEmpty() }
        val now = library.tree[doc.id]!!
        assertTrue(now.scanned && now.size < doc.size)
        assertTrue(File(library.side(now), "${Library.SCAN}/p1.jpg").length() < was)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi", fontScale = 2f)
    fun largeTextFits() {
        val doc = runBlocking { library.add(pdf("Report about the summer", 1)) }
        open(doc)
        rule.shot("compress-large-text")
        compress()
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.shot("compress-large-text-done")
    }

    private fun unfolded(picture: String) {
        val doc = runBlocking { library.add(pdf("Report", 1)) }
        open(doc)
        compress()
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.shot(picture)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w704dp-h932dp-mdpi")
    fun fitsUnfolded() = unfolded("compress-unfolded")

    @Test
    @Config(sdk = [34], qualifiers = "w932dp-h704dp-mdpi")
    fun fitsUnfoldedAndTurned() = unfolded("compress-unfoldedandturned")

    @Test
    fun aPdfWithNothingToGainSaysSoAndStays() {
        val once = pdf("Words", 1, pictures = false)
        val doc = runBlocking { library.add(once) }
        open(doc)
        compress()
        rule.shot("compress-nothing-gained")
        assertEquals("With this level the PDF doesn't get any smaller.", model.message.value)
        assertNull(model.result.value)
        assertEquals(listOf(doc), library.docs.value)
        // Nothing is promised for this level any more, in its row and in the bar; the other two still say what they might do.
        assertEquals(2, rule.onAllNodesWithText("No smaller").fetchSemanticsNodes().size)
        assertEquals(2, rule.onAllNodesWithText("%", substring = true).fetchSemanticsNodes().size)
        // Only the strongest level can say that of the PDF itself.
        rule.onNodeWithText("High").performClick()
        compress()
        assertEquals("This PDF is already as small as it gets.", model.message.value)
    }

    @Test
    fun aFileOverTheLimitCannotBeCompressed() {
        // Zeros at the end don't harm a PDF.
        val doc = runBlocking { library.add(pdf("Huge", 1, pictures = false).also { f -> RandomAccessFile(f, "rw").use { it.setLength(209_715_201) } }) }
        rule.runOnIdle { model.open(listOf(library.uriOf(doc))) }
        show()
        rule.until(60) { model.busy.value == null }
        rule.until { rule.onAllNodesWithText("too big", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.shot("compress-too-big")
        rule.onNodeWithText("Compress").assertIsNotEnabled()
    }

    @Test
    fun cancellingKeepsTheFileAndTheLevel() {
        val doc = runBlocking { library.add(pdf("Report", 6)) }
        open(doc)
        rule.onNodeWithText("Light").performClick()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { model.compress() }
        rule.mainClock.advanceTimeBy(500)
        if (model.work.value != null) rule.shot("compress-working")
        rule.runOnUiThread { model.cancel() }
        rule.mainClock.autoAdvance = true
        rule.until { model.work.value == null }
        assertNull(model.message.value)
        assertEquals(Level.LIGHT, model.level.value)
        if (model.result.value == null) rule.until { File(app.cacheDir, "compressed").list().isNullOrEmpty() }
        assertEquals(listOf(doc), library.docs.value)
    }

    @Test
    fun aFileFromElsewhereOnlyBecomesANewOne() {
        rule.runOnUiThread { model.open(listOf(android.net.Uri.fromFile(pdf("Mail", 1)))) }
        rule.until { model.busy.value == null }
        show()
        rule.until { rule.onAllNodesWithText("About ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compress()
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Replace", substring = true).assertDoesNotExist()
        rule.onNodeWithText("In My files").performClick()
        rule.until { shown.isNotEmpty() }
        assertEquals("Mail", library.tree[shown.single()]!!.name)
        rule.runOnIdle { model.close() }
        rule.until { !File(app.cacheDir, "compress").exists() }
        assertNull(model.result.value)
    }

    @Test
    fun whatIsKeptBesideAPdfStaysAndACopyIsAsPrivateAndSigned() {
        val side = File(app.cacheDir, "made/side").apply { mkdirs() }
        File(side, "receipt.json").writeText("corrected by hand")
        // What Edit PDF keeps: its objects, and the PDF without them.
        File(side, "markup").mkdirs()
        File(side, "markup/markup.json").writeText("[]")
        val base = pdf("Base", 1).copyTo(File(side, "markup/base.pdf"))
        val doc = runBlocking { library.add(pdf("Receipt", 1), side = side) { it.copy(signed = true, lock = ItemLock("1", false)) } }
        open(doc)
        compress()
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("In My files, as a new file").performClick()
        rule.until { shown.isNotEmpty() }
        val new = library.tree[shown.single()]!!
        assertEquals(listOf(true, "1", false), listOf(new.signed, new.lock?.pin, new.scanned))
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Replace “Receipt”").performClick()
        rule.until { shown.size == 2 }
        for (d in listOf(new, library.tree[doc.id]!!)) {
            assertEquals("corrected by hand", File(library.side(d), "receipt.json").readText())
            assertTrue(File(library.side(d), "markup/markup.json").exists())
            assertTrue(File(library.side(d), "markup/base.pdf").length() < base.length() / 2)
            PDDocument.load(File(library.side(d), "markup/base.pdf")).use { assertEquals(1, it.numberOfPages) }
        }
    }

    @Test
    fun aScanKeepsItsPagesWhenTheToolIsLeftWhileItIsSaved() {
        val side = File(app.cacheDir, "made/side").apply { File(this, Library.SCAN).mkdirs() }
        repeat(8) { File(side, "${Library.SCAN}/p$it.jpg").writeBytes(jpeg()) }
        val doc = runBlocking { library.add(pdf("Scan", 1), side = side) }
        open(doc)
        compress()
        rule.runOnUiThread {
            // As rememberOutput does it: the PDF, then what goes beside it, and the tool is closed in between.
            var saving = true
            model.saving = { saving }
            val pdf = runBlocking { model.shared().single() }
            model.close()
            val beside = model.side
            Thread.sleep(300)
            runBlocking { library.replace(doc.id, pdf, beside) }
            saving = false
        }
        assertTrue(library.tree[doc.id]!!.scanned)
        assertEquals(8, File(library.side(doc), Library.SCAN).list()!!.size)
        rule.until { File(app.cacheDir, "compressed").list().isNullOrEmpty() }
    }

    @Test
    fun leavingAsksUntilTheResultIsSaved() {
        val doc = runBlocking { library.add(pdf("Report", 1)) }
        open(doc)
        compress()
        rule.waitForIdle()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Leave without saving?").assertExists()
        rule.shot("compress-leave")
        rule.onNodeWithText("Stay").performClick()
        assertEquals(0, left)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Leave").performClick()
        assertEquals(1, left)
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("In My files, as a new file").performClick()
        rule.until { shown.isNotEmpty() && !model.saving() }
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals("saved: nothing to ask", 2, left)
    }
}
