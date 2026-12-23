package app.printjet.pdftools

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.pages.Background
import app.printjet.pages.EditPage
import app.printjet.pages.Footer
import app.printjet.pages.NumberFormat
import app.printjet.pages.Numbering
import app.printjet.pages.PageFile
import app.printjet.pages.PagesEdit
import app.printjet.pages.Side
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Merging and splitting PDFs with PrintJet's own numbers, footer, backgrounds or watermark on their pages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class MergeSplitTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val numbers = Numbering(NumberFormat.OF, side = Side.RIGHT)
    private val footer = Footer("Made up")
    private val green = Background.Plain(0xFF5E9D33.toInt())

    @Before
    fun setUp() = PdfTools.init(app)

    /** A page for each word, a bookmark with the file's name, and what the Pages tool puts on pages. */
    private fun pdf(name: String, vararg words: String, numbering: Numbering? = null, footer: Footer? = null, back: Background? = null): File {
        val bare = File(tmp.newFolder(), "bare.pdf")
        PDDocument().use { d ->
            for (word in words) {
                val page = PDPage(PDRectangle(600f, 800f))
                d.addPage(page)
                PDPageContentStream(d, page).use { c -> c.beginText(); c.setFont(PDType1Font.HELVETICA, 24f); c.newLineAtOffset(100f, 700f); c.showText(word); c.endText() }
            }
            d.documentCatalog.documentOutline = PDDocumentOutline().also { o -> o.addLast(PDOutlineItem().also { it.title = name; it.setDestination(d.getPage(0)) }) }
            d.save(bare)
        }
        val pages = PageFile.read(bare).parts.mapIndexed { i, part -> EditPage(i.toLong(), part, back = back) }
        return File(tmp.root, "$name.pdf").also { PageFile.write(app, PagesEdit(bare, pages, numbering, footer), it) }
    }

    private fun marked(name: String, text: String, from: File, pages: Set<Int>? = null): File =
        File(tmp.root, "$name.pdf").also { PdfStamp.watermark(app, from, it, Watermark(text, pages = pages)) }

    private fun texts(f: File): List<String> = PDDocument.load(f).use { d ->
        (1..d.numberOfPages).map { n -> PDFTextStripper().apply { sortByPosition = true; startPage = n; endPage = n }.getText(d).trim().lines().joinToString(" ") { it.trim() } }
    }

    private fun marks(f: File): List<List<String>> = PDDocument.load(f).use { d -> d.pages.map { p -> PdfStamp.marksOn(p).map { it.text } } }

    private fun merged(vararg files: File): File {
        val before = files.map { it.readBytes() }
        val out = File(tmp.newFolder(), "merged.pdf")
        MergeSplit.merge(app, files.toList(), out)
        files.forEachIndexed { i, f -> assertArrayEquals("${f.name} stays as it was", before[i], f.readBytes()) }
        assertEquals("nothing else is left there", listOf("merged.pdf"), out.parentFile!!.list()!!.toList())
        return out
    }

    private fun parts(from: File, vararg groups: List<Int>): List<File> {
        val before = from.readBytes()
        val folder = tmp.newFolder()
        val out = groups.indices.map { File(folder, "part$it.pdf") }
        MergeSplit.split(app, from, groups.toList(), out)
        assertArrayEquals("the file stays as it was", before, from.readBytes())
        assertEquals("nothing else is left there", out.map { it.name }, folder.list()!!.sorted())
        return out
    }

    @Test
    fun numbersBeginAnewInEachNewFile() {
        val from = pdf("Book", "alpha", "bravo", "charlie", "delta", numbering = numbers, footer = footer)
        assertEquals("charlie Made up Page 3 of 4", texts(from)[2])
        val (one, two) = parts(from, listOf(2), listOf(1, 3))
        assertEquals(listOf("charlie Made up Page 1 of 1"), texts(one))
        assertEquals(listOf("bravo Made up Page 1 of 2", "delta Made up Page 2 of 2"), texts(two))
    }

    @Test
    fun aBackgroundAndAWatermarkGoWithTheirPageWhenItIsSplitOff() {
        val from = marked("Book", "COPY", pdf("Bare", "alpha", "bravo", numbering = numbers, back = green))
        val part = parts(from, listOf(1)).single()
        assertEquals(listOf("bravo Page 1 of 1"), texts(part))
        assertEquals(listOf(listOf("COPY")), marks(part))
        assertEquals(mapOf(0 to green), PageFile.read(part).backs)
        // Without numbers there is nothing to make anew.
        val plain = parts(marked("Plain", "COPY", pdf("Unnumbered", "alpha", "bravo", back = green)), listOf(1)).single()
        assertEquals(listOf(listOf("COPY")), marks(plain))
        assertEquals(mapOf(0 to green), PageFile.read(plain).backs)
    }

    @Test
    fun numbersAndFooterOfTheFirstFileGoOnThroughTheOthers() {
        val first = pdf("First", "alpha", "bravo", numbering = numbers, footer = footer)
        val last = pdf("Last", "charlie", numbering = Numbering(NumberFormat.PAGE), footer = Footer("Another"), back = green)
        val out = merged(first, pdf("Plain", "delta"), last, first)
        assertEquals(
            listOf("alpha", "bravo", "delta", "charlie", "alpha", "bravo").mapIndexed { i, word -> "$word Made up Page ${i + 1} of 6" }, texts(out)
        )
        assertEquals("the bookmarks of all", listOf("First", "Plain", "Last", "First"), PDDocument.load(out).use { d -> d.documentCatalog.documentOutline.children().map { it.title } })
        val found = PageFile.read(out)
        assertEquals("they can still be changed and taken off", numbers to footer, found.numbering to found.footer)
        assertEquals("a background stays with its page", mapOf(3 to green), found.backs)
    }

    @Test
    fun ifTheFirstFileHasNoneTheOthersLoseTheirs() {
        val second = marked("Second", "COPY", pdf("Bare", "bravo", numbering = numbers, footer = footer))
        val out = merged(pdf("First", "alpha"), second)
        assertEquals(listOf("alpha", "bravo"), texts(out))
        assertEquals(listOf(emptyList<String>(), emptyList()), marks(out))
    }

    @Test
    fun theWatermarkOfTheFirstFileGoesOverAllPages() {
        val copy = marked("Copy", "COPY", pdf("A", "alpha", "bravo"))
        val draft = marked("Draft", "DRAFT", pdf("B", "charlie"))
        assertEquals("once on each page", List(4) { listOf("COPY") }, marks(merged(copy, draft, pdf("C", "delta"))))
        // Pages that differ have no one look for the others.
        val some = marked("Some", "COPY", pdf("D", "alpha", "bravo"), setOf(0))
        assertEquals(listOf(listOf("COPY"), emptyList(), listOf("DRAFT")), marks(merged(some, draft)))
    }

    @Test
    fun workThatIsStoppedLeavesNothingBehind() {
        val from = pdf("Book", "alpha", "bravo", numbering = numbers)
        val folder = tmp.newFolder()
        fun stopped(steps: Int, work: (next: () -> Unit) -> Unit) {
            var left = steps
            assertThrows(IllegalStateException::class.java) { work { check(left-- > 0) } }
            assertEquals("after $steps steps", emptyList<String>(), folder.list()!!.toList())
        }
        // Both files are copied, the second one is read, and both are joined.
        for (n in 0..4) stopped(n) { next -> MergeSplit.merge(app, listOf(from, from), File(folder, "merged.pdf"), next) }
        // Both new files are made, and then get their numbers.
        for (n in 0..3) stopped(n) { next -> MergeSplit.split(app, from, listOf(listOf(0), listOf(1)), listOf("one", "two").map { File(folder, "$it.pdf") }, next) }
    }
}
