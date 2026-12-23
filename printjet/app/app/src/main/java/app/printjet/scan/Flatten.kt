package app.printjet.scan

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a curved page lies in its picture: a grid of [ACROSS] x [DOWN] cells that are all the same
 * size on the flat page. [points] has x and y of each corner, row by row, in [UNIT]ths of the
 * picture's width and height. [width] and [height] are the flat page's size in the picture's pixels.
 */
data class Flat(val width: Int, val height: Int, val points: List<Int>) {

    val isSound: Boolean get() = width > 0 && height > 0 && points.size == (ACROSS + 1) * (DOWN + 1) * 2

    /** The place in the picture (0..1 of its width and height) of a place on the flat page (0..1 as well). */
    fun at(x: Float, y: Float): Offset {
        val gx = (x * ACROSS).coerceIn(0f, ACROSS.toFloat())
        val gy = (y * DOWN).coerceIn(0f, DOWN.toFloat())
        val i = min(gx.toInt(), ACROSS - 1)
        val j = min(gy.toInt(), DOWN - 1)
        val tx = gx - i
        val ty = gy - j
        fun one(c: Int): Float {
            val p = (j * (ACROSS + 1) + i) * 2 + c
            val q = p + (ACROSS + 1) * 2
            return ((points[p] * (1 - tx) + points[p + 2] * tx) * (1 - ty) + (points[q] * (1 - tx) + points[q + 2] * tx) * ty) / UNIT
        }
        return Offset(one(0), one(1))
    }

    companion object {
        const val ACROSS = 40
        const val DOWN = 20
        const val UNIT = 100_000f
    }
}

/** The page in this picture made flat, as a new one of [width] x [height] pixels. The picture itself stays. Off the main thread. */
fun Bitmap.flattened(flat: Flat, width: Int, height: Int): Bitmap {
    val from = this
    val w = width.coerceAtLeast(1)
    val h = height.coerceAtLeast(1)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val grid = FloatArray(flat.points.size) { i -> flat.points[i] / Flat.UNIT * (if (i % 2 == 0) from.width else from.height) - 0.5f }
    // In small tiles, so that only the piece of the picture under each is in the heap, however large it is.
    val columns = (w + TILE - 1) / TILE
    IntStream.range(0, columns * ((h + TILE - 1) / TILE)).parallel().forEach { n ->
        val left = n % columns * TILE
        val top = n / columns * TILE
        val tw = min(TILE, w - left)
        val th = min(TILE, h - top)
        val xs = FloatArray(tw * th)
        val ys = FloatArray(tw * th)
        for (y in 0 until th) {
            val gy = (top + y + 0.5f) / h * Flat.DOWN
            val j = min(gy.toInt(), Flat.DOWN - 1)
            val ty = gy - j
            for (x in 0 until tw) {
                val gx = (left + x + 0.5f) / w * Flat.ACROSS
                val i = min(gx.toInt(), Flat.ACROSS - 1)
                val tx = gx - i
                val p = (j * (Flat.ACROSS + 1) + i) * 2
                val q = p + (Flat.ACROSS + 1) * 2
                xs[y * tw + x] = ((grid[p] * (1 - tx) + grid[p + 2] * tx) * (1 - ty) + (grid[q] * (1 - tx) + grid[q + 2] * tx) * ty).coerceIn(0f, from.width - 1f)
                ys[y * tw + x] = ((grid[p + 1] * (1 - tx) + grid[p + 3] * tx) * (1 - ty) + (grid[q + 1] * (1 - tx) + grid[q + 3] * tx) * ty).coerceIn(0f, from.height - 1f)
            }
        }
        val x0 = xs.min().toInt()
        val y0 = ys.min().toInt()
        val sw = min(xs.max().toInt() + 2, from.width) - x0
        val sh = min(ys.max().toInt() + 2, from.height) - y0
        val piece = IntArray(sw * sh)
        from.getPixels(piece, 0, sw, x0, y0, sw, sh)
        val made = IntArray(tw * th) { k ->
            val fx = xs[k] - x0
            val fy = ys[k] - y0
            val ix = fx.toInt()
            val iy = fy.toInt()
            val tx = ((fx - ix) * 256).toInt()
            val ty = ((fy - iy) * 256).toInt()
            val a = iy * sw + ix
            val right = if (ix + 1 < sw) 1 else 0
            val below = if (iy + 1 < sh) sw else 0
            val pa = piece[a]
            val pb = piece[a + right]
            val pc = piece[a + below]
            val pd = piece[a + below + right]
            fun one(shift: Int): Int {
                val over = (pa shr shift and 0xFF) * (256 - tx) + (pb shr shift and 0xFF) * tx
                val under = (pc shr shift and 0xFF) * (256 - tx) + (pd shr shift and 0xFF) * tx
                return (over * (256 - ty) + under * ty + 0x8000 shr 16) shl shift
            }
            (0xFF shl 24) or one(16) or one(8) or one(0)
        }
        out.setPixels(made, 0, tw, left, top, tw, th)
    }
    return out
}

private const val TILE = 128

/**
 * Finds how a page is bent, by its lines of text: they are straight on paper, so what is curved
 * about them in the picture is the paper. A sheet that is curved in one direction (as a book's
 * page or a rolled or folded sheet is) and a camera above it are fitted to the lines, and the
 * sheet is then unrolled. No trained model: the sources are in the agent notes on flattening.
 *
 * It says nothing (null) rather than something uncertain: when the lines are straight, too few,
 * or don't agree on one shape.
 */
object Flatten {

    /** Pixels along the copy that is looked at. */
    const val EDGE = 1600

    /** Bent by less than this part of the page's height, the page counts as flat. */
    internal const val STRAIGHT = 0.004f

