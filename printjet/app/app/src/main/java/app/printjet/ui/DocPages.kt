package app.printjet.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.util.Log
import android.util.LruCache
import android.util.SizeF
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.printjet.pdftools.PdfPages
import app.printjet.scan.ScanImaging
import java.io.Closeable
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A part of a page drawn for the size it has on the screen now; [place] is where it goes, in the page's points. */
class SharpPart(val picture: ImageBitmap, val place: Rect)

/**
 * The pages of an open document, to look at: their sizes in points, a picture of each for the
 * screen's width, and sharp parts when it is enlarged. Only the last few pictures are kept.
 * [most] is the largest scale at which there is more to see: a photo has only its own pixels.
 * [next] runs before each page is measured, and throws if nobody waits any more.
 */
@Stable
class DocPages(private val from: PdfPages, private val most: Float = Float.MAX_VALUE, next: () -> Unit = {}) : Closeable {

    val sizes: List<Size> = measured(next)
    val count: Int get() = sizes.size

    /** A page that can't be opened doesn't spoil the others: it gets the size of the one before it. */
    private fun measured(next: () -> Unit): List<Size> {
        var last = Size(595f, 842f)
        var problem: Exception? = null
        var good = 0
        val all = (0 until from.count).map {
            next()
            try {
                last = from.size(it).let { s -> Size(s.width.coerceAtLeast(1f), s.height.coerceAtLeast(1f)) }
                good++
            } catch (e: Exception) {
                problem = e
            }
            last
        }
        problem?.let { if (good == 0) throw it }
        return all
    }

    private val lock = Mutex()
    private var closed = false
    private val pictures = Pictures(PICTURES)
    private val small = Pictures(SMALL)

    /** The scale of the picture of a page that is [width] pixels wide on the screen. */
    private fun scale(page: Int, width: Int): Float = sizes[page].let { minOf(width / it.width, sqrt(PAGE_PIXELS / (it.width * it.height))) }

    /** What is there already. */
    fun kept(page: Int): ImageBitmap? = pictures.get(page)

    /** A page about [width] pixels wide; null if it can't be drawn. */
    suspend fun picture(page: Int, width: Int): ImageBitmap? = drawn(pictures, page, scale(page, width))

    /** A page for a grid. */
    suspend fun small(page: Int): ImageBitmap? = drawn(small, page, scale(page, SMALL_WIDTH))

    private suspend fun drawn(into: Pictures, page: Int, scale: Float): ImageBitmap? {
        fun ready() = into.get(page)?.takeIf { it.width >= minOf(scale, most) * sizes[page].width * 0.9f - 1 }
        return ready() ?: working { ready() ?: from.draw(page, scale).asImageBitmap().also { into.put(page, it) } }
    }

    /**
     * The [seen] part of a page (in its points) that stands on the screen at [scale]; null when
     * the picture of [width] pixels is as good.
     */
    suspend fun sharp(page: Int, seen: Rect, scale: Float, width: Int): SharpPart? {
        val size = sizes[page]
        val wanted = minOf(scale, most)
        if (seen.width <= 0f || seen.height <= 0f || wanted < scale(page, width) * 1.15f) return null
        val s = minOf(wanted, sqrt(PART_PIXELS / (seen.width * seen.height)))
        val (w, h) = (size.width * s).toInt() to (size.height * s).toInt()
        val left = (seen.left * s).toInt().coerceIn(0, maxOf(w - 1, 0))
        val top = (seen.top * s).toInt().coerceIn(0, maxOf(h - 1, 0))
        val right = (seen.right * s).roundToInt().coerceIn(left + 1, maxOf(w, left + 1))
        val bottom = (seen.bottom * s).roundToInt().coerceIn(top + 1, maxOf(h, top + 1))
        val picture = working { from.part(page, s, left, top, right - left, bottom - top) } ?: return null
        return SharpPart(picture.asImageBitmap(), Rect(left / s, top / s, right / s, bottom / s))
    }

    /** A page to read the text on; the caller recycles it. */
    internal suspend fun toRead(page: Int, edge: Int): Bitmap? = working { from.draw(page, edge / maxOf(sizes[page].width, sizes[page].height)) }

