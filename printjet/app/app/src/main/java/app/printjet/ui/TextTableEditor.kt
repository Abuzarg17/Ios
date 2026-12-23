package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.printjet.text.Cell
import app.printjet.text.TextTable
import kotlin.math.roundToInt

/** What is marked in a table: from its rows and columns. */
private data class Marked(val rows: IntRange, val columns: IntRange) {
    fun to(r: IntRange, c: IntRange) = Marked(minOf(rows.first, r.first)..maxOf(rows.last, r.last), minOf(columns.first, c.first)..maxOf(columns.last, c.last))
}

/**
 * A table to correct: tap a cell to write in it, or the numbers and letters at its edges to mark
 * whole rows and columns; what can be done with them stands under it. [onChange] gets the new
 * table, null if it was deleted, and what was written in if that was a cell's text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextTableEditor(table: TextTable, modifier: Modifier = Modifier, onMark: () -> Unit, onSay: (String) -> Unit, onChange: (TextTable?, what: Any?) -> Unit) {
    val context = LocalContext.current
    var marked by remember(table.id) { mutableStateOf<Marked?>(null) }
    var several by rememberSaveable(table.id) { mutableStateOf(false) }
    val allRows = 0 until table.rowCount
    val allColumns = 0 until table.columnCount
    // Undo can make the table smaller than what was marked.
    val m = marked?.takeIf { it.rows.last in allRows && it.columns.last in allColumns }

    fun mark(rows: IntRange, columns: IntRange) {
        val new = if (several && m != null) m.to(rows, columns) else Marked(rows, columns)
        val (r, c) = table.whole(new.rows, new.columns)
        marked = Marked(r, c)
        onMark()
    }

    fun change(new: TextTable?) {
        marked = null
        onChange(new, null)
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth - HEAD
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                Grid(table, wide, corner = {
                    Head("", "Whole table", m?.rows == allRows && m.columns == allColumns) { mark(allRows, allColumns) }
                }, column = { c -> Head(letter(c), "Column ${letter(c)}", m != null && m.rows == allRows && c in m.columns) { mark(allRows, c..c) } },
                    row = { r -> Head("${r + 1}", "Row ${r + 1}", m != null && m.columns == allColumns && r in m.rows) { mark(r..r, allColumns) } }) { cell ->
                    val on = m != null && cell.isIn(m.rows, m.columns)
                    CellField(cell, on, several, onMark = { mark(cell.row until cell.row + cell.down, cell.column until cell.column + cell.across) }) {
                        onChange(table.write(cell.row, cell.column, it), "cell ${table.id} ${cell.row} ${cell.column}")
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(several, onClick = { several = !several }, label = { Text("Mark several") })
            if (m == null) return@FlowRow
            val rows = m.columns == allColumns
            val columns = m.rows == allRows
            val one = table.cells.count { it.isIn(m.rows, m.columns) } == 1
            val n = m.rows.last - m.rows.first + 1
            val k = m.columns.last - m.columns.first + 1
            when {
                rows && columns -> {
                    Act("Delete table") { change(null) }
                    Act("Insert row") { change(table.insertRow(table.rowCount)) }
                    Act("Insert column") { change(table.insertColumn(table.columnCount)) }
                }
                rows -> {
                    Act(if (n == 1) "Delete row" else "Delete $n rows") { change(table.deleteRows(m.rows)) }
                    Act("Insert row") { change(table.insertRow(m.rows.last + 1)) }
                }
                columns -> {
                    Act(if (k == 1) "Delete column" else "Delete $k columns") { change(table.deleteColumns(m.columns)) }
                    Act("Insert column") { change(table.insertColumn(m.columns.last + 1)) }
                }
                else -> Unit
            }
            Act("Cut") {
                val text = m.rows.joinToString("\n") { r -> table.cells.filter { it.row == r && it.isIn(m.rows, m.columns) }.joinToString("\t") { it.text } }.trim()
                val problem = if (text.isEmpty()) null else copyText(context, text)
                if (problem == null) onChange(table.clear(m.rows, m.columns), null) else onSay(problem)
            }
            if (!one) Act("Merge cells") { change(table.merge(m.rows, m.columns)) }
            val merged = table.cells.filter { it.isIn(m.rows, m.columns) && (it.down > 1 || it.across > 1) }
            if (merged.isNotEmpty()) Act(if (merged.size == 1) "Split cell" else "Split cells") { change(merged.fold(table) { t, c -> t.split(c.row, c.column) }) }
        }
    }
}

@Composable
private fun Act(label: String, onClick: () -> Unit) = OutlinedButton(onClick = onClick) { Text(label) }

private fun letter(column: Int): String = (if (column >= 26) letter(column / 26 - 1) else "") + ('A' + column % 26)

@Composable
private fun Head(text: String, description: String, on: Boolean, onClick: () -> Unit) = Box(
    Modifier
        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = description; selected = on },
    contentAlignment = Alignment.Center
) { Text(text, style = MaterialTheme.typography.labelMedium, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant) }

/** A cell: a place to write in, or only to mark while several are marked. A screen reader says what is in it, and then which it is. */
@Composable
private fun CellField(cell: Cell, on: Boolean, several: Boolean, onMark: () -> Unit, onText: (String) -> Unit) {
    val name = "${letter(cell.column)}${cell.row + 1}"
    val m = Modifier
        .background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
        .border(if (on) 1.5.dp else 0.5.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
    val color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    val style = MaterialTheme.typography.bodyMedium.asWritten.copy(color = color)
    if (several) Box(m.clickable(onClick = onMark).semantics { stateDescription = "Cell $name"; selected = on }) { Text(cell.text, Modifier.padding(8.dp), style = style) }
    else BasicTextField(
        cell.text, onText, m.onFocusChanged { if (it.isFocused) onMark() }.semantics { stateDescription = "Cell $name" },
        textStyle = style, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary)
    ) { field -> Box(Modifier.padding(8.dp)) { field() } }
}

