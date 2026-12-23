package app.printjet.ai

import android.graphics.Bitmap
import app.printjet.scan.DocFilter
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.round

/** A picture as the AI gets it: the positions it gives are pixels of this [width] x [height]. */
class AiPicture(val attachment: Attachment, val width: Int, val height: Int)

object AiPictures {

    /**
     * Writes [page], upright, as a JPEG into [dir], no larger than the AI looks at: a larger one
     * would be shrunk on the server, and positions would no longer fit the picture sent.
     */
    fun of(page: ScanPage, dir: File, mode: DocFilter.Mode = DocFilter.Mode.ORIGINAL): AiPicture {
        return of(ScanImaging.render(page, EDGE, mode) ?: error("A picture can't be read."), dir)
    }

    /** The same for a picture that is in memory already; it is recycled. */
    fun of(full: Bitmap, dir: File): AiPicture {
        val (w, h) = size(full.width, full.height)
        val b = if (w == full.width && h == full.height) full else Bitmap.createScaledBitmap(full, w, h, true).also { full.recycle() }
        dir.mkdirs()
        val f = File.createTempFile("ai-", ".jpg", dir)
        // On a full phone it doesn't throw, it only says so: the AI would answer for a part of the picture.
        if (!FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }) {
            f.delete()
            error("The picture couldn't be prepared. The phone may be full.")
        }
        b.recycle()
        return AiPicture(Attachment(f, "image/jpeg"), w, h)
    }

    /** The largest size of the same shape the model takes as it is: 2576 pixels an edge, 4784 squares of 28 pixels. */
    internal fun size(width: Int, height: Int): Pair<Int, Int> {
        fun squares(n: Int) = ceil(n / 28.0).toInt()
        fun fits(w: Int, h: Int) = squares(w) * 28 <= EDGE && squares(h) * 28 <= EDGE && squares(w) * squares(h) <= 4784
        if (fits(width, height)) return width to height
        // Halves go to the even number, as on the server.
        fun of(n: Int, short: Int, long: Int) = round(n / (long.toDouble() / short)).toInt().coerceAtLeast(1)
        val long = maxOf(width, height)
        val short = minOf(width, height)
        var lo = 1
        var hi = long
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            if (fits(mid, of(mid, short, long))) lo = mid else hi = mid
        }
        val s = of(lo, short, long)
        return if (width >= height) lo to s else s to lo
    }

    private const val EDGE = 2576
}
