package app.printjet.office

import app.printjet.word.Border
import app.printjet.word.Crop
import app.printjet.word.DocxHtml.Companion.esc
import app.printjet.word.DocxHtml.Companion.escAttr
import app.printjet.word.Fitted
import app.printjet.word.PageSetup
import app.printjet.word.ParagraphBox
import app.printjet.word.Slice
import app.printjet.word.WordFonts
import app.printjet.word.WordHtml
import app.printjet.word.WordSymbols
import app.printjet.word.fmt
import app.printjet.word.pictureHtml
import kotlin.math.abs

/** How letters look, in old Word and RTF files. Sizes in points, colours as "#RRGGBB". */
internal data class Letters(
    val font: String? = null, val size: Double = 12.0, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
    val strike: Boolean = false, val color: String? = null, val back: String? = null, /** 1 raised, -1 lowered */ val script: Int = 0,
    val hidden: Boolean = false, val link: String? = null, val caps: Boolean = false, val smallCaps: Boolean = false,
    /** Raised by so many points, keeping their size. */ val raised: Double = 0.0
) {
    /** [s] with the codes of a symbol font as the signs they show. */
    fun shown(s: String): String =
        // Codes of the Symbol font are also written without naming it (LibreOffice does so for bullets).
        WordSymbols.map(font, s).let { t -> if (t.any { it in '\uF020'..'\uF0FF' }) WordSymbols.map("Symbol", t) else t }

    /** CSS of the font, its name put into [fonts] when it is one PrintJet brings. */
    fun fontCss(fonts: MutableSet<String>): String = font?.takeUnless { WordSymbols.isSymbolFont(it) }?.let {
        WordFonts.alias(it)?.let(fonts::add)
        "font-family:${WordFonts.css(it)};"
    }.orEmpty()
}

/** Where a tab goes to, in points from the text's edge. [align] and [leader] in the words of assets/word/layout.js. */
internal data class TabStop(val at: Double, val align: String = "left", val leader: String = "")

/** How a paragraph stands. Lengths in points. */
internal data class Paragraph(
    val align: String? = null, val left: Double = 0.0, val right: Double = 0.0, val first: Double = 0.0, val before: Double = 0.0, val after: Double = 0.0,
    /** A multiple of the usual height of a line. */
    val line: Double = 1.0, val heading: Int = 0, val rightToLeft: Boolean = false, val newPage: Boolean = false, val tabs: List<TabStop> = emptyList(),
    /** No space between it and its neighbour when both are of the same [style]. */
    val close: Boolean = false, val style: Int = 0,
    /** The lines around it, by their side; "between" is the one to a neighbour in the same box. */
    val lines: Map<String, Border> = emptyMap(), /** The colour behind it. */ val back: String? = null
)

/** The number or bullet of a paragraph, and what stands between it and the text. */
internal class Label(val text: String, val then: Then = Then.TAB) {
    enum class Then { TAB, SPACE, NOTHING }
}

/** One cell of a table row being written: where it ends on the page, in points from the text's left edge. */
internal data class RowCell(
    val left: Double, val right: Double, /** Goes on from the cell above. */ val goesOn: Boolean = false, val fill: String? = null,
    /** Its own lines, by their side; on the others it has those of its row. */ val lines: Map<String, Border> = emptyMap()
)

/** What the cells of a row share. */
internal data class RowLook(
    /** The table's lines: "top", "right", "bottom", "left", and "insideH" and "insideV" between its cells. */ val lines: Map<String, Border> = emptyMap(),
    /** A heading, which stands on every page. */ val isHead: Boolean = false, val rightToLeft: Boolean = false
)

/** What the readers of old Word and RTF files write to, in the order things come in the file. [depth]: how many tables a paragraph stands in. */
internal interface Flow {
    /** Whether the line being written has anything in it. */
    val hasText: Boolean
    fun text(s: String, look: Letters)

    /**
     * A picture in the text; the size of what is seen of it in points, 0 when the file doesn't
     * say. [side] ("left", "right"): the text runs around it, or stands above and below ("middle").
     * False when it is of a kind that can't be shown.
     */
    fun picture(data: Slice, width: Double, height: Double, side: String? = null, crop: Crop? = null): Boolean

