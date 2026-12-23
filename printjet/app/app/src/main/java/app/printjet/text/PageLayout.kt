package app.printjet.text

import app.printjet.scan.TextLine
import kotlin.math.abs

/** Puts what was read on a page in order: lines, and tables where the columns are clear from the places. */
object PageLayout {

    /**
     * [lines] as read, each in one or more pieces with room between them, on a page of [width] by
     * [height] in the same measure. A piece that isn't in a table stays with the rest of its line.
     */
    fun of(lines: List<List<TextLine>>, width: Float, height: Float, source: TextSource): TextPage {
        fun box(l: Float, t: Float, r: Float, b: Float) = Box(l / width, t / height, r / width, b / height)
        fun box(p: List<TextLine>) = box(p.minOf { it.left }, p.minOf { it.top }, p.maxOf { it.right }, p.maxOf { it.bottom })
        val full = lines.map { l -> l.filter { it.text.isNotBlank() } }.filter { it.isNotEmpty() }
        val tables = tables(full.flatten(), width)
        val written = mutableSetOf<Found>()
        val parts = ArrayList<TextPart>()
        for (line in full) {
            val table = tables.firstOrNull { t -> line.any { it in t.pieces } }
            when {
                table == null -> parts += TextPiece(parts.size, box(line), line.joinToString(" ") { it.text.trim() })
                written.add(table) -> parts += table.asPart(parts.size, ::box, ::box)
            }
            // A line that is only partly in the table keeps the rest.
            if (table != null) line.filter { it !in table.pieces }.takeIf { it.isNotEmpty() }?.let { parts += TextPiece(parts.size, box(it), it.joinToString(" ") { p -> p.text.trim() }) }
        }
        val all = full.flatten()
        val letters = all.sumOf { it.text.length }
        return TextPage(parts, source, if (letters == 0) 1f else (all.sumOf { it.sure.toDouble() * it.text.length } / letters).toFloat())
    }

    /**
     * The blocks of text on a page from top to bottom, and from left to right where they begin at
     * the same height.
     */
    fun ordered(blocks: List<List<TextLine>>): List<TextLine> {
        val left = blocks.filter { it.isNotEmpty() }.sortedBy { b -> b.minOf { it.top } }.toMutableList()
        val out = ArrayList<TextLine>()
        while (left.isNotEmpty()) {
            val first = left[0]
            val top = first.minOf { it.top }
            val near = (first[0].bottom - first[0].top) / 2
            // The first one in any case: a line can come without a height.
            val row = left.filter { b -> b === first || b.minOf { it.top } - top < near }
            left.removeAll(row)
            row.sortedBy { b -> b.minOf { it.left } }.forEach { out += it }
        }
        return out
    }

    private class Found(val rows: List<List<TextLine>>, val columns: List<ClosedFloatingPointRange<Float>>) {
        val pieces: Set<TextLine> = rows.flatten().toSet()

        fun asPart(id: Int, corners: (Float, Float, Float, Float) -> Box, around: (List<TextLine>) -> Box): TextTable {
            val all = pieces
            val box = around(all.toList())
            // Rows whose only piece goes on with the cell above belong to that row.
            val merged = ArrayList<MutableList<MutableList<TextLine>>>()
            for (row in rows) {
                val above = merged.lastOrNull()?.get(columnOf(row[0]))
                if (above != null && goesOn(above, row)) above += row[0]
                else merged += MutableList(columns.size) { c -> row.filter { columnOf(it) == c }.toMutableList() }
            }
            fun middle(a: Float, b: Float) = (a + b) / 2
            val tops = merged.map { r -> r.flatten().minOf { it.top } }
            val bottoms = merged.map { r -> r.flatten().maxOf { it.bottom } }
            val across = columns.indices.drop(1).map { corners(middle(columns[it - 1].endInclusive, columns[it].start), 0f, 1f, 1f).left }
            val down = merged.indices.drop(1).map { corners(0f, middle(bottoms[it - 1], tops[it]), 1f, 1f).top }
            return TextTable(id, box, listOf(box.left) + across + box.right, listOf(box.top) + down + box.bottom, merged.flatMapIndexed { r, row ->
                row.mapIndexed { c, p -> Cell(r, c, p.joinToString(" ") { it.text.trim() }, at = p.takeIf { it.isNotEmpty() }?.let(around)) }
            })
        }

        private fun columnOf(p: TextLine) = columns.indexOfFirst { p.left <= it.endInclusive && p.right >= it.start }
    }

