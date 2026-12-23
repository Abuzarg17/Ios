package app.printjet.scan

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** A picture's pixels (ARGB) by rows: a Bitmap, or a plain array in tests. Rows may be asked for from several threads. */
interface Pixels {
    val width: Int
    val height: Int
    fun read(y: Int, rows: Int, into: IntArray)
    fun write(y: Int, rows: Int, from: IntArray)
}

/** How a page looks: a filter and its strength. [texture] is the paper of OFFICE. */
data class Look(val mode: DocFilter.Mode, val strength: Int = START, val texture: Int = 0) {
    /** Leaves the picture as it is. */
    val isPlain: Boolean get() = mode == DocFilter.Mode.ORIGINAL && strength <= 0

    companion object {
        /** Where every filter's slider starts. */
        const val START = 50

        /** The picture as it is. */
        val PLAIN = Look(DocFilter.Mode.ORIGINAL, 0)
    }
}

/**
 * The filters of scanned pages, in plain pixel code. [apply] works through the picture in bands
 * of rows on all of the phone's cores, so a 12-megapixel page needs no second copy in the heap.
 *
 * Those that make paper white (black & white, greyscale, clear, office) first divide by the
 * paper's own brightness at each place (see [Light]), so shadows and uneven light go while text
 * stays dark compared with the paper next to it.
 */
object DocFilter {

    /** In the order they are offered. */
    enum class Mode(val label: String) {
        ORIGINAL("Original"),
        BLACK_WHITE("B/W"),
        /** Decided for each page: a page with colours is ORIGINAL, any other BLACK_WHITE. */
        AUTO("Auto colour"),
        CLEAR("Clear"),
        BRIGHT("Bright"),
        GREY("Greyscale"),
        OFFICE("Office")
    }

    fun luma(argb: Int): Int = (299 * (argb shr 16 and 0xFF) + 587 * (argb shr 8 and 0xFF) + 114 * (argb and 0xFF) + 500) / 1000

    /** Whether anything on the page has a colour of its own, whatever the light: a stamp or a picture, not a line in blue ink. */
    fun isColourful(small: Small): Boolean {
        val paper = small.paper()
        val coloured = small.argb.count { p ->
            val r = min(1f, (p shr 16 and 0xFF) / paper[0])
            val g = min(1f, (p shr 8 and 0xFF) / paper[1])
            val b = min(1f, (p and 0xFF) / paper[2])
            max(r, max(g, b)) - min(r, min(g, b)) > 0.22f
        }
        return coloured > small.argb.size * 0.015f
    }