    /** The number of the page, or of all pages; false when only the number the file has stored can be shown. */
    fun pageNumber(ofAll: Boolean, look: Letters): Boolean = false

    /**
     * A footnote, or an endnote when [atEnd]: its number is written here when it is [counted];
     * otherwise its sign is a letter of the text. Gives what the note's own text is written to.
     */
    fun note(atEnd: Boolean, counted: Boolean, look: Letters): Flow? = null

    /** The number of the note being written, in front of its text. */
    fun noteNumber(look: Letters) {}

    /** A place in this paragraph that links in the file lead to. */
    fun anchor(name: String) {}

    /** Ends the paragraph; [size] is that of its letters, for an empty one. */
    fun endParagraph(p: Paragraph, size: Double, depth: Int = 0, label: Label? = null)
    fun endCell(p: Paragraph, size: Double, depth: Int = 1, label: Label? = null)

    /** Ends the row; [shape] has its cells. */
    fun endRow(shape: List<RowCell>, look: RowLook, depth: Int = 1)
}

/** Whether a picture is one a browser shows: PNG or JPEG. */
internal fun Slice.isShown(): Boolean = head().let { b -> b.size > 8 && (b[0] == 0x89.toByte() && b[1] == 0x50.toByte() || b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) }

/** Writes an old Word or RTF file as HTML; [notes] in it are written by others of the same kind. */
internal class FlowHtml private constructor(private val textWidth: () -> Double, val fonts: MutableSet<String>, private val pictures: MutableMap<String, Slice>, private val note: Note?) : Flow {

    /** [textWidth]: the width of the text on paper, for tables too wide for it. */
    constructor(textWidth: () -> Double = { 470.0 }) : this(textWidth, LinkedHashSet(), LinkedHashMap(), null)

    /** HTML being written, and what is needed to change what stands under its last paragraph. */
    private class Block {
        val html = StringBuilder()
        var last: Paragraph? = null
        /** Where the CSS for that is, -1 when there is nothing to change. */
        var from = -1
        var to = 0
        /** The box the last paragraph stands in, and the CSS of its line at the bottom. */
        var box: String? = null
        var bottom = ""

        fun forget() {
            last = null
            from = -1
            box = null
        }
    }

    private val out = Block()

    // The paragraph being written, and the places in it that links lead to
    private val line = StringBuilder()
    private val anchors = StringBuilder()
    private var link: String? = null
    private var visible = false

    // The tables being written, one in the other: finished cells of this row, the paragraphs of the cell, finished rows
    private class Row(val cells: List<RowCell>, val html: List<String>, val look: RowLook)
    private class Table {
        var cell = Block()
        val cells = ArrayList<String>()
        val rows = ArrayList<Row>()
    }
    private val tables = ArrayList<Table>()

    /** A note's name in the page, and the number that stands for it; none when the file has a sign of its own. */
    private class Note(val name: String, val number: String?)
    private val notes = ArrayList<FlowHtml>()
    private var footnotes = 0
    private var endnotes = 0

    /** The section that begins with what is written next. */
    private var section: String? = null
    private var inSection = false
    private var columns = 1
    private var gap = 0.0

    override fun text(s: String, look: Letters) {
        if (s.isEmpty() || look.hidden) return
        if (link != look.link) {
            if (link != null) line.append("</a>")
            link = look.link
            link?.let { line.append("<a href=\"").append(escAttr(it)).append("\">") }
        }
        val shown = look.shown(s)
        if (shown.isNotBlank()) visible = true
        line.append("<span style=\"").append(look.fontCss(fonts))
        line.append("font-size:").append(fmt(if (look.script != 0) look.size * 0.65 else look.size)).append("pt;")
        if (look.bold) line.append("font-weight:bold;")
        if (look.italic) line.append("font-style:italic;")
        if (look.underline || look.strike) line.append("text-decoration:").append(listOfNotNull("underline".takeIf { look.underline }, "line-through".takeIf { look.strike }).joinToString(" ")).append(';')
        if (look.caps) line.append("text-transform:uppercase;") else if (look.smallCaps) line.append("font-variant:small-caps;")
        look.color?.let { line.append("color:").append(it).append(';') }
        look.back?.let { line.append("background:").append(it).append(';') }
        if (look.script != 0) line.append("vertical-align:").append(if (look.script > 0) "super;" else "sub;")
        else if (look.raised != 0.0) line.append("vertical-align:").append(fmt(look.raised)).append("pt;")
        line.append("\">").append(esc(shown).replace("\n", "<br>").replace("\t", TAB)).append("</span>")
    }

