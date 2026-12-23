package app.printjet.office

import app.printjet.word.WordException
import java.util.Locale

/**
 * An old Excel workbook (.xls, Excel 97 to 2003): the same as [XlsxReader] reads, from the
 * records of the BIFF8 format. Workbooks with a password and those of Excel 95 are refused.
 */
internal class XlsReader(ole: OleFile, private val maxRows: Int, private val locale: Locale, private val going: () -> Unit = {}) {

    private val data = ole.stream("Workbook") ?: throw WordException("This is a very old Excel file (from Excel 95 or before), which can't be read here. Open it in Excel or LibreOffice and save it as .xlsx.")

    private class Font(val name: String, val size: Double, val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean, val color: Int)
    private class Listed(val name: String, val at: Int, /** A sheet that is one chart. */ val chart: Boolean)

    private val fonts = ArrayList<Font>()
    private val codes = HashMap<Int, String>()
    private val palette = OfficeColors.PALETTE.toMutableList()
    private val styles = ArrayList<Int>() // where each XF record is
    private var strings: List<String> = emptyList()
    private lateinit var formats: NumberFormats
    private var looks: List<Pair<Look, String>> = emptyList()
    private var cells = 0

    /** Calls [onRecord] with type, place of the contents and length, until it says no or the part ends. */
    private inline fun records(from: Int, onRecord: (type: Int, at: Int, length: Int) -> Boolean) {
        var i = from
        while (i in 0..data.size - 4) {
            val type = data.u16(i)
            val length = data.u16(i + 2)
            if (type == EOF || !onRecord(type, i + 4, length)) return
            i += 4 + length
        }
    }

    fun read(): List<Sheet> {
        val listed = ArrayList<Listed>()
        var from1904 = false
        if (data.u16(0) != BOF) OleFile.damaged()
        if (data.u16(4) != 0x600) throw WordException("This is a very old Excel file, which can't be read here. Open it in Excel or LibreOffice and save it as .xlsx.")
        records(0) { type, at, length ->
            when (type) {
                0x2F -> throw WordException("This Excel file is locked with a password. Open it in Excel, remove the password and try again.")
                0x22 -> from1904 = data.u16(at) == 1
                0x31 -> fonts += Font(
                    text(at + 14, data.u8(at + 14), 1), data.u16(at) / 20.0, data.u16(at + 6) >= 600, data.u16(at + 2) and 2 != 0,
                    data.u8(at + 10) != 0, data.u16(at + 2) and 8 != 0, data.u16(at + 4)
                )
                0x41E -> codes[data.u16(at)] = text(at + 2, data.u16(at + 2), 2)
                0xE0 -> styles += at
                0x92 -> for (k in 0 until data.u16(at).coerceAtMost(56)) {
                    palette[8 + k] = (0..2).joinToString("") { data.u8(at + 2 + 4 * k + it).toString(16).padStart(2, '0') }.uppercase()
                }
                0x85 -> data.u8(at + 5).let { kind -> if (data.u8(at + 4) and 3 == 0 && (kind == 0 || kind == 2)) listed += Listed(text(at + 6, data.u8(at + 6), 1), data.i32(at), kind == 2) }
                0xFC -> strings = sharedStrings(at, length)
            }
            true
        }
        formats = NumberFormats(locale, from1904)
        looks = styles.map(::look).ifEmpty { listOf(Look.PLAIN to "General") }
        return listed.map { if (it.chart) Sheet(it.name).apply { leftOut += "Charts" } else readSheet(it) }
    }

    /** A short string: its length (already read, [wide] bytes), a byte saying whether letters take two bytes, the letters. */
    private fun text(at: Int, count: Int, wide: Int): String {
        val two = data.u8(at + wide) and 1 != 0
        val from = at + wide + 1
        return if (two) data.utf16(from, count) else buildString { for (k in 0 until count) append(data.u8(from + k).toChar()) }
    }