    /**
     * The shape of the page between [corners] (null: the whole picture) in [photo], which is a copy
     * of a picture [scale] times as large; null if it is flat, or if there is too little to go by.
     * [lens]: the camera's focal length as a part of the picture's longer edge.
     * [check] is called between the steps and may throw to end it.
     */
    fun find(photo: Bitmap, corners: Corners? = null, scale: Float = 1f, lens: Float = LENS, check: () -> Unit = {}): Flat? {
        val area = corners ?: Corners.all(photo.width.toFloat(), photo.height.toFloat())
        val view = View(area)
        // A little more than the crop: a bent page's edge runs in and out of it.
        val beyond = if (corners == null) 0f else BEYOND
        val long = max(area.width, area.height)
        val s = min(1f, EDGE / long)
        val w = (area.width * s * (1 + 2 * beyond)).roundToInt()
        val h = (area.height * s * (1 + 2 * beyond)).roundToInt()
        if (w < 200 || h < 200) return null
        fun place(x: Float, y: Float) = view.at(x / w * (1 + 2 * beyond) - beyond, y / h * (1 + 2 * beyond) - beyond)
        val wide = Corners(place(0f, 0f), place(w.toFloat(), 0f), place(w.toFloat(), h.toFloat()), place(0f, h.toFloat()))
        val copy = photo.straightened(wide, w, h)
        val pixels = IntArray(w * h)
        copy.getPixels(pixels, 0, w, 0, 0, w, h)
        copy.recycle()
        check()
        // How much of the copy is beside the crop, at each side.
        val beside = beyond / (1 + 2 * beyond)
        val upright = Lines.of(pixels, w, h, beside)
        check()
        // A page lying on its side has its lines from top to bottom.
        val side = IntArray(w * h) { i -> pixels[(w - 1 - i / h).let { x -> i % h * w + x }] }
        val lying = Lines.of(side, h, w, beside)
        check()
        val turned = lying.score > upright.score
        val lines = if (turned) lying else upright
        val lw = if (turned) h else w
        val lh = if (turned) w else h
        if (!lines.areMany(lw)) return null

        // From here on x runs along the lines of text, for the camera too.
        val mx = photo.width / 2f
        val my = photo.height / 2f
        val far = lens * max(photo.width, photo.height)
        fun toCamera(p: Offset) = if (turned) Offset((p.y - my) / far, (mx - p.x) / far) else Offset((p.x - mx) / far, (p.y - my) / far)
        fun toPhoto(p: Offset) = if (turned) Offset(mx - p.y * far, p.x * far + my) else Offset(p.x * far + mx, p.y * far + my)
        fun seen(x: Float, y: Float) = toCamera(if (turned) place(w - y, x) else place(x, y))

        val frame = area.all.map(::toCamera).let { c -> if (turned) listOf(c[1], c[2], c[3], c[0]) else c }
        val sheet = Sheet.fit(lines.enough(), ::seen, frame, corners == null, lw, lh, check) ?: return null
        check()
        fun unrolled(ink: List<Offset>) = sheet.unrolled(frame, ink.map { seen(it.x, it.y) }, photo.width, photo.height, turned, ::toPhoto)
        // A page number in the corner belongs on the flat page, too. But in a crop there may be specks of the table: if they lead nowhere, the lines alone say how far the page goes.
        val flat = unrolled(lines.ink) ?: (if (corners == null) null else unrolled(lines.around())) ?: return null
        return flat.copy(width = (flat.width * scale).roundToInt(), height = (flat.height * scale).roundToInt())
    }

    /** A phone's main camera: 26 mm on film. */
    const val LENS = 0.75f
    private const val BEYOND = 0.06f

    /** Enough of them to go by. */
    private fun Lines.areMany(width: Int): Boolean = all.size >= FEW && Lines.length(all) > width * 1.5f

    internal const val FEW = 5
}

/** Places on a flat rectangle (0..1) as they are in a picture where it is seen at an angle, between [c]. */
private class View(c: Corners) {
    private val a: Float; private val b: Float; private val d: Float; private val e: Float
    private val g: Float; private val h: Float
    private val from = c.topLeft

    init {
        val (p0, p1, p2, p3) = c.all
        val s = p0 - p1 + p2 - p3
        val u = p1 - p2
        val v = p3 - p2
        val den = u.x * v.y - v.x * u.y
        g = (s.x * v.y - v.x * s.y) / den
        h = (u.x * s.y - s.x * u.y) / den
        a = p1.x - p0.x + g * p1.x
        b = p3.x - p0.x + h * p3.x
        d = p1.y - p0.y + g * p1.y
        e = p3.y - p0.y + h * p3.y
    }

    fun at(x: Float, y: Float): Offset = (g * x + h * y + 1).let { Offset((a * x + b * y + from.x) / it, (d * x + e * y + from.y) / it) }
}

/** A line of text as points along it, from left to right, in the copy's pixels. */
internal class TextRow(val x: FloatArray, val y: FloatArray, /** Where its first and last letter end. */ val left: Offset, val right: Offset)

/** The lines of text in a picture, and where else there is something on the page. */
internal class Lines(val all: List<TextRow>, /** What may be the sheet's upper and lower edge. */ val edges: List<TextRow>, /** The usual height of a small letter. */ val letter: Float, /** How much it looks like text in this direction. */ val score: Float, val ink: List<Offset>) {

    /** As many of the lines as are enough to go by, from all over the page: with all those of a newspaper's page the search takes almost twice as long. */
    fun enough(): Lines {
        val each = (all.sumOf { it.x.size } + ENOUGH - 1) / ENOUGH
        return if (each < 2) this else Lines(all.sortedBy { it.y[it.y.size / 2] }.filterIndexed { i, _ -> i % each == 0 }, edges, letter, score, ink)
    }

    /** Where the lines themselves are: above and below each of their points. */
    fun around(): List<Offset> = all.flatMap { l -> l.x.indices.flatMap { listOf(Offset(l.x[it], l.y[it] - letter), Offset(l.x[it], l.y[it] + letter)) } }

    private class Spot(val left: Int, var top: Int, var right: Int, var bottom: Int, var size: Int) {
        val w get() = right - left + 1
        val h get() = bottom - top + 1
        val x get() = (left + right) / 2f
        val y get() = (top + bottom) / 2f
        var next: Spot? = null
        var before: Spot? = null
    }

