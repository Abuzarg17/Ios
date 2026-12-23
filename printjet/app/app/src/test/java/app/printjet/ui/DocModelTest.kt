package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pages.EditPage
import app.printjet.pages.NumberFormat
import app.printjet.pages.Numbering
import app.printjet.pages.PageFile
import app.printjet.pages.PagesEdit
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageStore
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.text.DocText
import app.printjet.word.HtmlPdf
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowToast

/** An open document: showing it, its password, and what is done with some of its pages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DocModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library.of(app) }
    private val model by lazy { DocModel(app) }

    @Before
    fun pdfBox() = PdfTools.init(app)

    @After
    fun after() {
        model.close()
        DocText.reader = TextReader.MlKit
    }

    /** A PDF whose pages say "Page 1", "Page 2"… */
    private fun pdf(name: String, pages: IntRange, password: String? = null, mayCopy: Boolean = true) = File(tmp.root, "$name.pdf").also { f ->
        PDDocument().use { d ->
            for (n in pages) PDPage().also(d::addPage).let { p ->
                PDPageContentStream(d, p).use {
                    it.beginText()
                    it.setFont(PDType1Font.HELVETICA, 30f)
                    it.newLineAtOffset(100f, 600f)
                    it.showText("Page $n of the made-up report")
                    it.endText()
                }
            }
            if (password != null || !mayCopy) d.protect(StandardProtectionPolicy("owner", password.orEmpty(), AccessPermission().apply { setCanExtractContent(mayCopy); setCanPrint(mayCopy) }))
            d.save(f)
        }
    }

    private fun numbers(doc: Doc): List<Int> = PDDocument.load(library.fileOf(doc)).use { d ->
        Regex("Page (\\d+)").findAll(PDFTextStripper().getText(d)).map { it.groupValues[1].toInt() }.toList()
    }

    private fun keep(f: File, folder: String? = null, side: File? = null) = runBlocking { library.add(f, folder = folder, side = side) }
    private fun now(doc: Doc) = library.tree[doc.id]!!

    private fun until(what: String = "it", done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            check(System.currentTimeMillis() < end) { "waited for $what; view ${model.view.value}, note ${model.note.value?.text}" }
            Thread.sleep(5)
        }
    }

    private fun pages() = (model.view.value as? DocView.Pages)?.pages
    private fun open(doc: Doc) {
        model.show(doc)
        until("the pages") { pages() != null }
    }

    /** A scan of [count] pages: what it has beside its PDF. */
    private fun scan(count: Int) = File(tmp.root, "side").also { side ->
        val store = PageStore(File(side, Library.SCAN))
        repeat(count) { n -> store.add(store.newFile().apply { writeText("picture ${n + 1}") }) }
    }

    private fun pictures(doc: Doc) = PageStore(File(library.side(doc), Library.SCAN)).pages.value.map { it.file.readText() }

    @Test
    fun deletedPagesComeBackWithUndoAndAScanStaysOne() {
        val doc = keep(pdf("Report", 1..4), side = scan(4))
        assertTrue(doc.scanned)
        open(doc)
        assertTrue(model.keepsScan(doc))
        model.picked = setOf(1, 2)
        model.delete(doc, setOf(1, 2))
        until { model.note.value != null }
        assertEquals("2 pages deleted.", model.note.value?.text)
        assertEquals(listOf(1, 4), numbers(now(doc)))
        assertTrue(now(doc).scanned)
        assertEquals(listOf("picture 1", "picture 4"), pictures(now(doc)))
        assertEquals("the selection goes on, with nothing ticked", emptySet<Int>(), model.picked)
        assertEquals(2, pages()?.count)

        model.note.value!!.run()
        until("Undo") { numbers(now(doc)).size == 4 && model.busy.value == null }
        assertEquals(4, pictures(now(doc)).size)
    }

    @Test
    fun aNewFileIsShownOnTheSamePage() {
        val doc = keep(pdf("Report", 1..5))
        open(doc)
        model.page = 3
        val before = pages()
        runBlocking { library.replace(doc.id, pdf("Longer", 1..6)) }
        model.show(now(doc))
        until("the new pages") { pages() !== before }
        assertEquals(6, pages()?.count)
        assertEquals(3, model.page)
        // A shorter one: the last page.
        runBlocking { library.replace(doc.id, pdf("Short", 1..2)) }
        model.show(now(doc))
        until("the short one") { pages()?.count == 2 }
        assertEquals(1, model.page)
    }

    @Test
    fun pagesMoveToTheEndOfAnotherDocument() {
        val from = keep(pdf("From", 1..3))
        val to = keep(pdf("To", 7..8))
        open(from)
        model.send(from, listOf(0, 2), PageTarget.Into(to), move = true) { error("not empty") }
        until { model.note.value != null }
        assertEquals("2 pages moved to “To”.", model.note.value?.text)
        assertEquals(listOf(7, 8, 1, 3), numbers(now(to)))
        assertEquals(listOf(2), numbers(now(from)))
    }

    @Test
    fun movingAllPagesPutsTheEmptyDocumentIntoTheBin() {
        val from = keep(pdf("From", 1..2))
        val to = keep(pdf("To", 7..7))
        open(from)
        var left = false
        model.send(from, listOf(0, 1), PageTarget.Into(to), move = true) { left = true }
        until { left }
        assertEquals(listOf(7, 1, 2), numbers(now(to)))
        assertNotNull(now(from).binned)
    }

    @Test
    fun aTargetWithAPasswordIsLeftAloneAndNothingIsLost() {
        val from = keep(pdf("From", 1..3))
        val to = keep(pdf("To", 7..8, password = "1234"))
        open(from)
        model.send(from, listOf(0), PageTarget.Into(to), move = true) {}
        until { model.note.value != null }
        assertEquals("“To” has a password. Remove it first, or choose another document.", model.note.value?.text)
        assertEquals(listOf(1, 2, 3), numbers(now(from)))
    }

    @Test
    fun copiedPagesBecomeANewDocumentInTheChosenFolder() {
        val folder = runBlocking { library.addFolder("Letters") }
        val doc = keep(pdf("Report", 1..5))
        open(doc)
        model.send(doc, listOf(1, 2, 3), PageTarget.New(folder.id), move = false) {}
        until { model.note.value != null }
        val made = library.tree.children(folder.id).single()
        assertEquals("Report, pages 2-4", made.name)
        assertEquals(listOf(2, 3, 4), numbers(made))
        assertEquals(5, numbers(now(doc)).size)
    }

    @Test
    fun pagesAreSplitOffTogetherOrOneByOne() {
        val doc = keep(pdf("Report", 1..3), side = scan(3))
        open(doc)
        model.splitOff(doc, listOf(0, 1, 2), separately = true) {}
        until { model.note.value != null }
        assertEquals("3 new documents.", model.note.value?.text)
        val made = library.docs.value.filter { it.name.startsWith("Report, page ") }.sortedBy { it.name }
        assertEquals(listOf(listOf(1), listOf(2), listOf(3)), made.map(::numbers))
        assertEquals("picture 2", pictures(made[1]).single())
        assertEquals("the document stays", 3, numbers(now(doc)).size)

        model.said(model.note.value!!)
        var opened: Doc? = null
        model.splitOff(doc, listOf(0, 2), separately = false) { opened = it }
        until { model.note.value != null }
        model.note.value!!.run()
        assertEquals("Report, 2 pages", opened?.name)
        assertEquals(listOf(1, 3), numbers(opened!!))
    }

    /** A document with PrintJet's own numbers on its pages. */
    private fun numbered(name: String, pages: IntRange, numbering: Numbering = Numbering()): Doc {
        val bare = pdf("$name bare", pages)
        val parts = PageFile.read(bare).parts.mapIndexed { i, part -> EditPage(i.toLong(), part) }
        return keep(File(tmp.root, "$name.pdf").also { PageFile.write(app, PagesEdit(bare, parts, numbering), it) })
    }

    /** What stands lowest on each page. */
    private fun ends(f: File) = PDDocument.load(f).use { d ->
        (1..d.numberOfPages).map { n -> PDFTextStripper().apply { sortByPosition = true; startPage = n; endPage = n }.getText(d).trim().lines().last().trim() }
    }
    private fun ends(of: Doc) = ends(library.fileOf(of))

    @Test
    fun theNumbersOfPagesThatAreSplitOffBeginAnew() {
        val doc = numbered("Report", 1..3)
        assertEquals(listOf("1", "2", "3"), ends(doc))
        open(doc)
        model.splitOff(doc, listOf(1, 2), separately = false) {}
        until { model.note.value != null }
        val made = library.docs.value.single { it.name == "Report, pages 2-3" }
        assertEquals(listOf(2, 3), numbers(made))
        assertEquals(listOf("1", "2"), ends(made))
        assertEquals("the document stays as it is", listOf("1", "2", "3"), ends(now(doc)))

        // The same for those that are shared or copied into a new document.
        var shared: File? = null
        model.file(doc, listOf(1, 2)) { shared = it }
        until { shared != null }
        assertEquals(listOf("1", "2"), ends(shared!!))
        model.said(model.note.value!!)
        model.send(doc, listOf(2), PageTarget.New(null), move = false) {}
        until { model.note.value != null }
        assertEquals(listOf("1"), ends(library.docs.value.single { it.name == "Report, page 3" }))
    }

    @Test
    fun pagesThatComeToADocumentGetItsNumbers() {
        val from = numbered("From", 1..3, Numbering(NumberFormat.OF))
        assertEquals(listOf("Page 1 of 3", "Page 2 of 3", "Page 3 of 3"), ends(from))
        val to = numbered("To", 7..8)
        open(from)
        model.send(from, listOf(0, 2), PageTarget.Into(to), move = true) { error("not empty") }
        until { model.note.value != null }
        assertEquals(listOf("1", "2", "3", "4"), ends(now(to)))
        assertEquals(listOf("Page 1 of 1"), ends(now(from)))

        // A document without numbers doesn't get any from them.
        val bare = keep(pdf("Bare", 5..5))
        model.said(model.note.value!!)
        model.send(now(from), listOf(0), PageTarget.Into(bare), move = false) {}
        until { model.note.value != null }
        assertEquals(listOf("Page 5 of the made-up report", "Page 2 of the made-up report"), ends(now(bare)))
    }

    @Test
    fun aPasswordIsAskedAndItsCopyGoesWithTheDocument() {
        val doc = keep(pdf("Secret", 1..3, password = "1234"))
        model.show(doc)
        until { model.locked.value != null }
        assertFalse(model.locked.value!!.wrong)
        model.unlock(doc, "4321")
        until { model.locked.value?.wrong == true }
        model.unlock(doc, "1234")
        until { pages() != null }
        assertNull(model.locked.value)
        assertTrue(model.hadPassword)
        fun copies() = File(app.cacheDir, "viewer").walk().filter { it.isFile }.toList()
        assertEquals(1, copies().size)

        model.delete(doc, setOf(0))
        until { model.note.value != null }
        assertEquals(listOf(2, 3), numbers(now(doc)))
        model.close()
        until("the copy to go") { copies().isEmpty() }
    }

    @Test
    fun theOwnersBansHold() {
        val doc = keep(pdf("Protected", 1..2, password = "1234", mayCopy = false))
        model.show(doc)
        until { model.locked.value != null }
        model.unlock(doc, "1234")
        until { pages() != null }
        model.print(doc) { error("printed") }
        assertEquals("The owner of this PDF doesn't allow printing it.", model.note.value?.text)
        model.said(model.note.value!!)
        model.mark(doc, 0, Offset(120f, 190f), 5f)
        until { model.note.value != null }
        assertEquals(DocWords.NO_COPY, model.note.value?.text)
        assertNull(model.marks)
        assertEquals("still there", 2, pages()?.count)
    }

    @Test
    fun aWordIsMarkedByItsPlaceOrReadFromThePicture() {
        val doc = keep(pdf("Report", 1..2))
        open(doc)
        model.mark(doc, 1, Offset(110f, 792f - 605f), 5f)
        until { model.marks != null }
        assertEquals("Page", model.marks?.text)
        assertEquals(1, model.marks?.page)

        val picture = File(tmp.root, "photo.png")
        Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).run { picture.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } }
        DocText.reader = object : TextReader {
            override fun read(picture: Bitmap, script: OcrScript) = PageText(picture.width, picture.height, listOf(TextLine("hello there", 100f, 50f, 210f, 70f)))
        }
        val photo = keep(picture)
        open(photo)
        model.mark(photo, 0, Offset(190f, 60f), 5f)
        until { model.marks != null }
        assertEquals("there", model.marks?.text)
    }

    @Test
    fun whatCannotBeShownSaysWhy() {
        val broken = keep(File(tmp.root, "b.pdf").apply { writeText("no PDF") })
        model.show(broken)
        until { model.view.value is DocView.Not }
        assertEquals("This file is damaged and can't be shown.", (model.view.value as DocView.Not).why)
        val other = keep(File(tmp.root, "b.xyz").apply { writeText("?") })
        model.show(other)
        until { (model.view.value as? DocView.Not)?.why == "This file can't be shown here." }
        // An Office file of a kind that isn't read here: what to do with it.
        val letter = keep(File(tmp.root, "b.odt").apply { ZipOutputStream(outputStream()).use { z -> for (name in listOf("mimetype", "content.xml")) { z.putNextEntry(ZipEntry(name)); z.write("<x/>".toByteArray()) } } })
        model.show(letter)
        until { (model.view.value as? DocView.Not)?.why?.startsWith("This is an OpenDocument file") == true }
        library.fileOf(broken).delete()
        model.show(broken)
        until { (model.view.value as? DocView.Not)?.gone == true }
    }

    @Test
    fun printingADamagedFileSaysWhatIsWrongWithIt() {
        val doc = keep(File(tmp.root, "broken.xlsx").apply { writeText("just text") })
        model.show(doc)
        model.print(doc) { error("printed") }
        until { model.note.value != null }
        assertEquals("This file is damaged, or of another kind than its name says.", model.note.value?.text)
    }

    @Test
    fun leavingTheDocumentStopsItsPdfForThePrintScreen() {
        val doc = keep(File(tmp.root, "list.csv").apply { writeText("a;b") })
        val usual = HtmlPdf.writer
        var began = false
        var stopped = false
        HtmlPdf.writer = { _, _, _ ->
            began = true
            try {
                awaitCancellation()
            } finally {
                stopped = true
            }
        }
        try {
            model.show(doc)
            model.print(doc) { error("printed") }
            until("the PDF to begin") { began }
            model.close()
            until("the work to end") { stopped && model.busy.value == null }
        } finally {
            HtmlPdf.writer = usual
        }
    }

    @Test
    fun deletingUsesTheBinOnlyWhenThereIsOne() {
        val a = keep(pdf("A", 1..1))
        open(a)
        var left = 0
        model.remove(a) { left++ }
        until { left == 1 }
        assertNotNull(now(a).binned)
        FilePrefs.setBin(app, false)
        val b = keep(pdf("B", 1..1))
        open(b)
        model.remove(b) { left++ }
        until { left == 2 }
        assertNull(library.tree[b.id])
    }

    @Test
    fun aDocumentWhoseFileIsGoneDoesNotGoToTheBin() {
        val doc = keep(pdf("A", 1..1))
        library.fileOf(doc).delete()
        model.show(doc)
        until { (model.view.value as? DocView.Not)?.gone == true }
        var left = false
        model.remove(doc) { left = true }
        until { left }
        assertNull("it couldn't be brought back", library.tree[doc.id])
    }

    /** The print screen has its own way for them, with page numbers and what is left out, and gets them so from the menu too. */
    @Test
    fun everyWordFileIsPrintedAsItIs() {
        for (name in listOf("Letter.docx", "Letter.doc", "Letter.rtf")) {
            val doc = keep(File(tmp.root, name).apply { writeText("made up") })
            model.show(doc)
            until { model.view.value == DocView.Office }
            var printed: File? = null
            model.print(doc) { printed = it }
            assertEquals(library.fileOf(doc), printed)
        }
    }

    /**
     * Shows a document's new file as the screen does, and holds the work that wrote it until its
     * pages are there: the worst order that can happen.
     */
    private fun follow(doc: Doc) = CoroutineScope(Dispatchers.Unconfined).launch {
        library.docs.collect {
            val new = now(doc)
            if (new.changed == doc.changed) return@collect
            val before = pages()
            Handler(Looper.getMainLooper()).post { model.show(new) }
            val end = System.nanoTime() + 5_000_000_000
            while (pages() === before && System.nanoTime() < end) Thread.sleep(10)
        }
    }

    private fun leftovers() = File(app.cacheDir, "viewer").walk().filter { it.isFile }.toList()

    @Test
    fun halfOfThePagesMoveAndTheOthersStay() {
        val from = keep(pdf("From", 1..2), side = scan(2))
        val to = keep(pdf("To", 7..7))
        open(from)
        Thread.sleep(5)
        val screen = follow(from)
        // An error thrown in there would only become a message.
        var closed = false
        model.send(from, listOf(1), PageTarget.Into(to), move = true) { closed = true }
        until { model.busy.value == null }
        screen.cancel()
        assertFalse("the document is still there", closed)
        assertEquals("1 page moved to “To”.", model.note.value?.text)
        assertEquals(listOf(1), numbers(now(from)))
        assertNull(now(from).binned)
        assertEquals(listOf(7, 2), numbers(now(to)))
        assertEquals("the new file is shown", 1, pages()?.count)
    }

    @Test
    fun leavingChangesNothingOfWhatIsBeingDone() {
        val a = keep(pdf("Long", 1..6), side = scan(6))
        val b = keep(pdf("Short", 1..2))
        open(a)
        model.delete(a, setOf(4))
        assertEquals("Deleting", model.busy.value)
        // Gone before it has really begun, and another one is there.
        model.close()
        open(b)
        until("the deletion") { model.busy.value == null }
        assertEquals(listOf(1, 2, 3, 4, 6), numbers(now(a)))
        assertEquals(5, pictures(now(a)).size)
        assertEquals("said with its name", "“Long”: 1 page deleted.", ShadowToast.getTextOfLatestToast())
        assertNull("nothing about the other one", model.note.value)
        assertEquals(2, pages()?.count)
        until("the files of the work to go") { leftovers().isEmpty() }
    }

    /** The message stands over whatever is on the screen by then, for anybody to read. */
    @Test
    fun aPrivateDocumentIsNotNamedOnceItWasLeft() {
        val folder = runBlocking { library.addFolder("Letters") { it.copy(lock = ItemLock("x", false)) } }
        val doc = keep(pdf("Will", 1..3), folder.id)
        fun leaving(work: () -> Unit): String? {
            open(now(doc))
            // My files is held until the document is left, or the work could end while it is still open.
            val entered = CountDownLatch(1)
            val held = CountDownLatch(1)
            val holder = thread { runBlocking { library.update(doc.id) { entered.countDown(); held.await(); it } } }
            entered.await()
            work()
            model.close()
            held.countDown()
            holder.join()
            until("the work") { model.busy.value == null }
            return ShadowToast.getTextOfLatestToast()
        }
        assertEquals("1 page deleted.", leaving { model.delete(now(doc), setOf(2)) })
        assertEquals("Saved as a private document.", leaving { model.splitOff(now(doc), listOf(0), false) {} })
        assertEquals("1 page copied to a private document.", leaving { model.send(now(doc), listOf(0), PageTarget.New(folder.id), false) {} })
    }

    @Test
    fun aPasswordThatWasGivenUpIsNothingToTheNextDocument() {
        val locked = keep(pdf("Secret", 1..40, password = "1234", mayCopy = false))
        val other = keep(pdf("Open", 1..2))
        // The unlocked copy isn't shown before the test has looked: a quick phone is through at once.
        var held = CountDownLatch(0)
        val opener = PdfPictures.opener
        PdfPictures.opener = { f -> held.await(); opener(f) }
        repeat(5) {
            model.show(locked)
            until { model.locked.value != null }
            held = CountDownLatch(1)
            model.unlock(locked, "1234")
            assertTrue("it says that it tries", model.trying.value)
            held.countDown()
            Thread.sleep(it * 15L)
            model.close()
            assertFalse(model.trying.value)
            open(other)
            Thread.sleep(150)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, pages()?.count)
            assertFalse(model.hadPassword)
            var printed: File? = null
            model.print(other) { f -> printed = f }
            assertEquals(library.fileOf(other), printed)
            model.close()
        }
        until("no copy without the password") { leftovers().isEmpty() }
    }

    @Test
    fun deletingAPageKeepsBookmarksLinksAndFields() {
        val f = File(tmp.root, "Guide.pdf")
        PDDocument.load(pdf("Plain", 1..4)).use { d ->
            fun to(n: Int) = PDPageFitDestination().apply { page = d.getPage(n) }
            d.documentCatalog.documentOutline = PDDocumentOutline().apply { for (n in listOf(1, 3)) addLast(PDOutlineItem().apply { title = "Chapter ${n + 1}"; destination = to(n) }) }
            d.getPage(0).annotations = listOf(PDAnnotationLink().apply { rectangle = PDRectangle(10f, 10f, 100f, 20f); destination = to(3) })
            val form = PDAcroForm(d)
            d.documentCatalog.acroForm = form
            form.defaultResources = PDResources().apply { put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA) }
            val field = PDTextField(form).apply { partialName = "name"; defaultAppearance = "/Helv 12 Tf 0 g" }
            form.fields.add(field)
            field.widgets[0].apply { rectangle = PDRectangle(100f, 100f, 200f, 20f); page = d.getPage(3) }.let { d.getPage(3).annotations = listOf(it) }
            d.save(f)
        }
        val doc = keep(f)
        open(doc)
        model.delete(doc, setOf(2))
        until { model.note.value != null }
        assertEquals(listOf(1, 2, 4), numbers(now(doc)))
        PDDocument.load(library.fileOf(doc)).use { d ->
            assertEquals(listOf("Chapter 2", "Chapter 4"), d.documentCatalog.documentOutline.children().map { it.title })
            val link = d.getPage(0).annotations.filterIsInstance<PDAnnotationLink>().single()
            assertEquals("page 4 is the third now", 2, (link.destination as PDPageDestination).retrievePageNumber())
            assertEquals("name", d.documentCatalog.acroForm.fields.single().partialName)
        }
    }

    @Test
    fun undoOutlastsOtherMessagesAndOtherWork() {
        val doc = keep(pdf("Report", 1..4))
        open(doc)
        model.delete(doc, setOf(0))
        until { model.note.value != null }
        val undo = model.note.value!!
        until { model.busy.value == null }
        model.say("Something else.")
        assertEquals("Undo", model.note.value?.action)
        // Tapped while other work goes on: it comes after that.
        // The work is held in My files, so that it can't end before the tap.
        val entered = CountDownLatch(1)
        val held = CountDownLatch(1)
        val holder = thread { runBlocking { library.update(doc.id) { entered.countDown(); held.await(); it } } }
        entered.await()
        model.splitOff(doc, listOf(0), false) {}
        assertEquals("Splitting", model.busy.value)
        model.said(undo)
        assertEquals("Something else.", model.note.value?.text)
        undo.run()
        held.countDown()
        holder.join()
        until("the page") { model.busy.value == null && numbers(now(doc)).size == 4 }
        assertEquals(4, pages()?.count)
    }

    @Test
    fun anUndoDoesNotTakeBackLaterChanges() {
        val doc = keep(pdf("Report", 1..4))
        open(doc)
        model.delete(doc, setOf(0))
        until { model.note.value != null }
        val undo = model.note.value!!
        Thread.sleep(5)
        runBlocking { library.replace(doc.id, pdf("Signed", 2..4)) }
        model.said(undo)
        undo.run()
        until { model.note.value != null }
        assertEquals("This document has been changed since, so the pages can't be brought back.", model.note.value?.text)
        assertEquals(listOf(2, 3, 4), numbers(now(doc)))
    }

    @Test
    fun pagesThatArrivedButCannotGoHereAreSaidSo() {
        val from = keep(pdf("From", 1..3))
        val to = keep(pdf("To", 7..7))
        open(from)
        // As soon as the pages are in the other document, this one can't be written any more.
        val spoil = CoroutineScope(Dispatchers.Unconfined).launch { library.docs.collect { if (now(to).pages == 2) library.fileOf(from).delete() } }
        model.send(from, listOf(0), PageTarget.Into(to), move = true) { error("not empty") }
        until { model.note.value != null }
        spoil.cancel()
        assertEquals("1 page copied to “To”, but they couldn't be removed here. The phone may be full.".replace("they", "it"), model.note.value?.text)
    }

    @Test
    fun copiesFromALockedDocumentSayThatTheyAreOpen() {
        val doc = keep(pdf("Secret", 1..3, password = "1234"))
        model.show(doc)
        until { model.locked.value != null }
        model.unlock(doc, "1234")
        until { pages() != null }
        model.send(doc, listOf(0), PageTarget.New(null), move = false) {}
        until { model.note.value != null }
        assertEquals("1 page copied to “Secret, page 1” without a password.", model.note.value?.text)
        model.said(model.note.value!!)
        model.send(doc, listOf(0), PageTarget.Into(doc), move = false) {}
        until { model.note.value != null }
        assertEquals("1 page copied to “Secret” without a password.", model.note.value?.text)
        assertEquals(listOf(1, 2, 3, 1), numbers(now(doc)))
    }

    @Test
    fun splittingCanTakeTheOriginalAway() {
        val doc = keep(pdf("Report", 1..3))
        open(doc)
        var left = false
        model.splitOff(doc, listOf(0, 1, 2), separately = true, away = true, onGone = { left = true }) {}
        until { left && model.busy.value == null }
        assertNotNull(now(doc).binned)
        assertEquals(3, library.docs.value.count { it.name.startsWith("Report, page ") })
    }

    @Test
    fun aPictureGoesOnUnderItsNewName() {
        val picture = File(tmp.root, "photo.png")
        Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888).run { picture.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val doc = keep(picture)
        open(doc)
        val shown = pages()!!
        runBlocking { shown.picture(0, 200) }
        runBlocking { library.update(doc.id) { it.copy(name = "Beach") } }
        model.show(now(doc))
        assertTrue("not loaded again", pages() === shown)
        assertEquals(1200, runBlocking { shown.picture(0, 1200) }?.width)
    }

    @Test
    fun aSecondPressWaitsForTheSameReading() {
        val picture = File(tmp.root, "photo.png")
        Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).run { picture.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val go = CountDownLatch(1)
        val times = AtomicInteger()
        DocText.reader = object : TextReader {
            override fun read(picture: Bitmap, script: OcrScript): PageText {
                times.incrementAndGet()
                go.await(10, TimeUnit.SECONDS)
                return PageText(picture.width, picture.height, listOf(TextLine("hello there", 100f, 50f, 210f, 70f)))
            }
        }
        val photo = keep(picture)
        open(photo)
        model.mark(photo, 0, Offset(110f, 60f), 5f)
        assertEquals("it says so from the start", 0, model.looking)
        until { times.get() == 1 }
        model.mark(photo, 0, Offset(190f, 60f), 5f)
        go.countDown()
        until { model.marks != null }
        assertEquals("the last place counts", "there", model.marks?.text)
        assertEquals("read once", 1, times.get())
        assertNull(model.looking)
    }

    @Test
    fun aDocumentOpensWhereASearchFoundSomething() {
        val doc = keep(pdf("Report", 1..5))
        PageInView.leave(library.uriOf(doc), 3)
        open(doc)
        assertEquals(3, model.page)
    }

    @Test
    fun filesMadeFromAPrivateDocumentStayPrivate() {
        val doc = keep(pdf("Diary", 1..3))
        runBlocking { library.update(doc.id) { it.copy(folder = Library.SAFE) } }
        open(now(doc))
        var shared: File? = null
        model.file(now(doc), listOf(1)) { shared = it }
        until { shared != null }
        assertTrue(library.isPrivate(listOf(Uri.fromFile(shared))))

        // One that only has a password: its copy without one is as private.
        val locked = keep(pdf("Secret", 1..2, password = "1234"))
        model.show(locked)
        until { model.locked.value != null }
        model.unlock(locked, "1234")
        until { model.hadPassword }
        var printed: File? = null
        model.print(locked) { printed = it }
        assertTrue(library.isPrivate(listOf(Uri.fromFile(printed))))
    }
}
