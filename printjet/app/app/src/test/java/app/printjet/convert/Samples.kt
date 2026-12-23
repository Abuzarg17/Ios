package app.printjet.convert

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File

/** Made-up documents to convert. Call PdfTools.init first. */
internal object Samples {

    class Page(private val c: PDPageContentStream) {
        fun at(x: Float, fromTop: Float, text: String, size: Float = 11f, font: PDFont = PDType1Font.HELVETICA) {
            c.beginText()
            c.setFont(font, size)
            c.newLineAtOffset(x, PDRectangle.A4.height - fromTop)
            c.showText(text)
            c.endText()
        }

        /** [text] broken into lines of [width] points, as a word processor does; gives the height after it. */
        fun flow(x: Float, fromTop: Float, width: Float, text: String, size: Float = 11f, font: PDFont = PDType1Font.HELVETICA): Float {
            var y = fromTop
            var line = ""
            for (word in text.split(' ')) {
                val longer = if (line.isEmpty()) word else "$line $word"
                if (font.getStringWidth(longer) / 1000 * size > width) {
                    at(x, y, line, size, font)
                    y += size * 1.3f
                    line = word
                } else line = longer
            }
            at(x, y, line, size, font)
            return y + size * 1.3f
        }
    }

    fun pdf(to: File, vararg pages: Page.() -> Unit): File = to.also { f ->
        PDDocument().use { d ->
            for (write in pages) {
                val page = PDPage(PDRectangle.A4).also(d::addPage)
                PDPageContentStream(d, page).use { Page(it).write() }
            }
            d.save(f)
        }
    }

    const val FIRST = "The club met on a rainy Tuesday in the old library, and most of the members were there. They talked about the summer party, the broken window and the price of the new chairs for a long time."
    const val SECOND = "Everybody agreed that the window comes first, because the rain had already reached the shelf with the maps and two of them were wet."

    /** A heading, two paragraphs, a list and a table; on the second page a note. */
    fun report(to: File) = pdf(to, {
        at(60f, 80f, "Report of the meeting", 20f, PDType1Font.HELVETICA_BOLD)
        var y = flow(60f, 120f, 470f, FIRST)
        y = flow(60f, y + 8, 470f, SECOND)
        at(60f, y + 20, "Costs", 15f, PDType1Font.HELVETICA_BOLD)
        y += 45
        for (line in listOf("Glass for the window", "Twelve chairs")) {
            at(66f, y, "\u2022")
            at(80f, y, line)
            y += 15
        }
        y += 15
        for ((i, row) in listOf(listOf("Item", "Number", "Price"), listOf("Window", "1", "1,250.00"), listOf("Chair", "12", "49.50"), listOf("Paint, white", "3", "8.25")).withIndex()) {
            val font = if (i == 0) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA
            at(60f, y, row[0], font = font)
            at(260f, y, row[1], font = font)
            at(420f, y, row[2], font = font)
            y += 18
        }
    }, { at(60f, 80f, "The next meeting is in March.") })

    /** A photo of a page: [lines] are drawn, not text. */
    fun picture(to: File, width: Int = 600, height: Int = 800, vararg lines: String): File {
        val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { drawColor(Color.WHITE) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = height / 25f }
        lines.forEachIndexed { i, l -> c.drawText(l, width / 12f, height / 10f + i * height / 18f, p) }
        to.outputStream().use { b.compress(if (to.extension == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, it) }
        b.recycle()
        return to
    }
}
