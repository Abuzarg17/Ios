package app.printjet.idcard

import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where cards and passports go on the page, in the numbers of the spec; and telling them from other paper. */
class IdPageTest {

    private fun dots(inches: Float) = inches * 300

    @Test
    fun aCardLiesAtItsRealSizeInTheMiddle() {
        val layout = idLayout(IdType.CARD, IdPaper.A4, listOf(true))
        assertEquals(2481f, dots(layout.width), 0.1f)
        assertEquals(3507f, dots(layout.height), 0.1f)
        val p = layout.places.single()
        assertEquals(1002f, dots(p.width), 0.1f)
        assertEquals(624f, dots(p.height), 0.1f)
        assertEquals("85 mm on a ruler", 84.8f, p.width * 25.4f, 0.05f)
        assertEquals(p.left, layout.width - p.left - p.width, 0.001f)
        assertEquals(p.top, layout.height - p.top - p.height, 0.001f)
    }

    @Test
    fun bothSidesLieAroundTheMiddleWithTheirGap() {
        val (front, back) = idLayout(IdType.CARD, IdPaper.A4, listOf(true, true)).places
        for (side in listOf(front, back)) assertEquals("62.6 mm from the edge", 739.5f, dots(side.left), 0.6f)
        assertEquals(989f, dots(front.top), 0.5f)
        assertEquals(1613f, dots(front.top + front.height), 0.5f)
        assertEquals(1893f, dots(back.top), 1f)
        assertEquals(2517f, dots(back.top + back.height), 1f)
        for (paper in listOf(IdPaper.A4, IdPaper.LETTER, IdPaper.LEGAL)) {
            val (f, b) = idLayout(IdType.CARD, paper, listOf(true, true)).places
            assertEquals("8 % of the page", paper.height * 0.08f, b.top - f.top - f.height, 0.001f)
            assertEquals(paper.height / 2, (b.top + f.top + f.height) / 2, 0.001f)
        }
    }

    @Test
    fun eachSideLiesAsItWasPhotographed() {
        val (front, back) = idLayout(IdType.CARD, IdPaper.LETTER, listOf(true, false)).places
        assertEquals(listOf(3.34f, 2.08f), listOf(front.width, front.height))
        assertEquals(listOf(2.08f, 3.34f), listOf(back.width, back.height))
        assertEquals("both in the middle", front.left + front.width / 2, back.left + back.width / 2, 0.001f)
    }

    @Test
    fun aPassportIsOpenAndUpright() {
        val layout = idLayout(IdType.PASSPORT, IdPaper.A4, listOf(false))
        val p = layout.places.single()
        assertEquals(listOf(4.9f, 6.9f), listOf(p.width, p.height))
        assertEquals((8.27f - 4.9f) / 2, p.left, 0.001f)
        assertEquals((11.69f - 6.9f) / 2, p.top, 0.001f)
        // Lying on its side it still fits an upright page.
        assertEquals(6.9f, idLayout(IdType.PASSPORT, IdPaper.A4, listOf(true)).places.single().width, 0.001f)
    }

    @Test
    fun whatDoesNotFitGetsSmallerAndNothingGetsLarger() {
        // Two sides of a card called a passport: each has half the page less the gap.
        val (a, b) = idLayout(IdType.PASSPORT, IdPaper.LETTER, listOf(false, false)).places
        assertEquals(11f * 0.92f / 2, a.height, 0.001f)
        assertEquals("its shape stays", 4.9f / 6.9f, a.width / a.height, 0.001f)
        assertEquals(0f, a.top, 0.001f)
        assertEquals(11f, b.top + b.height, 0.001f)
    }

    @Test
    fun originalIsTheCardAlone() {
        assertEquals(IdLayout(3.34f, 2.08f, listOf(Place(0f, 0f, 3.34f, 2.08f))), idLayout(IdType.CARD, IdPaper.ORIGINAL, listOf(true)))
        assertEquals(2.08f, idLayout(IdType.CARD, IdPaper.ORIGINAL, listOf(false)).width)
    }

    @Test
    fun onlyTheSizesOfTheSpecAreOffered() = assertEquals(listOf("Original", "A4", "Letter", "Legal"), IdPaper.entries.map { it.label })

