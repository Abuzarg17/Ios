package app.printjet

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A rectangle in points (origin top-left), or as a fraction of a page for crops. */
data class Box(val x: Double, val y: Double, val w: Double, val h: Double) {
    val right get() = x + w
    val bottom get() = y + h
    val centerX get() = x + w / 2
    val centerY get() = y + h / 2

    fun inset(d: Double) = Box(x + d, y + d, w - 2 * d, h - 2 * d)

    companion object {
        val UNIT = Box(0.0, 0.0, 1.0, 1.0)
    }
}

/** One source page placed on a sheet. */
data class Placement(
    /** Index into the document's pages. */
    val item: Int,
    /** Where it goes, in the face's logical coordinates (points, origin top-left). */
    val cell: Box,
    /** The part of the page shown, as a fraction of it. Posters show one tile. */
    val crop: Box = Box.UNIT
)

/**
 * One printed side of a sheet. Coordinates are logical: when [landscape] is true they are the
 * paper turned sideways, and the renderer turns them back onto the physical portrait paper.
 */
data class Face(
    val landscape: Boolean = false,
    val placements: List<Placement> = emptyList(),
    /** Frames for border and cut lines. */
    val cells: List<Box> = emptyList(),
    /** Backs printed by hand that must be turned 180°. */
    val rotated180: Boolean = false
) {
    companion object {
        val BLANK = Face()
    }
}

/** What gets sent: one pass, or for two-sided by hand the fronts and then the backs. */
data class JobPlan(
    val passes: List<List<Face>>,
    /** Two-sided by the printer, binding on this edge. */
    val printerDuplex: FlipEdge?,
    /** Sheets of paper, all copies included. */
    val sheets: Int,
    val sides: TwoSided,
    /** Copies the printer makes from the job (the `copies` attribute); 1 when they are in [passes]. */
    val printerCopies: Int
) {
    val isManual get() = sides == TwoSided.MANUAL
    val faces get() = passes.flatten()
}

/** Which source pages print. Chosen per document, so not remembered with [PrintSettings]. */
enum class PageSet(val label: String) {
    ALL("All pages"), ODD("Odd pages"), EVEN("Even pages"), SELECTED("Choose pages"), RANGE("Page range")
}

data class PageChoice(
    val set: PageSet = PageSet.ALL,
    val range: String = "",
    val reverse: Boolean = false,
    /** Pages ticked when [set] is SELECTED. */
    val selected: Set<Int> = emptySet()
)

/**
 * Arranges pages on sheets: which source pages print, n-up grids, posters, booklets, copies and
 * collation, and the fronts and backs for two-sided printing by hand. A port of the iPhone app's
 * Imposition.swift, with no Android types, so it is unit-tested on the JVM.
 */
object Imposition {

    // ---- Which pages ----

    /** Source page indices to print, in order. */
    fun pages(count: Int, choice: PageChoice): List<Int> {
        val p = when (choice.set) {
            PageSet.ALL -> (0 until count).toList()
            PageSet.ODD -> (0 until count step 2).toList()
            PageSet.EVEN -> (1 until count step 2).toList()
            PageSet.SELECTED -> (0 until count).filter { it in choice.selected }
            PageSet.RANGE -> parseRange(choice.range, count) ?: emptyList()
        }
        return if (choice.reverse) p.reversed() else p
    }

    /** "1-3, 5, 8-" to 0-based indices in the order written, without repeats. Null when unreadable. */
    fun parseRange(text: String, count: Int): List<Int>? {
        val cleaned = text.replace(" ", "")
        if (cleaned.isEmpty() || count <= 0) return null
        val out = mutableListOf<Int>()
        val seen = HashSet<Int>()
        for (part in cleaned.split(',')) {
            if (part.isEmpty()) continue
            val ends = part.split('-')
            val lo: Int
            val hi: Int
            when (ends.size) {
                1 -> { lo = ends[0].toIntOrNull() ?: return null; hi = lo }
                2 -> {
                    lo = if (ends[0].isEmpty()) 1 else ends[0].toIntOrNull() ?: return null
                    hi = if (ends[1].isEmpty()) count else ends[1].toIntOrNull() ?: return null
                }
                else -> return null
            }
            if (lo < 1 || hi < 1) return null
            // Pages past the end are skipped, as on the iPhone.
            val seq = if (lo <= hi) lo..min(hi, count) else min(lo, count) downTo hi
            for (n in seq) if (seen.add(n)) out += n - 1
        }
        return out.ifEmpty { null }
    }

