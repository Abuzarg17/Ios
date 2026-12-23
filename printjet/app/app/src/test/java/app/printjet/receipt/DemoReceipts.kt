package app.printjet.receipt

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import java.io.File
import java.io.FileOutputStream
import kotlin.random.Random

/**
 * Made-up receipts, drawn: for tests, and to try the AI on (they are written to $PRINTJET_SHOTS
 * by ReceiptScreenTest). No shop, address or number in them is real.
 */
object DemoReceipts {

    class Demo(val name: String, val draw: () -> Bitmap)

    val all = listOf(
        // US: the tax comes on top; subtotal 24.47, tax 2.02, total 26.49.
        Demo("english") {
            paper(620, 1180) {
                centre("CORNER PANTRY", 44f, bold = true); centre("12 Example Street, Springfield, IL"); centre("Tel 555-0142   cornerpantry.example"); gap()
                row("03/14/2026", "18:42"); line()
                row("Sourdough bread", "5.49"); row("2 x 3.25 Oat milk", "6.50"); row("Olive oil 500 ml", "9.99"); row("Bananas 1.25 lb", "2.49"); line()
                row("Subtotal", "24.47"); row("Sales tax 8.25%", "2.02"); row("TOTAL", "$26.49", 40f, bold = true); line()
                row("VISA ************4821", "26.49"); row("Change", "0.00"); gap(); centre("Thank you!")
            }
        },
        // Germany: comma, tax inside the prices, a discount; total 21,05 €, paid in cash with 50.
        Demo("german") {
            paper(620, 1240) {
                centre("Bäckerei Musterkorn", 42f, bold = true); centre("Beispielweg 7, 10999 Berlin"); centre("USt-IdNr. DE000000000"); gap()
                row("Datum 05.11.2026", "08:17 Uhr"); line()
                row("Roggenbrot", "4,80"); row("6 x 0,45 Brötchen", "2,70"); row("Käsekuchen", "15,90"); line()
                row("Summe", "23,40"); row("Kundenkarte 10 % Rabatt", "-2,35"); row("ZU ZAHLEN EUR", "21,05", 38f, bold = true); line()
                row("Bar EUR", "50,00"); row("Rückgeld EUR", "28,95"); gap()
                row("enth. MwSt 7 %", "1,38", 24f); centre("Vielen Dank für Ihren Einkauf")
            }
        },
        // India, in Hindi: rupees, tax on top, total 494 rounded from 493.50.
        Demo("hindi") {
            paper(620, 1120) {
                centre("नमूना भोजनालय", 46f, bold = true); centre("उदाहरण मार्ग 21, जयपुर"); gap()
                row("दिनांक 09/10/2026", "13:05"); line()
                row("दाल मखनी  1", "₹180.00"); row("तंदूरी रोटी  4 x 25", "₹100.00"); row("पनीर टिक्का  1", "₹190.00"); line()
                row("उप-योग", "₹470.00"); row("GST 5%", "₹23.50"); row("पूर्णांक", "₹0.50"); row("कुल", "₹494.00", 42f, bold = true); gap(); centre("धन्यवाद")
            }
        },
        // Thermal paper that has lain in the sun, tilted on a table; total 8.60 GBP.
        Demo("faded") {
            onTable(paper(560, 900, ink = Color.rgb(196, 190, 186), sheet = Color.rgb(238, 234, 226)) {
                centre("MILL LANE CAFE", 38f, bold = true); centre("3 Mill Lane, Exampleford"); gap()
                row("22/06/2026", "10:31"); line()
                row("Flat white", "3.40"); row("Scone & jam", "5.20"); line()
                row("TOTAL GBP", "8.60", 36f, bold = true); row("CONTACTLESS **** 0093", "8.60"); gap(); centre("VAT No 000 0000 00")
            })
        },
        // US restaurant: printed 46.50, tip 9.00 and total 55.50 written by hand; suggested tips aren't the tip.
        Demo("tip") {
            paper(620, 1300) {
                centre("HARBOR GRILL", 44f, bold = true); centre("88 Sample Pier, Portland, ME"); gap()
                row("Aug 2, 2026", "7:58 PM"); row("Server: Dana", "Table 14"); line()
                row("1 Clam chowder", "9.00"); row("1 Grilled salmon", "26.00"); row("2 Iced tea", "8.00"); line()
                row("Subtotal", "43.00"); row("Tax", "3.50"); row("Amount", "46.50", 36f, bold = true); gap()
                row("Tip", ""); hand("9.00"); row("Total", ""); hand("55.50"); gap(); centre("Suggested: 18% 7.74   20% 8.60   25% 10.75", 22f); centre("MASTERCARD XXXX 7716")
            }
        }
    )

    fun write(demo: Demo, dir: File): File = File(dir, "receipt-${demo.name}.jpg").also { f ->
        dir.mkdirs()
        val b = demo.draw()
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        b.recycle()
    }

    private class Printer(private val canvas: Canvas, private val width: Int, private val ink: Int) {
        private var y = 40f

        private fun paint(size: Float, bold: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink; textSize = size; typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL); textScaleX = 0.82f
        }

        fun gap() { y += 26f }

        fun centre(text: String, size: Float = 26f, bold: Boolean = false) {
            y += size * 1.45f
            canvas.drawText(text, width / 2f, y, paint(size, bold).apply { textAlign = Paint.Align.CENTER })
        }

        fun row(left: String, right: String, size: Float = 28f, bold: Boolean = false) {
            y += size * 1.5f
            canvas.drawText(left, 36f, y, paint(size, bold))
            canvas.drawText(right, width - 36f, y, paint(size, bold).apply { textAlign = Paint.Align.RIGHT })
        }

        fun line() {
            y += 20f
            canvas.drawText("- ".repeat(40), 36f, y, paint(22f, false).apply { textScaleX = 0.6f })
        }

        /** On the line written last, by pen. */
        fun hand(text: String) {
            canvas.save()
            canvas.rotate(-4f, width - 150f, y)
            canvas.drawText(text, width - 190f, y + 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(24, 40, 130); textSize = 54f; typeface = Typeface.create("cursive", Typeface.NORMAL) })
            canvas.restore()
            y += 14f
        }
    }

    private fun paper(width: Int, height: Int, ink: Int = Color.rgb(40, 38, 44), sheet: Int = Color.WHITE, print: Printer.() -> Unit): Bitmap {
        val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        b.eraseColor(sheet)
        Printer(Canvas(b), width, ink).print()
        return b
    }

    private fun onTable(paper: Bitmap): Bitmap {
        val b = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        b.eraseColor(Color.rgb(92, 70, 52))
        val random = Random(4)
        val grain = Paint().apply { color = Color.rgb(80, 60, 44) }
        repeat(60) { random.nextInt(1200).toFloat().let { y -> c.drawRect(0f, y, 900f, y + 3f, grain) } }
        c.rotate(6f, 450f, 600f)
        c.drawBitmap(paper, 170f, 150f, Paint(Paint.FILTER_BITMAP_FLAG))
        c.drawPath(Path().apply { moveTo(170f, 150f); lineTo(420f, 150f); lineTo(170f, 760f); close() }, Paint().apply { color = Color.argb(40, 0, 0, 0) })
        paper.recycle()
        return b
    }
}
