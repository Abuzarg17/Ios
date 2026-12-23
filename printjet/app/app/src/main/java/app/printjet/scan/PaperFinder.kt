package app.printjet.scan

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds the edges of a sheet or a card in a photo, on the phone, without a trained model: the
 * strongest straight lines in the picture, then the four of them that hold an evenly brighter (or
 * evenly darker) area with an edge along all its sides. The largest such area wins, so a table or
 * a picture printed on the page doesn't.
 */
object PaperFinder {

    /** The corners in [picture]'s pixels, or null if it isn't sure. A picture of 1000 pixels is enough; off the main thread. */
    fun find(picture: Bitmap): Corners? {
        val scale = max(picture.width, picture.height) / EDGE
        val w = max(1, (picture.width / scale).roundToInt())
        val h = max(1, (picture.height / scale).roundToInt())
        if (w < 40 || h < 40) return null
        // Halved step by step: a big step at once would skip pixels and leave jagged edges.
        var small = picture
        while (small.width >= w * 2) small = Bitmap.createScaledBitmap(small, max(w, small.width / 2), max(h, small.height / 2), true).also { if (small !== picture) small.recycle() }
        val fitted = Bitmap.createScaledBitmap(small, w, h, true)
        val pixels = IntArray(w * h)
        fitted.getPixels(pixels, 0, w, 0, 0, w, h)
        if (fitted !== picture) fitted.recycle()
        if (small !== picture && small !== fitted) small.recycle()
        return find(pixels, w, h)?.let { c -> Corners.of(c.all.map { Offset((it.x * scale).coerceIn(0f, picture.width.toFloat()), (it.y * scale).coerceIn(0f, picture.height.toFloat())) }) }
    }

    internal fun find(argb: IntArray, w: Int, h: Int): Corners? {
        val edges = Edges.of(argb, w, h)
        val lines = edges.lines()
        val flat = lines.filter { it.isFlat }.take(MOST)
        val upright = lines.filter { !it.isFlat }.take(MOST)
        // A sheet may run out of the picture on one side: there the picture's edge is its side.
        val flats = flat + Line(PI / 2, 0.0, 0, true) + Line(PI / 2, h - 1.0, 0, true)
        val uprights = upright + Line(0.0, 0.0, 0, true) + Line(0.0, w - 1.0, 0, true)

        var best: List<Offset>? = null
        var most = 0f
        for (a in flats.indices) for (b in a + 1 until flats.size) for (c in uprights.indices) for (d in c + 1 until uprights.size) {
            val four = listOf(flats[a], flats[b], uprights[c], uprights[d])
            if (four.count { it.isBorder } > 1) continue
            val (top, bottom) = if (flats[a].yAt(w / 2.0) < flats[b].yAt(w / 2.0)) flats[a] to flats[b] else flats[b] to flats[a]
            val (left, right) = if (uprights[c].xAt(h / 2.0) < uprights[d].xAt(h / 2.0)) uprights[c] to uprights[d] else uprights[d] to uprights[c]
            val quad = listOf(top.cross(left), top.cross(right), bottom.cross(right), bottom.cross(left)).map { it ?: return@map null }
            if (quad.any { it == null || it.x < -2 || it.y < -2 || it.x > w + 1 || it.y > h + 1 }) continue
            val points = quad.filterNotNull().map { Offset(it.x.coerceIn(0f, w - 1f), it.y.coerceIn(0f, h - 1f)) }
            if (!Corners.of(points).isSound(min(w, h) * 0.15f)) continue
            val share = area(points) / (w * h)
            if (share < SMALLEST) continue
            val score = edges.around(points, listOf(top.isBorder, right.isBorder, bottom.isBorder, left.isBorder)) ?: continue
            if (score + share * 0.6f > most) {
                most = score + share * 0.6f
                best = points
            }
        }
        val rough = best ?: return null
        return edges.fitted(rough)?.takeIf { it.isSound(min(w, h) * 0.15f) }
    }

    private fun area(p: List<Offset>): Float = abs(p.indices.sumOf { i -> val n = p[(i + 1) % 4]; (p[i].x * n.y - n.x * p[i].y).toDouble() }).toFloat() / 2

