package app.printjet.text

import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfStamp
import app.printjet.scan.TextLine
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import kotlin.math.abs

/** The text a PDF brings itself, with its places. Blocking; PdfTools.init first. */
object OwnText {

    /** The first [most] pages, each with what it says, or null if it can't be taken out. [step] runs before each page. */
    fun of(file: File, most: Int = Int.MAX_VALUE, step: () -> Unit = {}): List<TextPage?> = try {
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            (0 until minOf(doc.numberOfPages, most)).map { n ->
                step()
                runCatching {
                    val (w, h) = PdfStamp.shownSize(doc.getPage(n))
                    Lines().run {
                        startPage = n + 1
                        endPage = n + 1
                        getText(doc)
                        PageLayout.of(lines, w, h, if (unseen > seen) TextSource.UNSEEN else TextSource.SEEN)
                    }
                }.getOrNull()
            }
        }
    } catch (e: InvalidPasswordException) {
        throw LockedPdfException(wrong = false)
    }

    /** Collects the lines, cut into pieces where there is as much room as between columns. */
    private class Lines : PDFTextStripper() {
        val lines = ArrayList<List<TextLine>>()
        var seen = 0
        var unseen = 0
        private val pieces = ArrayList<TextLine>()

        init {
            sortByPosition = true
        }

        override fun processTextPosition(text: TextPosition) {
            if (graphicsState.textState.renderingMode == RenderingMode.NEITHER) unseen++ else seen++
            super.processTextPosition(text)
        }

        override fun writeString(text: String, positions: List<TextPosition>) {
            val some = positions.filter { it.unicode?.isNotBlank() == true }
            if (some.isEmpty()) return
            // Negative on a page that stands on its head.
            val size = some.maxOf { abs(it.fontSizeInPt) }.takeIf { it > 0 } ?: some.maxOf { it.height }
            val base = some.maxOf { it.y }
            val new = TextLine(text.replace('\u00A0', ' ').trim(), some.minOf { it.x }, base - size * 0.8f, some.maxOf { it.x + it.width }, base + size * 0.2f)
            val last = pieces.lastOrNull()
            // From right to left the next word stands before the last one.
            val gap = last?.let { maxOf(new.left - it.right, it.left - new.right) }
            if (last == null || gap!! > size * 1.2f) pieces += new
            else pieces[pieces.lastIndex] = TextLine(last.text + " " + new.text, minOf(last.left, new.left), minOf(last.top, new.top), maxOf(last.right, new.right), maxOf(last.bottom, new.bottom))
        }

        override fun writeWordSeparator() = Unit

        override fun writeLineSeparator() = end()

        override fun writePageEnd() = end()

        private fun end() {
            if (pieces.isNotEmpty()) lines += pieces.toList()
            pieces.clear()
        }
    }
}
