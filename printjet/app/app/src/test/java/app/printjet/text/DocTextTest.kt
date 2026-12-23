package app.printjet.text

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

/** The text of every kind of document, and that a page is only recognized when it has none of its own. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DocTextTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val seen = mutableListOf<OcrScript>()

    @Before
    fun read() {
        PdfTools.init(app)
        DocText.reader = object : TextReader {
            override fun read(picture: Bitmap, script: OcrScript): PageText {
                seen += script
                return PageText(picture.width, picture.height, listOf(TextLine("from a picture", 0f, 0f, 10f, 10f), TextLine("line two", 0f, 20f, 10f, 10f)))
            }
        }
    }

    @After
    fun after() {
        DocText.reader = TextReader.MlKit
    }

    private fun pdf(vararg pages: String, password: String? = null) = File(tmp.root, "a.pdf").also { f ->
        PDDocument().use { d ->
            for (text in pages) {
                val page = PDPage()
                d.addPage(page)
                if (text.isNotEmpty()) PDPageContentStream(d, page).use {
                    it.beginText()
                    it.setFont(PDType1Font.HELVETICA, 12f)
                    it.newLineAtOffset(72f, 700f)
                    it.showText(text)
                    it.endText()
                }
            }
            password?.let { d.protect(StandardProtectionPolicy(it, it, AccessPermission())) }
            d.save(f)
        }
    }

    @Test
    fun aPdfGivesItsOwnTextAndOnlyPagesWithoutAreRecognized() = runBlocking {
        val steps = mutableListOf<Pair<Int, Int>>()
        val text = DocText.read(app, pdf("The first page has text", "", "And the third one too"), OcrScript.JAPANESE) { a, b -> steps += a to b }
        assertEquals(listOf("The first page has text", "from a picture\nline two", "And the third one too"), text)
        assertEquals("one page, in the script asked for", listOf(OcrScript.JAPANESE), seen)
        assertEquals(1 to 1, steps.last())
        assertEquals(1, DocText.read(app, pdf("One long enough", "Two long enough"), most = 1).size)
    }

    @Test
    fun aLockedPdfSaysSo() {
        val file = pdf("Secret", password = "1234")
        assertThrows(LockedPdfException::class.java) { runBlocking { DocText.read(app, file) } }
    }

    @Test
    fun picturesTextFilesAndWord() = runBlocking {
        val picture = File(tmp.root, "a.png")
        val b = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).also { Canvas(it).drawColor(Color.WHITE) }
        picture.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertEquals(listOf("from a picture\nline two"), DocText.read(app, picture))

        assertEquals(listOf("Grüße\nzwei"), DocText.read(app, File(tmp.root, "a.txt").apply { writeText("Grüße\r\nzwei") }))
        assertEquals("an old Windows file", listOf("Grüße"), DocText.read(app, File(tmp.root, "b.txt").apply { writeBytes("Grüße".toByteArray(charset("windows-1252"))) }))

        val word = File(tmp.root, "a.docx")
        ZipOutputStream(word.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("word/document.xml"))
            z.write("""<w:document xmlns:w="x"><w:body><w:p><w:r><w:t>Dear </w:t></w:r><w:r><w:t>Ann &amp; Bo</w:t></w:r></w:p><w:p><w:r><w:t>Yours</w:t></w:r></w:p></w:body></w:document>""".toByteArray())
        }
        assertEquals(listOf("Dear Ann & Bo\nYours"), DocText.read(app, word))
    }

    @Test
    fun olderWordFilesGiveTheirTextToo() = runBlocking {
        val rtf = File(tmp.root, "a.rtf").apply { writeText("{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0 Arial;}}Dear Ann & Bo\\par Yours\\par}") }
        assertEquals(listOf("Dear Ann & Bo\nYours"), DocText.read(app, rtf))
        val page = File(tmp.root, "b.doc").apply {
            writeText("<html><head><title>T</title></head><body><p>Hello <b>you</b></p><table><tr><td>Rent</td><td>900</td></tr></table></body></html>")
        }
        assertEquals("a web page under Word's name", listOf("Hello you\nRent\n900"), DocText.read(app, page))
        val old = File(tmp.root, "c.doc")
        old.writeBytes(DocTextTest::class.java.getResourceAsStream("/office/letter.doc")!!.readBytes())
        val text = DocText.read(app, old).single()
        assertTrue(text, "Paper\t12\t1,250.00" in text && "Colour: green (please choose)" in text)
    }

    @Test
    fun aWordFileThatCantBeReadSaysWhy() {
        val open = File(tmp.root, "a.odt")
        ZipOutputStream(open.outputStream()).use { z ->
            for ((name, text) in listOf("mimetype" to "application/vnd.oasis.opendocument.text", "content.xml" to "<x/>")) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
            }
        }
        val why = assertThrows(IllegalStateException::class.java) { runBlocking { DocText.read(app, open) } }.message.orEmpty()
        assertTrue(why, why.startsWith("This is an OpenDocument file"))
    }

    @Test
    fun theTextOfADocumentIsKeptUntilItsFileChanges() = runBlocking {
        val library = Library(File(tmp.root, "library"))
        val doc = library.add(pdf(""))
        assertNull(DocText.known(library, doc))
        assertEquals(listOf("from a picture\nline two"), DocText.of(app, library, doc))
        assertEquals(listOf("from a picture\nline two"), DocText.of(app, library, doc))
        assertEquals("read once", 1, seen.size)
        assertEquals("a copy brings its text", DocText.known(library, doc), DocText.known(library, library.copy(listOf(doc.id), null).single()))
        val changed = library.replace(doc.id, pdf("Now it has a text of its own"))!!
        assertNull(DocText.known(library, changed))
        assertEquals(listOf("Now it has a text of its own"), DocText.of(app, library, changed))
    }
}