    /**
     * The table of strings. It goes on over several records, and where a string's letters are cut
     * by the end of one, the next begins with a byte that says again how wide they are.
     */
    private fun sharedStrings(start: Int, length: Int): List<String> {
        val ends = ArrayList<Pair<Int, Int>>().apply { add(start to start + length) }
        records(start + length) { type, at, n -> (type == CONTINUE).also { if (it) ends += at to at + n } }
        var part = 0
        var at = start + 8
        fun next(): Boolean {
            while (at >= ends[part].second) {
                val over = at - ends[part].second
                if (part + 1 >= ends.size) return false
                part++
                at = ends[part].first + over
            }
            return true
        }
        fun byte(): Int = if (next()) data.u8(at++) else 0
        fun word(): Int = byte() or (byte() shl 8)
        val count = data.i32(start + 4)
        val out = ArrayList<String>()
        while (out.size < count && next()) {
            val letters = word()
            val flags = byte()
            var two = flags and 1 != 0
            val runs = if (flags and 8 != 0) word() else 0
            val extra = if (flags and 4 != 0) word() or (word() shl 16) else 0
            val s = StringBuilder(letters)
            while (s.length < letters) {
                if (at >= ends[part].second) {
                    if (!next()) break
                    two = data.u8(at++) and 1 != 0
                    continue
                }
                if (two) { s.append(data.u16(at).toChar()); at += 2 } else s.append(data.u8(at++).toChar())
            }
            if (extra < 0) break
            at += 4 * runs + extra
            out += s.toString()
        }
        return out
    }

    private fun color(n: Int): String? = if (n in 0..63) "#" + palette[n] else null

    private fun look(at: Int): Pair<Look, String> {
        // There is no font number 4.
        val font = data.u16(at).let { fonts.getOrNull(if (it > 4) it - 1 else it) }
        val format = data.u16(at + 2)
        val align = data.u8(at + 6)
        val sides = data.i32(at + 10)
        val more = data.i32(at + 14)
        val fill = data.u16(at + 18)
        val pattern = more ushr 26 and 0x3F
        fun side(style: Int, color: Int) = Look.border(LINES.getOrNull(style and 15), color(color and 0x7F))
        return Look(
            font = font?.name, size = font?.size?.takeIf { it > 0 } ?: 10.0, bold = font?.bold == true, italic = font?.italic == true,
            underline = font?.underline == true, strike = font?.strike == true, color = font?.let { color(it.color) },
            fill = when (pattern) { 0 -> null; 1 -> color(fill and 0x7F); else -> color(fill and 0x7F) ?: "#C0C0C0" },
            borders = listOf(side(sides ushr 8, more), side(sides ushr 4, sides ushr 23), side(sides ushr 12, more ushr 7), side(sides, sides ushr 16)),
            align = when (align and 7) { 1, 4 -> "left"; 2, 6 -> "center"; 3 -> "right"; 5, 7 -> "justify"; else -> null },
            vertical = when (align ushr 4 and 7) { 0 -> "top"; 1, 3, 4 -> "middle"; else -> "bottom" },
            wrap = align and 8 != 0, indent = data.u8(at + 8) and 15
        ) to (codes[format] ?: formats.builtIn(format))
    }