    /** Writes [from] into [to], of the same size, with the clean-up and the filter. AUTO decides by the picture itself. */
    fun apply(from: Pixels, to: Pixels, look: Look, fixes: Set<Fix> = emptySet()) {
        val small = Small.of(from)
        val mode = if (look.mode != Mode.AUTO) look.mode else if (isColourful(small)) Mode.ORIGINAL else Mode.BLACK_WHITE
        val patch = Patch.of(small, fixes)
        val light = Light.of(small, patch?.mask)
        val w = from.width
        val h = from.height
        val t = look.strength.coerceIn(0, 100) / 100f
        val deblur = Fix.SHARPEN in fixes
        val amount = (if (mode == Mode.BLACK_WHITE || mode == Mode.GREY || mode == Mode.ORIGINAL) t else 0f) + if (deblur) DEBLUR else 0f
        // The same in a small preview as in the full page: a wider brush on more pixels.
        val reach = if (amount == 0f) 0 else (max(w, h) / if (deblur) 425f else 1400f).roundToInt().coerceIn(1, 9)
        val evened = Fix.LIGHT in fixes
        val curve = curve(mode, t, look.strength)
        val colour = if (mode == Mode.ORIGINAL) 1f + 0.15f * t else 1f
        val plain = mode == Mode.ORIGINAL && look.strength <= 0
        val texture = if (mode == Mode.OFFICE) Texture.of(look.texture) else null

        inBands(h) { top, bottom ->
            val first = max(0, top - reach)
            val rows = min(h, bottom + reach) - first
            val band = IntArray(rows * w)
            from.read(first, rows, band)
            patch?.cover(band, first, rows, w, h)
            val sharper = if (reach > 0) sharpening(band, first, rows, top, bottom, w, reach, amount, if (deblur) 3 else 1) else null
            val out = IntArray((bottom - top) * w)
            val lr = FloatArray(w)
            val lg = FloatArray(w)
            val lb = FloatArray(w)
            val sheet = if (texture != null) FloatArray(w) else null
            for (y in top until bottom) {
                light.row(y, w, h, lr, lg, lb)
                texture?.row(y, w, h, sheet!!)
                val src = (y - first) * w
                val dst = (y - top) * w
                for (x in 0 until w) {
                    val p = band[src + x]
                    val more = sharper?.get(dst + x)?.toInt() ?: 0
                    var r = ((p shr 16 and 0xFF) + more).toFloat()
                    var g = ((p shr 8 and 0xFF) + more).toFloat()
                    var b = ((p and 0xFF) + more).toFloat()
                    // How bright paper is here once the light is evened out, or as it is.
                    var paper = 0.299f * lr[x] + 0.587f * lg[x] + 0.114f * lb[x]
                    if (evened) {
                        r *= min(WHITE / lr[x], MOST_LIGHT)
                        g *= min(WHITE / lg[x], MOST_LIGHT)
                        b *= min(WHITE / lb[x], MOST_LIGHT)
                        paper = min(WHITE, paper * MOST_LIGHT)
                    }
                    out[dst + x] = when (mode) {
                        Mode.BLACK_WHITE -> grey(curve[index((0.299f * r + 0.587f * g + 0.114f * b) * 255f / paper)])
                        Mode.GREY -> grey(curve[index((0.299f * r + 0.587f * g + 0.114f * b) * min(255f / paper, MOST_GAIN))])
                        Mode.CLEAR, Mode.OFFICE -> {
                            val gain = min(255f / paper, MOST_GAIN)
                            r *= gain; g *= gain; b *= gain
                            // From a light grey on it is paper.
                            val white = ((0.299f * r + 0.587f * g + 0.114f * b - NEARLY) / (PAPER - NEARLY)).coerceIn(0f, 1f)
                            val on = sheet?.get(x) ?: 1f
                            fun one(c: Float) = (curve[index(c + (255f - c) * white)] * on).toInt()
                            rgb(one(r), one(g), one(b))
                        }
                        Mode.BRIGHT -> rgb(curve[index(r)], curve[index(g)], curve[index(b)])
                        else -> if (plain) rgb(index(r), index(g), index(b)) else {
                            val grey = 0.299f * r + 0.587f * g + 0.114f * b
                            fun one(c: Float) = curve[index(grey + (c - grey) * colour)]
                            rgb(one(r), one(g), one(b))
                        }
                    }
                }
            }
            to.write(top, bottom - top, out)
        }
    }

    /** What becomes of each brightness: 0..255 in, 0..255 out. */
    internal fun curve(mode: Mode, t: Float, strength: Int): IntArray = IntArray(256) { i ->
        val v = i / 255f
        val out = when (mode) {
            // Higher: darker, more ink.
            Mode.BLACK_WHITE -> (v - (0.7f + 0.1f * t)) / 0.15f
            // Turned about a light grey, so that a faint pencil doesn't fade into the paper.
            Mode.GREY -> (v - 0.75f) * (0.5f + 2.5f * t) + 0.75f
            // 100: unchanged, 50: squared; from 10 down there is only black and white.
            Mode.CLEAR, Mode.OFFICE -> v.pow(100f / max(strength, 10))
            // From 20 on in steps, each as strong as the one before.
            Mode.BRIGHT -> if (strength < 20) v else (0..min(4, strength / 20)).fold(v) { c, _ -> steep(c) }
            else -> {
                val high = max(0f, t * 2 - 1)
                val c = v + 0.5f * t * (steep(v) - v)
                (c - 0.5f) * (1 + 0.1f * high) + 0.5f + 0.15f * high
            }
        }
        (out.coerceIn(0f, 1f) * 255f).roundToInt()
    }

    private fun steep(v: Float) = v * v * (3 - 2 * v)

