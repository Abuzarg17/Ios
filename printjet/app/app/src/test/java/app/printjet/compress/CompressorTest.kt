package app.printjet.compress

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Library
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.Corners
import app.printjet.scan.PageSize
import app.printjet.scan.PageStore
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.zip.Space
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Smaller PDFs whose pages look the same: what happens to each kind of picture, and to everything else. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CompressorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val out get() = File(tmp.root, "out.pdf")

    @Before
    fun setUp() = PdfTools.init(app)

    /** Something like a photo: soft colours with a little noise. */
    private fun rgb(w: Int, h: Int): ByteArray {
        val random = Random(1)
        return ByteArray(w * h * 3) { i ->
            val x = i / 3 % w
            val y = i / 3 / w
            (128 + 90 * sin(x / 70.0 + i % 3) * sin(y / 90.0) + random.nextInt(-12, 12)).toInt().toByte()
        }
    }

    private fun grey(w: Int, h: Int) = rgb(w, h).let { c -> ByteArray(w * h) { c[it * 3] } }

    private fun jpeg(w: Int, h: Int, quality: Int = 95): ByteArray {
        val c = rgb(w, h)
        val b = Bitmap.createBitmap(IntArray(w * h) { Color.rgb(c[it * 3].toInt() and 0xFF, c[it * 3 + 1].toInt() and 0xFF, c[it * 3 + 2].toInt() and 0xFF) }, w, h, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    private fun PDDocument.image(w: Int, h: Int, data: ByteArray, space: COSBase, filter: COSName = COSName.FLATE_DECODE, bits: Int = 8, more: COSDictionary.() -> Unit = {}): PDImageXObject {
        val s = document.createCOSStream()
        if (filter == COSName.DCT_DECODE) {
            s.createRawOutputStream().use { it.write(data) }
            s.setItem(COSName.FILTER, filter)
        } else s.createOutputStream(filter).use { it.write(data) }
        s.setItem(COSName.TYPE, COSName.XOBJECT)
        s.setItem(COSName.SUBTYPE, COSName.IMAGE)
        s.setInt(COSName.WIDTH, w)
        s.setInt(COSName.HEIGHT, h)
        s.setInt(COSName.BITS_PER_COMPONENT, bits)
        s.setItem(COSName.COLORSPACE, space)
        s.more()
        return PDImageXObject(com.tom_roush.pdfbox.pdmodel.common.PDStream(s), null)
    }

    private fun PDDocument.page(draw: PDPageContentStream.() -> Unit) {
        val page = PDPage(PDRectangle.A4).also(::addPage)
        PDPageContentStream(this, page).use { it.draw() }
    }

    private fun PDPageContentStream.words(text: String) {
        beginText()
        setFont(PDType1Font.HELVETICA, 14f)
        newLineAtOffset(72f, 780f)
        showText(text)
        endText()
    }

    private fun pdf(name: String = "in", make: PDDocument.() -> Unit): File = File(tmp.root, "$name.pdf").also { f -> PDDocument().use { it.make(); it.save(f) } }

    private fun compress(f: File, level: Level = Level.OPTIMAL, scan: Boolean = false, pages: MutableList<Pair<Int, Int>> = mutableListOf()): File {
        runBlocking { Compressor.compress(app, f, level, out, scan) { n, of -> pages += n to of } }
        System.getenv("PRINTJET_SHOTS")?.let { d -> f.copyTo(File(d, "${f.nameWithoutExtension}-before.pdf"), true); out.copyTo(File(d, "${f.nameWithoutExtension}-after.pdf"), true) }
        return out
    }

    /** The pictures of page [n], by name. */
    private fun <T> pictures(f: File, n: Int = 0, use: (Map<String, COSStream>) -> T): T = PDDocument.load(f).use { d ->
        val r = d.getPage(n).resources
        use(r.xObjectNames.associate { it.name to r.getXObject(it).cosObject as COSStream })
    }

    private fun COSStream.pixels() = getInt(COSName.WIDTH) to getInt(COSName.HEIGHT)

    /** How far apart two PDFs' pages are, 0 to 255 on average for each dot. */
    private fun difference(a: File, b: File): Double = PdfPictures.use(a) { x ->
        PdfPictures.use(b) { y ->
            assertEquals(x.count, y.count)
            (0 until x.count).maxOf { n ->
                assertEquals(x.size(n), y.size(n))
                val p = x.draw(n, 0.7f)
                val q = y.draw(n, 0.7f)
                var sum = 0L
                for (i in 0 until p.width step 2) for (j in 0 until p.height step 2) {
                    val c = p.getPixel(i, j)
                    val d = q.getPixel(i, j)
                    sum += abs(Color.red(c) - Color.red(d)) + abs(Color.green(c) - Color.green(d)) + abs(Color.blue(c) - Color.blue(d))
                }
                sum / 3.0 / (p.width / 2 * (p.height / 2))
            }
        }
    }

    /**
     * How far a shrunk picture is from what was in it, on average for each value. For pictures that
     * weren't JPEGs: the PdfBox that draws pages in tests mixes up red and blue in those only.
     */
    private fun distance(s: COSStream, w: Int, h: Int, was: (at: Int) -> Int): Double {
        assertEquals(COSName.DCT_DECODE, s.filters)
        val b = s.createRawInputStream().use { it.readBytes() }.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        var sum = 0L
        for (y in 0 until b.height) for (x in 0 until b.width) {
            val c = b.getPixel(x, y)
            val d = was((y * 2 + 1) * h / (b.height * 2) * w + (x * 2 + 1) * w / (b.width * 2))
            sum += abs(Color.red(c) - Color.red(d)) + abs(Color.green(c) - Color.green(d)) + abs(Color.blue(c) - Color.blue(d))
        }
        return sum / 3.0 / (b.width * b.height)
    }

    private fun ByteArray.at(i: Int) = this[i].toInt() and 0xFF
    private fun colours(b: ByteArray): (Int) -> Int = { Color.rgb(b.at(it * 3), b.at(it * 3 + 1), b.at(it * 3 + 2)) }

    @Test
    fun theThreeLevelsHaveTheirNumbers() {
        assertEquals(listOf("Light", "Optimal", "High"), Level.entries.map { it.title })
        assertEquals(listOf(0.8f to 90, 0.6f to 85, 0.4f to 85), Level.entries.map { it.scale to it.jpeg })
        assertEquals(listOf(150 to 80, 100 to 60, 72 to 40), Level.entries.map { it.dpi to it.pdfJpeg })
    }

    @Test
    fun estimatesFollowTheWeightOfAPageOrThePicturesOfAScan() {
        fun all(size: Long, pages: Int, scan: Boolean = false) = Level.entries.map { Compressor.estimate(size, pages, it, scan) }
        assertEquals("light pages", listOf(348_000L, 344_000L, 340_000L), all(400_000, 10))
        assertEquals("heavy pages", listOf(620_000L, 450_000L, 320_000L), all(1_000_000, 2))
        assertEquals("in the middle: 270 kB for a page", listOf(201_150L, 176_850L, 157_950L), all(270_000, 1))
        assertEquals("scans", listOf(691_200L, 367_200L, 163_200L), all(1_000_000, 3, scan = true))
        assertEquals("scans in the tool", listOf(345_600L, 183_600L, 81_600L), Level.entries.map { Compressor.estimate(1_000_000, 3, it, scan = true, part = 0.6) })
        val f = pdf { repeat(2) { page { words("Hello") } } }
        assertEquals(Math.round(f.length() * 0.86), runBlocking { Compressor.estimate(app, f, Level.OPTIMAL) })
    }

    @Test
    fun sizesAreInThousandsWithOneDecimal() {
        assertEquals(listOf("0 B", "999 B", "1 kB", "1.2 kB", "1 MB", "12.4 MB", "1.5 GB"), listOf(0L, 999, 1000, 1234, 999_990, 12_400_000, 1_500_000_000).map(::sizeText))
    }

    @Test
    fun picturesGetTheDotsOfTheLevelAndPagesLookTheSame() {
        val f = pdf("photo") {
            // 1240 dots over 6 inches: 207 dpi. The second is drawn turned by 90 degrees.
            val photo = image(1240, 930, jpeg(1240, 930), COSName.DEVICERGB, COSName.DCT_DECODE)
            page { words("A photo of the garden"); drawImage(photo, 72f, 400f, 432f, 324f) }
            page { transform(Matrix(0f, 432f, -324f, 0f, 450f, 100f)); drawImage(image(1240, 930, jpeg(1240, 930, 96), COSName.DEVICERGB, COSName.DCT_DECODE), 0f, 0f, 1f, 1f) }
        }
        val pages = mutableListOf<Pair<Int, Int>>()
        for ((level, w) in listOf(Level.LIGHT to 900, Level.OPTIMAL to 600, Level.HIGH to 432)) {
            pages.clear()
            compress(f, level, pages = pages)
            assertEquals(listOf(1 to 2, 2 to 2), pages)
            for (n in 0..1) pictures(out, n) { p ->
                val s = p.values.single()
                assertTrue("$level: ${s.pixels()}", abs(s.pixels().first - w) <= 1 && abs(s.pixels().second - w * 3 / 4) <= 1)
                assertEquals(COSName.DCT_DECODE, s.filters)
                assertEquals(COSName.DEVICERGB, s.getDictionaryObject(COSName.COLORSPACE))
            }
            assertTrue("$level looks different: ${difference(f, out)}", difference(f, out) < 4)
            assertTrue(PDDocument.load(out).use { PDFTextStripper().getText(it) }.contains("A photo of the garden"))
        }
    }

    @Test
    fun aPictureUsedTwiceIsShrunkOnceForItsLargestUse() {
        val f = pdf("twice") {
            val photo = image(1200, 900, jpeg(1200, 900), COSName.DEVICERGB, COSName.DCT_DECODE)
            page { drawImage(photo, 10f, 10f, 72f, 54f) }
            page { drawImage(photo, 10f, 10f, 576f, 432f) }
        }
        compress(f)
        assertEquals("100 dpi over 8 inches", 800 to 600, pictures(out, 0) { it.values.single().pixels() })
        assertEquals("it is in the file once", 1, PDDocument.load(out).use { d -> d.document.objects.count { (it.`object` as? COSStream)?.getCOSName(COSName.SUBTYPE) == COSName.IMAGE } })
        assertTrue(difference(f, out) < 4)
    }

    @Test
    fun aPictureInAFormIsMeasuredWhereTheFormIsDrawn() {
        val f = pdf("form") {
            val photo = image(1200, 900, jpeg(1200, 900), COSName.DEVICERGB, COSName.DCT_DECODE)
            val form = PDFormXObject(this).apply {
                bBox = PDRectangle(1f, 1f)
                resources = PDResources()
                val name = resources.add(photo)
                stream.createOutputStream().use { it.write("q 1 0 0 1 0 0 cm /${name.name} Do Q".toByteArray()) }
            }
            page { transform(Matrix(288f, 0f, 0f, 216f, 100f, 100f)); drawForm(form) }
        }
        compress(f)
        val size = PDDocument.load(out).use { d ->
            val r = d.getPage(0).resources
            val inner = (r.getXObject(r.xObjectNames.single()) as PDFormXObject).resources
            (inner.getXObject(inner.xObjectNames.single()).cosObject as COSStream).pixels()
        }
        assertEquals("100 dpi over 4 inches", 400 to 300, size)
        assertTrue(difference(f, out) < 4)
    }

    @Test
    fun greyPalettesAndColourProfilesComeOutInTheSameColours() {
        val w = 900
        val h = 700
        val profile = COSArray().apply { add(COSName.ICCBASED); add(COSStream().apply { setInt(COSName.N, 3); setItem(COSName.ALTERNATE, COSName.DEVICERGB); createOutputStream().use { it.write(ByteArray(200)) } }) }
        val palette = COSArray().apply {
            add(COSName.INDEXED); add(COSName.DEVICERGB); add(COSInteger.get(255))
            add(COSString(ByteArray(768) { i -> when (i % 3) { 0 -> i / 3; 1 -> 255 - i / 3; else -> 90 }.toByte() }))
        }
        val inverted = COSArray().apply { add(COSInteger.ONE); add(COSInteger.ZERO) }
        val f = pdf("colours") {
            page { drawImage(image(w, h, grey(w, h), COSName.DEVICEGRAY), 50f, 400f, 216f, 168f) }
            page { drawImage(image(w, h, rgb(w, h), profile), 50f, 400f, 216f, 168f) }
            page { drawImage(image(w, h, grey(w, h), palette), 50f, 400f, 216f, 168f) }
            page { drawImage(image(w, h, grey(w, h), COSName.DEVICEGRAY) { setItem(COSName.DECODE, inverted) }, 50f, 400f, 216f, 168f) }
        }
        compress(f)
        for (n in 0..3) pictures(out, n) { assertEquals("page $n", 300 to 233, it.values.single().pixels()) }
        pictures(out, 1) { assertEquals("the profile stays", COSName.ICCBASED, (it.values.single().getDictionaryObject(COSName.COLORSPACE) as COSArray).getObject(0)) }
        val g = grey(w, h)
        val c = rgb(w, h)
        for ((n, was) in listOf<(Int) -> Int>({ Color.rgb(g.at(it), g.at(it), g.at(it)) }, colours(c), { Color.rgb(g.at(it), 255 - g.at(it), 90) }, { Color.rgb(g.at(it), g.at(it), g.at(it)) }).withIndex()) {
            // The noise in it is 6 on average, and goes when dots are averaged.
            val d = pictures(out, n) { distance(it.values.single(), w, h, was) }
            assertTrue("page $n: $d", d < 8)
        }
        pictures(out, 3) { assertEquals("still turned light to dark, for each colour", listOf(1, 0, 1, 0, 1, 0), (it.values.single().getDictionaryObject(COSName.DECODE) as COSArray).toList().map { v -> (v as COSInteger).intValue() }) }
    }

    @Test
    fun cleanGreyPagesStaySharp() {
        // Black bars on white: smaller as grey values than as a JPEG.
        val w = 1600
        val bars = ByteArray(w * 2000) { i -> if (i / w % 80 < 12 && i % w % 200 < 150) 0 else -1 }
        compress(pdf("bars") { page { drawImage(image(w, 2000, bars, COSName.DEVICEGRAY), 0f, 0f, 595f, 744f) } }.also { it.appendBytes(ByteArray(20_000)) })
        pictures(out) { p ->
            val s = p.values.single()
            assertEquals(COSName.FLATE_DECODE to COSName.DEVICEGRAY, s.filters to s.getDictionaryObject(COSName.COLORSPACE))
        }
    }

    @Test
    fun whatCannotBeShrunkSafelyIsLeftByteForByte() {
        val random = Random(2)
        fun noise(n: Int) = random.nextBytes(n)
        val key = COSArray().apply { repeat(6) { add(COSInteger.get(10)) } }
        lateinit var before: Map<String, ByteArray>
        val f = pdf("left") {
            val images = listOf(
                image(1600, 800, noise(200 * 800), COSName.DEVICEGRAY, bits = 1),
                image(1600, 800, noise(200 * 800), COSName.DEVICEGRAY, bits = 1) { setBoolean(COSName.IMAGE_MASK, true) },
                image(300, 200, noise(300 * 200 * 4), COSName.DEVICECMYK),
                image(300, 200, noise(300 * 200 * 3), COSName.DEVICERGB) { setItem(COSName.MASK, key) }
            )
            page { images.forEach { drawImage(it, 10f, 10f, 72f, 72f) } }
            // Something to gain, or the result would be refused.
            page { drawImage(image(1240, 930, jpeg(1240, 930), COSName.DEVICERGB, COSName.DCT_DECODE), 72f, 400f, 432f, 324f) }
        }
        before = pictures(f) { p -> p.mapValues { it.value.createRawInputStream().readBytes() } }
        compress(f, Level.HIGH)
        pictures(out) { p ->
            assertEquals(4, p.size)
            for ((name, s) in p) assertArrayEquals(name, before[name], s.createRawInputStream().readBytes())
        }
    }

    @Test
    fun seeThroughPicturesKeepTheirMask() {
        val w = 1000
        val h = 800
        val f = pdf("mask") {
            val mask = image(w, h, ByteArray(w * h) { if (it % w < w / 2) 0 else -1 }, COSName.DEVICEGRAY)
            page { addRect(0f, 0f, 595f, 842f); setNonStrokingColor(200, 30, 30); fill(); drawImage(image(w, h, rgb(w, h), COSName.DEVICERGB) { setItem(COSName.SMASK, mask) }, 50f, 300f, 360f, 288f) }
        }
        compress(f)
        pictures(out) { p ->
            val s = p.values.single()
            assertEquals(500 to 400, s.pixels())
            assertEquals(w to h, (s.getDictionaryObject(COSName.SMASK) as COSStream).pixels())
            assertTrue(distance(s, w, h, colours(rgb(w, h))) < 8)
        }
    }

    @Test
    fun scansKeepThePartOfTheirPixelsAndTheirPageSize() {
        val f = pdf("scan") { page { drawImage(image(1000, 1400, jpeg(1000, 1400), COSName.DEVICERGB, COSName.DCT_DECODE), 0f, 0f, 595f, 833f) } }
        for ((level, size) in listOf(Level.LIGHT to (800 to 1120), Level.OPTIMAL to (600 to 840), Level.HIGH to (400 to 560))) {
            compress(f, level, scan = true)
            assertEquals(size, pictures(out) { it.values.single().pixels() })
            assertTrue(difference(f, out) < 4)
        }
    }

    @Test
    fun thePagesBesideAScanKeepTheirPixelsAndTheirTurn() {
        val side = File(tmp.root, "side")
        val page = File(side, "${Library.SCAN}/p1.jpg").apply { parentFile!!.mkdirs(); writeBytes(jpeg(1000, 800)) }
        ExifInterface(page.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "6"); saveAttributes() }
        File(side, "scan/pages.json").writeText("[]")
        File(side, "text.json").writeText("the text")
        val new = File(tmp.root, "side2")
        val was = page.length()
        runBlocking { Compressor.compressSide(app, side, Level.OPTIMAL, new, scan = true) }
        val small = File(new, "scan/p1.jpg")
        assertEquals("the document's own stay as they are until it is replaced", was, page.length())
        assertTrue("${small.length()} of $was", small.length() < was * 0.7)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(small.path, size)
        assertEquals(1000 to 800, size.outWidth to size.outHeight)
        assertEquals("6", ExifInterface(small.path).getAttribute(ExifInterface.TAG_ORIENTATION))
        assertEquals("the text", File(new, "text.json").readText())
        assertEquals(setOf("p1.jpg", "pages.json"), File(new, "scan").list()!!.toSet())
    }

    /** The scan editor writes the whole PDF anew from the pages beside it, however small the change. */
    @Test
    fun aCompressedScanStaysSmallWhenItIsEdited() {
        fun PageStore.addOne(set: (ScanPage) -> ScanPage = { it }) = add(newFile().apply { writeBytes(jpeg(1000, 1400)) }, set = set)
        fun PageStore.pdf(quality: PictureQuality = PictureQuality.HIGH) = File(tmp.root, "edited.pdf").also { ScanImaging.writePdf(pages.value, it, quality = quality) }
        fun levels(side: File) = PageStore(File(side, Library.SCAN)).pages.value.map { it.level }

        val side = File(tmp.root, "side")
        val was = PageStore(File(side, Library.SCAN))
        was.addOne { it.copy(corners = Corners.all(900f, 1300f), size = PageSize.A4) }
        was.addOne()
        compress(was.pdf(), scan = true)
        val new = File(tmp.root, "side2")
        runBlocking { Compressor.compressSide(app, side, Level.OPTIMAL, new, scan = true) }
        val now = PageStore(File(new, Library.SCAN))
        now.rotate(now.pages.value[0].id, 90)
        val edited = now.pdf().length()
        assertTrue("$edited, and ${out.length()} before", edited < out.length() * 1.2)

        // HD doesn't enlarge them either. A page that comes later has its full quality.
        now.addOne()
        val hd = now.pdf(PictureQuality.HD)
        assertEquals(listOf(551 to 780, 600 to 840, 1000 to 1400), (0..2).map { n -> pictures(hd, n) { it.values.single().pixels() } })
        assertEquals(listOf(null, null), levels(side))
        val again = File(tmp.root, "side3")
        runBlocking { Compressor.compressSide(app, new, Level.LIGHT, again, scan = true) }
        assertEquals("a weaker level brings nothing back", listOf(Level.OPTIMAL, Level.OPTIMAL, Level.LIGHT), levels(again))
    }

    @Test
    fun aFileWithNothingToGainIsSaidToBeSmallAndNothingIsLeft() {
        val f = pdf { page { words("Only words") } }
        compress(f.copyTo(File(tmp.root, "big.pdf")).also { it.appendBytes(ByteArray(5000)) }).copyTo(File(tmp.root, "small.pdf"))
        out.delete()
        val e = assertThrows(NotSmallerException::class.java) { compress(File(tmp.root, "small.pdf")) }
        assertTrue(e.message!!.endsWith("."))
        assertFalse(out.exists())
    }

    /** As Word and LaTeX write them: very many small objects, here bookmarks and links. */
    @Test
    fun smallObjectsArePackedTogetherAndAllStaysReadable() {
        val f = pdf("objects") {
            repeat(3) { n -> page { words("Page ${n + 1}") } }
            val outline = PDDocumentOutline().also { documentCatalog.documentOutline = it }
            repeat(1500) { i -> outline.addLast(PDOutlineItem().apply { title = "Chapter (ä) $i"; setDestination(getPage(i % 3)) }) }
            documentInformation.title = "Many"
        }
        compress(f)
        assertTrue("${out.length()} of ${f.length()}", out.length() < f.length() / 5)
        PDDocument.load(out).use { d ->
            assertEquals("Many", d.documentInformation.title)
            val items = d.documentCatalog.documentOutline.children().toList()
            assertEquals((0 until 1500).map { "Chapter (ä) $it" }, items.map { it.title })
            assertEquals(1, d.pages.indexOf(items[1].findDestinationPage(d)))
            assertEquals("Page 1Page 2Page 3", PDFTextStripper().getText(d).replace(Regex("\\s*\\n"), ""))
        }
        assertTrue(difference(f, out) < 0.1)
        // Again from the packed one: nothing is lost by unpacking it either.
        val again = out.copyTo(File(tmp.root, "again.pdf"))
        out.delete()
        assertThrows(NotSmallerException::class.java) { compress(again) }
    }

    @Test
    fun aFullPhoneIsNotADamagedFile() {
        val f = pdf { page { drawImage(image(1240, 930, jpeg(1240, 930), COSName.DEVICERGB, COSName.DCT_DECODE), 72f, 400f, 432f, 324f) } }
        try {
            // Enough for one more, but not for PdfBox's own copy and the new file.
            Space.free = { Space.SPARE + f.length() * 3 / 2 }
            val e = assertThrows(IllegalStateException::class.java) { compress(f) }
            assertEquals(Space.MESSAGE, e.message)
        } finally {
            Space.free = { it.usableSpace }
        }
    }

    @Test
    fun lockedBrokenAndHugeFilesAreRefusedInASentence() {
        val locked = File(tmp.root, "locked.pdf").also { PdfTools.protect(pdf { page { } }, it, "secret") }
        val broken = File(tmp.root, "broken.pdf").apply { writeText("not a pdf") }
        val huge = File(tmp.root, "huge.pdf").also { f -> java.io.RandomAccessFile(f, "rw").use { it.setLength(209_715_201) } }
        for (f in listOf(locked, broken, huge)) {
            val e = assertThrows(IllegalStateException::class.java) { compress(f) }
            assertTrue(e.message, e.message!!.endsWith("."))
            assertFalse(out.exists())
        }
        assertTrue(Compressor.isTooBig(huge, scan = false))
        assertFalse("scans may be larger", Compressor.isTooBig(huge, scan = true))
        java.io.RandomAccessFile(huge, "rw").use { it.setLength(209_715_200) }
        assertFalse(Compressor.isTooBig(huge, scan = false))
    }

    @Test
    fun cancellingLeavesNothing() {
        val f = pdf { repeat(3) { page { drawImage(image(1240, 930, jpeg(1240, 930, 90 + it), COSName.DEVICERGB, COSName.DCT_DECODE), 72f, 400f, 432f, 324f) } } }
        var seen = 0
        runBlocking {
            val job = async(Dispatchers.Default) { Compressor.compress(app, f, Level.HIGH, out) { n, _ -> seen = n; coroutineContext.cancel() } }
            assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
        }
        assertEquals(1, seen)
        assertFalse(out.exists())
        assertTrue(f.exists())
    }

    @Test
    fun aSignatureGoesFromTheCopyButNotFromTheOriginal() {
        val f = pdf("signed") {
            page { words("Contract"); drawImage(image(1240, 930, jpeg(1240, 930), COSName.DEVICERGB, COSName.DCT_DECODE), 72f, 300f, 432f, 324f) }
            val form = PDAcroForm(this).also { documentCatalog.acroForm = it }
            val field = PDSignatureField(form).apply { value = PDSignature().apply { setFilter(PDSignature.FILTER_ADOBE_PPKLITE); contents = ByteArray(16) } }
            form.fields = listOf(field)
            form.isSignaturesExist = true
        }
        assertTrue(Compressor.isSigned(app, f))
        compress(f)
        assertFalse(Compressor.isSigned(app, out))
        assertTrue(Compressor.isSigned(app, f))
        PDDocument.load(out).use { assertNotNull("the field is still there", it.documentCatalog.acroForm.fields.single()); assertFalse(it.documentCatalog.acroForm.isSignaturesExist) }
    }

    @Test
    fun averagingCountsPartsOfPixels() {
        fun grey(w: Int, h: Int, nw: Int, nh: Int, vararg v: Int) =
            PictureShrinker.averaged(ByteArrayInputStream(ByteArray(v.size) { v[it].toByte() }), w, h, 1, null, nw, nh).map { it and 0xFF }
        assertEquals("nothing to do", listOf(1, 2, 3, 4), grey(2, 2, 2, 2, 1, 2, 3, 4))
        assertEquals(listOf(100), grey(2, 2, 1, 1, 0, 200, 100, 100))
        assertEquals("three into two", listOf(20, 80), grey(3, 1, 2, 1, 0, 60, 90))
        assertEquals("and downwards", listOf(20, 80), grey(1, 3, 1, 2, 0, 60, 90))
        for ((w, nw) in listOf(1240 to 899, 997 to 1, 1000 to 999, 7 to 3)) {
            val all = grey(w, w.coerceAtMost(40), nw, (nw / 25).coerceIn(1, w.coerceAtMost(40)), *IntArray(w * w.coerceAtMost(40)) { 200 })
            assertTrue("one grey stays that grey: $w to $nw", all.all { it == 200 })
        }
    }
}
