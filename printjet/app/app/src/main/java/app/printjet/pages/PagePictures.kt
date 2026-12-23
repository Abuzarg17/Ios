package app.printjet.pages

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.util.Log
import android.util.LruCache
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pictures of pages as they will be: cut, turned and on their paper, without numbers and footer,
 * which the screen draws over them. One at a time; the last ones are kept.
 */
class PagePictures {

    private data class Key(val source: Part, val crop: Crop?, val turn: Int, val paper: Pair<Float, Float>?, val back: Background?, val edge: Int)

    private val lock = Mutex()
    private val open = LinkedHashMap<File, PdfPages>(8, 0.75f, true)
    private val kept = object : LruCache<Key, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap) = value.byteCount
    }

    private fun keyOf(page: EditPage, edge: Int) = Key(page.source, page.crop?.takeIf { it.flat == null }, page.turn, page.shown.takeIf { page.fit && page.size != null }, page.back, edge)

    /** [page] with a long edge of about [edge] pixels; one that is stretched to its paper still has its own shape. Null if it can't be drawn. */
    suspend fun of(page: EditPage, edge: Int): Bitmap? = lock.withLock {
        val key = keyOf(page, edge)
        kept.get(key) ?: withContext(Dispatchers.IO) { runCatching { draw(key) }.onFailure { Log.w("PrintJet", "page not drawn", it) }.getOrNull() }?.also { kept.put(key, it) }
    }

    /** Whether it is there already, without waiting. */
    fun ready(page: EditPage, edge: Int): Bitmap? = kept.get(keyOf(page, edge))

    private fun draw(key: Key): Bitmap {
        val pages = pagesOf(key.source.file)
        val crop = key.crop
        val long = if (crop == null) maxOf(key.source.width, key.source.height) else maxOf(crop.right - crop.left, crop.bottom - crop.top)
        val scale = minOf(key.edge / long, LARGEST / maxOf(key.source.width, key.source.height))
        val whole = pages.draw(key.source.index, scale)
        val turn = Matrix().apply { postRotate(key.turn.toFloat()) }
        val shown = if (crop == null && key.turn == 0) whole else {
            val x = ((crop?.left ?: 0f) * scale).roundToInt().coerceIn(0, whole.width - 1)
            val y = ((crop?.top ?: 0f) * scale).roundToInt().coerceIn(0, whole.height - 1)
            val w = (((crop?.right ?: key.source.width) * scale).roundToInt() - x).coerceIn(1, whole.width - x)
            val h = (((crop?.bottom ?: key.source.height) * scale).roundToInt() - y).coerceIn(1, whole.height - y)
            Bitmap.createBitmap(whole, x, y, w, h, turn, true).also { if (it !== whole) whole.recycle() }
        }
        if (key.back == null && key.paper == null) return shown
        val own = when {
            key.paper != null -> centred(shown, key.paper)
            shown.isMutable -> shown
            else -> shown.copy(Bitmap.Config.ARGB_8888, true).also { shown.recycle() }
        }
        val back = key.back ?: return own
        PagePapers.replaceWhite(own, back)
        return own
    }

    /** [picture] in the middle of white paper of this shape. */
    private fun centred(picture: Bitmap, paper: Pair<Float, Float>): Bitmap {
        val k = maxOf(picture.width / paper.first, picture.height / paper.second)
        val out = Bitmap.createBitmap((paper.first * k).roundToInt(), (paper.second * k).roundToInt(), Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.WHITE)
        Canvas(out).drawBitmap(picture, (out.width - picture.width) / 2f, (out.height - picture.height) / 2f, null)
        picture.recycle()
        return out
    }

    private fun pagesOf(file: File): PdfPages = open[file] ?: PdfPictures.open(file).also {
        open[file] = it
        if (open.size > FILES) open.entries.first().let { (oldest, pages) -> open.remove(oldest); runCatching { pages.close() } }
    }

    /** Lets go of every file. */
    suspend fun forget() = lock.withLock { clear() }

    /** The same without waiting, for the end: a page that is being drawn at this moment keeps its file. */
    fun drop() {
        if (lock.tryLock()) try { clear() } finally { lock.unlock() }
    }

    private fun clear() {
        open.values.forEach { runCatching { it.close() } }
        open.clear()
        kept.evictAll()
    }

    private companion object {
        const val FILES = 4
        const val LARGEST = 4000f
    }
}