    override fun picture(data: Slice, width: Double, height: Double, side: String?, crop: Crop?): Boolean {
        if (!data.isShown()) return false
        val url = "/m/${pictures.size}"
        pictures[url] = data
        line.append(pictureHtml(url, width, height, kind = side?.let { "side $it" }.orEmpty(), crop = crop))
        visible = true
        return true
    }

    override fun note(atEnd: Boolean, counted: Boolean, look: Letters): Flow? {
        // There are none in notes.
        if (note != null) return null
        val n = if (!counted) 0 else if (atEnd) ++endnotes else ++footnotes
        val own = Note((if (atEnd) "en" else "fn") + if (counted) "$n" else "-${notes.size}", if (!counted) null else if (atEnd) DocReader.roman(n).lowercase() else "$n")
        anchor("${own.name}-")
        own.number?.let { text(it, look.copy(link = "#${own.name}", script = 1)) }
        return FlowHtml(textWidth, fonts, pictures, own).also { notes += it }
    }

    override fun noteNumber(look: Letters) {
        val n = note ?: return
        n.number?.let { text(it, look.copy(link = "#${n.name}-", script = 1)) }
    }

    override fun anchor(name: String) {
        anchors.append("<span id=\"").append(escAttr(name)).append("\"></span>")
    }

    private fun append(p: Paragraph, size: Double, label: Label?, depth: Int) {
        val to = into(depth)
        val near = to.last?.takeIf { it.style == p.style }
        val left = p.left.coerceIn(-36.0, 400.0)
        val right = p.right.coerceIn(-36.0, 300.0)
        val first = p.first.coerceIn(-200.0, 200.0)
        val lines = p.lines.filterValues { !it.none }
        val boxed = p.back != null || ParagraphBox.SIDES.any { it in lines }
        val box = if (boxed) ParagraphBox.key(left, right, first, lines, p.back) else null
        val follows = boxed && box == to.box && !p.newPage
        // The one before knows only now what is under it.
        if (to.from >= 0 && (follows || near?.close == true)) to.html.replace(to.from, to.to, under(if (near?.close == true) 0.0 else to.last?.after ?: 0.0, to.box != null, to.bottom, follows))
        if (link != null) line.append("</a>")
        link = null
        val tag = if (p.heading in 1..6) "h${p.heading}" else "p"
        val css = StringBuilder()
        p.align?.let { css.append("text-align:$it;") }
        var bottom = ""
        if (boxed) {
            val look = LinkedHashMap(ParagraphBox.css(left, right, first, lines, p.back, p.rightToLeft))
            bottom = listOf("border-bottom", "padding-bottom").joinToString("") { k -> look.remove(k)?.let { "$k:$it;" }.orEmpty() }
            if (follows) {
                look -= "padding-top"
                look -= "border-top"
                lines["between"]?.let { look["border-top"] = it.css() }
            }
            look.forEach { (k, v) -> css.append(k).append(':').append(v).append(';') }
        } else {
            if (left > 0) css.append("padding-inline-start:").append(Fitted.inwards(left)).append(';') else if (left < 0) css.append("margin-inline-start:").append(Fitted.outwards(left)).append(';')
            if (right > 0) css.append("padding-inline-end:").append(Fitted.inwards(right)).append(';') else if (right < 0) css.append("margin-inline-end:").append(Fitted.outwards(right)).append(';')
            if (first != 0.0) css.append("text-indent:").append(Fitted.first(first, left)).append(';')
        }
        if (p.before > 0 && !(p.close && near != null)) css.append(if (boxed && !follows) "margin-top" else "padding-top").append(":${fmt(p.before.coerceAtMost(200.0))}pt;")
        if (abs(p.line - 1) > 0.01) css.append("line-height:${fmt(1.2 * p.line.coerceIn(0.6, 5.0))};")
        if (p.newPage) css.append("break-before:page;")
        css.append("font-size:${fmt(size)}pt;")
        val mark = label?.let {
            "<span class=\"n\" style=\"${FONT.find(line)?.value.orEmpty()}\">${esc(it.text)}</span>" + when (it.then) { Label.Then.TAB -> TAB; Label.Then.SPACE -> " "; Label.Then.NOTHING -> "" }
        }.orEmpty()
        to.html.append('<').append(tag).append(" style=\"").append(css)
        to.from = to.html.length
        to.html.append(under(p.after, boxed, bottom, false))
        to.to = to.html.length
        to.box = box
        to.bottom = bottom
        to.html.append('"')
        if (p.rightToLeft) to.html.append(" dir=\"rtl\"")
        if (mark.isNotEmpty() || line.contains(TAB)) {
            if (p.tabs.isNotEmpty()) to.html.append(" data-tabs=\"").append(p.tabs.joinToString(";") { "${fmt(it.at)},${it.align},${it.leader}" }).append('"')
            if (first < 0) to.html.append(" data-hang=\"").append(fmt(left)).append('"')
        }
        to.html.append('>').append(anchors).append(mark)
        if (line.isEmpty()) to.html.append("<br>") else to.html.append(line)
        to.html.append("</").append(tag).append('>')
        to.last = p
        line.clear()
        anchors.clear()
        visible = false
    }