    companion object {

        fun length(rows: List<TextRow>): Float = rows.sumOf { (it.right.x - it.left.x).toDouble() }.toFloat()

        /** Points on lines. */
        private const val ENOUGH = 3000

        private val NONE = Lines(emptyList(), emptyList(), 0f, 0f, emptyList())

        /** [beside]: how much of the width and height is beside the crop, at each side. What is mostly there is a table or was cropped away, and says nothing about the page. */
        fun of(argb: IntArray, w: Int, h: Int, beside: Float): Lines {
            fun cropped(x: Float, y: Float) = x in w * beside..w * (1 - beside) && y in h * beside..h * (1 - beside)
            val dark = ink(argb, w, h)
            val spots = spots(dark, w, h).filter { it.size >= 6 }
            val tallest = max(w, h) / 14
            val letters = spots.filter { it.h in 4..tallest && it.w < w / 3 && it.left > 1 && it.right < w - 2 && it.top > 1 && it.bottom < h - 2 }
            val rules = trace(w, h, 1, w * 0.3f) { x -> runs(dark, w, 0, h, x, max(3, h / 300)) }.filter { r -> r.x.indices.count { cropped(r.x[it], r.y[it]) } * 2 >= r.x.size }
            if (letters.size < 30 && rules.size < Flatten.FEW) return NONE
            val letter = if (letters.isEmpty()) h / 100f else letters.map { it.h }.sorted().let { it[it.size / 2] }.toFloat()
            val marks = spots.filter { it.left > 1 && it.right < w - 2 && it.top > 1 && it.bottom < h - 2 && it.h > letter * 0.6f }
            val bodies = letters.filter { it.h > letter * 0.55f && it.w < it.h * 25 }
            link(bodies, letter)
            var chains = bodies.filter { it.before == null && it.next != null }.map { first -> generateSequence(first) { it.next }.toMutableList() }.filter { c -> c.count { cropped(it.x, it.y) } * 2 >= c.size }
            val close = chains.sumOf { c -> c.zipWithNext().count { (a, b) -> b.left - a.right < letter * 0.7f } }
            chains = join(chains, letter, letter * 5)
            fun rows() = chains.mapNotNull { row(it, dark, w, h) }.filter { it.right.x - it.left.x > max(letter * 5, w * 0.05f) }
            var rows = rows()
            // The cells of a table are short, but those beside each other make a line.
            if (rows.size < Flatten.FEW || length(rows) < w * 3 || rows.maxOf { it.right.x } - rows.minOf { it.left.x } < w * 0.5f) {
                chains = join(chains.filter { it.size > 2 }, letter, letter * 24)
                rows = rows()
            }
            val ink = marks.flatMap { listOf(Offset(it.left.toFloat(), it.top.toFloat()), Offset(it.right.toFloat(), it.top.toFloat()), Offset(it.right.toFloat(), it.bottom.toFloat()), Offset(it.left.toFloat(), it.bottom.toFloat())) }
            val zone = h * 3 / 20
            val edges = listOf(0, h - zone).mapNotNull { top -> trace(w, h, 2, w * 0.5f) { x -> steps(argb, w, max(8, top), min(h - 8, top + zone), x) }.maxByOrNull { it.right.x - it.left.x } }
            return Lines(rows + rules, edges, letter, close + rules.size * 20f, ink)
        }

        /**
         * Thin lines that run across the picture: [at] gives the heights at which there may be one in
         * column x, and those of neighbouring columns belong together if they are at most [jump] apart.
         */
        private fun trace(w: Int, h: Int, jump: Int, least: Float, at: (Int) -> FloatArray): List<TextRow> {
            class Track(val x: ArrayList<Int>, val y: ArrayList<Float>)
            var open = ArrayList<Track>()
            val done = ArrayList<Track>()
            for (x in 2 until w - 2) {
                val free = at(x).toMutableList()
                for (t in open) {
                    val near = free.minByOrNull { abs(it - t.y.last()) } ?: continue
                    if (abs(near - t.y.last()) <= jump + (x - t.x.last()) * 0.4f) { t.x += x; t.y += near; free -= near }
                }
                val (gone, going) = open.partition { x - it.x.last() > 8 }
                done += gone.filter { it.x.last() - it.x.first() > least }
                open = ArrayList(going)
                for (y in free) open += Track(arrayListOf(x), arrayListOf(y))
            }
            done += open.filter { it.x.last() - it.x.first() > least }
            return done.filter { it.x.size > (it.x.last() - it.x.first()) * 0.8f }.map { t ->
                val n = max(6, (t.x.last() - t.x.first()) / 25)
                val pieces = t.x.indices.groupBy { it * n / t.x.size }.values
                fun mean(v: List<Number>, of: List<Int>) = (of.sumOf { v[it].toDouble() } / of.size).toFloat()
                TextRow(FloatArray(n) { mean(t.x, pieces.elementAt(it)) }, FloatArray(n) { mean(t.y, pieces.elementAt(it)) }, Offset(t.x.first().toFloat(), t.y.first()), Offset(t.x.last().toFloat(), t.y.last()))
            }
        }

        /** The middles of the dark runs of at most [thin] pixels in a column. */
        private fun runs(dark: BooleanArray, w: Int, top: Int, bottom: Int, x: Int, thin: Int): FloatArray {
            val found = ArrayList<Float>()
            var from = -1
            for (y in top..bottom) {
                val on = y < bottom && dark[y * w + x]
                if (on && from < 0) from = y
                if (!on && from >= 0) { if (y - from <= thin) found += (from + y - 1) / 2f; from = -1 }
            }
            return found.toFloatArray()
        }

        /** Where a column gets much brighter or darker at once. */
        private fun steps(argb: IntArray, w: Int, top: Int, bottom: Int, x: Int): FloatArray {
            val grey = IntArray(bottom - top + 8) { y -> (-1..1).sumOf { DocFilter.luma(argb[(top - 4 + y) * w + x + it]) } }
            val step = IntArray(bottom - top) { y -> abs((0..3).sumOf { grey[y + it] - grey[y + 4 + it] }) / 12 }
            return step.indices.filter { y -> step[y] > 24 && (max(0, y - 3)..min(step.size - 1, y + 3)).all { step[it] < step[y] || step[it] == step[y] && it >= y } }.map { top + it - 0.5f }.toFloatArray()
        }

        /** What is clearly darker than the paper around it. */
        private fun ink(argb: IntArray, w: Int, h: Int): BooleanArray {
            val grey = IntArray(w * h)
            IntStream.range(0, h).parallel().forEach { y ->
                // Beside the picture there is nothing: as white as can be.
                for (i in y * w until (y + 1) * w) grey[i] = if (argb[i] ushr 24 < 128) 255 else DocFilter.luma(argb[i])
            }
            val sums = IntArray((w + 1) * (h + 1))
            for (y in 0 until h) {
                var row = 0
                for (x in 0 until w) {
                    row += grey[y * w + x]
                    sums[(y + 1) * (w + 1) + x + 1] = sums[y * (w + 1) + x + 1] + row
                }
            }
            val r = max(w, h) / 64
            val out = BooleanArray(w * h)
            IntStream.range(0, h).parallel().forEach { y ->
                val y0 = max(0, y - r)
                val y1 = min(h, y + r + 1)
                for (x in 0 until w) {
                    val x0 = max(0, x - r)
                    val x1 = min(w, x + r + 1)
                    val mean = (sums[y1 * (w + 1) + x1] - sums[y0 * (w + 1) + x1] - sums[y1 * (w + 1) + x0] + sums[y0 * (w + 1) + x0]) / ((y1 - y0) * (x1 - x0))
                    out[y * w + x] = grey[y * w + x] < mean * 0.86f - 4
                }
            }
            return out
        }

        /** Dark pixels that hang together. */
        private fun spots(dark: BooleanArray, w: Int, h: Int): List<Spot> {
            val name = IntArray(w * h)
            val parent = ArrayList<Int>().apply { add(0) }
            fun root(i: Int): Int { var r = i; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                if (!dark[i]) continue
                var mine = 0
                fun meet(n: Int) { if (n != 0) { if (mine == 0) mine = root(n) else { val a = root(n); if (a != mine) { val low = min(a, mine); parent[max(a, mine)] = low; mine = low } } } }
                if (x > 0) meet(name[i - 1])
                if (y > 0) { if (x > 0) meet(name[i - w - 1]); meet(name[i - w]); if (x < w - 1) meet(name[i - w + 1]) }
                if (mine == 0) { mine = parent.size; parent += mine }
                name[i] = mine
            }
            val found = HashMap<Int, IntArray>()
            for (i in name.indices) if (name[i] != 0) {
                val x = i % w
                val y = i / w
                val b = found.getOrPut(root(name[i])) { intArrayOf(x, y, x, y, 0) }
                if (x < b[0]) b[0] = x
                if (x > b[2]) b[2] = x
                b[3] = y
                b[4]++
            }
            return found.values.map { Spot(it[0], it[1], it[2], it[3], it[4]) }
        }

        /** Gives each letter the one after it: the nearest to its right that has it as the nearest to its left. */
        private fun link(spots: List<Spot>, letter: Float) {
            val sorted = spots.sortedBy { it.left }
            val cell = (letter * 4).toInt().coerceAtLeast(8)
            val shelves = HashMap<Int, ArrayList<Spot>>()
            for (s in sorted) for (k in s.top / cell..s.bottom / cell) shelves.getOrPut(k) { ArrayList() } += s
            val after = HashMap<Spot, Pair<Spot, Float>>()
            val ahead = HashMap<Spot, Pair<Spot, Float>>()
            for (s in sorted) {
                val size = max(letter, min(s.h.toFloat(), letter * 4))
                val reach = size * 2.6f
                val seen = HashSet<Spot>()
                for (k in (s.top - reach.toInt()) / cell..(s.bottom + reach.toInt()) / cell) {
                    val shelf = shelves[k] ?: continue
                    var i = shelf.binarySearchBy(s.left + 1) { it.left }.let { if (it < 0) -it - 1 else it }
                    while (i < shelf.size) {
                        val o = shelf[i++]
                        val gap = o.left - s.right
                        if (gap > reach) break
                        if (o === s || !seen.add(o) || gap < -min(s.w, o.w) * 0.5f || o.x <= s.x) continue
                        if (max(o.h, s.h) > 3.2f * min(o.h, s.h)) continue
                        // How far its body is above or below this one's, beyond what tall letters explain.
                        val off = min(abs(o.y - s.y), min(abs(o.bottom - s.bottom), abs(o.top - s.top)).toFloat() * 1.3f)
                        if (off > size * 0.45f + 0.5f * max(0, gap)) continue
                        if (min(o.bottom, s.bottom) - max(o.top, s.top) < -size * 0.3f) continue
                        val cost = max(0, gap) + 1.5f * off
                        if (cost < (after[s]?.second ?: Float.MAX_VALUE)) after[s] = o to cost
                        if (cost < (ahead[o]?.second ?: Float.MAX_VALUE)) ahead[o] = s to cost
                    }
                }
            }
            for ((s, best) in after) if (ahead[best.first]?.first === s) { s.next = best.first; best.first.before = s }
        }

        /** Puts pieces of the same line together: one that begins where another one, going on as it does, would get to, no more than [widest] away. */
        private fun join(chains: List<MutableList<Spot>>, letter: Float, widest: Float): List<MutableList<Spot>> {
            fun line(c: List<Spot>, end: Boolean): Pair<Float, Float> {
                val part = if (end) c.takeLast(12) else c.take(12)
                val mx = part.sumOf { it.x.toDouble() } / part.size
                val my = part.sumOf { it.y.toDouble() } / part.size
                var a = 0.0
                var b = letter * letter * 4.0
                for (s in part) { a += (s.x - mx) * (s.y - my); b += (s.x - mx) * (s.x - mx) }
                return (a / b).toFloat() to (my - a / b * mx).toFloat()
            }
            val open = chains.sortedBy { it.first().left }.toMutableList()
            var i = 0
            while (i < open.size) {
                val c = open[i]
                val (slope, base) = line(c, true)
                val end = c.last().right
                val next = open.withIndex().filter { (j, o) -> j != i && o.first().left - end in (-letter).toInt()..widest.toInt() }.mapNotNull { (j, o) ->
                    val (s2, b2) = line(o, false)
                    val x = (end + o.first().left) / 2f
                    val off = abs(slope * x + base - s2 * x - b2)
                    if (off < letter * 0.6f && abs(slope - s2) < 0.35f) j to off + (o.first().left - end) * 0.2f else null
                }.minByOrNull { it.second }
                if (next == null) { i++; continue }
                c += open[next.first]
                open.removeAt(next.first)
                if (next.first < i) i--
            }
            return open
        }

        /**
         * Points along a line of text. How high the line is at each place is found by laying a
         * short piece of it over the whole line's own average, row by row: that works for every
         * script, and a tall or a hanging letter doesn't move it.
         */
        private fun row(chain: List<Spot>, dark: BooleanArray, w: Int, h: Int): TextRow? {
            val size = chain.map { it.h }.sorted().let { it[it.size / 2] }.toFloat()
            val from = chain.first().left
            val to = chain.maxOf { it.right }
            val n = ((to - from) / max(3f, size * 1.5f)).toInt().coerceIn(6, 36)
            val step = (to - from) / n.toFloat()
            if (step < 2) return null
            val xs = FloatArray(n) { from + (it + 0.5f) * (to - from) / n }
            // First the letters' middles, the mean of those around.
            val ys = FloatArray(n) { i ->
                var reach = size * 3
                var near: List<Float>
                do {
                    near = chain.filter { abs(it.x - xs[i]) < reach + it.w / 2 }.map { it.y }
                    reach *= 1.5f
                } while (near.isEmpty())
                near.sorted().let { it[it.size / 2] * 0.5f + near.average().toFloat() * 0.5f }
            }
            val up = (size * 1.4f).toInt().coerceAtLeast(5)
            val most = (size * 0.8f).toInt().coerceAtLeast(3)
            val weight = IntArray(n)
            repeat(3) {
                smooth(ys)
                val profiles = Array(n) { FloatArray(2 * (up + most) + 1) }
                for (i in 0 until n) {
                    weight[i] = 0
                    val x0 = max(0, (xs[i] - size * 2.3f).toInt())
                    val x1 = min(w - 1, (xs[i] + size * 2.3f).toInt())
                    for (x in x0..x1) {
                        // Along the line as it is known so far.
                        val at = ((x - xs[0]) / (xs[1] - xs[0])).coerceIn(0f, n - 1.001f)
                        val k = at.toInt()
                        val mid = (ys[k] + (ys[k + 1] - ys[k]) * (at - k)).roundToInt()
                        for (d in -up - most..up + most) {
                            val y = mid + d
                            if (y in 0 until h && dark[y * w + x]) { profiles[i][d + up + most]++; if (abs(d) <= up) weight[i]++ }
                        }
                    }
                }
                val mean = FloatArray(2 * (up + most) + 1) { d -> var s = 0f; for (p in profiles) s += p[d]; s / n }
                for (i in 0 until n) {
                    val fits = FloatArray(2 * most + 1) { s ->
                        var a = 0f
                        var b = 0.001f
                        for (d in -up..up) { val p = profiles[i][d + s + up]; a += p * mean[d + up + most]; b += p * p }
                        a / sqrt(b)
                    }
                    val best = fits.indices.maxBy { fits[it] - abs(it - most) * 0.002f * fits[most] }
                    // Between two pixels: the top of the curve through three of them.
                    val more = if (best in 1 until fits.size - 1) (fits[best - 1] - fits[best + 1]) / (2 * (fits[best - 1] - 2 * fits[best] + fits[best + 1])).let { if (abs(it) < 1e-6f) 1f else it } else 0f
                    ys[i] = ys[i] + best - most + more.coerceIn(-0.5f, 0.5f)
                }
            }
            val least = weight.sorted()[n / 2] / 4
            val good = (0 until n).filter { weight[it] > least }
            if (good.size < 6) return null
            return TextRow(FloatArray(good.size) { xs[good[it]] }, FloatArray(good.size) { ys[good[it]] }, Offset(from.toFloat(), ys[0]), Offset(to.toFloat(), ys[n - 1]))
        }

        private fun smooth(v: FloatArray) {
            val was = v.copyOf()
            for (i in 1 until v.size - 1) v[i] = (was[i - 1] + 2 * was[i] + was[i + 1]) / 4
        }
    }
}

