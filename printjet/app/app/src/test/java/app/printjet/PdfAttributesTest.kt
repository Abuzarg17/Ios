package app.printjet

import android.print.PrintAttributes
import app.printjet.word.PageSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Word files hung on "Converting to PDF": WebView made the margins so big that no page was left. */
@RunWith(RobolectricTestRunner::class)
class PdfAttributesTest {
    /** The page area WebView is left with, in inches: AwPdfExporter::CreatePdfSettings and PageSetup's sums. */
    private class Area(a: PrintAttributes) {
        private val dpi = a.resolution!!.horizontalDpi
        private fun dots(mils: Int) = (mils.toFloat() / 1000 * dpi).toInt()
        private fun margin(mils: Int): Int {
            val microns = (dots(mils).toLong() * 25400 / 72).toInt()
            return (microns.toLong() * dpi / 25400).toInt()
        }
        private val m = a.minMargins!!
        val left = margin(m.leftMils) / dpi.toDouble()
        val top = margin(m.topMils) / dpi.toDouble()
        val width = maxOf(0, dots(a.mediaSize!!.widthMils) - margin(m.leftMils) - margin(m.rightMils)) / dpi.toDouble()
        val height = maxOf(0, dots(a.mediaSize!!.heightMils) - margin(m.topMils) - margin(m.bottomMils)) / dpi.toDouble()
    }

    @Test fun theOldRequestLeftNoRoomOnThePage() {
        val old = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize("printjet-word", "Document", 8268, 11693))
            .setResolution(PrintAttributes.Resolution("pdf", "PDF", 600, 600))
            .setMinMargins(PrintAttributes.Margins(500, 1000, 500, 1000)).build()
        assertEquals(0.0, Area(old).height, 0.0)
    }

    @Test fun wordPagesKeepTheWholeSheet() {
        val landscape = PageSetup(841.9, 595.3, 72.0, 72.0, 72.0, 72.0)
        for (p in listOf(PageSetup.A4, PageSetup.LETTER, landscape, PageSetup(297.6, 419.5, 90.0, 90.0, 90.0, 90.0))) {
            val a = Area(PdfAttributes.word(p))
            assertEquals(p.widthPt / 72, a.width, 0.01)
            assertEquals(p.heightPt / 72, a.height, 0.01)
        }
    }

    @Test fun webPagesGetHalfInchMargins() {
        for (m in listOf(PrintAttributes.MediaSize.ISO_A4, PrintAttributes.MediaSize.NA_LETTER, PrintAttributes.MediaSize.NA_LEGAL, PrintAttributes.MediaSize.ISO_A5)) {
            val a = Area(PdfAttributes.web(m))
            assertEquals(0.5, a.left, 0.02)
            assertEquals(0.5, a.top, 0.02)
            assertEquals(m.widthMils / 1000.0 - 1, a.width, 0.05)
            assertTrue(a.height > a.width)
        }
    }
}
