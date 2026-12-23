package app.printjet.count

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import java.io.File
import java.io.FileOutputStream
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/** A made-up photo and what is really in it: every thing to count, and what can be mistaken for one. */
class MadePhoto(val name: String, val kind: CountKind, val picture: Bitmap, val things: List<Rect>, val words: String? = null) {
    fun write(dir: File): File = File(dir.apply { mkdirs() }, "$name.jpg").also { f -> FileOutputStream(f).use { picture.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
}

/** Five photos drawn by code, always the same, to try counting on: with a stand-in here, and with the real AI by hand. */
object CountPhotos {

    val all get() = listOf(coins(), pipes(), boxes(), pills(), circles())

    private fun paint(c: Int, line: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c
        if (line > 0) { style = Paint.Style.STROKE; strokeWidth = line }
    }

    /** Uneven light over the picture, as from a lamp at the left. */
    private fun Canvas.light(w: Int, h: Int) {
        for (x in 0 until w step 40) drawRect(x.toFloat(), 0f, x + 40f, h.toFloat(), paint(Color.argb(70 * x / w, 0, 0, 0)))
    }

    private fun around(x: Float, y: Float, r: Float) = Rect(Offset(x, y), r)

    /** 23 coins of three sizes on a wooden table, none on another. */
    fun coins(): MadePhoto {
        val rnd = Random(3)
        val b = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF9B7653.toInt())
        for (y in 0 until 1200 step 34) c.drawLine(0f, y.toFloat(), 1600f, y + 12f, paint(0xFF8A6746.toInt(), 5f))
        val things = ArrayList<Rect>()
        while (things.size < 23) {
            val r = listOf(52f, 62f, 74f)[rnd.nextInt(3)]
            val x = 90 + rnd.nextFloat() * 1420
            val y = 90 + rnd.nextFloat() * 1020
            if (things.any { (it.center - Offset(x, y)).getDistance() < it.width / 2 + r + 6 }) continue
            val metal = listOf(0xFFC9CDD2, 0xFFD4AF5A, 0xFFB87343)[rnd.nextInt(3)].toInt()
            c.drawCircle(x + 7, y + 9, r, paint(0x66000000))
            c.drawCircle(x, y, r, paint(metal))
            c.drawCircle(x, y, r - 7, paint(0x40000000, 4f))
            c.drawText("${listOf(1, 2, 5, 10)[rnd.nextInt(4)]}", x, y + r * 0.35f, paint(0x80000000.toInt()).apply { textSize = r; textAlign = Paint.Align.CENTER })
            things += around(x, y, r)
        }
        c.light(1600, 1200)
        return MadePhoto("coins", CountKind.COINS, b, things)
    }

    /** 68 pipes stacked in 8 rows, 9 and 8 in turn, seen from the end. */
    fun pipes(): MadePhoto {
        val b = Bitmap.createBitmap(1600, 1400, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF50565C.toInt())
        c.drawRect(0f, 1290f, 1600f, 1400f, paint(0xFF8B8579.toInt()))
        val r = 80f
        val things = ArrayList<Rect>()
        for (row in 0 until 8) for (i in 0 until 9 - row % 2) {
            val x = 160 + i * 2 * r + if (row % 2 == 1) r else 0f
            val y = 1210 - row * r * 1.74f
            c.drawCircle(x, y, r - 2, paint(0xFFB9C0C7.toInt()))
            c.drawCircle(x, y, r - 16, paint(0xFF23272B.toInt()))
            c.drawArc(RectF(x - r + 30, y - r + 30, x + r - 30, y + r - 30), 20f, 110f, false, paint(0xFF596068.toInt(), 8f))
            things += around(x, y, r - 2)
        }
        c.light(1600, 1400)
        return MadePhoto("pipes", CountKind.PIPES, b, things)
    }

    /** 17 cartons in uneven stacks. */
    fun boxes(): MadePhoto {
        val b = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFFC9CCCB.toInt())
        c.drawRect(0f, 1050f, 1600f, 1200f, paint(0xFF77797A.toInt()))
        val things = ArrayList<Rect>()
        listOf(4, 2, 5, 3, 3).forEachIndexed { i, high ->
            val w = 230f - 14 * (i % 3)
            val x = 90f + i * 290
            for (n in 0 until high) {
                val h = 190f
                val y = 1080 - (n + 1) * h
                val side = RectF(x + (n * 37 % 20), y, x + w + (n * 37 % 20), y + h - 4)
                c.drawRect(side, paint(if ((i + n) % 2 == 0) 0xFFC69A66.toInt() else 0xFFB58850.toInt()))
                c.drawRect(side, paint(0xFF7A5830.toInt(), 5f))
                c.drawRect(side.left, side.centerY() - 14, side.right, side.centerY() + 14, paint(0xFFDCC9A0.toInt()))
                c.drawRect(side.left + 20, side.top + 16, side.left + 80, side.top + 50, paint(Color.WHITE))
                things += Rect(side.left, side.top, side.right, side.bottom)
            }
        }
        c.light(1600, 1200)
        return MadePhoto("boxes", CountKind.BOXES, b, things)
    }

