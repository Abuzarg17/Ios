package app.printjet.measure

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import app.printjet.scan.Corners
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * A camera over a table, worked out on its own and not with Plane's mathematics: [lean] degrees
 * from straight above, [spin] degrees turned, [far] metres from the place [over] it looks at.
 */
class PinholeCamera(private val lean: Double, private val spin: Double, private val far: Double, private val over: Place, val size: Size = Size(2560f, 1920f), private val lens: Double = 0.75) {

    fun see(p: Place): Offset {
        val (dx, dy) = p.x - over.x to p.y - over.y
        val s = Math.toRadians(spin)
        val x = dx * cos(s) - dy * sin(s)
        val y = dx * sin(s) + dy * cos(s)
        val l = Math.toRadians(lean)
        // What is up in the photo is farther away.
        val depth = far - y * sin(l)
        val f = lens * max(size.width, size.height)
        return Offset((size.width / 2 + f * x / depth).toFloat(), (size.height / 2 + f * y * cos(l) / depth).toFloat())
    }

    fun see(x: Double, y: Double, width: Double, height: Double) =
        Corners.of(listOf(Place(x, y), Place(x + width, y), Place(x + width, y + height), Place(x, y + height)).map(::see))

    /** Things lying on the table, as this camera sees them. */
    fun photo(things: List<Pair<Corners, Int>>): Bitmap = Bitmap.createBitmap(size.width.toInt(), size.height.toInt(), Bitmap.Config.ARGB_8888).also { b ->
        val canvas = Canvas(b)
        canvas.drawColor(Color.rgb(120, 96, 74))
        for ((corners, color) in things) {
            val m = Matrix()
            m.setPolyToPoly(floatArrayOf(0f, 0f, 100f, 0f, 100f, 100f, 0f, 100f), 0, corners.all.flatMap { listOf(it.x, it.y) }.toFloatArray(), 0, 4)
            canvas.save()
            canvas.concat(m)
            canvas.drawRect(0f, 0f, 100f, 100f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
            canvas.restore()
        }
    }
}
