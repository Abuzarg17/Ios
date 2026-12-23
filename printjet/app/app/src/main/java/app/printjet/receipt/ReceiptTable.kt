package app.printjet.receipt

import app.printjet.word.DocxHtml
import java.io.File
import java.io.FileOutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Receipts as an Excel file, for somebody's books: a line for each item, with the receipt's date
 * and shop on every one. What counts once for a receipt (discount, tax, tip, total) stands on its
 * first line only, so the columns can be added up.
 */
object ReceiptTable {

    private val COLUMNS = listOf(
        "Date" to 12, "Shop" to 28, "Item" to 36, "Quantity" to 10, "Unit price" to 12, "Amount" to 12, "Discount" to 12, "Tax" to 12, "Tip" to 12,
        "Total" to 12, "Currency" to 10, "Category" to 16, "Payment method" to 16
    )

    /** A line's cells: a LocalDate, a BigDecimal, text, or null for an empty one. */
    internal fun lines(receipts: List<Receipt>): List<List<Any?>> = receipts.flatMap { r ->
        fun text(f: Field) = r[f].ifEmpty { null }
        fun amount(f: Field): Any? = r.numbers[f] ?: text(f)
        val mark = r.mark
        val date = runCatching { LocalDate.parse(r[Field.DATE]) }.getOrNull() ?: text(Field.DATE)
        r.items.ifEmpty { listOf(null) }.mapIndexed { i, item ->
            fun once(value: Any?) = value.takeIf { i == 0 }
            listOf(
                date, text(Field.MERCHANT), item?.name?.ifEmpty { null },
                item?.quantity?.ifEmpty { null }?.let { q -> plain(q) ?: q }, item?.price?.ifEmpty { null }?.let { item.each ?: Amounts.parse(it, mark = mark) ?: it }, item?.sum,
                once(amount(Field.DISCOUNT)), once(amount(Field.TAX)), once(amount(Field.TIP)), once(amount(Field.TOTAL)),
                r.currency.ifEmpty { null }, text(Field.CATEGORY), text(Field.METHOD)
            )
        }
    }

    /** A quantity with a unit stays text: "0,5 kg" isn't half of something. */
    private fun plain(quantity: String): BigDecimal? = if (quantity.any { it.isLetter() }) null else Amounts.parse(quantity, quantity = true)

    /** Blocking. */
    fun write(receipts: List<Receipt>, out: File) = ZipOutputStream(FileOutputStream(out).buffered()).use { zip ->
        fun part(name: String, xml: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n$xml".toByteArray())
            zip.closeEntry()
        }
        val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val packed = "http://schemas.openxmlformats.org/package/2006"
        val type = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        part(
            "[Content_Types].xml", "<Types xmlns=\"$packed/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"$type.sheet.main+xml\"/>" +
                "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"$type.worksheet+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"$type.styles+xml\"/></Types>"
        )
        part("_rels/.rels", "<Relationships xmlns=\"$packed/relationships\"><Relationship Id=\"rId1\" Type=\"$office/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
        part("xl/workbook.xml", "<workbook xmlns=\"$main\" xmlns:r=\"$office\"><sheets><sheet name=\"Receipts\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
        part(
            "xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"$packed/relationships\"><Relationship Id=\"rId1\" Type=\"$office/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
                "<Relationship Id=\"rId2\" Type=\"$office/styles\" Target=\"styles.xml\"/></Relationships>"
        )
        // Styles: 0 plain, 1 bold (the first line), 2 a date as the reader's country writes it, 3 an amount: a litre of fuel has three decimals.
        part(
            "xl/styles.xml", "<styleSheet xmlns=\"$main\"><numFmts count=\"1\"><numFmt numFmtId=\"164\" formatCode=\"#,##0.00##\"/></numFmts><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>" +
                "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
                "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
                "<cellXfs count=\"4\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/><xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/>" +
                "<xf numFmtId=\"14\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/><xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>"
        )
        val rows = listOf(COLUMNS.map { it.first }) + lines(receipts)
        part(
            "xl/worksheets/sheet1.xml", "<worksheet xmlns=\"$main\"><sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews>" +
                "<cols>" + COLUMNS.withIndex().joinToString("") { (i, c) -> "<col min=\"${i + 1}\" max=\"${i + 1}\" width=\"${c.second}\" customWidth=\"1\"/>" } + "</cols><sheetData>" +
                rows.withIndex().joinToString("") { (y, row) -> "<row r=\"${y + 1}\">" + row.withIndex().joinToString("") { (x, v) -> cell("${'A' + x}${y + 1}", x, v, y == 0) } + "</row>" } +
                "</sheetData></worksheet>"
        )
    }

    private fun cell(at: String, column: Int, value: Any?, head: Boolean): String = when (value) {
        null -> ""
        is BigDecimal -> "<c r=\"$at\" s=\"${if (COLUMNS[column].first == "Quantity") 0 else 3}\"><v>${value.toPlainString()}</v></c>"
        is LocalDate -> "<c r=\"$at\" s=\"2\"><v>${ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), value)}</v></c>"
        // XML has no way to write other control characters.
        else -> "<c r=\"$at\" s=\"${if (head) 1 else 0}\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${DocxHtml.esc(value.toString().filter { it >= ' ' || it == '\n' })}</t></is></c>"
    }
}
