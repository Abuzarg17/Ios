package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ink and toner levels from Get-Printer-Attributes answers shaped like the ones HP printers send
 * (attribute order, value tags, additional values with an empty name, out-of-band levels).
 */
class InkLevelsTest {

    /** Builds an IPP response the way a printer writes it on the wire. */
    private class Response {
        private val bytes = ByteArrayOutputStream()
        private val w = DataOutputStream(bytes)

        init {
            w.writeShort(0x0200) // IPP 2.0
            w.writeShort(0x0000) // successful-ok
            w.writeInt(1)
            w.writeByte(0x01) // operation-attributes-tag
            text(0x47, "attributes-charset", "utf-8")
            text(0x48, "attributes-natural-language", "en-us")
            w.writeByte(0x04) // printer-attributes-tag
        }

        fun text(tag: Int, name: String, vararg values: String) = apply {
            values.forEachIndexed { i, v -> value(tag, if (i == 0) name else "", v.toByteArray(Charsets.UTF_8)) }
        }

        fun ints(tag: Int, name: String, vararg values: Int) = apply {
            values.forEachIndexed { i, v ->
                val b = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(v) }.toByteArray()
                value(tag, if (i == 0) name else "", b)
            }
        }

        private fun value(tag: Int, name: String, v: ByteArray) {
            w.writeByte(tag)
            w.writeShort(name.length)
            w.write(name.toByteArray(Charsets.US_ASCII))
            w.writeShort(v.size)
            w.write(v)
        }

