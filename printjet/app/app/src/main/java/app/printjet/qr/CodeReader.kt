package app.printjet.qr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import app.printjet.scan.ScanImaging
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.BitArray
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.oned.MultiFormatOneDReader

/** What a code says. [sure]: its kind has a check strong enough that one look can be trusted. */
data class Code(val text: String, val sure: Boolean = true)

/** A picture in grey, a byte for each point, row by row. */
class Grey(val bytes: ByteArray, val width: Int, val height: Int) {

    /** Turned to the left by 90 degrees. */
    fun turned(): Grey {
        val out = ByteArray(bytes.size)
        for (y in 0 until height) for (x in 0 until width) out[(width - 1 - x) * height + y] = bytes[y * width + x]
        return Grey(out, height, width)
    }

    /** Half as wide and high. This takes away the noise and blur that hide a code in a large picture. */
    fun halved(): Grey {
        val w = width / 2
        val h = height / 2
        val out = ByteArray(w * h)
        fun at(x: Int, y: Int) = bytes[y * width + x].toInt() and 0xFF
        for (y in 0 until h) for (x in 0 until w) {
            out[y * w + x] = ((at(2 * x, 2 * y) + at(2 * x + 1, 2 * y) + at(2 * x, 2 * y + 1) + at(2 * x + 1, 2 * y + 1)) / 4).toByte()
        }
        return Grey(out, w, h)
    }

    companion object {
        /** [picture] on white, with a white edge of [margin]: a code cut out closely needs one to be found. */
        fun of(picture: Bitmap, margin: Int = 0): Grey {
            val whole = Bitmap.createBitmap(picture.width + 2 * margin, picture.height + 2 * margin, Bitmap.Config.ARGB_8888)
            try {
                Canvas(whole).run {
                    drawColor(Color.WHITE)
                    drawBitmap(picture, margin.toFloat(), margin.toFloat(), null)
                }
                return Grey(ScanImaging.lumaOf(whole), whole.width, whole.height)
            } finally {
                whole.recycle()
            }
        }
    }
}

/**
 * Finds a QR code, another square code or a bar code in a picture, on the phone, with ZXing.
 * Blocking. Not for several threads at once with one reader.
 */
class CodeReader {

    private val square = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to SQUARE)) }
    private val bars = MultiFormatOneDReader(null)

    /**
     * The first code found: upright or turned, dark on light or light on dark. ZXing looks for bar
     * codes only along the rows, so the picture is also tried turned by 90 degrees.
     */
    fun read(picture: Grey): Code? = read(picture, every = 1)

    /**
     * As [read], but quicker: bar codes are looked for in one row of eight only. For the camera,
     * where a code that has just come into view waits until the picture before it is done.
     */
    fun glance(picture: Grey): Code? = read(picture, every = 8)

    private fun read(picture: Grey, every: Int): Code? {
        val ways = listOf(picture, picture.turned()).map { PlanarYUVLuminanceSource(it.bytes, it.width, it.height, 0, 0, it.width, it.height, false) }
        return ways.firstNotNullOfOrNull { decode(it, every) } ?: ways.firstNotNullOfOrNull { decode(it.invert(), every) }
    }

    private fun decode(source: LuminanceSource, every: Int): Code? {
        val fine = BinaryBitmap(HybridBinarizer(source))
        return squareCode(fine) ?: squareCode(BinaryBitmap(GlobalHistogramBinarizer(source))) ?: barCode(fine, every)
    }

    private fun squareCode(image: BinaryBitmap): Code? = attempt { Code(square.decodeWithState(image).text.orEmpty()) }.also { square.reset() }

    /**
     * From the middle outwards, row by row, or with one row in [every]. Lines of text and stripes
     * give a number now and then, but on one row only; a real bar code says the same on several rows
     * near each other.
     */
    private fun barCode(image: BinaryBitmap, every: Int): Code? {
        bars.reset() // DataBar is put together from several rows.
        val middle = image.height / 2
        val step = maxOf(1, image.height / 256) * every
        for (i in 0..image.height / step) {
            val y = middle + (if (i % 2 == 0) i / 2 else -(i / 2 + 1)) * step
            val text = row(image, y) ?: continue
            var same = 0
            for (near in y - NEAR..y + NEAR) if (row(image, near) == text && ++same == ROWS) return Code(text, sure = false)
        }
        return null
    }

    /**
     * What the bars across row [y] say, from the left or, for a code on its head, from the right.
     * ZXing parts dark from light by the whole row; where that fails, as in a shadow or out of
     * focus, by what is around each point.
     */
    private fun row(image: BinaryBitmap, y: Int): String? {
        if (y !in 0 until image.height) return null
        return attempt { image.getBlackRow(y, null) }?.let { bars(y, it) } ?: attempt { image.blackMatrix.getRow(y, null) }?.let { bars(y, it) }
    }

    private fun bars(y: Int, row: BitArray): String? =
        attempt { bars.decodeRow(y, row, null).text } ?: attempt { row.reverse(); bars.decodeRow(y, row, null).text }

    private fun <T : Any> attempt(read: () -> T?): T? = try {
        read()?.takeIf { (it as? Code)?.text != "" && it != "" }
    } catch (e: ReaderException) {
        null
    } catch (e: RuntimeException) {
        // ZXing stumbles over a few damaged codes instead of saying that it found none.
        null
    }

    private companion object {
        /** Those that correct errors. The lines of a bar code can be misread. */
        val SQUARE = listOf(BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417, BarcodeFormat.MAXICODE)

        /** So many rows, at most so far from the first one, have to say the same. */
        const val ROWS = 3
        const val NEAR = 30
    }
}
