package app.printjet.receipt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfTools
import app.printjet.word.HtmlPdf
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The PDF and the Excel file of receipts' data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReceiptFilesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun read(answer: String) = (ReceiptReader.answer(JSONObject(answer)) as Answer.Read).receipt
    private val english = read(Answers.ENGLISH)
    private val german = read(Answers.GERMAN)

    /** To look at, or to open with other programs. */
    private fun show(file: File) = System.getenv("PRINTJET_SHOTS")?.let { file.copyTo(File(it, file.name), overwrite = true) }

    @Test
    fun thePdfHasAPageForEachReceiptWithoutWhatIsMissing() {
        val out = File(app.cacheDir, "data.pdf")
        runBlocking(Dispatchers.Main.immediate) { ReceiptPdf.write(app, listOf(english, german), out) }
        PdfTools.init(app)
        PDDocument.load(out).use { doc ->
            assertEquals("A4", listOf(595, 842), doc.getPage(0).mediaBox.let { listOf(it.width.toInt(), Math.round(it.height)) })
            val lines = PDFTextStripper().getText(doc).lines().map { it.replace(Regex("\\s+"), " ").trim() }
            assertTrue("$lines", lines.containsAll(listOf("Total 26.49 USD", "Unit name N° Unit price", "Oat milk 2 3.25 USD", "Bäckerei Musterkorn".let { "Name $it" })))
            assertFalse("missing: left out", lines.any { it.startsWith("Email") || it.startsWith("Tip") || "—" in it })
        }
        val html = ReceiptPdf.html(listOf(english, german))
        assertEquals("a new page for each", 2, Regex("<div class=\"receipt\">").findAll(html).count())
        val order = listOf("Category", "Name", "Address", "Unit name", "Subtotal", "Tax", "Total", "Payment method", "Change due", "Payment date", "Payment time")
        assertEquals("as on the screen", order, order.sortedBy { html.indexOf("<th>$it") })
        val subtotal = "<tr><th>Subtotal</th><td class=\"n\"></td><td class=\"p\"><bdi>24.47 USD</bdi></td></tr></table>"
        assertTrue("under the unit prices", "3.25 USD</bdi></td></tr>" in html && subtotal in html.substringAfter("Unit price"))
        assertEquals("also without units", "<div class=\"receipt\"><h2>Units</h2><table class=\"u\">$subtotal</div>", ReceiptPdf.html(listOf(Receipt(mapOf(Field.SUBTOTAL to "24.47 USD")))))
        val little = ReceiptPdf.html(listOf(Receipt(mapOf(Field.TOTAL to "5 <b> & 6"))))
        assertEquals("<div class=\"receipt\"><h2>Summary</h2><table class=\"f\"><tr class=\"total\"><th>Total</th><td><bdi>5 &lt;b&gt; &amp; 6</bdi></td></tr></table></div>", little)
        val page = File(app.cacheDir, "receipt-data.html")
        page.writeText(HtmlPdf.document(html, HtmlPdf.paper(Locale.UK), ReceiptPdf.STYLE))
        show(page)
    }

    @Test
    fun theExcelTableHasALineForEachItemAndCountsEachReceiptOnce() {
        val without = read(Answers.page("merchant" to "Kiosk", "date" to "last Tuesday", "total" to ("3 <&" to null)))
        val lines = ReceiptTable.lines(listOf(english, german, without))
        assertEquals(4 + 3 + 1, lines.size)
        assertEquals(listOf(LocalDate.of(2026, 3, 14), "CORNER PANTRY", "Oat milk", BigDecimal("2"), BigDecimal("3.25"), BigDecimal("6.5"), null, null, null, null, "USD", "Groceries", "Card"), lines[1])
        assertEquals("on its first line only", listOf(BigDecimal("26.49"), null, null, null), lines.take(4).map { it[9] })
        assertEquals("with its unit it stays text", "1.25 lb", lines[3][3])
        assertEquals("what isn't a number or a date stays as it is", listOf("last Tuesday", "Kiosk", null, "3 <&"), listOf(0, 1, 2, 9).map { lines[7][it] })
        val out = File(app.cacheDir, "receipts.xlsx")
        ReceiptTable.write(listOf(english, german, without), out)
        ZipFile(out).use { zip ->
            val sheet = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
            assertTrue("a date is a number of days", "<c r=\"A2\" s=\"2\"><v>46095</v></c>" in sheet)
            assertTrue("3 &lt;&amp;" in sheet)
        }
        show(out)
    }

    /** What is printed: thousands aren't made of a litre's price, nor whole coins of parts of one. */
    @Test
    fun theUnitPriceInTheTableIsThePrintedOne() {
        fun prices(r: Receipt) = ReceiptTable.lines(listOf(r)).map { (it[4] as BigDecimal).toPlainString() }
        val r = read(Answers.page("currency" to "EUR", "items" to Answers.items(
            listOf("Super E10", "35,20 l", "1,759", 61.92, 1.759), listOf("Sweet", "", ".59", 0.59), listOf("Bottle back", "", "-.50", -0.5), listOf("Rice", "", "3.500", 3.5, 3.5))))
        assertEquals(listOf("1.759", "0.59", "-0.5", "3.5"), prices(r))
        assertEquals("kept and opened again", listOf("1.759", "0.59", "-0.5", "3.5"), prices(Receipt.of(JSONObject(r.toJson().toString()))))
        val old = Receipt(mapOf(Field.TOTAL to "61,92 EUR"), items = listOf(Item("Super E10", "35,20 l", "1,759 EUR")), currency = "EUR")
        assertEquals("read before the number was asked for", listOf("1.759"), prices(old))
        val out = File(app.cacheDir, "fuel.xlsx")
        ReceiptTable.write(listOf(r), out)
        show(out)
        ZipFile(out).use { zip -> assertTrue("shown with its three decimals", "formatCode=\"#,##0.00##\"" in zip.getInputStream(zip.getEntry("xl/styles.xml")).bufferedReader().readText()) }
    }
}
