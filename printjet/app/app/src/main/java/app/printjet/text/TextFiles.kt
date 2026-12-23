package app.printjet.text

import android.content.Context
import app.printjet.ai.Markdown
import app.printjet.word.DocxHtml
import app.printjet.word.HtmlPdf
import java.io.File

/** The text of pages as a document of its own. */
object TextFiles {

    /** Plain text, with an empty line between pages. */
    fun writeText(pages: List<TextPage?>, out: File) = out.writeText(pages.joined() + "\n")

    /** A Word file: a paragraph for each line, tables as tables, and a page break between pages. */
    fun writeWord(pages: List<TextPage?>, out: File) = Markdown.writeWord(
        pages.withText().joinToString("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>") { page ->
            page.parts.joinToString("") { p -> if (p is TextTable) table(p) else (p as TextPiece).text.lines().joinToString("") { paragraph(it) } }
        }, out
    )

    private fun paragraph(text: String) =
        "<w:p><w:pPr>${if (isRightToLeft(text)) "<w:bidi/>" else ""}<w:spacing w:after=\"60\"/></w:pPr>${run(text)}</w:p>"

    private fun run(text: String) = "<w:r>${if (isRightToLeft(text)) "<w:rPr><w:rtl/></w:rPr>" else ""}<w:t xml:space=\"preserve\">${Markdown.xml(text)}</w:t></w:r>"

    private fun table(t: TextTable): String {
        val whole = 9600
        fun wide(c: Int, across: Int = 1) = ((t.columns[c + across] - t.columns[c]) / t.box.width * whole).toInt().coerceAtLeast(1)
        val edges = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { "<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }
        val rows = (0 until t.rowCount).joinToString("") { r ->
            "<w:tr>" + t.cells.filter { r in it.row until it.row + it.down }.sortedBy { it.column }.joinToString("") { c ->
                val merge = if (c.down > 1) "<w:vMerge${if (c.row == r) " w:val=\"restart\"" else ""}/>" else ""
                val span = if (c.across > 1) "<w:gridSpan w:val=\"${c.across}\"/>" else ""
                "<w:tc><w:tcPr><w:tcW w:w=\"${wide(c.column, c.across)}\" w:type=\"dxa\"/>$span$merge</w:tcPr>" +
                    (if (c.row == r) c.text.lines().joinToString("") { "<w:p>${run(it)}</w:p>" } else "<w:p/>") + "</w:tc>"
            } + "</w:tr>"
        }
        return "<w:tbl><w:tblPr><w:tblW w:w=\"$whole\" w:type=\"dxa\"/><w:tblBorders>$edges</w:tblBorders></w:tblPr><w:tblGrid>" +
            (0 until t.columnCount).joinToString("") { "<w:gridCol w:w=\"${wide(it)}\"/>" } + "</w:tblGrid>$rows</w:tbl><w:p/>"
    }

    /** A PDF of the text alone, on ordinary paper; every page begins on a new sheet. */
    suspend fun writePdf(context: Context, pages: List<TextPage?>, out: File) = HtmlPdf.write(context, html(pages), out, style = STYLE)

    internal fun html(pages: List<TextPage?>): String = pages.withText().joinToString("") { page ->
        "<div class=\"page\">" + page.parts.joinToString("") { p ->
            if (p is TextTable) "<table>" + (0 until p.rowCount).joinToString("") { r ->
                "<tr>" + p.cells.filter { it.row == r }.joinToString("") { "<td dir=\"auto\" rowspan=\"${it.down}\" colspan=\"${it.across}\">${lines(it.text)}</td>" } + "</tr>"
            } + "</table>" else "<p dir=\"auto\">${lines(p.plain)}</p>"
        } + "</div>"
    }

    private const val STYLE = "body{font-family:sans-serif;font-size:11pt}p{margin:0 0 3pt}.page+.page{break-before:page;page-break-before:always}" +
        "table{width:100%;margin:6pt 0}td{border:1px solid #999;padding:3pt 5pt}"

    private fun lines(s: String) = s.lines().joinToString("<br>") { DocxHtml.esc(it) }

    private fun List<TextPage?>.withText() = filterNotNull().filter { it.text.isNotBlank() }

    private fun isRightToLeft(s: String) = s.firstOrNull { it.isLetter() }?.let {
        Character.getDirectionality(it) in setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC)
    } == true
}