    private fun readSheet(listed: Listed): Sheet {
        val sheet = Sheet(listed.name)
        var formulaCell: Pair<Int, Int>? = null
        var formulaStyle = 0
        fun put(row: Int, column: Int, style: Int, number: Double? = null, text: String = "", middle: Boolean = false) {
            if (row !in sheet.rows && sheet.rows.size >= maxRows) { if (number != null || text.isNotEmpty()) sheet.more = true; return }
            val (look, format) = looks.getOrNull(style) ?: looks[0]
            val cell = if (number != null) formats.show(number, format).let { Cell(column, it.text, look, number = true, color = it.color) }
            else if (text.isNotEmpty()) Cell(column, if (middle) text else formats.show(text, format), if (middle && look.align == null) look.copy(align = "center") else look)
            else if (look.isSeen) Cell(column, "", look) else return
            if (++cells > XlsxReader.MAX_CELLS) XlsxReader.tooBig()
            sheet.row(row).cells += cell
        }
        var depth = 0
        var i = listed.at
        while (i in 0..data.size - 4) {
            going()
            val type = data.u16(i)
            val length = data.u16(i + 2)
            val at = i + 4
            i = at + length
            // A chart in the sheet has a part of its own in the middle of it.
            if (type == BOF) { depth++; continue }
            if (type == EOF) { if (--depth <= 0) break else continue }
            if (depth != 1) continue
            val row = data.u16(at)
            val column = data.u16(at + 2)
            val style = data.u16(at + 4)
            when (type) {
                0x208 -> {
                    val flags = data.i32(at + 12)
                    val hidden = flags and 0x20 != 0
                    val height = data.u16(at + 6).takeIf { it and 0x8000 == 0 && flags and 0x40 != 0 }?.div(15.0)
                    if ((hidden || height != null) && sheet.rows.size < maxRows) sheet.row(row).also { it.hidden = hidden; it.height = height }
                }
                0x7D -> if (sheet.columns.size < 256) sheet.columns += Columns(row, column, columnPixels(data.u16(at + 4) / 256.0), data.u16(at + 8) and 1 != 0)
                0x55 -> sheet.width = ((data.u16(at).coerceAtMost(255) * 7 + 5 + 7) / 8 * 8).toDouble() // Excel rounds it up to 8 pixels
                0x225 -> sheet.height = data.u16(at + 2) / 15.0
                0xFD -> put(row, column, style, text = strings.getOrNull(data.i32(at + 6)).orEmpty())
                0x204, 0xD6 -> put(row, column, style, text = text(at + 6, data.u16(at + 6), 2))
                0x203 -> put(row, column, style, data.f64(at + 6))
                0x27E -> put(row, column, style, packed(data.i32(at + 6)))
                0xBD -> for (k in 0 until (length - 6) / 6) put(row, column + k, data.u16(at + 4 + 6 * k), packed(data.i32(at + 6 + 6 * k)))
                0x201 -> put(row, column, style)
                0xBE -> for (k in 0 until (length - 6) / 2) put(row, column + k, data.u16(at + 4 + 2 * k))
                0x205 -> put(row, column, style, text = if (data.u8(at + 7) == 0) (if (data.u8(at + 6) == 1) "TRUE" else "FALSE") else ERRORS[data.u8(at + 6)] ?: "#N/A", middle = true)
                0x06 -> if (data.u16(at + 12) != 0xFFFF) put(row, column, style, data.f64(at + 6)) else when (data.u8(at + 6)) {
                    0 -> { formulaCell = row to column; formulaStyle = style } // its text follows
                    1 -> put(row, column, style, text = if (data.u8(at + 8) == 1) "TRUE" else "FALSE", middle = true)
                    2 -> put(row, column, style, text = ERRORS[data.u8(at + 8)] ?: "#N/A", middle = true)
                }
                0x207 -> formulaCell?.let { (r, c) -> put(r, c, formulaStyle, text = text(at, data.u16(at), 2)); formulaCell = null }
                0xE5 -> for (k in 0 until data.u16(at)) {
                    val m = at + 2 + 8 * k
                    if (sheet.merged.size < 20_000) sheet.merged += Area(data.u16(m), data.u16(m + 4), data.u16(m + 2), data.u16(m + 6))
                }
                0x23E -> { sheet.rightToLeft = data.u16(at) and 0x40 != 0; if (data.u16(at) and 8 == 0) sheet.frozen = -1 }
                0x41 -> if (sheet.frozen == 0) sheet.frozen = data.u16(at + 2)
                0x5D -> when (data.u16(at + 4)) { 5 -> sheet.leftOut += "Charts"; 8 -> sheet.leftOut += "Pictures"; 6 -> sheet.leftOut += "Text boxes" }
                0x2B -> sheet.gridLines = data.u16(at) == 1
                0xA1 -> data.u16(at + 10).let { flags -> if (flags and 4 == 0) { sheet.paper = data.u16(at); sheet.landscape = flags and 2 == 0 } }
                0x1B8 -> webLink(at, length)?.let { url ->
                    for (r in sheet.rows.subMap(row, true, column.coerceAtLeast(row), true).values) for (c in r.cells) if (c.column in data.u16(at + 4)..data.u16(at + 6)) c.link = url
                }
            }
        }
        return sheet
    }

    /** A number in four bytes: whole or the front half of a double, perhaps to be divided by 100. */
    private fun packed(v: Int): Double {
        val n = if (v and 2 != 0) (v shr 2).toDouble() else Double.fromBits((v and 3.inv()).toLong() shl 32)
        return if (v and 1 != 0) n / 100 else n
    }

    /** The web address in a link's record, found by the mark of Windows' "URL moniker" before it. */
    private fun webLink(at: Int, length: Int): String? {
        for (p in at + 32 until at + length - 24) {
            if (data.i32(p) == 0x79EAC9E0 && data.i32(p + 4) == 0x11CEBAF9) {
                return data.utf16(p + 20, data.i32(p + 16) / 2).substringBefore('\u0000')
            }
        }
        return null
    }

    private companion object {
        const val BOF = 0x809
        const val EOF = 0x0A
        const val CONTINUE = 0x3C
        val LINES = listOf("none", "thin", "medium", "dashed", "dotted", "thick", "double", "hair", "mediumDashed", "dashDot", "mediumDashDot", "dashDotDot", "mediumDashDotDot", "slantDashDot")
        val ERRORS = mapOf(0 to "#NULL!", 7 to "#DIV/0!", 15 to "#VALUE!", 23 to "#REF!", 29 to "#NAME?", 36 to "#NUM!", 42 to "#N/A")
    }
}
