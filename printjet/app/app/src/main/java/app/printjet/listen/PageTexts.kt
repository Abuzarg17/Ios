package app.printjet.listen

import android.content.Context
import android.util.Log
import app.printjet.docscan.OcrScript
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.fit
import app.printjet.text.DocText
import app.printjet.text.OwnText
import app.printjet.text.TextPage
import app.printjet.text.TextSource
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Whether the page is a picture of text, so that the kind of writing matters. Null: it couldn't be read. */
internal fun TextPage?.isFromPicture(): Boolean = this == null || source != TextSource.SEEN || pictureRead != null || with(DocText) { !isEnough() }

/** The text of the pages of [reading], kept with [doc] (if there is one) page by page. */
internal class PageTexts(private val context: Context, private val reading: Reading, private val doc: Doc?) {

    private val library = Library.of(context)

    /**
     * The first [most] pages; null for one that couldn't be read. [anew]: pages that are pictures
     * are recognised again in the writing chosen now, also where a scan brings the text that was
     * once found on it. What can be seen as text on its page is right as it is.
     */
    suspend fun read(most: Int, anew: Boolean, onPage: (done: Int, of: Int) -> Unit): List<TextPage?> = withContext(Dispatchers.IO) {
        val before = doc?.let { DocText.layout(library, it) }?.takeIf { l -> l.any { !it?.text.isNullOrBlank() } }.orEmpty()
        if (anew) {
            val found = if (reading.kind == Kind.PDF) again(most, onPage) else DocText.pages(context, reading.file, OcrScript.wanted(context), most, onPage = onPage)
            // The old text only makes room for a whole new one. Later pages wait for theirs.
            if (found.none { it == null }) keep(found, before.map { p -> p.takeIf { !it.isFromPicture() } })
            found
        } else {
            val so = before.toMutableList()
            DocText.pages(context, reading.file, OcrScript.wanted(context), most, before, onPage) { n, page ->
                // Whoever stops here doesn't wait for this page the next time.
                while (so.size <= n) so += null
                so[n] = page
                keep(so, emptyList())
            }.also { keep(it, before) }
        }
    }

    /** With [rest] for the pages after them. A text without words isn't kept: it may be another writing. */
    private fun keep(pages: List<TextPage?>, rest: List<TextPage?>) {
        if (doc == null || pages.all { it?.text.isNullOrBlank() }) return
        val count = if (reading.paged) reading.pageCount else 1
        DocText.keepLayout(library, doc, List(maxOf(count, pages.size)) { pages.getOrNull(it) ?: rest.getOrNull(it) })
    }

    private suspend fun again(most: Int, onPage: (Int, Int) -> Unit): List<TextPage?> = withContext(Dispatchers.IO) {
        val own = OwnText.of(reading.file, most) { ensureActive() }
        val pages = own.toMutableList()
        val which = own.indices.filter { own[it].isFromPicture() }
        val reader = DocText.PageReader(OcrScript.wanted(context))
        var failed = 0
        PdfPictures.open(reading.file).use { pictures ->
            which.forEachIndexed { i, n ->
                ensureActive()
                onPage(i, which.size)
                pages[n] = try {
                    val found = reader.read(try { pictures.fit(n, DocText.EDGE) } catch (e: OutOfMemoryError) { pictures.fit(n, DocText.EDGE / 2) })
                    with(DocText) { own[n]?.takeIf { it.source == TextSource.SEEN }.orRead(found) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("PrintJet", "page ${n + 1} not read", e)
                    failed++
                    own[n]?.takeIf { it.pictureRead == false }
                }
            }
        }
        check(failed == 0 || failed < which.size) { DocText.NOT_READ }
        pages
    }
}