/**
 * A sheet that is curved along x only, and how the camera sees it. The sheet's own space has x along
 * the lines of text, y down the page and z away from the camera; [height] is its z along x. The
 * camera sees the direction (x, y, 1) at x and y plus [shift]; the sheet passes through [centre].
 */
internal class Sheet private constructor(private val turn: DoubleArray, private val height: Curve, private val centre: Offset, private val shift: Offset) {

    /** The place on the sheet (x and y) that is seen at [p]; null if the ray misses it. */
    fun on(p: Offset, into: DoubleArray): Boolean = meet(turn, height, (centre.x - shift.x).toDouble(), (centre.y - shift.y).toDouble(), (p.x - shift.x).toDouble(), (p.y - shift.y).toDouble(), into)

    /** Where the camera sees the place [x], [y] of the sheet. */
    private fun seen(x: Double, y: Double): Offset? {
        val z = height.at(x)
        val cx = turn[0] * x + turn[3] * y + turn[6] * z + centre.x - shift.x
        val cy = turn[1] * x + turn[4] * y + turn[7] * z + centre.y - shift.y
        val cz = turn[2] * x + turn[5] * y + turn[8] * z + 1
        return if (cz < 0.05) null else Offset((cx / cz).toFloat(), (cy / cz).toFloat()) + shift
    }