    /** The points with x cos + y sin = [far]; [turn] is the direction across the line. */
    private class Line(val turn: Double, val far: Double, val votes: Int, val isBorder: Boolean = false) {
        val isFlat get() = abs(sin(turn)) > abs(cos(turn))
        fun yAt(x: Double) = (far - x * cos(turn)) / sin(turn)
        fun xAt(y: Double) = (far - y * sin(turn)) / cos(turn)
        fun cross(o: Line): Offset? {
            val d = cos(turn) * sin(o.turn) - sin(turn) * cos(o.turn)
            if (abs(d) < 0.3) return null
            return Offset(((far * sin(o.turn) - o.far * sin(turn)) / d).toFloat(), ((o.far * cos(turn) - far * cos(o.turn)) / d).toFloat())
        }
    }

    /** Where the picture changes, how much and in which direction (towards the brighter side), thinned to lines of one pixel. */
    private class Edges(val w: Int, val h: Int, val dx: FloatArray, val dy: FloatArray, val on: BooleanArray) {

        /** The strongest lines, by voting: each edge pixel for the lines through it that run as it does. */
        fun lines(): List<Line> {
            val reach = hypot(w.toDouble(), h.toDouble()).toInt() + 2
            val votes = Array(TURNS) { IntArray(reach * 2) }
            for (i in on.indices) if (on[i]) {
                val own = Math.atan2(dy[i].toDouble(), dx[i].toDouble()).let { if (it < 0) it + PI else it }
                val at = (own / PI * TURNS).roundToInt()
                for (k in at - 4..at + 4) {
                    val turn = k.mod(TURNS)
                    val far = (i % w) * COS[turn] + (i / w) * SIN[turn]
                    votes[turn][(far + reach).roundToInt().coerceIn(0, reach * 2 - 1)]++
                }
            }
            val found = ArrayList<Line>()
            val least = min(w, h) / 6
            repeat(MOST * 4) {
                var turn = 0
                var far = 0
                var most = 0
                for (a in 0 until TURNS) for (f in votes[a].indices) if (votes[a][f] > most) { most = votes[a][f]; turn = a; far = f }
                if (most < least) return found
                found += Line(turn * PI / TURNS, (far - reach).toDouble(), most)
                // What is next to it is the same line again.
                for (a in turn - 5..turn + 5) {
                    val wrapped = a.mod(TURNS)
                    val centre = if (a in 0 until TURNS) far else 2 * reach - far
                    for (f in centre - 6..centre + 6) if (f in 0 until reach * 2) votes[wrapped][f] = 0
                }
            }
            return found
        }

        /**
         * How well the outline [points] follows edges, 0 to 1: on all sides, with the inside
         * brighter all around or darker all around. Null if one side has none.
         */
        fun around(points: List<Offset>, borders: List<Boolean>): Float? {
            val brighter = FloatArray(4)
            val darker = FloatArray(4)
            for (side in 0..3) {
                if (borders[side]) { brighter[side] = BORDER; darker[side] = BORDER; continue }
                val a = points[side]
                val b = points[(side + 1) % 4]
                val long = (b - a).getDistance()
                val along = (b - a) / long
                // To the inside: the points go round clockwise.
                val inwards = Offset(-along.y, along.x)
                val steps = max(12, (long / 3).toInt())
                var plus = 0
                var minus = 0
                for (s in 0 until steps) {
                    val p = a + along * (long * (s + 0.5f) / steps)
                    var hit = 0f
                    for (off in -2..2) {
                        val x = (p.x + inwards.x * off).roundToInt()
                        val y = (p.y + inwards.y * off).roundToInt()
                        if (x !in 0 until w || y !in 0 until h || !on[y * w + x]) continue
                        val i = y * w + x
                        val across = (dx[i] * inwards.x + dy[i] * inwards.y) / hypot(dx[i], dy[i])
                        if (abs(across) > 0.9f) { hit = across; break }
                    }
                    if (hit > 0) plus++ else if (hit < 0) minus++
                }
                brighter[side] = plus.toFloat() / steps
                darker[side] = minus.toFloat() / steps
            }
            return listOf(brighter, darker).filter { it.min() >= SIDE && it.average() >= ALL }.maxOfOrNull { it.average().toFloat() }
        }

