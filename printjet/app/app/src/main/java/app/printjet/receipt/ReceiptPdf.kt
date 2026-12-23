package app.printjet.receipt

import android.content.Context
import app.printjet.word.DocxHtml
import app.printjet.word.HtmlPdf
import java.io.File
import java.util.Locale

/** The data of receipts as an A4 PDF: a new page for each, in the order of the screen, without what is missing. */
object ReceiptPdf {

    internal const val STYLE =
        "table{width:100%;table-layout:fixed}td,th{box-sizing:border-box;padding:3pt 0;text-align:start;font-weight:normal}" +
            "body{font-family:sans-serif}h2{font-size:13pt;margin:14pt 0 4pt;padding-top:10pt;border-top:.5pt solid #999;break-after:avoid}" +
            ".receipt+.receipt{break-before:page}.receipt>:first-child{border-top:0;padding-top:0;margin-top:0}" +
            // Of 174 parts of the width: 80 for the name of a value and 8 between; 24, 8 between and 54 for an item's quantity and price.
            ".f th{width:50.6%;padding-inline-end:4.6%;color:#444}.u th{color:#444}.u .n{width:18.4%;padding-inline-end:4.6%}.u .p{width:31%}.u td,.u th{padding-inline-end:6pt}" +
            "tr{break-inside:avoid}.total th,.total td{font-weight:bold;color:#000}"

    suspend fun write(context: Context, receipts: List<Receipt>, out: File) =
        HtmlPdf.write(context, html(receipts), out, HtmlPdf.paper(Locale.UK), STYLE)

    internal fun html(receipts: List<Receipt>): String = receipts.joinToString("") { r ->
        "<div class=\"receipt\">" + Section.entries.joinToString("") { s ->
            val rows = if (s == Section.UNITS) units(r) else values(r, s.fields)
            if (rows.isEmpty()) "" else s.title?.let { "<h2>$it</h2>" }.orEmpty() + "<table class=\"${if (s == Section.UNITS) "u" else "f"}\">$rows</table>"
        } + "</div>"
    }

    private fun values(r: Receipt, fields: List<Field>) = fields.filter { r[it].isNotEmpty() }.joinToString("") { f ->
        "<tr${if (f == Field.TOTAL) " class=\"total\"" else ""}><th>${f.title}</th>${cell(r[f])}</tr>"
    }

    /** The items, with the subtotal below their prices. */
    private fun units(r: Receipt): String {
        val items = r.items.joinToString("") { "<tr>${cell(it.name)}${cell(it.quantity)}${cell(it.price)}</tr>" }
        val subtotal = r[Field.SUBTOTAL]
        return (if (items.isEmpty()) "" else "<tr><th>Unit name</th><th class=\"n\">N°</th><th class=\"p\">Unit price</th></tr>$items") +
            if (subtotal.isEmpty()) "" else "<tr><th>${Field.SUBTOTAL.title}</th><td class=\"n\"></td><td class=\"p\">${written(subtotal)}</td></tr>"
    }

    private fun cell(text: String) = "<td>${written(text)}</td>"

    /** Hebrew and Arabic are written from the right, whatever the names of the values are in. */
    private fun written(text: String) = "<bdi>${DocxHtml.esc(text)}</bdi>"
}