    /**
     * How much brighter or darker each pixel gets so that edges are crisper: its difference from
     * the blurred picture. Differences up to [quiet] are the camera's noise and stay out.
     */
    private fun sharpening(band: IntArray, first: Int, rows: Int, top: Int, bottom: Int, w: Int, reach: Int, amount: Float, quiet: Int): ShortArray {
        val grey = IntArray(rows * w) { luma(band[it]) }
        val brush = brush(reach)
        val whole = brush.sum().let { it * it }
        val out = ShortArray((bottom - top) * w)
        val column = IntArray(w)
        for (y in top until bottom) {
            column.fill(0)
            for (d in -reach..reach) {
                val row = (y + d - first).coerceIn(0, rows - 1) * w
                val k = brush[d + reach]
                for (x in 0 until w) column[x] += grey[row + x] * k
            }
            val here = (y - first) * w
            val to = (y - top) * w
            for (x in 0 until w) {
                var sum = 0
                if (x >= reach && x < w - reach) for (d in -reach..reach) sum += column[x + d] * brush[d + reach]
                else for (d in -reach..reach) sum += column[(x + d).coerceIn(0, w - 1)] * brush[d + reach]
                val far = grey[here + x] - (sum + whole / 2) / whole
                val clear = if (abs(far) <= quiet) 0 else if (far > 0) far - quiet else far + quiet
                out[to + x] = (clear * amount).toInt().toShort()
            }
        }
        return out
    }

    /** The weights of a soft round brush, from -[reach] to [reach]. */
    private fun brush(reach: Int) = IntArray(2 * reach + 1) { i -> (100 * exp(-2f * (i - reach) * (i - reach) / (reach * reach))).roundToInt().coerceAtLeast(1) }

    private fun index(v: Float): Int = if (v <= 0f) 0 else if (v >= 255f) 255 else (v + 0.5f).toInt()
    private fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun grey(v: Int): Int = rgb(v, v, v)

    /** Paper of this brightness and more becomes pure white in CLEAR; it starts at [NEARLY]. */
    private const val PAPER = 225f
    private const val NEARLY = 200f
    private const val WHITE = 246f
    private const val MOST_LIGHT = 4f
    private const val MOST_GAIN = 3.5f
    private const val DEBLUR = 2.5f
}

/** Calls [work] with the first and the end row of bands that together cover [height], on several threads; waits for all. */
internal fun inBands(height: Int, work: (top: Int, bottom: Int) -> Unit) {
    val rows = 48
    IntStream.range(0, (height + rows - 1) / rows).parallel().forEach { work(it * rows, min(height, (it + 1) * rows)) }
}

/** A small copy of a picture, each pixel the mean of [cell] x [cell]: enough to judge light and colours. */
class Small(val width: Int, val height: Int, val argb: IntArray, val cell: Int) {

    /** The paper's own colour, r, g and b: what a tenth of the picture is brighter than. */
    fun paper(): FloatArray = FloatArray(3) { c ->
        val counts = IntArray(256)
        argb.forEach { counts[it shr (16 - 8 * c) and 0xFF]++ }
        var left = argb.size / 10
        var v = 255
        while (v > 1 && left >= counts[v]) left -= counts[v--]
        v.toFloat()
    }

    companion object {
        private const val EDGE = 400

        fun of(p: Pixels): Small {
            val cell = max(1, (max(p.width, p.height) + EDGE - 1) / EDGE)
            val w = (p.width + cell - 1) / cell
            val h = (p.height + cell - 1) / cell
            val out = IntArray(w * h)
            IntStream.range(0, h).parallel().forEach { sy ->
                val y = sy * cell
                val rows = min(cell, p.height - y)
                val band = IntArray(rows * p.width)
                p.read(y, rows, band)
                for (sx in 0 until w) {
                    val x = sx * cell
                    val columns = min(cell, p.width - x)
                    var r = 0
                    var g = 0
                    var b = 0
                    for (dy in 0 until rows) for (dx in 0 until columns) {
                        val c = band[dy * p.width + x + dx]
                        r += c shr 16 and 0xFF
                        g += c shr 8 and 0xFF
                        b += c and 0xFF
                    }
                    val n = rows * columns
                    out[sy * w + sx] = (0xFF shl 24) or (r / n shl 16) or (g / n shl 8) or (b / n)
                }
            }
            return Small(w, h, out, cell)
        }
    }
}

