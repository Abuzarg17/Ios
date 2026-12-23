package app.printjet.office

import app.printjet.word.DocxHtml.Companion.cssString
import app.printjet.word.DocxHtml.Companion.esc
import app.printjet.word.DocxHtml.Companion.escAttr
import app.printjet.word.PageSetup
import app.printjet.word.WordFonts
import app.printjet.word.WordHtml
import app.printjet.word.fmt
import java.util.Locale
import kotlin.math.abs

/**
 * A [Sheet] as an HTML table: to look at with column letters and row numbers, or for paper with
 * its columns fitted to the page's width.
 */
internal class SheetHtml(private val sheet: Sheet, private val maxColumns: Int = ALL_COLUMNS, private val going: () -> Unit = {}) {

    /** There is text in columns after the last one shown. */
    private var moreColumns = false

    /** What is on the sheet and isn't shown, as a sentence. */
    val notes: List<String> = if (sheet.leftOut.isEmpty()) emptyList() else listOf(
        sheet.leftOut.toList().let { l -> (l.dropLast(1).joinToString(", ") + (if (l.size > 1) " and " else "") + l.last()).lowercase().replaceFirstChar { it.uppercase() } } + " in sheets are left out."
    )

    private val seen = seenArea()
    /** What the file says about each column; where it says something twice, the last counts. */
    private val declared: Array<Columns?> = arrayOfNulls<Columns>(seen.right + 1).also { all ->
        for (c in sheet.columns) for (n in maxOf(c.first, 0)..minOf(c.last, seen.right)) all[n] = c
    }
    private val columns: List<Int> = declared.indices.filter { declared[it]?.hidden != true }
    private val rows: List<Int> = shownRows()
    private val widths: Map<Int, Double> = widths()
    private val looks = LinkedHashMap<Look, String>()
    private val fonts = LinkedHashSet<String>()

    val isEmpty: Boolean get() = rows.isEmpty() || columns.isEmpty()

    /** To where there is something to see: text, and lines or colours not far beyond it. */
    private fun seenArea(): Area {
        var bottom = -1
        var right = -1
        for ((n, r) in sheet.rows) for (c in r.cells) if (c.text.isNotEmpty()) { bottom = maxOf(bottom, n); right = maxOf(right, c.column) }
        val textBottom = bottom
        val textRight = right
        moreColumns = textRight >= maxColumns
        for ((n, r) in sheet.rows) for (c in r.cells) if (n <= textBottom + 60 && c.column <= textRight + 12) { bottom = maxOf(bottom, n); right = maxOf(right, c.column) }
        for (m in sheet.merged) if (m.top <= textBottom && m.left <= textRight) { bottom = maxOf(bottom, minOf(m.bottom, textBottom + 60)); right = maxOf(right, minOf(m.right, textRight + 12)) }
        return Area(0, 0, bottom, minOf(maxOf(right, runsTo()), maxColumns - 1))
    }

    /** The last column that text in a row's last cell runs into: empty ones after it, as Excel shows and prints it. */
    private fun runsTo(): Int {
        // Null: the file gives no width.
        val told = arrayOfNulls<Double>(maxColumns + MAX_RUN + 1)
        for (c in sheet.columns) for (n in maxOf(c.first, 0)..minOf(c.last, told.lastIndex)) told[n] = if (c.hidden) 0.0 else c.width
        var last = -1
        for (r in sheet.rows.values) {
            val c = r.cells.maxByOrNull { it.column } ?: continue
            if (c.number || c.look.wrap || c.look.isSeen || '\n' in c.text || c.look.align.let { it != null && it != "left" }) continue
            if (c.column >= maxColumns) continue
            // Without a width in the file the column grows with its text first.
            var room = told[c.column] ?: maxOf(sheet.width, MAX_OWN_WIDTH)
            val need = need(c)
            var to = c.column
            while (room < need && to < c.column + MAX_RUN) room += told[++to] ?: sheet.width
            if (to > c.column) last = maxOf(last, to)
        }
        return last
    }

    /** The room [c] needs for its text; a few pixels too little are not worth a second line. */
    private fun need(c: Cell) = textWidth(c.text, c.look) + 2 + c.look.indent * INDENT

    /** The rows that aren't hidden; of a long gap between two only a few. */
    private fun shownRows(): List<Int> {
        val out = ArrayList<Int>()
        var next = 0
        for ((n, r) in sheet.rows) {
            if (n > seen.bottom) break
            for (gap in next until minOf(n, next + MAX_GAP)) out += gap
            if (!r.hidden) out += n
            next = n + 1
        }
        return out
    }

