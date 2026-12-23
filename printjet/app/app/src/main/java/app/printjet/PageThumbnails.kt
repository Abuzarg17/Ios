package app.printjet

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Small pictures of the open document's pages for the page picker (the strip under the preview,
 * its grid and the Pages sheet). Each is drawn on [dispatcher], never on the main thread, at the
 * size it is shown, and kept in an LruCache by page and size within [maxBytes], so scrolling back
 * is instant and hundreds of pages or 48 MP photos stay light. A request whose page scrolls away
 * before its turn is dropped without drawing anything.
 *
 * Only pages of the document [show] names are kept: the cache is emptied when another document
 * opens, and a screen still sliding away with the old one can't fill it again.
 */
class PageThumbnails(
    private val dispatcher: CoroutineDispatcher,
    maxBytes: Int = defaultBytes(),
    private val draw: (PrintDocument, page: Int, edge: Int) -> Bitmap = { doc, page, edge -> doc.thumbnail(page, edge) }
) {
    private data class Key(val doc: PrintDocument, val page: Int, val edge: Int)

    private val cache = object : LruCache<Key, ImageBitmap>(maxBytes) {
        override fun sizeOf(key: Key, value: ImageBitmap) = value.asAndroidBitmap().byteCount
    }

    @Volatile
    private var current: PrintDocument? = null

    /** The document on screen now (null when none): the pictures of any other are let go. */
    fun show(doc: PrintDocument?) {
        if (doc === current) return
        current = doc
        cache.evictAll()
    }

    /** The page's picture if it was drawn already, so it shows at once. */
    fun cached(doc: PrintDocument, page: Int, edge: Int): ImageBitmap? = cache.get(Key(doc, page, edge))

    /**
     * The page with its long edge [edge] pixels, from the cache or drawn on [dispatcher]. Null
     * when it can't be drawn (the document was closed, or the page is broken).
     */
    suspend fun load(doc: PrintDocument, page: Int, edge: Int): ImageBitmap? {
        val key = Key(doc, page, edge)
        cache.get(key)?.let { return it }
        return withContext(dispatcher) {
            // Scrolled away while waiting for its turn: nothing to draw.
            ensureActive()
            cache.get(key) ?: runCatching { fit(draw(doc, page, edge), edge).asImageBitmap() }.getOrNull()
                ?.also { if (doc === current) cache.put(key, it) }
        }
    }

    /** How many pictures are kept, for tests. */
    internal val size: Int get() = cache.snapshot().size

    companion object {
        /** An eighth of the app's memory, at most 48 MB: about 250 strip pictures of A4 pages. */
        fun defaultBytes(): Int = (Runtime.getRuntime().maxMemory() / 8).coerceIn(4L shl 20, 48L shl 20).toInt()

        /**
         * [b] with its long edge at most a quarter over [edge]: pictures decode at a power-of-two
         * scale, up to twice the size asked, and the cache keeps them at the size shown.
         */
        internal fun fit(b: Bitmap, edge: Int): Bitmap {
            val long = maxOf(b.width, b.height)
            if (long <= edge + edge / 4) return b
            val k = edge.toDouble() / long
            val out = Bitmap.createScaledBitmap(b, (b.width * k).roundToInt().coerceAtLeast(1), (b.height * k).roundToInt().coerceAtLeast(1), true)
            if (out !== b) b.recycle()
            return out
        }
    }
}