/**
 * How bright, and in which colour, bare paper is at each place of a page: the brightest spot of
 * small blocks; what is dark and narrower than [REACH] blocks to each side (letters) is closed
 * from around it, which leaves a shadow's soft edge where it is; then smoothed, and read back
 * between the blocks. Things with a colour of their own are never taken for paper.
 */
internal class Light private constructor(private val gw: Int, private val gh: Int, private val step: Float, private val grid: Array<FloatArray>) {

    /** The lightest and darkest part of the paper, without the outermost tenth of each. */
    fun range(): Pair<Float, Float> {
        val all = FloatArray(gw * gh) { 0.299f * grid[0][it] + 0.587f * grid[1][it] + 0.114f * grid[2][it] }.sorted()
        return all[all.size / 10] to all[all.size * 9 / 10]
    }

    /** Along row [y] of the full picture of [w] x [h]. */
    fun row(y: Int, w: Int, h: Int, r: FloatArray, g: FloatArray, b: FloatArray) {
        val fy = ((y + 0.5f) / step - 0.5f).coerceIn(0f, gh - 1f)
        val y0 = fy.toInt()
        val y1 = min(y0 + 1, gh - 1)
        val ty = fy - y0
        for (c in 0..2) {
            val from = grid[c]
            val to = if (c == 0) r else if (c == 1) g else b
            for (x in 0 until w) {
                val fx = ((x + 0.5f) / step - 0.5f).coerceIn(0f, gw - 1f)
                val x0 = fx.toInt()
                val x1 = min(x0 + 1, gw - 1)
                val tx = fx - x0
                val top = from[y0 * gw + x0] * (1 - tx) + from[y0 * gw + x1] * tx
                val bottom = from[y1 * gw + x0] * (1 - tx) + from[y1 * gw + x1] * tx
                to[x] = max(1f, top * (1 - ty) + bottom * ty)
            }
        }
    }

    companion object {
        private const val REACH = 3
        private const val PICTURE = 4

        /** [without] marks pixels of the small copy that aren't paper (a finger): the light there is taken from around. */
        fun of(small: Small, without: BooleanArray? = null): Light {
            val paper = small.paper()
            val block = max(2, min(small.width, small.height) / 90)
            val gw = (small.width + block - 1) / block
            val gh = (small.height + block - 1) / block
            val most = IntArray(gw * gh) { -1 }
            val best = IntArray(gw * gh)
            fun look(at: (Int) -> Boolean) {
                for (y in 0 until small.height) for (x in 0 until small.width) {
                    val i = y * small.width + x
                    if (!at(i)) continue
                    val v = DocFilter.luma(small.argb[i])
                    val to = y / block * gw + x / block
                    if (v > most[to]) { most[to] = v; best[to] = small.argb[i] }
                }
            }
            look { without?.get(it) != true && !coloured(small.argb[it], paper) }
            if (most.all { it < 0 }) look { true }
            // A pale band inside a colour picture is no paper either.
            var bare = BooleanArray(gw * gh) { most[it] < 0 }
            repeat(PICTURE) { bare = BooleanArray(gw * gh) { i -> var any = false; around(i, gw, gh) { n -> any = any || bare[n] }; any } }
            repeat(PICTURE) { bare = BooleanArray(gw * gh) { i -> var all = true; around(i, gw, gh) { n -> all = all && bare[n] }; all } }
            if (bare.any { !it }) for (i in bare.indices) if (bare[i]) most[i] = -1
            // Blocks without any paper take what is next to them, from the outside in.
            while (most.any { it < 0 }) {
                val before = most.copyOf()
                val colours = best.copyOf()
                for (i in before.indices) if (before[i] < 0) {
                    val sum = IntArray(3)
                    var n = 0
                    around(i, gw, gh) { if (before[it] >= 0) { n++; for (c in 0..2) sum[c] += colours[it] shr (16 - 8 * c) and 0xFF } }
                    if (n > 0) {
                        best[i] = (0xFF shl 24) or (sum[0] / n shl 16) or (sum[1] / n shl 8) or (sum[2] / n)
                        most[i] = DocFilter.luma(best[i])
                    }
                }
            }
            var order = IntArray(gw * gh) { it }
            repeat(REACH) { order = pick(order, gw, gh) { a, b -> most[a] > most[b] } }
            repeat(REACH) { order = pick(order, gw, gh) { a, b -> most[a] < most[b] } }
            val grid = Array(3) { c -> smooth(smooth(FloatArray(gw * gh) { (best[order[it]] shr (16 - 8 * c) and 0xFF).toFloat() }, gw, gh), gw, gh) }
            return Light(gw, gh, (block * small.cell).toFloat(), grid)
        }

        /** Another colour than the paper's, whatever the light on it. */
        private fun coloured(p: Int, paper: FloatArray): Boolean {
            val r = (p shr 16 and 0xFF) / paper[0]
            val g = (p shr 8 and 0xFF) / paper[1]
            val b = (p and 0xFF) / paper[2]
            val high = max(r, max(g, b))
            return high - min(r, min(g, b)) > 0.18f * high
        }

        private inline fun pick(from: IntArray, w: Int, h: Int, better: (Int, Int) -> Boolean) = IntArray(from.size) { i ->
            var at = from[i]
            around(i, w, h) { n -> if (better(from[n], at)) at = from[n] }
            at
        }

        private inline fun around(i: Int, w: Int, h: Int, each: (Int) -> Unit) {
            for (dy in -1..1) for (dx in -1..1) each((i / w + dy).coerceIn(0, h - 1) * w + (i % w + dx).coerceIn(0, w - 1))
        }

        private fun smooth(from: FloatArray, w: Int, h: Int) = FloatArray(w * h) { i ->
            var sum = 0f
            around(i, w, h) { sum += from[it] }
            sum / 9
        }
    }
}