        fun bytes(): ByteArray {
            w.writeByte(0x03)
            return bytes.toByteArray()
        }
    }

    private fun common(r: Response) = r
        .text(0x44, "document-format-supported", "application/pdf", "image/jpeg", "image/urf", "image/pwg-raster")
        .text(0x42, "printer-name", "HP_OfficeJet")
        .ints(0x23, "printer-state", 3)

    private fun facts(body: ByteArray) = IppQuery.facts("http://192.168.1.20:631/ipp/print", "ipp://192.168.1.20:631/ipp/print", body)!!

    /** HP OfficeJet Pro 9010 series: four ink cartridges, yellow nearly out. */
    private val officeJet = common(Response())
        .text(0x41, "printer-make-and-model", "HP OfficeJet Pro 9010 series")
        .text(0x44, "printer-state-reasons", "marker-supply-low-warning")
        .text(0x42, "marker-names", "Cyan Cartridge HP 962", "Magenta Cartridge HP 962", "Yellow Cartridge HP 962", "Black Cartridge HP 962")
        .text(0x42, "marker-colors", "#00FFFF", "#FF00FF", "#FFFF00", "#000000")
        .text(0x44, "marker-types", "ink-cartridge", "ink-cartridge", "ink-cartridge", "ink-cartridge")
        .ints(0x21, "marker-levels", 60, 40, 7, 80)
        .ints(0x21, "marker-low-levels", 10, 10, 10, 10)
        .ints(0x21, "marker-high-levels", 100, 100, 100, 100)
        .bytes()

    /** HP DeskJet 2700: a tri-colour cartridge listed with three colours in one value. */
    private val deskJet = common(Response())
        .text(0x41, "printer-make-and-model", "HP DeskJet 2700 series")
        .text(0x44, "printer-state-reasons", "none")
        .text(0x42, "marker-names", "black ink", "tri-color ink")
        .text(0x42, "marker-colors", "#000000", "#00FFFF#FF00FF#FFFF00")
        .text(0x44, "marker-types", "ink-cartridge", "ink-cartridge")
        .ints(0x21, "marker-levels", 50, 30)
        .bytes()

    /** HP LaserJet Pro M404: one toner, a door open, and levels it can't measure for the drum. */
    private val laserJet = common(Response())
        .text(0x41, "printer-make-and-model", "HP LaserJet Pro M404-M405")
        .text(0x44, "printer-state-reasons", "cover-open-error", "toner-low-report")
        .text(0x42, "marker-names", "black cartridge", "imaging drum")
        .text(0x42, "marker-colors", "#000000", "none")
        .text(0x44, "marker-types", "toner-cartridge", "opc")
        .ints(0x21, "marker-levels", 12, -3)
        .ints(0x21, "marker-low-levels", 15, 5)
        .bytes()

    /** HP Smart Tank: refillable tanks without a level sensor send -3 ("some left"). */
    private val smartTank = common(Response())
        .text(0x42, "marker-names", "black ink", "cyan ink", "magenta ink", "yellow ink")
        .text(0x42, "marker-colors", "#000000", "#00FFFF", "#FF00FF", "#FFFF00")
        .text(0x44, "marker-types", "ink", "ink", "ink", "ink")
        .ints(0x21, "marker-levels", -3, -3, -3, -3)
        .bytes()

    @Test
    fun theRequestAsksForTheMarkerAttributes() {
        val asked = IppQuery.parse(IppQuery.request("ipp://p/ipp/print"))["requested-attributes"].orEmpty()
        for (a in listOf("marker-names", "marker-levels", "marker-colors", "marker-types", "printer-state-reasons")) {
            assertTrue("asks for $a", a in asked)
        }
    }

    @Test
    fun fourInkCartridgesAreReadInOrder() {
        val f = facts(officeJet)
        assertEquals(listOf("Cyan", "Magenta", "Yellow", "Black"), f.markers.map { it.shortLabel })
        assertEquals(listOf(60, 40, 7, 80), f.markers.map { it.level })
        assertEquals(listOf(0xFF00FFFF.toInt()), f.markers[0].argb)
        assertEquals("Cyan ink", f.markers[0].label)
        assertEquals(listOf(false, false, true, false), f.markers.map { it.isLow })
        assertEquals("Yellow ink low · 7% left", Markers.warning(f.markers))
        // The reason only repeats the warning, so the card names the colour instead of "Ink low".
        assertEquals("Yellow ink low · 7% left", PrinterAlerts.detail(f))
        // The formats and state are still read alongside.
        assertEquals("Idle", f.state)
        assertTrue("application/pdf" in f.formats)
    }

    @Test
    fun aTriColourCartridgeKeepsItsThreeColours() {
        val f = facts(deskJet)
        assertEquals(2, f.markers.size)
        assertEquals("Black ink", f.markers[0].label)
        assertEquals("Tri-colour ink", f.markers[1].label)
        assertEquals(3, f.markers[1].argb.size)
        assertNull(Markers.warning(f.markers))
        assertNull(f.reasons)
        assertNull(PrinterAlerts.detail(f))
    }

    @Test
    fun tonerUnderThePrintersOwnLowMarkIsLowAndTheDrumIsNotInk() {
        val f = facts(laserJet)
        val toner = f.markers[0]
        assertEquals("Black toner", toner.label)
        assertTrue("12% is under the printer's 15% mark", toner.isLow)
        val drum = f.markers[1]
        assertEquals("Drum", drum.label)
        assertFalse(drum.isColorant)
        assertNull(drum.level)
        assertTrue(drum.someLeft)
        assertEquals(listOf(0xFF8A8F9B.toInt()), drum.argb) // "none" draws grey
        // cover-open is an error; toner-low-report is information only.
        assertEquals("A cover is open · Black toner low · 12% left", PrinterAlerts.detail(f))
        assertTrue(PrinterWords.needsAttention(f.reasons))
    }

    @Test
    fun tanksWithoutASensorAreNotLowOrEmpty() {
        val f = facts(smartTank)
        assertEquals(4, f.markers.size)
        assertTrue(f.markers.all { it.level == null && it.someLeft })
        assertTrue(Markers.hasLevels(f.markers))
        assertNull(Markers.warning(f.markers))
    }

    private fun tank(vararg levels: Int, model: String? = "HP Smart Tank 580-590 series", type: String = "ink") = common(Response())
        .apply { model?.let { text(0x41, "printer-make-and-model", it) } }
        .text(0x42, "marker-names", "cyan ink", "magenta ink", "yellow ink", "black ink")
        .text(0x42, "marker-colors", "#00FFFF", "#FF00FF", "#FFFF00", "#000000")
        .text(0x44, "marker-types", type, type, type, type)
        .ints(0x21, "marker-levels", *levels)
        .bytes()

    /** The owner's HP Smart Tank 580 says 100% for every tank, however much ink is in them. */
    @Test
    fun aTankPrintersAlwaysFullIsNotShownAsALevel() {
        val f = facts(tank(100, 100, 100, 100))
        assertEquals(listOf(null, null, null, null), f.markers.map { it.level })
        assertTrue("nothing drawn as full on Home or the widgets", Markers.glance(f.markers).isEmpty())
        assertNull(PrinterAlerts.detail(f))
        assertEquals(InkTanks.NOTE, InkTanks.note(f.markers, listOf(f.model)))
    }

    @Test
    fun levelsThatMoveAndCartridgesAreKept() {
        // A tank printer that does estimate its ink: all its levels stay, the full ones too.
        val measured = facts(tank(100, 72, 100, 8))
        assertEquals(listOf(100, 72, 100, 8), measured.markers.map { it.level })
        assertNull(InkTanks.note(measured.markers, listOf(measured.model)))
        // New cartridges really are full.
        val cartridges = facts(tank(100, 100, 100, 100, model = "HP OfficeJet Pro 9010 series"))
        assertEquals(listOf(100, 100, 100, 100), cartridges.markers.map { it.level })
        assertNull(InkTanks.note(cartridges.markers, listOf(cartridges.model)))
        val toner = facts(tank(100, 100, 100, 100, type = "toner-cartridge"))
        assertEquals(listOf(100, 100, 100, 100), toner.markers.map { it.level })
        // No model in the answer: the Bonjour name decides (IppPrinter.lookup).
        val unnamed = facts(tank(100, 100, 100, 100, model = null)).markers
        assertEquals(100, unnamed[0].level)
        assertNull(InkTanks.withoutFalseFull(unnamed, listOf("HP Smart Tank 580-590 series [57D5B5]"))[0].level)
    }

    @Test
    fun inkTankFamiliesAreRecognisedAndOthersAreNot() {
        for (n in listOf("HP Smart Tank 580-590 series", "HP_Smart_Tank_580", "HP Ink Tank Wireless 410 series", "HP DeskJet GT 5820 series",
            "EPSON ET-2850 Series", "EPSON L3250 Series", "Canon G3010 series", "Canon GX6000 series", "Brother DCP-T720DW")) {
            assertTrue(n, InkTanks.isTankPrinter(listOf(null, n)))
        }
        for (n in listOf("HP OfficeJet Pro 9010 series", "HP DeskJet 2700 series", "HP LaserJet Tank MFP 2604sdw", "EPSON XP-4200 Series",
            "Canon TS8350 series", "Canon MG3600 series", "Brother MFC-J4335DW")) {
            assertFalse(n, InkTanks.isTankPrinter(listOf(n)))
        }
    }

    @Test
    fun anEmptyCartridgeIsOutOfInk() {
        val body = common(Response())
            .text(0x44, "printer-state-reasons", "marker-supply-empty-error")
            .text(0x42, "marker-names", "black ink", "tri-color ink")
            .text(0x42, "marker-colors", "#000000", "#00FFFF#FF00FF#FFFF00")
            .text(0x44, "marker-types", "ink-cartridge", "ink-cartridge")
            .ints(0x21, "marker-levels", 0, 45)
            .bytes()
        val f = facts(body)
        assertTrue(f.markers[0].isEmpty)
        assertEquals("Out of Black ink", PrinterAlerts.detail(f))
        assertTrue(PrinterWords.needsAttention(f.reasons))
    }

    @Test
    fun severalLowColoursAreListedTogether() {
        val m = listOf(
            Marker("cyan ink", 8, listOf("#00FFFF"), "ink-cartridge"),
            Marker("magenta ink", 50, listOf("#FF00FF"), "ink-cartridge"),
            Marker("yellow ink", 5, listOf("#FFFF00"), "ink-cartridge")
        )
        assertEquals("Ink low: Cyan 8%, Yellow 5%", Markers.warning(m))
    }

    @Test
    fun aPrinterWithoutMarkersHasNoLevels() {
        val f = facts(common(Response()).text(0x44, "printer-state-reasons", "media-empty-error").bytes())
        assertTrue(f.markers.isEmpty())
        assertFalse(Markers.hasLevels(f.markers))
        assertEquals("Out of paper", PrinterAlerts.detail(f))
    }

    @Test
    fun levelsWithoutNamesStillCountAndOddValuesAreClamped() {
        val attrs = mapOf("marker-levels" to listOf("120", "-1"), "marker-colors" to listOf("#zzzzzz"))
        val m = Markers.from(attrs)
        assertEquals(2, m.size)
        assertEquals(100, m[0].level)
        assertNull(m[1].level)
        assertFalse(m[1].someLeft)
        assertTrue(m[0].colors.isEmpty())
        assertEquals("Supply", m[1].shortLabel)
    }

    @Test
    fun levelsThePrinterCantTellAreNotDrawnAsEmptyCartridges() {
        // -2 is "unknown" (Brother and some Canon models), -3 "some left" (refillable tanks).
        val m = Markers.from(
            mapOf(
                "marker-names" to listOf("black ink", "cyan ink", "maintenance box", "yellow ink"),
                "marker-types" to listOf("ink-cartridge", "ink-cartridge", "waste-ink", "ink-cartridge"),
                "marker-levels" to listOf("-2", "-3", "40", "0")
            )
        )
        assertEquals(listOf("cyan ink", "yellow ink"), Markers.glance(m).map { it.name })
        assertTrue(Markers.glance(listOf(m[0])).isEmpty())
    }

    @Test
    fun reportReasonsNeverNeedAttention() {
        // RFC 8011: "-report" is information only; the card already leaves them out of its words.
        assertFalse(PrinterWords.needsAttention("media-empty-report"))
        assertFalse(PrinterWords.needsAttention("toner-low-report, offline-report"))
        assertTrue(PrinterWords.needsAttention("media-empty-report, media-jam-error"))
        assertTrue(PrinterWords.needsAttention("media-empty"))
        assertNull(PrinterAlerts.detail(facts(common(Response()).text(0x44, "printer-state-reasons", "media-empty-report").bytes())))
    }

    @Test
    fun thePrintersOwnOutOfStaysWhenNoLevelIsZero() {
        // The printer stops on toner-empty-error even though the gauge still reads 3%.
        val laser = common(Response())
            .text(0x44, "printer-state-reasons", "toner-empty-error")
            .text(0x42, "marker-names", "black cartridge")
            .text(0x44, "marker-types", "toner-cartridge")
            .ints(0x21, "marker-levels", 3)
            .bytes()
        assertEquals("Out of toner · Black toner low · 3% left", PrinterAlerts.detail(facts(laser)))
        // At 0% the levels already say it, and say which one.
        val empty = common(Response())
            .text(0x44, "printer-state-reasons", "toner-empty-error")
            .text(0x42, "marker-names", "black cartridge")
            .text(0x44, "marker-types", "toner-cartridge")
            .ints(0x21, "marker-levels", 0)
            .bytes()
        assertEquals("Out of Black toner", PrinterAlerts.detail(facts(empty)))
    }

    @Test
    fun epsonSixInkAndMaintenanceBoxNames() {
        val names = listOf("Black(BK)", "Cyan(C)", "Light Cyan(LC)", "Magenta(M)", "Light Magenta(LM)", "Red(R)", "Imaging drum (shared)")
        assertEquals(
            listOf("Black", "Cyan", "Light cyan", "Magenta", "Light magenta", "Red", "Drum"),
            names.map { Marker(it, 50, emptyList(), if (it.contains("drum")) "opc" else "ink").shortLabel }
        )
        // Epson reports its maintenance box as a marker; it's not ink and never "low ink".
        val box = Marker("Maintenance Box", 5, emptyList(), null)
        assertFalse(box.isColorant)
        assertFalse(box.isLow)
        assertNull(Markers.warning(listOf(box)))
    }
}
