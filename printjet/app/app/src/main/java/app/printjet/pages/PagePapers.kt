package app.printjet.pages

import android.graphics.Bitmap
import android.graphics.Color
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** The papers behind a page, made here and not from pictures, and how they replace white. */
object PagePapers {

    /** What is brighter than this is paper; everything darker is writing and stays. */
    const val BRIGHT = 0.9f

    const val WIDTH = 620
    const val HEIGHT = 877

    private val made = ConcurrentHashMap<Background.Paper, Bitmap>()

    /** A sheet of [paper], [WIDTH] by [HEIGHT]. Off the main thread; it is made once and kept. */
    fun sheet(paper: Background.Paper): Bitmap = made.getOrPut(paper) {
        val look = LOOKS.getValue(paper)
        val random = Random(paper.ordinal + 7L)
        val clouds = listOf(Noise(random, 5), Noise(random, 11), Noise(random, 23))
        val pixels = IntArray(WIDTH * HEIGHT)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val u = x / WIDTH.toFloat()
            val v = y / HEIGHT.toFloat()
            val cloud = clouds[0].at(u, v) * 0.55f + clouds[1].at(u, v) * 0.3f + clouds[2].at(u, v) * 0.15f - 0.5f
            val grain = random.nextFloat() - 0.5f
            val fibre = if (look.fibre > 0 && y % 3 == 0) (random.nextFloat() - 0.5f) * look.fibre else 0f
            // Old paper is darker towards its edges; a book's page in the fold at the left.
            val rim = (hypot(abs(u - 0.5f) * 2, abs(v - 0.5f) * 2) - 0.75f).coerceAtLeast(0f) * look.rim
            val fold = (1 - u / 0.14f).coerceIn(0f, 1f).let { it * it } * look.fold
            val change = cloud * look.cloud + grain * look.grain + fibre - rim - fold
            fun part(c: Int) = (c + change * 255).roundToInt().coerceIn(0, 255)
            pixels[y * WIDTH + x] = Color.rgb(part(Color.red(look.color)), part(Color.green(look.color)), part(Color.blue(look.color)))
        }
        Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    }

    private class Look(val color: Int, val cloud: Float, val grain: Float, val fibre: Float = 0f, val rim: Float = 0f, val fold: Float = 0f)

    private val LOOKS = mapOf(
        Background.Paper.BOOK to Look(0xFFF3EBD9.toInt(), 0.03f, 0.02f, fold = 0.22f),
        Background.Paper.VINTAGE to Look(0xFFE4CD9E.toInt(), 0.11f, 0.05f, rim = 0.22f),
        Background.Paper.PAPER to Look(0xFFEDEDEA.toInt(), 0.03f, 0.06f, fibre = 0.05f),
        Background.Paper.BEIGE to Look(0xFFEEDFC4.toInt(), 0.03f, 0.03f),
        Background.Paper.WATERCOLOR to Look(0xFFD3E4EE.toInt(), 0.15f, 0.03f),
        Background.Paper.PINK to Look(0xFFF6D9DE.toInt(), 0.04f, 0.03f)
    )

    /** Soft hills between random points, [cells] of them across; 0 to 1. */
    private class Noise(random: Random, private val cells: Int) {
        private val points = FloatArray((cells + 2) * (cells * 2 + 2)) { random.nextFloat() }
        fun at(u: Float, v: Float): Float {
            val x = u * cells
            val y = v * cells * 1.4f
            val (i, j) = x.toInt() to y.toInt()
            fun soft(t: Float) = t * t * (3 - 2 * t)
            val (a, b) = soft(x - i) to soft(y - j)
            fun p(c: Int, r: Int) = points[(r * (cells + 2) + c).coerceAtMost(points.lastIndex)]
            return (p(i, j) * (1 - a) + p(i + 1, j) * a) * (1 - b) + (p(i, j + 1) * (1 - a) + p(i + 1, j + 1) * a) * b
        }
    }

    /** The part of a sheet that covers a page of [w] by [h]: how much it is scaled, and what is cut off on the left and at the top. */
    fun cover(w: Float, h: Float): Triple<Float, Float, Float> {
        val k = max(w / WIDTH, h / HEIGHT)
        return Triple(k, (WIDTH * k - w) / 2, (HEIGHT * k - h) / 2)
    }

    /** Puts [back] in the place of everything bright in [picture], which must be changeable. */
    fun replaceWhite(picture: Bitmap, back: Background) {
        val (w, h) = picture.width to picture.height
        val sheet = (back as? Background.Paper)?.let(::sheet)
        val plain = (back as? Background.Plain)?.color ?: 0
        val (k, left, top) = cover(w.toFloat(), h.toFloat())
        val row = IntArray(w)
        val paper = IntArray(WIDTH)
        for (y in 0 until h) {
            picture.getPixels(row, 0, w, 0, y, w, 1)
            sheet?.getPixels(paper, 0, WIDTH, 0, ((y + top) / k).toInt().coerceIn(0, HEIGHT - 1), WIDTH, 1)
            for (x in 0 until w) {
                val c = row[x]
                if (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c) > BRIGHT * 255) {
                    row[x] = if (sheet == null) plain else paper[((x + left) / k).toInt().coerceIn(0, WIDTH - 1)]
                }
            }
            picture.setPixels(row, 0, w, 0, y, w, 1)
        }
    }
}