    /**
     * The sheet unrolled: what lies between the corners [frame], and all of the [ink] in it. Null if it
     * makes no sense: folded over itself, much smaller than the frame, or largely outside the picture.
     */
    fun unrolled(frame: List<Offset>, ink: List<Offset>, photoWidth: Int, photoHeight: Int, turned: Boolean, toPhoto: (Offset) -> Offset): Flat? {
        val at = DoubleArray(2)
        // A corner of a whole picture may be beside the sheet, where nothing is known of it: then a little less than all of it.
        val centre = frame.fold(Offset.Zero) { a, b -> a + b / 4f }
        val c = listOf(1f, 0.95f, 0.9f, 0.85f, 0.8f).firstNotNullOfOrNull { part ->
            frame.map { centre + (it - centre) * part }.takeIf { all -> all.all { on(it, at) } }?.map { on(it, at); at[0] to at[1] }
        } ?: return null
        val x0 = (c[0].first + c[3].first) / 2
        val x1 = (c[1].first + c[2].first) / 2
        val y0 = (c[0].second + c[1].second) / 2
        val y1 = (c[2].second + c[3].second) / 2
        if (x1 <= x0 || y1 <= y0) return null
        val wide = (x1 - x0) * 0.1
        val high = (y1 - y0) * 0.1
        fun inFrame(p: Offset) = frame.indices.all { i -> val a = frame[i]; val b = frame[(i + 1) % 4]; (b.x - a.x) * (p.y - a.y) >= (b.y - a.y) * (p.x - a.x) }
        // What was cropped away stays away. (A bent page's edge runs in and out of the crop: what lies between the corners on the sheet belongs to the page, too.)
        val writing = ink.mapNotNull { p ->
            if (!on(p, at)) return@mapNotNull null
            val (x, y) = at
            (x to y).takeIf { x in x0..x1 && y in y0..y1 || inFrame(p) && x in x0 - wide..x1 + wide && y in y0 - high..y1 + high }
        }
        if (writing.isEmpty()) return null
        // Nothing that stands on the page may be lost at a slanting edge.
        val rim = (y1 - y0) * 0.008
        val least = listOf(writing.minOf { it.first } - rim, writing.maxOf { it.first } + rim, writing.minOf { it.second } - rim, writing.maxOf { it.second } + rim)
        val most = listOf(min(x0, least[0]), max(x1, least[1]), min(y0, least[2]), max(y1, least[3]))
        // Far from any writing the shape is a guess: where that leads out of the picture, less of the page's edge is kept.
        for (part in listOf(1.0, 0.8, 0.6, 0.4, 0.2)) {
            val (l, r, t, b) = List(4) { least[it] + (most[it] - least[it]) * part }
            return unrolled(l, r, t, b, frame.map(toPhoto), photoWidth, photoHeight, turned, toPhoto) ?: continue
        }
        return null
    }

