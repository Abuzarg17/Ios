package app.printjet.eco

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale

/** The colours of the drawings, for light and for dark. */
private class Ground(dark: Boolean) {
    val sky = if (dark) 0xFF1B2A20.toInt() else 0xFFE3F3E6.toInt()
    val soil = if (dark) 0xFF5B4636.toInt() else 0xFFB9977A.toInt()
    val wood = if (dark) 0xFFA98467.toInt() else 0xFF7A573D.toInt()
    val leaf = if (dark) 0xFF7DD99A.toInt() else 0xFF2E9150.toInt()
    val shade = if (dark) 0xFF4FAE70.toInt() else 0xFF1B7F3B.toInt()
}

/** Draws the plant of [level] into a square of [size] at the canvas' origin: a disc with the plant growing in it. */
fun drawPlant(canvas: Canvas, level: Level, size: Float, dark: Boolean) {
    val c = Ground(dark)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = c.wood }
    canvas.save()
    canvas.scale(size / 100f, size / 100f)
    canvas.clipPath(Path().apply { addCircle(50f, 50f, 50f, Path.Direction.CW) })
    canvas.drawColor(c.sky)
    fill.color = c.soil
    canvas.drawRect(0f, GROUND, 100f, 100f, fill)

    /** A leaf from its stalk at [x], [y], [long] long, pointing [degrees] from straight up. */
    fun leaf(x: Float, y: Float, long: Float, degrees: Float, color: Int = c.leaf) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(degrees)
        fill.color = color
        canvas.drawPath(Path().apply {
            moveTo(0f, 0f)
            quadTo(-long * 0.45f, -long * 0.5f, 0f, -long)
            quadTo(long * 0.45f, -long * 0.5f, 0f, 0f)
        }, fill)
        canvas.restore()
    }

    fun stroke(width: Float, x: Float, y: Float, bendX: Float, bendY: Float, toX: Float, toY: Float, color: Int = c.wood) {
        line.strokeWidth = width
        line.color = color
        canvas.drawPath(Path().apply { moveTo(x, y); quadTo(bendX, bendY, toX, toY) }, line)
    }

    fun crown(vararg balls: Triple<Float, Float, Float>) = balls.forEachIndexed { i, (x, y, r) ->
        fill.color = if (i % 2 == 0) c.shade else c.leaf
        canvas.drawCircle(x, y, r, fill)
    }

    fun trunk(half: Float, top: Float) {
        fill.color = c.wood
        canvas.drawPath(Path().apply {
            moveTo(50 - half * 1.5f, GROUND + 1)
            quadTo(50 - half, GROUND - 6, 50 - half * 0.8f, top)
            lineTo(50 + half * 0.8f, top)
            quadTo(50 + half, GROUND - 6, 50 + half * 1.5f, GROUND + 1)
            close()
        }, fill)
    }

    fun roots(long: Float) = listOf(-1f, -0.45f, 0.45f, 1f).forEach { s ->
        stroke(2.6f, 50 + s * 5, GROUND, 50 + s * long * 0.5f, GROUND + 3, 50 + s * long, GROUND + long * (1.05f - kotlin.math.abs(s) * 0.6f))
    }

    when (level) {
        Level.SEED -> {
            fill.color = c.wood
            canvas.drawOval(RectF(41f, 77f, 59f, 88f), fill)
            stroke(2.4f, 50f, 78f, 49f, 70f, 50f, 62f, c.shade)
            leaf(50f, 63f, 11f, -40f)
            leaf(50f, 63f, 11f, 40f, c.shade)
        }
        Level.FIRST_LEAVES -> {
            stroke(2.8f, 50f, GROUND, 48f, 60f, 50f, 46f, c.shade)
            leaf(50f, 47f, 24f, -48f)
            leaf(50f, 47f, 24f, 48f, c.shade)
        }
        Level.SEEDLING -> {
            stroke(3f, 50f, GROUND, 47f, 50f, 51f, 26f)
            leaf(49f, 60f, 20f, -62f)
            leaf(49f, 53f, 20f, 62f, c.shade)
            leaf(49f, 44f, 18f, -55f, c.shade)
            leaf(50f, 36f, 18f, 55f)
            leaf(51f, 28f, 16f, 0f)
        }
        Level.SAPLING -> {
            stroke(4f, 50f, GROUND, 47f, 50f, 50f, 24f)
            stroke(3f, 49f, 60f, 40f, 52f, 27f, 48f)
            stroke(3f, 49f, 50f, 60f, 44f, 73f, 41f)
            for ((x, y, d) in listOf(
                Triple(27f, 48f, -80f), Triple(33f, 50f, -20f), Triple(36f, 51f, -150f), Triple(73f, 41f, 80f), Triple(66f, 43f, 20f), Triple(63f, 44f, 150f),
                Triple(50f, 25f, 0f), Triple(49f, 32f, -55f), Triple(49f, 36f, 55f)
            )) leaf(x, y, 15f, d, if (d > 0) c.shade else c.leaf)
        }
        Level.YOUNG_TREE -> {
            trunk(2.6f, 46f)
            crown(Triple(50f, 38f, 15f), Triple(42f, 44f, 10f), Triple(58f, 44f, 10f), Triple(50f, 32f, 10f))
        }
        Level.TRUNK -> {
            trunk(5f, 44f)
            crown(Triple(50f, 34f, 18f), Triple(37f, 42f, 13f), Triple(63f, 42f, 13f), Triple(48f, 29f, 12f))
        }
        Level.ROOTS -> {
            roots(24f)
            trunk(5.5f, 42f)
            crown(Triple(50f, 32f, 19f), Triple(34f, 41f, 14f), Triple(66f, 41f, 14f), Triple(47f, 27f, 13f))
        }
        Level.TREE -> {
            roots(30f)
            trunk(7f, 44f)
            crown(
                Triple(50f, 30f, 21f), Triple(29f, 41f, 16f), Triple(71f, 41f, 16f), Triple(40f, 27f, 14f), Triple(50f, 45f, 15f), Triple(61f, 26f, 14f)
            )
        }
    }
    canvas.restore()
}

