package app.printjet.pages

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/** Where a number or the footer's lines stand between the page's edges. */
enum class Side { LEFT, CENTRE, RIGHT }

enum class NumberFormat { PLAIN, PAGE, OF;

    fun text(n: Int, of: Int) = when (this) {
        PLAIN -> "$n"
        PAGE -> "Page $n"
        OF -> "Page $n of $of"
    }
}

/** What numbers and the footer share. [size] is 2500 times a letter's height as a part of the page's, so it looks the same on every paper. */
const val MIN_SIZE = 8
const val MAX_SIZE = 240
private const val SIZE = 64

/** A frame is 1 to 4 lines high, and its sides are at most this far from the page's edges, as a part of its width. */
const val MAX_LINES = 4
const val MAX_MARGIN = 0.3f
private const val MARGIN = 0.05f
const val STAMP_BLACK = 0xFF000000.toInt()

/** The page numbers: each page's place in the document. */
data class Numbering(
    val format: NumberFormat = NumberFormat.PLAIN,
    val size: Int = SIZE,
    val side: Side = Side.LEFT,
    val top: Boolean = false,
    val color: Int = STAMP_BLACK,
    /** Also on the first page; the second is 2 either way. */
    val first: Boolean = true,
    /** Its frame: how far from the page's left and right edge, as a part of its width, and how many lines high. The number stands at the inner edge. */
    val margin: Float = MARGIN,
    val lines: Int = 1
) {
    fun toJson(): JSONObject = JSONObject().put("format", format.name).put("size", size).put("side", side.name).put("top", top).put("color", color).put("first", first)
        .put("margin", margin.toDouble()).put("lines", lines)

    companion object {
        fun of(o: JSONObject?) = if (o == null) Numbering() else Numbering(
            pick(o, "format", NumberFormat.PLAIN), o.optInt("size", SIZE).coerceIn(MIN_SIZE, MAX_SIZE), pick(o, "side", Side.LEFT),
            o.optBoolean("top"), o.optInt("color", STAMP_BLACK), o.optBoolean("first", true),
            o.optDouble("margin", MARGIN.toDouble()).toFloat().coerceIn(0f, MAX_MARGIN), o.optInt("lines", 1).coerceIn(1, MAX_LINES)
        )
    }
}

/** One text at the bottom of every page. */
data class Footer(
    val text: String = "",
    val letters: Letters = Letters.SANS,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val size: Int = SIZE,
    val side: Side = Side.LEFT,
    val color: Int = STAMP_BLACK,
    val first: Boolean = true,
    /** Its frame: where it starts and how wide it is, as parts of the page's width, and how many lines high. The text begins at its upper edge. */
    val left: Float = MARGIN,
    val width: Float = 1 - 2 * MARGIN,
    val lines: Int = 1
) {
    /** The frame after its left or right side was moved: at least [MIN_WIDTH] wide, at most [MAX_MARGIN] from the page's edges. */
    fun framed(newLeft: Float = left, newRight: Float = left + width): Footer {
        val l = newLeft.coerceIn(0f, MAX_MARGIN)
        val r = newRight.coerceIn(1 - MAX_MARGIN, 1f)
        return copy(left = l, width = (r - l).coerceAtLeast(MIN_WIDTH))
    }

    fun toJson(): JSONObject = JSONObject().put("text", text).put("letters", letters.name).put("bold", bold).put("italic", italic).put("size", size)
        .put("side", side.name).put("color", color).put("first", first).put("left", left.toDouble()).put("width", width.toDouble()).put("lines", lines)

    companion object {
        const val MIN_WIDTH = 0.3f

        /** Letters; four lines of the smallest take fewer. */
        const val LONGEST = 2000

        fun of(o: JSONObject?) = if (o == null) Footer() else Footer(
            o.optString("text").take(LONGEST), pick(o, "letters", Letters.SANS), o.optBoolean("bold"), o.optBoolean("italic"), o.optInt("size", SIZE).coerceIn(MIN_SIZE, MAX_SIZE),
            pick(o, "side", Side.LEFT), o.optInt("color", STAMP_BLACK), o.optBoolean("first", true), lines = o.optInt("lines", 1).coerceIn(1, MAX_LINES)
        ).let { it.framed(o.optDouble("left", 0.05).toFloat(), (o.optDouble("left", 0.05) + o.optDouble("width", 0.9)).toFloat()) }
    }
}

