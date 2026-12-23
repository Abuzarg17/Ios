package app.printjet.word

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a shared file is recognised as a Word file, whatever it is called or shared as. */
class WordFileTest {

    private fun temp(bytes: ByteArray): File = File.createTempFile("wordfile", ".bin").apply {
        deleteOnExit()
        writeBytes(bytes)
    }

    private fun zip(vararg entries: Pair<String, String>): File {
        val f = File.createTempFile("wordfile", ".zip").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, text) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return f
    }

    private val ole = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())

    private fun oleWith(stream: String): File =
        temp(ole + ByteArray(1000) + stream.toByteArray(Charsets.UTF_16LE) + ByteArray(200))

    @Test
    fun claimsWordByTypeOrName() {
        assertTrue(WordFile.claims("application/vnd.openxmlformats-officedocument.wordprocessingml.document", null))
        assertTrue(WordFile.claims("application/msword; charset=binary", null))
        assertTrue(WordFile.claims("application/vnd.ms-word.document.macroEnabled.12", null))
        // WhatsApp and some file managers share as a generic type; the name still says Word.
        assertTrue(WordFile.claims("application/octet-stream", "Question paper.DOCX"))
        assertTrue(WordFile.claims(null, "letter.doc"))
        assertFalse(WordFile.claims("image/jpeg", "photo.jpg"))
        assertFalse(WordFile.claims("application/pdf", "form.pdf"))
        assertFalse(WordFile.claims(null, null))
    }

    @Test
    fun pickerTypesKeepOfficeSpelling() {
        assertTrue("application/vnd.ms-word.document.macroEnabled.12" in WordFile.pickerTypes)
        assertTrue(WordFile.mimeTypes.all { it == it.lowercase() })
        assertEquals(5, WordFile.mimeTypes.size)
    }

    @Test
    fun sniffsDocxByItsParts() {
        assertEquals(WordFile.Kind.DOCX, WordFile.sniff(zip("[Content_Types].xml" to "<Types/>", "word/document.xml" to "<w:document/>")))
        // A part named elsewhere, found through the content types.
        assertEquals(
            WordFile.Kind.DOCX,
            WordFile.sniff(zip("[Content_Types].xml" to "<Types><Override PartName=\"/x/main.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>", "x/main.xml" to "<w:document/>"))
        )
    }

    @Test
    fun sniffsOtherZips() {
        assertEquals(WordFile.Kind.ODT, WordFile.sniff(zip("mimetype" to "application/vnd.oasis.opendocument.text", "content.xml" to "<x/>")))
        assertEquals(WordFile.Kind.OTHER, WordFile.sniff(zip("xl/workbook.xml" to "<workbook/>")))
    }

    @Test
    fun sniffsOldAndLockedWordFiles() {
        assertEquals(WordFile.Kind.DOC, WordFile.sniff(oleWith("WordDocument")))
        assertEquals(WordFile.Kind.ENCRYPTED, WordFile.sniff(oleWith("EncryptedPackage")))
        assertEquals(WordFile.Kind.OTHER, WordFile.sniff(oleWith("Workbook")))
    }

    @Test
    fun sniffsTextFormats() {
        assertEquals(WordFile.Kind.RTF, WordFile.sniff(temp("{\\rtf1\\ansi Hello}".toByteArray())))
        assertEquals(WordFile.Kind.HTML, WordFile.sniff(temp(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "\n<HTML><body>Hi</body></HTML>".toByteArray())))
        assertEquals(WordFile.Kind.HTML, WordFile.sniff(temp("<!DOCTYPE html><html></html>".toByteArray())))
        assertEquals(WordFile.Kind.OTHER, WordFile.sniff(temp("%PDF-1.7\n".toByteArray())))
        assertEquals(WordFile.Kind.OTHER, WordFile.sniff(temp(byteArrayOf(1, 2))))
        assertEquals(WordFile.Kind.OTHER, WordFile.sniff(File("/nonexistent/printjet")))
    }

    @Test
    fun refusesOnlyWhatItCantRead() {
        assertNull(WordFile.refusal(WordFile.Kind.DOCX))
        assertNull(WordFile.refusal(WordFile.Kind.HTML))
        assertNull(WordFile.refusal(WordFile.Kind.DOC))
        assertNull(WordFile.refusal(WordFile.Kind.RTF))
        for (k in listOf(WordFile.Kind.ENCRYPTED, WordFile.Kind.ODT, WordFile.Kind.OTHER)) {
            assertNotNull(k.name, WordFile.refusal(k))
        }
        assertTrue(WordFile.refusal(WordFile.Kind.ODT)!!.contains(".docx"))
    }
}