/** The paper of the OFFICE filter, as what is left of the light at each place; the same for a page of any size. */
internal class Texture private constructor(private val at: FloatArray) {

    fun row(y: Int, w: Int, h: Int, out: FloatArray) {
        val fy = (y + 0.5f) / h * (H - 1)
        val y0 = fy.toInt()
        val ty = fy - y0
        for (x in 0 until w) {
            val fx = (x + 0.5f) / w * (W - 1)
            val x0 = fx.toInt()
            val tx = fx - x0
            val i = y0 * W + x0
            out[x] = (at[i] * (1 - tx) + at[i + 1] * tx) * (1 - ty) + (at[i + W] * (1 - tx) + at[i + W + 1] * tx) * ty
        }
    }

    companion object {
        private const val W = 500
        private const val H = 700

        /** Stripes, grain, creases, or darker margins. */
        const val COUNT = 4
        private val made = arrayOfNulls<Texture>(COUNT)

        @Synchronized
        fun of(kind: Int): Texture = kind.mod(COUNT).let { k -> made[k] ?: Texture(draw(k)).also { made[k] = it } }

        private fun draw(kind: Int): FloatArray {
            val chance = java.util.Random(kind + 1L)
            val grain = FloatArray(W * H) { chance.nextFloat() }
            // Folds of a sheet that was crumpled: each a line, lighter on one side of it than on the other.
            val folds = List(16) { floatArrayOf(chance.nextFloat() * W, chance.nextFloat() * H, (chance.nextFloat() * Math.PI).toFloat(), 40 + chance.nextFloat() * 120) }
            return FloatArray(W * H) { i ->
                val x = i % W
                val y = i / W
                when (kind) {
                    0 -> if (y % 14 < 7) 0.99f else 0.955f
                    1 -> 0.93f + 0.07f * grain[i]
                    2 -> {
                        var v = 0.97f + 0.01f * grain[i]
                        for ((fx, fy, turn, long) in folds) {
                            val along = (x - fx) * kotlin.math.cos(turn) + (y - fy) * kotlin.math.sin(turn)
                            val off = (y - fy) * kotlin.math.cos(turn) - (x - fx) * kotlin.math.sin(turn)
                            if (abs(along) < long && abs(off) < 14) v += (if (off > 0) -0.06f else 0.03f) * (1 - abs(off) / 14) * (1 - abs(along) / long)
                        }
                        v.coerceIn(0.8f, 1f)
                    }
                    else -> {
                        val edge = min(min(x, W - 1 - x), min(y, H - 1 - y))
                        if (edge < 30) 0.94f + 0.01f * grain[i] else 0.99f
                    }
                }
            }
        }
    }
}
