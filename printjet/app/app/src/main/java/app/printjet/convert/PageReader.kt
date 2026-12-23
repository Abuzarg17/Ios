package app.printjet.convert

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import app.printjet.docscan.OcrScript
import app.printjet.files.Kind
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.fit
import app.printjet.scan.ScanImaging
import app.printjet.text.DocText
import app.printjet.text.LittleText
import app.printjet.text.OwnFinder
import app.printjet.word.HtmlPdf
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.util.IdentityHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A page to take a picture of; sizes in points. [isPicture]: it has only its own pixels, where a page of a PDF is sharp at any size. */
internal class PageView(val widthPt: Float, val heightPt: Float, val isPicture: Boolean, /** Its picture, this many pixels to a point; smaller when the phone hasn't the memory. */ val draw: (Float) -> Bitmap)

/**
 * The pages of PDFs and pictures, one file after the other: as pictures, or as words with their
 * places. Only one page is held as a picture at a time. Blocking work: off the main thread.
 */
internal class PageReader(private val context: Context, private val files: List<File>) {

    init {
        PdfTools.init(context)
    }

    private fun isPicture(file: File) = Kind.of(file.extension) == Kind.PICTURE

    suspend fun eachView(count: (Int) -> Unit = {}, block: suspend (index: Int, page: PageView) -> Unit) {
        // Opening a file is quick, and the number of pages has to be known before the first one is drawn.
        count(files.sumOf { f -> if (isPicture(f)) 1 else pages(f) { it.count } })
        var n = 0
        for (file in files) {
            if (isPicture(file)) {
                currentCoroutineContext().ensureActive()
                val (w, h) = sizeOf(file)
                block(n++, PageView(w * PICTURE, h * PICTURE, isPicture = true) { scale -> smallerIfNeeded(scale) { s -> ScanImaging.decodeUpright(file, (maxOf(w, h) * PICTURE * s).toInt().coerceIn(1, maxOf(w, h))) ?: error(UNREADABLE) } })
            } else open(file).use { pages ->
                for (i in 0 until pages.count) {
                    currentCoroutineContext().ensureActive()
                    val size = pages.size(i)
                    block(n++, PageView(size.width, size.height, isPicture = false) { scale -> smallerIfNeeded(scale) { pages.draw(i, it) } })
                }
            }
        }
    }

    private fun open(file: File) = try {
        PdfPictures.open(file)
    } catch (e: SecurityException) {
        throw LockedPdfException(wrong = false)
    }

    private fun <T> pages(file: File, block: (PdfPages) -> T): T = open(file).use(block)

    private fun smallerIfNeeded(scale: Float, draw: (Float) -> Bitmap): Bitmap = try {
        draw(scale)
    } catch (e: OutOfMemoryError) {
        draw(scale / 2)
    }