    /** One thing at a time, off the main thread. Who doesn't wait any more (the page was scrolled away) is left out. */
    private suspend fun <T> working(block: () -> T): T? = lock.withLock {
        if (closed) null else withContext(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "page not drawn", e)
                null
            } catch (e: OutOfMemoryError) {
                pictures.evictAll()
                small.evictAll()
                null
            }
        }
    }

    /** After the page that is being drawn, if any. */
    override fun close() {
        CoroutineScope(Dispatchers.IO).launch {
            lock.withLock {
                if (!closed) runCatching { from.close() }
                closed = true
                pictures.evictAll()
                small.evictAll()
            }
        }
    }

    private class Pictures(bytes: Int) : LruCache<Int, ImageBitmap>(bytes) {
        override fun sizeOf(key: Int, value: ImageBitmap) = value.width * value.height * 4
    }

    private companion object {
        /** A page's picture at most: a page that is very long is drawn sharp part by part. */
        const val PAGE_PIXELS = 3_000_000f
        const val PART_PIXELS = 6_000_000f
        const val SMALL_WIDTH = 260

        /** Bytes: about 6 pages, and about 50 small ones. */
        const val PICTURES = 40_000_000
        const val SMALL = 20_000_000
    }
}

/** A picture file as a document of one page; its points are its pixels, the right way up. It may get another name meanwhile: [where] it is now. */
class PicturePage(private val where: () -> File) : PdfPages {

    private val file get() = where()

    private val turn = ScanImaging.exifRotation(file)
    private val raw = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }

    init {
        check(raw.outWidth > 0 && raw.outHeight > 0) { "This picture is damaged, or of a kind this phone can't show." }
    }

    @Suppress("DEPRECATION") // The new one needs Android 12.
    private val parts = lazy { BitmapRegionDecoder.newInstance(file.path, false) }

    override val count get() = 1

    override fun size(page: Int) = if (turn % 180 == 0) SizeF(raw.outWidth.toFloat(), raw.outHeight.toFloat()) else SizeF(raw.outHeight.toFloat(), raw.outWidth.toFloat())

    override fun draw(page: Int, scale: Float): Bitmap =
        checkNotNull(ScanImaging.decodeUpright(file, (maxOf(raw.outWidth, raw.outHeight) * scale).roundToInt().coerceAtLeast(1))) { "unreadable" }

    override fun part(page: Int, scale: Float, left: Int, top: Int, width: Int, height: Int): Bitmap {
        val (w, h) = raw.outWidth to raw.outHeight
        fun Int.own() = (this / scale).roundToInt()
        val seen = android.graphics.Rect(left.own(), top.own(), (left + width).own(), (top + height).own())
        val there = inFile(seen, turn, w, h)
        check(there.intersect(0, 0, w, h)) { "nothing there" }
        val less = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((1 / scale).toInt().coerceAtLeast(1)) }
        val cut = checkNotNull(parts.value.decodeRegion(there, less)) { "unreadable" }
        if (turn == 0) return cut
        return Bitmap.createBitmap(cut, 0, 0, cut.width, cut.height, Matrix().apply { postRotate(turn.toFloat()) }, true)
    }

    override fun close() {
        if (parts.isInitialized()) parts.value.recycle()
    }
}

/** Where a part of the upright picture is in the file, whose [w] x [h] pixels are shown turned clockwise by [turn]. */
internal fun inFile(seen: android.graphics.Rect, turn: Int, w: Int, h: Int): android.graphics.Rect = when (turn) {
    90 -> android.graphics.Rect(seen.top, h - seen.right, seen.bottom, h - seen.left)
    180 -> android.graphics.Rect(w - seen.right, h - seen.bottom, w - seen.left, h - seen.top)
    270 -> android.graphics.Rect(w - seen.bottom, seen.left, w - seen.top, seen.right)
    else -> android.graphics.Rect(seen)
}

internal fun Rect.scaled(scale: Float) = Rect(left * scale, top * scale, right * scale, bottom * scale)

/** How far a point is from a rectangle; 0 inside it. */
internal fun Rect.away(p: Offset): Float =
    Offset(maxOf(left - p.x, 0f, p.x - right), maxOf(top - p.y, 0f, p.y - bottom)).getDistance()
