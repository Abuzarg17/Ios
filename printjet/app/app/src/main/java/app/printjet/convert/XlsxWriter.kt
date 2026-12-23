package app.printjet.convert

import app.printjet.convert.OfficeZip.Companion.OFFICE
import app.printjet.convert.OfficeZip.Companion.esc
import java.io.File

/** Writes Excel files (.xlsx): "Sheet 1", "Sheet 2"…, numbers as numbers, everything else as text. */
internal object XlsxWriter {

    private const val S = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"

    /** Excel's own limits. */
    private const val MOST_LETTERS = 32_767

    fun write(sheets: List<List<List<Cell>>>, out: File) = OfficeZip(out).use { zip ->
        val type = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        val count = sheets.size
        zip.contents(
            mapOf("xl/workbook.xml" to "$type.sheet.main+xml", "xl/styles.xml" to "$type.styles+xml", "xl/sharedStrings.xml" to "$type.sharedStrings+xml") +
                (1..count).associate { "xl/worksheets/sheet$it.xml" to "$type.worksheet+xml" },
            "xl/workbook.xml"
        )
        zip.part(
            "xl/workbook.xml",
            "<workbook xmlns=\"$S\" xmlns:r=\"$OFFICE/relationships\"><bookViews><workbookView/></bookViews><sheets>" + (1..count).joinToString("") { "<sheet name=\"Sheet $it\" sheetId=\"$it\" r:id=\"rId$it\"/>" } + "</sheets></workbook>"
        )
        zip.links("xl/_rels/workbook.xml.rels", (1..count).map { "worksheet" to "worksheets/sheet$it.xml" } + ("styles" to "styles.xml") + ("sharedStrings" to "sharedStrings.xml"))

        val looks = LinkedHashMap<Pair<String?, Boolean>, Int>().apply { put(null to false, 0) }
        val texts = LinkedHashMap<String, Int>()
        var used = 0
        sheets.forEachIndexed { n, rows ->
            val xml = StringBuilder("<worksheet xmlns=\"$S\">")
            val columns = rows.filter { it.size > 1 }.maxOfOrNull { it.size } ?: 0
            // Tables are in reading order; in Arabic or Hebrew the first column stands at the right.
            val rtl = PageLayout.isRtlTable(rows.filter { it.size > 1 }.ifEmpty { rows }.map { r -> r.map(Cell::text) })
            if (rtl) xml.append("<sheetViews><sheetView rightToLeft=\"1\" workbookViewId=\"0\"/></sheetViews>")
            // As wide as the cells; a line across the page may run on over empty cells.
            if (columns > 0) xml.append("<cols>").apply {
                for (c in 0 until columns) append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"${(rows.filter { it.size > 1 }.maxOf { it.getOrNull(c)?.text?.length ?: 0 } + 3).coerceIn(9, 60)}\" customWidth=\"1\"/>")
            }.append("</cols>")
            xml.append("<sheetData>")
            rows.forEachIndexed { r, cells ->
                xml.append("<row r=\"${r + 1}\">")
                cells.forEachIndexed { c, cell ->
                    if (cell.text.isNotEmpty()) {
                        val look = looks.getOrPut(cell.format to cell.bold) { looks.size }
                        val at = "r=\"${column(c)}${r + 1}\"" + if (look > 0) " s=\"$look\"" else ""
                        if (cell.number != null) xml.append("<c $at><v>${cell.number}</v></c>")
                        else {
                            xml.append("<c $at t=\"s\"><v>${texts.getOrPut(cell.text.take(MOST_LETTERS)) { texts.size }}</v></c>")
                            used++
                        }
                    }
                }
                xml.append("</row>")
            }
            zip.part("xl/worksheets/sheet${n + 1}.xml", xml.append("</sheetData></worksheet>").toString())
        }
        zip.part("xl/styles.xml", styles(looks.keys.toList()))
        zip.part("xl/sharedStrings.xml", "<sst xmlns=\"$S\" count=\"$used\" uniqueCount=\"${texts.size}\">" + texts.keys.joinToString("") { "<si><t xml:space=\"preserve\">${esc(it)}</t></si>" } + "</sst>")
    }

    /** 0: A, 25: Z, 26: AA. */
    fun column(index: Int): String = if (index < 26) "${'A' + index}" else column(index / 26 - 1) + ('A' + index % 26)

    private fun styles(looks: List<Pair<String?, Boolean>>): String {
        // Numbers below 164 are Excel's own.
        val formats = looks.mapNotNull { it.first }.distinct().withIndex().associate { (i, f) -> f to 164 + i }
        return "<styleSheet xmlns=\"$S\">" +
            (if (formats.isEmpty()) "" else "<numFmts count=\"${formats.size}\">" + formats.entries.joinToString("") { "<numFmt numFmtId=\"${it.value}\" formatCode=\"${esc(it.key)}\"/>" } + "</numFmts>") +
            "<fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font></fonts>" +
            "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
            "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
            "<cellXfs count=\"${looks.size}\">" + looks.joinToString("") { (f, bold) ->
                "<xf numFmtId=\"${formats[f] ?: 0}\" fontId=\"${if (bold) 1 else 0}\" fillId=\"0\" borderId=\"0\" xfId=\"0\"${if (f != null) " applyNumberFormat=\"1\"" else ""}${if (bold) " applyFont=\"1\"" else ""}/>"
            } + "</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"
    }
}
