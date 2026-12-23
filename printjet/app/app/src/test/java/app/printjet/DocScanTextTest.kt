package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.scan.PageText
import app.printjet.scan.ScanImaging
import app.printjet.scan.TextLine
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The scanned document's text: in the saved PDF, copied, and what happens when it can't be read. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DocScanTextTest {

    private lateinit var doc: DocScanModel
    private val scripts = ArrayList<OcrScript>()

    @Before
    fun twoPages() {
        doc = DocScanModel(ApplicationProvider.getApplicationContext<Application>())
        doc.pages.clear()
        repeat(2) { n ->
            val file = doc.pages.newFile()
            val bmp = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            ScanImaging.addPicture(doc.pages, file, 0)
            if (n == 0) Thread.sleep(2)
        }
        // The first page lies on its side.
        doc.pages.rotate(doc.pages.pages.value.first().id, 90)
    }

    /** Runs [block] off this thread while keeping the main looper moving. */
    private fun <T> await(block: suspend () -> T): T = runBlocking {
        val job = async(Dispatchers.Default) { block() }
        while (!job.isCompleted) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        job.await()
    }

    private fun reads(vararg words: String): MutableList<Pair<Int, Int>> {
        val seen = ArrayList<Pair<Int, Int>>()
        doc.reader = TextReader { picture, script ->
            scripts += script
            val word = words[seen.size % words.size]
            seen += picture.width to picture.height
            val lines = if (word.isEmpty()) emptyList() else listOf(TextLine(word, 10f, 10f, 90f, 30f))
            PageText(picture.width, picture.height, lines)
        }
        return seen
    }

    private fun hex(s: String) = s.map { "%04X".format(it.code) }.joinToString("")

    @Test
    fun aSearchablePdfHasEveryPagesTextReadUpright() {
        val seen = reads("first", "second")
        val pdf = await { doc.buildPdf(searchable = true) }.readText(Charsets.ISO_8859_1)
        assertTrue(pdf.contains("<${hex("first")}> Tj"))
        assertTrue(pdf.contains("<${hex("second")}> Tj"))
        assertEquals(listOf(100 to 200, 200 to 100), seen)
        assertNull(doc.message.value)
        assertNull(doc.busy.value)
    }

    @Test
    fun thePdfForPrintingIsNotRead() {
        val seen = reads("first")
        val pdf = await { doc.buildPdf() }.readText(Charsets.ISO_8859_1)
        assertTrue(!pdf.contains("/Font"))
        assertTrue(seen.isEmpty())
    }

    @Test
    fun aReaderThatFailsStillGivesThePdfAndSaysSo() {
        doc.reader = TextReader { _, _ -> error("model not downloaded") }
        val pdf = await { doc.buildPdf(searchable = true) }
        assertTrue(pdf.readText(Charsets.ISO_8859_1).contains("/Count 2"))
        assertNotNull(doc.message.value)
        assertNull(doc.busy.value)
    }

    /** The languages chosen in Get text hold here, too. */
    @Test
    fun theChosenScriptIsRead() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        reads("namaste", "duniya")
        OcrScript.choose(app, OcrScript.DEVANAGARI)
        try {
            await { doc.buildPdf(searchable = true) }
            assertEquals(listOf(OcrScript.DEVANAGARI, OcrScript.DEVANAGARI), scripts)
        } finally {
            OcrScript.choose(app, OcrScript.LATIN)
        }
    }
}
