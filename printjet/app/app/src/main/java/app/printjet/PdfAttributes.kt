package app.printjet

import android.print.PrintAttributes
import app.printjet.word.PageSetup

/**
 * What PrintJet asks of WebView when it writes a PDF (see [android.print.PdfFromAdapter]).
 *
 * WebView turns margins from thousandths of an inch into printer dots, then reads those dots as
 * points (AwPdfExporter's MilsToDeviceMicrons; older versions did the same another way). So a
 * margin comes out dpi / 72 times too big: at 600 dpi one inch becomes 8.3 inches. When the
 * margins leave no room on the page, WebView drops the print without calling back, and the app
 * waits for nothing. Hence: margins only at 72 dpi, where a dot is a point, or none at all.
 */
internal object PdfAttributes {
    private const val POINTS = 72

    /** A Word document on its own paper. No margins here: its HTML sets them in its @page rule. */
    fun word(page: PageSetup): PrintAttributes {
        fun mils(pt: Double) = (pt * 1000 / 72).toInt().coerceAtLeast(1000)
        return attributes(PrintAttributes.MediaSize("printjet-word", "Document", mils(page.widthPt), mils(page.heightPt)), 600, PrintAttributes.Margins.NO_MARGINS)
    }

    /** A web page on [media] with half-inch margins. 72 dpi doesn't coarsen it: text and lines stay vectors. */
    fun web(media: PrintAttributes.MediaSize): PrintAttributes =
        attributes(media, POINTS, PrintAttributes.Margins(500, 500, 500, 500))

    private fun attributes(media: PrintAttributes.MediaSize, dpi: Int, margins: PrintAttributes.Margins) =
        PrintAttributes.Builder()
            .setMediaSize(media)
            .setResolution(PrintAttributes.Resolution("pdf", "PDF", dpi, dpi))
            .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
            .setMinMargins(margins)
            .build()
}
