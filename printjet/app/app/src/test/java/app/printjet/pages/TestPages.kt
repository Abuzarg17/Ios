package app.printjet.pages

import android.app.Application
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageStore
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

// PDFs whose pages can be told apart, for the tests of the Pages tool.

/** A page of A4 for each word, with the word large at the top and some lines below; [wide] ones lie. */
internal fun wordPdf(app: Application, name: String, words: List<String>, wide: Set<Int> = emptySet()): File {
    PdfTools.init(app)
    return File(app.cacheDir, "$name.pdf").also { f ->
        PDDocument().use { d ->
            words.forEachIndexed { i, word ->
                val page = PDPage(if (i in wide) PDRectangle(842f, 595f) else PDRectangle(595f, 842f))
                d.addPage(page)
                val top = page.mediaBox.height
                PDPageContentStream(d, page).use { c ->
                    c.beginText(); c.setFont(PDType1Font.HELVETICA_BOLD, 60f); c.newLineAtOffset(60f, top - 110f); c.showText(word); c.endText()
                    c.setNonStrokingColor(0.55f, 0.6f, 0.7f)
                    for (n in 0 until ((top - 260) / 28).toInt()) c.addRect(60f, top - 180 - n * 28f, page.mediaBox.width - 120 - (n * 37 % 90), 9f)
                    c.fill()
                }
            }
            d.save(f)
        }
    }
}

/** The PDF with a digital signature. Nobody would trust it, but it stands in the place it names. */
internal fun signed(from: File): File = File(from.parentFile, "signed").apply { mkdirs() }.let { File(it, from.name) }.also { to ->
    PDDocument.load(from).use { d ->
        d.addSignature(PDSignature().also { it.setFilter(PDSignature.FILTER_ADOBE_PPKLITE); it.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED) }) { ByteArray(64) { 1 } }
        to.outputStream().use(d::saveIncremental)
    }
}

/** What Edit PDF keeps beside a document, so that its objects can be changed again. */
internal fun keepObjects(library: Library, doc: Doc) = File(library.side(doc), "markup/markup.json").run { parentFile!!.mkdirs(); writeText("[]") }

/** The first word of each page. */
internal fun wordsOf(f: File): List<String> = PDDocument.load(f).use { d ->
    // Read upright, however they are turned.
    d.pages.forEach { it.rotation = 0 }
    (1..d.numberOfPages).map { n -> PDFTextStripper().apply { startPage = n; endPage = n }.getText(d).trim().lines().first().trim() }
}

/** A scan in My files: its PDF, and beside it one picture file for each page, named by the word. */
internal suspend fun scanIn(app: Application, library: Library, name: String, words: List<String>): Doc {
    val side = File(app.cacheDir, "side-$name").also { it.deleteRecursively() }
    val store = PageStore(File(side, Library.SCAN))
    for (w in words) store.add(store.newFile().also { it.writeText(w) })
    return library.add(wordPdf(app, name, words), side = side)
}

/** The words of a scan's own pages, in order, each with how it is turned. */
internal fun scanPages(library: Library, doc: Doc): List<Pair<String, Int>> =
    PageStore(File(library.side(doc), Library.SCAN)).pages.value.map { it.file.readText() to it.rotation }
