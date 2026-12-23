package app.printjet.office

import android.util.Xml
import app.printjet.word.DocxPackage
import app.printjet.word.WordException
import app.printjet.word.attr
import app.printjet.word.find
import app.printjet.word.kid
import app.printjet.word.kids
import app.printjet.word.kv
import app.printjet.word.flag
import app.printjet.word.num
import java.util.Locale
import org.w3c.dom.Element
import org.xmlpull.v1.XmlPullParser

/**
 * An Excel workbook (.xlsx, .xlsm, .xltx): its visible sheets with the stored values, formats,
 * widths, merged cells and links. Formulas aren't computed. Charts, pictures, notes and
 * conditional colours are left out. Reads each sheet from the zip as it goes, up to [maxRows].
 */
internal class XlsxReader(private val pkg: DocxPackage, private val maxRows: Int, locale: Locale, private val going: () -> Unit = {}) {

    private val main = pkg.documentPath
    private val rels = pkg.rels(main)
    private val book: Element = pkg.xml(main) ?: throw WordException("This Excel file is damaged and can't be opened.")
    private val formats = NumberFormats(locale, book.kid("workbookPr")?.attr("date1904") in setOf("1", "true"))
    private val colors = OfficeColors(part("theme")?.let(pkg::xml))
    private val formatCodes = HashMap<Int, String>()
    private val looks: List<Pair<Look, String>> = readStyles(part("styles")?.let(pkg::xml))
    private val strings: List<String> = readStrings()
    private var cells = 0

    private fun part(kind: String): String? = rels.values.firstOrNull { it.kind == kind && !it.external }?.target

    fun read(): List<Sheet> = book.kid("sheets")?.kids("sheet").orEmpty()
        .filter { it.attr("state").let { s -> s == null || s == "visible" } }
        .mapNotNull { s ->
            val rel = rels[s.attr("id")] ?: return@mapNotNull null
            val name = s.attr("name") ?: "Sheet"
            when (rel.kind) {
                "worksheet" -> readSheet(name, rel.target)
                "chartsheet" -> Sheet(name).apply { leftOut += "Charts" }
                else -> null
            }
        }

    // ---- styles.xml ----

    private class Font(val name: String?, val size: Double, val bold: Boolean, val italic: Boolean, val underline: Boolean, val strike: Boolean, val color: String?)

    /** The look and the number format of each cell style, by its number. */
    private fun readStyles(root: Element?): List<Pair<Look, String>> {
        root ?: return listOf(Look.PLAIN to "General")
        root.kid("numFmts")?.kids("numFmt")?.forEach { f -> f.attr("numFmtId")?.toIntOrNull()?.let { formatCodes[it] = f.attr("formatCode").orEmpty() } }
        val palette = root.kid("colors")?.kid("indexedColors")?.kids("rgbColor")?.map { it.attr("rgb").orEmpty().takeLast(6) }
        fun color(e: Element?) = if (palette != null) colors.ofCell(e, palette) else colors.ofCell(e)
        val fonts = root.kid("fonts")?.kids("font").orEmpty().map { f ->
            Font(
                f.kv("name"), f.kid("sz")?.num("val") ?: 11.0, f.flag("b") == true, f.flag("i") == true,
                f.flag("u") == true, f.flag("strike") == true, color(f.kid("color"))
            )
        }
        val fills = root.kid("fills")?.kids("fill").orEmpty().map { f ->
            val pattern = f.kid("patternFill")
            when {
                pattern != null && pattern.attr("patternType") !in setOf(null, "none") ->
                    color(pattern.kid("fgColor")) ?: if (pattern.attr("patternType") == "solid") null else "#C0C0C0"
                else -> color(f.kid("gradientFill")?.kid("stop")?.kid("color"))
            }
        }
        val borders = root.kid("borders")?.kids("border").orEmpty().map { b ->
            listOf(b.kid("top"), b.kid("right") ?: b.kid("end"), b.kid("bottom"), b.kid("left") ?: b.kid("start"))
                .map { side -> Look.border(side?.attr("style"), color(side?.kid("color"))) }
        }
        return root.kid("cellXfs")?.kids("xf").orEmpty().map { xf ->
            val font = xf.attr("fontId")?.toIntOrNull()?.let(fonts::getOrNull)
            val a = xf.kid("alignment")
            Look(
                font = font?.name, size = font?.size?.coerceIn(1.0, 200.0) ?: 11.0, bold = font?.bold == true, italic = font?.italic == true,
                underline = font?.underline == true, strike = font?.strike == true, color = font?.color,
                fill = xf.attr("fillId")?.toIntOrNull()?.let(fills::getOrNull),
                borders = xf.attr("borderId")?.toIntOrNull()?.let(borders::getOrNull) ?: Look.NO_BORDERS,
                align = when (a?.attr("horizontal")) {
                    "left", "fill" -> "left"
                    "center", "centerContinuous" -> "center"
                    "right" -> "right"
                    "justify", "distributed" -> "justify"
                    else -> null
                },
                vertical = when (a?.attr("vertical")) { "top" -> "top"; "center", "distributed", "justify" -> "middle"; else -> "bottom" },
                wrap = a?.attr("wrapText") in setOf("1", "true") || a?.attr("horizontal") in setOf("justify", "distributed"),
                indent = a?.attr("indent")?.toIntOrNull()?.coerceIn(0, 30) ?: 0
            ) to (xf.attr("numFmtId")?.toIntOrNull() ?: 0).let { formatCodes[it] ?: formats.builtIn(it) }
        }.ifEmpty { listOf(Look.PLAIN to "General") }
    }

