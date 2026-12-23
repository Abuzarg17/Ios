package app.printjet.convert

import app.printjet.ai.Block
import app.printjet.ai.Run
import app.printjet.convert.OfficeZip.Companion.esc
import app.printjet.word.PageSetup
import java.io.File

/**
 * Writes Word files (.docx) of whole pages: Word's own heading styles, lists, tables, a page
 * break between pages, and writing from right to left. (The one in ai/Markdown.kt is for the
 * AI's answers: one text, without pages.)
 */
internal object DocxWriter {

    private const val W = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""

    /** Twips: 20 to a point. */
    private fun twips(points: Double) = Math.round(points * 20)

    fun write(pages: List<List<Block>>, out: File, paper: PageSetup) = OfficeZip(out).use { zip ->
        val type = "application/vnd.openxmlformats-officedocument.wordprocessingml"
        zip.contents(mapOf("word/document.xml" to "$type.document.main+xml", "word/styles.xml" to "$type.styles+xml"), "word/document.xml")
        zip.links("word/_rels/document.xml.rels", listOf("styles" to "styles.xml"))
        zip.part("word/styles.xml", styles())
        val width = twips(paper.textWidth)
        val body = pages.withIndex().joinToString("") { (n, blocks) ->
            // The break belongs to the next page's first paragraph: a paragraph of its own could end up alone on a page.
            blocks.withIndex().joinToString("") { (i, b) ->
                val first = n > 0 && i == 0
                when (b) {
                    is Block.Line -> paragraph(b, first)
                    is Block.Table -> (if (first) BREAK else "") + table(b, width)
                }
            }.ifEmpty { if (n > 0) BREAK else "<w:p/>" }
        }
        zip.part(
            "word/document.xml",
            "<w:document $W><w:body>$body<w:sectPr><w:pgSz w:w=\"${twips(paper.widthPt)}\" w:h=\"${twips(paper.heightPt)}\"${if (paper.widthPt > paper.heightPt) " w:orient=\"landscape\"" else ""}/>" +
                "<w:pgMar w:top=\"${twips(paper.top)}\" w:right=\"${twips(paper.right)}\" w:bottom=\"${twips(paper.bottom)}\" w:left=\"${twips(paper.left)}\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>"
        )
    }

    private const val BREAK = "<w:p><w:pPr><w:pageBreakBefore/><w:spacing w:after=\"0\"/></w:pPr></w:p>"

    private fun styles(): String {
        fun heading(level: Int, size: Int) = "<w:style w:type=\"paragraph\" w:styleId=\"Heading$level\"><w:name w:val=\"heading $level\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"80\"/><w:outlineLvl w:val=\"${level - 1}\"/></w:pPr><w:rPr><w:b/><w:bCs/><w:sz w:val=\"$size\"/><w:szCs w:val=\"$size\"/></w:rPr></w:style>"
        return "<w:styles $W><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Arial\"/><w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr></w:rPrDefault>" +
            "<w:pPrDefault><w:pPr><w:spacing w:after=\"120\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
            heading(1, 34) + heading(2, 28) + heading(3, 24) + "</w:styles>"
    }

    private fun paragraph(l: Block.Line, newPage: Boolean): String {
        val rtl = rightToLeft(l.runs)
        val left = 360 * l.indent + if (l.bullet != null) 360 else 0
        // The order of these is fixed by the format.
        val set = (if (l.level > 0) "<w:pStyle w:val=\"Heading${l.level.coerceAtMost(3)}\"/>" else "") +
            (if (newPage) "<w:pageBreakBefore/>" else "") + (if (rtl) "<w:bidi/>" else "") +
            (if (l.bullet != null) "<w:spacing w:after=\"40\"/>" else "") +
            if (left > 0) "<w:ind w:left=\"$left\"${if (l.bullet != null) " w:hanging=\"360\"" else ""}/>" else ""
        val bullet = l.bullet?.let { run("$it\t", false, rtl) }.orEmpty()
        return "<w:p><w:pPr>$set</w:pPr>$bullet${l.runs.joinToString("") { run(it.text, it.bold, rtl) }}</w:p>"
    }

    private fun table(t: Block.Table, width: Long): String {
        val columns = t.rows.maxOf { it.size }
        // As wide as what is in them asks for, within reason.
        val wants = (0 until columns).map { c -> t.rows.maxOf { r -> r.getOrNull(c).orEmpty().sumOf { it.text.length } }.coerceIn(4, 40) }
        val widths = wants.map { width * it / wants.sum() }
        val edges = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { "<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }
        val rtl = PageLayout.isRtlTable(t.rows.map { r -> r.map { c -> c.joinToString("") { it.text } } })
        val rows = t.rows.joinToString("") { r ->
            "<w:tr>" + (0 until columns).joinToString("") { c ->
                val cell = r.getOrNull(c).orEmpty()
                val right = rightToLeft(cell)
                "<w:tc><w:tcPr><w:tcW w:w=\"${widths[c]}\" w:type=\"dxa\"/></w:tcPr><w:p><w:pPr>${if (right) "<w:bidi/>" else ""}<w:spacing w:before=\"20\" w:after=\"20\"/></w:pPr>" +
                    cell.joinToString("") { run(it.text, it.bold, right) } + "</w:p></w:tc>"
            } + "</w:tr>"
        }
        return "<w:tbl><w:tblPr>${if (rtl) "<w:bidiVisual/>" else ""}<w:tblW w:w=\"$width\" w:type=\"dxa\"/><w:tblBorders>$edges</w:tblBorders><w:tblLayout w:type=\"fixed\"/></w:tblPr>" +
            "<w:tblGrid>${widths.joinToString("") { "<w:gridCol w:w=\"$it\"/>" }}</w:tblGrid>$rows</w:tbl><w:p><w:pPr><w:spacing w:after=\"60\"/></w:pPr></w:p>"
    }

    private fun rightToLeft(runs: List<Run>) = PageLayout.isRtl(runs.joinToString("") { it.text })

    private fun run(text: String, bold: Boolean, rtl: Boolean): String {
        val set = (if (bold) "<w:b/><w:bCs/>" else "") + if (rtl) "<w:rtl/>" else ""
        val content = esc(text).split('\t').joinToString("<w:tab/>") { part ->
            part.split('\n').joinToString("<w:br/>") { if (it.isEmpty()) "" else "<w:t xml:space=\"preserve\">$it</w:t>" }
        }
        return "<w:r>${if (set.isEmpty()) "" else "<w:rPr>$set</w:rPr>"}$content</w:r>"
    }
}
