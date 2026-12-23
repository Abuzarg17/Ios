package app.printjet.sign

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.ui.geometry.Offset
import app.printjet.scan.Corners
import app.printjet.scan.PaperFinder
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finds signatures in a photo or a picture of a page, on the phone. No learned model: it looks for
 * ink that is much taller than the print around it, thin for its size, open, without the straight
 * stems of printed letters, and not a line, a frame, a stamp or a picture. It suggests; the user
 * decides. What it can't tell apart is a signature no taller than the print, and one that looks
 * like print.
 */
object SignatureFinder {

    /**
     * Boxes around what looks like signatures, with a little space, in [picture]'s pixels, in
     * reading order; at most [MOST]. Off the main thread.
     */
    fun find(picture: Bitmap): List<Rect> {
        val k = min(1f, EDGE / max(picture.width, picture.height))
        val small = if (k < 1f) Bitmap.createScaledBitmap(picture, (picture.width * k).roundToInt().coerceAtLeast(1), (picture.height * k).roundToInt().coerceAtLeast(1), true) else picture
        val paper = PaperFinder.find(small)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        val w = small.width
        val h = small.height
        if (small !== picture) small.recycle()
        val page = Page(pixels, w, h)
        // The paper's own edge is dark; what is found has to be inside it.
        val inside = paper?.all?.takeIf(page::isPaper)?.let { c -> Rect(c.minOf { it.x }.toInt(), c.minOf { it.y }.toInt(), c.maxOf { it.x }.toInt(), c.maxOf { it.y }.toInt()) }
        return page.signatures(inside).map { b ->
            val space = 3 + max(b.width(), b.height()) * 0.03f
            Rect(
                ((b.left - space) / k).toInt().coerceAtLeast(0), ((b.top - space) / k).toInt().coerceAtLeast(0),
                ((b.right + space) / k).roundToInt().coerceAtMost(picture.width), ((b.bottom + space) / k).roundToInt().coerceAtMost(picture.height)
            )
        }
    }

    /** Whether the paper in [picture] ends at [corners], which PaperFinder found: a table printed on it doesn't. Off the main thread. */
    fun isPaper(picture: Bitmap, corners: Corners): Boolean {
        val pixels = IntArray(picture.width * picture.height)
        picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
        return Page(pixels, picture.width, picture.height).isPaper(corners.all)
    }

    const val MOST = 8

    /** Long edge of the picture looked at: print of 8 points on A4 is then about 7 pixels high. */
    private const val EDGE = 1400f
}

/** A piece of connected ink. [edge] is the length of its outline; [stems] how much of that is straight up or across. */
private class Part(val label: Int) {
    var left = Int.MAX_VALUE
    var top = Int.MAX_VALUE
    var right = 0
    var bottom = 0
    var area = 0
    var edge = 0
    var stems = 0
    var print = false

    val width get() = right - left
    val height get() = bottom - top
    val filled get() = area.toFloat() / (width * height)

    /** The outline has two sides; slanted lines have a longer one than they look. */
    val stroke get() = 1.7f * area / edge
    val straight get() = stems.toFloat() / edge
}

private class Group(first: Part) {
    val parts = mutableListOf(first)
    val box = Rect(first.left, first.top, first.right, first.bottom)

    fun add(p: Part) {
        parts += p
        box.union(p.left, p.top, p.right, p.bottom)
    }
}

private class Page(private val pixels: IntArray, private val w: Int, private val h: Int) {

    private val long = max(w, h)
    private val grey = IntArray(w * h) { i -> pixels[i].let { ((it shr 16 and 255) * 77 + (it shr 8 and 255) * 150 + (it and 255) * 29) shr 8 } }
    private val ink = inked()