    /**
     * As wide as the file says, but wide enough for its numbers: a number is never cut. A column
     * the file says nothing about gets the room its text needs, to a limit.
     */
    private fun widths(): Map<Int, Double> {
        val own = HashMap<Int, Double>()
        val covered = HashSet<Long>()
        for (m in sheet.merged) if (m.right > m.left) covered += place(m.top, m.left)
        for ((n, r) in sheet.rows) for (c in r.cells) {
            if (c.text.isEmpty() || place(n, c.column) in covered) continue
            val fixed = declared.getOrNull(c.column)?.width != null
            if (fixed && !c.number) continue
            val room = c.text.lineSequence().maxOf { textWidth(it, c.look) } + 8
            val most = if (c.number) 300.0 else MAX_OWN_WIDTH
            own[c.column] = maxOf(own[c.column] ?: 0.0, minOf(room, most))
        }
        return columns.associateWith { maxOf(declared[it]?.width ?: sheet.width, own[it] ?: 0.0, 8.0) }
    }

    private fun place(row: Int, column: Int) = row.toLong() shl 20 or column.toLong()

    /** About how wide [text] is, in pixels: exact for digits in Calibri, a guess for the rest. */
    private fun textWidth(text: String, look: Look): Double {
        val em = text.sumOf { c ->
            when {
                c.isDigit() -> 0.507
                c in "ijl.,:;'|!()[] " -> 0.26
                c in "mwMW%@" -> 0.8
                c in 'A'..'Z' -> 0.59
                c.code >= 0x2E80 -> 1.0
                else -> 0.5
            }
        }
        val wide = look.font?.lowercase()?.let { "calibri" !in it && "narrow" !in it } ?: false
        return em * look.size * 4 / 3 * (if (look.bold) 1.06 else 1.0) * (if (wide) 1.12 else 1.0)
    }

    // ---- to look at ----

    fun page(): WordHtml {
        val body = StringBuilder("<table class=\"sheet\"${direction()} style=\"width:${fmt(HEAD + columns.sumOf { widths.getValue(it) })}px\"><colgroup><col style=\"width:${HEAD}px\">")
        columns.forEach { body.append("<col style=\"width:${fmt(widths.getValue(it))}px\">") }
        body.append("</colgroup><thead><tr><th></th>")
        columns.forEach { body.append("<th scope=\"col\">").append(columnName(it)).append("</th>") }
        body.append("</tr></thead><tbody>")
        rows(rows, columns, 1.0, true, body)
        body.append("</tbody></table>")
        val first = listOfNotNull("${number(rows.size)} rows".takeIf { sheet.more }, "${number(maxColumns)} columns".takeIf { moreColumns })
        if (first.isNotEmpty()) body.append("<p class=\"more\">Only the first ${first.joinToString(" and ")} are shown. A PDF of this file has all of them.</p>")
        val css = "body{padding:0;width:auto;font:11pt sans-serif}" + tableCss(1.0) +
            // Thinner than any line of the file's own: where two lines meet, the wider one is drawn.
            "td{border:0.5px solid #D0D3D7}" +
            "th{background:#F1F3F4;color:#444;font:400 12px sans-serif;border:1px solid #C6C9CC;text-align:center;vertical-align:middle;padding:2px;position:sticky;z-index:1;box-shadow:inset 0 0 0 0.5px #C6C9CC}" +
            "thead th{top:0;z-index:2}tbody th{inset-inline-start:0}thead th:first-child{inset-inline-start:0;z-index:3}" +
            ".more{position:sticky;left:0;width:90vw;padding:16px;margin:0;color:#444;box-sizing:border-box}" + lookCss(1.0)
        return OfficePages.document(body, css, fonts, notes = notes)
    }

    private fun number(n: Int) = String.format(Locale.getDefault(), "%,d", n)

    private fun direction() = if (sheet.rightToLeft) " dir=\"rtl\"" else ""

    // ---- for paper ----

