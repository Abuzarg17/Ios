package app.printjet.measure

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import app.printjet.scan.Corners
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** A place on the measured surface, in metres from the left upper corner of the known thing. */
data class Place(val x: Double, val y: Double) {
    fun to(other: Place): Double = hypot(other.x - x, other.y - y)
}

/** What lies in the photo to measure by: something flat with four corners, of known size in metres. */
data class Known(val kind: Kind, val short: Double, val long: Double) {

    enum class Kind(val title: String, /** For "the corners of …". */ val noun: String) {
        A4("A4", "the sheet"), LETTER("Letter", "the sheet"), CARD("Bank card", "the card"), OWN("Own size", "the thing")
    }

    companion object {
        /** A side of an own size must be between a millimetre and what can be measured at all. */
        val SIDES = 0.001..Outline.MOST

        val A4 = Known(Kind.A4, 0.210, 0.297)
        val LETTER = Known(Kind.LETTER, 0.2159, 0.2794)

        /** ISO 7810 ID-1: every bank card, and most driving licences and ID cards. */
        val CARD = Known(Kind.CARD, 0.05398, 0.0856)

        fun own(a: Double, b: Double) = Known(Kind.OWN, minOf(a, b), maxOf(a, b))
    }
}

/**
 * The flat surface a photo shows, found from something on it of known size: [corners] are where
 * its corners are in the photo, [width] is the length of its upper and lower edge in metres and
 * [height] that of the others. A photo of a flat surface shows it in perspective, and four points
 * settle that completely, so every place on the same surface can be measured however the camera
 * was held.
 */
class Plane(corners: Corners, width: Double, height: Double) {

    /** From metres to the photo, row by row; [back] is its inverse. */
    private val forth: DoubleArray
    private val back: DoubleArray

    init {
        val square = squareTo(corners)
        forth = DoubleArray(9) { i -> square[i] / when (i % 3) { 0 -> width; 1 -> height; else -> 1.0 } }
        val m = forth
        val inverse = doubleArrayOf(
            m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4],
            m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5],
            m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3]
        )
        // So that everything on the near side of the horizon has a positive third coordinate.
        val c = corners.topLeft
        val sign = if (inverse[6] * c.x + inverse[7] * c.y + inverse[8] < 0) -1 else 1
        back = DoubleArray(9) { inverse[it] * sign }
    }

    /** What is seen at [p] in the photo; null at the horizon and above it, where the surface isn't. */
    fun at(p: Offset): Place? {
        val (x, y, w) = back * Triple(p.x.toDouble(), p.y.toDouble(), 1.0)
        return if (w <= 0) null else Place(x / w, y / w).takeIf { it.x.isFinite() && it.y.isFinite() }
    }

    /** Where [p] is in the photo. */
    fun toPhoto(p: Place): Offset {
        val (x, y, w) = forth * Triple(p.x, p.y, 1.0)
        return Offset((x / w).toFloat(), (y / w).toFloat())
    }

    private operator fun DoubleArray.times(v: Triple<Double, Double, Double>) = Triple(
        this[0] * v.first + this[1] * v.second + this[2] * v.third,
        this[3] * v.first + this[4] * v.second + this[5] * v.third,
        this[6] * v.first + this[7] * v.second + this[8] * v.third
    )

    companion object {
        /** The perspective that puts the corners of a square of side 1 onto [corners]. */
        private fun squareTo(corners: Corners): DoubleArray {
            val (x, y) = corners.all.map { it.x.toDouble() } to corners.all.map { it.y.toDouble() }
            val (ax, ay) = x[1] - x[2] to y[1] - y[2]
            val (bx, by) = x[3] - x[2] to y[3] - y[2]
            val (sx, sy) = x[0] - x[1] + x[2] - x[3] to y[0] - y[1] + y[2] - y[3]
            val d = ax * by - bx * ay
            val g = (sx * by - bx * sy) / d
            val h = (ax * sy - sx * ay) / d
            return doubleArrayOf(
                x[1] - x[0] + g * x[1], x[3] - x[0] + h * x[3], x[0],
                y[1] - y[0] + g * y[1], y[3] - y[0] + h * y[3], y[0],
                g, h, 1.0
            )
        }

        /**
         * How wide the thing between [corners] is for its height, as far as a photo tells: what
         * leans away looks shorter, and how much depends on the photo's [lens] (see [lens]).
         */
        fun shape(corners: Corners, photo: Size, lens: Float): Double {
            val middle = Offset(photo.width / 2, photo.height / 2)
            val m = squareTo(Corners.of(corners.all.map { it - middle }))
            val far = lens.toDouble() * max(photo.width, photo.height)
            fun side(i: Int) = sqrt((m[i] * m[i] + m[i + 3] * m[i + 3]) / (far * far) + m[i + 6] * m[i + 6])
            return side(0) / side(1)
        }

        /**
         * The focal length for a longer side of 1, from what it would be on 35 mm film: cameras
         * write that into their photos. Without it, that of a phone's main camera.
         */
        fun lens(film: Int?, photo: Size): Float =
            (film?.takeIf { it > 0 } ?: MAIN_CAMERA) / FILM_DIAGONAL * hypot(photo.width, photo.height) / max(photo.width, photo.height)

        private const val MAIN_CAMERA = 26
        private const val FILM_DIAGONAL = 43.27f
    }
}

/** Whether [corners] in a photo look like [known] at all, lying across or upright; only what is far off isn't. */
fun Known.fits(corners: Corners, photo: Size, lens: Float): Boolean {
    val seen = Plane.shape(corners, photo, lens).let { max(it, 1 / it) }
    return abs(seen / (long / short) - 1) < 0.25
}