    // ---- shared strings and sheets, read as a stream ----

    /** Goes through a part tag by tag. DTDs aren't processed, so nothing outside is loaded and nothing grows. */
    private fun parse(part: String, onTag: (XmlPullParser, start: Boolean) -> Boolean) {
        val stream = pkg.stream(part, MAX_PART) { tooBig() } ?: throw WordException("This Excel file is damaged: a sheet is missing.")
        stream.use {
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            p.setInput(it, null)
            var tags = 0
            while (true) when (p.next().also { if (++tags and 255 == 0) going() }) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.START_TAG -> {
                    if (p.depth > MAX_DEPTH) throw WordException("This Excel file is damaged and can't be opened.")
                    if (!onTag(p, true)) return
                }
                XmlPullParser.END_TAG -> if (!onTag(p, false)) return
            }
        }
    }

    private fun XmlPullParser.get(name: String): String? = getAttributeValue(null, name)

    /** The text up to the end of the tag it stands on. */
    private fun XmlPullParser.text(): String {
        val out = StringBuilder()
        while (true) when (next()) {
            XmlPullParser.TEXT -> out.append(text)
            XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> return out.toString()
        }
    }

    private fun readStrings(): List<String> {
        val part = part("sharedStrings")?.takeIf(pkg::has) ?: return emptyList()
        val out = ArrayList<String>()
        val one = StringBuilder()
        var reading = false // not how it is said (rPh)
        var size = 0L
        parse(part) { p, start ->
            when (p.name) {
                "si" -> if (start) one.clear() else {
                    out += one.toString()
                    size += one.length
                    if (size > MAX_TEXT) tooBig()
                }
                "rPh" -> reading = start
                "t" -> if (start && !reading) one.append(p.text())
            }
            true
        }
        return out
    }

    private fun readSheet(name: String, part: String): Sheet {
        val sheet = Sheet(name)
        val links = pkg.rels(part)
        var row = -1
        var column = -1
        var current: Row? = null
        // The cell being read
        var type: String? = null
        var style = 0
        var value: String? = null
        var formula: String? = null
        val inline = StringBuilder()
        var phonetic = false
        parse(part) { p, start ->
            if (start) when (p.name) {
                "sheetFormatPr" -> {
                    p.get("defaultColWidth")?.toDoubleOrNull()?.let { sheet.width = columnPixels(it) }
                    p.get("defaultRowHeight")?.toDoubleOrNull()?.let { sheet.height = it * 4 / 3 }
                }
                "sheetView" -> sheet.rightToLeft = p.get("rightToLeft") in setOf("1", "true")
                "pane" -> if (p.get("state")?.startsWith("frozen") == true) sheet.frozen = p.get("ySplit")?.toDoubleOrNull()?.toInt() ?: 0
                "col" -> {
                    val first = p.get("min")?.toIntOrNull()
                    val last = p.get("max")?.toIntOrNull()
                    if (first != null && last != null && sheet.columns.size < 16384) {
                        sheet.columns += Columns(first - 1, last - 1, p.get("width")?.toDoubleOrNull()?.let(::columnPixels), p.get("hidden") in setOf("1", "true"))
                    }
                }
                "row" -> {
                    row = p.get("r")?.toIntOrNull()?.minus(1) ?: (row + 1)
                    column = -1
                    current = null
                    if (sheet.rows.size >= maxRows) {
                        // The rest of the sheet matters too (merged cells, whether there is more text), so it is read on.
                    } else {
                        val height = p.get("ht")?.toDoubleOrNull()
                        val hidden = p.get("hidden") in setOf("1", "true")
                        current = if (height != null || hidden) sheet.row(row).also { it.height = height?.times(4.0 / 3); it.hidden = hidden } else Row()
                    }
                }
                "c" -> {
                    column = p.get("r")?.let(::cellAt)?.second ?: (column + 1)
                    type = p.get("t")
                    style = p.get("s")?.toIntOrNull() ?: 0
                    value = null
                    formula = null
                    inline.clear()
                }
                "f" -> if (current != null) formula = p.text()
                "v" -> if (current != null) value = p.text() else if (!sheet.more && p.text().isNotEmpty()) sheet.more = true
                "rPh" -> phonetic = true
                "t" -> if (current != null && !phonetic) inline.append(p.text()) else if (current == null && !sheet.more && p.text().isNotEmpty()) sheet.more = true
                "mergeCell" -> if (sheet.merged.size < MAX_MERGED) p.get("ref")?.let(::areaOf)?.let { sheet.merged += it }
                "hyperlink" -> {
                    val target = p.getAttributeValue(RELS, "id") ?: p.getAttributeValue(RELS_STRICT, "id")
                    val url = links[target]?.takeIf { it.external }?.target
                    val area = p.get("ref")?.let(::areaOf)
                    if (url != null && area != null) sheet.rows.subMap(area.top, true, area.bottom, true).values.forEach { r ->
                        r.cells.forEach { if (it.column in area.left..area.right) it.link = url }
                    }
                }
                "printOptions" -> sheet.gridLines = p.get("gridLines") in setOf("1", "true")
                "pageSetup" -> {
                    sheet.landscape = p.get("orientation") == "landscape"
                    sheet.paper = p.get("paperSize")?.toIntOrNull()
                }
            } else when (p.name) {
                "rPh" -> phonetic = false
                "c" -> current?.let { r ->
                    val cell = cell(column, type, style, value, formula, inline)
                    if (cell != null && column < 16384) {
                        if (++cells > MAX_CELLS) tooBig()
                        r.cells += cell
                        if (sheet.rows[row] !== r) sheet.rows[row] = r
                    }
                }
            }
            true
        }
        links.values.filter { it.kind == "drawing" && !it.external }.mapNotNull { pkg.xml(it.target) }.forEach { d ->
            if (d.find("graphicFrame") != null) sheet.leftOut += "Charts"
            if (d.find("pic") != null) sheet.leftOut += "Pictures"
            if (d.find("sp") != null) sheet.leftOut += "Text boxes"
        }
        return sheet
    }

    private fun cell(column: Int, type: String?, style: Int, value: String?, formula: String?, inline: CharSequence): Cell? {
        val (look, format) = looks.getOrNull(style) ?: looks[0]
        val number = if (type == null || type == "n") value?.trim()?.toDoubleOrNull() else null
        if (number != null) {
            val shown = formats.show(number, format)
            return Cell(column, shown.text, look, number = true, color = shown.color)
        }
        val text = when (type) {
            "s" -> value?.trim()?.toIntOrNull()?.let(strings::getOrNull)
            "inlineStr" -> inline.toString()
            "b" -> value?.let { if (it.trim() == "1") "TRUE" else "FALSE" }
            else -> value
        }.orEmpty()
        return when {
            text.isNotEmpty() -> Cell(column, if (type == "b" || type == "e") text else formats.show(text, format), if ((type == "b" || type == "e") && look.align == null) look.copy(align = "center") else look)
            // A program wrote the formula without its result: better the formula than nothing.
            value.isNullOrEmpty() && type != "str" && !formula.isNullOrEmpty() -> Cell(column, "=$formula", look)
            look.isSeen -> Cell(column, "", look)
            else -> null
        }
    }

    companion object {
        private const val RELS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        private const val RELS_STRICT = "http://purl.oclc.org/ooxml/officeDocument/relationships"
        private const val MAX_DEPTH = 64
        private const val MAX_MERGED = 20_000
        private const val MAX_TEXT = 50_000_000L
        /** How much a sheet may be once it is unpacked: several times what the most cells need. */
        private const val MAX_PART = 256L * 1024 * 1024

        /** More than a phone's memory holds comfortably, and thousands of pages. */
        const val MAX_CELLS = 600_000

        fun tooBig(): Nothing = throw WordException("This spreadsheet is too big for this phone. Open it in Excel or Google Sheets, and save the part you need as its own file.")
    }
}
