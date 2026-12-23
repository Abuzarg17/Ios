package app.printjet.ui

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What is in an archive, without unpacking it. */
class DocArchiveTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(name: String, bytes: ByteArray) = File(tmp.root, name).apply { writeBytes(bytes) }

    /** One entry of a TAR as `tar` writes it. */
    private fun entry(name: String, content: ByteArray, type: Char = '0'): ByteArray {
        val head = ByteArray(512)
        fun put(at: Int, text: String) = text.toByteArray().copyInto(head, at)
        put(0, name.take(100))
        put(124, "%011o".format(content.size))
        put(156, "$type")
        put(257, "ustar")
        put(263, "00")
        put(148, "        ")
        put(148, "%06o\u0000 ".format(head.sumOf { it.toInt() and 0xFF }))
        return head + content.copyOf((content.size + 511) / 512 * 512)
    }

    private fun tar() = entry("docs/", ByteArray(0), '5') + entry("docs/letter.pdf", ByteArray(1000)) +
        entry("././@LongLink", "docs/${"n".repeat(150)}.txt\u0000".toByteArray(), 'L') + entry("docs/nnn", ByteArray(3)) + ByteArray(1024)

    private fun gz(bytes: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(bytes) } }.toByteArray()

    @Test
    fun aZipIsListedByPathWithoutFoldersAndWhatMacsAdd() {
        val f = File(tmp.root, "a.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            for (n in listOf("z.txt", "b/", "b/photo.jpg", "__MACOSX/b/._photo.jpg", "b/.DS_Store")) {
                z.putNextEntry(ZipEntry(n))
                if (!n.endsWith("/")) z.write(ByteArray(10))
            }
        }
        val list = Archives.list(f)
        assertEquals(listOf(ArchivedFile("b/photo.jpg", 10), ArchivedFile("z.txt", 10)), list.files)
        assertFalse(list.locked || list.more)
    }

    @Test
    fun aZipWithAPasswordSaysSo() {
        val f = File(tmp.root, "p.zip")
        ZipFile(f, "1234".toCharArray()).use { it.addFile(file("a.txt", ByteArray(5)), ZipParameters().apply { isEncryptFiles = true; encryptionMethod = EncryptionMethod.AES }) }
        assertTrue(Archives.list(f).run { locked && files.single().path == "a.txt" })
    }

    @Test
    fun tarsAreListedPackedOrNot() {
        val expected = listOf(ArchivedFile("docs/letter.pdf", 1000), ArchivedFile("docs/${"n".repeat(150)}.txt", 3))
        assertEquals(expected, Archives.list(file("a.tar", tar())).files)
        assertEquals(expected, Archives.list(file("a.tar.gz", gz(tar()))).files)
        assertEquals("anything else packed is one file", listOf(ArchivedFile("notes.txt", -1)), Archives.list(file("notes.txt.gz", gz("hello".toByteArray()))).files)
    }

    @Test
    fun damagedAndForeignOnesGiveASentence() {
        for (f in listOf(file("d.zip", ByteArray(300) { 7 }), file("d.tar", ByteArray(2000) { 7 }), file("d.gz", ByteArray(300) { 7 }), file("cut.tar", tar().copyOf(900))))
            assertEquals(f.name, "This archive is damaged and can't be opened.", assertThrows(IllegalStateException::class.java) { Archives.list(f) }.message)
        assertEquals("PrintJet can't look into .7z files.", assertThrows(IllegalStateException::class.java) { Archives.list(file("d.7z", ByteArray(3))) }.message)
    }

    @Test
    fun rarsAreListedAndSayWhatIsLocked() {
        fun list(name: String) = Archives.list(File(checkNotNull(javaClass.getResource("/archives/$name")).toURI()))
        val long = "Bills/${"Long ".repeat(25)}name.txt"
        for (name in listOf("rar4.rar", "rar5.rar")) assertEquals(
            name, listOf(".config" to 6L, "Bills/Années/Reçu été.txt" to 5L, long to 4L, "Bills/March.txt" to 5L, "Letter to Mr. Smith" to 4L, "README" to 6L),
            list(name).also { assertFalse(it.locked) }.files.map { it.path to it.size }
        )
        for (name in listOf("rar4-locked.rar", "rar5-locked.rar")) assertEquals(name, true to 2, list(name).run { locked to files.size })
        for (name in listOf("rar4-hidden.rar", "rar5-hidden.rar")) assertEquals(name, true to 0, list(name).run { locked to files.size })
        assertEquals("the same file twice", listOf(5823L, 5823L), list("rar-twice.rar").files.map { it.size })
        assertEquals("a link is no file", listOf("March.txt"), list("rar-slip.rar").files.map { it.path.substringAfterLast('/') })
        assertEquals("This archive is damaged and can't be opened.", assertThrows(IllegalStateException::class.java) { Archives.list(file("d.rar", "Rar!\u001A\u0007\u0000".toByteArray(Charsets.ISO_8859_1))) }.message)
    }
}
