package app.printjet.text

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.File
import kotlin.math.roundToInt

/**
 * Made-up letters as pictures, and a reader that knows what is on them: each picture says which
 * page it is with [n] dark squares at its foot.
 */
class Letters(private vararg val pages: List<Written>) : TextReader {

    /** A line at [x], [y] on a page of 100 x 141, [size] high. */
    data class Written(val text: String, val x: Float, val y: Float, val size: Float = 2.4f)

    /** What was read: page and script. */
    val read = mutableListOf<Pair<Int, OcrScript>>()

    /** Runs before a page is read, on its thread; may throw. */
    var before: (page: Int) -> Unit = {}
    var sure = 0.95f

    fun picture(n: Int, wide: Int = 1000): Bitmap {
        val u = wide / 100f
        val b = Bitmap.createBitmap(wide, (141 * u).roundToInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { drawColor(Color.WHITE) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 40) }
        for (l in pages[n]) c.drawText(l.text, l.x * u, (l.y + l.size * 0.8f) * u, p.apply { textSize = l.size * u })
        repeat(n + 1) { c.drawRect((5 + it * 4) * u, 135 * u, (7 + it * 4) * u, 137 * u, p) }
        return b
    }

    /** All pages as a scan: a PDF of pictures. */
    fun scan(to: File): File = to.also { f ->
        PDDocument().use { d ->
            for (n in pages.indices) {
                val page = PDPage(PDRectangle.A4).also(d::addPage)
                val image = JPEGFactory.createFromImage(d, picture(n), 0.9f)
                PDPageContentStream(d, page).use { it.drawImage(image, 0f, 0f, page.mediaBox.width, page.mediaBox.height) }
            }
            d.save(f)
        }
    }

    override fun read(picture: Bitmap, script: OcrScript): PageText {
        val w = picture.width
        val h = picture.height
        val n = (0 until 20).count { Color.red(picture.getPixel(((6 + it * 4) * w / 100f).toInt(), (136 * h / 141f).toInt())) < 128 } - 1
        before(n)
        read += n to script
        val u = w / 100f
        val v = h / 141f
        val paint = Paint()
        return PageText(w, h, pages[n].map { l -> TextLine(l.text, l.x * u, l.y * v, l.x * u + paint.apply { textSize = l.size * u }.measureText(l.text), (l.y + l.size) * v, sure) })
    }

    companion object {
        private fun lines(vararg text: String) = text.mapIndexed { i, t -> Written(t, 10f, 12f + i * 5) }

        val INVOICE = lines("Garden Tools Ltd", "12 Mill Lane, Leeds LS1 4AB", "Phone: +44 113 496 0123", "office@gardentools.example.com", "Invoice of 14 March 2026", "Please pay to GB82 WEST 1234 5698 7654 32") +
            listOf(listOf("Item", "Pieces", "Price"), listOf("Spade", "2", "18.00"), listOf("Rake", "1", "12.50"), listOf("Gloves", "4", "9.00"))
                .flatMapIndexed { r, row -> row.mapIndexed { c, t -> Written(t, listOf(10f, 50f, 75f)[c], 50f + r * 5) } }
        val LETTER = lines("Dear Ms Carter,", "thank you for the friendly welcome last week.", "We look forward to the summer fair.", "Kind regards, Tom Hill")
        val NOTE = lines("Bring the keys to the front desk", "before Friday")

        /** A PDF that brings its text. */
        fun typed(to: File, vararg text: String): File = to.also { f ->
            PDDocument().use { d ->
                for (t in text) PDPage(PDRectangle.A4).also(d::addPage).let { page ->
                    PDPageContentStream(d, page).use { it.beginText(); it.setFont(PDType1Font.HELVETICA, 14f); it.newLineAtOffset(72f, 700f); it.showText(t); it.endText() }
                }
                d.save(f)
            }
        }
    }
}
