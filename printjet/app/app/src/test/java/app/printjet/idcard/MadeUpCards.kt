package app.printjet.idcard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import app.printjet.scan.Corners
import java.io.File
import java.io.FileOutputStream

/** Made-up cards and photos of them. */
object MadeUpCards {

    private fun paint(c: Int, size: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; textSize = size; isFakeBoldText = size > 50 }

    /** A card of no country, 1670 x 1040, coloured at its edge so that a wrong cut shows. */
    fun card(back: Boolean = false, width: Int = 1670, height: Int = 1040): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.scale(width / 1670f, height / 1040f)
        c.drawColor(Color.rgb(20, 90, 160))
        c.drawRect(30f, 30f, 1640f, 1010f, paint(if (back) Color.rgb(235, 240, 225) else Color.rgb(215, 230, 245)))
        if (back) {
            c.drawRect(30f, 120f, 1640f, 300f, paint(Color.rgb(40, 40, 40)))
            c.drawText("Utopia, Sample Road 1", 100f, 450f, paint(Color.BLACK, 64f))
            listOf("I<UTOD231458907<<<<<<<<<<<<<<<", "7408122F1204159UTO<<<<<<<<<<<6", "SAMPLE<<SARA<<<<<<<<<<<<<<<<<<").forEachIndexed { i, l -> c.drawText(l, 100f, 720f + i * 100, paint(Color.BLACK, 78f)) }
        } else {
            c.drawText("UTOPIA  IDENTITY CARD", 100f, 160f, paint(Color.rgb(20, 60, 120), 84f))
            c.drawRect(100f, 260f, 560f, 860f, paint(Color.rgb(170, 180, 195)))
            c.drawCircle(330f, 480f, 110f, paint(Color.rgb(230, 190, 160)))
            c.drawRect(190f, 640f, 470f, 860f, paint(Color.rgb(90, 70, 110)))
            listOf("SAMPLE", "SARA", "12.08.1974", "D23145890").forEachIndexed { i, l -> c.drawText(l, 650f, 360f + i * 150, paint(Color.BLACK, 76f)) }
        }
    }

    fun passport(): Bitmap = Bitmap.createBitmap(1470, 2070, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(Color.rgb(240, 225, 215))
        c.drawLine(0f, 1035f, 1470f, 1035f, paint(Color.rgb(120, 60, 60)).apply { strokeWidth = 6f })
        c.drawText("UTOPIA  PASSPORT", 100f, 1180f, paint(Color.rgb(120, 40, 40), 72f))
        c.drawRect(100f, 1250f, 480f, 1740f, paint(Color.rgb(180, 170, 170)))
        listOf("SAMPLE", "SARA", "L898902C3").forEachIndexed { i, l -> c.drawText(l, 560f, 1340f + i * 130, paint(Color.BLACK, 60f)) }
        listOf("P<UTOSAMPLE<<SARA<<<<<<<<<<<<<<<<<<<<<<<<<<<", "L898902C36UTO7408122F1204159<<<<<<<<<<<<<<<0").forEachIndexed { i, l -> c.drawText(l, 60f, 1880f + i * 90, paint(Color.BLACK, 52f)) }
    }

    /** Where [photo] shows its card. */
    val leaning = Corners(Offset(700f, 620f), Offset(2050f, 480f), Offset(2140f, 1330f), Offset(760f, 1460f))

    /** [card] lying a little crooked on a dark table, 2800 x 2100. */
    fun photo(card: Bitmap = card()): Bitmap = Bitmap.createBitmap(2800, 2100, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(Color.rgb(75, 60, 50))
        val from = floatArrayOf(0f, 0f, card.width.toFloat(), 0f, card.width.toFloat(), card.height.toFloat(), 0f, card.height.toFloat())
        val to = leaning.all.flatMap { listOf(it.x, it.y) }.toFloatArray()
        c.drawBitmap(card, android.graphics.Matrix().apply { setPolyToPoly(from, 0, to, 0, 4) }, Paint(Paint.FILTER_BITMAP_FLAG))
    }

    fun file(dir: File, picture: Bitmap): File {
        dir.mkdirs()
        return File.createTempFile("photo", ".jpg", dir).also { f -> FileOutputStream(f).use { picture.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
    }
}
