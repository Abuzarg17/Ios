package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.printjet.compress.CompressModel
import app.printjet.compress.Level
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.markup.MarkTool
import app.printjet.markup.MarkupModel
import app.printjet.markup.Words
import app.printjet.pages.PageTarget
import app.printjet.pages.PagesModel
import app.printjet.pages.signed
import app.printjet.onMain
import app.printjet.pdftools.PdfModel
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.PdfTraits
import app.printjet.pdftools.Watermark
import app.printjet.pdftools.Signature
import app.printjet.receipt.Field
import app.printjet.receipt.ReadPage
import app.printjet.receipt.Receipt
import app.printjet.receipt.ReceiptData
import app.printjet.scan.PdfWriter
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.sign.SignatureModel
import app.printjet.text.Box
import app.printjet.text.DocText
import app.printjet.text.TextFormat
import app.printjet.text.TextModel
import app.printjet.text.TextPage
import app.printjet.text.TextPiece
import app.printjet.text.TextSource
import app.printjet.until
import com.tom_roush.pdfbox.cos.COSBoolean
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What goes with a document from tool to tool: into its new file, and into a new document made of it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class HandoverTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library.of(app) }
    private val shown = mutableListOf<String>()
    private val shops = listOf("Alpha", "Bravo")
    private val both = shops.map { "$it corrected" }

    private fun pdf(name: String): File {
        PdfTools.init(app)
        return File(app.cacheDir, "$name.pdf").also { f ->
            PDDocument().use { d ->
                for (shop in shops) {
                    val page = PDPage(PDRectangle.A4).also(d::addPage)
                    PDPageContentStream(d, page).use { it.beginText(); it.setFont(PDType1Font.HELVETICA, 20f); it.newLineAtOffset(60f, 700f); it.showText("$shop shop"); it.endText() }
                }
                d.documentCatalog.cosObject.setItem(COSName.getPDFName("PrintJetRealSize"), COSBoolean.TRUE)
                d.save(f)
            }
        }
    }

    /** Two pages, both read and corrected, with receipts, a found date and a signature. */
    private fun document(lock: ItemLock? = null, folder: String? = null, signed: Boolean = true): Doc {
        val doc = runBlocking { library.add(pdf("Paper"), folder = folder) { it.copy(signed = signed, lock = lock) } }
        ReceiptData.keep(library, doc, shops.mapIndexed { i, s -> ReadPage(i, Receipt(mapOf(Field.MERCHANT to s))) })
        read(doc)
        File(library.side(doc), "dates.json").writeText("""{"dates":[{"kind":"due","date":"2090-01-01"}]}""")
        return doc
    }

    private fun read(doc: Doc) = DocText.keepLayout(library, doc, both.map { TextPage(listOf(TextPiece(1, Box(0.1f, 0.1f, 0.5f, 0.13f), it)), TextSource.UNSEEN) })
    private fun now(doc: Doc) = library.tree[doc.id]!!
    private fun texts(doc: Doc) = DocText.layout(library, doc).map { it?.text }
    private fun receipts(doc: Doc) = ReceiptData.known(library, doc).map { it.receipt?.get(Field.MERCHANT) }
    private fun hasDates(doc: Doc) = File(library.side(doc), "dates.json").isFile

    private fun show(content: @Composable (ToolHost) -> Unit) {
        // Made here: AndroidX's own factory keeps the application of the first test in the process.
        ViewModelProvider(rule.activity, viewModelFactory { initializer { SignatureModel(app) } })[SignatureModel::class.java]
        val host = ToolHost({}, {}, show = { shown += it })
        rule.setContent {
            PrintJetTheme { AdaptiveBox(Modifier.fillMaxSize()) { ProvideWindowLayout(it) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content(host) } } } }
        }
        rule.waitForIdle()
    }

    private fun <M : PdfModel> M.with(vararg docs: Doc): M = also {
        it.add(docs.map(library::uriOf), single = docs.size == 1)
        rule.until { it.files.value.size == docs.size && it.busy.value == null }
    }

    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performClick()
    private fun isThere(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** Saves it as a new document, and gives that. */
    private fun saveAsNew(): Doc {
        val had = shown.size
        tap("Save")
        tap("In My files, as a new file")
        rule.until(30) { shown.size > had }
        return library.tree[shown.last()]!!
    }

    private fun replace(doc: Doc, asks: String? = null) {
        val had = shown.size
        tap("Save")
        tap("Replace “${doc.name}”")
        rule.waitForIdle()
        if (asks != null) {
            assertEquals("it is asked first", had, shown.size)
            assertTrue(asks, isThere(asks))
            rule.shot("handover-asks")
            tap("Replace")
        }
        rule.until(30) { shown.size > had }
    }

    private fun watermark(doc: Doc) {
        val model = PdfToolsModel(app).with(doc)
        model.watermark.value = Watermark("COPY")
        show { PdfToolScreen(PdfTask.WATERMARK, model, it) }
        rule.waitForIdle()
    }

    private fun goesWithAWatermark(doc: Doc): Doc {
        watermark(doc)
        val new = saveAsNew()
        assertEquals(both, texts(new))
        assertEquals(shops, receipts(new))
        assertTrue("signed", new.signed)
        assertFalse("a copy has no reminders", hasDates(new))
        replace(doc)
        assertEquals(both, texts(now(doc)))
        assertEquals(shops, receipts(now(doc)))
        assertTrue(now(doc).signed)
        assertTrue("the found dates", hasDates(now(doc)))
        assertTrue(now(doc).changed != doc.changed)
        return new
    }

    @Test
    fun aWatermarkTakesEverythingAlong() {
        assertNull(goesWithAWatermark(document()).lock)
    }

    @Test
    fun soItDoesWithAPrivateDocument() {
        val lock = ItemLock("made-up", false)
        val folder = runBlocking { library.addFolder("Private") { it.copy(lock = lock) } }
        val doc = document(lock, folder.id)
        val new = goesWithAWatermark(doc)
        assertEquals(listOf(lock, folder.id), listOf(new.lock, new.folder))
        assertEquals(listOf(lock, folder.id, "Paper"), now(doc).let { listOf(it.lock, it.folder, it.name) })
    }

    @Test
    fun soItDoesInTheSafe() {
        val doc = document(folder = Library.SAFE)
        assertEquals("never out of it", Library.SAFE, goesWithAWatermark(doc).folder)
        assertEquals(Library.SAFE, now(doc).folder)
    }

    @Test
    fun withAPasswordTheTextStaysBehind() {
        val doc = document()
        val model = PdfToolsModel(app).with(doc)
        model.password.value = "made-up"
        model.again.value = "made-up"
        show { PdfToolScreen(PdfTask.PROTECT, model, it) }
        val new = saveAsNew()
        assertTrue(new.signed)
        replace(doc)
        for (d in listOf(new, now(doc))) assertFalse("nothing readable beside it", library.side(d).walk().filter { it.isFile }.any { "corrected" in it.readText() })
    }

    @Test
    fun aMergedDocumentIsSignedIfOneOfThemWas() {
        val model = PdfToolsModel(app).with(document(signed = false), document())
        show { PdfToolScreen(PdfTask.MERGE, model, it) }
        tap("Save")
        tap("In My files")
        rule.until(30) { shown.isNotEmpty() }
        assertTrue(library.tree[shown.single()]!!.signed)
    }

    @Test
    fun ofACoveredPageNothingStaysAndTheCardKeepsItsSize() {
        val doc = document()
        val model = MarkupModel(app).with(doc)
        show { MarkupScreen(model, it) }
        rule.runOnUiThread {
            model.choose(MarkTool.BLUR)
            model.blur(Rect(40f, 120f, 300f, 160f))
            model.stop()
        }
        rule.waitForIdle()
        assertEquals(setOf(0), model.marks.covered)
        val new = saveAsNew()
        assertTrue(new.signed)
        replace(doc)
        for (d in listOf(new, now(doc))) {
            assertEquals(listOf(null, "Bravo corrected"), texts(d))
            assertFalse("the date may be from the covered page", hasDates(d))
            assertTrue("prints at its real size", PdfWriter.REAL_SIZE in library.fileOf(d).readText(Charsets.ISO_8859_1))
        }
    }

    /** Something typed on the first page, saved in its place. */
    private fun typeOn(doc: Doc) {
        val model = MarkupModel(app).with(doc)
        rule.runOnUiThread {
            model.choose(MarkTool.TEXT)
            model.put(Offset(200f, 300f))
            model.change { (it as Words).copy(text = "Added words") }
            model.stop()
        }
        val out = onMain(30) { model.make() }.single()
        runBlocking { library.replace(doc.id, out, model.side(), model.kept(), model.anew(), set = model::marked) }
    }

    @Test
    fun aPageWithSomethingOnItIsReadAgainAlsoWhenThatIsTakenOff() {
        val doc = document()
        typeOn(doc)
        assertEquals(listOf(null, "Bravo corrected"), texts(now(doc)))
        // Read since, with what was typed on it.
        read(now(doc))
        val model = MarkupModel(app).with(now(doc))
        rule.runOnUiThread {
            model.select(setOf(model.marks.items.single().id))
            model.delete()
        }
        onMain(30) { model.make() }
        assertEquals(setOf(0), model.anew())
    }

    @Test
    fun turnedPagesAreReadAgainAndMovedOnesNot() {
        val doc = document()
        val model = PagesModel(app).with(doc)
        show { PagesScreen(model, it) }
        rule.runOnUiThread {
            val ids = model.edit.value!!.pages.map { it.id }
            model.move(setOf(ids[1]), 0)
            model.turn(setOf(ids[0]))
        }
        rule.waitForIdle()
        val new = saveAsNew()
        assertTrue(new.signed)
        replace(doc)
        for (d in listOf(new, now(doc))) {
            assertEquals(listOf("Bravo corrected", null), texts(d))
            assertEquals(shops.reversed(), receipts(d))
        }
    }

    /** Another tool changes [doc] while one has it open. */
    private fun changeElsewhere(doc: Doc) {
        Thread.sleep(5)
        runBlocking { library.replace(doc.id, pdf("Newer")) }
        rule.waitForIdle()
    }

    /** Replace says why it can't be, and changes nothing; a new document can be made, without the data of other pages. */
    private fun staysAsItIs(doc: Doc, old: List<String> = emptyList()) {
        val before = now(doc)
        val had = shown.size
        ReceiptData.keep(library, before, listOf(ReadPage(0, Receipt(mapOf(Field.MERCHANT to "Newer")))))
        tap("Save")
        tap("Replace “${doc.name}”")
        rule.until { isThere("This document was changed or is gone. Save it as a new one.") }
        assertEquals(had, shown.size)
        assertEquals(before, now(doc))
        val new = saveAsNew()
        assertEquals(before, now(doc))
        assertEquals(old, receipts(new))
        assertFalse(MarkupModel.isKept(library.side(new)))
    }

    @Test
    fun aNewerVersionIsNotReplacedByAWatermark() {
        val doc = document()
        watermark(doc)
        changeElsewhere(doc)
        staysAsItIs(doc)
    }

    @Test
    fun aNewerVersionIsNotReplacedByEditPdf() {
        val doc = document()
        val model = MarkupModel(app).with(doc)
        show { MarkupScreen(model, it) }
        changeElsewhere(doc)
        staysAsItIs(doc)
    }

    @Test
    fun aNewerVersionIsNotReplacedByPagesNorLosesAny() {
        val doc = document()
        val model = PagesModel(app).with(doc)
        show { PagesScreen(model, it) }
        assertEquals(doc.id, model.own()?.id)
        changeElsewhere(doc)
        assertNull("nothing is taken out of it either", model.own())
        val before = library.docs.value
        val first = setOf(model.edit.value!!.pages[0].id)
        val newer = "“Paper” was changed after you opened it here. Open it again first."
        for (act in listOf<() -> Unit>(
            { model.send(first, PageTarget.Folder(null, "My files"), move = true, sure = true) {} }, { model.split(listOf(first), remove = true) {} }, { model.deleteDocument {} }
        )) {
            rule.runOnUiThread { model.say(null); act() }
            rule.until { model.busy.value == null && model.message.value != null }
            assertEquals(newer, model.message.value)
            assertEquals(before, library.docs.value)
        }
        staysAsItIs(doc)
    }

    @Test
    fun aNewerVersionIsNotReplacedByASmallerOldOne() {
        val doc = document()
        val model = CompressModel(app).with(doc)
        show { CompressScreen(model, it) }
        rule.runOnUiThread { model.compress() }
        rule.until(30) { model.work.value == null && (model.result.value != null || model.message.value != null) }
        assertNull(model.message.value)
        changeElsewhere(doc)
        // Copied with the pages, before there was a newer version.
        staysAsItIs(doc, shops)
    }

    @Test
    fun whatLiesBesideANewerVersionDoesntGoIntoASmallerOldOne() {
        val doc = document()
        val model = CompressModel(app).with(doc)
        changeElsewhere(doc)
        read(now(doc))
        rule.runOnUiThread { model.compress() }
        rule.until(30) { model.work.value == null && (model.result.value != null || model.message.value != null) }
        assertNull(model.message.value)
        assertNull(model.side)
    }

    @Test
    fun theObjectsOfANewerVersionArentPutOnAnOldOne() {
        val typed = document()
        typeOn(typed)
        // Its password is asked for, and meanwhile another tool takes that off and puts something on a page.
        val locked = File(app.cacheDir, "Locked.pdf").also { PdfTools.protect(pdf("Paper"), it, "made-up") }
        val doc = runBlocking { library.add(locked) }
        val model = MarkupModel(app)
        model.add(listOf(library.uriOf(doc)), single = true)
        rule.until(30) { model.locked.value != null && model.busy.value == null }
        runBlocking { library.replace(doc.id, library.fileOf(now(typed)), library.side(now(typed))) }
        assertTrue(MarkupModel.isKept(library.side(now(doc))))
        model.unlock("made-up")
        rule.until(30) { model.files.value.size == 1 && model.busy.value == null }
        assertEquals(emptyList<Any>(), model.marks.items)
    }

    @Test
    fun getTextSaysWhyANewerVersionStays() {
        val doc = document()
        val model = TextModel(app)
        model.open(listOf(library.uriOf(doc)), null)
        rule.until(30) { model.work.value != null && model.busy.value == null && model.reading.value == null }
        show { TextScreen(model, it) }
        changeElsewhere(doc)
        val before = now(doc)
        tap("Save")
        rule.until { isThere("Save or share") }
        rule.onNodeWithText("Pages").performClick()
        rule.waitForIdle()
        tap("Replace “Paper”")
        rule.until { isThere("This document was changed or is gone. Save it as a new one.") }
        assertEquals(before, now(doc))
        assertTrue(shown.isEmpty())
    }

    @Test
    fun anOriginalThatWasChangedIsntDeletedAfterMerging() {
        val docs = listOf(document(), runBlocking { library.add(pdf("Other")) })
        val model = PdfToolsModel(app).with(*docs.toTypedArray())
        model.leaving.value = emptySet()
        show { PdfToolScreen(PdfTask.MERGE, model, it) }
        changeElsewhere(docs[0])
        ReceiptData.keep(library, now(docs[0]), listOf(ReadPage(0, Receipt(mapOf(Field.MERCHANT to "Newer")))))
        tap("Save")
        tap("In My files")
        rule.until(30) { shown.isNotEmpty() }
        assertNull("the newer one stays", now(docs[0]).binned)
        assertTrue(library.tree.isBinned(now(docs[1])))
        assertEquals("its data belongs to other pages", emptyList<String?>(), receipts(library.tree[shown.single()]!!))
    }

    @Test
    fun theLibraryItselfKeepsANewerVersion() {
        val doc = document()
        changeElsewhere(doc)
        val before = now(doc)
        assertEquals(Library.CHANGED, runCatching { runBlocking { library.replace(doc.id, pdf("Old"), null, null, version = doc.changed) } }.exceptionOrNull()?.message)
        assertEquals(listOf(before), runBlocking { library.removeUnchanged(listOf(doc), toBin = false) })
        assertTrue("receipts read from the older one", runCatching { ReceiptData.keep(library, doc, emptyList()) }.isFailure)
        assertEquals(before, now(doc))
        assertEquals(emptyList<Doc>(), runBlocking { library.removeUnchanged(listOf(before), toBin = true) })
        assertTrue(library.tree.isBinned(now(doc)))
    }

    @Test
    fun pagesCanBeSavedAfterSomeWereMovedOut() {
        val doc = document()
        val model = PagesModel(app).with(doc)
        rule.runOnUiThread { model.send(setOf(model.edit.value!!.pages[0].id), PageTarget.Folder(null, "My files"), move = true, sure = true) {} }
        rule.until(30) { model.busy.value == null && now(doc).pages == 1 }
        assertEquals("its own change", doc.id, model.own()?.id)
        assertEquals(listOf("Bravo corrected"), texts(now(doc)))
    }

    @Test
    fun getTextAsksAndTheTextOutlivesEditPdf() {
        val doc = document()
        typeOn(doc)
        val model = TextModel(app)
        model.open(listOf(library.uriOf(now(doc))), null)
        rule.until(30) { model.work.value != null && model.busy.value == null && model.reading.value == null }
        assertNull("nothing is written yet", model.lost())
        val page = TextPage(listOf(TextPiece(1, Box(0.1f, 0.5f, 0.5f, 0.53f), "Typed since")), TextSource.UNSEEN)
        rule.runOnUiThread { model.edit(1) { page } }
        assertEquals("What was added with Edit PDF can't be changed any more. Save as a new file to keep both.", model.lost())
        assertEquals("so does typed handwriting", model.lost(), model.lost(converted = true))
        val out = onMain(30) { model.make(TextFormat.PAGES) }.single()
        runBlocking { library.replace(doc.id, out, model.side) }
        assertFalse(MarkupModel.isKept(library.side(now(doc))))
        val again = MarkupModel(app).with(now(doc))
        assertTrue("Edit PDF goes on from the pages with the text", "Typed since" in PDDocument.load(again.files.value.single().file).use { PDFTextStripper().getText(it) })
    }

    private fun sealed() = runBlocking { library.add(signed(pdf("Sealed"))) }
    private fun isSealed(f: File) = PDDocument.load(f).use { PdfTraits.of(it).signed }
    private val asks = "Its digital signature is lost. Save as a new file to keep both."

    @Test
    fun compressAsksBeforeASignatureGoes() {
        val doc = sealed()
        assertTrue(isSealed(library.fileOf(doc)))
        val model = CompressModel(app).with(doc)
        show { CompressScreen(model, it) }
        rule.runOnUiThread { model.compress() }
        rule.until(30) { model.work.value == null && (model.result.value != null || model.message.value != null) }
        assertNull(model.message.value)
        replace(doc, asks)
        assertFalse(isSealed(library.fileOf(now(doc))))
    }

    @Test
    fun getTextAsksBeforeASignatureGoesAndLeavesNoBrokenOne() {
        val doc = sealed().also(::read)
        val model = TextModel(app)
        model.open(listOf(library.uriOf(doc)), null)
        rule.until(30) { model.work.value != null && model.busy.value == null && model.reading.value == null }
        show { TextScreen(model, it) }
        tap("Save")
        rule.until { isThere("Save or share") }
        rule.onNodeWithText("Pages").performClick()
        rule.waitForIdle()
        tap("Replace “Sealed”")
        rule.waitForIdle()
        assertTrue(shown.isEmpty())
        assertTrue(isThere(asks))
        rule.shot("handover-text-asks")
        tap("Replace")
        rule.until(30) { shown.isNotEmpty() }
        assertFalse(isSealed(library.fileOf(now(doc))))
    }

    // After Replace the tool can stay open: a document with a PIN asks for it, and that can be cancelled.

    private fun again(doc: Doc, change: () -> Unit) {
        replace(doc)
        val first = now(doc)
        rule.runOnUiThread(change)
        rule.waitForIdle()
        replace(doc)
        assertTrue("replaced once more", now(doc).changed != first.changed)
    }

    private fun textOf(doc: Doc) = PDDocument.load(library.fileOf(now(doc))).use { PDFTextStripper().getText(it) }

    @Test
    fun aWatermarkCanBeChangedAndReplacedAgain() {
        val doc = document()
        val model = PdfToolsModel(app).with(doc)
        model.watermark.value = Watermark("COPY")
        show { PdfToolScreen(PdfTask.WATERMARK, model, it) }
        again(doc) { model.watermark.value = Watermark("DRAFT") }
        assertEquals(both, texts(now(doc)))
        assertEquals(shops, receipts(now(doc)))
        changeElsewhere(doc)
        staysAsItIs(doc)
    }

    @Test
    fun aSignatureCanBeAddedAndReplacedAgain() {
        val doc = document(signed = false)
        val ink = File(app.cacheDir, "ink.png").also { f -> f.outputStream().use { Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val model = PdfToolsModel(app).with(doc)
        fun sign(page: Int) = model.place(Signature(ink, Color.BLACK, 200, 80), page, 0.2f, 0.2f, 0.3f, 0.1f)
        rule.runOnUiThread { sign(0) }
        show { PdfToolScreen(PdfTask.SIGN, model, it) }
        again(doc) { sign(1) }
        assertTrue(now(doc).signed)
        assertEquals(both, texts(now(doc)))
        PDDocument.load(library.fileOf(now(doc))).use { d -> assertTrue("on both pages", d.pages.all { p -> p.resources.xObjectNames.any() }) }
    }

    @Test
    fun aPasswordCanBeChangedAndReplacedAgain() {
        val doc = document()
        val model = PdfToolsModel(app).with(doc)
        fun type(word: String) { model.password.value = word; model.again.value = word }
        type("made-up")
        show { PdfToolScreen(PdfTask.PROTECT, model, it) }
        again(doc) { type("another") }
        PDDocument.load(library.fileOf(now(doc)), "another").use { assertEquals(2, it.numberOfPages) }
    }

    @Test
    fun compressingAgainReplacesAgain() {
        val doc = sealed()
        val model = CompressModel(app).with(doc)
        fun compress() {
            rule.runOnUiThread { model.compress() }
            rule.until(30) { model.work.value == null && (model.result.value != null || model.message.value != null) }
            assertNull(model.message.value)
        }
        show { CompressScreen(model, it) }
        compress()
        replace(doc, asks)
        read(now(doc))
        rule.runOnUiThread { model.choose(Level.HIGH) }
        compress()
        // The signature is gone already: nothing to ask about.
        replace(doc)
        assertEquals("what was read since", both, texts(now(doc)))
    }

    @Test
    fun editPdfGoesOnAfterReplace() {
        val doc = document()
        val model = MarkupModel(app).with(doc)
        show { MarkupScreen(model, it) }
        fun type(text: String) {
            model.choose(MarkTool.TEXT)
            model.put(Offset(200f, 300f))
            model.change { (it as Words).copy(text = text) }
            model.stop()
        }
        rule.runOnUiThread { type("First words") }
        rule.waitForIdle()
        replace(doc)
        // Read since, with the words on it; then they are taken off again.
        read(now(doc))
        rule.runOnUiThread { model.select(setOf(model.marks.items.single().id)); model.delete() }
        rule.waitForIdle()
        replace(doc)
        assertFalse("First words" in textOf(doc))
        assertEquals(listOf(null, "Bravo corrected"), texts(now(doc)))
    }

    @Test
    fun pagesGoOnAfterReplaceWithTheRightReceipts() {
        val doc = document()
        val model = PagesModel(app).with(doc)
        show { PagesScreen(model, it) }
        val ids = model.edit.value!!.pages.map { it.id }
        rule.runOnUiThread { model.move(setOf(ids[1]), 0) }
        rule.waitForIdle()
        again(doc) { model.turn(setOf(ids[0])) }
        assertEquals(shops.reversed(), receipts(now(doc)))
        assertEquals(listOf("Bravo corrected", null), texts(now(doc)))
        // Turned back: what was read of the turned page doesn't fit any more.
        read(now(doc))
        rule.runOnUiThread { model.undo() }
        rule.waitForIdle()
        replace(doc)
        assertEquals(listOf("Alpha corrected", null), texts(now(doc)))
        // Moving pages out writes the document without them, and not without the last changes.
        rule.runOnUiThread { model.send(setOf(ids[1]), PageTarget.Folder(null, "My files"), move = true, sure = true) {} }
        rule.until(30) { model.busy.value == null && now(doc).pages == 1 }
        assertEquals(listOf("Alpha"), receipts(now(doc)))
    }

    @Test
    fun getTextGoesOnAfterReplace() {
        val doc = sealed().also(::read)
        val model = TextModel(app)
        model.open(listOf(library.uriOf(doc)), null)
        rule.until(30) { model.work.value != null && model.busy.value == null && model.reading.value == null }
        show { TextScreen(model, it) }
        fun replaceText(first: Boolean) {
            val had = shown.size
            tap("Save")
            rule.until { isThere("Save or share") }
            rule.onNodeWithText("Pages").performClick()
            rule.waitForIdle()
            tap("Replace “Sealed”")
            rule.waitForIdle()
            if (first) tap("Replace")
            rule.until(30) { shown.size > had }
        }
        replaceText(first = true)
        rule.runOnUiThread { model.edit(1) { it.copy(parts = listOf(TextPiece(1, Box(0.1f, 0.5f, 0.5f, 0.53f), "Typed since"))) } }
        rule.waitForIdle()
        // Nothing left to ask about.
        replaceText(first = false)
        assertEquals(listOf("Alpha corrected", "Typed since"), texts(now(doc)))
        assertTrue("Typed since" in textOf(doc))
    }
}
