package app.printjet

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import app.printjet.scan.DocFilter
import app.printjet.scan.PageStore
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import java.io.File
import java.io.FileOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Page sizes and turns in the PDFs and JPEGs made from scanned pages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScanImagingTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var store: PageStore

    @Before
    fun setUp() {
        val dir = File(app.cacheDir, "imaging-test").apply { deleteRecursively() }
        store = PageStore(dir)
    }

    private fun picture(w: Int, h: Int, exif: Int? = null): File {
        val f = store.newFile()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFEEEEEE.toInt()) }
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        if (exif != null) ExifInterface(f.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, exif.toString()); saveAttributes() }
        return f
    }

    private fun mediaBoxes(pdf: File): List<String> =
        Regex("/MediaBox \\[([^]]*)]").findAll(String(pdf.readBytes(), Charsets.ISO_8859_1)).map { it.groupValues[1] }.toList()

    @Test
    fun whatIsSeeThroughIsWhiteAsOnPaper() {
        val f = File(app.cacheDir, "logo.png")
        val logo = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).apply { setPixel(10, 10, Color.RED) }
        FileOutputStream(f).use { logo.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val seen = ScanImaging.decodeUpright(f, 60)!!
        assertEquals(listOf(Color.WHITE, Color.RED), listOf(seen.getPixel(0, 0), seen.getPixel(10, 10)))
        assertFalse(seen.hasAlpha())
        val clear = ScanImaging.decodeUpright(f, 60, clear = true)!!
        assertEquals("to be put on something", listOf(Color.TRANSPARENT, Color.RED), listOf(clear.getPixel(0, 0), clear.getPixel(10, 10)))
    }

    @Test
    fun scannerPagesKeepTheirSizeAndCameraPagesGoOnThePaper() {
        // An A4 page scanned at 150 dpi, then the same turned a quarter, then a landscape photo.
        val scanned = ScanImaging.addPicture(store, picture(1240, 1754), 150)
        val turned = ScanImaging.addPicture(store, picture(1240, 1754), 150)
        store.rotate(turned.id, 90)
        ScanImaging.addPicture(store, picture(400, 300), 0)
        // A phone photo stored sideways with an EXIF turn: the turn moves into the page.
        val sideways = ScanImaging.addPicture(store, picture(300, 400, ExifInterface.ORIENTATION_ROTATE_90), 0)
        assertEquals(90, store.pages.value.first { it.id == sideways.id }.rotation)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, ExifInterface(sideways.file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, -1))

        val out = File(app.cacheDir, "pages.pdf")
        ScanImaging.writePdf(store.pages.value, out, DocFilter.Mode.ORIGINAL, Paper.A4)
        assertEquals(listOf("0 0 595.2 841.92", "0 0 841.92 595.2", "0 0 842 595", "0 0 842 595"), mediaBoxes(out))
        val text = String(out.readBytes(), Charsets.ISO_8859_1)
        assertEquals("Original pages go in as JPEGs", 4, Regex("/DCTDecode").findAll(text).count())
        assertTrue(scanned.file.isFile)

        // Filtered (camera scan Black & white): grey pixels, deflated; same page sizes.
        ScanImaging.writePdf(store.pages.value, out, DocFilter.Mode.BLACK_WHITE, Paper.LETTER)
        assertEquals(listOf("0 0 595.2 841.92", "0 0 841.92 595.2", "0 0 792 612", "0 0 792 612"), mediaBoxes(out))
        assertEquals(4, Regex("/FlateDecode").findAll(String(out.readBytes(), Charsets.ISO_8859_1)).count())
    }

    @Test
    fun savedJpegsCarryTheTurnAsExif() {
        val page = ScanImaging.addPicture(store, picture(200, 100), 300)
        store.rotate(page.id, 270)
        val dir = File(app.cacheDir, "jpeg-out").apply { deleteRecursively(); mkdirs() }
        val files = ScanImaging.writeJpegs(store.pages.value, dir, "Scan 2026-12-18 1432")
        assertEquals(listOf("Scan 2026-12-18 1432.jpg"), files.map { it.name })
        assertEquals(ExifInterface.ORIENTATION_ROTATE_270, ExifInterface(files[0].path).getAttributeInt(ExifInterface.TAG_ORIENTATION, -1))
        // The page in the list itself is untouched (its turn stays in the page list).
        assertTrue(ExifInterface(page.file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) != ExifInterface.ORIENTATION_ROTATE_270)
    }

    @Test
    fun savedJpegsHaveTheQualityChosenInSettings() {
        val page = ScanImaging.addPicture(store, MadeUpPhotos.jpeg(MadeUpPhotos.page(colours = true), store.newFile(), quality = 100), 150)
        store.rotate(page.id, 90)
        val dir = File(app.cacheDir, "jpeg-out").apply { deleteRecursively(); mkdirs() }
        fun saved(quality: PictureQuality) = ScanImaging.writeJpegs(store.pages.value, dir, quality.title, quality).single()
        val (high, medium, low) = listOf(PictureQuality.HIGH, PictureQuality.MEDIUM, PictureQuality.LOW).map(::saved)
        assertTrue("${low.length()} and ${medium.length()} of ${page.file.length()}", low.length() < medium.length() && medium.length() < page.file.length())
        assertEquals("as the scanner made it", ScanImaging.sizeOf(page.file), ScanImaging.sizeOf(low))
        assertTrue(high.length() >= page.file.length())
        for (f in listOf(high, medium, low)) assertEquals(f.name, ExifInterface.ORIENTATION_ROTATE_90, ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, -1))
    }

    @Test
    fun aLowerQualityMakesNoJpegBigger() {
        val page = ScanImaging.addPicture(store, MadeUpPhotos.jpeg(MadeUpPhotos.page(), store.newFile(), quality = 40), 150)
        val dir = File(app.cacheDir, "jpeg-out").apply { deleteRecursively(); mkdirs() }
        val low = ScanImaging.writeJpegs(store.pages.value, dir, "Scan", PictureQuality.LOW).single()
        assertArrayEquals(page.file.readBytes(), low.readBytes())
    }
}
