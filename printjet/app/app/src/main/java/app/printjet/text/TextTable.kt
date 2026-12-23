package app.printjet.text

/** A cell of a table; merged ones reach over several rows or columns. [at] is where its text stood, while the table is as it was read. */
data class Cell(val row: Int, val column: Int, val text: String, val down: Int = 1, val across: Int = 1, val at: Box? = null) {
    fun isIn(rows: IntRange, columns: IntRange) = row <= rows.last && row + down > rows.first && column <= columns.last && column + across > columns.first
}

/**
 * A table on a page. [columns] and [rows] are where its columns and rows begin, and then where
 * the last one ends. Every place belongs to exactly one cell. Changes keep the table's own place
 * on the page: new rows and columns take their room from the others.
 */
data class TextTable(override val id: Int, override val box: Box, val columns: List<Float>, val rows: List<Float>, val cells: List<Cell>) : TextPart {

    val rowCount get() = rows.size - 1
    val columnCount get() = columns.size - 1

    override val plain: String
        get() = (0 until rowCount).joinToString("\n") { r ->
            (0 until columnCount).joinToString("\t") { c -> cells.firstOrNull { it.row == r && it.column == c }?.text?.replace('\n', ' ').orEmpty() }.trimEnd('\t')
        }

    fun cellAt(row: Int, column: Int): Cell = cells.first { it.isIn(row..row, column..column) }

    fun boxOf(c: Cell) = Box(columns[c.column], rows[c.row], columns[c.column + c.across], rows[c.row + c.down])

    fun write(row: Int, column: Int, text: String) = cellAt(row, column).let { old -> copy(cells = cells.map { if (it === old) it.copy(text = text) else it }) }

    /** Empties every cell the marked part touches. */
    fun clear(rows: IntRange, columns: IntRange) = copy(cells = cells.map { if (it.isIn(rows, columns)) it.copy(text = "") else it })

    /** An empty row before row [at]; at the end if that is how many there are. */
    fun insertRow(at: Int): TextTable {
        val moved = cells.map { c ->
            when {
                c.row >= at -> c.copy(row = c.row + 1, at = null)
                c.row + c.down > at -> c.copy(down = c.down + 1, at = null)
                else -> c.copy(at = null)
            }
        }
        val new = (0 until columnCount).filter { col -> moved.none { it.isIn(at..at, col..col) } }.map { Cell(at, it, "") }
        val like = at.coerceAtMost(rowCount - 1)
        val high = rows[like + 1] - rows[like]
        return copy(cells = (moved + new).inOrder(), rows = fitted(rows.take(at + 1) + (rows[at] + high) + rows.drop(at + 1).map { it + high }, box.top, box.bottom))
    }

    fun insertColumn(at: Int) = turned().insertRow(at).turned()

    /** Without these rows; null if none is left. */
    fun deleteRows(gone: IntRange): TextTable? {
        val n = gone.last - gone.first + 1
        if (n >= rowCount) return null
        val left = cells.mapNotNull { c ->
            val ends = c.row + c.down
            val cut = (minOf(ends, gone.last + 1) - maxOf(c.row, gone.first)).coerceAtLeast(0)
            if (cut == c.down) null else c.copy(row = if (c.row > gone.last) c.row - n else minOf(c.row, gone.first), down = c.down - cut, at = null)
        }
        val high = rows[gone.last + 1] - rows[gone.first]
        return copy(cells = left, rows = fitted(rows.take(gone.first + 1) + rows.drop(gone.last + 2).map { it - high }, box.top, box.bottom))
    }

    fun deleteColumns(gone: IntRange) = turned().deleteRows(gone)?.turned()

    /** The marked part made larger until it cuts through no merged cell. */
    fun whole(rows: IntRange, columns: IntRange): Pair<IntRange, IntRange> {
        val touched = cells.filter { it.isIn(rows, columns) }
        val r = minOf(rows.first, touched.minOf { it.row })..maxOf(rows.last, touched.maxOf { it.row + it.down - 1 })
        val c = minOf(columns.first, touched.minOf { it.column })..maxOf(columns.last, touched.maxOf { it.column + it.across - 1 })
        return if (r == rows && c == columns) r to c else whole(r, c)
    }

    /** One cell of all that are marked, with their text one after the other. */
    fun merge(rows: IntRange, columns: IntRange): TextTable {
        val (r, c) = whole(rows, columns)
        val (into, others) = cells.partition { it.isIn(r, c) }
        val one = Cell(r.first, c.first, into.map { it.text }.filter { it.isNotBlank() }.joinToString(" "), r.last - r.first + 1, c.last - c.first + 1)
        return copy(cells = (others + one).inOrder())
    }

    /** A merged cell as single ones again; its text stays in the first. */
    fun split(row: Int, column: Int): TextTable {
        val old = cellAt(row, column)
        val new = (old.row until old.row + old.down).flatMap { r -> (old.column until old.column + old.across).map { c -> Cell(r, c, if (r == old.row && c == old.column) old.text else "") } }
        return copy(cells = (cells - old + new).inOrder())
    }

    /** Rows as columns: what is done to rows is done to columns between two turns. */
    private fun turned(): TextTable = TextTable(
        id, Box(box.top, box.left, box.bottom, box.right), rows, columns,
        cells.map { Cell(it.column, it.row, it.text, it.across, it.down, it.at?.let { b -> Box(b.top, b.left, b.bottom, b.right) }) }.inOrder()
    )

    companion object {
        private fun List<Cell>.inOrder() = sortedWith(compareBy({ it.row }, { it.column }))

        private fun fitted(edges: List<Float>, from: Float, to: Float): List<Float> {
            val first = edges.first()
            val scale = (to - from) / (edges.last() - first)
            return edges.mapIndexed { i, e -> if (i == edges.lastIndex) to else from + (e - first) * scale }
        }

        /** A table of [rows] of text that fills [box] evenly; short rows get empty cells. */
        fun of(id: Int, box: Box, rows: List<List<String>>): TextTable {
            val across = rows.maxOf { it.size }
            return TextTable(
                id, box, fitted((0..across).map { it.toFloat() }, box.left, box.right), fitted(rows.indices.map { it.toFloat() } + rows.size.toFloat(), box.top, box.bottom),
                rows.flatMapIndexed { r, row -> (0 until across).map { c -> Cell(r, c, row.getOrNull(c).orEmpty()) } }
            )
        }
    }
}
