package app.printjet.qr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter

/** Codes to read, drawn by ZXing itself. */
object Codes {

    /** A code on white; [unit] is how many pixels wide its smallest square or line is. */
    fun draw(text: String, format: BarcodeFormat = BarcodeFormat.QR_CODE, unit: Int = 6, dark: Int = Color.BLACK, light: Int = Color.WHITE): Bitmap {
        val flat = format !in setOf(BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417)
        val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to if (flat) 20 else 4)
        // Its own smallest size, then larger without smoothing.
        val m = MultiFormatWriter().encode(text, format, 1, if (flat) 40 else 1, hints)
        val edge = if (flat) 0 else 4
        val small = Bitmap.createBitmap(m.width + 2 * edge, m.height + 2 * edge, Bitmap.Config.ARGB_8888)
        small.eraseColor(light)
        for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) small.setPixel(x + edge, y + edge, dark)
        return Bitmap.createScaledBitmap(small, small.width * unit, small.height * unit, false)
    }

    /** [code] on a sheet of [width] x [height], its middle in the middle, turned by [degrees]. */
    fun on(width: Int, height: Int, code: Bitmap, degrees: Float = 0f, sheet: Int = Color.WHITE): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        out.eraseColor(sheet)
        Canvas(out).run {
            rotate(degrees, width / 2f, height / 2f)
            drawBitmap(code, (width - code.width) / 2f, (height - code.height) / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return out
    }

    /** Each point becomes the mean of those up to [reach] away: out of focus. */
    fun blurred(g: Grey, reach: Int): Grey {
        fun pass(from: ByteArray, step: Int, count: Int, at: (Int) -> Int): ByteArray {
            val out = ByteArray(from.size)
            for (i in from.indices) {
                val p = at(i)
                var sum = 0
                var n = 0
                for (d in -reach..reach) if (p + d in 0 until count) { sum += from[i + d * step].toInt() and 0xFF; n++ }
                out[i] = (sum / n).toByte()
            }
            return out
        }
        val across = pass(g.bytes, 1, g.width) { it % g.width }
        return Grey(pass(across, g.width, g.height) { it / g.width }, g.width, g.height)
    }
}
