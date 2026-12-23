package app.printjet.ui

import android.app.Application
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The words of a page are where they are seen, and marking goes from word to word. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DocWordsTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun pdfBox() = PdfTools.init(app)

    private fun pdf(vararg lines: String, crop: PDRectangle? = null, turn: Int = 0, protect: Boolean = false): File {
        val f = File(app.cacheDir, "words.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(400f, 600f)).also(doc::addPage)
            PDPageContentStream(doc, page).use { c ->
                lines.forEachIndexed { i, l ->
                    c.beginText()
                    c.setFont(PDType1Font.HELVETICA, 20f)
                    c.newLineAtOffset(100f, 400f - i * 40)
                    c.showText(l)
                    c.endText()
                }
            }
            crop?.let { page.cropBox = it }
            page.rotation = turn
            if (protect) doc.protect(StandardProtectionPolicy("owner", "", AccessPermission().apply { setCanExtractContent(false) }))
            doc.save(f)
        }
        return f
    }

    /** Where there is ink on the page as it is shown. */
    private fun ink(pdf: File): Rect = PdfPictures.open(pdf).use { pages ->
        val b = pages.draw(0, 1f)
        val dark = (0 until b.height).flatMap { y -> (0 until b.width).filter { x -> Color.alpha(b.getPixel(x, y)) > 0 && Color.green(b.getPixel(x, y)) < 128 }.map { x -> Offset(x.toFloat(), y.toFloat()) } }
        Rect(dark.minOf { it.x }, dark.minOf { it.y }, dark.maxOf { it.x } + 1, dark.maxOf { it.y } + 1)
    }

    @Test
    fun aWordIsWhereItIsSeenAlsoOnTurnedAndCutPages() {
        for (turn in listOf(0, 90, 180, 270)) for (crop in listOf(null, PDRectangle(50f, 70f, 300f, 450f))) {
            val f = pdf("Hamburg", crop = crop, turn = turn)
            val word = DocWords.own(app, f, 0).single()
            assertEquals("Hamburg", word.text)
            val seen = ink(f)
            for ((name, a, b) in listOf(Triple("left", word.box.left, seen.left), Triple("top", word.box.top, seen.top), Triple("right", word.box.right, seen.right), Triple("bottom", word.box.bottom, seen.bottom)))
                assertTrue("$name of ${word.box} beside $seen, turned $turn, cut $crop", abs(a - b) < 6)
        }
    }

    @Test
    fun linesAndWordsComeInReadingOrder() {
        val words = DocWords.own(app, pdf("Dear Mrs Example,", "the parcel has arrived."), 0)
        assertEquals("Dear Mrs Example, the parcel has arrived.", words.joinToString(" ") { it.text })
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 1), words.map { it.line })
        assertTrue(words.zipWithNext().filter { (a, b) -> a.line == b.line }.all { (a, b) -> a.box.right < b.box.left })
    }

    @Test
    fun theOwnersBanOnCopyingIsKept() {
        val e = assertThrows(IllegalStateException::class.java) { DocWords.own(app, pdf("Secret", protect = true), 0) }
        assertEquals(DocWords.NO_COPY, e.message)
    }

    @Test
    fun readLinesAreCutIntoWordsByTheirLetters() {
        val words = DocWords.split(PageText(1000, 1000, listOf(TextLine("ab  cde", 100f, 10f, 170f, 30f))), 0.5f)
        assertEquals(listOf(PageWord("ab", Rect(50f, 5f, 60f, 15f), 0), PageWord("cde", Rect(70f, 5f, 85f, 15f), 0)), words)
    }

    @Test
    fun theEndsMoveFromWordToWordButNotPastEachOther() {
        val words = List(5) { PageWord("w$it", Rect(it * 20f, 0f, it * 20f + 15, 10f), 0) }
        assertNull("too far away", PageMarks.at(0, words, Offset(50f, 40f), 5f))
        val one = PageMarks.at(0, words, Offset(47f, 12f), 5f)!!
        assertEquals("w2", one.text)
        val three = one.end(Offset(300f, 5f)).start(Offset(21f, 5f))
        assertEquals("w1 w2 w3 w4", three.text)
        assertEquals("w4", three.start(Offset(500f, 0f)).text)
        assertEquals("w1", three.end(Offset(-5f, 0f)).text)
        assertEquals("w0 w1 w2 w3", three.startBy(-1).endBy(-1).text)
        assertEquals(5, one.all().marked.size)
    }
}