private inline fun <reified T : Enum<T>> pick(o: JSONObject, key: String, other: T): T = enumValues<T>().firstOrNull { it.name == o.optString(key) } ?: other

/** The fonts of a footer, all in assets; those with one file have no bold and no italic. */
enum class Letters(val label: String, private val file: String, val styles: Boolean = true) {
    SANS("Sans", "word-fonts/PJClassicSans"),
    SERIF("Serif", "word-fonts/PJClassicSerif"),
    MONO("Typewriter", "word-fonts/PJClassicMono"),
    OFFICE_SANS("Office Sans", "word-fonts/PJOfficeSans"),
    OFFICE_SERIF("Office Serif", "word-fonts/PJOfficeSerif"),
    GREAT_VIBES("Great Vibes", "sign-fonts/GreatVibes", false),
    DANCING("Dancing Script", "sign-fonts/DancingScript", false),
    SACRAMENTO("Sacramento", "sign-fonts/Sacramento", false),
    CAVEAT("Caveat", "sign-fonts/Caveat", false);

    fun asset(bold: Boolean, italic: Boolean): String =
        if (!styles) "$file.ttf" else "$file-${((if (bold) "Bold" else "") + (if (italic) "Italic" else "")).ifEmpty { "Regular" }}.ttf"
}

/** One line on a page: its left end and baseline, in points from the page's left upper corner as shown. */
class StampLine(val text: String, val x: Float, val baseline: Float, val width: Float, val size: Float, val color: Int, val asset: String)

/** What stands on one page: [numbers] is the frame of the page number and [frame] the footer's; [cut] says that not all of the footer fits into it. */
class PageStamps(val lines: List<StampLine>, val numbers: RectF?, val frame: RectF?, val cut: Boolean)

/** Sets page numbers and footers: the same lines for the screen and for the PDF. */
class StampSetter(context: Context) {

    private val assets = context.applicationContext.assets

    fun face(asset: String): Typeface = faces.getOrPut(asset) { Typeface.createFromAsset(assets, asset) }