    private fun text(width: Int, height: Int, vararg lines: String, fills: Float = 0.9f) = PageText(width, height, lines.map { TextLine(it, 0f, 0f, width * fills, 1f) })

    @Test
    fun passportsAndCardsAreToldByTheirLinesForMachines() {
        // The specimen of ICAO 9303, from the state of Utopia.
        val name = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<"
        val number = "L898902C36UTO7408122F1204159ZE184226B<<<<<10"
        assertEquals(IdType.PASSPORT, IdPapers.typeOf(text(1000, 1414, "PASSPORT", name, number)))
        assertEquals("spaces, and the arrows read as one letter", IdType.PASSPORT, IdPapers.typeOf(text(1000, 1414, "p<UTO ERIKSSON« ANNA<MARIA<<<<<<<<<<<<<<<<<")))
        assertEquals("the second line is enough", IdType.PASSPORT, IdPapers.typeOf(text(1000, 1414, number)))
        assertEquals(IdType.CARD, IdPapers.typeOf(text(1500, 1000, "I<UTOD231458907<<<<<<<<<<<<<<<", "7408122F1204159UTO<<<<<<<<<<<6")))
        assertEquals(IdType.CARD, IdPapers.typeOf(text(1500, 1000, "7408122F1204159UTO<<<<<<<<<<<6")))
    }

    @Test
    fun onlyAWholePageThatIsOneIsOffered() {
        val card = arrayOf("I<UTOD231458907<<<<<<<<<<<<<<<", "7408122F1204159UTO<<<<<<<<<<<6")
        val passport = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<"
        assertNull("a sheet with the copy of a card", IdPapers.typeOf(text(2480, 3508, *card, fills = 0.36f)))
        assertNull("also a sheet it fills", IdPapers.typeOf(text(2480, 3508, *card)))
        assertNull("a sheet with the copy of a passport", IdPapers.typeOf(text(2480, 3508, passport, fills = 0.53f)))
        assertNull("the page with the photo alone", IdPapers.typeOf(text(1476, 1039, passport)))
        assertNull("a short letter on Legal", IdPapers.typeOf(text(1000, 1647, "Dear Sir", "Thank you", "Yours", "Sara")))
        assertEquals("in a picture with more around it the lines are enough", IdType.CARD, IdPapers.typeIn(text(2800, 2100, *card, fills = 0.4f)))
        assertEquals(IdType.PASSPORT, IdPapers.typeIn(text(2800, 2100, passport, fills = 0.4f)))
    }

    @Test
    fun originalKeepsThePicturesShape() {
        val wide = idLayout(IdType.CARD, IdPaper.ORIGINAL, listOf(true), shape = 4 / 3f)
        assertEquals(listOf(3.34f, 3.34f * 3 / 4), listOf(wide.width, wide.height))
        val high = idLayout(IdType.PASSPORT, IdPaper.ORIGINAL, listOf(false), shape = 0.5f)
        assertEquals(listOf(3.45f, 6.9f), listOf(high.width, high.height))
        assertEquals("on a white page it is the card's", 2.08f, idLayout(IdType.CARD, IdPaper.A4, listOf(true), shape = 4 / 3f).places.single().height)
    }

    @Test
    fun aCardIsAlsoToldByItsShape() {
        assertEquals(IdType.CARD, IdPapers.typeOf(text(1586, 1000, "DRIVING LICENCE", "SPECIMEN", "01.02.1990")))
        assertEquals("upright too", IdType.CARD, IdPapers.typeOf(text(1000, 1600, "MEMBER", "SPECIMEN")))
        assertNull("nothing on it", IdPapers.typeOf(text(1586, 1000)))
        assertNull("a full page of legal paper has almost this shape", IdPapers.typeOf(text(1000, 1647, *Array(40) { "Line $it of a contract" })))
        assertNull("A4", IdPapers.typeOf(text(1000, 1414, "Dear Sir", "Yours")))
        assertNull("a letter that talks about passports", IdPapers.typeOf(text(1000, 1414, "PASSPORT OFFICE", "PLEASE BRING YOUR OLD PASSPORT WITH YOU")))
        assertTrue(IdPapers.isNear(1.6f, 1.586f, 0.04f))
    }
}
