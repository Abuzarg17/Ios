package app.printjet.pdftools

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.whileTaken
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.pages.EditPage
import app.printjet.pages.NumberFormat
import app.printjet.pages.Numbering
import app.printjet.pages.PageFile
import app.printjet.pages.PagesEdit
import app.printjet.scan.PageText
import app.printjet.scan.ScanImaging
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Picking files (locked and broken ones too), ordering, splitting, and what is left behind. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PdfToolsModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var model: PdfToolsModel
    private val copies get() = File(app.cacheDir, "pdftools").listFiles().orEmpty().toList()

    @Before
    fun setUp() {
        PdfTools.init(app)
        model = PdfToolsModel(app)
    }

    private fun pdf(name: String, pages: Int, password: String? = null): Uri {
        val f = File(tmp.root, "$name.pdf")
        PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) }
        if (password != null) {
            val open = File(tmp.root, "$name-open.pdf")
            f.renameTo(open)
            PdfTools.protect(open, f, password)
        }
        return Uri.fromFile(f)
    }

    private fun waitFor(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun add(vararg uris: Uri, single: Boolean = false) {
        model.add(uris.toList(), single)
        waitFor { model.busy.value == null }
    }

    private fun <T> await(block: suspend () -> T): T = runBlocking {
        val job = async(Dispatchers.Default) { runCatching { block() } }
        waitFor { job.isCompleted }
        job.await().getOrThrow()
    }

    private fun count(f: File, password: String = "") = PDDocument.load(f, password).use { it.numberOfPages }

    @Test
    fun filesMergeInTheOrderShownAndTheOriginalsStay() {
        val a = pdf("a", 1)
        val b = pdf("b", 2)
        add(a, b)
        assertEquals(listOf("a", "b"), model.files.value.map { it.name })
        model.move(model.files.value[1], -1)
        model.move(model.files.value[0], -1) // already at the top
        assertEquals(listOf("b", "a"), model.files.value.map { it.name })
        val out = await { model.make(PdfTask.MERGE) }.single()
        assertEquals("b (merged).pdf", out.name)
        assertEquals(3, count(out))
        assertTrue(File(a.path!!).exists() && File(b.path!!).exists())
        assertNull(model.busy.value)
    }

    @Test
    fun lockedFilesAskOneAfterTheOtherAndBrokenOnesAreNamed() {
        val broken = File(tmp.root, "broken.pdf").apply { writeText("not a pdf") }
        add(pdf("one", 1, "first"), Uri.fromFile(broken), pdf("two", 1, "second"), pdf("open", 1))
        assertEquals("one", model.locked.value?.name)
        assertTrue(model.message.value!!.contains("broken"))
        assertEquals(listOf("open"), model.files.value.map { it.name })

        model.unlock("nope")
        waitFor { model.busy.value == null }
        assertTrue(model.locked.value!!.wrong)
        model.unlock("first")
        waitFor { model.busy.value == null }
        assertEquals("two", model.locked.value?.name)
        assertFalse(model.locked.value!!.wrong)
        model.skipLocked()
        assertNull(model.locked.value)
        assertEquals(listOf("open", "one"), model.files.value.map { it.name })
        assertEquals(listOf(false, true), model.files.value.map { it.hadPassword })
    }

    @Test
    fun choosingAnotherFileStartsOverAndLeavingDeletesTheCopies() {
        add(pdf("a", 3), single = true)
        model.split.value = model.split.value.tap(1)
        add(pdf("b", 2), single = true)
        assertEquals(listOf("b"), model.files.value.map { it.name })
        assertEquals(SplitChoice(), model.split.value)
        assertEquals(1, copies.size)
        model.close()
        waitFor { model.files.value.isEmpty() && copies.isEmpty() }
    }

    @Test
    fun leavingOneToolForAnotherWithAFileKeepsThatFile() {
        // Sign, then straight to Watermark with a file: the same model is closed and opened at once.
        repeat(20) { n ->
            add(pdf("old$n", 1), single = true)
            model.close()
            model.open(listOf(pdf("new$n", 1)))
            waitFor { model.busy.value == null }
            assertEquals(listOf("new$n"), model.files.value.map { it.name })
            assertTrue("the copy is there", model.files.value.single().file.isFile)
        }
        // The same while the old file is still being opened.
        // Held: on a slow machine the disk can be done before add() is back.
        Dispatchers.IO.whileTaken {
            model.add(listOf(pdf("slow", 1)), single = true)
            model.close()
            assertNull(model.busy.value)
            model.open(listOf(pdf("next", 1)))
            assertEquals("Opening", model.busy.value)
        }
        waitFor { model.busy.value == null }
        assertEquals(listOf("next"), model.files.value.map { it.name })
        assertTrue(model.files.value.single().file.isFile)
    }

    @Test
    fun splittingByPagesRangesAndEveryPage() {
        add(pdf("f", 5), single = true)
        assertThrows(IllegalStateException::class.java) { await { model.make(PdfTask.SPLIT) } }
        assertNull(model.busy.value)

        val picked = SplitChoice().tap(0).tap(2).tap(4).tap(4)
        assertEquals(listOf(listOf(0, 2)), picked.groups(5))
        assertEquals(listOf(listOf(0), listOf(2)), picked.copy(separate = true).groups(5))
        model.split.value = picked
        assertEquals(listOf("f 2 pages.pdf"), await { model.make(PdfTask.SPLIT) }.map { it.name })

        val ranges = SplitChoice(SplitBy.RANGES)
        assertTrue(ranges.groups(5).isEmpty())
        assertEquals(ranges, ranges.tap(0))
        model.split.value = ranges.tap(1).tap(3)
        val made = await { model.make(PdfTask.SPLIT) }
        assertEquals(listOf("f page 1.pdf", "f pages 2-3.pdf", "f pages 4-5.pdf"), made.map { it.name })
        assertEquals(listOf(1, 2, 2), made.map { count(it) })

        model.split.value = SplitChoice(SplitBy.EACH)
        assertEquals(5, await { model.make(PdfTask.SPLIT) }.size)
    }

    @Test
    fun pageNumbersAreRightInTheNewFiles() {
        fun texts(f: File) = PDDocument.load(f).use { d -> (1..d.numberOfPages).map { n -> PDFTextStripper().apply { startPage = n; endPage = n }.getText(d).trim() } }
        // As the Pages tool puts them on.
        val bare = File(pdf("Bare", 3).path!!)
        val pages = PageFile.read(bare).parts.mapIndexed { i, part -> EditPage(i.toLong(), part) }
        val book = File(tmp.root, "Book.pdf").also { PageFile.write(app, PagesEdit(bare, pages, Numbering(NumberFormat.OF)), it) }
        add(Uri.fromFile(book), single = true)
        model.split.value = SplitChoice().tap(1).tap(2)
        // Twice: the file that is worked on keeps its own.
        repeat(2) { assertEquals(listOf("Page 1 of 2", "Page 2 of 2"), texts(await { model.make(PdfTask.SPLIT) }.single())) }
        add(pdf("Letter", 1))
        assertEquals(listOf("Page 1 of 4", "Page 2 of 4", "Page 3 of 4", "Page 4 of 4"), texts(await { model.make(PdfTask.MERGE) }.single()))
    }

    @Test
    fun choosingNoPagesMeansEveryPageOnceTheUserHasSaidSo() {
        assertTrue(SplitChoice().isEveryPage(2))
        assertFalse("one page: nothing to split", SplitChoice().isEveryPage(1))
        assertFalse(SplitChoice().tap(0).isEveryPage(2))
        assertFalse(SplitChoice(SplitBy.RANGES).isEveryPage(2))
        assertTrue("not before", SplitChoice().groups(2).isEmpty())
    }

    @Test
    fun aKnownPasswordIsChangedOrTakenAway() {
        add(pdf("Bill", 2, "first"), single = true)
        model.unlock("first")
        waitFor { model.busy.value == null }
        assertTrue(model.files.value.single().hadPassword)

        model.password.value = "second"
        val changed = await { model.make(PdfTask.PROTECT) }.single()
        assertEquals("Bill (locked).pdf", changed.name)
        assertThrows(Exception::class.java) { count(changed, "first") }
        assertEquals(2, count(changed, "second"))

        model.unprotect.value = true
        val open = await { model.make(PdfTask.PROTECT) }.single()
        assertEquals("Bill (unlocked).pdf", open.name)
        PDDocument.load(open).use { assertFalse(it.isEncrypted); assertEquals(2, it.numberOfPages) }

        add(pdf("Other", 1), single = true)
        assertEquals("the password was for the other file", listOf("", "", false), listOf(model.password.value, model.again.value, model.unprotect.value))
    }

    @Test
    fun aNameTooLongForAFileOrWithASlashStillWorks() {
        val long = listOf(PdfFile("ä".repeat(125), File("x"), 9), PdfFile("b", File("y"), 1))
        for (n in listOf(PdfToolsModel.names(PdfTask.MERGE, long, SplitChoice()).single(), PdfToolsModel.names(PdfTask.SPLIT, long, SplitChoice(picked = (0..7).toSet())).single()))
            assertTrue("$n.pdf".toByteArray().size <= 255)
        assertEquals("3 4 (merged)", PdfToolsModel.names(PdfTask.MERGE, listOf(PdfFile("3/4", File("x"), 1)), SplitChoice()).single())
    }

    @Test
    fun splittingStopsBetweenTwoFiles() {
        val from = File(pdf("f", 3).path!!)
        val out = (0..2).map { File(tmp.root, "out$it.pdf") }
        var n = 0
        assertThrows(IllegalStateException::class.java) { PdfTools.extract(from, listOf(listOf(0), listOf(1), listOf(2)), out) { check(n++ < 1) } }
        assertEquals(listOf(true, false, false), out.map { it.exists() })
    }

    @Test
    fun aFileOfThreeHundredPagesBecomesThreeHundredFiles() {
        add(pdf("Book", 300), single = true)
        assertFalse(model.unsaved(PdfTask.SPLIT))
        model.choose { SplitChoice(SplitBy.EACH) }
        assertTrue(model.unsaved(PdfTask.SPLIT))
        val made = await { model.make(PdfTask.SPLIT) }
        assertEquals(300, made.distinctBy { it.name }.size)
        assertEquals("Book page 300.pdf", made.last().name)
        assertEquals(1, count(made.last()))
        assertTrue("made, but kept nowhere yet", model.unsaved(PdfTask.SPLIT))
        model.saved()
        assertFalse(model.unsaved(PdfTask.SPLIT))
        model.choose { it.picking(300).tap(0) }
        assertTrue("another choice", model.unsaved(PdfTask.SPLIT))
    }

    @Test
    fun onlyWhatWouldBeLostCountsAsUnsaved() {
        add(pdf("a", 3), single = true)
        model.choose { it.tap(1) }
        assertTrue(model.unsaved(PdfTask.SPLIT))
        model.choose { it.tap(1) }
        assertFalse("ticked and unticked again", model.unsaved(PdfTask.SPLIT))
        assertFalse("one file", model.unsaved(PdfTask.MERGE))
        add(pdf("b", 1))
        assertTrue("files gathered", model.unsaved(PdfTask.MERGE))
        await { model.make(PdfTask.MERGE) }
        model.saved()
        assertFalse(model.unsaved(PdfTask.MERGE))
        model.move(model.files.value[0], 1)
        assertTrue("another order", model.unsaved(PdfTask.MERGE))
        model.files.value.forEach(model::remove)
        assertFalse(model.unsaved(PdfTask.MERGE))
    }

    @Test
    fun onlyNewFilesWithEveryPageMakeTheOriginalUnneeded() {
        val some = SplitChoice().tap(0).tap(2)
        assertFalse(some.holdsAll(3))
        assertFalse(some.copy(separate = true).holdsAll(3))
        assertTrue(some.tap(1).holdsAll(3))
        assertTrue(some.copy(by = SplitBy.RANGES, cuts = setOf(1)).holdsAll(3))
        assertTrue(SplitChoice(SplitBy.EACH).holdsAll(3))
    }

    @Test
    fun aDamagedFileDoesntTakeThePlaceOfTheOneThatIsOpen() {
        add(pdf("good", 3), single = true)
        model.choose { it.tap(1) }
        add(Uri.fromFile(File(tmp.root, "bad.pdf").apply { writeText("no pdf") }), single = true)
        assertTrue(model.message.value!!.startsWith("bad can't be read"))
        assertEquals(listOf("good"), model.files.value.map { it.name })
        assertEquals(setOf(1), model.split.value.picked)
        assertTrue(model.files.value.single().file.isFile)
        // Nor does one whose password isn't known.
        add(pdf("locked", 1, "secret"), single = true)
        model.skipLocked()
        assertEquals(listOf("good"), model.files.value.map { it.name })
        add(pdf("locked", 1, "secret"), single = true)
        model.unlock("secret")
        waitFor { model.busy.value == null }
        assertEquals(listOf("locked"), model.files.value.map { it.name })
        assertTrue(model.split.value.picked.isEmpty())
        assertEquals("only its own copy is left", 1, copies.size)
    }

    @Test
    fun afterLeavingNothingIsSaidAboutAFileThatFailsThen() {
        val uri = Uri.parse("content://org.example.slow/1")
        val reading = CountDownLatch(1)
        val go = CountDownLatch(1)
        shadowOf(app.contentResolver).registerInputStream(uri, object : InputStream() {
            override fun read(): Int {
                reading.countDown()
                go.await()
                throw IOException("gone")
            }
        })
        model.add(listOf(uri), single = true)
        waitFor { reading.count == 0L }
        model.close()
        go.countDown()
        model.open(listOf(pdf("next", 1)))
        waitFor { model.busy.value == null }
        assertEquals(listOf("next"), model.files.value.map { it.name })
        assertNull(model.message.value)
    }

    @Test
    fun aLongNameKeepsWhatTellsTheNewFilesApart() {
        val long = listOf(PdfFile("\u5408".repeat(80), File("x"), 3), PdfFile("b", File("y"), 1))
        val names = PdfToolsModel.names(PdfTask.SPLIT, long, SplitChoice(SplitBy.EACH))
        assertEquals(listOf("page 1", "page 2", "page 3"), names.map { it.substringAfter(' ') })
        // My files cuts it once more, and finds nothing to cut.
        assertEquals(names, names.map { Library.clean(it) })
        assertTrue(PdfToolsModel.names(PdfTask.MERGE, long, SplitChoice()).single().endsWith(" (merged)"))
    }

    @Test
    fun aScansPasswordLocksWhatIsSavedButNotWhatIsPrinted() {
        val doc = DocScanModel(app)
        doc.pages.clear()
        doc.reader = TextReader { p, _ -> PageText(p.width, p.height, emptyList()) }
        val picture = doc.pages.newFile()
        FileOutputStream(picture).use { Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ScanImaging.addPicture(doc.pages, picture, 0)
        doc.setPassword("secret1")

        val saved = await { doc.buildPdf(searchable = true) }
        assertThrows(LockedPdfException::class.java) { PdfTools.unlock(saved, File(tmp.root, "u.pdf")) }
        assertEquals(1, count(saved, "secret1"))
        assertEquals("no open copy next to it", listOf(saved.name), saved.parentFile!!.list()!!.toList())
        assertTrue(app.noBackupFilesDir.list().orEmpty().none { it.startsWith("open") })

        assertEquals(1, count(await { doc.buildPdf() }))
        doc.clear()
        assertNull("the password goes with the pages", doc.password.value)
        assertNotNull(saved)
    }
}
