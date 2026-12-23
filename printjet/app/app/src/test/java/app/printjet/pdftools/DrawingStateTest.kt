package app.printjet.pdftools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.printjet.markup.Art
import app.printjet.markup.Item
import app.printjet.markup.Marks
import app.printjet.markup.MarkupWriter
import app.printjet.markup.Shape
import app.printjet.markup.ShapeKind
import app.printjet.pages.Background
import app.printjet.pages.EditPage
import app.printjet.pages.Footer
import app.printjet.pages.Numbering
import app.printjet.pages.PageFile
import app.printjet.pages.PagesEdit
import app.printjet.sign.SignatureStore
import app.printjet.text.Box
import app.printjet.text.SearchText
import app.printjet.text.TextPage
import app.printjet.text.TextPiece
import app.printjet.text.TextSource
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Pages that open more drawing states than they close, or close more: what is added lands where it does on any other page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DrawingStateTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() = PdfTools.init(app)

    private fun count(content: String) = DrawingState.count(content.toByteArray(Charsets.ISO_8859_1)).let { it.open to it.idle }

    @Test
    fun onlyRealOnesCount() {
        val none = emptyList<Int>()
        assertEquals(0 to none, count(""))
        assertEquals(0 to none, count("q 1 0 0 1 5 5 cm Q\nq\nQ"))
        assertEquals(2 to none, count("0.24 0 0 0.24 0 0 cm\nq q[1 2]0 d Q q"))
        assertEquals(0 to listOf(0, 6), count("Q q Q Q"))
        assertEquals(1 to listOf(0), count("Q q"))
        assertEquals("in a text, a name, a comment", 0 to none, count("BT (q q \\) Q (Q) q) Tj /q gs <71> Tj /P <</q (Q)>> BDC EMC ET % q Q\n%Q"))
        assertEquals("in a picture's data", 1 to none, count("q BI /W 2 /H 2 ID \u00FF q Q EI\u0001 Q q EI q Q"))
    }

    private val look = "0.8 g 200 400 900 1200 re f"

    /** The same page three times: even, with a q left open, and with a Q too many before some of its drawing. */
    private fun pages(): List<File> = listOf(
        "q 0.24 0 0 0.24 0 0 cm $look $look Q", "0.24 0 0 0.24 0 0 cm q $look $look", "0.24 0 0 0.24 0 0 cm q $look Q Q $look"
    ).mapIndexed { i, content ->
        File(tmp.root, "$i.pdf").also { f ->
            PDDocument().use { d ->
                val page = PDPage(PDRectangle.A4).also(d::addPage)
                page.cosObject.setItem(COSName.CONTENTS, d.document.createCOSStream().also { s -> s.createOutputStream().use { it.write(content.toByteArray()) } })
                d.save(f)
            }
        }
    }

    private fun picture(f: File): Bitmap = PDDocument.load(f).use { PDFRenderer(it).renderImage(0) }

    private fun places(f: File): List<String> = PDDocument.load(f).use { d ->
        val out = ArrayList<String>()
        object : PDFTextStripper() {
            override fun processTextPosition(p: TextPosition) { out += "${p.unicode} ${p.xDirAdj.toInt()} ${p.yDirAdj.toInt()} ${(p.xScale * 10).toInt()}" }
        }.getText(d)
        out
    }

    private fun sameOnAll(what: String, work: (from: File, out: File) -> Unit) {
        val from = pages()
        val out = from.mapIndexed { i, f -> File(tmp.root, "$what-$i.pdf").also { work(f, it) } }
        val even = picture(out[0])
        val marks = places(out[0])
        assertTrue("$what shows", !even.sameAs(picture(from[0])) || marks.isNotEmpty())
        for ((i, name) in listOf(1 to "a q left open", 2 to "a Q too many")) {
            assertTrue("$what, $name", even.sameAs(picture(out[i])))
            assertEquals("$what, $name", marks, places(out[i]))
        }
    }

    private fun edit(f: File) = PageFile.read(f).let { found -> PagesEdit(f, found.parts.mapIndexed { i, p -> EditPage(i.toLong(), p, back = found.backs[i]) }, found.numbering, found.footer) }

    @Test
    fun numbersFooterAndPaperLandInTheirPlace() {
        assertTrue("the pages look the same", pages().map(::picture).let { (a, b, c) -> a.sameAs(b) && a.sameAs(c) })
        sameOnAll("numbers and footer") { from, out -> PageFile.write(app, edit(from).copy(numbering = Numbering(), footer = Footer("Draft of the minutes")), out) }
        sameOnAll("coloured paper") { from, out -> edit(from).let { e -> PageFile.write(app, e.copy(pages = e.pages.map { it.copy(back = Background.Plain(0xFF5E9D33.toInt())) }), out) } }
        // Opened again they come off, and nothing else changes.
        sameOnAll("once more") { from, out ->
            val once = File(tmp.root, "once.pdf")
            PageFile.write(app, edit(from).copy(numbering = Numbering()), once)
            PageFile.write(app, edit(once).copy(footer = Footer("Draft")), out)
        }
    }

    @Test
    fun soDoWatermarksSignaturesMarksAndUnseenText() {
        sameOnAll("a watermark") { from, out -> PdfStamp.watermark(app, from, out, Watermark("Draft", color = Color.RED, opacity = 1f)) }
        val signature = SignatureStore(app).save(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }, Color.RED)
        sameOnAll("a signature") { from, out -> PdfStamp.sign(from, out, listOf(Stamp(1, signature, 0, 0.7f, 0.2f))) }
        sameOnAll("a mark") { from, out -> MarkupWriter(app, Art(app)).write(from, Marks(listOf(Item(1, 0, 300f, 100f, 80f, 40f, Shape(ShapeKind.RECTANGLE, Color.RED, null)))), out, tmp.newFolder()) }
        sameOnAll("unseen text") { from, out -> SearchText.write(from, out, mapOf(0 to TextPage(listOf(TextPiece(0, Box(.1f, .1f, .6f, .14f), "Bread 3.20")), TextSource.PHONE))) }
    }
}
