package app.printjet.convert

import android.content.Context
import app.printjet.ai.AiException
import app.printjet.ai.AiPictures
import app.printjet.ai.Attachment
import app.printjet.ai.Block
import app.printjet.ai.Claude
import app.printjet.ai.Markdown
import app.printjet.files.Kind
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.fit
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The layout of pages as Claude sees it: for tables without clear columns, handwriting and bad
 * scans. The pages are sent, so only when the user has chosen it.
 */
internal object AiLayout {

    /** Pages in one question: the answer has a limit, and a page can be full of text. */
    private const val AT_ONCE = 8
    const val MOST = 100

    /** Bytes in one question; less in tests. */
    internal var room = Claude.MAX_BYTES

    /** How much of the work it is to get the pages ready. */
    private const val READY = 0.2f

    suspend fun word(context: Context, files: List<File>, dir: File, onProgress: (Float) -> Unit): List<List<Block>> = ask(
        context, files, dir, onProgress, JSONObject().put("type", "string"),
        "Write out the text of every page, complete and in reading order, for a Word file. Give one entry for each page. Use only these Markdown shapes: # to ### for headings, " +
            "**bold**, lists, and | tables | with a line of dashes under the head. Join the lines of a paragraph into one line. Leave out pictures. Don't shorten, correct or translate anything."
    ) { Markdown.parse(it as String, quotes = false) }

    suspend fun sheets(context: Context, files: List<File>, dir: File, onProgress: (Float) -> Unit): List<List<List<String>>> = ask(
        context, files, dir, onProgress, list(list(JSONObject().put("type", "string"))),
        "Put what stands on every page into rows of cells, for an Excel sheet. Give one entry for each page. Tables: a row for each row, a cell for each column, an empty text for an empty cell, " +
            "so that everything of one column stands under each other. Other text: a row with one cell for each line. Copy numbers exactly as they are written, with their signs. Don't add up, shorten or correct anything."
    ) { page -> (page as JSONArray).let { rows -> (0 until rows.length()).map { r -> rows.getJSONArray(r).let { row -> (0 until row.length()).map(row::getString) } } } }

    private fun list(of: JSONObject) = JSONObject().put("type", "array").put("items", of)

    private suspend fun <T> ask(context: Context, files: List<File>, dir: File, onProgress: (Float) -> Unit, page: JSONObject, prompt: String, read: (Any) -> T): List<T> {
        val schema = JSONObject().put("type", "object").put("additionalProperties", false).put("required", JSONArray(listOf("pages"))).put("properties", JSONObject().put("pages", list(page)))
        // All of them before the first is asked: what can't be sent shows before anything is.
        val questions = questions(context, files, dir) { onProgress(it * READY) }
        val out = ArrayList<T>()
        questions.forEachIndexed { i, (sent, count) ->
            currentCoroutineContext().ensureActive()
            onProgress(READY + (1 - READY) * i / questions.size)
            val answer = extract("$prompt There ${if (count == 1) "is 1 page" else "are $count pages"}.", sent, schema)
            sent.forEach { it.file.delete() }
            val pages = answer.getJSONArray("pages")
            // A page left out would be lost without anybody noticing.
            if (pages.length() != count) throw AiException("The AI left out a page. Try again, or convert without it.")
            for (n in 0 until count) out += read(pages.get(n))
        }
        return out
    }

    /** What is sent with each question, and how many pages that is: no more than fit in one. */
    private suspend fun questions(context: Context, files: List<File>, dir: File, onProgress: (Float) -> Unit): List<Pair<List<Attachment>, Int>> {
        PdfTools.init(context)
        val pdfs = files.filter { Kind.of(it.extension) == Kind.PDF }.associateWith { f -> PdfPictures.use(f) { it.count } }
        val all = pdfs.values.sum() + files.size - pdfs.size
        check(all <= MOST) { "The AI takes up to $MOST pages at once. Split the file first, or convert without it." }
        val out = ArrayList<Pair<List<Attachment>, Int>>()
        val open = ArrayList<Attachment>()
        var done = 0
        fun close() {
            if (open.isNotEmpty()) out += open.toList() to open.size
            open.clear()
        }
        fun add(picture: Attachment) {
            if (open.size == AT_ONCE || open.sumOf { it.file.length() } + picture.file.length() > room) close()
            open += picture
            onProgress(++done / all.toFloat())
        }
        suspend fun pages(pdf: File, range: IntRange) {
            currentCoroutineContext().ensureActive()
            val part = File.createTempFile("pages", ".pdf", dir)
            PdfTools.extract(pdf, listOf(range.toList()), listOf(part))
            if (part.length() <= room) {
                close()
                out += listOf(Attachment(part, "application/pdf")) to range.count()
                done += range.count()
                onProgress(done / all.toFloat())
                return
            }
            part.delete()
            if (range.first == range.last) return add(AiPictures.of(PdfPictures.use(pdf) { it.fit(range.first, PAGE_EDGE) }, dir).attachment)
            val half = (range.first + range.last) / 2
            pages(pdf, range.first..half)
            pages(pdf, half + 1..range.last)
        }
        for (file in files) {
            currentCoroutineContext().ensureActive()
            val count = pdfs[file]
            if (count == null) add(AiPictures.of(ScanPage("", file, ScanImaging.exifRotation(file)), dir).attachment)
            else for (g in (0 until count).chunked(AT_ONCE)) pages(file, g.first()..g.last())
        }
        close()
        return out
    }

    /** Long edge of the picture of a page that is too big to be sent as it is. */
    private const val PAGE_EDGE = 2576

    /** Asks, and stops asking when the conversion is cancelled. */
    private suspend fun extract(prompt: String, files: List<Attachment>, schema: JSONObject): JSONObject = coroutineScope {
        val claude = Claude.create()
        val watch = launch { try { awaitCancellation() } finally { claude.stop() } }
        val answer = withContext(Dispatchers.IO) { claude.extract(prompt, files, schema) }
        currentCoroutineContext().ensureActive()
        watch.cancel()
        answer ?: throw AiException("The AI was stopped.")
    }
}
