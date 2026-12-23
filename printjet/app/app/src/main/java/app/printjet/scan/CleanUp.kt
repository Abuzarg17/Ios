package app.printjet.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What can be put right on a page, besides its filter. Kept as settings of the page, so each can be taken back. */
enum class Fix(val label: String, /** When there is nothing for it to do. */ val none: String) {
    /** Unlike the others it needs more than the page as it is: [ScanPage.flat], see [Flatten]. */
    CURVES("Curves", "No curved lines of text were found on this page."),
    LIGHT("Shadows", "The light on this page is even already."),
    SHARPEN("Blur", "This page is as sharp as it can get."),
    FINGERS("Fingers", "No fingers were found at the edges of this page."),
    EDGES("Edges", "Nothing but paper was found at the edges of this page.")
}

object CleanUp {

    /** Which of the fixes would do something for the picture. */
    fun needed(page: Pixels): Set<Fix> {
        val small = Small.of(page)
        return buildSet {
            val (dark, bright) = Light.of(small).range()
            val paper = small.paper()
            if (dark < bright * 0.9f || paper.min() < paper.max() * 0.9f) add(Fix.LIGHT)
            if (softness(page) in SOFT) add(Fix.SHARPEN)
            if (Patch.fingers(small) != null) add(Fix.FINGERS)
            if (Patch.table(small) != null) add(Fix.EDGES)
        }
    }

    /**
     * How soft the edges of letters are: over how many thousandths of the page the brightness
     * goes from ink to paper, for the clearest tenth of the places with writing. 0 without any.
     */
    internal fun softness(page: Pixels): Float {
        val w = page.width
        val h = page.height
        val reach = max(4, max(w, h) / 200)
        val rows = IntArray(w)
        val found = ArrayList<Float>()
        for (y in 0 until h step max(1, h / 300)) {
            page.read(y, 1, rows)
            var x = reach
            while (x < w - reach) {
                var low = 255
                var high = 0
                var steep = 0
                for (i in x - reach..x + reach) {
                    val v = DocFilter.luma(rows[i])
                    low = min(low, v)
                    high = max(high, v)
                    if (i > x - reach) steep = max(steep, abs(v - DocFilter.luma(rows[i - 1])))
                }
                if (high - low > 70 && steep > 0) found += (high - low).toFloat() / steep
                x += reach
            }
        }
        if (found.size < 40) return 0f
        found.sort()
        return found[found.size / 10] * 1000 / max(w, h)
    }

    /** Below, letters are crisp; above, there is too little left to work with. */
    private val SOFT = 1.6f..8f
}

/**
 * Places at the edge of a page that aren't paper (a finger that held it, the table where a corner
 * is folded or torn), to be covered with the paper's colour from around them.
 */
internal class Patch private constructor(private val small: Small, val mask: BooleanArray) {

    private val light = Light.of(small, mask)

    /** Paints over the masked places in [band], rows [first]… of a picture of [w] x [h]. */
    fun cover(band: IntArray, first: Int, rows: Int, w: Int, h: Int) {
        val r = FloatArray(w)
        val g = FloatArray(w)
        val b = FloatArray(w)
        val sw = small.width
        for (row in 0 until rows) {
            val y = first + row
            val fy = ((y + 0.5f) / small.cell - 0.5f).coerceIn(0f, small.height - 1f)
            val y0 = fy.toInt()
            val y1 = min(y0 + 1, small.height - 1)
            if ((0 until sw).none { mask[y0 * sw + it] || mask[y1 * sw + it] }) continue
            light.row(y, w, h, r, g, b)
            for (x in 0 until w) {
                val fx = ((x + 0.5f) / small.cell - 0.5f).coerceIn(0f, sw - 1f)
                val x0 = fx.toInt()
                val x1 = min(x0 + 1, sw - 1)
                val tx = fx - x0
                val ty = fy - y0
                fun at(yy: Int, xx: Int) = if (mask[yy * sw + xx]) 1f else 0f
                val on = (at(y0, x0) * (1 - tx) + at(y0, x1) * tx) * (1 - ty) + (at(y1, x0) * (1 - tx) + at(y1, x1) * tx) * ty
                if (on == 0f) continue
                val i = row * w + x
                fun mix(c: Int, paper: Float) = (c + (paper - c) * on).toInt()
                band[i] = (0xFF shl 24) or (mix(band[i] shr 16 and 0xFF, r[x]) shl 16) or (mix(band[i] shr 8 and 0xFF, g[x]) shl 8) or mix(band[i] and 0xFF, b[x])
            }
        }
    }