    fun signatures(inside: Rect?): List<Rect> {
        // Seals first: taking out lines would break their rings. What stands in one belongs to it.
        val seals = parts().filter { it.height > long * 0.05f && it.stroke < it.height * 0.06f && isRing(it) }
        for (i in ink.indices) if (labels[i] != 0 && seals.any { it.label == labels[i] }) ink[i] = false
        removeLines(across = true)
        removeLines(across = false)
        val parts = parts().filter { p ->
            p.area >= 6 && seals.none { p.left >= it.left && p.right <= it.right && p.top >= it.top && p.bottom <= it.bottom } && max(p.width, p.height) >= 4 && !p.touchesDark() &&
                (inside == null || inside.contains((p.left + p.right) / 2, (p.top + p.bottom) / 2))
        }
        val letters = parts.filter { it.height in 5..long / 20 && it.width < it.height * 3 && it.filled > 0.15f }.map { it.height }.sorted()
        // The height of small letters on this page; none on a photo of only a signature.
        val print = if (letters.size >= 25) letters[letters.size / 2].toFloat() else null
        val least = max(long * 0.018f, (print ?: 0f) * 2.3f)
        markPrint(parts, least)
        markHeadings(parts, least)

        val seeds = parts.filter { !it.print && it.height >= least && it.width >= least * 0.4f && mayBeInk(it, print == null) }
        val groups = mutableListOf<Group>()
        val left = parts.filter { !it.print && it !in seeds && !it.isRest() && it.height < long * 0.3f && it.width < long * 0.5f }.toMutableList()
        for (s in seeds.sortedByDescending { it.width * it.height }) {
            if (groups.any { s in it.parts }) continue
            val g = Group(s).also { groups += it }
            // Letters of the same signature that don't touch, dots and the like.
            val reach = max(s.height * 0.45f, least * 0.6f).coerceAtMost(least * 3).toInt()
            var grown = true
            while (grown) {
                grown = false
                for (from in listOf(seeds, left)) for (p in from) {
                    if (groups.any { p in it.parts }) continue
                    val near = p.left < g.box.right + reach && p.right > g.box.left - reach && p.top < g.box.bottom + reach / 3 && p.bottom > g.box.top - reach / 3
                    if (near) {
                        g.add(p)
                        grown = true
                    }
                }
            }
        }
        return groups.filter { it.box.width() >= least * 1.5f }.sortedByDescending { it.box.width() * it.box.height() }.take(SignatureFinder.MOST)
            .map { it.box }.sortedWith(compareBy({ it.centerY() / (least * 3).toInt() }, { it.left }))
    }

    /**
     * Whether the paper ends at this outline. Without the paper's edge in the picture, the largest
     * frame in it is a table on the page: there the paper goes on, equally bright, on the other side.
     */
    fun isPaper(corners: List<Offset>): Boolean {
        val far = long * 0.012f
        val ends = corners.indices.mapNotNull { i ->
            val a = corners[i]
            val along = (corners[(i + 1) % 4] - a).let { it / it.getDistance() }
            val length = (corners[(i + 1) % 4] - a).getDistance()
            val inwards = Offset(-along.y, along.x)
            fun middle(off: Float): Int? = (1..40).mapNotNull { n ->
                val p = a + along * (length * n / 41f) + inwards * off
                if (p.x < 0 || p.y < 0 || p.x >= w || p.y >= h) null else grey[p.y.toInt() * w + p.x.toInt()]
            }.sorted().let { it.getOrNull(it.size / 2) }
            // A side at the picture's own edge has no other side.
            val beyond = middle(-far) ?: return@mapNotNull null
            abs(beyond - (middle(far) ?: return@mapNotNull null)) > 12
        }
        return ends.isEmpty() || ends.count { it } * 2 > ends.size
    }