    /** A picture's size as it is shown, in pixels. */
    private fun sizeOf(file: File): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) error(UNREADABLE)
        return if (ScanImaging.exifRotation(file) % 180 == 0) o.outWidth to o.outHeight else o.outHeight to o.outWidth
    }

    /**
     * The words of every page. A PDF gives its own; pages without any and pictures are read on
     * the phone. [known] is the text of each file's pages as it was read before and perhaps
     * corrected: in scans and pictures its words count, not those found now. A page that can't be read
     * stays empty, unless it is all of them; [missing] names it then.
     */
    suspend fun words(known: List<List<String>?>, onPage: (done: Int, of: Int) -> Unit): List<PageWords> = each(known, onPage, null) { it }

    /** The text of every page, found the same way. What is [known] of a scan or a picture isn't read again. */
    suspend fun texts(known: List<List<String>?>, onPage: (done: Int, of: Int) -> Unit): List<String> = each(known, onPage, { it }, PageLayout::plain)

    /** [ofKnown]: what is known of a page without exact words is enough, and becomes this. */
    private suspend fun <T> each(known: List<List<String>?>, onPage: (done: Int, of: Int) -> Unit, ofKnown: ((String) -> T)?, of: (PageWords) -> T): List<T> {
        unread.clear()
        partly.clear()
        val own = files.map { if (isPicture(it)) listOf<PageWords?>(null) else ownWords(it) }
        val count = own.sumOf { it.size }
        var done = 0
        var read = 0
        var problem: Throwable? = null
        val out = ArrayList<T>(count)
        files.forEachIndexed { f, file ->
            var pdf: PdfPages? = null
            try {
                own[f].forEachIndexed { i, brought ->
                    currentCoroutineContext().ensureActive()
                    onPage(done, count)
                    val text = known.getOrNull(f)?.getOrNull(i)
                    // Little text beside a large picture: what is known of that decides, or reading it now.
                    val words = brought?.takeIf { !it.mayBeMore || text != null && !LittleText.isMore(LittleText.letters(text), it.letters) }
                    if (ofKnown != null && text != null && words?.exact != true) {
                        out += ofKnown(text)
                        read++
                        done++
                        return@forEachIndexed
                    }
                    out += of(words?.let { if (it.exact) it else corrected(it, PageLayout.rows(it.words).map { r -> r.pieces.flatMap(Piece::words) }, text) } ?: try {
                        val picture = if (isPicture(file)) ScanImaging.decodeUpright(file, EDGE) ?: error(UNREADABLE) else (pdf ?: open(file).also { pdf = it }).fit(i, EDGE)
                        recognized(picture).let { if (brought == null || LittleText.isMore(it.letters, brought.letters)) corrected(it, it.words.map(::listOf), text) else brought }.also { read++ }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("PrintJet", "page not read: ${e.javaClass.simpleName}")
                        problem = e
                        // What is known of it, without its places; or the little it brings.
                        corrected(PageWords(emptyList(), exact = false), emptyList(), text).takeIf { it.words.isNotEmpty() }?.also { read++ }
                            ?: brought?.also { partly += done + 1 } ?: PageWords(emptyList(), exact = false).also { unread += done + 1 }
                    })
                    done++
                }
            } finally {
                pdf?.close()
            }
        }
        problem?.let { e ->
            if (read == 0 && own.all { file -> file.all { it == null } }) throw if (e.message == UNREADABLE) e else IllegalStateException(
                "The text couldn't be read. If this is the first time, Google Play services may still be downloading the reader. Try again shortly.", e
            )
        }
        onPage(count, count)
        return out
    }

    /** Pages of the document made of all files, from 1, that the last reading didn't get, and those of which it got only the text beside a picture. */
    private val unread = ArrayList<Int>()
    private val partly = ArrayList<Int>()

    /** What is missing after [words] or [texts], in sentences. */
    val missing: List<String>
        get() = listOfNotNull(
            unread.named()?.let { "$it couldn't be read and ${if (unread.size == 1) "is" else "are"} missing." },
            partly.named()?.let { "The picture on ${it.replaceFirstChar(Char::lowercase)} couldn't be read, so text may be missing there." }
        )

    /** "Page 7", or "Pages 2, 5 and 7". */
    private fun List<Int>.named(): String? = if (size < 2) firstOrNull()?.let { "Page $it" } else "Pages ${dropLast(1).joinToString()} and ${last()}"

    private fun recognized(picture: Bitmap): PageWords = try {
        val found = DocText.reader.read(picture, OcrScript.chosen(context))
        // As on paper: 595 points are the width of A4.
        val scale = PAPER / minOf(found.width, found.height).coerceAtLeast(1)
        PageWords(
            found.lines.map { l ->
                val height = l.bottom - l.top
                Word(l.text.trim(), l.left * scale, l.right * scale, (l.top + l.bottom) / 2 * scale, height * LETTERS * scale)
            }, exact = false
        )
    } finally {
        picture.recycle()
    }

    /** [page] with the text that was [known] of it, if somebody changed that: each of its [lines] where it was, or one under the other when lines came or went. */
    private fun corrected(page: PageWords, lines: List<List<Word>>, known: String?): PageWords {
        fun words(s: List<String>) = s.flatMap { it.split(BLANK) }.filter { it.isNotEmpty() }.sorted()
        if (known.isNullOrBlank() || words(listOf(known)) == words(page.words.map { it.text })) return page
        val new = known.lines().map { it.trim() }
        return PageWords(
            if (new.size == lines.size) new.mapIndexed { i, s -> lines[i].let { l -> Word(s, l.minOf { it.left }, l.maxOf { it.right }, l.maxBy { it.text.length }.middle, l.maxOf { it.size }) } }
            else new.mapIndexed { i, s -> Word(s, 0f, 5f * s.length, 40f * i, 10f) },
            exact = false
        )
    }

    /** The words a PDF has itself, page by page; null for a page that is only a picture. */
    private suspend fun ownWords(file: File): List<PageWords?> = try {
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val finder = WordFinder()
            (1..doc.numberOfPages).map { n ->
                currentCoroutineContext().ensureActive()
                finder.read(doc, n).takeIf { it.letters >= LittleText.FEW }
            }
        }
    } catch (e: InvalidPasswordException) {
        throw LockedPdfException(wrong = false)
    }

    /** Collects words with their places while PdfBox goes through a page. */
    private class WordFinder : OwnFinder() {

        private val found = LinkedHashMap<Float, ArrayList<Word>>()
        private val bold = IdentityHashMap<PDFont, Boolean>()
        private var layer = false

        fun read(doc: PDDocument, page: Int): PageWords {
            found.clear()
            layer = false
            seen = 0
            unseen = 0
            startPage = page
            endPage = page
            // A damaged page gives what it gave until then.
            runCatching { getText(doc) }.onFailure { Log.w("PrintJet", "page text: ${it.javaClass.simpleName}") }
            // Text that runs up the side of the page has places of its own; it follows the rest.
            val ways = found.values.sortedByDescending { w -> w.sumOf { it.text.length } }
            var below = 0f
            val words = ArrayList<Word>()
            for (w in ways) {
                val shift = if (words.isEmpty()) 0f else below - w.minOf { it.middle - it.size * 3 }
                words += w.map { it.copy(middle = it.middle + shift) }
                below = words.maxOf { it.middle + it.size }
            }
            return PageWords(words, exact = !layer, mayBeMore = mayBeMore(words.sumOf { LittleText.letters(it.text) }, doc.getPage(page - 1)))
        }

        override fun writeString(text: String, positions: List<TextPosition>) {
            val letters = ArrayList<TextPosition>()
            fun close() {
                if (letters.isNotEmpty()) add(letters)
                letters.clear()
            }
            for (p in positions) if (p.unicode.isNullOrBlank()) close() else letters += p
            close()
        }

        private fun add(letters: List<TextPosition>) {
            val first = letters.first()
            val text = PageLayout.word(letters.map { it.unicode.trim() }).filter { it >= ' ' }
            val size = abs(first.yScale).takeIf { it > 0f } ?: first.heightDir
            if (text.isBlank() || size <= 0f) return
            if (first.font.name == TEXT_LAYER) layer = true
            val left = letters.minOf { it.xDirAdj }
            val right = letters.maxOf { it.xDirAdj + it.widthDirAdj }
            found.getOrPut(first.dir) { ArrayList() } += Word(text, left, right, first.yDirAdj - 0.35f * size, size, bold.getOrPut(first.font) { isBold(first.font) })
        }

        private fun isBold(font: PDFont): Boolean = runCatching {
            val name = font.name.orEmpty().lowercase()
            listOf("bold", "black", "heavy").any { it in name } || font.fontDescriptor?.let { it.isForceBold || it.fontWeight >= 600 } == true
        }.getOrDefault(false)
    }

    companion object {
        /** Long edge of a page picture to read, as in DocText: the same lines are found. */
        private const val EDGE = 2600

        private const val PAPER = 595f
        private val BLANK = Regex("\\s+")

        /** Letter size to the height of the box around a line. */
        private const val LETTERS = 0.8f

        /** Points to a picture's pixel: 144 dots an inch. */
        private const val PICTURE = 0.5f

        /** The font of the unseen text on scans (scan/PdfWriter.kt): its sizes are heights of boxes. */
        private const val TEXT_LAYER = "PrintJetText"

        private const val UNREADABLE = "This picture can't be read."

        /** The paper for a document made from [file]: that of its first page, or the usual one here. */
        fun paper(file: File) = HtmlPdf.paper().let { usual ->
            if (Kind.of(file.extension) != Kind.PDF) return@let usual
            val size = runCatching { PdfPictures.use(file) { it.size(0) } }.getOrNull() ?: return@let usual
            // Odd sizes, such as a till receipt or a poster, aren't paper to write on.
            if (size.width in 280f..1300f && size.height in 280f..1300f) usual.copy(widthPt = size.width.toDouble(), heightPt = size.height.toDouble()) else usual
        }
    }
}