    /** CSS of what is under a paragraph's text: the space [after] it, and before that the [bottom] of its box unless the box [goesOn]. */
    private fun under(after: Double, boxed: Boolean, bottom: String, goesOn: Boolean): String =
        (if (goesOn) "" else bottom) + if (after > 0) "${if (boxed && !goesOn) "margin" else "padding"}-bottom:${fmt(after.coerceAtMost(200.0))}pt;" else ""

    override val hasText: Boolean get() = visible

    /** Where a paragraph that stands in [depth] tables goes; deeper tables end before it. */
    private fun into(depth: Int): Block {
        while (tables.size > depth) endTable()
        if (tables.isEmpty()) begin()
        while (tables.size < minOf(depth, MAX_DEPTH)) tables += Table()
        return tables.lastOrNull()?.cell ?: out
    }

    /** What follows stands in [columns] columns, on a [newPage] or under what there is. */
    fun section(columns: Int, gap: Double, line: Boolean, breakBefore: String?) {
        while (tables.isNotEmpty()) endTable()
        val css = StringBuilder()
        if (breakBefore != null) css.append("break-before:$breakBefore;")
        if (columns > 1) css.append("column-count:$columns;column-gap:${fmt(gap)}pt;").append(if (line) "column-rule:0.5pt solid #000;" else "")
        this.columns = columns
        this.gap = gap
        section = "<div class=\"sec\" style=\"$css\">"
    }

    /** Where the open section's columns are described in the text, -1 for a single one. */
    private var columnsAt = -1

    /** Columns are equally long only when the text [goesOn] below them on the same page. */
    private fun endSection(goesOn: Boolean) {
        if (!inSection) return
        if (columnsAt >= 0) out.html.insert(columnsAt, if (goesOn) "column-fill:balance;" else "column-fill:auto;")
        columnsAt = -1
        out.html.append("</div>")
    }

    /** Writes the beginning of a section once something stands in it: an empty one at the end makes no page. */
    private fun begin() {
        val s = section ?: return
        section = null
        endSection(goesOn = "break-before:page" !in s)
        columnsAt = if ("column-count" in s) out.html.length + s.indexOf("column-count") else -1
        out.html.append(s)
        out.forget()
        inSection = true
    }

    override fun endParagraph(p: Paragraph, size: Double, depth: Int, label: Label?) = append(p, size, label, depth)

    override fun endCell(p: Paragraph, size: Double, depth: Int, label: Label?) {
        append(p, size, label, maxOf(depth, 1))
        val t = tables.last()
        t.cells += t.cell.html.toString()
        t.cell = Block()
    }