    /** Darker than the paper around it, by a share of its brightness: shadows don't count. */
    private fun inked(): BooleanArray {
        val sum = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0L
            for (x in 0 until w) {
                row += grey[y * w + x]
                sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + row
            }
        }
        val r = long / 28 + 2
        return BooleanArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val x0 = max(0, x - r); val x1 = min(w, x + r + 1)
            val y0 = max(0, y - r); val y1 = min(h, y + r + 1)
            val around = (sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] - sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0]).toFloat() / ((x1 - x0) * (y1 - y0))
            around - grey[i] > max(14f, around * 0.14f)
        }
    }

    /**
     * Takes ruled lines and frames out of the ink, so what stands on them comes free: long thin
     * runs of pixels, linked where they step up or down by one, that lie on a straight line.
     */
    private fun removeLines(across: Boolean) {
        val n = if (across) w else h
        val m = if (across) h else w
        fun at(a: Int, b: Int) = if (across) b * w + a else a * w + b
        val run = 12
        val on = BooleanArray(w * h)
        for (b in 0 until m) {
            var from = -1
            for (a in 0..n) {
                val inked = a < n && ink[at(a, b)]
                if (inked && from < 0) from = a
                if (!inked && from >= 0) {
                    if (a - from >= run) for (i in from until a) on[at(i, b)] = true
                    from = -1
                }
            }
        }
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        val found = IntArray(w * h)
        for (start in on.indices) {
            if (!on[start] || seen[start]) continue
            var size = 0
            var top = 0
            stack[top++] = start
            seen[start] = true
            while (top > 0) {
                val i = stack[--top]
                found[size++] = i
                val x = i % w
                val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val j = ny * w + nx
                    if (on[j] && !seen[j]) { seen[j] = true; stack[top++] = j }
                }
            }
            if (size >= long * 0.07f) straightLine(found, size, across)
        }
    }

    /** Takes the first [size] pixels of [run] out of the ink if most of them lie on one straight line; what crosses it there may stay. */
    private fun straightLine(run: IntArray, size: Int, across: Boolean) {
        var slope = 0.0
        var base = 0.0
        fun a(i: Int) = if (across) i % w else i / w
        fun away(i: Int) = abs((if (across) i / w else i % w) - (base + slope * a(i)))
        var reach = Double.MAX_VALUE
        // Fitted several times, each time without what is far from the line before.
        repeat(6) {
            var n = 0; var sa = 0.0; var sb = 0.0; var saa = 0.0; var sab = 0.0; var off = 0.0
            for (k in 0 until size) {
                val i = run[k]
                if (away(i) > reach) continue
                val x = a(i).toDouble()
                val y = (if (across) i / w else i % w).toDouble()
                n++; sa += x; sb += y; saa += x * x; sab += x * y
            }
            if (n == 0) return
            slope = (n * sab - sa * sb) / (n * saa - sa * sa).coerceAtLeast(1.0)
            base = (sb - slope * sa) / n
            for (k in 0 until size) if (away(run[k]) <= reach) off += away(run[k]).let { it * it }
            reach = max(1.5, 1.6 * sqrt(off / n))
        }
        val on = (0 until size).filter { away(run[it]) <= reach }
        val length = on.maxOf { a(run[it]) } - on.minOf { a(run[it]) } + 1
        if (length >= long * 0.07f && on.size >= size * 0.35f && on.size <= length * 9 && on.size >= length * 0.8f && reach <= 1.5 + on.size.toFloat() / length * 0.6f) {
            for (k in on) ink[run[k]] = false
        }
    }

    private lateinit var labels: IntArray

    private fun parts(): List<Part> {
        labels = IntArray(w * h)
        val parts = mutableListOf<Part>()
        val stack = IntArray(w * h)
        for (start in ink.indices) {
            if (!ink[start] || labels[start] != 0) continue
            val label = parts.size + 1
            val p = Part(label).also { parts += it }
            var top = 0
            stack[top++] = start
            labels[start] = label
            while (top > 0) {
                val i = stack[--top]
                val x = i % w
                val y = i / w
                p.area++
                p.left = min(p.left, x); p.right = max(p.right, x + 1)
                p.top = min(p.top, y); p.bottom = max(p.bottom, y + 1)
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    val out = nx < 0 || ny < 0 || nx >= w || ny >= h
                    if ((dx == 0) != (dy == 0) && (out || !ink[ny * w + nx])) p.edge++
                    if (out) continue
                    val j = ny * w + nx
                    if (ink[j] && labels[j] == 0) { labels[j] = label; stack[top++] = j }
                }
            }
        }
        countStems(parts, upright = true)
        countStems(parts, upright = false)
        return parts
    }

    /** The straight pieces of each outline: at least a third as long as the letter is high. */
    private fun countStems(parts: List<Part>, upright: Boolean) {
        val n = if (upright) h else w
        val m = if (upright) w else h
        fun label(a: Int, b: Int) = if (b < 0 || b >= m) 0 else labels[if (upright) a * w + b else b * w + a]
        for (side in intArrayOf(-1, 1)) for (b in 0 until m) {
            var owner = 0
            var length = 0
            for (a in 0..n) {
                val here = if (a < n) label(a, b).takeIf { it != 0 && label(a, b + side) == 0 } ?: 0 else 0
                if (here != owner) {
                    if (owner != 0) parts[owner - 1].let { if (length >= max(5f, it.height * 0.3f)) it.stems += length }
                    owner = here
                    length = 0
                }
                length++
            }
        }
    }

    /** Its box reaches into what isn't paper: a table edge, a finger, the background. */
    private fun Part.touchesDark(): Boolean {
        val atEdge = left <= 1 || top <= 1 || right >= w - 1 || bottom >= h - 1
        if (atEdge && (width > w * 0.4f || height > h * 0.4f || filled > 0.5f)) return true
        return dark(left - 4, top - 4) || dark(right + 4, top - 4) || dark(left - 4, bottom + 4) || dark(right + 4, bottom + 4) ||
            dark((left + right) / 2, top - 4) || dark((left + right) / 2, bottom + 4)
    }

    /** The brightest of every square of 1/40 of the picture: paper, whatever is written on it. */
    private val square = long / 40 + 1
    private val tiles = (w + square - 1) / square
    private val light = IntArray(tiles * ((h + square - 1) / square)).also { l ->
        val seen = IntArray(256)
        for (i in l.indices) {
            seen.fill(0)
            var n = 0
            for (y in i / tiles * square until min(h, (i / tiles + 1) * square)) for (x in i % tiles * square until min(w, (i % tiles + 1) * square)) { seen[grey[y * w + x]]++; n++ }
            var most = n / 10
            var v = 255
            while (v > 0 && most >= seen[v]) most -= seen[v--]
            l[i] = v
        }
    }
    private val paperLight = light.sorted().let { it[it.size * 7 / 10] }

    private fun dark(x: Int, y: Int) = light[(y.coerceIn(0, h - 1) / square) * tiles + x.coerceIn(0, w - 1) / square] < paperLight * 0.5f

    /** Letters that stand in a row with others like them are print, or writing in a line of text. */
    private fun markPrint(parts: List<Part>, least: Float) {
        val row = parts.filter { it.height < least && it.width < least * 6 }.sortedBy { it.left }
        val buckets = row.groupBy { (it.top + it.bottom) / 2 / BUCKET }
        val next = HashMap<Part, Part>()
        val follows = HashSet<Part>()
        for (p in row) {
            val gap = max(least * 0.7f, p.height.toFloat())
            val b = (p.top + p.bottom) / 2 / BUCKET
            val q = (b - 2..b + 2).flatMap { buckets[it].orEmpty() }.filter {
                it !== p && it.left > p.left && it.left - p.right < gap && min(it.bottom, p.bottom) - max(it.top, p.top) > min(it.height, p.height) * 0.4f
            }.minByOrNull { it.left } ?: continue
            next[p] = q
            follows += q
        }
        for (first in row) {
            if (first in follows || first !in next) continue
            val chain = generateSequence(first) { next[it] }.toList()
            if (chain.size >= 4) chain.forEach { it.print = true }
        }
    }

    /** Large print: letters next to each other that have, together, many straight stems. */
    private fun markHeadings(parts: List<Part>, least: Float) {
        val big = parts.filter { !it.print && it.height >= least && it.width < it.height * 6 }.toMutableList()
        while (big.isNotEmpty()) {
            val row = mutableListOf(big.removeAt(0))
            var at = 0
            while (at < row.size) {
                val p = row[at++]
                val near = big.filter { q ->
                    q.left - p.right < p.height && p.left - q.right < p.height && min(q.bottom, p.bottom) - max(q.top, p.top) > min(q.height, p.height) * 0.6f && q.height < p.height * 2 && p.height < q.height * 2
                }
                row += near
                big -= near.toSet()
            }
            // A signature is seldom so many separate letters: then fewer stems are enough.
            if (row.sumOf { it.stems } > row.sumOf { it.edge } * (if (row.size >= 5) 0.12f else 0.2f)) row.forEach { it.print = true }
        }
    }

    /** What is left of a line where something crosses it. */
    private fun Part.isRest() = straight > 0.5f && (max(width, height) > 14 || min(width, height) <= 2)

    /** Open and thin, as a pen writes: no picture, no blot, no frame. A photo of the signature [alone] may be full of it. */
    private fun mayBeInk(p: Part, alone: Boolean): Boolean =
        p.filled < 0.55f && p.stroke < p.height * 0.28f && p.straight < 0.2f && (alone || p.width < w * 0.7f && p.height < long * 0.35f)

    /** The outermost ink lies on a circle or an ellipse all around: a seal. */
    private fun isRing(p: Part): Boolean {
        if (p.width > p.height * 2.2f || p.height > p.width * 2.2f) return false
        val cx = (p.left + p.right) / 2f
        val cy = (p.top + p.bottom) / 2f
        val far = FloatArray(36)
        for (y in p.top until p.bottom) for (x in p.left until p.right) {
            if (labels[y * w + x] != p.label) continue
            val dx = (x + 0.5f - cx) / (p.width / 2f)
            val dy = (y + 0.5f - cy) / (p.height / 2f)
            val turn = ((Math.toDegrees(atan2(dy, dx).toDouble()) + 360) / 10).toInt() % 36
            far[turn] = max(far[turn], hypot(dx, dy))
        }
        return far.count { it in 0.9f..1.1f } >= 32
    }

    private companion object { const val BUCKET = 8 }
}
