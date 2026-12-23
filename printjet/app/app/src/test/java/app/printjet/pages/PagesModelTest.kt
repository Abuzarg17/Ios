package app.printjet.pages

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.Corners
import app.printjet.ui.PageInView
import app.printjet.ui.Shortcut
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the Pages tool does with a document, and with the others in My files. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PagesModelTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val five = listOf("alpha", "bravo", "charlie", "delta", "echo")
    private lateinit var model: PagesModel

    @Before
    fun setUp() {
        PdfTools.init(app)
        model = PagesModel(app)
    }

    @After
    fun tearDown() = runBlocking { library.delete(library.docs.value.map { it.id }) }

    private fun wait(what: String = "the work", done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("$what: ${model.message.value}", System.currentTimeMillis() < end)
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun idle() = wait { shadowOf(Looper.getMainLooper()).idle(); model.busy.value == null }

    private fun open(uri: Uri, shortcut: Shortcut? = null) {
        model.open(listOf(uri), shortcut)
        wait("opening") { model.edit.value != null && model.busy.value == null }
    }

    private fun keep(name: String, words: List<String> = five): Doc = runBlocking { library.add(wordPdf(app, name, words)) }

    private val ids get() = model.edit.value!!.pages.map { it.id }
    private val order get() = model.edit.value!!.pages.map { five[it.part.index] }
    private fun words(doc: Doc) = wordsOf(library.fileOf(library.docs.value.first { it.id == doc.id }))
    private fun at(vararg n: Int) = n.map { ids[it] }.toSet()

    @Test
    fun severalPagesMoveAsOneBlockInTheirOwnOrder() {
        open(library.uriOf(keep("order")))
        val block = at(4, 1)
        model.move(block, 0)
        assertEquals(listOf("bravo", "echo", "alpha", "charlie", "delta"), order)
        model.move(block, 2)
        assertEquals(listOf("alpha", "charlie", "bravo", "echo", "delta"), order)
        model.undo()
        model.undo()
        assertEquals(five, order)
        assertEquals(false to true, model.history.value)
        model.redo()
        assertEquals("bravo", order[0])
        assertTrue(model.saved.value != model.edit.value)
    }

    /** For Share: it is as private as the document, and says so. */
    @Test
    fun pagesTakenOutAreAsPrivateAsTheDocument() {
        val doc = keep("secret").let { d -> runBlocking { library.update(d.id) { it.copy(lock = ItemLock("1", false)) } }!! }
        for (open in listOf(library.uriOf(doc), library.uriOf(keep("open")))) {
            open(open)
            var made: File? = null
            model.extract(at(1)) { made = it }
            wait { made != null && model.busy.value == null }
            assertEquals(library.isPrivate(listOf(open)), library.isPrivate(listOf(Uri.fromFile(made!!))))
            model.close()
        }
    }

    @Test
    fun turningAllPagesAddsTheAngleToTheirOwn() {
        open(library.uriOf(keep("turn")))
        model.turn(at(1))
        model.go(Place.One(ids[0]))
        model.turnOne(ids[0])
        model.turnOne(ids[0])
        assertEquals(listOf(180, 90, 0, 0, 0), model.edit.value!!.pages.map { it.turn })
        model.notice.value!!.run()
        assertEquals("both taps, on top of what each had", listOf(180, 270, 180, 180, 180), model.edit.value!!.pages.map { it.turn })
        // What was said about the first turn is over: the next one counts from new.
        model.turnOne(ids[0])
        model.notice.value!!.run()
        assertEquals(listOf(270, 0, 270, 270, 270), model.edit.value!!.pages.map { it.turn })
    }

    @Test
    fun deletedPagesComeBackAndTheNeighbourShows() {
        open(library.uriOf(keep("delete")))
        model.go(Place.One(ids[1]))
        model.delete(at(1))
        assertEquals(listOf("alpha", "charlie", "delta", "echo"), order)
        assertEquals("the next page", Place.One(ids[1]), model.place.value)
        model.notice.value!!.run()
        assertEquals(five, order)
        model.see(ids[4])
        model.delete(at(4))
        assertEquals("the one before the last", Place.One(ids[3]), model.place.value)
        model.delete(ids.toSet())
        assertEquals("never all", 4, ids.size)
    }

    @Test
    fun addedPagesGoToTheEnd() {
        open(library.uriOf(keep("add")))
        model.addBlank(PageSize.A5)
        idle()
        val picture = File(app.cacheDir, "photo.png").also { f -> f.outputStream().use { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        model.addPictures(listOf(picture))
        idle()
        model.add(listOf(Uri.fromFile(wordPdf(app, "more", listOf("one", "two")))), single = false)
        wait { ids.size == 9 && model.busy.value == null }
        model.openNumbers()
        val out = runBlockingOffMain { model.make().single() }
        assertEquals(five + listOf("6", "7", "one", "two"), wordsOf(out))
        assertEquals("the new pages have numbers too", 9, model.edit.value!!.pages.size)
        assertFalse("PrintJet's own copy of the picture isn't needed any more", picture.exists())
        assertEquals("Replace still works on the first", "add", model.own()?.name)
    }

    @Test
    fun aPictureThatCannotBeReadAddsNothing() {
        open(library.uriOf(keep("bad")))
        model.addPictures(listOf(File(app.cacheDir, "no.jpg").also { it.writeText("not a picture") }))
        wait { model.message.value != null }
        assertEquals("This picture can't be read.", model.message.value)
        assertEquals(5, ids.size)
        assertEquals(model.saved.value, model.edit.value)
    }

    @Test
    fun copiesGoToTheEndOfAnotherDocumentWithItsNumbers() {
        val target = keep("target", listOf("one", "two"))
        open(library.uriOf(target))
        model.openNumbers()
        model.number(Numbering(format = NumberFormat.OF))
        val numbered = runBlockingOffMain { model.make().single() }
        runBlocking { library.replace(target.id, numbered) }
        model.close()
        wait { model.edit.value == null }

        val from = keep("from")
        open(library.uriOf(from))
        model.send(at(3, 0), PageTarget.Document(library.docs.value.first { it.id == target.id }), move = false) { error("stays open") }
        idle()
        assertEquals(listOf("one", "two", "alpha", "delta"), words(target))
        val texts = com.tom_roush.pdfbox.pdmodel.PDDocument.load(library.fileOf(target)).use { com.tom_roush.pdfbox.text.PDFTextStripper().getText(it) }
        for (n in 1..4) assertTrue(texts, "Page $n of 4" in texts)
        assertEquals(five, words(from))
        assertEquals("2 pages copied to “target”", model.notice.value?.text)
        assertTrue(model.chosen.value.isEmpty())
    }

    @Test
    fun copyingIntoTheSameDocumentDuplicatesAndMovingIsRefused() {
        val doc = keep("same")
        open(library.uriOf(doc))
        model.send(at(1), PageTarget.Document(doc), move = true) { error("stays open") }
        assertNotNull(model.message.value)
        assertEquals(5, ids.size)
        model.send(at(1, 2), PageTarget.Document(doc), move = false) { error("stays open") }
        assertEquals(five + listOf("bravo", "charlie"), order)
        assertEquals(7, ids.toSet().size)
    }

    @Test
    fun movedPagesLeaveTheFileAtOnceButOtherChangesWaitForSave() {
        val doc = keep("move")
        val folder = runBlocking { library.addFolder("Folder") }
        open(library.uriOf(doc))
        model.move(at(4), 0)
        model.send(ids.take(2).toSet(), PageTarget.Folder(folder.id, "Folder"), move = true) { error("stays open") }
        idle()
        val new = library.docs.value.single { it.folder == folder.id && !it.isFolder }
        assertEquals("in the order shown", listOf("echo", "alpha"), words(new))
        assertEquals(listOf("bravo", "charlie", "delta"), words(doc))
        assertEquals(listOf("bravo", "charlie", "delta"), order)
        // The moved pages can be brought back here; they are then in both.
        model.undo()
        assertEquals(5, ids.size)
        val out = runBlockingOffMain { model.make().single() }
        assertEquals(listOf("echo", "alpha", "bravo", "charlie", "delta"), wordsOf(out))
    }

    @Test
    fun aDocumentWithoutPagesIsGone() {
        val doc = keep("all")
        open(library.uriOf(doc))
        var left = false
        model.send(ids.toSet(), PageTarget.Folder(null, "My files"), move = true) { left = true }
        wait { left }
        assertNotNull("in the bin", library.docs.value.firstOrNull { it.id == doc.id }?.binned)
        assertEquals(five, words(library.docs.value.single { it.id != doc.id }))

        val other = keep("other")
        model.close()
        wait { model.edit.value == null }
        open(library.uriOf(other))
        left = false
        model.deleteDocument { left = true }
        wait { left }
        assertNotNull(library.docs.value.first { it.id == other.id }.binned)
    }

    @Test
    fun splittingMakesDocumentsBesideThisOne() {
        val folder = runBlocking { library.addFolder("Here") }
        val doc = runBlocking { library.add(wordPdf(app, "split", five), folder = folder.id) }
        open(library.uriOf(doc))
        var made = 0
        model.split(listOf(at(1, 3)), remove = false) { made = it }
        wait { made == 1 && model.busy.value == null }
        assertEquals(listOf("bravo", "delta"), words(library.docs.value.single { it.name == "split 2 pages" }))
        assertEquals(five, words(doc))
        model.split(ids.map { setOf(it) }, remove = true) { made = it }
        wait { made == 5 && model.busy.value == null }
        five.forEachIndexed { i, w -> library.docs.value.single { it.name == "split page ${i + 1}" }.let { assertEquals(listOf(w), words(it)); assertEquals(folder.id, it.folder) } }
        assertNotNull(library.docs.value.first { it.id == doc.id }.binned)
    }

    @Test
    fun workThatIsLeftDoesNotReportToTheNextScreen() {
        open(library.uriOf(keep("left")))
        model.split(ids.map { setOf(it) }, remove = true) { error("the screen is gone") }
        model.close()
        wait { model.edit.value == null && model.busy.value == null }
        val end = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        assertNull("the document stays", library.docs.value.first { it.name == "left" }.binned)
    }

    @Test
    fun aScanKeepsItsPagesWhereTheyCanFollow() {
        val doc = runBlocking { scanIn(app, library, "scan", five) }
        assertTrue(doc.scanned)
        open(library.uriOf(doc))
        model.move(at(4), 0)
        model.turn(at(1))
        model.delete(at(2))
        assertTrue(model.keepsScan(model.edit.value!!))
        val out = runBlockingOffMain { model.make().single() }
        runBlocking { library.replace(doc.id, out, model.side()) }
        assertEquals(listOf("echo" to 0, "alpha" to 90, "charlie" to 0, "delta" to 0), scanPages(library, doc))
        assertEquals(listOf("echo", "alpha", "charlie", "delta"), words(doc))
        assertTrue(library.docs.value.first { it.id == doc.id }.scanned)

        model.duplicate(at(0))
        assertFalse("a page twice isn't in the scan", model.keepsScan(model.edit.value!!))
        runBlockingOffMain { model.make() }
        assertNull(runBlocking { model.side() })
    }

    @Test
    fun movingPagesOutOfAScanLeavesTheOthersEditable() {
        val doc = runBlocking { scanIn(app, library, "scan2", five) }
        open(library.uriOf(doc))
        model.send(at(0), PageTarget.Folder(null, "My files"), move = true) { error("stays open") }
        idle()
        assertEquals(five.drop(1).map { it to 0 }, scanPages(library, doc))
        // Undo and save: the page is back in both, though the file was written without it.
        model.undo()
        val out = runBlockingOffMain { model.make().single() }
        runBlocking { library.replace(doc.id, out, model.side()) }
        assertEquals(five.map { it to 0 }, scanPages(library, doc))
        assertEquals(five, words(doc))
    }

    @Test
    fun shortcutsGoStraightToTheirPart() {
        val uri = library.uriOf(keep("short"))
        open(uri, Shortcut.NUMBERING)
        assertEquals(Place.Numbers, model.place.value)
        assertEquals("numbers at once", Numbering(), model.edit.value!!.numbering)
        model.close()
        wait { model.edit.value == null }
        open(uri, Shortcut.FOOTER)
        assertEquals(Place.Foot, model.place.value)
        model.close()
        wait { model.edit.value == null }
        open(uri, Shortcut.ADD_PAGE)
        assertTrue(model.adding.value)
        assertEquals(Place.Grid, model.place.value)
    }

    @Test
    fun theLastNumbersAndFooterAreUsedAgain() {
        val uri = library.uriOf(keep("last"))
        open(uri, Shortcut.NUMBERING)
        model.number(Numbering(NumberFormat.PAGE, size = 100, side = Side.RIGHT, top = true, color = 0xFFCB160D.toInt(), first = false))
        model.go(Place.Foot)
        model.foot(model.footer().copy(text = "Made up", letters = Letters.CAVEAT, side = Side.CENTRE))
        model.close()
        wait { model.edit.value == null }
        open(uri, Shortcut.NUMBERING)
        assertEquals("on all pages: the last document may have had a cover", Numbering(NumberFormat.PAGE, 100, Side.RIGHT, true, 0xFFCB160D.toInt(), true), model.edit.value!!.numbering)
        assertEquals("the look, not the text", Footer(letters = Letters.CAVEAT, side = Side.CENTRE), model.footer())
        assertNull(model.edit.value!!.footer)
        model.foot(model.footer().copy(text = "Again"))
        model.foot(model.footer().copy(text = "Again!"))
        model.foot(model.footer().copy(text = " "))
        assertNull("no text, no footer", model.edit.value!!.footer)
    }

    @Test
    fun oneSliderIsOneStep() {
        open(library.uriOf(keep("slider")), Shortcut.NUMBERING)
        for (n in 64..200 step 8) model.number(model.edit.value!!.numbering!!.copy(size = n))
        model.go(Place.Grid)
        model.undo()
        assertEquals(64, model.edit.value!!.numbering!!.size)
        model.undo()
        assertNull(model.edit.value!!.numbering)
        assertEquals(false to true, model.history.value)
    }

    @Test
    fun aFrameAroundTheWholePageTakesTheCropOff() {
        open(library.uriOf(keep("crop")))
        fun crop(c: Corners) {
            var done = false
            model.crop(mapOf(ids[0] to c)) { done = true }
            // The model is still busy for a moment after it says so, and takes no second crop then.
            wait { done && model.busy.value == null }
        }
        crop(Corners.all(595f, 842f).copy(topLeft = Offset(100f, 50f), topRight = Offset(595f, 52f), bottomLeft = Offset(101f, 842f)))
        val straight = model.edit.value!!.pages[0]
        assertNull("only hidden", straight.crop!!.flat)
        assertEquals(495f to 792f, straight.shown)
        crop(Corners(Offset(100f, 50f), Offset(500f, 90f), Offset(480f, 700f), Offset(60f, 640f)))
        assertNotNull("a picture", model.edit.value!!.pages[0].crop!!.flat)
        crop(Corners.all(595f, 842f))
        assertNull(model.edit.value!!.pages[0].crop)
    }

    @Test
    fun aFrameTurnsWithItsPage() {
        val c = Corners(Offset(10f, 20f), Offset(90f, 20f), Offset(90f, 180f), Offset(10f, 180f))
        assertEquals(Corners(Offset(20f, 10f), Offset(180f, 10f), Offset(180f, 90f), Offset(20f, 90f)), c.turned(90, 100f, 200f))
        for (by in listOf(0, 90, 180, 270)) {
            val (w, h) = if (by % 180 == 0) 100f to 200f else 200f to 100f
            assertEquals("$by", c, c.turned(by, 100f, 200f).turned((360 - by) % 360, w, h))
        }
    }

    /** The model's work goes through the main thread, which must not wait for it. */
    private fun <T> runBlockingOffMain(block: suspend () -> T): T {
        var result: Result<T>? = null
        Thread { result = runCatching { runBlocking { block() } } }.start()
        wait { result != null }
        return result!!.getOrThrow()
    }

    /** A PDF in My files that asks for "garden" when it is opened. */
    private fun locked(name: String): Doc = File(app.cacheDir, "$name-locked.pdf").let { f ->
        PdfTools.protect(wordPdf(app, name, five), f, "garden")
        runBlocking { library.add(f, name = name) }
    }

    @Test
    fun aDocumentThatPagesLeaveKeepsItsPassword() {
        val doc = locked("pw")
        model.open(listOf(library.uriOf(doc)), null)
        wait { model.locked.value != null }
        model.unlock("garden")
        wait { model.edit.value != null && model.busy.value == null }
        model.send(at(0), PageTarget.Folder(null, "My files"), move = true) { error("stays open") }
        idle()
        assertNull(model.message.value)
        assertNull("nothing to ask", model.unprotects.value)
        val file = library.fileOf(library.docs.value.first { it.id == doc.id })
        assertTrue(runCatching { com.tom_roush.pdfbox.pdmodel.PDDocument.load(file).close() }.isFailure)
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(file, "garden").use { assertEquals(4, it.numberOfPages) }
    }

    @Test
    fun aDocumentWithLimitsIsOnlyWrittenAnewAfterAsking() {
        val limited = File(app.cacheDir, "limited.pdf")
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(wordPdf(app, "limits", listOf("one"))).use { d ->
            d.protect(com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner", "", com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()))
            d.save(limited)
        }
        val target = runBlocking { library.add(limited, name = "limits") }
        val before = library.fileOf(target).readBytes()
        open(library.uriOf(keep("from")))
        model.send(at(0), PageTarget.Document(target), move = false) { error("stays open") }
        wait { model.unprotects.value != null && model.busy.value == null }
        assertEquals("limits", model.unprotects.value!!.name)
        assertTrue("as it was", before.contentEquals(library.fileOf(target).readBytes()))
        model.unprotects.value!!.goOn()
        model.asked()
        idle()
        assertEquals(listOf("one", "alpha"), words(target))
    }

    @Test
    fun whatTheDocumentsLoseIsAskedAboutBeforePagesMove() {
        val from = runBlocking { library.add(signed(wordPdf(app, "Contract", five))) }
        val to = keep("Letters", listOf("one")).also { keepObjects(library, it) }
        open(library.uriOf(from))
        fun files() = listOf(from, to).map { library.fileOf(it).readBytes().toList() }
        val before = files()
        model.send(at(0), PageTarget.Document(to), move = true) { error("stays open") }
        wait { model.unprotects.value != null && model.busy.value == null }
        assertNull("no password", model.unprotects.value!!.name)
        val objects = "What was added to “Letters” with Edit PDF stays, but can't be changed any more."
        assertEquals(listOf(objects, "“Contract” is digitally signed. The signature won't be valid any more."), model.unprotects.value!!.lost)
        assertEquals("nothing is done yet", before, files())
        model.unprotects.value!!.goOn()
        model.asked()
        idle()
        assertEquals(listOf("one", "alpha") to five.drop(1), words(to) to words(from))
        // Both are gone now, so there is nothing to ask any more.
        model.send(at(0), PageTarget.Document(to), move = true) { error("stays open") }
        idle()
        assertNull(model.unprotects.value)
        assertEquals(listOf("one", "alpha", "bravo"), words(to))
        // A copy leaves this one alone.
        val other = runBlocking { library.add(signed(wordPdf(app, "Other", five))) }
        model.close()
        open(library.uriOf(other))
        model.send(at(0), PageTarget.Document(to), move = false) { error("stays open") }
        idle()
        assertNull(model.unprotects.value)
    }

    @Test
    fun pagesThatArrivedButCannotGoHereAreSaidSo() {
        val from = keep("From")
        val to = keep("To", listOf("one"))
        open(library.uriOf(from))
        model.tap(ids[0])
        // As soon as the pages are in the other document, this one can't be written any more.
        val spoil = CoroutineScope(Dispatchers.Unconfined).launch { library.docs.collect { if (library.tree[to.id]?.pages == 2) library.fileOf(from).run { delete(); mkdirs(); resolve("x").createNewFile() } } }
        model.send(at(0), PageTarget.Document(to), move = true) { error("stays open") }
        idle()
        spoil.cancel()
        assertEquals("1 page copied to “To”, but it couldn't be removed here. The phone may be full.", model.message.value)
        assertEquals("no tick invites to do it again", emptySet<Long>(), model.chosen.value)
        assertEquals(listOf("one", "alpha"), words(to))
        assertEquals("they are still here", five, order)
        assertNull(model.notice.value)
    }

    @Test
    fun partsThatAreThereWhileTheDocumentCannotGoAreSaidSo() {
        val doc = keep("Whole")
        open(library.uriOf(doc))
        model.chooseAll(true)
        val list = File(library.fileOf(doc).parentFile!!.parentFile, "index.json.part")
        val spoil = CoroutineScope(Dispatchers.Unconfined).launch { library.docs.collect { all -> if (all.any { it.name == "Whole page 5" }) list.mkdirs() } }
        model.split(ids.map { setOf(it) }, remove = true) { error("not done") }
        idle()
        spoil.cancel()
        list.deleteRecursively()
        assertEquals("The new documents are in My files, but “Whole” couldn't be deleted. The phone may be full.", model.message.value)
        assertEquals(emptySet<Long>(), model.chosen.value)
        assertNull(library.tree[doc.id]!!.binned)
        assertEquals(5, library.docs.value.count { it.name.startsWith("Whole page") })
    }

    private fun picture(name: String) = File(app.cacheDir, "$name.png").also { f -> f.outputStream().use { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }

    @Test
    fun picturesWithoutADocumentBecomeOne() {
        model.addPictures(listOf(picture("p1"), picture("p2")))
        wait {
            if (model.edit.value == null) assertEquals("in no document yet: leaving asks", 1, model.coming.value)
            model.edit.value != null && model.busy.value == null
        }
        wait { model.coming.value == 0 }
        assertEquals(2, ids.size)
        assertEquals("New pages", model.files.value.single().name)
        assertNull("nothing to go back to: leaving asks", model.saved.value)
    }

    /** The document could be open before addPictures looked, which then waited for ever. Seen only on a busy machine, so this makes one. */
    @Test
    fun picturesThatBecomeADocumentAreNeverLeftComing() {
        assumeTrue("takes every core for minutes: PRINTJET_STRESS=1", System.getenv("PRINTJET_STRESS") != null)
        val spin = AtomicBoolean(true)
        val spinners = List(Runtime.getRuntime().availableProcessors() * 2) { thread { while (spin.get()) Unit } }
        try {
            repeat(200) {
                model = PagesModel(app)
                model.addPictures(listOf(picture("s$it")))
                wait("try $it") { model.edit.value != null && model.coming.value == 0 }
                model.close()
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            spin.set(false)
            spinners.forEach { it.join() }
        }
    }

    @Test
    fun picturesWaitForWhatIsBeingDone() {
        open(library.uriOf(keep("busy")))
        model.addBlank(PageSize.A5)
        assertNotNull(model.busy.value)
        model.addPictures(listOf(picture("p3")))
        assertEquals("on their way: leaving asks", 1, model.coming.value)
        wait { ids.size == 7 && model.busy.value == null && model.coming.value == 0 }
        // Whoever leaves gives them up: the next document has nothing to ask.
        model.addPictures(listOf(picture("p4")))
        model.close()
        wait { model.coming.value == 0 && model.edit.value == null }
    }

    /** The screen says which of the chosen pictures couldn't be copied once it has handed over the others. */
    @Test
    fun whatIsSaidAboutOtherPicturesStays() {
        val some = "1 picture can't be read."
        open(library.uriOf(keep("some")))
        model.addPictures(listOf(picture("p5")))
        model.say(some)
        wait { ids.size == 6 && model.coming.value == 0 }
        assertEquals(some, model.message.value)
        // Also if they have to wait for something else, which begins with a clean slate.
        model.addBlank(PageSize.A5)
        assertNull(model.message.value)
        model.addPictures(listOf(picture("p6")))
        model.say(some)
        wait { ids.size == 8 && model.coming.value == 0 }
        assertEquals(some, model.message.value)
        // And if Android closed PrintJet behind the gallery: then they become a document.
        model = PagesModel(app)
        model.addPictures(listOf(picture("p7")))
        model.say(some)
        wait { model.edit.value != null && model.coming.value == 0 }
        assertEquals(some, model.message.value)
    }

    @Test
    fun pagesMovedOutOfAFileFromElsewhereAreAChange() {
        open(Uri.fromFile(wordPdf(app, "elsewhere", five)))
        model.send(at(0), PageTarget.Folder(null, "My files"), move = true) { error("stays open") }
        idle()
        assertEquals(4, ids.size)
        assertTrue("the file still has them: leaving asks", model.saved.value != model.edit.value)
    }

    @Test
    fun aSplitThatIsLeftMakesNothing() {
        val part = keep("part")
        open(library.uriOf(part))
        val before = library.docs.value.size
        // My files is held by another change, so the parts can't be in it before the tool is left.
        val holds = CountDownLatch(1)
        val left = CountDownLatch(1)
        val other = CoroutineScope(Dispatchers.IO).launch { library.update(part.id) { holds.countDown(); left.await(); it } }
        holds.await()
        model.split(ids.map { setOf(it) }, remove = false) { error("the screen is gone") }
        wait { model.busy.value != null }
        model.close()
        left.countDown()
        runBlocking { other.join() }
        wait { model.edit.value == null && model.busy.value == null }
        val end = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        assertEquals(before, library.docs.value.size)
        assertNull("nothing more is said", model.message.value)
    }

    @Test
    fun undoAfterRemovingTheFooterBringsTheTextBack() {
        open(library.uriOf(keep("undo")), Shortcut.FOOTER)
        model.foot(Footer("Gar"))
        model.foot(Footer("Garden"))
        model.removeFooter()
        assertNull(model.edit.value!!.footer)
        model.undo()
        assertEquals("Garden", model.edit.value!!.footer?.text)
        model.openNumbers()
        model.number(model.edit.value!!.numbering!!.copy(size = 99))
        model.number(null)
        model.undo()
        assertEquals(99, model.edit.value!!.numbering?.size)
    }

    @Test
    fun aHeldPageJoinsTheChosenOnes() {
        open(library.uriOf(keep("hold")))
        assertEquals("alone", at(3), model.hold(ids[3]))
        assertTrue(model.chosen.value.isEmpty())
        model.tap(ids[0])
        assertEquals(at(0, 3), model.hold(ids[3]))
        assertEquals("and stays ticked", at(0, 3), model.chosen.value)
        model.chooseAll(true)
        model.tap(ids[2])
        assertEquals("with the last one they would be all there are", emptySet<Long>(), model.hold(ids[2]))
        assertEquals("ticking it is left to the tap", at(0, 1, 3, 4), model.chosen.value)
    }

    @Test
    fun turnAllPagesCanWaitWhileOthersAreLookedAt() {
        open(library.uriOf(keep("stay")))
        model.go(Place.One(ids[0]))
        model.turnOne(ids[0])
        model.see(ids[1])
        assertTrue(model.notice.value!!.stays)
        model.note(Notice("gone") {})
        model.see(ids[2])
        assertNull("others go", model.notice.value)
    }

    @Test
    fun itStartsAtThePageThatWasRead() {
        val doc = keep("read")
        PageInView.leave(library.uriOf(doc), 3)
        open(library.uriOf(doc))
        assertEquals(3, model.first)
        assertEquals(ids[3], model.look.value)
    }

    @Test
    fun framesAreAddedToThoseThatCameMeanwhile() {
        open(library.uriOf(keep("frames")))
        val (a, b) = Corners.all(100f, 100f) to Corners.all(200f, 200f)
        model.framed(ids[0], a)
        model.framed(ids[0], b)
        assertEquals(listOf(a, b), model.frames.value[ids[0]])
    }

    @Test
    fun aCropThatIsLeftChangesNothing() {
        open(library.uriOf(keep("leave")))
        model.go(Place.Cropping(ids[0]))
        model.crop(mapOf(ids[0] to Corners(Offset(100f, 50f), Offset(500f, 90f), Offset(480f, 700f), Offset(60f, 640f)))) { error("was left") }
        model.leaveCrop(ids[0])
        idle()
        assertEquals(Place.One(ids[0]), model.place.value)
        assertNull(model.edit.value!!.pages[0].crop)
    }

    @Test
    fun aNameFromElsewhereIsCleaned() {
        val long = "a/b:" + "c".repeat(300)
        val doc = keep("x").let { d -> runBlocking { library.update(d.id) { it.copy(name = long) } }!! }
        open(library.uriOf(doc))
        for (name in listOf(model.names().single(), model.nameFor(at(0)))) {
            assertFalse(name, '/' in name)
            assertTrue("${name.length}", name.toByteArray().size < 250)
        }
        assertTrue(model.nameFor(at(0)).endsWith(" page 1"))
    }

    @Test
    fun aBinnedDocumentIsNotReplaced() {
        val doc = keep("binned")
        open(library.uriOf(doc))
        assertEquals(doc.id, model.own()?.id)
        runBlocking { library.bin(listOf(doc.id)) }
        assertNull(model.own())
    }
}