    private fun unrolled(x0: Double, x1: Double, y0: Double, y1: Double, frame: List<Offset>, photoWidth: Int, photoHeight: Int, turned: Boolean, toPhoto: (Offset) -> Offset): Flat? {
        // How far along the paper each x is.
        val n = 400
        val along = DoubleArray(n + 1)
        for (i in 1..n) {
            val a = x0 + (x1 - x0) * (i - 1) / n
            val b = x0 + (x1 - x0) * i / n
            along[i] = along[i - 1] + hypot(b - a, height.at(b) - height.at(a))
        }
        val length = along[n]
        val across = if (turned) Flat.DOWN else Flat.ACROSS
        val down = if (turned) Flat.ACROSS else Flat.DOWN
        val grid = Array((across + 1) * (down + 1)) { Offset.Zero }
        var k = 0
        for (i in 0..across) {
            val want = length * i / across
            while (k < n - 1 && along[k + 1] < want) k++
            val x = x0 + (x1 - x0) * (k + (want - along[k]) / (along[k + 1] - along[k])) / n
            for (j in 0..down) grid[j * (across + 1) + i] = toPhoto(seen(x, y0 + (y1 - y0) * j / down) ?: return null)
        }
        if (!sound(grid, across, down, photoWidth, photoHeight, frame)) return null

        // As many pixels as the picture has where it has the most, but for a few places.
        fun long(a: Offset, b: Offset) = (a - b).getDistance()
        val scales = ArrayList<Double>()
        for (j in 0..down) for (i in 0 until across) scales += long(grid[j * (across + 1) + i], grid[j * (across + 1) + i + 1]) / (length / across)
        for (j in 0 until down) for (i in 0..across) scales += long(grid[j * (across + 1) + i], grid[(j + 1) * (across + 1) + i]) / ((y1 - y0) / down)
        scales.sort()
        val s = scales[scales.size * 3 / 4]
        fun part(v: Float, of: Int) = (v / of * Flat.UNIT).roundToInt()
        val points = ArrayList<Int>()
        for (j in 0..Flat.DOWN) for (i in 0..Flat.ACROSS) {
            // Text from top to bottom: back to how it lies in the picture.
            val p = if (turned) grid[(down - i) * (across + 1) + j] else grid[j * (across + 1) + i]
            points += part(p.x, photoWidth)
            points += part(p.y, photoHeight)
        }
        val w = (length * s).roundToInt()
        val h = ((y1 - y0) * s).roundToInt()
        return if (turned) Flat(h, w, points) else Flat(w, h, points)
    }

    /** How far the rows of the grid are from straight in the picture, as a part of the page's height there. */
    private fun bend(grid: Array<Offset>, across: Int, down: Int): Float {
        val high = (grid[across / 2] - grid[down * (across + 1) + across / 2]).getDistance()
        return listOf(down / 6, down / 2, down * 5 / 6).maxOf { j ->
            val a = grid[j * (across + 1)]
            val b = grid[j * (across + 1) + across]
            val long = (b - a).getDistance()
            val off = (0..across).map { i -> grid[j * (across + 1) + i].let { ((b.x - a.x) * (it.y - a.y) - (b.y - a.y) * (it.x - a.x)) / long } }
            (off.max() - off.min()) / 2 / high
        }
    }

    private fun sound(grid: Array<Offset>, across: Int, down: Int, w: Int, h: Int, frame: List<Offset>): Boolean {
        fun area(p: List<Offset>): Float { var s = 0f; for (i in p.indices) { val q = p[(i + 1) % p.size]; s += p[i].x * q.y - q.x * p[i].y }; return s / 2 }
        val cells = ArrayList<Float>()
        for (j in 0 until down) for (i in 0 until across) {
            val a = j * (across + 1) + i
            cells += area(listOf(grid[a], grid[a + 1], grid[a + across + 2], grid[a + across + 1]))
        }
        val whole = area(frame)
        val mean = cells.average()
        val beside = grid.count { it.x < -w * 0.01f || it.y < -h * 0.01f || it.x > w * 1.01f || it.y > h * 1.01f }
        return cells.all { it > mean * 0.12f && it < mean * 5 } && cells.sum() in whole * 0.3f..whole * 1.5f && beside < grid.size * 0.05f && bend(grid, across, down) > Flatten.STRAIGHT
    }