private val HEAD = 48.dp
private val HIGH = 48.dp

/** Lays the table out: columns as wide as on the page, but with room for a short word; rows as high as their text needs. */
@Composable
private fun Grid(
    table: TextTable, wide: Dp, corner: @Composable () -> Unit, column: @Composable (Int) -> Unit, row: @Composable (Int) -> Unit, cell: @Composable (Cell) -> Unit
) = Layout(
    contents = listOf(
        corner,
        { for (c in 0 until table.columnCount) column(c) },
        { for (r in 0 until table.rowCount) row(r) },
        { for (c in table.cells) cell(c) }
    )
) { (corners, columns, rows, cells), _ ->
    val head = HEAD.roundToPx()
    val low = HIGH.roundToPx()
    val space = wide.toPx()
    val x = IntArray(table.columnCount + 1)
    x[0] = head
    for (c in 0 until table.columnCount) x[c + 1] = x[c] + maxOf((72 * fontScale).dp.toPx(), space * (table.columns[c + 1] - table.columns[c]) / table.box.width).roundToInt()
    val high = IntArray(table.rowCount) { low }
    fun width(c: Cell) = x[c.column + c.across] - x[c.column]
    // Cells of one row first: merged ones then only take what is still missing, from their last row.
    val needs = table.cells.mapIndexed { i, c -> c to cells[i].minIntrinsicHeight(width(c)) }.sortedBy { it.first.down }
    for ((c, h) in needs) {
        val missing = h - (c.row until c.row + c.down).sumOf { high[it] }
        if (missing > 0) high[c.row + c.down - 1] += missing
    }
    val y = IntArray(table.rowCount + 1)
    y[0] = low
    for (r in 0 until table.rowCount) y[r + 1] = y[r] + high[r]
    val placedCells = table.cells.mapIndexed { i, c -> c to cells[i].measure(Constraints.fixed(width(c), y[c.row + c.down] - y[c.row])) }
    val placedColumns = columns.mapIndexed { c, h -> h.measure(Constraints.fixed(x[c + 1] - x[c], low)) }
    val placedRows = rows.mapIndexed { r, h -> h.measure(Constraints.fixed(head, high[r])) }
    val first = corners.map { it.measure(Constraints.fixed(head, low)) }
    layout(x.last(), y.last()) {
        first.forEach { it.place(0, 0) }
        placedColumns.forEachIndexed { c, p -> p.place(x[c], 0) }
        placedRows.forEachIndexed { r, p -> p.place(0, y[r]) }
        for ((c, p) in placedCells) p.place(x[c.column], y[c.row])
    }
}
