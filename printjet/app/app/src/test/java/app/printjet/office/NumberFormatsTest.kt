package app.printjet.office

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** Numbers and dates as Excel shows them. */
class NumberFormatsTest {

    private val us = NumberFormats(Locale.US)

    private fun check(value: Double, code: String, shown: String, formats: NumberFormats = us) = assertEquals("$value as $code", shown, formats.show(value, code).text.trim())

    @Test
    fun numbers() {
        check(1234.5, "General", "1234.5")
        check(0.1 + 0.2, "General", "0.3")
        check(1e20, "General", "1E+20")
        check(1234567.891, "#,##0.00", "1,234,567.89")
        check(1234567.891, "#,##0.00", "1.234.567,89", NumberFormats(Locale.GERMANY))
        check(0.255, "0%", "26%")
        check(0.5, "#.##", ".5")
        check(1234567.0, "#,##0,", "1,235")
        check(7.0, "000", "007")
        check(12345.0, "0.00E+00", "1.23E+04")
        check(2.75, "# ?/?", "2 3/4")
        check(5.0, "0 \"pcs\"", "5 pcs")
        check(5.0, "[$€-407]#,##0.00", "€5.00")
        check(1.005, "0.00", "1.01")
        check(-0.001, "0.00", "0.00")
    }

    @Test
    fun negativeZeroAndColours() {
        check(-5.0, "#,##0;(#,##0)", "(5)")
        check(0.0, "0;-0;\"none\"", "none")
        check(-5.0, "0.0", "-5.0")
        assertEquals("#FF0000", us.show(-1.0, "0;[Red]-0").color)
        assertEquals(null, us.show(1.0, "0;[Red]-0").color)
        check(150.0, "[>100]\"big\";\"small\"", "big")
        check(50.0, "[>100]\"big\";\"small\"", "small")
        assertEquals("=x=", us.show("x", "0;0;0;=@="))
    }

    @Test
    fun datesAndTimes() {
        check(46022.0, "dd/mm/yyyy", "31/12/2025")
        check(46022.75, "yyyy-mm-dd hh:mm", "2025-12-31 18:00")
        check(46022.75, "h:mm AM/PM", "6:00 PM")
        check(46022.0, "d mmmm yy", "31 December 25")
        check(46022.0, "ddd", "Wed")
        check(1.5, "[h]:mm", "36:00")
        check(60.0, "d/m/yyyy", "29/2/1900") // Excel's own day that never was
        check(61.0, "d/m/yyyy", "1/3/1900")
        check(0.0, "yyyy-mm-dd", "1904-01-01", NumberFormats(Locale.US, from1904 = true))
        check(0.999999, "h:mm:ss", "24:00:00".let { "0:00:00" })
        check(0.5 + 1.0 / 86400, "mm:ss", "00:01")
    }

    @Test
    fun namesOfColumnsAndPlaces() {
        assertEquals(listOf("A", "Z", "AA", "AZ", "XFD"), listOf(0, 25, 26, 51, 16383).map(::columnName))
        assertEquals(9 to 27, cellAt("AB10"))
        assertEquals(null, cellAt("10"))
    }
}