    companion object {

        /**
         * Fits a sheet to the [lines]; null if none explains them. [frame]: the corners of the crop,
         * or of the whole picture if [cut], where none was set.
         * A page that was cut out before, by a scanner app, isn't seen as a camera sees it any more: its table is
         * straight from above, only what stands out from it leans to one side. That is as if the lens were shifted
         * instead of the camera turned. The lines alone often allow both; then a whole picture whose own edges would
         * be the sheet's is taken for such a page.
         */
        fun fit(lines: Lines, seen: (Float, Float) -> Offset, frame: List<Offset>, cut: Boolean, w: Int, h: Int, check: () -> Unit): Sheet? =
            if (cut) better(fit(lines, seen, null, w, h, check, false, true), fit(lines, seen, frame, w, h, check, true, true)) else (fit(lines, seen, frame, w, h, check, false, false) ?: fit(lines, seen, frame, w, h, check, true, false))?.second

        private fun better(camera: Pair<Double, Sheet>?, cut: Pair<Double, Sheet>?): Sheet? = (if (cut != null && (camera == null || cut.first < camera.first * 0.6)) cut else camera)?.second

        private fun fit(lines: Lines, seen: (Float, Float) -> Offset, frame: List<Offset>?, w: Int, h: Int, check: () -> Unit, shifted: Boolean, whole: Boolean): Pair<Double, Sheet>? {
            val points = lines.all.map { l -> Array(l.x.size) { seen(l.x[it], l.y[it]) } }
            val pixel = (seen(w / 2f, h / 2f + 50) - seen(w / 2f, h / 2f - 50)).getDistance() / 100.0
            val every = points.flatMap { it.asList() }
            val centre = Offset(every.map { it.x }.average().toFloat(), every.map { it.y }.average().toFloat())
            val left = lines.all.minOf { it.left.x }
            val right = lines.all.maxOf { it.right.x }
            val x0 = lines.all.minBy { it.left.x }.let { seen(it.left.x, it.left.y).x - centre.x }.toDouble()
            val x1 = lines.all.maxBy { it.right.x }.let { seen(it.right.x, it.right.y).x - centre.x }.toDouble()
            if (right - left < w * 0.35f) return null
            val margins = listOfNotNull(margin(lines.all.map { it.left }, lines.letter), margin(lines.all.map { it.right }, lines.letter)).map { m -> m.map { seen(it.x, it.y) } }

            fun best(points: List<Array<Offset>>): Fit {
                var best: Fit? = null
                // How far the writing reaches on the sheet, once it is known how the sheet lies.
                var ends = x0 to x1
                for (k in intArrayOf(2, 4, 7, 11)) {
                    check()
                    // From above, and leaning to one side and the other: the camera's place isn't known.
                    val starts = best?.let { listOf(it.refined(k)) } ?: listOf(-0.25, 0.0, 0.25).map { lean -> DoubleArray(CAMERA + k).also { it[if (shifted) 4 else 0] = lean } }
                    val now = starts.map { Fit(points, margins, frame, centre, ends.first, ends.second, pixel, k, shifted).apply { solve(it) } }.minBy { it.cost }
                    if (best == null || now.off() < best.off() * 0.93) best = now
                    if (k == 2) ends = now.ends() ?: ends
                }
                return best!!
            }
            var fit = best(points)
            // What isn't a line of text after all (pieces of a picture) has no part in it. But it must be little.
            val offs = fit.offs()
            val usual = offs.sorted()[offs.size / 2]
            val good = points.filterIndexed { i, _ -> offs[i] < max(usual * 4, pixel) }
            if (good.size < Flatten.FEW || good.sumOf { it.size } < every.size * 0.8) return null
            if (good.size < points.size) fit = best(good)
            // The sheet's edges go on where no text stands. They count if they agree with it, as a table's edge wouldn't.
            val edges = lines.edges.map { l -> Array(l.x.size) { seen(l.x[it], l.y[it]) } }.filter { fit.middle(it) < pixel * 3 }
            if (edges.isNotEmpty()) {
                val more = best(good + edges)
                if (more.off() < max(fit.off() * 2, pixel)) fit = more
            }
            // What a flat sheet leaves unexplained is what is curved, and most of that has to be explained now.
            val plane = listOf(false, true).minOf { Fit(good, emptyList(), null, centre, x0, x1, pixel, 0, it).apply { solve(DoubleArray(CAMERA)) }.off() }
            if (fit.off() > max(h * 0.001, lines.letter * 0.12) * pixel || fit.off() > plane * 0.4) return null
            if (fit.steepest() > MOST_STEEP) return null
            // A whole picture that isn't a cut-out one explains itself much worse as such.
            if (shifted && whole && fit.cost / fit.lines.sumOf { it.size } > max(1.0, (lines.letter * 0.035).pow(2))) return null
            return fit.cost / fit.lines.sumOf { it.size } to Sheet(fit.turn(), fit.curve(), centre, fit.shift())
        }

        private const val MOST_STEEP = 2.2

        /** What is sought besides the sheet's height: the camera's three turns, and the lens's shift to the side and down. */
        private const val CAMERA = 5

        /** The ends of lines that stand under each other: a page's rulings are straight even where it is bent. */
        private fun margin(ends: List<Offset>, letter: Float): List<Offset>? {
            var most = emptyList<Offset>()
            for (a in ends) for (b in ends) {
                if (b.y - a.y < letter * 10) continue
                val on = ends.filter { abs(a.x + (b.x - a.x) * (it.y - a.y) / (b.y - a.y) - it.x) < letter * 0.5f }
                if (on.size > most.size) most = on
            }
            return most.takeIf { it.size >= 5 && it.size > ends.size * 0.3f }
        }

        /** Where the ray through ([a], [b], 1) meets the sheet that passes through ([cx], [cy], 1). */
        private fun meet(r: DoubleArray, z: Curve, cx: Double, cy: Double, a: Double, b: Double, into: DoubleArray): Boolean {
            val dx = r[0] * a + r[1] * b + r[2]
            val dy = r[3] * a + r[4] * b + r[5]
            val dz = r[6] * a + r[7] * b + r[8]
            val ox = r[0] * cx + r[1] * cy + r[2]
            val oy = r[3] * cx + r[4] * cy + r[5]
            val oz = r[6] * cx + r[7] * cy + r[8]
            if (dz < 0.05) return false
            var t = oz / dz
            for (k in 0 until 12) {
                val x = t * dx - ox
                val off = t * dz - oz - z.at(x)
                val slope = dz - z.slope(x) * dx
                if (slope < 0.02) return false
                val step = off / slope
                t -= step.coerceIn(-0.3, 0.3)
                if (abs(step) < 1e-7) break
            }
            into[0] = t * dx - ox
            into[1] = t * dy - oy
            return t > 0.05
        }

        private fun rotation(pitch: Double, yaw: Double, roll: Double): DoubleArray {
            val (cp, sp) = cos(pitch) to sin(pitch)
            val (cy, sy) = cos(yaw) to sin(yaw)
            val (cr, sr) = cos(roll) to sin(roll)
            return doubleArrayOf(
                cr * cy, cr * sy * sp - sr * cp, cr * sy * cp + sr * sp,
                sr * cy, sr * sy * sp + cr * cp, sr * sy * cp - cr * sp,
                -sy, cy * sp, cy * cp
            )
        }
    }

