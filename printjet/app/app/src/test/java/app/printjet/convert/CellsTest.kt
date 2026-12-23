package app.printjet.convert

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Numbers in a sheet are numbers and look as they did; everything else stays as it is written. */
class CellsTest {

    private val point = Numbers(comma = false)
    private val comma = Numbers(comma = true)

    private fun check(n: Numbers, text: String, value: Double, format: String) = n.cell(text).let { assertEquals(text, value to format, it.number to it.format) }

    @Test
    fun numbers() {
        check(point, "12", 12.0, "0")
        check(point, "49.50", 49.5, "0.00")
        check(point, "1,250.00", 1250.0, "#,##0.00")
        check(point, "1,23,456.7", 123456.7, "#,##0.0")
        check(point, "-3", -3.0, "0")
        check(point, "\u22123.5", -3.5, "0.0")
        check(point, "€12.50", 12.5, "\"€\"0.00")
        check(point, "-£1,000", -1000.0, "\"£\"#,##0")
        check(point, "(12.50)", -12.5, "0.00;(0.00)")
        check(point, "19%", 0.19, "0%")
        check(comma, "1.250,00", 1250.0, "#,##0.00")
        check(comma, "12,5 %", 0.125, "0.0\\ %")
        check(comma, "1 234,50 €", 1234.5, "#,##0.00\\ \"€\"")
        check(comma, "1.234", 1234.0, "#,##0")
        check(point, "1.234", 1.234, "0.000")
    }

    @Test
    fun whatOnlyLooksLikeOneStaysText() {
        for (t in listOf("007", "0123", "", "-", "12.05.2026", "1.2.3", "12-14", "4915112345678", "020 123", "555 123", "12a", "(5", "€", "1,2,3", "3 x 4", "$5€", "12345678901234567,5"))
            assertNull(t, point.cell(t).number)
        assertNull("a point can't be the decimal sign here", comma.cell("12.50").number)
        assertEquals("007", point.cell("007").text)
    }

    @Test
    fun theDocumentTellsWhichSignIsWhich() {
        fun of(vararg t: String, locale: Locale = Locale.UK) = Numbers.of(t.asSequence(), locale).cell("1.234").number
        assertEquals(1234.0, of("Price", "12,50", "1.234"))
        assertEquals(1234.0, of("1.234,56"))
        assertEquals(1.234, of("1,234.56", locale = Locale.GERMANY))
        assertEquals("nothing to go by: as in this country", 1234.0, of("1.234", locale = Locale.GERMANY))
        assertEquals(1.234, of("1.234"))
    }

    @Test
    fun columnsHaveExcelsNames() = assertEquals(listOf("A", "Z", "AA", "AZ", "BA", "ZZ", "AAA"), listOf(0, 25, 26, 51, 52, 701, 702).map(XlsxWriter::column))

    @Test
    fun picturesOnSlidesAreCentredAndNeverEnlarged() {
        // A4: too high for the slide. 7.5 inches high, 5.3 wide.
        assertEquals(listOf(3670973L, 0L, 4850053L, 6858000L), PptxWriter.place(595.5f, 842.04f).toList())
        assertEquals("a small one keeps its size", listOf((12_192_000L - 1_270_000) / 2, (6_858_000L - 635_000) / 2, 1_270_000L, 635_000L), PptxWriter.place(100f, 50f).toList())
    }

    @Test
    fun pagesOfAPdfBecomeAsLargeAsTheSlide() {
        assertEquals("a small one of 16:9", listOf(0L, 0L, 12_192_000L, 6_858_000L), PptxWriter.place(360f, 202.5f, fills = true).toList())
        assertEquals("one of 4:3 leaves room at its sides", listOf(1_524_000L, 0L, 9_144_000L, 6_858_000L), PptxWriter.place(360f, 270f, fills = true).toList())
        assertEquals("a large one is made smaller all the same", listOf(3670973L, 0L, 4850053L, 6858000L), PptxWriter.place(595.5f, 842.04f, fills = true).toList())
    }
}