        /** The same outline, each side laid through the edge pixels near it. */
        fun fitted(points: List<Offset>): Corners? {
            val sides = (0..3).map { side ->
                val a = points[side]
                val b = points[(side + 1) % 4]
                val long = (b - a).getDistance()
                val along = (b - a) / long
                val across = Offset(-along.y, along.x)
                val near = ArrayList<Offset>()
                for (s in (long * 0.04f).toInt()..(long * 0.96f).toInt()) for (off in -3..3) {
                    val p = a + along * s.toFloat() + across * off.toFloat()
                    val x = p.x.roundToInt()
                    val y = p.y.roundToInt()
                    if (x in 0 until w && y in 0 until h && on[y * w + x] && abs(dx[y * w + x] * across.x + dy[y * w + x] * across.y) > 0.9f * hypot(dx[y * w + x], dy[y * w + x])) near += Offset(x.toFloat(), y.toFloat())
                }
                if (near.size < long * 0.3f) return@map a to along
                // The direction in which the points spread most.
                val mean = near.fold(Offset.Zero) { m, p -> m + p } / near.size.toFloat()
                var xx = 0.0
                var xy = 0.0
                var yy = 0.0
                for (p in near) { val d = p - mean; xx += d.x * d.x; xy += d.x * d.y; yy += d.y * d.y }
                val turn = 0.5 * Math.atan2(2 * xy, xx - yy)
                mean to Offset(cos(turn).toFloat(), sin(turn).toFloat())
            }
            val corners = (0..3).map { i ->
                val (p, d) = sides[(i + 3) % 4]
                val (q, e) = sides[i]
                val cross = d.x * e.y - d.y * e.x
                if (abs(cross) < 0.2f) return null
                val t = ((q.x - p.x) * e.y - (q.y - p.y) * e.x) / cross
                // From the middle of a pixel to the picture's own measure.
                val at = p + d * t + Offset(0.5f, 0.5f)
                Offset(at.x.coerceIn(0f, w.toFloat()), at.y.coerceIn(0f, h.toFloat()))
            }
            return Corners.of(corners)
        }

        companion object {
            fun of(argb: IntArray, w: Int, h: Int): Edges {
                val dx = FloatArray(w * h)
                val dy = FloatArray(w * h)
                val size = FloatArray(w * h)
                for (c in 0..2) {
                    val v = blurred(FloatArray(w * h) { (argb[it] shr (8 * c) and 0xFF).toFloat() }, w, h)
                    for (y in 1 until h - 1) for (x in 1 until w - 1) {
                        val i = y * w + x
                        val gx = (v[i - w + 1] + 2 * v[i + 1] + v[i + w + 1] - v[i - w - 1] - 2 * v[i - 1] - v[i + w - 1]) / 8
                        val gy = (v[i + w - 1] + 2 * v[i + w] + v[i + w + 1] - v[i - w - 1] - 2 * v[i - w] - v[i - w + 1]) / 8
                        // The colour in which the edge is clearest: white paper on light wood shows in blue.
                        val s = sqrt(gx * gx + gy * gy)
                        if (s > size[i]) { size[i] = s; dx[i] = gx; dy[i] = gy }
                    }
                }
                val sorted = size.sortedArray()
                val limit = max(LEAST, sorted[(sorted.size * 0.8f).toInt()])
                val on = BooleanArray(w * h)
                for (y in 1 until h - 1) for (x in 1 until w - 1) {
                    val i = y * w + x
                    if (size[i] < limit) continue
                    val sx = (dx[i] / size[i]).roundToInt()
                    val sy = (dy[i] / size[i]).roundToInt()
                    val step = sy * w + sx
                    on[i] = size[i] >= size[i - step] && size[i] >= size[i + step]
                }
                return Edges(w, h, dx, dy, on)
            }

            private fun blurred(v: FloatArray, w: Int, h: Int): FloatArray {
                fun pass(from: FloatArray, step: Int, at: (Int) -> Int, last: Int) = FloatArray(w * h) { i ->
                    val p = at(i)
                    fun of(d: Int) = from[i + (p + d).coerceIn(0, last) * step - p * step]
                    (of(-2) + 4 * of(-1) + 6 * from[i] + 4 * of(1) + of(2)) / 16
                }
                return pass(pass(v, 1, { it % w }, w - 1), w, { it / w }, h - 1)
            }
        }
    }

    /** Long edge of the copy that is searched. */
    private const val EDGE = 480f
    /** How many lines of each direction are tried. */
    private const val MOST = 12
    private const val TURNS = 180
    private val COS = DoubleArray(TURNS) { cos(it * PI / TURNS) }
    private val SIN = DoubleArray(TURNS) { sin(it * PI / TURNS) }
    /** The least change from one pixel to the next that counts as an edge, of 255. */
    private const val LEAST = 2.5f
    /** The least part of the picture a sheet takes. */
    private const val SMALLEST = 0.12f
    /** The least part of a side, and of all sides together, that must lie on an edge. */
    private const val SIDE = 0.5f
    private const val ALL = 0.72f
    /** What a side at the picture's own edge counts. */
    private const val BORDER = 0.6f
}
