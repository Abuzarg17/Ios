package app.printjet.pages

import androidx.compose.ui.geometry.Offset
import app.printjet.pdftools.Watermark
import app.printjet.scan.Corners
import java.io.File
import kotlin.math.abs

/** A page of one of the PDFs the tool has open, counted from 0, and its size as shown, in points. */
data class Part(val file: File, val index: Int, val width: Float, val height: Float)

/** Paper sizes for a page, upright. */
enum class PageSize(val label: String, private val inchesWide: Float, private val inchesHigh: Float) {
    A4("A4", 8.27f, 11.69f),
    A5("A5", 5.83f, 8.27f),
    CARD("Business card", 2.25f, 3.75f),
    LETTER("Letter", 8.5f, 11f),
    LEGAL("Legal", 8.5f, 14.02f);

    val width: Float get() = inchesWide * 72
    val height: Float get() = inchesHigh * 72

    /** Upright or lying, as a page of this shape is. */
    fun like(width: Float, height: Float): Pair<Float, Float> = if (width > height) this.height to this.width else this.width to this.height
}

/**
 * What is left of a page, in points of the page as its file has it. [isStraight]: the rest is
 * only hidden, and the text stays. Otherwise [flat] is the straightened picture, a page of its own.
 */
data class Crop(val corners: Corners, val flat: Part? = null) {
    val left get() = corners.all.minOf { it.x }
    val top get() = corners.all.minOf { it.y }
    val right get() = corners.all.maxOf { it.x }
    val bottom get() = corners.all.maxOf { it.y }

    companion object {
        /** A frame drawn by hand is never quite straight: this much of its length is taken as such. */
        private const val STRAIGHT = 0.02f

        fun isStraight(c: Corners): Boolean {
            fun level(a: Offset, b: Offset) = abs(a.y - b.y) <= STRAIGHT * abs(a.x - b.x)
            fun upright(a: Offset, b: Offset) = abs(a.x - b.x) <= STRAIGHT * abs(a.y - b.y)
            return level(c.topLeft, c.topRight) && level(c.bottomLeft, c.bottomRight) && upright(c.topLeft, c.bottomLeft) && upright(c.topRight, c.bottomRight)
        }

        /** The upright frame around [c]. */
        fun straight(c: Corners): Corners {
            val (l, r) = c.all.minOf { it.x } to c.all.maxOf { it.x }
            val (t, b) = c.all.minOf { it.y } to c.all.maxOf { it.y }
            return Corners(Offset(l, t), Offset(r, t), Offset(r, b), Offset(l, b))
        }
    }
}

/** The same frame after the page, [width] by [height], was turned clockwise: [by] is 0, 90, 180 or 270. */
fun Corners.turned(by: Int, width: Float, height: Float): Corners =
    if (by == 0) this else Corners.of(listOf(bottomLeft, topLeft, topRight, bottomRight).map { Offset(height - it.y, it.x) }).turned(by - 90, height, width)

/** What takes the place of white paper: one of [Paper]'s, or a colour. */
sealed interface Background {
    enum class Paper(val label: String) : Background {
        BOOK("Book"), VINTAGE("Vintage"), PAPER("Paper"), BEIGE("Beige"), WATERCOLOR("Watercolour"), PINK("Pink")
    }

    data class Plain(val color: Int) : Background

    companion object {
        fun write(b: Background): String = when (b) {
            is Paper -> b.name
            is Plain -> "#%06X".format(b.color and 0xFFFFFF)
        }

        fun read(s: String?): Background? = when {
            s == null -> null
            s.startsWith("#") -> s.drop(1).toIntOrNull(16)?.let { Plain(it or (0xFF shl 24)) }
            else -> Paper.entries.firstOrNull { it.name == s }
        }
    }
}

/** A page of the new document: where it comes from, and what is done with it, in this order. */
data class EditPage(
    val id: Long,
    val part: Part,
    val crop: Crop? = null,
    /** Clockwise, on top of how its file has it: 0, 90, 180 or 270. */
    val turn: Int = 0,
    /** Null: the size it has. */
    val size: PageSize? = null,
    /** On paper of another shape the page keeps its own, with white beside it; otherwise it is stretched to fill the paper. */
    val fit: Boolean = false,
    val back: Background? = null
) {
    /** What the page is made from. */
    val source: Part get() = crop?.flat ?: part

    /** Its size cut and turned, before [size]. */
    val cut: Pair<Float, Float>
        get() {
            val flat = crop?.flat
            val (w, h) = when {
                flat != null -> flat.width to flat.height
                crop != null -> crop.right - crop.left to crop.bottom - crop.top
                else -> part.width to part.height
            }
            return if (turn % 180 == 0) w to h else h to w
        }

    /** Its size as shown, in points. */
    val shown: Pair<Float, Float> get() = cut.let { (w, h) -> size?.like(w, h) ?: (w to h) }
}

/**
 * The document as it will be: its pages in order, and what stands on all of them. [base] is the
 * PDF it started from, whose bookmarks and form stay. Nothing is written until it is saved.
 */
data class PagesEdit(
    val base: File,
    val pages: List<EditPage>,
    val numbering: Numbering? = null,
    val footer: Footer? = null,
    /** The base's own watermark, if its pages have only one: pages from elsewhere get it in place of theirs. */
    val mark: Watermark? = null,
    /** The base's pages differ in their watermarks: those from elsewhere keep theirs. */
    val mixed: Boolean = false
) {
    /** The pages that are turned, cut or on another paper: nothing on them is where it was. */
    val anew: Set<Int> get() = pages.indices.filter { pages[it].turn != 0 || pages[it].crop != null || pages[it].size != null }.toSet()

    fun at(id: Long): Int = pages.indexOfFirst { it.id == id }

    fun edited(ids: Set<Long>, by: (EditPage) -> EditPage) = copy(pages = pages.map { if (it.id in ids) by(it) else it })

    fun without(ids: Set<Long>) = copy(pages = pages.filter { it.id !in ids })

    fun only(ids: Set<Long>) = copy(pages = pages.filter { it.id in ids })

    fun turned(ids: Set<Long>, by: Int) = edited(ids) { it.copy(turn = ((it.turn + by) % 360 + 360) % 360) }

    /** The pages [ids] together, in their own order, with [to] of the other pages before them. */
    fun moved(ids: Set<Long>, to: Int): PagesEdit {
        val (block, others) = pages.partition { it.id in ids }
        val at = to.coerceIn(0, others.size)
        return copy(pages = others.take(at) + block + others.drop(at))
    }

    /** How many of the other pages stand before the first of [ids]. */
    fun before(ids: Set<Long>): Int = pages.takeWhile { it.id !in ids }.size
}