    private fun paint(asset: String) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).also {
        it.typeface = face(asset)
        // Letters as wide as in the PDF, where they stand one after the other.
        it.fontFeatureSettings = "'kern' 0, 'liga' 0, 'clig' 0, 'calt' 0"
    }

    private fun Paint.wide(text: String, size: Float): Float {
        textSize = MEASURE
        return measureText(text) * size / MEASURE
    }

    /** How many letters of [text] fit into [width]. */
    private fun Paint.fits(text: String, width: Float, size: Float): Int {
        textSize = MEASURE
        return breakText(text, true, width * MEASURE / size, null)
    }

    /** What stands on page [index] (from 0) of [count], [w] by [h] points as shown. */
    fun on(index: Int, count: Int, w: Float, h: Float, numbering: Numbering?, footer: Footer?): PageStamps {
        val out = ArrayList<StampLine>()
        val edge = h * EDGE
        var box: RectF? = null
        val numbers = numbering?.let { n ->
            val asset = Letters.SANS.asset(bold = false, italic = false)
            val size = n.size * h / UNITS
            val paint = paint(asset)
            fun left(width: Float) = when (n.side) {
                Side.LEFT -> w * n.margin
                Side.CENTRE -> (w - width) / 2
                Side.RIGHT -> w * (1 - n.margin) - width
            }
            val line = size * LEADING
            val top = if (n.top) edge + line * (n.lines - 1) else h - edge - line * n.lines
            box = if (n.top) RectF(w * n.margin, edge, w * (1 - n.margin), top + line) else RectF(w * n.margin, top, w * (1 - n.margin), h - edge)
            if (index > 0 || n.first) {
                val text = n.format.text(index + 1, count)
                val width = paint.wide(text, size)
                out += StampLine(text, left(width), top + size * ASCENT, width, size, n.color, asset)
            }
            // The room the longest number takes: the footer is at one height on all pages.
            val widest = paint.wide(n.format.text(count, count), size)
            RectF(left(widest), top, left(widest) + widest, top + line)
        }
        var frame: RectF? = null
        var cut = false
        footer?.takeIf { it.text.isNotBlank() }?.let { f ->
            val asset = f.letters.asset(f.bold, f.italic)
            val size = f.size * h / UNITS
            val paint = paint(asset)
            val room = f.width * w
            val (lines, more) = wrap(f.text, f.lines) { paint.fits(it, room, size) }
            cut = more
            fun left(width: Float) = f.left * w + when (f.side) {
                Side.LEFT -> 0f
                Side.CENTRE -> (room - width) / 2
                Side.RIGHT -> room - width
            }
            val placed = lines.map { val width = paint.wide(it, size); Triple(it, left(width), width) }
            val top = h - edge - size * LEADING * f.lines
            val block = RectF(placed.minOf { it.second }, top, placed.maxOf { it.second + it.third }, top + size * LEADING * lines.size)
            // Above the page numbers where they would run into each other.
            val up = if (numbers != null && !numbering.top && RectF.intersects(block, numbers)) block.bottom - numbers.top else 0f
            frame = RectF(f.left * w, top - up, f.left * w + room, h - edge - up)
            if (index > 0 || f.first) placed.forEachIndexed { i, (text, x, width) ->
                out += StampLine(text, x, block.top - up + size * (LEADING * i + ASCENT), width, size, f.color, asset)
            }
        }
        return PageStamps(out, box, frame, cut)
    }

    /** How many lines [footer] takes on a page of [w] by [h] points; at most [MAX_LINES]. */
    fun linesOf(footer: Footer, w: Float, h: Float): Int {
        val paint = paint(footer.letters.asset(footer.bold, footer.italic))
        return wrap(footer.text, MAX_LINES) { paint.fits(it, footer.width * w, footer.size * h / UNITS) }.first.size
    }

    /** Draws [lines] with [scale] pixels for a point. */
    fun draw(canvas: Canvas, lines: List<StampLine>, scale: Float) {
        for (l in lines) {
            val paint = paint(l.asset)
            paint.color = l.color
            paint.textSize = l.size * scale
            canvas.drawText(l.text, l.x * scale, l.baseline * scale, paint)
        }
    }

    companion object {
        private const val UNITS = 2500f
        private const val EDGE = 0.03f
        private const val LEADING = 1.2f
        private const val ASCENT = 0.93f
        private const val MEASURE = 200f
        private val faces = ConcurrentHashMap<String, Typeface>()

        /**
         * [text] in at most [most] lines; a word that is too long is broken. [fits] says how many
         * letters of a text fit into one line. True if there is more, which "…" then says.
         */
        internal fun wrap(text: String, most: Int, fits: (String) -> Int): Pair<List<String>, Boolean> {
            val lines = ArrayList<String>()
            for (paragraph in text.trim().lines()) {
                var rest = paragraph.trim().replace(Regex("[ \\t]+"), " ")
                while (lines.size <= most) {
                    val n = fits(rest)
                    if (n >= rest.length) {
                        lines += rest
                        break
                    }
                    var cut = rest.lastIndexOf(' ', n)
                    if (cut <= 0) {
                        cut = n.coerceAtLeast(1)
                        // Not between the two halves of one character.
                        if (rest[cut].isLowSurrogate()) cut += if (cut > 1) -1 else 1
                    }
                    lines += rest.take(cut)
                    rest = rest.drop(cut).trimStart()
                }
            }
            if (lines.size <= most) return lines to false
            var last = lines[most - 1]
            while (last.isNotEmpty() && fits("$last…") <= last.length) last = last.dropLast(1)
            return lines.take(most - 1) + "${last.trimEnd()}…" to true
        }
    }
}
