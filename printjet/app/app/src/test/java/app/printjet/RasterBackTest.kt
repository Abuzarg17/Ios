package app.printjet

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Raster backs on a duplex printer, drawn as the printer's pwg-raster-document-sheet-back or
 * urf-supported DMn says (the rules CUPS's raster filters use).
 */
class RasterBackTest {

    @Test
    fun theRuleIsReadFromThePrinter() {
        val attrs = mapOf("pwg-raster-document-sheet-back" to listOf("rotated"), "urf-supported" to listOf("V1.4", "CP1", "W8", "SRGB24", "DM2"))
        val caps = PrinterCaps.from(attrs)
        assertEquals(SheetBack.ROTATED, caps.sheetBack(OutputFormat.PWG))
        assertEquals(SheetBack.FLIPPED, caps.sheetBack(OutputFormat.URF))
        assertEquals("PDF backs are the printer's business", SheetBack.NORMAL, caps.sheetBack(OutputFormat.PDF))
        // Not in the IPP reply: the Bonjour TXT record's URF key.
        assertEquals(SheetBack.MANUAL_TUMBLE, PrinterCaps().sheetBack(OutputFormat.URF, "W8,SRGB24,CP1,DM4,IS1"))
        assertEquals(SheetBack.NORMAL, PrinterCaps().sheetBack(OutputFormat.PWG))
        assertEquals(SheetBack.NORMAL, SheetBack.fromUrf(listOf("DM1")))
        assertEquals(SheetBack.ROTATED, SheetBack.fromUrf(listOf("DM3")))
    }

    @Test
    fun mirroringFollowsCups() {
        // (flip left-right, flip top-bottom) for long edge, then short edge (tumble).
        assertEquals(false to false, SheetBack.NORMAL.mirror(false))
        assertEquals(false to false, SheetBack.NORMAL.mirror(true))
        assertEquals(false to true, SheetBack.FLIPPED.mirror(false))
        assertEquals(true to false, SheetBack.FLIPPED.mirror(true))
        assertEquals("rotated: long edge turns 180", true to true, SheetBack.ROTATED.mirror(false))
        assertEquals(false to false, SheetBack.ROTATED.mirror(true))
        assertEquals(false to false, SheetBack.MANUAL_TUMBLE.mirror(false))
        assertEquals("manual-tumble: short edge turns 180", true to true, SheetBack.MANUAL_TUMBLE.mirror(true))
    }

    @Test
    fun onlyTheBacksOfADuplexJobAreMirrored() {
        val duplex = RasterSheet(595, 842, "iso_a4_210x297mm", duplex = true, tumble = false)
        assertEquals(false to false, PrintRunner.mirrorFor(0, duplex, SheetBack.ROTATED))
        assertEquals(true to true, PrintRunner.mirrorFor(1, duplex, SheetBack.ROTATED))
        assertEquals(false to false, PrintRunner.mirrorFor(2, duplex, SheetBack.ROTATED))
        assertEquals(false to false, PrintRunner.mirrorFor(1, duplex.copy(duplex = false), SheetBack.ROTATED))
    }

    @Test
    fun rowsAreMirroredAsAsked() {
        // A 3x2 sheet: row 0 is red, green, blue; row 1 is white, grey, black.
        val sheet = arrayOf(
            intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()),
            intArrayOf(0xFFFFFFFF.toInt(), 0xFF808080.toInt(), 0xFF000000.toInt())
        )
        fun row(y: Int, color: Boolean, flipX: Boolean, flipY: Boolean): List<Int> {
            val into = ByteArray(if (color) 9 else 3)
            PrintRunner.rasterRow(y, 2, color, flipX, flipY, IntArray(3), into) { srcY, px -> sheet[srcY].copyInto(px) }
            return into.map { it.toInt() and 0xff }
        }
        assertEquals(listOf(255, 0, 0, 0, 255, 0, 0, 0, 255), row(0, true, false, false))
        assertEquals("left-right", listOf(0, 0, 255, 0, 255, 0, 255, 0, 0), row(0, true, true, false))
        assertEquals("top-bottom", listOf(255, 255, 255, 128, 128, 128, 0, 0, 0), row(0, true, false, true))
        assertEquals("turned 180, grey", listOf(0, 128, 255), row(0, false, true, true))
    }
}
