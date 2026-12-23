package app.printjet.qr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.google.zxing.BarcodeFormat
import com.google.zxing.BarcodeFormat.AZTEC
import com.google.zxing.BarcodeFormat.CODABAR
import com.google.zxing.BarcodeFormat.CODE_128
import com.google.zxing.BarcodeFormat.CODE_39
import com.google.zxing.BarcodeFormat.CODE_93
import com.google.zxing.BarcodeFormat.DATA_MATRIX
import com.google.zxing.BarcodeFormat.EAN_13
import com.google.zxing.BarcodeFormat.EAN_8
import com.google.zxing.BarcodeFormat.ITF
import com.google.zxing.BarcodeFormat.PDF_417
import com.google.zxing.BarcodeFormat.QR_CODE
import com.google.zxing.BarcodeFormat.UPC_A
import com.google.zxing.BarcodeFormat.UPC_E
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CodeReaderTest {

    private val reader = CodeReader()

    /** What the code in [picture] says. The quicker look for the camera has to find the same. */
    private fun read(picture: Bitmap): String? {
        val grey = Grey.of(picture)
        val text = reader.read(grey)?.text
        assertEquals("at a glance", text, reader.glance(grey)?.text)
        return text
    }

    private val samples: Map<BarcodeFormat, String> = mapOf(
        QR_CODE to "https://example.com/menu?table=7", DATA_MATRIX to "Shelf 12", AZTEC to "Seat 14C", PDF_417 to "Boarding 14C",
        EAN_13 to "5901234123457", EAN_8 to "96385074", UPC_A to "036000291452", UPC_E to "01234565",
        CODE_39 to "PJ-39", CODE_93 to "PJ-93", CODE_128 to "PrintJet 128", CODABAR to "40156", ITF to "00012345678905"
    )

    @Test
    fun readsEveryKindUprightAndTurned() {
        for ((kind, text) in samples) {
            val code = Codes.draw(text, kind, unit = 3)
            val side = maxOf(code.width, code.height) + 60
            for (degrees in listOf(0f, 90f, 180f, 270f, 5f, 95f)) {
                val picture = Grey.of(Codes.on(side, side, code, degrees))
                for ((look, found) in listOf("read" to reader.read(picture), "glance" to reader.glance(picture))) {
                    assertEquals("$look: $kind at $degrees", text, found?.text)
                    assertEquals("$look: $kind is sure", kind in setOf(QR_CODE, DATA_MATRIX, AZTEC, PDF_417), found?.sure)
                }
            }
        }
    }

    /** ZXing can't draw these three: they were made with zint. */
    @Test
    fun readsMaxiCodeAndTheTwoKindsOfDataBar() {
        fun picture(name: String): Bitmap {
            val code = javaClass.getResourceAsStream("/qr/$name.png")!!.use { BitmapFactory.decodeStream(it) }
            return Codes.on(code.width + 60, code.height + 60, code)
        }
        assertEquals("Parcel 12, shelf B", read(picture("maxicode")))
        assertEquals("09501101530003", read(picture("databar")))
        assertEquals("(01)09501101530003(10)AB12", read(picture("databar-expanded")))
    }

    @Test
    fun readsLightOnDark() {
        for (kind in listOf(QR_CODE, DATA_MATRIX, EAN_13, CODE_128)) {
            val code = Codes.draw(samples.getValue(kind), kind, unit = 3, dark = Color.WHITE, light = Color.rgb(20, 30, 60))
            val side = maxOf(code.width, code.height) + 60
            for (degrees in listOf(0f, 90f)) assertEquals("$kind at $degrees", samples[kind], read(Codes.on(side, side, code, degrees, Color.rgb(20, 30, 60))))
        }
    }

    @Test
    fun readsATiltedCode() {
        val code = Codes.draw(samples.getValue(QR_CODE), unit = 8)
        for (degrees in listOf(12f, 30f, 45f)) assertEquals("$degrees", samples[QR_CODE], read(Codes.on(480, 480, code, degrees)))
        // Seen from the side: its right edge is further away.
        val out = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val matrix = android.graphics.Matrix().apply {
            val w = code.width.toFloat()
            val h = code.height.toFloat()
            setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, floatArrayOf(60f, 60f, 380f, 95f, 380f, 345f, 60f, 390f), 0, 4)
        }
        Canvas(out).drawBitmap(code, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        assertEquals(samples[QR_CODE], read(out))
    }

    @Test
    fun readsABlurredCode() {
        for ((kind, unit) in listOf(QR_CODE to 8, DATA_MATRIX to 8, EAN_13 to 4, CODE_128 to 4)) {
            val code = Codes.draw(samples.getValue(kind), kind, unit)
            val side = maxOf(code.width, code.height) + 40
            val blurred = Codes.blurred(Grey.of(Codes.on(side, side, code)), unit / 2)
            assertEquals("$kind", samples[kind], reader.read(blurred)?.text)
        }
    }

    @Test
    fun readsASmallCode() {
        assertEquals("two points for each square", samples[QR_CODE], read(Codes.on(400, 400, Codes.draw(samples.getValue(QR_CODE), unit = 2))))
        assertEquals("a full code", "x".repeat(300), read(Codes.on(420, 420, Codes.draw("x".repeat(300), unit = 5))))
    }

    @Test
    fun readsOtherScripts() {
        for (text in listOf("Käse 5 €", "日本語のメニュー", "مرحبا", "WIFI:T:WPA;S:Café;P:secret;;")) assertEquals(text, read(Codes.draw(text)))
    }

    @Test
    fun findsNothingWhereThereIsNothing() {
        val page = Codes.on(420, 420, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        assertNull(read(page))
        Canvas(page).run { for (i in 0 until 20) drawText("The quick brown fox jumps over the lazy dog, line $i", 10f, 20f + i * 20, Paint().apply { textSize = 15f }) }
        assertNull(read(page))
    }

    /** On one row a line of words can look like a bar code. Sizes and margin are those of QrModel. */
    @Test
    fun wordsAreNoBarCode() {
        fun page(size: Float) = Codes.on(1240, 1754, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)).also { page ->
            val paint = Paint().apply { textSize = size }
            val lines = (1700 / (size * 1.3f)).toInt()
            Canvas(page).run { for (i in 0 until lines) drawText("Invoice $i: 12 sheets of paper, 1 bottle of ink, illicit fillings, total 48.${10 + i} EUR", 60f, 60f + i * size * 1.3f, paint) }
        }
        val pictures = listOf("04-print", "34-sheet-layout", "46-passport-print").associateWith { BitmapFactory.decodeFile("../../docs/screens/$it.png") } +
            listOf(18f, 22f, 26f).associate { "page $it" to page(it) }
        val found = pictures.flatMap { (name, picture) ->
            generateSequence(Grey.of(picture, maxOf(picture.width, picture.height) / 20 + 10)) { it.halved() }.takeWhile { maxOf(it.width, it.height) >= 400 }
                .mapNotNull { size -> reader.read(size)?.let { "$name, ${size.height} high: ${it.text}" } }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun aBarCodeAmongWordsIsFound() {
        val page = BitmapFactory.decodeFile("../../docs/screens/04-print.png").copy(Bitmap.Config.ARGB_8888, true)
        val code = Codes.draw("5901234123457", EAN_13, unit = 3)
        Canvas(page).drawBitmap(code, null, Rect(100, page.height - 220, 100 + code.width, page.height - 60), null)
        assertEquals("5901234123457", read(page))
    }

    /** That is what makes it quick. This bar code, 5 rows high, lies between two that it looks at. */
    @Test
    fun aGlanceSkipsRows() {
        val page = Codes.on(400, 400, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        val code = Codes.draw("5901234123457", EAN_13, unit = 2)
        Canvas(page).drawBitmap(code, null, Rect(50, 202, 50 + code.width, 207), null)
        assertEquals("5901234123457", reader.read(Grey.of(page))?.text)
        assertNull(reader.glance(Grey.of(page)))
    }

    @Test
    fun aTransparentPictureIsReadOnWhite() {
        assertEquals("clear", read(Codes.draw("clear", light = Color.TRANSPARENT)))
    }

    /** The frame, in a camera picture that lies on its side as most cameras give it. */
    @Test
    fun theFrameIsFoundInTheCameraPicture() {
        val size = IntSize(100, 200)
        val frame = IntRect(10, 40, 60, 90) // 0.1..0.6 across, 0.2..0.45 down
        val seen = Rect(0, 0, 400, 200)
        assertEquals("turned right by 90: down is across, from the right is down", Rect(80, 80, 180, 180), inPicture(frame, size, seen, 90))
        assertEquals("turned by 270", Rect(220, 20, 320, 120), inPicture(frame, size, seen, 270))
        val upright = Rect(20, 0, 220, 400)
        assertEquals(Rect(40, 80, 140, 180), inPicture(frame, size, upright, 0))
        assertEquals("upside down", Rect(100, 220, 200, 320), inPicture(frame, size, upright, 180))
    }

    @Test
    fun onlyTheFrameIsCutOut() {
        val plane = ByteBuffer.wrap(ByteArray(8 * 4) { it.toByte() }) // rows of 6 points and 2 that don't count
        val cut = cut(plane, 8, Rect(1, 1, 4, 3))
        assertEquals(listOf(3, 2), listOf(cut.width, cut.height))
        assertArrayEquals(byteArrayOf(9, 10, 11, 17, 18, 19), cut.bytes)
    }
}