    override fun endRow(shape: List<RowCell>, look: RowLook, depth: Int) {
        while (tables.size > maxOf(depth, 1)) endTable()
        val t = tables.lastOrNull() ?: return
        if (t.cells.isNotEmpty()) {
            val whole = shape.takeIf { it.size >= t.cells.size && it.all { c -> c.right >= c.left } }
                ?: t.cells.indices.map { RowCell(it * 470.0 / t.cells.size, (it + 1) * 470.0 / t.cells.size) }
            t.rows += Row(whole.take(t.cells.size), t.cells.toList(), look)
        }
        t.cells.clear()
        t.cell = Block()
    }

    /**
     * Writes the innermost table: every edge a cell has in any row is a column of the HTML table,
     * so rows of different cells stand under each other as they should. One too wide for the page
     * gets smaller by itself: otherwise the print engine would shrink all of the document.
     */
    private fun endTable() {
        val t = tables.last()
        // A row cut off by a damaged file.
        if (t.cell.html.isNotEmpty()) t.cells += t.cell.html.toString()
        if (t.cells.isNotEmpty()) endRow(emptyList(), RowLook(listOf("top", "right", "bottom", "left", "insideH", "insideV").associateWith { THIN }), tables.size)
        tables.removeAt(tables.lastIndex)
        val rows = t.rows
        if (rows.isEmpty()) return
        val to = tables.lastOrNull()?.cell ?: out
        to.forget()
        val edges = ArrayList<Double>()
        for (e in rows.flatMap { r -> r.cells.flatMap { listOf(it.left, it.right) } }.sorted()) if (edges.isEmpty() || e - edges.last() > 2) edges += e
        fun edge(v: Double) = edges.binarySearch(v).let { i -> if (i >= 0) i else (-i - 1).let { k -> if (k == edges.size || k > 0 && v - edges[k - 1] <= edges[k] - v) k - 1 else k } }
        val margin = edges.first().coerceIn(-20.0, 300.0)
        val width = edges.last() - edges.first()
        // A table in a table is held by its cell.
        val room = if (tables.isEmpty()) (textWidth() - gap * (columns - 1)) / columns else Double.MAX_VALUE
        val needed = width + maxOf(margin, 0.0)
        // Word lets a table hang into the margins by the space inside its cells.
        val fit = if (needed > room + 12) room / needed else 1.0
        val zoom = maxOf(fit, SMALLEST)
        val narrower = fit / zoom
        val html = to.html
        if (zoom < 1) html.append("<div class=\"fit\" style=\"zoom:").append(fmt(zoom)).append("\">")
        html.append("<table class=\"grid\"${if (rows.any { it.look.rightToLeft }) " dir=\"rtl\"" else ""} style=\"width:${fmt(width * narrower)}pt;margin-inline-start:${fmt(margin * narrower)}pt\"><colgroup>")
        edges.zipWithNext { a, b -> html.append("<col style=\"width:${fmt((b - a) * narrower)}pt\">") }
        html.append("</colgroup>")
        fun above(r: Row, c: RowCell) = r.cells.firstOrNull { abs(it.left - c.left) < 2 }
        // A cell can't go on from the heading into the rest.
        val heads = rows.takeWhile { it.look.isHead }.size.takeIf { it < rows.size && rows[it].cells.none { c -> c.goesOn } } ?: 0
        rows.forEachIndexed { y, row ->
            if (heads > 0 && y == 0) html.append("<thead>")
            if (heads > 0 && y == heads) html.append("</thead><tbody>")
            html.append("<tr>")
            var at = 0
            row.cells.forEachIndexed { x, c ->
                val from = edge(c.left)
                val end = maxOf(edge(c.right), from + 1)
                if (from > at) html.append("<td class=\"none\" colspan=\"${from - at}\"></td>")
                at = maxOf(at, end)
                if (c.goesOn && y > 0 && above(rows[y - 1], c) != null) return@forEachIndexed
                var down = 1
                while (y + down < rows.size && above(rows[y + down], c)?.goesOn == true) down++
                html.append("<td")
                if (end - from > 1) html.append(" colspan=\"${end - from}\"")
                if (down > 1) html.append(" rowspan=\"$down\"")
                val lowest = if (down > 1) above(rows[y + down - 1], c) ?: c else c
                val lines = listOf(
                    "top" to (c.lines["top"] ?: row.look.lines[if (y == 0) "top" else "insideH"]),
                    "right" to (c.lines["right"] ?: row.look.lines[if (x == row.cells.lastIndex) "right" else "insideV"]),
                    "bottom" to (lowest.lines["bottom"] ?: row.look.lines[if (y + down == rows.size) "bottom" else "insideH"]),
                    "left" to (c.lines["left"] ?: row.look.lines[if (x == 0) "left" else "insideV"])
                ).mapNotNull { (side, l) -> l?.takeUnless { it.none }?.let { side to it.css() } }
                val usual = lines.size == 4 && lines.all { it.second == USUAL_LINE }
                if (usual) html.append(" class=\"line\"")
                val css = (if (usual) "" else lines.joinToString("") { (side, l) -> "border-$side:$l;" }) + c.fill?.let { "background:$it" }.orEmpty()
                if (css.isNotEmpty()) html.append(" style=\"").append(css).append('"')
                html.append('>').append(row.html[x]).append("</td>")
            }
            html.append("</tr>")
        }
        html.append(if (heads > 0) "</tbody></table>" else "</table>")
        if (zoom < 1) html.append("</div>")
    }

    /** Ends what is still open. */
    private fun end() {
        if (line.isNotEmpty()) endParagraph(Paragraph(), 11.0, tables.size)
        while (tables.isNotEmpty()) endTable()
    }

    /** All of it as a page. [missing]: what is left out; [margins]: headers and footers; [usualTab]: how far tabs go where there is no stop, in points. */
    fun document(page: PageSetup, missing: List<String>, margins: PageMargins, usualTab: Double): WordHtml {
        end()
        // Empty lines at the end would make an empty last page.
        var end = out.html.length
        while (true) {
            val from = out.html.lastIndexOf("<p style=\"", end - 1).takeIf { it >= 0 } ?: break
            if (!EMPTY.matches(out.html.subSequence(from, end))) break
            end = from
        }
        out.html.setLength(end)
        endSection(goesOn = false)
        // Notes stand at the end: CSS can't put them at the foot of their page.
        if (notes.isNotEmpty()) {
            out.html.append("<div class=\"notes\"><hr>")
            for (n in notes) {
                n.end()
                out.html.append("<div id=\"").append(n.note?.name).append("\">").append(n.out.html).append("</div>")
            }
            out.html.append("</div>")
        }
        fonts += margins.fonts
        return OfficePages.document(
            out.html, CSS + Fitted.tabs(usualTab), fonts, margins.page(page), notes = missing, pictures = pictures + margins.pictures,
            boxes = margins.boxes(page), hasPageNumbers = margins.hasOwnNumbers, bodyAttributes = " data-deftab=\"${fmt(usualTab)}\""
        )
    }

    private companion object {
        const val TAB = "<span class=\"t\"></span>"
        const val SMALLEST = 0.5
        const val MAX_DEPTH = 8
        val FONT = Regex("font-family:[^;]*;")
        /** An empty line, without a line or a colour of its own. */
        val EMPTY = Regex("<p style=\"(?![^\"]*(?:border-|background))[^\"]*\"(?: dir=\"rtl\")?>(?:<span id=\"[^\"]*\"></span>)*<br></p>")
        val THIN = Border("single", 0.5, null)
        val USUAL_LINE = THIN.css()

        const val CSS = "p,h1,h2,h3,h4,h5,h6{margin:0;font-weight:normal;line-height:1.2;white-space:pre-wrap}h1,h2,h3,h4,h5,h6{break-after:avoid}" +
            "img{max-width:100%}.side{float:left;margin:0 9pt 4pt 0}.side.right{float:right;margin:0 0 4pt 9pt}.side.middle{float:none;display:block;margin:4pt auto}.sec{display:flow-root}.n{white-space:pre;text-indent:0}" +
            ".notes{margin-top:12pt}.notes hr{border:none;border-top:0.5pt solid #000;width:33%;margin:0 0 6pt}" +
            ".grid{border-collapse:collapse;table-layout:fixed;max-width:100%}.grid td{padding:0 5pt;vertical-align:top}.grid td.line{border:0.5pt solid #000}.grid tr,.grid thead{break-inside:avoid}a{color:#0563C1}a[href^=\"#\"]{color:inherit;text-decoration:none}"
    }
}
