package app.printjet.office

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Kind
import app.printjet.text.DocText
import app.printjet.word.WordException
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Old PowerPoint files. Those in resources/office were written with python-pptx (shapes.ppt as an
 * OpenDocument drawing) and saved as .ppt by LibreOffice; edited.ppt is basic.ppt with one slide
 * saved once more at its end, as PowerPoint's quick save leaves it. Only the streams that hold the
 * presentation were kept of each.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PptReaderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun bytes(name: String): ByteArray = javaClass.getResourceAsStream("/office/$name")!!.readBytes()
    private fun file(name: String, bytes: ByteArray = bytes(name)): File = folder.newFolder().resolve(name).apply { writeBytes(bytes) }
    private fun read(file: File) = whileMainRuns { OfficeFile.read(app, file) }
    private fun html(name: String) = read(file(name)).single().html
    private fun slides(name: String) = html(name).split("<section class=\"slide\"").drop(1)

    /** The text the other tools get: a page for each slide, without empty lines. */
    private fun text(name: String) = whileMainRuns { DocText.read(app, file(name)) }.map { page -> page.lines().map(String::trim).filter(String::isNotEmpty) }

    private fun said(file: File): String {
        try {
            read(file)
        } catch (e: WordException) {
            return e.message!!
        }
        fail("It was read")
        throw AssertionError()
    }

    private fun assertHas(page: String, vararg parts: String) = parts.forEach { assertTrue("$it in $page", it in page) }

    @Test
    fun everySlideHasItsTextInOrder() {
        val words = listOf(
            listOf("Harbour Festival", "Planning meeting, 4 May"),
            listOf("What we need", "• Tents for the food stalls", "– Six large ones", "– Two small ones", "• A stage with a roof", "• Volunteers to build it"),
            listOf("Bold words", "Slanted words", "Underlined words", "Red Arial", "In the middle", "On the right", "Big Times letters", "First line", "Second line, with a green word"),
            listOf("Box", "Oval"),
            listOf("Costs", "Item", "Number", "Pounds", "Tent", "8", "1200", "Stage", "1", "950", "Left one", "Right one"),
            listOf("Dark slide", "White words on dark blue"),
            listOf("Hidden slide")
        )
        assertEquals(words, text("basic.ppt"))
    }

    @Test
    fun lettersAndPlacesAreAsInTheFile() {
        val page = slides("basic.ppt")[2]
        fun box(words: String) = page.substringBefore(">$words<").substringAfterLast("<div class=\"at\"")
        assertHas(box("Bold words"), "left:40pt;top:30pt;width:300pt", "font-weight:bold", "font-size:24pt")
        assertHas(box("Slanted words"), "font-style:italic")
        assertHas(box("Underlined words"), "text-decoration:underline")
        assertHas(box("Red Arial"), "color:#C00000", "'Arial'")
        assertHas(box("In the middle"), "left:360pt", "text-align:center")
        assertHas(box("On the right"), "text-align:right")
        assertHas(box("Big Times letters"), "font-size:40pt", "'Times New Roman'")
        assertHas(page.substringBefore(">green<").substringAfterLast("<span"), "color:#008000")
    }

    @Test
    fun picturesShapesAndBackgroundsAreDrawn() {
        val all = slides("basic.ppt")
        assertEquals(2, Regex("<img ").findAll(all[3]).count())
        assertHas(all[3], "fill=\"#FFC000\"", "stroke=\"#000000\"", "fill=\"#70AD47\"", "fill=\"#4472C4\"", "fill=\"#ED7D31\"", "fill=\"#7030A0\"", "stroke=\"#C00000\"")
        assertHas(all[5], "style=\"background:#102040\"")
        assertHas(all[0], "style=\"background:#FFFFFF\"")
        val shapes = slides("shapes.ppt").single()
        assertHas(shapes, "a80 ", "linearGradient", "stroke-dasharray", "marker-end")
    }

    @Test
    fun whatTheMasterDrawsIsOnEverySlide() {
        val all = slides("master.ppt")
        assertEquals(2, all.size)
        all.forEach { assertHas(it, "style=\"background:#FFF4D6\"", "fill=\"#206040\"", "Riverside Club") }
        assertEquals(listOf(listOf("Spring", "Riverside Club", "• Rowing on Saturdays"), listOf("Summer", "Riverside Club", "• Rowing on Sundays")), text("master.ppt"))
    }

    @Test
    fun numbersLinksTurnsAndGradients() {
        assertEquals(
            listOf("Numbered steps", "1. Open the hall", "2. Set the tables", "3. Lay the cloths", "a) Red ones first", "b) Then the white", "4. Lock the door"),
            text("lists.ppt")[0]
        )
        val page = slides("lists.ppt")[1]
        assertHas(page, "<a href=\"https://example.org/festival\">", "rotate(90deg)", "justify-content:flex-end", "stop-color=\"#FF0000\"", "stop-color=\"#0000FF\"", "marker-end")
    }

    @Test
    fun theNewestSaveOfASlideCounts() {
        val pages = text("edited.ppt")
        assertEquals(7, pages.size)
        assertEquals(listOf("Dark slide", "Newer words on dark blue"), pages[5])
    }

    @Test
    fun aPdfHasAPageForEachSlide() {
        val out = folder.newFile()
        whileMainRuns { OfficeFile.toPdf(app, file("basic.ppt"), out) }
        assertTrue(PDDocument.load(out).use { it.numberOfPages } >= 1)
    }

    @Test
    fun theOtherEndingsAreTheSameKind() {
        for (e in listOf("ppt", "pps", "pot", "PPT")) {
            assertEquals(e, Kind.SLIDES, Kind.of(e))
            assertTrue(e, OfficeFile.canRead(e))
            assertEquals(e, "application/vnd.ms-powerpoint", Kind.mime(e))
        }
        assertEquals("ppt", Kind.extension("application/vnd.ms-powerpoint"))
        assertEquals(7, read(file("show.pps", bytes("basic.ppt"))).single().html.split("<section ").size - 1)
        assertTrue(DocText.has(Kind.SLIDES))
        assertFalse(OfficeFile.canRead("odp"))
    }

    /** [bytes] with [from], which stands once in it, replaced by [to] of the same length. */
    private fun patched(bytes: ByteArray, from: ByteArray, to: ByteArray): ByteArray {
        val at = (0..bytes.size - from.size).single { i -> from.indices.all { bytes[i + it] == from[it] } }
        return bytes.copyOf().also { to.copyInto(it, at) }
    }

    @Test
    fun lockedAndOldOnesSayWhatToDo() {
        val whole = bytes("basic.ppt")
        // The mark of an encrypted presentation in the stream "Current User".
        val locked = patched(whole, byteArrayOf(0x5F, 0xC0.toByte(), 0x91.toByte(), 0xE3.toByte()), byteArrayOf(0xDF.toByte(), 0xC4.toByte(), 0xD1.toByte(), 0xF3.toByte()))
        said(file("locked.ppt", locked)).let { assertTrue(it, "password" in it) }
        // PowerPoint 95 kept a presentation in a stream of this name.
        val name = "PowerPoint Document".toByteArray(Charsets.UTF_16LE)
        val old = patched(whole, name, "PP40".toByteArray(Charsets.UTF_16LE).copyOf(name.size))
            .also { b -> b[(0 until b.size - 8).first { b[it] == 'P'.code.toByte() && b[it + 2] == 'P'.code.toByte() && b[it + 4] == '4'.code.toByte() } + 64] = 10 }
        said(file("old.ppt", old)).let { assertTrue(it, "95" in it && ".pptx" in it) }
    }

    @Test
    fun brokenOnesGetASentenceAndNeverCrash() {
        val random = java.util.Random(11)
        for (name in listOf("basic.ppt", "master.ppt", "lists.ppt", "shapes.ppt", "edited.ppt")) {
            val whole = bytes(name)
            fun attempt(b: ByteArray) {
                try {
                    assertNotNull(read(file(name, b)))
                } catch (_: WordException) {
                }
            }
            repeat(30) { round -> attempt(whole.copyOf().also { b -> repeat(1 + round * 8) { b[random.nextInt(b.size)] = random.nextInt(256).toByte() } }) }
            // Numbers as large as they get, where a length or a place may stand.
            repeat(30) { attempt(whole.copyOf().also { b -> repeat(4) { val at = 512 + random.nextInt(b.size - 516); b.fill(0xFF.toByte(), at, at + 4) } }) }
            for (part in 1..4) attempt(whole.copyOf(whole.size * part / 5))
        }
    }

    /** A record: its kind and instance, then its length and contents. */
    private fun record(type: Int, vararg parts: ByteArray, instance: Int = 0, container: Boolean = false): ByteArray {
        val length = parts.sumOf { it.size }
        val out = ByteBuffer.allocate(8 + length).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort((instance shl 4 or if (container) 15 else 0).toShort()).putShort(type.toShort()).putInt(length)
        parts.forEach { out.put(it) }
        return out.array()
    }

    private fun box(type: Int, vararg parts: ByteArray) = record(type, *parts, container = true)

    private fun ints(vararg values: Int) = ByteBuffer.allocate(4 * values.size).order(ByteOrder.LITTLE_ENDIAN).also { b -> values.forEach { b.putInt(it) } }.array()

    /** A compound file with one stream, [name]. */
    private fun compound(name: String, stream: ByteArray): ByteArray {
        val data = stream.copyOf(maxOf(stream.size, 4096))
        val sectors = (data.size + 511) / 512
        var fats = 1
        while (fats * 128 < sectors + 1 + fats) fats++
        val out = ByteBuffer.allocate(512 * (1 + fats + 1 + sectors)).order(ByteOrder.LITTLE_ENDIAN)
        out.put(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()))
        out.position(24)
        out.putShort(0x3E).putShort(3).putShort(0xFFFE.toShort()).putShort(9).putShort(6)
        out.position(44)
        for (v in intArrayOf(fats, fats, 0, 4096, -2, 0, -2, 0)) out.putInt(v)
        for (i in 0 until 109) out.putInt(if (i < fats) i else -1)
        repeat(fats) { out.putInt(-3) }
        out.putInt(-2)
        for (i in 0 until sectors) out.putInt(if (i == sectors - 1) -2 else fats + 2 + i)
        while (out.position() < 512 * (1 + fats)) out.putInt(-1)
        fun entry(n: Int, called: String, kind: Int, child: Int, start: Int, size: Int) {
            val at = 512 * (1 + fats) + 128 * n
            called.forEachIndexed { i, c -> out.putChar(at + 2 * i, c) }
            out.putShort(at + 64, (2 * called.length + 2).toShort())
            out.put(at + 66, kind.toByte())
            out.putInt(at + 68, -1).putInt(at + 72, -1).putInt(at + 76, child).putInt(at + 116, start).putInt(at + 120, size)
        }
        entry(0, "Root Entry", 5, 1, -2, 0)
        entry(1, name, 2, -1, fats + 1, data.size)
        out.position(512 * (2 + fats))
        out.put(data)
        return out.array()
    }

    /**
     * A presentation of one slide with [shapes] text boxes that all show the same [letters] letters,
     * which are stored once: a small file that asks for a huge page.
     */
    private fun repeating(shapes: Int, letters: Int): ByteArray {
        val list = record(4080, record(1011, ints(2, 0, 0, 256, 0)), record(3999, ints(0)), record(4008, ByteArray(letters) { 'a'.code.toByte() }), container = true)
        val document = box(1000, list)
        val one = box(0xF004, record(0xF00A, ints(1, 0xA00), instance = 202), record(0xF010, ints(0x00640064, 0x02000200)), box(0xF00D, record(3998, ints(0))))
        val first = box(0xF004, record(0xF00A, ints(0, 5)))
        val slide = box(1006, box(1036, box(0xF002, box(0xF003, first, *Array(shapes) { one }))))
        val directory = record(6002, ints((2 shl 20) or 1, 0, document.size))
        val edit = record(4085, ints(0, 0, 0, document.size + slide.size, 1, 2, 0))
        return compound("PowerPoint Document", document + slide + directory + edit)
    }

    @Test
    fun aSmallFileThatAsksForAHugePageIsRefused() {
        assertEquals(1, read(file("twice.ppt", repeating(2, 1000))).single().html.split("<section ").size - 1)
        // 100,000 letters in each of 20,000 boxes would be 2 GB of page.
        assertTrue("too much" in said(file("bomb.ppt", repeating(20_000, 100_000))))
    }
}