    companion object {
        fun of(small: Small, fixes: Set<Fix>): Patch? {
            val fingers = if (Fix.FINGERS in fixes) fingers(small) else null
            val table = if (Fix.EDGES in fixes) table(small) else null
            val mask = if (fingers != null && table != null) BooleanArray(fingers.size) { fingers[it] || table[it] } else fingers ?: table
            return mask?.let { Patch(small, it) }
        }

        /** Skin, seen by its colour compared with the paper's, that comes in from the edge. */
        fun fingers(small: Small): BooleanArray? {
            val paper = small.paper()
            return fromTheEdge(small) { p ->
                val r = (p shr 16 and 0xFF) / paper[0]
                val g = (p shr 8 and 0xFF) / paper[1]
                val b = (p and 0xFF) / paper[2]
                // Skin of any shade: more red than green, more green than blue, neither pale nor glaring.
                val strong = (r - b) / max(r, 0.01f)
                r in 0.18f..1.05f && r > g * 1.08f && g > b * 0.98f && strong in 0.2f..0.72f && (r - g) < (r - b) * 0.9f
            }
        }

        /** Much darker than paper, right from the edge. */
        fun table(small: Small): BooleanArray? {
            val paper = small.paper()
            val limit = (0.299f * paper[0] + 0.587f * paper[1] + 0.114f * paper[2]) * 0.55f
            return fromTheEdge(small) { DocFilter.luma(it) < limit }
        }

        /** The spots of [isIt] that touch the edge, are neither tiny nor a large part of the page, a little widened; null if there are none. */
        private fun fromTheEdge(small: Small, isIt: (Int) -> Boolean): BooleanArray? {
            val w = small.width
            val h = small.height
            val seen = BooleanArray(w * h)
            val found = BooleanArray(w * h)
            var any = false
            for (start in 0 until w * h) {
                val edge = start % w == 0 || start % w == w - 1 || start < w || start >= w * (h - 1)
                if (!edge || seen[start] || !isIt(small.argb[start])) continue
                val spot = ArrayList<Int>()
                spot += start
                seen[start] = true
                var next = 0
                var deep = 0
                while (next < spot.size) {
                    val i = spot[next++]
                    val x = i % w
                    val y = i / w
                    deep = max(deep, min(min(x, w - 1 - x), min(y, h - 1 - y)))
                    for (n in intArrayOf(if (x > 0) i - 1 else i, if (x < w - 1) i + 1 else i, if (y > 0) i - w else i, if (y < h - 1) i + w else i)) {
                        if (!seen[n] && isIt(small.argb[n])) { seen[n] = true; spot += n }
                    }
                }
                val share = spot.size.toFloat() / (w * h)
                if (share !in 0.001f..0.12f || deep < min(w, h) / 60) continue
                any = true
                spot.forEach { found[it] = true }
            }
            if (!any) return null
            // Its blurred rim, and the shadow right next to it.
            val wide = max(2, max(w, h) / 80)
            val out = found.copyOf()
            for (i in found.indices) if (found[i]) {
                val x = i % w
                val y = i / w
                for (dy in -wide..wide) for (dx in -wide..wide) if (dx * dx + dy * dy <= wide * wide && x + dx in 0 until w && y + dy in 0 until h) out[(y + dy) * w + x + dx] = true
            }
            return out
        }
    }
}
