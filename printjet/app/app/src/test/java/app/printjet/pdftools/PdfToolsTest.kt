package app.printjet.pdftools

import androidx.test.core.app.ApplicationProvider
import app.printjet.pages.signed
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Merge, split and password on real PDF files. PRINTJET_PDF_OUT=<dir> keeps copies for other readers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() = PdfTools.init(ApplicationProvider.getApplicationContext())

    private fun file(name: String) = File(tmp.root, name)

    @Test
    fun aSignatureCountsUntilTheFileIsWrittenAnew() {
        val plain = pdf("plain", "Contract")
        val signed = signed(plain)
        assertFalse(PdfTools.isSigned(plain))
        assertTrue(PdfTools.isSigned(signed))
        var said = 0
        PdfTools.unlock(signed, file("copy.pdf")) { if (it.isSigned()) said++ }
        assertEquals(1, said)
        // The signature is still in it, but no program takes it for a good one any more.
        PDDocument.load(signed).use { it.save(file("anew.pdf")) }
        PDDocument.load(file("anew.pdf")).use { assertEquals(1, it.signatureDictionaries.size) }
        assertFalse(PdfTools.isSigned(file("anew.pdf")))
        assertFalse("no PDF", PdfTools.isSigned(file("none.pdf").apply { writeText("x") }))
    }

    /** A PDF with one page per word, each page linking to the last one. */
    private fun pdf(name: String, vararg words: String, prepare: (PDDocument) -> Unit = {}): File {
        PDDocument().use { doc ->
            words.forEach { w ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, false).use {
                    it.beginText(); it.setFont(PDType1Font.HELVETICA, 24f); it.newLineAtOffset(72f, 700f); it.showText(w); it.endText()
                }
            }
            val last = doc.getPage(words.size - 1)
            doc.pages.forEach { p ->
                p.annotations = listOf(PDAnnotationLink().apply { rectangle = PDRectangle(72f, 72f, 100f, 20f); destination = PDPageFitDestination().apply { page = last } })
            }
            prepare(doc)
            doc.save(file(name))
        }
        return file(name)
    }

    private fun pages(f: File, password: String = ""): List<String> = PDDocument.load(f, password).use { d ->
        (1..d.numberOfPages).map { n -> PDFTextStripper().apply { startPage = n; endPage = n }.getText(d).trim() }
    }

    private fun keep(f: File) {
        System.getenv("PRINTJET_PDF_OUT")?.let { f.copyTo(File(it, f.name), overwrite = true) }
    }

    @Test
    fun mergeKeepsTheOrderGiven() {
        val a = pdf("a.pdf", "a1", "a2")
        val b = pdf("b.pdf", "b1")
        val out = file("merged.pdf")
        PdfTools.merge(listOf(b, a), out)
        assertEquals(listOf("b1", "a1", "a2"), pages(out))
        assertEquals(listOf("a1", "a2"), pages(a))
        keep(out)
        assertThrows(IllegalArgumentException::class.java) { PdfTools.merge(listOf(a), out) }
    }

    /** Android shows such a page like any other. */
    @Test
    fun mergeKeepsAPageThatDoesNotSayItIsOne() {
        val odd = pdf("odd.pdf", "o1", "o2", "o3") { it.getPage(1).cosObject.removeItem(COSName.TYPE) }
        val out = file("merged.pdf")
        PdfTools.merge(listOf(odd, pdf("b.pdf", "b1")), out)
        assertEquals(listOf("o1", "o2", "o3", "b1"), pages(out))
    }

    @Test
    fun mergeStopsBetweenTwoFiles() {
        val out = file("merged.pdf")
        var n = 0
        assertThrows(IllegalStateException::class.java) { PdfTools.merge(listOf(pdf("a.pdf", "a1"), pdf("b.pdf", "b1")), out) { check(n++ < 1) } }
        assertFalse(out.exists())
    }

    @Test
    fun extractAsOneFileOrSeveral() {
        val f = pdf("f.pdf", "one", "two", "three", "four")
        PdfTools.extract(f, listOf(listOf(0, 2)), listOf(file("sel.pdf")))
        assertEquals(listOf("one", "three"), pages(file("sel.pdf")))
        keep(file("sel.pdf"))
        val parts = List(2) { file("part$it.pdf") }
        PdfTools.extract(f, PdfTools.ranges(4, setOf(1)), parts)
        assertEquals(listOf(listOf("one"), listOf("two", "three", "four")), parts.map { pages(it) })
        assertThrows(IllegalArgumentException::class.java) { PdfTools.extract(f, listOf(emptyList()), listOf(file("x.pdf"))) }
    }

    @Test
    fun aPageLeftOutIsNotHiddenInTheNewFile() {
        // Every page links to the last, and one form field has a box on the first and the last page.
        val f = pdf("private.pdf", "public", "middle", "SECRETPAGE") { doc ->
            val form = PDAcroForm(doc)
            doc.documentCatalog.acroForm = form
            val field = PDTextField(form).apply { partialName = "name" }
            val boxes = listOf(0, 2).map { n ->
                PDAnnotationWidget().apply {
                    page = doc.getPage(n)
                    cosObject.setItem(COSName.PARENT, field.cosObject)
                    doc.getPage(n).annotations = doc.getPage(n).annotations + this
                }
            }
            field.widgets = boxes
            boxes.forEach { it.cosObject.setItem(COSName.PARENT, field.cosObject) }
            field.cosObject.setString(COSName.V, "Alice")
            form.fields.add(field)
            // A note on the first page whose pop-up says it belongs to the last.
            val note = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.ANNOT); setItem(COSName.SUBTYPE, COSName.getPDFName("Text"))
                setItem(COSName.getPDFName("Popup"), COSDictionary().apply { setItem(COSName.P, doc.getPage(2).cosObject) })
            }
            (doc.getPage(0).cosObject.getDictionaryObject(COSName.ANNOTS) as COSArray).add(note)
        }
        assertTrue(f.readText(Charsets.ISO_8859_1).contains("SECRETPAGE"))
        val out = file("public.pdf")
        PdfTools.extract(f, listOf(listOf(0)), listOf(out))
        assertFalse(out.readText(Charsets.ISO_8859_1).contains("SECRETPAGE"))
        PDDocument.load(out).use { d ->
            assertEquals(1, d.document.getObjectsByType(COSName.PAGE).size)
            val widget = d.getPage(0).annotations.first { it is PDAnnotationWidget }
            assertEquals("Alice", widget.cosObject.getString(COSName.V))
        }
    }

    @Test
    fun aProtectedPdfOpensOnlyWithItsPassword() {
        val f = pdf("f.pdf", "hidden words")
        val out = file("locked.pdf")
        PdfTools.protect(f, out, "Pa55 word!")
        assertFalse(out.readText(Charsets.ISO_8859_1).contains("hidden words"))
        assertFalse(assertThrows(LockedPdfException::class.java) { PdfTools.unlock(out, file("u.pdf")) }.wrong)
        assertTrue(assertThrows(LockedPdfException::class.java) { PdfTools.unlock(out, file("u.pdf"), "pa55 word!") }.wrong)
        assertEquals(1, PdfTools.unlock(out, file("u.pdf"), "Pa55 word!"))
        assertEquals(listOf("hidden words"), pages(file("u.pdf")))
        keep(out)
    }

    @Test
    fun theOwnersRestrictionsAreRespected() {
        val f = pdf("f.pdf", "text")
        val restricted = file("restricted.pdf")
        PDDocument.load(f).use { d ->
            val may = AccessPermission().apply { setCanModify(false); setCanAssembleDocument(false) }
            d.protect(StandardProtectionPolicy("owner", "", may).apply { encryptionKeyLength = 128 })
            d.save(restricted)
        }
        assertThrows(IllegalStateException::class.java) { PdfTools.unlock(restricted, file("u.pdf")) }
        assertEquals(1, PdfTools.unlock(restricted, file("u.pdf"), "owner"))
    }

    @Test
    fun passwordsAndRanges() {
        assertNull(PdfTools.passwordProblem("aZ9 !~", "aZ9 !~"))
        assertNotNull(PdfTools.passwordProblem("", ""))
        assertNotNull(PdfTools.passwordProblem("abc", "abd"))
        assertNotNull(PdfTools.passwordProblem("p\u00e4ss", "p\u00e4ss"))
        assertEquals(listOf(listOf(0, 1), listOf(2, 3, 4), listOf(5, 6)), PdfTools.ranges(7, setOf(5, 2)))
        assertEquals(listOf(listOf(0, 1, 2)), PdfTools.ranges(3, setOf(0, 3, 9)))
    }
}