    // ---- Sheets ----

    const val N_UP_GAP = 8.0

    /** The sides of the sheets, in reading order, before copies and two-sided splitting. */
    fun faces(pages: List<Int>, size: (Int) -> Pair<Double, Double>, settings: PrintSettings): List<Face> {
        val pw = settings.paper.widthPt.toDouble()
        val ph = settings.paper.heightPt.toDouble()
        val margin = settings.margins.points
        fun box(landscape: Boolean) = (if (landscape) Box(0.0, 0.0, ph, pw) else Box(0.0, 0.0, pw, ph)).inset(margin)
        fun isLandscape(s: Pair<Double, Double>) = when (settings.orientation) {
            Orientation.PORTRAIT -> false
            Orientation.LANDSCAPE -> true
            Orientation.AUTO -> s.first > s.second
        }
        val layout = settings.layout
        return when {
            layout == Layout.SINGLE -> pages.map { p ->
                val landscape = isLandscape(size(p))
                val b = box(landscape)
                Face(landscape, listOf(Placement(p, b)), listOf(b))
            }
            layout.isPoster -> {
                val k = layout.poster
                pages.flatMap { p ->
                    val landscape = isLandscape(size(p))
                    val b = box(landscape)
                    val f = 1.0 / k
                    (0 until k * k).map { tile ->
                        val r = (tile / k).toDouble()
                        val c = (tile % k).toDouble()
                        Face(landscape, listOf(Placement(p, b, Box(c * f, r * f, f, f))), listOf(b))
                    }
                }
            }
            layout == Layout.BOOKLET -> {
                // Pages padded to a multiple of 4; each sheet carries four, two per side, so that
                // the folded stack reads in order. -1 marks a blank page.
                val total = (pages.size + 3) / 4 * 4
                val padded = pages + List(total - pages.size) { -1 }
                val cells = gridCells(box(true), 2, 1, margin * 2)
                fun side(left: Int, right: Int): Face {
                    val pl = mutableListOf<Placement>()
                    if (padded[left] >= 0) pl += Placement(padded[left], cells[0])
                    if (padded[right] >= 0) pl += Placement(padded[right], cells[1])
                    return Face(true, pl, cells)
                }
                (0 until total / 4).flatMap { s ->
                    listOf(side(total - 1 - 2 * s, 2 * s), side(2 * s + 1, total - 2 - 2 * s))
                }
            }
            else -> {
                val n = layout.perSheet
                val (cols, rows, landscape) = grid(n)
                val cells = gridCells(box(landscape), cols, rows, N_UP_GAP)
                pages.chunked(n).map { chunk ->
                    Face(landscape, chunk.zip(cells) { p, c -> Placement(p, c) }, cells.take(chunk.size))
                }
            }
        }
    }

    /** Columns, rows and whether the sheet is sideways, for n pages per sheet. */
    fun grid(n: Int): Triple<Int, Int, Boolean> = when (n) {
        2 -> Triple(2, 1, true)
        4 -> Triple(2, 2, false)
        6 -> Triple(3, 2, true)
        9 -> Triple(3, 3, false)
        else -> {
            val c = max(1, ceil(sqrt(n.toDouble())).toInt())
            val r = ceil(n.toDouble() / c).toInt()
            Triple(c, r, c > r)
        }
    }

    fun gridCells(box: Box, cols: Int, rows: Int, gap: Double): List<Box> {
        val w = (box.w - (cols - 1) * gap) / cols
        val h = (box.h - (rows - 1) * gap) / rows
        return (0 until rows * cols).map { i ->
            Box(box.x + (i % cols) * (w + gap), box.y + (i / cols) * (h + gap), w, h)
        }
    }

    // ---- The job ----

