package app.printjet.receipt

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.printjet.MadeUpPhotos
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.TextReader
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.files.Library
import app.printjet.onMain
import app.printjet.pages.PageTarget as SendTo
import app.printjet.pages.PagesModel
import app.printjet.pages.wordPdf
import app.printjet.pages.wordsOf
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.SplitBy
import app.printjet.pdftools.SplitChoice
import app.printjet.scan.PageText
import app.printjet.screenRule
import app.printjet.ui.AdaptiveBox
import app.printjet.ui.DocModel
import app.printjet.ui.DocScanScreen
import app.printjet.ui.DocView
import app.printjet.ui.PageTarget
import app.printjet.ui.PagesScreen
import app.printjet.ui.PdfToolScreen
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.ProvideWindowLayout
import app.printjet.ui.SaveButton
import app.printjet.ui.ToolHost
import app.printjet.ui.addPages
import app.printjet.ui.rememberOutput
import app.printjet.until
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What was read from a receipt belongs to its page: it stays when the document gets a new file, and goes along when the page goes elsewhere. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ReceiptPagesTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library.of(app) }
    private val shown = mutableListOf<String>()

    /** What stands on a page that isn't read yet, and on one where no receipt was found. Any other word is the shop of a receipt. */
    private val unread = "unread"
    private val none = "letter"

    @Before
    fun setUp() = PdfTools.init(app)

    private fun data(vararg words: String) = words.mapIndexedNotNull { i, w ->
        if (w == unread) null else ReadPage(i, if (w == none) null else Receipt(mapOf(Field.MERCHANT to w)))
    }

    private fun file(name: String, vararg words: String) = wordPdf(app, name, words.toList())

    private fun keep(name: String, vararg words: String): Doc = runBlocking { library.add(file(name, *words)) }.also { ReceiptData.keep(library, it, data(*words)) }

    private fun now(doc: Doc) = library.tree[doc.id]!!

    /** What stands on the pages of [doc]. Each must have its own data, and the document some only if there is a receipt in it. */
    private fun pages(doc: Doc): List<String> = wordsOf(library.fileOf(now(doc))).also { words ->
        val own = data(*words.toTypedArray()).takeIf { all -> all.any { it.receipt != null } }
        assertEquals("$words", own.orEmpty(), ReceiptData.known(library, now(doc)))
        assertEquals("$words", own != null, ReceiptData.has(library, now(doc)))
    }

    private fun show(content: @Composable (ToolHost) -> Unit) {
        val host = ToolHost({}, {}, show = { shown += it }, showAround = { shown += it })
        rule.setContent {
            PrintJetTheme {
                AdaptiveBox(Modifier.fillMaxSize()) { ProvideWindowLayout(it) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box { content(host) } } } }
            }
        }
        rule.waitForIdle()
    }

    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performClick()

    private fun save(where: String) {
        val n = shown.size
        tap("Save")
        tap(where)
        rule.until(30) { shown.size > n }
        rule.waitForIdle()
    }

    @Test
    fun itStaysWhenTheDocumentGetsANewFile() = runBlocking {
        val doc = keep("Trip", "alpha", none, "bravo")
        // Signed, written on or made smaller: the pages are the same.
        library.replace(doc.id, file("signed", "alpha", none, "bravo")) { it.copy(signed = true) }
        assertEquals(listOf("alpha", none, "bravo"), pages(doc))
        // A password hides how many there are.
        library.replace(doc.id, File(app.cacheDir, "locked.pdf").also { PdfTools.protect(library.fileOf(now(doc)), it, "1234") })
        assertEquals(data("alpha", none, "bravo"), ReceiptData.known(library, now(doc)))
        library.replace(doc.id, file("open", "alpha", none, "bravo"))
        assertEquals(listOf("alpha", none, "bravo"), pages(doc))

        library.replace(doc.id, file("mixed", "bravo", unread, "alpha", "alpha"), null, listOf(2, null, 0, 0))
        assertEquals("one is new, one is there twice", listOf("bravo", unread, "alpha", "alpha"), pages(doc))
        // More or fewer, and nobody says which: they could be any.
        library.replace(doc.id, file("longer", unread, unread, unread, unread, unread))
        assertEquals(List(5) { unread }, pages(doc))
    }

    @Test
    fun aDocumentIsOneWithReceiptsAsLongAsAPageMayHaveOne() = runBlocking {
        val doc = keep("Mixed", none, "alpha")
        library.replace(doc.id, file("rest", none), null, listOf(0))
        assertFalse("the receipt is gone", ReceiptData.has(library, doc))
        // From the Receipts tool: not read yet, or tried without success.
        for (words in listOf(listOf(unread, unread), listOf(none, none)).map { it.toTypedArray() }) {
            val fresh = library.add(file("Fresh", *words), side = File(app.cacheDir, "fresh").also(ReceiptData::begin))
            ReceiptData.keep(library, fresh, data(*words))
            library.replace(fresh.id, file("one", words[1]), null, listOf(1))
            assertTrue(ReceiptData.has(library, fresh))
            assertEquals(data(words[1]), ReceiptData.known(library, fresh))
            library.replace(fresh.id, file("other", unread), null, listOf(null))
            assertFalse(ReceiptData.has(library, fresh))
        }
    }

    @Test
    fun pagesOfAnOpenDocumentTakeItAlong() {
        val doc = keep("Trip", "alpha", "bravo", none, "delta")
        val other = keep("Other", "echo", unread)
        val model = DocModel(app)
        fun open(doc: Doc) {
            model.show(now(doc))
            rule.until { (model.view.value as? DocView.Pages)?.pages?.count == now(doc).pages && model.busy.value == null }
        }
        fun done() = rule.until { model.note.value != null && model.busy.value == null }

        open(doc)
        model.delete(now(doc), setOf(0))
        done()
        assertEquals(listOf("bravo", none, "delta"), pages(doc))
        val undo = model.note.value!!
        model.said(undo)
        undo.run()
        rule.until { now(doc).pages == 4 && model.busy.value == null }
        assertEquals(listOf("alpha", "bravo", none, "delta"), pages(doc))

        open(doc)
        model.send(now(doc), listOf(1, 3), PageTarget.Into(now(other)), move = true) {}
        done()
        assertEquals(listOf("echo", unread, "bravo", "delta"), pages(other))
        assertEquals(listOf("alpha", none), pages(doc))

        model.said(model.note.value!!)
        open(other)
        model.send(now(other), listOf(1, 2), PageTarget.New(null), move = false) {}
        done()
        assertEquals(listOf(unread, "bravo"), pages(library.docs.value.last()))
        model.said(model.note.value!!)
        model.splitOff(now(other), listOf(0, 1), separately = true) {}
        done()
        assertEquals(listOf(listOf("echo"), listOf(unread)), library.docs.value.takeLast(2).map(::pages))
        model.close()
    }

    /** How many pages such a document has isn't known in My files. */
    @Test
    fun aDocumentWithAPasswordKeepsItForThePagesThatStay() {
        val doc = runBlocking { library.add(File(app.cacheDir, "Secret.pdf").also { PdfTools.protect(file("open", "alpha", "bravo", "charlie"), it, "1234") }) }
        ReceiptData.keep(library, doc, data("alpha", "bravo", "charlie"))
        val model = DocModel(app)
        model.show(doc)
        rule.until { model.locked.value != null }
        model.unlock(doc, "1234")
        rule.until { model.view.value is DocView.Pages && model.busy.value == null }
        model.delete(doc, setOf(1))
        rule.until { model.note.value != null && model.busy.value == null }
        assertEquals(listOf("alpha", "charlie"), pages(doc))
        model.close()
    }

    /** Move and Copy in My files, onto a PDF. */
    @Test
    fun documentsAddedToAnotherOneBringIt() {
        val first = keep("First", "alpha", none)
        val second = keep("Second", "bravo")
        val other = keep("Other", "echo", unread)
        onMain { FilesModel(app).addPages(listOf(first, second), other, move = false) }
        assertEquals(listOf("echo", unread, "alpha", none, "bravo"), pages(other))
        assertEquals(listOf("alpha", none), pages(first))
    }

    @Test
    fun thePagesToolTakesItAlong() {
        val doc = keep("Trip", "alpha", "bravo", none, "delta")
        val other = keep("Other", "echo", "foxtrot")
        val model = PagesModel(app)
        fun page(n: Int) = setOf(model.edit.value!!.pages[n].id)
        fun there(count: Int) = rule.until { model.edit.value?.pages?.size == count && model.busy.value == null }.also { rule.waitForIdle() }

        model.open(listOf(library.uriOf(doc)), null)
        there(4)
        show { PagesScreen(model, it) }
        rule.runOnUiThread { model.add(listOf(library.uriOf(other)), single = false) }
        there(6)
        rule.runOnUiThread {
            model.delete(page(0))
            model.move(page(4), 0)
            model.duplicate(page(3))
        }
        save("In My files, as a new file")
        assertEquals(listOf("foxtrot", "bravo", none, "delta", "delta", "echo"), pages(library.docs.value.last()))
        assertEquals(listOf("alpha", "bravo", none, "delta"), pages(doc))
        save("Replace “Trip”")
        assertEquals(listOf("foxtrot", "bravo", none, "delta", "delta", "echo"), pages(doc))

        // It leaves the file at once, though the order isn't saved.
        rule.runOnUiThread { model.close() }
        rule.until { model.edit.value == null && model.busy.value == null }
        rule.runOnUiThread { model.open(listOf(library.uriOf(now(doc))), null) }
        there(6)
        rule.runOnUiThread {
            model.move(page(5), 0)
            model.send(page(0) + page(3), SendTo.Document(now(other)), move = true) { error("stays open") }
        }
        there(4)
        assertEquals(listOf("echo", "foxtrot", "echo", none), pages(other))
        assertEquals(listOf("foxtrot", "bravo", "delta", "delta"), pages(doc))
        rule.runOnUiThread { model.send(page(1), SendTo.Folder(null, "My files"), move = false) { error("stays open") } }
        rule.until { model.busy.value == null }
        assertEquals(listOf("bravo"), pages(library.docs.value.last()))
        var made = 0
        rule.runOnUiThread { model.split(listOf(page(0) + page(1), page(3)), remove = false) { made = it } }
        rule.until { made == 2 }
        assertEquals(listOf(listOf("foxtrot", "bravo"), listOf("delta")), library.docs.value.takeLast(2).map(::pages))
    }

    @Test
    fun aScanThatIsAdjustedKeepsIt() {
        fun photo(n: Int) = Uri.fromFile(MadeUpPhotos.jpeg(Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888), File(app.cacheDir, "$n.jpg")))
        val scan = DocScanModel(app).apply { reader = TextReader { b, _ -> PageText(b.width, b.height, emptyList()) } }
        fun list() = scan.pages.pages.value
        fun there(count: Int) = rule.until { list().size == count && scan.busy.value == null }
        scan.addPages(List(3, ::photo))
        there(3)
        val doc = onMain { library.add(scan.buildPdf(searchable = true), "Trip", side = scan.side()) }
        ReceiptData.keep(library, doc, data("alpha", "bravo", "charlie"))
        scan.kept()
        there(0)

        scan.open(listOf(library.uriOf(doc)), null)
        there(3)
        val ids = list().map { it.id }
        scan.remove(list()[0])
        there(2)
        scan.move(list()[1], -1)
        rule.until { list()[0].id == ids[2] }
        scan.addPages(listOf(photo(3)))
        there(3)
        show { DocScanScreen(scan, it, onScanMore = {}) }
        save("Replace “Trip”")
        assertTrue(now(doc).scanned)
        assertEquals(3, now(doc).pages)
        assertEquals(data("charlie", "bravo", unread), ReceiptData.known(library, now(doc)))
    }

    /** Signed, marked up or smaller, for instance. */
    @Test
    fun aNewFileOfTheSamePagesHasItToo() {
        val doc = keep("Trip", "alpha", none)
        var folder by mutableStateOf<AutoFolder?>(null)
        show { host ->
            SaveButton(rememberOutput(host, {}, { listOf("New.pdf") }, listOf(library.uriOf(doc)), folder) { listOf(file("New", "alpha", none)) }, enabled = true)
        }
        save("In My files, as a new file")
        assertEquals(listOf("alpha", none), pages(library.docs.value.last()))
        assertEquals(listOf("alpha", none), pages(doc))
        // The text alone or the solution of a problem, for instance: as many pages, but others.
        rule.runOnUiThread { folder = AutoFolder.CONVERTED }
        rule.waitForIdle()
        save("In My files, as a new file")
        assertEquals(3, library.docs.value.count { !it.isFolder })
        assertFalse(ReceiptData.has(library, library.docs.value.last { !it.isFolder }))
    }

    /** Before the originals go, which are deleted for good here. */
    @Test
    fun mergedAndSplitFilesHaveIt() {
        FilePrefs.setBin(app, false)
        val first = keep("First", "alpha", none)
        val second = keep("Second", "bravo")
        val model = PdfToolsModel(app)
        fun there(vararg pages: Int) = rule.until { model.files.value.map { it.pages } == pages.toList() && model.busy.value == null }.also { rule.waitForIdle() }
        var task by mutableStateOf(PdfTask.MERGE)

        model.add(listOf(library.uriOf(second), Uri.fromFile(file("Third", unread, unread)), library.uriOf(first)), single = false)
        there(1, 2, 2)
        show { key(task) { PdfToolScreen(task, model, it) } }
        rule.onNodeWithText("Delete the 2 originals").performScrollTo().performClick()
        tap("Save")
        tap("In My files")
        rule.until { rule.onAllNodesWithText("Delete the 2 originals for good?").fetchSemanticsNodes().isNotEmpty() }
        tap("Delete")
        rule.until { shown.isNotEmpty() }
        val merged = library.docs.value.single()
        assertEquals(listOf("bravo", unread, unread, "alpha", none), pages(merged))

        rule.runOnUiThread {
            task = PdfTask.SPLIT
            model.add(listOf(library.uriOf(merged)), single = true)
        }
        there(5)
        rule.runOnUiThread { model.choose { SplitChoice(SplitBy.RANGES, cuts = setOf(1, 4)) } }
        save("In My files")
        assertEquals(listOf(listOf("bravo"), listOf(unread, unread, "alpha"), listOf(none)), library.docs.value.drop(1).map(::pages))
    }
}
