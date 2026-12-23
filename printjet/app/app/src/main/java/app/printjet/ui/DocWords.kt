package app.printjet.ui

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import app.printjet.docscan.OcrScript
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.text.DocText
import app.printjet.text.LittleText
import app.printjet.text.OwnFinder
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A word on a page and where it stands, in the page's points as it is shown; [line] counts the lines from 0. */
data class PageWord(val text: String, val box: Rect, val line: Int)

/** The words marked on a page: from [first] to [last] of all its [words]. */
data class PageMarks(val page: Int, val words: List<PageWord>, val first: Int, val last: Int) {

    val marked: List<PageWord> get() = words.subList(first, last + 1)
    val text: String get() = marked.joinToString(" ") { it.text }

    fun all() = copy(first = 0, last = words.lastIndex)

    /** Moves one end to the word nearest to [at]; it can't pass the other end. */
    fun start(at: Offset) = copy(first = nearest(at).coerceAtMost(last))
    fun end(at: Offset) = copy(last = nearest(at).coerceAtLeast(first))

    /** By words, for those who can't drag. */
    fun startBy(n: Int) = copy(first = (first + n).coerceIn(0, last))
    fun endBy(n: Int) = copy(last = (last + n).coerceIn(first, words.lastIndex))

    private fun nearest(at: Offset) = words.indices.minBy { words[it].box.away(at) }

    companion object {
        /** The word at [at], or not farther from it than [near]; null if there is none. */
        fun at(page: Int, words: List<PageWord>, at: Offset, near: Float): PageMarks? =
            words.indices.minByOrNull { words[it].box.away(at) }?.takeIf { words[it].box.away(at) <= near }?.let { PageMarks(page, words, it, it) }
    }
}

/** Finds the words on a page: the PDF's own, or read from its picture on the phone. */
object DocWords {

    /** Pages are read with a long edge of this many pixels. */
    private const val EDGE = 2500

    /** A side shorter than this can't hold anything to read. */
    private const val SMALLEST = 50

    /** [pdf] is null for a picture. Throws a sentence for the user. */
    suspend fun of(context: Context, pdf: File?, pages: DocPages, page: Int): List<PageWord> {
        val finder = if (pdf == null) null else withContext(Dispatchers.IO) { look(context, pdf, page) }
        val own = finder?.words.orEmpty()
        val few = letters(own) < LittleText.FEW
        if (!few && finder?.mayBeMore != true) return own
        val picture = pages.toRead(page, EDGE) ?: return own
        try {
            if (minOf(picture.width, picture.height) < SMALLEST) return own
            val read = withContext(Dispatchers.IO) {
                runCatching { DocText.reader.read(picture, OcrScript.chosen(context)) }.getOrElse {
                    if (few) error("The text on this page can't be read yet. Connect to the internet once, so that the phone can fetch its text reader.") else null
                }
            } ?: return own
            val found = split(read, pages.sizes[page].width / picture.width)
            return if (found.isNotEmpty() && (few || LittleText.isMore(letters(found), letters(own)))) found else own
        } finally {
            picture.recycle()
        }
    }

    private fun letters(words: List<PageWord>) = words.sumOf { LittleText.letters(it.text) }

    internal fun own(context: Context, pdf: File, page: Int): List<PageWord> = look(context, pdf, page).words

    private fun look(context: Context, pdf: File, page: Int): Finder {
        PdfTools.init(context)
        return PDDocument.load(pdf, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            check(doc.currentAccessPermission.run { isOwnerPermission || canExtractContent() }) { NO_COPY }
            Finder(doc, page)
        }
    }

    /** Lines that were read, cut into words: each gets the share of the line that its letters have. */
    internal fun split(read: PageText, scale: Float): List<PageWord> = read.lines.flatMapIndexed { n, l ->
        val each = (l.right - l.left) / l.text.length.coerceAtLeast(1)
        Regex("\\S+").findAll(l.text).map {
            PageWord(it.value, Rect(l.left + it.range.first * each, l.top, l.left + (it.range.last + 1) * each, l.bottom).scaled(scale), n)
        }
    }

    const val NO_COPY = "The owner of this PDF doesn't allow copying from it."

    private class Finder(doc: PDDocument, page: Int) : OwnFinder() {

        val words = mutableListOf<PageWord>()

        /** Whether the page is to be read from its picture as well. */
        val mayBeMore: Boolean
        private var line = 0
        private val turn = ((doc.getPage(page).rotation % 360) + 360) % 360
        private val paper = doc.getPage(page).cropBox

        init {
            startPage = page + 1
            endPage = page + 1
            getText(doc)
            mayBeMore = mayBeMore(letters(words), doc.getPage(page))
        }

        override fun writeLineSeparator() {
            line++
            super.writeLineSeparator()
        }

        /** [text] can be more than a word: some PDFs write their spaces, others only leave room. */
        override fun writeString(text: String, positions: MutableList<TextPosition>) {
            val parts = mutableListOf<MutableList<TextPosition>>()
            var open = false
            for (p in positions) {
                if (p.unicode.isNullOrBlank()) open = false
                else {
                    if (!open) parts += mutableListOf<TextPosition>()
                    parts.last() += p
                    open = true
                }
            }
            val texts = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            // Right to left, the letters stand in the file's order, but the text is in reading order.
            val rightToLeft = text.any { Character.getDirectionality(it).let { d -> d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }
            val placed = if (rightToLeft) parts.sortedByDescending { p -> p.maxOf { box(it).right } } else parts
            if (texts.size == placed.size) texts.forEachIndexed { i, t -> words += PageWord(t, around(placed[i]), line) }
            else placed.forEach { p -> words += PageWord(p.joinToString("") { it.unicode }, around(p), line) }
        }

        private fun around(letters: List<TextPosition>) = letters.map(::box).reduce { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }

        /** A letter's place on the page as it is shown: along its writing line, a little below it and its height above. */
        private fun box(p: TextPosition): Rect {
            val (x, y) = p.textMatrix.translateX to p.textMatrix.translateY
            var (dx, dy) = p.endX - x to p.endY - y
            val length = hypot(dx, dy)
            if (length < 0.01f) { dx = 1f; dy = 0f } else { dx /= length; dy /= length }
            // The height PdfBox gives is that of small letters with a stroke up.
            val (up, down) = p.height * 1.15f to p.height * 0.35f
            val corners = listOf(-down, up).flatMap { h -> listOf(0f, length).map { l -> shown(x + dx * l - dy * h, y + dy * l + dx * h) } }
            return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
        }

        private fun shown(x: Float, y: Float) = when (turn) {
            90 -> Offset(y, x)
            180 -> Offset(paper.width - x, y)
            270 -> Offset(paper.height - y, paper.width - x)
            else -> Offset(x, paper.height - y)
        }
    }
}
