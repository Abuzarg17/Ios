package app.printjet.camera

import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import app.printjet.scan.Corners
import app.printjet.scan.PaperFinder
import java.nio.ByteBuffer

/** A small copy of one picture of the live camera: the part that is on the screen, upright, [argb] row by row. */
class LiveFrame(val argb: IntArray, val width: Int, val height: Int) {

    /** The paper in it, from 0 to 1 of its width and height: the same place on the screen and in the photo. */
    fun paper(): Corners? = PaperFinder.find(argb, width, height)?.let { c -> Corners.of(c.all.map { Offset(it.x / width, it.y / height) }) }

    companion object {
        /** Long enough to find a sheet, and small enough to do it several times a second. */
        const val EDGE = 320

        /**
         * From the RGBA bytes of a camera picture whose rows are [stride] bytes apart: [seen] of it,
         * turned to the right by [degrees]. Each point is the average of a square, at most [EDGE] long in all.
         */
        fun of(rgba: ByteBuffer, stride: Int, seen: Rect, degrees: Int, edge: Int = EDGE): LiveFrame {
            val step = ((maxOf(seen.width(), seen.height()) + edge - 1) / edge).coerceAtLeast(1)
            val w = seen.width() / step
            val h = seen.height() / step
            val out = IntArray(w * h)
            val row = ByteArray(w * step * 4)
            val sums = IntArray(w * 3)
            val sideways = degrees % 180 != 0
            val width = if (sideways) h else w
            for (y in 0 until h) {
                sums.fill(0)
                for (line in 0 until step) {
                    rgba.position((seen.top + y * step + line) * stride + seen.left * 4)
                    rgba.get(row)
                    var i = 0
                    for (x in 0 until w) for (n in 0 until step) {
                        for (c in 0..2) sums[x * 3 + c] += row[i + c].toInt() and 0xFF
                        i += 4
                    }
                }
                for (x in 0 until w) {
                    val all = step * step
                    val at = when (degrees) {
                        90 -> x * width + (h - 1 - y)
                        180 -> (h - 1 - y) * width + (w - 1 - x)
                        270 -> (w - 1 - x) * width + y
                        else -> y * width + x
                    }
                    out[at] = 0xFF shl 24 or (sums[x * 3] / all shl 16) or (sums[x * 3 + 1] / all shl 8) or sums[x * 3 + 2] / all
                }
            }
            return LiveFrame(out, width, if (sideways) w else h)
        }
    }
}

/**
 * These corners, from 0 to 1 of an upright photo, in the pixels of its file: [width] x [height],
 * which has to be turned to the right by [degrees] to stand upright. In the file's own order.
 */
fun Corners.inFile(width: Int, height: Int, degrees: Int): Corners {
    val points = all.map { p ->
        when (degrees.mod(360)) {
            90 -> Offset(p.y, 1 - p.x)
            180 -> Offset(1 - p.x, 1 - p.y)
            270 -> Offset(1 - p.y, p.x)
            else -> p
        }.let { Offset(it.x * width, it.y * height) }
    }
    val first = degrees.mod(360) / 90
    return Corners.of(List(4) { points[(it + first) % 4] })
}

/** From 0 to 1, in the pixels of a picture of [width] x [height]. */
fun Corners.inPixels(width: Float, height: Float): Corners = Corners.of(all.map { Offset(it.x * width, it.y * height) })