    /** 154 pills, too many to count at once: tablets and two-coloured capsules, turned every way. */
    fun pills(): MadePhoto {
        val rnd = Random(8)
        val b = Bitmap.createBitmap(2800, 2100, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xFF31546B.toInt())
        val things = ArrayList<Rect>()
        for (row in 0 until 11) for (i in 0 until 14) {
            val x = 140 + i * 190 + rnd.nextFloat() * 50
            val y = 120 + row * 180 + rnd.nextFloat() * 50
            if (rnd.nextInt(5) < 3) {
                c.drawCircle(x + 5, y + 7, 46f, paint(0x55000000))
                c.drawCircle(x, y, 46f, paint(0xFFF4F1EA.toInt()))
                c.drawLine(x - 34, y, x + 34, y, paint(0xFFC5C0B4.toInt(), 5f))
                things += around(x, y, 46f)
            } else {
                val turn = rnd.nextInt(180).toFloat()
                c.save()
                c.rotate(turn, x, y)
                c.drawRoundRect(x - 62, y - 25, x + 62, y + 25, 25f, 25f, paint(0xFFF2F2F2.toInt()))
                c.clipRect(x, y - 30, x + 70, y + 30)
                c.drawRoundRect(x - 62, y - 25, x + 62, y + 25, 25f, 25f, paint(0xFFE06A3B.toInt()))
                c.restore()
                // The turned capsule: two half circles, 37 from the middle.
                val a = Math.toRadians(turn.toDouble())
                val w = (37 * kotlin.math.abs(cos(a)) + 25).toFloat()
                val h = (37 * kotlin.math.abs(sin(a)) + 25).toFloat()
                things += Rect(x - w, y - h, x + w, y + h)
            }
        }
        c.light(2800, 2100)
        return MadePhoto("pills", CountKind.PILLS, b, things)
    }

    /** 41 circles, 19 of them red and 22 blue, with squares between: with "Other" all circles or, with words, the red ones. */
    fun circles(): MadePhoto {
        val b = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        val red = ArrayList<Rect>()
        val blue = ArrayList<Rect>()
        for (n in 0 until 48) {
            val x = 110f + n % 8 * 195
            val y = 110f + n / 8 * 195
            if (n % 7 == 3) {
                c.drawRect(x - 50, y - 50, x + 50, y + 50, paint(0xFFC62828.toInt()))
                continue
            }
            val isRed = (n * 5 % 11) < 5
            c.drawCircle(x, y, 60f, paint(if (isRed) 0xFFC62828.toInt() else 0xFF1A46B8.toInt()))
            (if (isRed) red else blue) += around(x, y, 60f)
        }
        return MadePhoto("circles", CountKind.OTHER, b, red + blue, words = "red").also { check(red.size == RED && blue.size == BLUE) { "${red.size} red, ${blue.size} blue" } }
    }

    const val RED = 19
    const val BLUE = 22
}