private const val GROUND = 76f

/** A picture to show others: how many pages, and what they have grown into. */
object Certificate {

    private const val WIDTH = 1080
    private const val HEIGHT = 1350
    private const val EDGE = 90f

    fun draw(pages: Int, level: Level, dark: Boolean, day: Date = Date()): Bitmap {
        val b = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        val ink = if (dark) 0xFFE2E2E9.toInt() else 0xFF1A1C21.toInt()
        val grey = if (dark) 0xFFC4C6D0.toInt() else 0xFF5A5F6B.toInt()
        val green = if (dark) 0xFF7DD99A.toInt() else 0xFF1B7F3B.toInt()
        canvas.drawColor(if (dark) 0xFF111318.toInt() else 0xFFFFFFFF.toInt())
        canvas.drawRoundRect(40f, 40f, WIDTH - 40f, HEIGHT - 40f, 36f, 36f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = green
        })

        var y = 100f
        /** Centred, over several lines if it has to be. */
        fun text(words: String, size: Float, color: Int, bold: Boolean, after: Float) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                this.color = color
                typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
            }
            val room = (WIDTH - 2 * EDGE).toInt()
            val block = StaticLayout.Builder.obtain(words, 0, words.length, paint, room).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
            canvas.save()
            canvas.translate(EDGE, y)
            block.draw(canvas)
            canvas.restore()
            y += block.height + after
        }

        text("Paper left unused", 60f, ink, true, 50f)
        val plant = 480f
        canvas.save()
        canvas.translate((WIDTH - plant) / 2, y)
        drawPlant(canvas, level, plant, dark)
        canvas.restore()
        y += plant + 34f
        text(level.title, 48f, green, true, 26f)
        text(number(pages), 150f, ink, true, 0f)
        text(if (pages == 1) "page didn't need paper" else "pages didn't need paper", 46f, ink, false, 14f)
        text("That is about ${Eco.wood(pages)} of wood.", 38f, grey, false, 0f)
        y = HEIGHT - 130f
        text("PrintJet · ${DateFormat.getDateInstance(DateFormat.LONG, Locale.UK).format(day)}", 34f, grey, false, 0f)
        return b
    }

    /** The picture as a file to share. What was shared before stays: another app may not have read it yet. */
    fun file(context: Context, picture: Bitmap): File =
        File(File(context.cacheDir, "shared").apply { mkdirs() }, "Paper left unused.png").also { f ->
            try {
                FileOutputStream(f).use { write(picture, it) }
            } catch (e: Exception) {
                f.delete()
                throw e
            }
        }

    /** Fails when the phone is full: compress only returns false then. */
    internal fun write(picture: Bitmap, to: OutputStream) = check(picture.compress(Bitmap.CompressFormat.PNG, 100, to))
}

/** "1,250". */
internal fun number(n: Int): String = NumberFormat.getIntegerInstance(Locale.UK).format(n)

/** "999", "1.2k", "12k", "1.2M": where there is little room. Never more than there are. */
internal fun shortNumber(n: Int): String {
    fun of(unit: Int, name: String) = (if (n < 10 * unit) "${n / unit}.${n % unit / (unit / 10)}" else "${n / unit}").removeSuffix(".0") + name
    return when {
        n < 1000 -> "$n"
        n < 1_000_000 -> of(1000, "k")
        else -> of(1_000_000, "M")
    }
}