    /** One search for the best sheet: first what is said at [CAMERA], then the sheet's height at places along it. */
    private class Fit(
        val lines: List<Array<Offset>>, val margins: List<List<Offset>>, val frame: List<Offset>?, val centre: Offset,
        val x0: Double, val x1: Double, val pixel: Double, val knots: Int, val shifted: Boolean
    ) {
        private var p = DoubleArray(CAMERA + knots)
        var cost = Double.MAX_VALUE
        private val count = lines.sumOf { it.size } + margins.sumOf { it.size } + (if (frame != null) 8 else 0) + CAMERA + 2 * knots
        private val weights = DoubleArray(count) { 1.0 }

        fun turn(p: DoubleArray = this.p) = rotation(p[0], p[1], p[2])
        fun curve(p: DoubleArray = this.p) = Curve(x0, x1, DoubleArray(knots + 2) { if (it == 0 || it == knots + 1) 0.0 else p[CAMERA - 1 + it] })
        fun shift(p: DoubleArray = this.p) = Offset(p[3].toFloat(), p[4].toFloat())

        /** Where to begin with more [knots]: the same sheet. */
        fun refined(knots: Int): DoubleArray {
            val z = curve()
            return DoubleArray(CAMERA + knots) { if (it < CAMERA) p[it] else z.at(x0 + (x1 - x0) * (it - CAMERA + 1) / (knots + 1)) }
        }

        fun steepest(): Double = curve().let { z -> (0..50).maxOf { abs(z.slope(x0 + (x1 - x0) * it / 50)) } }

        /** How far the points are from where they should be, in pixels of the copy. */
        private fun misses(p: DoubleArray, out: DoubleArray): Boolean {
            val r = turn(p)
            val z = curve(p)
            val at = DoubleArray(2)
            val under = DoubleArray(2)
            fun on(x: Double, y: Double, into: DoubleArray) = meet(r, z, centre.x - p[3], centre.y - p[4], x - p[3], y - p[4], into)
            var k = 0
            for (l in lines) {
                val first = k
                var sum = 0.0
                var total = 0.0
                for (q in l) {
                    if (!on(q.x.toDouble(), q.y.toDouble(), at)) return false
                    out[k] = at[1]
                    sum += at[1] * weights[k]
                    total += weights[k++]
                }
                val mid = sum / total
                for (i in first until k) {
                    val q = l[i - first]
                    if (!on(q.x.toDouble(), q.y + pixel * 4, under)) return false
                    // As pixels in the picture, or a sheet seen from the side would be the best.
                    out[i] = (out[i] - mid) / max(0.1, (under[1] - out[i]) / (pixel * 4)) / pixel
                }
            }
            for (m in margins) {
                val first = k
                for (q in m) {
                    if (!on(q.x.toDouble(), q.y.toDouble(), at)) return false
                    out[k++] = at[0]
                }
                val mid = (first until k).sumOf { out[it] } / m.size
                for (i in first until k) out[i] = (out[i] - mid) / pixel
            }
            if (frame != null) {
                val c = frame.map { if (!on(it.x.toDouble(), it.y.toDouble(), at)) return false; at[0] to at[1] }
                fun pair(a: Double, b: Double) { out[k++] = (a - b) / 2 / pixel; out[k++] = (b - a) / 2 / pixel }
                pair(c[0].first, c[3].first)
                pair(c[1].first, c[2].first)
                pair(c[0].second, c[1].second)
                pair(c[3].second, c[2].second)
            }
            // Without a reason the camera is above the page, and the page flat.
            for (i in p.indices) out[k++] = p[i] * if (i == 0 && shifted || i in 3..4 && !shifted) 1e5 else if (i == 3) 1e3 else 10.0
            // Nor bent more sharply than the lines say, most of all where there are none.
            for (i in 0 until knots) out[k++] = ((if (i == 0) 0.0 else p[CAMERA + i - 1]) - 2 * p[CAMERA + i] + (if (i == knots - 1) 0.0 else p[CAMERA + i + 1])) * 100 * ((knots + 1) / 12.0).pow(1.5)
            return true
        }

        /** Levenberg and Marquardt's way to the least squares, with less weight for points that are far off. */
        fun solve(start: DoubleArray) {
            p = start
            val n = p.size
            var now = DoubleArray(count)
            if (!misses(p, now)) return
            var damp = 1e-3
            val moved = DoubleArray(count)
            val slopes = Array(n) { DoubleArray(count) }
            repeat(40) {
                for (i in 0 until count) weights[i] = 1 / max(1.0, abs(now[i]) / 2.5)
                misses(p, now)
                cost = sum(now)
                val here = now
                val all = IntStream.range(0, n).parallel().allMatch { j ->
                    val q = p.copyOf()
                    q[j] += 1e-5
                    val s = slopes[j]
                    misses(q, s).also { for (i in 0 until count) s[i] = (s[i] - here[i]) / 1e-5 }
                }
                if (!all) return
                val a = Array(n) { i -> DoubleArray(n + 1) { j -> var s = 0.0; for (k in 0 until count) s += weights[k] * slopes[i][k] * (if (j < n) slopes[j][k] else -now[k]); s } }
                var better = false
                for (attempt in 0 until 8) {
                    val step = solved(Array(n) { i -> a[i].copyOf().also { it[i] *= 1 + damp } }) ?: return
                    val q = DoubleArray(n) { p[it] + step[it].coerceIn(-0.3, 0.3) }
                    if (misses(q, moved) && sum(moved) < cost) {
                        val gain = cost - sum(moved)
                        p = q
                        now = moved.copyOf()
                        damp = max(1e-9, damp / 5)
                        better = gain > cost * 1e-5
                        cost -= gain
                        break
                    }
                    damp *= 6
                }
                if (!better) return
            }
        }

        private fun sum(m: DoubleArray): Double { var s = 0.0; for (i in m.indices) s += weights[i] * m[i] * m[i]; return s }

        /** From where to where the lines reach on the sheet. */
        fun ends(): Pair<Double, Double>? {
            val at = DoubleArray(2)
            val turn = turn()
            val z = curve()
            val x = lines.flatMap { l -> l.map { if (!meet(turn, z, centre.x - p[3], centre.y - p[4], it.x - p[3], it.y - p[4], at)) return null; at[0] } }
            return (x.min() to x.max()).takeIf { it.second - it.first > (x1 - x0) / 2 }
        }

        /** How far each line still is from straight, in the camera's units: means of a few points next to each other, so that one tall letter doesn't count as a bend. */
        fun offs(): List<Double> {
            val now = DoubleArray(count)
            if (!misses(p, now)) return lines.map { Double.MAX_VALUE }
            var k = 0
            return lines.map { l ->
                val off = now.copyOfRange(k, k + l.size)
                k += l.size
                val some = max(3, l.size / 6)
                val means = (0..l.size - some).map { i -> (i until i + some).sumOf { off[it] } / some }
                (means.max() - means.min()) / 2 * pixel
            }
        }

        /** How far the points of another line are from straight on this sheet, for the middle one of them. */
        fun middle(line: Array<Offset>): Double {
            val at = DoubleArray(2)
            val turn = turn()
            val z = curve()
            val y = line.map { if (!meet(turn, z, centre.x - p[3], centre.y - p[4], it.x - p[3], it.y - p[4], at)) return Double.MAX_VALUE; at[1] }
            val mid = y.sorted()[y.size / 2]
            return y.map { abs(it - mid) }.sorted()[y.size / 2]
        }

        fun off(): Double = offs().let { o -> sqrt(o.indices.sumOf { o[it] * o[it] * lines[it].size } / lines.sumOf { it.size }) }

        private fun solved(a: Array<DoubleArray>): DoubleArray? {
            val n = a.size
            for (c in 0 until n) {
                val top = (c until n).maxBy { abs(a[it][c]) }
                if (abs(a[top][c]) < 1e-12) return null
                a[c] = a[top].also { a[top] = a[c] }
                for (r in 0 until n) if (r != c) { val f = a[r][c] / a[c][c]; for (k in c..n) a[r][k] -= f * a[c][k] }
            }
            return DoubleArray(n) { a[it][n] / a[it][it] }
        }
    }
}

/** A smooth curve through [v] at places evenly spread from [from] to [to]; straight on beyond its ends. */
internal class Curve(private val from: Double, private val to: Double, private val v: DoubleArray) {
    private val n = v.size - 1
    private val step = (to - from) / n

    /** The curve's bend at each place: a natural cubic spline. */
    private val bend = DoubleArray(n + 1).also { m ->
        val c = DoubleArray(n + 1)
        for (i in 1 until n) {
            val d = 4 - c[i - 1]
            c[i] = 1 / d
            m[i] = (6 * (v[i - 1] - 2 * v[i] + v[i + 1]) / (step * step) - m[i - 1]) / d
        }
        for (i in n - 1 downTo 1) m[i] -= c[i] * m[i + 1]
    }

    fun at(x: Double): Double {
        if (x < from) return v[0] + slope(from) * (x - from)
        if (x > to) return v[n] + slope(to) * (x - to)
        val i = min(floor((x - from) / step).toInt(), n - 1)
        val b = (x - from) / step - i
        val a = 1 - b
        return a * v[i] + b * v[i + 1] + ((a * a * a - a) * bend[i] + (b * b * b - b) * bend[i + 1]) * step * step / 6
    }

    fun slope(x: Double): Double {
        val t = x.coerceIn(from, to)
        val i = min(floor((t - from) / step).toInt(), n - 1)
        val b = (t - from) / step - i
        val a = 1 - b
        return (v[i + 1] - v[i]) / step + ((1 - 3 * a * a) * bend[i] + (3 * b * b - 1) * bend[i + 1]) * step / 6
    }
}