    /**
     * Adds copies and collation, and splits two-sided jobs. Booklets are always two-sided, by the
     * printer when it can, otherwise by hand. Two-sided jobs pad each copy to whole sheets so a
     * new copy never starts on the back of the previous one.
     *
     * With [printerCopies] the printer makes the copies (the `copies` job attribute), so they are
     * left out of the passes; [JobPlan.sheets] counts them either way. Two-sided by hand always
     * puts the copies in the passes, because the backs must follow the fronts sheet for sheet.
     */
    fun plan(faces: List<Face>, settings: PrintSettings, printerDuplex: Boolean, printerCopies: Boolean = false): JobPlan {
        val twoSided = settings.twoSided
        val padded = if (twoSided && faces.size % 2 == 1) faces + Face.BLANK else faces

        var sides = if (settings.layout == Layout.BOOKLET && settings.sides == TwoSided.ONE) TwoSided.MANUAL else settings.sides
        if (sides == TwoSided.PRINTER && !printerDuplex) sides = TwoSided.MANUAL
        val edge = if (settings.layout == Layout.BOOKLET) FlipEdge.SHORT else settings.flip

        val copies = max(1, settings.copies)
        val byPrinter = printerCopies && sides != TwoSided.MANUAL && copies > 1
        val inPlan = if (byPrinter) 1 else copies
        val unit = if (twoSided) 2 else 1
        val ordered = mutableListOf<Face>()
        if (inPlan > 1 && !settings.collate) {
            for (start in padded.indices step unit) repeat(inPlan) { ordered += padded.subList(start, start + unit) }
        } else {
            repeat(inPlan) { ordered += padded }
        }
        val perCopy = if (twoSided) padded.size / 2 else padded.size
        val sheets = perCopy * copies

        return when (sides) {
            TwoSided.ONE -> JobPlan(listOf(ordered), null, sheets, TwoSided.ONE, if (byPrinter) copies else 1)
            TwoSided.PRINTER -> JobPlan(listOf(ordered), edge, sheets, TwoSided.PRINTER, if (byPrinter) copies else 1)
            TwoSided.MANUAL -> {
                val fronts = ordered.filterIndexed { i, _ -> i % 2 == 0 }
                val turn = (edge == FlipEdge.SHORT) != settings.rotateBacks
                var backs = ordered.filterIndexed { i, _ -> i % 2 == 1 }.map { it.copy(rotated180 = turn) }
                if (settings.reverseBacks) backs = backs.reversed()
                JobPlan(listOf(fronts, backs), null, sheets, TwoSided.MANUAL, 1)
            }
        }
    }

    /**
     * Where a page goes inside its [area] (a cell, or for posters the cell grown to the whole
     * page), and whether it is turned 90° to suit the area. [content] is the page's size.
     */
    fun placeIn(area: Box, page: Pair<Double, Double>, scaling: Fit, scalePercent: Int, orientation: Orientation, position: Position): Pair<Box, Boolean> {
        val (sw, sh) = page
        // Turn a page to fit a cell of the other orientation (n-up cells, a landscape page on a
        // portrait sheet), unless the orientation was chosen by hand.
        val rotate = orientation == Orientation.AUTO && sw != sh && area.w != area.h && (sw > sh) != (area.w > area.h)
        val cw = if (rotate) sh else sw
        val ch = if (rotate) sw else sh
        if (scaling == Fit.STRETCH) return area to rotate
        val scale = when (scaling) {
            Fit.FILL -> max(area.w / cw, area.h / ch)
            Fit.ACTUAL -> scalePercent / 100.0
            else -> min(area.w / cw, area.h / ch)
        }
        val w = cw * scale
        val h = ch * scale
        val y = if (position == Position.TOP) area.y else area.centerY - h / 2
        return Box(area.centerX - w / 2, y, w, h) to rotate
    }

    /** The area a placement's page is laid out in: the cell, or for a poster tile the whole poster. */
    fun area(p: Placement): Box = Box(
        p.cell.x - p.crop.x / p.crop.w * p.cell.w,
        p.cell.y - p.crop.y / p.crop.h * p.cell.h,
        p.cell.w / p.crop.w,
        p.cell.h / p.crop.h
    )
}