    private fun tables(pieces: List<TextLine>, width: Float): List<Found> {
        val rows = ArrayList<MutableList<TextLine>>()
        for (p in pieces.sortedBy { it.top + it.bottom }) {
            val row = rows.lastOrNull()
            val high = p.bottom - p.top
            if (row != null && abs(row.map { (it.top + it.bottom) / 2 }.average() - (p.top + p.bottom) / 2) < high * 0.45f) row += p else rows += mutableListOf(p)
        }
        rows.forEach { r -> r.sortBy { it.left } }
        val out = ArrayList<Found>()
        var from = 0
        while (from < rows.size) {
            if (rows[from].size < 2) { from++; continue }
            var to = from + 1
            val columns = Columns().also { it.add(rows[from]) }
            while (to < rows.size && near(rows[to - 1], rows[to]) && columns.add(rows[to])) to++
            // It ends with a row that has columns, or with the rest of a cell.
            while (rows[to - 1].size < 2 && !goesOn(rows[to - 2], rows[to - 1])) to--
            val found = columns(rows.subList(from, to))?.let { Found(rows.subList(from, to).toList(), it) }
            if (found != null && found.isTable(width)) {
                out += found
                from = to
            } else from++
        }
        return out
    }

    /** Whether [row] is only the next line of a cell in the row before it. */
    private fun goesOn(before: List<TextLine>, row: List<TextLine>): Boolean {
        val p = row.singleOrNull() ?: return false
        val high = p.bottom - p.top
        return before.any { abs(it.left - p.left) < high && p.top - it.bottom < high * 0.6f }
    }

    /** The columns of some rows that follow each other. A page can have thousands, and most stand where those before do. */
    private class Columns {
        private val rows = ArrayList<List<TextLine>>()
        private var found: List<ClosedFloatingPointRange<Float>>? = null
        private var heights = 0.0
        private var count = 0
        private var gap = 0f

        /** Whether all of them have columns, with [row] too. */
        fun add(row: List<TextLine>): Boolean {
            rows += row
            for (p in row) heights += p.bottom - p.top
            count += row.size
            val before = gap
            gap = (heights / count).toFloat() * GAP
            if (gap != before || found?.let { fits(row, it) } != true) found = columns(rows)
            return found != null
        }

        private fun fits(row: List<TextLine>, columns: List<ClosedFloatingPointRange<Float>>): Boolean {
            val places = row.map { p -> columns.indexOfFirst { p.left >= it.start && p.right <= it.endInclusive } }
            return -1 !in places && places.distinct().size == places.size
        }
    }

    private fun near(a: List<TextLine>, b: List<TextLine>) = b.minOf { it.top } - a.maxOf { it.bottom } < b.maxOf { it.bottom - it.top } * 2.5f

    /** Where the columns are, if every row has at most one piece in each, with room between them; else null. */
    private fun columns(rows: List<List<TextLine>>): List<ClosedFloatingPointRange<Float>>? {
        val gap = rows.flatten().map { it.bottom - it.top }.average().toFloat() * GAP
        val out = ArrayList<ClosedFloatingPointRange<Float>>()
        for (p in rows.flatten().sortedBy { it.left }) {
            val last = out.lastOrNull()
            if (last != null && p.left < last.endInclusive + gap) out[out.lastIndex] = last.start..maxOf(last.endInclusive, p.right) else out += p.left..p.right
        }
        if (out.size < 2) return null
        val clear = rows.all { r -> r.map { p -> out.indexOfFirst { p.left <= it.endInclusive && p.right >= it.start } }.let { it.toSet().size == it.size } }
        return out.takeIf { clear }
    }

    private fun Found.isTable(width: Float): Boolean {
        val several = rows.filter { it.size > 1 }
        if (several.size < if (columns.size > 2) 2 else 3) return false
        if (several.sumOf { it.size } < several.size * columns.size * 0.5) return false
        // Running text in two columns, or a list with its numbers.
        val prose = columns.size == 2 && (pieces.map { it.right - it.left }.average() > width * 0.3 || pieces.map { it.text.length }.average() > 45)
        val list = columns.size == 2 && several.count { MARK.matches(it[0].text.trim()) } >= several.size * 0.8
        return !prose && !list
    }

    /** So much room is between two columns at least, in heights of a line. */
    private const val GAP = 0.4f
    private val MARK = Regex("[•▪◦*\\-–—]|\\(?[0-9a-zA-Z]{1,3}[.)]")
}