    /**
     * The sheet on paper, in parts of [PART] rows. Landscape when it is too wide to stand upright;
     * smaller when it is still too wide; and when that would be too small to read, some columns
     * first and the others after them. The sheet's name stands at the foot when it is [named].
     */
    fun papers(paper: PageSetup, named: Boolean): Sequence<WordHtml> = sequence {
        val upright = (ownPaper() ?: paper).copy(top = MARGIN, right = MARGIN, bottom = MARGIN, left = MARGIN)
        val across = upright.copy(widthPt = upright.heightPt, heightPt = upright.widthPt)
        val total = columns.sumOf { widths.getValue(it) } * PT
        val page = if (sheet.landscape || total > upright.textWidth) across else upright
        val groups = groups(page.textWidth)
        val head = rows.takeWhile { it < sheet.frozen }.takeIf { it.size in 1..MAX_HEAD && it.size < rows.size }.orEmpty()
        for (group in groups) {
            val scale = minOf(1.0, page.textWidth / (group.sumOf { widths.getValue(it) } * PT))
            for (part in rows.drop(head.size).chunked(PART)) {
                val body = StringBuilder("<table class=\"sheet\"${direction()} style=\"width:${fmt(group.sumOf { widths.getValue(it) } * scale)}px\"><colgroup>")
                group.forEach { body.append("<col style=\"width:${fmt(widths.getValue(it) * scale)}px\">") }
                body.append("</colgroup>")
                if (head.isNotEmpty()) {
                    body.append("<thead>")
                    rows(head, group, scale, false, body)
                    body.append("</thead>")
                }
                body.append("<tbody>")
                rows(part, group, scale, false, body)
                body.append("</tbody></table>")
                // Sheets without any lines of their own are hard to read across.
                val lines = if (sheet.gridLines || !hasLines) "td{border:0.5px solid #B8B8B8}" else ""
                val foot = if (named) "@page{@bottom-center{content:${cssString(sheet.name)};font:8pt sans-serif;color:#666}}" else ""
                yield(OfficePages.document(body, tableCss(scale) + lines + "tr{break-inside:avoid}" + lookCss(scale) + foot, fonts, page, notes = notes))
            }
        }
    }

    private val hasLines: Boolean by lazy { sheet.rows.values.any { r -> r.cells.any { c -> c.look.borders.any { it != null } } } }

    private fun ownPaper(): PageSetup? = when (sheet.paper) {
        1 -> PageSetup.LETTER
        5 -> PageSetup.LETTER.copy(heightPt = 1008.0)
        8 -> PageSetup.A4.copy(widthPt = 841.9, heightPt = 1190.6)
        9 -> PageSetup.A4
        11 -> PageSetup.A4.copy(widthPt = 419.5, heightPt = 595.3)
        else -> null
    }

    /** All columns, or as many at a time as fit at [SMALLEST] of their size. */
    private fun groups(room: Double): List<List<Int>> {
        val most = room / SMALLEST / PT
        val out = ArrayList<List<Int>>()
        var from = 0
        var width = 0.0
        for ((i, c) in columns.withIndex()) {
            val w = widths.getValue(c)
            if (i > from && width + w > most) {
                out += columns.subList(from, i)
                from = i
                width = 0.0
            }
            width += w
        }
        return out + listOf(columns.subList(from, columns.size))
    }

    // ---- cells ----

    /** [cell]: what the merged area shows, when the cell it stands in is hidden. */
    private class Span(val rows: Int, val columns: Int, val of: Area, val cell: Cell?)

    /** The cell a merged area shows, if it is hidden itself and [row] and [column] are the first ones to be seen. */
    private fun hiddenStart(m: Area, row: Int, column: Int): Cell? {
        if (m.top == row && m.left == column) return null
        // Seen before: this is only the rest of an area that goes on, on another page.
        if ((m.top until row).any { rows.binarySearch(it) >= 0 } || (m.left until column).any { columns.binarySearch(it) >= 0 }) return null
        return sheet.rows[m.top]?.cells?.lastOrNull { it.column == m.left }
    }

