package app.printjet.markup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Texts whose parts look different, lists, and lines that run from right to left. */
class LettersTest {

    private val red = 0xFFFF0000.toInt()
    private val plain = Words("Pay by Friday")

    @Test
    fun onlyTheMarkedPartChanges() {
        val some = plain.changed(7, 13) { it.copy(bold = true, color = red) }
        assertEquals(listOf(Span(7, 13, plain.letters.copy(bold = true, color = red))), some.spans)
        assertFalse(some.bold)
        assertEquals(2, some.looks().size)
        assertEquals("before the cursor", listOf(true), some.looks(13, 13).map { it.bold })
        // The rest too: then it is one text again.
        val all = some.changed(0, 7) { it.copy(bold = true, color = red) }
        assertTrue(all.spans.isEmpty())
        assertTrue(all.bold)
        // With nothing marked, the parts keep what is their own.
        val large = some.changed { it.copy(size = 30f) }
        assertEquals(listOf(30f, 30f), large.looks().map { it.size })
        assertEquals(red, large.spans.single().letters.color)
        assertEquals(60f, large.scaled(2f).spans.single().letters.size, 0f)
    }

    @Test
    fun whatIsTypedLooksLikeWhatIsBeforeIt() {
        val some = plain.changed(7, 13) { it.copy(bold = true) }
        assertEquals(Span(11, 17, some.spans[0].letters), some.retyped("Pay now by Friday".replace("now", "all")).spans.single())
        assertEquals(Span(7, 16, some.spans[0].letters), some.retyped("Pay by Fridayyyy").spans.single())
        assertTrue(some.retyped("Pay by ").spans.isEmpty())
        assertTrue(some.retyped("").spans.isEmpty())
        assertEquals("of what it took the place of", Span(7, 9, some.spans[0].letters), some.retyped("Pay by 12").spans.single())
    }

    @Test
    fun linesGetDotsAndLoseThem() {
        val lines = Words("Milk\nBread\nTea").changed(5, 10) { it.copy(italic = true) }
        val (all, moved) = lines.listed(true)
        assertEquals("• Milk\n• Bread\n• Tea", all.text)
        assertTrue(all.isList())
        assertEquals(all.text.indexOf("Bread"), moved(5))
        assertEquals("Bread", all.text.substring(all.spans[0].from, all.spans[0].to).removePrefix(DOT))
        assertEquals(lines, all.listed(false).first)
        assertEquals("Milk\n• Bread\nTea", lines.listed(true, 6, 8).first.text)
    }

    @Test
    fun aNewLineGoesOnWithTheList() {
        assertEquals("• Milk\n• " to 9, "• Milk".nextInList("• Milk\n", 7))
        assertEquals("nothing on the line: the list ends", "• Milk\n" to 7, "• Milk\n• ".nextInList("• Milk\n• \n", 10))
        assertNull("Milk".nextInList("Milk\n", 5))
        assertNull("deleted", "• Milk\n".nextInList("• Milk", 6))
    }

    @Test
    fun hebrewAndArabicAreReadFromTheRight() {
        fun seen(text: String) = text.reversed()
        assertEquals("שלום עולם", seen("שלום עולם").asRead())
        assertEquals("חדר 12", ("12 " + seen("חדר")).asRead())
        assertEquals("Total 12", "Total 12".asRead())
        assertEquals("(שלום)", ("(" + seen("שלום") + ")").asRead())
    }

    @Test
    fun aPdfsFontIsFoundByItsName() {
        for ((name, font) in mapOf(
            "ABCDEF+HelveticaNeue-Roman" to Font.SANS, "Frutiger-Roman" to Font.SANS, "FranklinGothic-Book" to Font.SANS, "TimesNewRomanPSMT" to Font.SERIF,
            "NimbusRomNo9L-Regu" to Font.SERIF, "CMBX10" to Font.SERIF, "CMTI10" to Font.SERIF, "BookAntiqua" to Font.SERIF, "CourierNewPSMT" to Font.MONO
        )) assertEquals(name, font, Font.like(name))
        assertEquals(Font.SERIF, Font.like("F1", serif = true))
        assertEquals(Font.SANS, Font.like("F1"))
    }

    @Test
    fun boldFontsAreKnownByTheirNames() {
        for (n in listOf("Arial-BoldMT", "Lato-Heavy", "Roboto-Black", "HelveticaNeueLTStd-Bd", "HelveticaNeueLTStd-BdCn", "Univers-BdIt", "FranklinGothic-Demi", "NimbusRomNo9L-Medi", "NimbusRomNo9L-MediItal", "CMBX12", "ABCDEF+CMBX12", "SFBX1000", "CMSSBX10")) assertTrue(n, Font.isBold(n))
        for (n in listOf("Arial", "Roboto-Medium", "Academy-Regular", "CMR10", "ABCDBD+Lato-Regular", "Bodoni-Book", "F1", "")) assertFalse(n, Font.isBold(n))
    }
}
