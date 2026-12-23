package app.printjet.imports

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter
import app.printjet.scan.PaperFinder
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.sign.SignatureFinder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The sheet of paper in a photo that is brought in, so that it comes in cut out and straight, as
 * from the scanner. Nobody looks at the crop here, unlike there, so it has to be sure.
 */
internal object Sheet {

    /** Its corners in the pixels of [page]'s file, or null: then the picture stays whole. Blocking. */
    fun find(page: ScanPage): Corners? {
        val (width, _) = ScanImaging.sizeOf(page.file) ?: return null
        val small = ScanImaging.decodeSampled(page.file, EDGE) ?: return null
        return try {
            PaperFinder.find(small)?.takeIf { isSheet(small, it) }?.scaled(width.toFloat() / small.width)
        } finally {
            small.recycle()
        }
    }

    internal fun isSheet(photo: Bitmap, corners: Corners): Boolean =
        !isDrawn(corners) && SignatureFinder.isPaper(photo, corners) && isPale(photo, corners)

    /** Exactly straight sides are those of a window or a card in a screenshot; nobody holds a phone like that. */
    private fun isDrawn(c: Corners): Boolean = c.all.indices.all { i ->
        val side = c.all[(i + 1) % 4] - c.all[i]
        min(abs(side.x), abs(side.y)) < 1.5f
    }

    /** Paper has hardly any colour, and is lighter than what it lies on: a rug or a table top isn't. */
    private fun isPale(photo: Bitmap, c: Corners): Boolean {
        val middle = c.all.reduce(Offset::plus) / 4f
        /** Points on the outline drawn smaller or larger by [by], as far as they are in the photo. */
        fun around(by: Float) = c.all.indices.flatMap { i ->
            (0 until STEPS).map { n -> middle + (c.all[i] + (c.all[(i + 1) % 4] - c.all[i]) * (n / STEPS.toFloat()) - middle) * by }
        }.filter { it.x >= 0 && it.y >= 0 && it.x < photo.width && it.y < photo.height }.map { photo.getPixel(it.x.toInt(), it.y.toInt()) }

        fun median(v: List<Int>) = v.sorted()[v.size / 2]
        val inside = listOf(0.3f, 0.5f, 0.7f, 0.9f).flatMap(::around)
        val rgb = listOf(median(inside.map(Color::red)), median(inside.map(Color::green)), median(inside.map(Color::blue)))
        if (rgb.max() - rgb.min() > max(1, rgb.max()) * MOST_COLOUR) return false
        val outside = around(1.06f)
        return outside.size < STEPS || median(inside.map(DocFilter::luma)) > median(outside.map(DocFilter::luma))
    }

    private const val EDGE = 1000
    private const val STEPS = 24

    /** White paper under a warm lamp stays below it, wood is above. */
    private const val MOST_COLOUR = 0.35f
}
