package app.printjet.office

import java.util.TreeMap

/** One sheet of a spreadsheet, as it is shown: xlsx, xls and csv files are all read into this. */
internal class Sheet(val name: String) {
    val rows = TreeMap<Int, Row>()
    val columns = ArrayList<Columns>()
    val merged = ArrayList<Area>()
    /** Column width and row height where the file says nothing, in CSS pixels. */
    var width = 64.0
    var height = 20.0
    /** The first rows, when they stay in place while scrolling: they stand on each printed page. */
    var frozen = 0
    var rightToLeft = false
    /** What the file wants on paper. */
    var landscape = false
    var paper: Int? = null
    var gridLines = false
    /** There is text in rows after the last one read. */
    var more = false
    /** What stands on it besides cells and isn't shown: "Charts", "Pictures"… */
    val leftOut = java.util.TreeSet<String>()

    fun row(n: Int): Row = rows.getOrPut(n) { Row() }
}

internal class Columns(val first: Int, val last: Int, /** In CSS pixels. */ val width: Double?, val hidden: Boolean)

internal class Row {
    var height: Double? = null
    var hidden = false
    val cells = ArrayList<Cell>()
}

/** Rows and columns from 0, the last ones included. */
internal class Area(val top: Int, val left: Int, val bottom: Int, val right: Int)

internal class Cell(
    val column: Int, val text: String, val look: Look,
    /** Numbers stand on the right and are never cut or wrapped. */
    val number: Boolean = false,
    /** The colour from the number's format ("[Red]"). */
    val color: String? = null,
    var link: String? = null
)

/** How cells look; the same object for all the cells of one style. Colours as "#RRGGBB". */
internal data class Look(
    val font: String? = null,
    val size: Double = 11.0,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: String? = null,
    val fill: String? = null,
    /** CSS of the lines: top, right, bottom, left. */
    val borders: List<String?> = NO_BORDERS,
    /** left, center, right, justify; null: by what is in the cell. */
    val align: String? = null,
    /** top, middle, bottom */
    val vertical: String = "bottom",
    val wrap: Boolean = false,
    val indent: Int = 0
) {
    /** Whether an empty cell with this look shows anything. */
    val isSeen: Boolean get() = fill != null || borders.any { it != null }

    companion object {
        val NO_BORDERS = listOf<String?>(null, null, null, null)
        val PLAIN = Look()

        /** A line by its name in xlsx files, in [color]. */
        fun border(style: String?, color: String?): String? = when (style) {
            null, "none" -> null
            "double" -> "3px double"
            "thick" -> "3px solid"
            "medium" -> "2px solid"
            "dotted", "hair" -> "1px dotted"
            "dashed", "dashDot", "dashDotDot" -> "1px dashed"
            "mediumDashed", "mediumDashDot", "mediumDashDotDot", "slantDashDot" -> "2px dashed"
            else -> "1px solid"
        }?.let { "$it ${color ?: "#000"}" }
    }
}

/** "C7" as row and column from 0; null when it isn't one. */
internal fun cellAt(ref: String): Pair<Int, Int>? {
    var column = 0
    var i = 0
    while (i < ref.length && ref[i].uppercaseChar() in 'A'..'Z' && i < 3) column = column * 26 + (ref[i++].uppercaseChar() - 'A' + 1)
    val row = ref.substring(i).toIntOrNull() ?: return null
    return if (i == 0 || row < 1) null else row - 1 to column - 1
}

/** "A1:C7", or one cell. */
internal fun areaOf(ref: String): Area? {
    val (top, left) = cellAt(ref.substringBefore(':').replace("$", "")) ?: return null
    val (bottom, right) = cellAt(ref.substringAfter(':').replace("$", "")) ?: return null
    return Area(minOf(top, bottom), minOf(left, right), maxOf(top, bottom), maxOf(left, right))
}

/** 0 is A, 27 is AB. */
internal fun columnName(n: Int): String = (if (n >= 26) columnName(n / 26 - 1) else "") + ('A' + n % 26)

/** A column width as files give it (in digits of the usual font, the space around them included) in pixels. */
internal fun columnPixels(width: Double): Double = (width * 7).coerceIn(0.0, 1800.0)
