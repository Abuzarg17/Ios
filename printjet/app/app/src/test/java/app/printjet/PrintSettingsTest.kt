package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrintSettingsTest {
    @Test
    fun pdfIsPreferredThenRasterThenJpeg() {
        assertEquals(OutputFormat.PDF, OutputFormat.choose(emptyList()))
        assertEquals(OutputFormat.PDF, OutputFormat.choose(listOf("image/urf", "application/pdf")))
        assertEquals(OutputFormat.PWG, OutputFormat.choose(listOf("image/jpeg", "image/urf", "image/pwg-raster")))
        assertEquals(OutputFormat.URF, OutputFormat.choose(listOf("image/jpeg", "Image/URF")))
        assertEquals(OutputFormat.JPEG, OutputFormat.choose(listOf("image/jpeg", "application/octet-stream")))
        assertNull(OutputFormat.choose(listOf("application/vnd.hp-pcl")))
    }

    @Test
    fun settingsSurviveARoundTrip() {
        val s = PrintSettings(
            copies = 3, color = false, paper = Paper.PHOTO_4X6, sides = TwoSided.MANUAL, fit = Fit.FILL,
            collate = false, layout = Layout.UP4, borderLines = true, flip = FlipEdge.SHORT, reverseBacks = false,
            rotateBacks = true, docFit = Fit.ACTUAL, scalePercent = 80, orientation = Orientation.LANDSCAPE,
            margins = Margins.NONE, position = Position.TOP, paperType = PaperType.PHOTO, quality = Quality.BEST
        )
        assertEquals(s, PrintSettings.fromJson(s.toJson(), PrintSettings()))
        assertEquals(PrintSettings(paper = Paper.LETTER), PrintSettings.fromJson("not json", PrintSettings(paper = Paper.LETTER)))
    }

    @Test
    fun duplexIsOnlySentToDuplexPrinters() {
        val faces = List(2) { Face(placements = listOf(Placement(it, Box(0.0, 0.0, 1.0, 1.0)))) }
        fun sides(s: PrintSettings, duplex: Boolean) = JobAttributes.options(s, Imposition.plan(faces, s, duplex), null, duplex).sides
        assertNull("no duplex unit: by hand, nothing asked of the printer", sides(PrintSettings(sides = TwoSided.PRINTER), false))
        assertEquals(Sides.LONG_EDGE, sides(PrintSettings(sides = TwoSided.PRINTER), true))
        assertEquals(Sides.SHORT_EDGE, sides(PrintSettings(sides = TwoSided.PRINTER, flip = FlipEdge.SHORT), true))
        assertEquals(Sides.ONE_SIDED, sides(PrintSettings(), true))
        assertEquals("iso_a4_210x297mm", JobAttributes.options(PrintSettings(), Imposition.plan(faces, PrintSettings(), true), null, true).media)
    }

    @Test
    fun settingsFrom080AreReadTheSameWay() {
        // 0.8.0 stored twoSided (the printer's duplex) and Fill meant edge to edge.
        val old = PrintSettings.fromJson("""{"copies":2,"color":true,"paper":"LETTER","twoSided":true,"fit":"FILL"}""", PrintSettings())
        assertEquals(TwoSided.PRINTER, old.sides)
        assertEquals(Fit.FILL, old.fit)
        assertEquals(Margins.NONE, old.margins)
        assertEquals(Paper.LETTER, old.paper)
        assertEquals(Layout.SINGLE, old.layout)
        val plain = PrintSettings.fromJson("""{"copies":1,"paper":"A4","twoSided":false,"fit":"FIT"}""", PrintSettings())
        assertEquals(TwoSided.ONE, plain.sides)
        assertEquals(Margins.NARROW, plain.margins)
    }

    @Test
    fun letterCountriesGetLetter() {
        assertEquals(Paper.LETTER, Paper.defaultFor("US"))
        assertEquals(Paper.A4, Paper.defaultFor("IN"))
        assertEquals(Paper.A4, Paper.defaultFor("GB"))
    }

    @Test
    fun printerReasonsBecomeWords() {
        assertEquals("Out of paper · Toner low", PrinterWords.describe("media-empty-error, toner-low-warning"))
        assertEquals(true, PrinterWords.needsAttention("media-jam-error"))
        assertEquals(false, PrinterWords.needsAttention("toner-low-warning"))
        assertNull(PrinterWords.describe(null))
    }
}
