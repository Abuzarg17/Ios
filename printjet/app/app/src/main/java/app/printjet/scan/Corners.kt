package app.printjet.scan

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.roundToInt

/** The four corners of a sheet, a card or an exercise in a picture, in the picture's own pixels. */
data class Corners(val topLeft: Offset, val topRight: Offset, val bottomRight: Offset, val bottomLeft: Offset) {

    /** Clockwise from the left upper one. */
    val all: List<Offset> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /** The size it has once straightened: its longer edges, so nothing gets smaller. */
    val width: Float get() = max((topRight - topLeft).getDistance(), (bottomRight - bottomLeft).getDistance())
    val height: Float get() = max((bottomLeft - topLeft).getDistance(), (bottomRight - topRight).getDistance())

    fun scaled(by: Float) = of(all.map { it * by })

    /**
     * Whether it can be the outline of something flat: it doesn't cross itself or fold inwards, no
     * corner is almost a straight line, and neighbours are at least [apart] from each other.
     */
    fun isSound(apart: Float = 1f): Boolean = all.indices.all { i ->
        val a = all[(i + 3) % 4] - all[i]
        val b = all[(i + 1) % 4] - all[i]
        if (b.getDistance() < apart || a.getDistance() < apart) return false
        val turn = b.x * a.y - b.y * a.x
        val angle = Math.toDegrees(acos(((a.x * b.x + a.y * b.y) / (a.getDistance() * b.getDistance())).toDouble().coerceIn(-1.0, 1.0)))
        turn > 0 && angle <= MAX_ANGLE
    }

    companion object {
        private const val MAX_ANGLE = 165.0

        /** Four points, clockwise from the left upper one. */
        fun of(points: List<Offset>) = Corners(points[0], points[1], points[2], points[3])

        /** The whole picture. */
        fun all(width: Float, height: Float) = Corners(Offset.Zero, Offset(width, 0f), Offset(width, height), Offset(0f, height))
    }
}

/**
 * What lies between [corners], seen straight from above, as a new picture of [width] x [height]
 * pixels: a photo of a sheet becomes the sheet. The picture itself stays. Off the main thread.
 */
fun Bitmap.straightened(corners: Corners, width: Int = corners.width.roundToInt(), height: Int = corners.height.roundToInt()): Bitmap {
    val (w, h) = width.coerceAtLeast(1) to height.coerceAtLeast(1)
    val from = corners.all.flatMap { listOf(it.x, it.y) }.toFloatArray()
    val to = Corners.all(w.toFloat(), h.toFloat()).all.flatMap { listOf(it.x, it.y) }.toFloatArray()
    val matrix = Matrix()
    check(matrix.setPolyToPoly(from, 0, to, 0, 4)) { "The corners don't make a sheet." }
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(this, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)) }
}
