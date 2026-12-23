package app.printjet.zip

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Packing, and unpacking archives made by zip, tar, gzip, rar and Python (in resources/archives). */
class ZipperTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val out get() = File(tmp.root, "out.zip")
    private val into get() = File(tmp.root, "into")

    private val mostMemory = Unpacker.mostMemory

    @After
    fun tearDown() {
        Space.free = { it.usableSpace }
        Unpacker.mostMemory = mostMemory
    }

    private fun file(name: String, text: String = name) = File(tmp.root, name).apply { writeText(text) }

    private fun pack(files: List<Packed>, password: String? = null, onProgress: (Float) -> Unit = {}) = runBlocking { Zipper.pack(files, out, password, onProgress) }

    private fun archive(name: String) = File(checkNotNull(javaClass.getResource("/archives/$name")).toURI())

    private fun unpack(f: File, password: String? = null): List<Unpacked> {
        into.deleteRecursively()
        return runBlocking { Unpacker.unpack(f, f.name, into, password) }
    }

    /** "Bills/March.txt: march" for files, "Bills/" for folders. */
    private fun shown(list: List<Unpacked>) = list.map { u ->
        val f = u.file
        (u.folders + u.name).joinToString("/") + if (f == null) "/" else "${if (f.extension.isEmpty()) "" else ".${f.extension}"}: ${f.readText().trim()}"
    }.toSet()

    @Test
    fun foldersStayAndDoubleNamesGetANumber() {
        val a = file("a.txt")
        val parts = mutableListOf<Float>()
        pack(listOf(Packed("Bills/March.txt", a), Packed("a.txt", a), Packed("A.txt", file("b", "second")), Packed("a.txt", a), Packed("Bills/2026/a", a), Packed("Bills/2026/a", a), Packed("Nothing/", tmp.root))) { parts += it }
        val names = java.util.zip.ZipFile(out).use { z -> z.entries().toList().map { it.name } }
        assertEquals(listOf("Bills/March.txt", "a.txt", "A_1.txt", "a_2.txt", "Bills/2026/a", "Bills/2026/a_1", "Nothing/"), names)
        assertEquals("second", java.util.zip.ZipFile(out).use { z -> z.getInputStream(z.getEntry("A_1.txt")).readBytes().decodeToString() })
        assertEquals(1f, parts.last())
        assertEquals(parts.sorted(), parts)
        System.getenv("PRINTJET_SHOTS")?.let { out.copyTo(File(it, "packed.zip"), true) }
    }

    @Test
    fun aPasswordLocksEveryFile() {
        pack(listOf(Packed("Reçu été.txt", file("a", "ça")), Packed("b.txt", file("b"))), "s3cret!")
        ZipFile(out).use { z -> assertTrue(z.fileHeaders.all { it.isEncrypted }) }
        assertFalse(assertThrows(LockedArchiveException::class.java) { unpack(out) }.wrong)
        assertTrue(assertThrows(LockedArchiveException::class.java) { unpack(out, "nope") }.wrong)
        assertEquals(setOf("Reçu été.txt: ça", "b.txt: b"), shown(unpack(out, "s3cret!")))
        System.getenv("PRINTJET_SHOTS")?.let { out.copyTo(File(it, "locked.zip"), true) }
    }

    @Test
    fun packingNeedsRoomForAllAndFiftyMegabytes() {
        val a = file("a", "12345")
        Space.free = { 5L + 50 * 1024 * 1024 }
        val e = assertThrows(IllegalStateException::class.java) { pack(listOf(Packed("a", a))) }
        assertTrue(e.message!!.contains(Space.MESSAGE))
        assertFalse(out.exists())
        Space.free = { 6L + 50 * 1024 * 1024 }
        pack(listOf(Packed("a", a)))
        assertTrue(out.exists())
    }

    @Test
    fun aFileThatIsGoneOrACancelLeavesNothing() {
        val e = assertThrows(IllegalStateException::class.java) { pack(listOf(Packed("a", file("a")), Packed("b", File(tmp.root, "gone")))) }
        assertTrue(e.message!!.endsWith("."))
        assertFalse(out.exists())
        runBlocking {
            val job = async(Dispatchers.Default) { Zipper.pack(listOf(Packed("a", file("a")), Packed("c", file("c"))), out) { coroutineContext.cancel() } }
            assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
        }
        assertFalse(out.exists())
    }

    @Test
    fun archivesOfOtherProgramsComeOutWithTheirFoldersAndAccents() {
        val long = "Long ".repeat(25) + "name"
        val all = setOf(
            "Bills/", "Bills/March.txt: march", "Bills/Années/", "Bills/Années/Reçu été.txt: été", "Bills/$long.txt: long", "Empty/",
            "README: readme", "config: hidden", "Letter to Mr. Smith: Dear"
        )
        for (name in listOf("infozip.zip", "gnu.tar", "pax.tar.gz", "rar4.rar", "rar5.rar")) assertEquals(name, all, shown(unpack(archive(name))))
        assertEquals(setOf("notes.txt: march"), shown(unpack(archive("notes.txt.gz"))))
        for (name in listOf("cp437.zip", "macos.zip")) assertEquals(name, setOf("Réponse.txt: oui"), shown(unpack(archive(name))))
    }

    @Test
    fun theOldLockOpensToo() {
        assertFalse(assertThrows(LockedArchiveException::class.java) { unpack(archive("zipcrypto.zip")) }.wrong)
        // One wrong password in 256 passes its first check: every one must be told from a broken file.
        for (n in 0 until 600) assertTrue("$n", assertThrows(LockedArchiveException::class.java) { unpack(archive("zipcrypto.zip"), "wrong$n") }.wrong)
        assertEquals(setOf("Bills/March.txt: march", "README: readme"), shown(unpack(archive("zipcrypto.zip"), "secret")))
    }

    @Test
    fun aLockedRarAsksForItsPasswordAlsoWhenTheNamesAreLocked() {
        // With a wrong password the older kind can want any amount of memory; that too must be told from a real lack of it.
        Unpacker.mostMemory = { 64_000_000 }
        for ((name, tries) in listOf("rar4-locked.rar" to 60, "rar4-hidden.rar" to 60, "rar5-locked.rar" to 3, "rar5-hidden.rar" to 3)) {
            assertFalse(name, assertThrows(LockedArchiveException::class.java) { unpack(archive(name)) }.wrong)
            for (n in 0 until tries) assertTrue("$name $n", assertThrows(LockedArchiveException::class.java) { unpack(archive(name), "wrong$n") }.wrong)
            assertEquals(name, setOf("Bills/March.txt: march", "README: readme"), shown(unpack(archive(name), "secret")))
        }
    }

    @Test
    fun aFileInARarThatDependsOnAnotherIsWhole() {
        // In a solid archive a file that isn't wanted is still needed for the next one.
        val solid = unpack(archive("rar-solid.rar"))
        assertEquals(listOf("March", "one"), solid.map { it.name })
        // The same file twice: the archive holds it once. That goes for what a Mac puts beside the files, too, which isn't kept.
        val (one, two) = unpack(archive("rar-twice.rar")).also { assertEquals(2, it.size) }
        assertEquals(solid.last().file!!.readText(), one.file!!.readText())
        assertEquals(one.file!!.readText(), two.file!!.readText())
        assertTrue(assertThrows(IllegalStateException::class.java) { unpack(archive("rar-part2.rar")) }.message!!.contains("one part of an archive"))
        Unpacker.mostMemory = { 500_000 }
        assertTrue(assertThrows(IllegalStateException::class.java) { unpack(archive("rar-solid.rar")) }.message!!.contains("more memory"))
    }

    @Test
    fun noNameLeadsOutOfTheFolder() {
        val got = unpack(archive("slip.zip"))
        assertEquals(setOf("evil.txt: x", "etc/passwd: x", "C/Windows/win.ini: x", "a/b.txt: x", "dir/"), shown(got))
        for (u in got) u.file?.let { assertTrue(it.canonicalPath.startsWith(into.canonicalPath + "/")) }
        assertEquals("a link isn't followed", setOf("out/Bills/March.txt: march"), shown(unpack(archive("rar-slip.rar"))))
        assertEquals("only the archive's folder was written to", setOf("into"), tmp.root.list()!!.toSet())
    }

    @Test
    fun whatIsNotAnArchiveOrAnotherKindIsNamed() {
        fun problem(f: File) = assertThrows(IllegalStateException::class.java) { unpack(f) }.message!!
        assertTrue(problem(File(tmp.root, "a.rar").apply { writeBytes("Rar!\u001A\u0007\u0001".toByteArray(Charsets.ISO_8859_1)) }).contains("damaged"))
        assertTrue(problem(File(tmp.root, "a.7z").apply { writeBytes("7z\u00BC\u00AF\u0027\u001C".toByteArray(Charsets.ISO_8859_1)) }).startsWith("7z"))
        assertTrue(problem(file("a.zip", "no archive at all")).contains("isn't an archive"))
        assertTrue(problem(File(tmp.root, "empty.zip").apply { writeBytes(ByteArray(0)) }).contains("isn't an archive"))
        for (name in listOf("infozip.zip", "gnu.tar", "pax.tar.gz", "notes.txt.gz", "rar4.rar", "rar5.rar")) {
            val whole = archive(name).readBytes()
            val cut = File(tmp.root, "cut-$name").apply { writeBytes(whole.copyOf(if (name == "gnu.tar") 1500 else whole.size * 2 / 3)) }
            assertTrue(name, problem(cut).contains("damaged"))
        }
    }

    @Test
    fun unpackingNeedsRoomBeforeAndForEachFile() {
        Space.free = { archive("infozip.zip").length() + 50L * 1024 * 1024 }
        assertTrue(assertThrows(IllegalStateException::class.java) { unpack(archive("infozip.zip")) }.message!!.contains(Space.MESSAGE))
        // Enough for the archive, not for the large file in it.
        val large = File(tmp.root, "large").also { f -> RandomAccessFile(f, "rw").use { it.setLength(30_000_000) } }
        Space.free = { 90_000_000 }
        pack(listOf(Packed("large", large)))
        Space.free = { 80_000_000 }
        assertTrue(assertThrows(IllegalStateException::class.java) { unpack(out) }.message!!.contains(Space.MESSAGE))
    }

    @Test
    fun anArchiveMadeToFillThePhoneIsStopped() {
        val bomb = File(tmp.root, "bomb.gz")
        GZIPOutputStream(bomb.outputStream()).use { o -> ByteArray(1_000_000).let { zeros -> repeat(520) { o.write(zeros) } } }
        assertTrue(bomb.length() < 1_000_000)
        assertTrue(assertThrows(IllegalStateException::class.java) { unpack(bomb) }.message!!.contains("fill the phone"))
        assertTrue("stopped in time", into.walk().filter { it.isFile }.sumOf { it.length() } <= 500_100_000)
    }
}