    private fun rows(shown: List<Int>, columns: List<Int>, scale: Double, numbers: Boolean, out: StringBuilder) {
        val spans = HashMap<Long, Span>()
        val covered = HashSet<Long>()
        val rowAt = shown.withIndex().associate { it.value to it.index }
        val columnAt = columns.withIndex().associate { it.value to it.index }
        val first = shown.firstOrNull() ?: return
        for (m in sheet.merged) {
            if (m.bottom < first || m.top > shown.last() || m.right < columns.first() || m.left > columns.last()) continue
            val r = (maxOf(m.top, first)..minOf(m.bottom, shown.last())).mapNotNull(rowAt::get)
            val c = (maxOf(m.left, columns.first())..minOf(m.right, columns.last())).mapNotNull(columnAt::get)
            if (r.isEmpty() || c.isEmpty()) continue
            // Merged areas that overlap are an error in the file; the first one stands.
            if (r.any { y -> c.any { x -> place(y, x) in covered || place(y, x) in spans } }) continue
            for (y in r) for (x in c) covered += place(y, x)
            covered -= place(r[0], c[0])
            spans[place(r[0], c[0])] = Span(r.size, c.size, m, hiddenStart(m, shown[r[0]], columns[c[0]]))
        }
        val cells = arrayOfNulls<Cell>(columns.size)
        shown.forEachIndexed { y, n ->
            going()
            val row = sheet.rows[n]
            cells.fill(null)
            row?.cells?.forEach { c -> columnAt[c.column]?.let { cells[it] = c } }
            out.append("<tr style=\"height:${fmt((row?.height ?: sheet.height) * scale)}px\">")
            if (numbers) out.append("<th scope=\"row\">").append(n + 1).append("</th>")
            var x = 0
            while (x < columns.size) {
                if (place(y, x) in covered) { x++; continue }
                val span = spans[place(y, x)]
                val cell = span?.cell ?: cells[x]
                var across = span?.columns ?: 1
                var look = cell?.look
                var wrap = look?.wrap == true || cell?.text?.contains('\n') == true
                if (cell != null && span == null && !wrap && cell.text.isNotEmpty()) {
                    // Text runs over the empty cells after it, as in Excel; where it can't, it goes on in a new line.
                    val need = need(cell)
                    var room = widths.getValue(columns[x])
                    val runs = !cell.number && cell.look.align.let { it == null || it == "left" } && !cell.look.isSeen
                    while (runs && room < need && x + across < columns.size && cells[x + across] == null && place(y, x + across) !in covered && place(y, x + across) !in spans) {
                        room += widths.getValue(columns[x + across])
                        across++
                    }
                    wrap = !cell.number && room < need
                }
                // The lines at the right and bottom of a merged area are those of its last cell.
                if (span != null && look != null) span.of.let { m ->
                    val end = sheet.rows[m.bottom]?.cells?.lastOrNull { it.column == m.right }?.look
                    if (end != null && end !== look) look = cell!!.look.copy(borders = listOf(cell.look.borders[0], end.borders[1], end.borders[2], cell.look.borders[3]))
                }
                out.append("<td")
                if (across > 1) out.append(" colspan=\"$across\"")
                if ((span?.rows ?: 1) > 1) out.append(" rowspan=\"${span!!.rows}\"")
                if (look != null && look != Look.PLAIN || cell?.number == true || wrap) {
                    val classes = listOfNotNull(looks.getOrPut(look ?: Look.PLAIN) { "s${looks.size}" }, "n".takeIf { cell?.number == true }, "w".takeIf { wrap })
                    out.append(" class=\"").append(classes.joinToString(" ")).append('"')
                }
                cell?.color?.let { out.append(" style=\"color:").append(it).append('"') }
                out.append('>')
                if (cell != null) {
                    val link = cell.link?.takeIf(OfficePages::isWebLink)
                    if (link != null) out.append("<a href=\"").append(escAttr(link)).append("\">")
                    out.append(esc(cell.text))
                    if (link != null) out.append("</a>")
                }
                out.append("</td>")
                x += across
            }
            out.append("</tr>")
        }
    }

    private fun tableCss(scale: Double) =
        "table.sheet{border-collapse:collapse;table-layout:fixed;max-width:none}" +
            "td{padding:${fmt(scale)}px ${fmt(3 * scale)}px;font-size:${fmt(11 * scale)}pt;line-height:1.25;white-space:pre;vertical-align:bottom;text-align:start}" +
            "td.n{text-align:right}td.w{white-space:pre-wrap;overflow-wrap:anywhere}td a{color:inherit}"

    /** A class for each look that was used. */
    private fun lookCss(scale: Double): String = looks.entries.joinToString("") { (l, name) ->
        buildString {
            append("td.").append(name).append('{')
            l.font?.let { f ->
                append("font-family:").append(WordFonts.css(f)).append(';')
                WordFonts.alias(f)?.let(fonts::add)
            }
            append("font-size:${fmt(l.size * scale)}pt;")
            if (l.bold) append("font-weight:bold;")
            if (l.italic) append("font-style:italic;")
            if (l.underline || l.strike) append("text-decoration:").append(listOfNotNull("underline".takeIf { l.underline }, "line-through".takeIf { l.strike }).joinToString(" ")).append(';')
            l.color?.let { append("color:$it;") }
            l.fill?.let { append("background:$it;") }
            listOf("top", "right", "bottom", "left").zip(l.borders).forEach { (side, line) -> line?.let { append("border-$side:$it;") } }
            l.align?.let { append("text-align:$it;") }
            if (l.vertical != "bottom") append("vertical-align:${l.vertical};")
            if (l.indent > 0) append("padding-${if (l.align == "right") "right" else "left"}:${fmt((3 + abs(l.indent) * INDENT) * scale)}px;")
            append('}')
        }
    }

    companion object {
        private const val PT = 0.75
        private const val HEAD = 44
        private const val INDENT = 9.0
        private const val MARGIN = 36.0
        private const val SMALLEST = 0.5
        private const val PART = 2500
        private const val MAX_HEAD = 6
        private const val MAX_GAP = 30
        private const val MAX_RUN = 12
        /** As many as Excel has. */
        private const val ALL_COLUMNS = 16_384
        private const val MAX_OWN_WIDTH = 260.0
    }
}
