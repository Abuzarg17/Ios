package app.printjet.text

import android.app.Application
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.Claude
import app.printjet.ai.FakeClaude
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.ui.PageInView
import app.printjet.word.HtmlPdf
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPowerManager

/** Get text from opening a document to saving it: what is read, kept, corrected and written. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class TextModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val letters = Letters(Letters.INVOICE, Letters.LETTER, Letters.NOTE)
    private val store = ViewModelStore()
    private val model by lazy { new() }

    private fun new() = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[TextModel::class.java]

    @Before
    fun before() {
        PdfTools.init(app)
        DocText.reader = letters
        Languages.choose(app, Languages(setOf(Language.ENGLISH)))
    }

    @After
    fun after() {
        store.clear()
        DocText.reader = TextReader.MlKit
        app.getSharedPreferences("printjet-text", 0).edit().clear().commit()
        app.getSharedPreferences("printjet-docscan", 0).edit().clear().commit()
    }

    private fun last() = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[TextModel::class.java].message.value

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!done()) {
            assertTrue("timed out: $what; message: ${last()}", System.currentTimeMillis() < end)
            // The clock goes on, too: some things wait a moment for more letters to be typed.
            ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
            Thread.sleep(10)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun quiet() = until("quiet") { model.work.value != null && model.busy.value == null && model.reading.value == null }

    private fun add(name: String, make: (File) -> File): Doc = runBlocking { library.add(make(File(tmp.root, "$name.pdf"))) }

    private fun open(doc: Doc) {
        model.open(listOf(library.uriOf(doc)), null)
        until("open") { model.work.value?.from == library.uriOf(doc) }
        quiet()
    }

    /** Runs [block] off the main thread, as the screens' coroutines do, while the main thread works. */
    private fun <T> make(block: suspend () -> T): T {
        var result: Result<T>? = null
        Thread { result = runCatching { runBlocking { block() } } }.start()
        until("made") { result != null }
        return result!!.getOrThrow()
    }

    /** A file in the folder of what is open, or null. */
    private fun own(name: String): File? = File(app.noBackupFilesDir, "text").walkTopDown().firstOrNull { it.name == name }

    private fun line(page: Int, text: String) = model.pages.value[page]!!.parts.filterIsInstance<TextPiece>().first { it.text.startsWith(text) }

    private fun correct(page: Int, from: String, to: String) = line(page, from).let { l -> model.edit(page, l.id) { it.with(l.copy(text = to)) } }

    private fun textIn(f: File) = OwnText.of(f)

    @Test
    fun readsWhatIsMissingAndKeepsIt() {
        val doc = add("Letters", letters::scan)
        open(doc)
        assertEquals(listOf(0, 1, 2), letters.read.map { it.first })
        assertTrue(model.pages.value[1]!!.text.startsWith("Dear Ms Carter,\nthank you"))
        assertTrue("a table", model.pages.value[0]!!.parts.any { it is TextTable })
        assertEquals("search finds it", 3, DocText.known(library, doc)!!.size)
        assertTrue("asks once about reading in the background", model.offer.value)
        model.answerOffer(false)

        letters.read.clear()
        open(doc)
        assertEquals("nothing is read twice", emptyList<Any>(), letters.read)
        assertFalse(model.offer.value)

        // One page is missing: only that one is read.
        DocText.keepLayout(library, doc, model.pages.value.toMutableList<TextPage?>().also { it[1] = null })
        open(doc)
        assertEquals(listOf(1), letters.read.map { it.first })
    }

    @Test
    fun oneFailingPageLeavesTheOthers() {
        letters.before = { if (it == 1) error("smudged") }
        val doc = add("Letters", letters::scan)
        open(doc)
        assertEquals("Page 2 couldn't be read. The others are here.", model.message.value)
        assertEquals(listOf(true, false, true), model.pages.value.map { it != null })
        assertNull("not read to the end", DocText.known(library, doc))
        letters.before = {}
        model.readRest()
        quiet()
        assertNotNull(DocText.known(library, doc))
    }

    @Test
    fun stoppingKeepsWhatIsRead() {
        val waits = CountDownLatch(1)
        letters.before = { if (it == 1) waits.await() }
        val doc = add("Letters", letters::scan)
        model.open(listOf(library.uriOf(doc)), null)
        until("page 2") { model.reading.value?.page == 2 }
        assertEquals(Reading(2, 3, 1, 3, false), model.reading.value)
        assertEquals(33, model.reading.value!!.percent)

        // The notification outside PrintJet.
        val intent = shadowOf(app).nextStartedService
        assertEquals(ReadingService::class.java.name, intent.component?.className)
        val service = Robolectric.buildService(ReadingService::class.java, intent).create().startCommand(0, 1)
        assertEquals("Page 2 of 3", shadowOf(service.get()).lastForegroundNotification.extras.getString("android.text"))
        assertTrue(ReadingService.active)
        assertFalse(app.getSystemService(NotificationManager::class.java).getNotificationChannel("reading").canShowBadge())

        model.stop()
        waits.countDown()
        quiet()
        assertEquals(listOf(true, false, false), model.pages.value.map { it != null })
        assertEquals(listOf(true, false, false), DocText.layout(library, doc).map { it != null })
        assertTrue("the notification goes", shadowOf(service.get()).isStoppedBySelf)
    }

    @Test
    fun stoppingDoesntWaitForThePageThatIsRead() {
        val there = CountDownLatch(1)
        val first = CountDownLatch(1)
        letters.before = { if (it == 1) { there.countDown(); first.await() } }
        val doc = add("Letters", letters::scan)
        model.open(listOf(library.uriOf(doc)), null)
        until("page 2") { there.count == 0L }
        model.stop()
        assertNull("at once", model.reading.value)

        // Another reading, also after a second Stop, begins once that page is done. It isn't ended by it and doesn't take it.
        val again = CountDownLatch(1)
        val second = CountDownLatch(1)
        letters.before = { if (it == 1) { again.countDown(); second.await() } }
        model.readRest()
        model.stop()
        model.readRest()
        repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertEquals("one at a time", 1L, again.count)
        first.countDown()
        until("page 2 again") { assertNotNull(model.reading.value); again.count == 0L }
        assertEquals(Reading(2, 3, 0, 2, false), model.reading.value)
        assertNull(model.pages.value[1])
        second.countDown()
        quiet()
        assertEquals(listOf(0, 1, 1, 2), letters.read.map { it.first })
        assertTrue(model.pages.value.none { it == null })
    }

    @Test
    fun leavingDoesntWaitForThePageThatIsRead() {
        val there = CountDownLatch(1)
        val ends = CountDownLatch(1)
        letters.before = { there.countDown(); ends.await() }
        model.open(listOf(library.uriOf(add("Letters", letters::scan))), null)
        until("page 1") { there.count == 0L }
        model.close()
        assertNull("whoever comes back begins anew", model.work.value)
        ends.countDown()
        until("cleared") { !File(app.noBackupFilesDir, "text").exists() }
        assertNull(model.work.value)
    }

    @Test
    fun anotherLanguageReadsTheScansAgainButNotTypedPages() {
        val doc = add("Both") { f ->
            val typed = Letters.typed(File(tmp.root, "typed.pdf"), "This page was written on a computer")
            f.also { PdfTools.merge(listOf(letters.scan(File(tmp.root, "scan.pdf")), typed), it) }
        }
        open(doc)
        assertEquals(TextSource.SEEN, model.pages.value[3]!!.source)
        letters.read.clear()
        model.choose(Languages(setOf(Language.JAPANESE)))
        quiet()
        assertEquals(listOf(0, 1, 2).map { it to OcrScript.JAPANESE }, letters.read)
        assertEquals("This page was written on a computer", model.pages.value[3]!!.text)

        // A correction can't change the words that are printed there.
        correct(3, "This page", "Something else")
        assertEquals(listOf(3), model.fixed())
        val made = make { model.make(TextFormat.PAGES) }.single()
        assertEquals("This page was written on a computer", textIn(made)[3]!!.text)
        assertTrue(make { model.make(TextFormat.TEXT) }.single().readText().endsWith("Something else\n"))
    }

    @Test
    fun aScanWithAPrintedLineIsReadAndATitlePageKeepsItsWords() {
        var found = LittleTextTest.LETTER
        DocText.reader = TextReader { b, _ -> PageText(b.width, b.height, found.mapIndexed { i, l -> TextLine(l, 100f, 200f + 60 * i, 100f + 20 * l.length, 230f + 60 * i) }) }
        open(add("Scan") { LittleTextTest.scan(it, LittleTextTest.LINE) })
        assertEquals(LittleTextTest.LETTER.joinToString("\n"), model.pages.value.single()!!.text)
        assertEquals(TextSource.PHONE, model.pages.value.single()!!.source)

        found = listOf("Annua1 Rep0rt of the Garden C1ub")
        val doc = add("Title") { LittleTextTest.scan(it, LittleTextTest.TITLE) }
        open(doc)
        assertEquals(LittleTextTest.TITLE, model.pages.value.single()!!.text)
        assertEquals(listOf(LittleTextTest.TITLE), DocText.known(library, doc))
        // In another language the picture may say more.
        assertEquals(listOf(0), model.pictures())
        found = LittleTextTest.LETTER
        model.choose(Languages(setOf(Language.JAPANESE)))
        quiet()
        assertEquals(LittleTextTest.LETTER.joinToString("\n"), model.pages.value.single()!!.text)
    }

    @Test
    fun withoutTheReaderThePagesOwnWordsAreShownAndItSaysSo() {
        DocText.reader = TextReader { _, _ -> error("not there yet") }
        val doc = add("Title") { LittleTextTest.scan(it, LittleTextTest.TITLE) }
        open(doc)
        assertEquals(LittleTextTest.TITLE, model.pages.value.single()!!.text)
        assertEquals(DocText.NOT_READ, model.message.value)
        assertNull(DocText.known(library, doc))
    }

    @Test
    fun correctionsCanBeTakenBackAndAreSavedInThePages() {
        val doc = add("Letters", letters::scan)
        open(doc)
        val before = model.pages.value
        // Typing is one step, not one for each letter.
        for (t in listOf("Dear Ms C", "Dear Ms Ca", "Dear Ms Carver,")) line(1, "Dear").let { l -> model.edit(1, "line ${l.id}") { it.with(l.copy(text = t)) } }
        assertTrue(model.changed.value)
        assertEquals("page 2 changes", 1, model.undo())
        assertEquals(before, model.pages.value)
        assertFalse(model.changed.value || model.canUndo.value)
        assertEquals(1, model.redo())
        assertEquals("Dear Ms Carver,", line(1, "Dear").text)

        assertEquals("not kept before it is saved", "Dear Ms Carter,", DocText.layout(library, doc)[1]!!.text.lines()[0])
        val made = make { model.make(TextFormat.PAGES) }.single()
        assertEquals("Letters.pdf", made.name)
        assertEquals("Dear Ms Carver,", textIn(made)[1]!!.text.lines()[0])
        assertEquals("unseen", TextSource.UNSEEN, textIn(made)[1]!!.source)
        val replaced = runBlocking { library.replace(doc.id, made, model.side) { it } }!!
        open(replaced)
        assertEquals("comes back as it was saved", "Dear Ms Carver,", line(1, "Dear").text)
        assertTrue("with its table", model.pages.value[0]!!.parts.any { it is TextTable })
        assertFalse(model.changed.value)
    }

    @Test
    fun comesBackAfterAndroidClosedPrintJet() {
        open(add("Letters", letters::scan))
        correct(2, "before Friday", "before Monday")
        until("draft") { own("draft.json")?.let { "before Monday" in it.readText() } == true }
        store.clear()
        letters.read.clear()
        val again = new()
        until("back") { again.work.value != null }
        assertEquals("before Monday", again.pages.value[2]!!.text.lines().last())
        assertTrue(again.changed.value)
        again.close()
        until("forgotten") { again.work.value == null && !File(app.noBackupFilesDir, "text").exists() }
        assertEquals(emptyList<Any>(), letters.read)
    }

    @Test
    fun nothingOfAPrivateDocumentIsFoundAgain() {
        val folder = File(app.noBackupFilesDir, "text")
        val safe = runBlocking { library.add(letters.scan(File(tmp.root, "Private.pdf")), folder = Library.SAFE) }
        val locked = File(tmp.root, "locked.pdf")
        PdfTools.protect(letters.scan(File(tmp.root, "open.pdf")), locked, "1234")
        for (from in listOf(library.uriOf(safe), Uri.fromFile(locked))) {
            val now = new()
            now.open(listOf(from), null)
            if (from == Uri.fromFile(locked)) {
                until("asks") { now.locked.value != null }
                now.unlock("1234")
            }
            until("read") { now.work.value != null && now.busy.value == null && now.reading.value == null }
            until("details, and with them the draft") { now.details.value.isNotEmpty() }
            assertNull(own("draft.json"))
            store.clear()
            val next = new()
            until("cleared") { !folder.exists() }
            assertNull(next.work.value)
            store.clear()
        }
    }

    private fun protect(from: File, to: File, may: AccessPermission, password: String = "") = to.also {
        PDDocument.load(from).use { d ->
            d.protect(StandardProtectionPolicy("owner", password, may).apply { encryptionKeyLength = 256 })
            d.save(to)
        }
    }

    @Test
    fun aLockedDocumentsTextIsKeptNowhere() {
        val doc = add("Locked") { f -> f.also { PdfTools.protect(letters.scan(File(tmp.root, "open.pdf")), it, "1234") } }
        // As an older version left it.
        DocText.keep(library, doc, listOf("secret"))
        model.open(listOf(library.uriOf(doc)), null)
        until("asks") { model.locked.value != null }
        model.unlock("1234")
        until("open") { model.work.value != null }
        quiet()
        assertEquals(3, model.pages.value.count { it != null })
        assertTrue(model.work.value!!.typed)
        assertNull(DocText.known(library, doc))
        assertTrue(DocText.layout(library, doc).isEmpty())
    }

    @Test
    fun aPdfThatMayNotBeChangedOnlyGivesItsText() {
        val may = AccessPermission().apply { setCanModify(false); setCanAssembleDocument(false) }
        open(runBlocking { library.add(protect(letters.scan(File(tmp.root, "open.pdf")), File(tmp.root, "Fixed.pdf"), may)) })
        assertFalse(model.work.value!!.mayChange || model.work.value!!.typed)
        assertEquals(3, model.pages.value.count { it != null })
        assertFalse(model.canType())
        may.setCanExtractContent(false)
        model.open(listOf(Uri.fromFile(protect(File(tmp.root, "open.pdf"), File(tmp.root, "none.pdf"), may))), null)
        until("refused") { model.message.value != null }
        assertEquals("The owner of this PDF doesn't allow copying from it.", model.message.value)
    }

    @Test
    fun theNextDocumentWaitsForOneThatIsStillOpening() {
        // As from a slow cloud.
        val slow = Uri.parse("content://app.printjet.slow/1")
        val asked = CountDownLatch(1)
        val comes = CountDownLatch(1)
        val first = letters.scan(File(tmp.root, "first.pdf"))
        shadowOf(app.contentResolver).registerInputStreamSupplier(slow) { asked.countDown(); comes.await(); first.inputStream() }
        val doc = add("Second") { Letters(Letters.LETTER).scan(it) }
        model.open(listOf(slow), null)
        until("asked") { asked.count == 0L }
        model.close()
        model.open(listOf(library.uriOf(doc)), null)
        repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertNull("not at the same time", model.work.value)
        assertNotNull(model.busy.value)
        comes.countDown()
        until("open") { model.work.value != null }
        quiet()
        assertEquals("Second", model.work.value!!.name)
        assertEquals(1, PDDocument.load(model.work.value!!.file).use { it.numberOfPages })
        assertNull(model.message.value)
    }

    @Test
    fun onePageThatTheAiRefusesDoesntEndTheReading() {
        open(add("Letters", letters::scan))
        correct(0, "Garden", "Gardening Tools Ltd")
        ai.answers += """{"parts":[{"text":"By Claude","rows":null,"handwritten":true,"left":100,"top":120,"right":600,"bottom":160}]}"""
        ai.problem = AiException("The AI declined to answer this.", thisOnly = true)
        assertTrue(model.corrected(listOf(0)) && !model.corrected(listOf(1, 2)))
        model.wantAi(listOf(1, 2))
        model.answerAi(true)
        quiet()
        assertEquals("Page 2 couldn't be read. The others are here.", model.message.value)
        assertEquals("By Claude", model.pages.value[2]!!.text)
        assertTrue("asked for the page that was read", model.askTyped.value)
        // What was corrected on another page can still be taken back.
        assertTrue(model.canUndo.value)
        model.undo()
        assertEquals("Garden Tools Ltd", line(0, "Garden").text)
        assertEquals("By Claude", model.pages.value[2]!!.text)
        assertFalse(model.canUndo.value)

        // No connection: the next page wouldn't fare better.
        ai.asked.clear()
        ai.problem = AiException("No connection to the AI.", retry = true)
        model.wantAi(listOf(1, 2))
        model.answerAi(true)
        quiet()
        assertEquals(1, ai.asked.size)
        assertEquals("No connection to the AI.", model.message.value)
    }

    @Test
    fun aDraftDoesntTakeThePlaceOfANewerDocument() {
        val doc = add("Letters", letters::scan)
        open(doc)
        correct(2, "before Friday", "before Monday")
        until("draft") { own("draft.json")?.let { "before Monday" in it.readText() } == true }
        store.clear()
        Thread.sleep(5)
        val newer = runBlocking { library.replace(doc.id, letters.scan(File(tmp.root, "newer.pdf"))) }!!
        val again = new()
        until("back") { again.work.value != null && again.busy.value == null && again.reading.value == null }
        assertEquals("the corrections are still there", "before Monday", again.pages.value[2]!!.text.lines().last())
        assertNull("but not for the newer file", again.doc())
        assertNull(DocText.known(library, newer))

        // Without corrections there is nothing to come back for.
        again.undo()
        again.open(listOf(library.uriOf(newer)), null)
        until("open again") { again.work.value?.version == newer.changed && again.busy.value == null && again.reading.value == null }
        until("draft") { own("draft.json") != null }
        store.clear()
        Thread.sleep(5)
        runBlocking { library.replace(doc.id, letters.scan(File(tmp.root, "newest.pdf"))) }
        val last = new()
        until("cleared") { !File(app.noBackupFilesDir, "text").exists() }
        assertNull(last.work.value)
    }

    @Test
    fun comesBackAsItWas() {
        letters.before = { if (it == 2) error("smudged") }
        val doc = add("Letters", letters::scan)
        open(doc)
        model.setShowPage(false)
        until("draft") { own("draft.json") != null && File(library.side(doc), "text-only").exists() }
        store.clear()
        letters.before = {}
        val again = new()
        until("the rest is read") { again.pages.value.size == 3 && again.pages.value.none { it == null } }
        assertFalse(again.showPage.value)
    }

    private fun photo(name: String, n: Int = 1) = File(app.cacheDir, "pictures/$name.jpg").also { f ->
        f.parentFile!!.mkdirs()
        f.outputStream().use { letters.picture(n).compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Test
    fun aPhotoIsntLostWithoutAQuestion() {
        val photo = photo("picture5577006791947779410")
        model.openPhotos(listOf(photo))
        until("open") { model.work.value != null }
        quiet()
        assertEquals("The photo is saved nowhere else.", model.loses())
        assertEquals(DocNames.next(app), model.work.value!!.name)
        assertFalse("handed over", photo.exists())
        make { model.make(TextFormat.WORD) }
        model.saved()
        assertNull(model.loses())

        // Pictures that can't be opened don't stay either.
        val good = photo("good")
        val bad = File(app.cacheDir, "pictures/bad.jpg").apply { writeText("no picture") }
        model.open(listOf(good, bad).map(Uri::fromFile), null)
        until("fails") { model.message.value != null }
        assertFalse(good.exists() || bad.exists())
    }

    @Test
    fun onlyWhatIsInTheFileCountsAsSaved() {
        open(add("Typed") { Letters.typed(it, "This page was written on a computer") })
        correct(0, "This page", "This sheet")
        make { model.make(TextFormat.PAGES) }
        model.saved()
        assertTrue("the page keeps its words", model.changed.value)
        make { model.make(TextFormat.TEXT) }
        // Typed while the phone still wrote the file.
        correct(0, "This sheet", "This leaf")
        model.saved()
        assertTrue(model.changed.value)
        model.undo()
        assertFalse(model.changed.value)
    }

    @Test
    fun makingAFileCanBeStopped() {
        open(add("Letters", letters::scan))
        val before = HtmlPdf.writer
        val began = CountDownLatch(1)
        HtmlPdf.writer = { _, _, _ -> began.countDown(); awaitCancellation() }
        try {
            var end: Throwable? = null
            Thread { end = runCatching { runBlocking { model.make(TextFormat.PDF) } }.exceptionOrNull() }.start()
            until("began") { began.count == 0L }
            assertEquals("Making the file", model.busy.value)
            model.stop()
            until("stopped") { end != null }
            assertTrue("$end", end is CancellationException)
            assertNull(model.busy.value)
            assertNotNull(model.work.value)
        } finally {
            HtmlPdf.writer = before
        }
    }

    /** Google Drive allows names that no file here can have. */
    class Cloud : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(names[uri.lastPathSegment!!.toInt()])) }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0

        companion object {
            val names = listOf("Invoice 12/2025.pdf", "Rechnung Nr. 12/2025")
        }
    }

    @Test
    fun aNameWithASlashCanBeOpenedAndSaved() {
        Robolectric.buildContentProvider(Cloud::class.java).create("app.printjet.cloud")
        for (i in Cloud.names.indices) {
            val uri = Uri.parse("content://app.printjet.cloud/$i")
            val file = letters.scan(File(tmp.root, "cloud.pdf"))
            shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
            model.open(listOf(uri), null)
            until("open") { model.work.value?.from == uri }
            quiet()
            assertEquals(listOf("Invoice 12 2025.pdf", "Rechnung Nr. 12 2025.pdf")[i], make { model.make(TextFormat.PAGES) }.single().name)
        }
    }

    @Test
    fun aLanguageForNothingToReadIsOnlyRemembered() {
        open(add("Typed") { Letters.typed(it, "This page was written on a computer") })
        correct(0, "This page", "This sheet")
        for (l in listOf(Language.ARABIC, Language.JAPANESE)) {
            model.choose(Languages(setOf(l)))
            assertNull(model.askAi.value)
            assertNull(model.reading.value)
            assertTrue(model.pages.value[0]!!.text.startsWith("This sheet"))
        }
        // The scanner's choice is the same one.
        OcrScript.choose(app, OcrScript.KOREAN)
        assertEquals(setOf(Language.KOREAN), model.languages.value.chosen)
    }

    @Test
    fun claudeReadsOnWhenPrintJetIsLeft() {
        open(add("Letters", letters::scan))
        while (shadowOf(app).nextStartedService != null) Unit
        ai.answers += """{"parts":[]}"""
        val waits = CountDownLatch(1)
        ai.whileAsking = { waits.await() }
        model.wantAi(listOf(1))
        model.answerAi(true)
        until("asks") { ai.asked.isNotEmpty() }
        val intent = shadowOf(app).nextStartedService
        assertEquals("also for one page", ReadingService::class.java.name, intent.component?.className)
        val service = Robolectric.buildService(ReadingService::class.java, intent).create().startCommand(0, 1)
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue("the phone doesn't sleep", lock.isHeld)
        waits.countDown()
        quiet()
        assertFalse(lock.isHeld)
        service.destroy()
    }

    @Test
    fun severalPhotosAreOneDocument() {
        val photos = (1..2).map { n -> File(tmp.root, "$n.jpg").also { f -> f.outputStream().use { letters.picture(n).compress(Bitmap.CompressFormat.JPEG, 90, it) } } }
        model.open(photos.map(Uri::fromFile), null)
        until("open") { model.work.value != null }
        quiet()
        assertEquals(2, model.pages.value.size)
        assertEquals("Kind regards, Tom Hill", model.pages.value[0]!!.text.lines().last())
        assertEquals("before Friday", model.pages.value[1]!!.text.lines().last())
        assertEquals("the photos are the user's", listOf(true, true), photos.map { it.exists() })
    }

    @Test
    fun aLockedPdfAsksForItsPassword() {
        val locked = File(tmp.root, "locked.pdf")
        PdfTools.protect(letters.scan(File(tmp.root, "open.pdf")), locked, "1234")
        PageInView.leave(Uri.fromFile(locked), 2)
        model.open(listOf(Uri.fromFile(locked)), null)
        until("asks") { model.locked.value != null }
        model.unlock("wrong")
        until("asks again") { model.locked.value?.wrong == true }
        model.unlock("1234")
        until("open") { model.work.value != null }
        quiet()
        assertEquals(3, model.pages.value.count { it != null })
        assertEquals("begins at the page that was in view", 2, model.work.value!!.first)
    }

    @Test
    fun nothingIsSentBeforeTheUserAgrees() {
        Languages.choose(app, Languages(setOf(Language.ARABIC)))
        ai.answers += """{"parts":[{"text":"مرحبا","rows":null,"handwritten":false,"left":100,"top":100,"right":300,"bottom":140}]}"""
        val doc = add("Note") { Letters(Letters.NOTE).scan(it) }
        open(doc)
        assertEquals(listOf(0), model.askAi.value)
        assertTrue(ai.asked.isEmpty() && letters.read.isEmpty())
        model.answerAi(false)
        assertNull(model.pages.value.single())
        model.readRest()
        model.answerAi(true)
        quiet()
        assertEquals("مرحبا", model.pages.value.single()!!.text)
        assertTrue("Arabic" in ai.asked.single().prompt)
    }

    /** A version with AI was here before, and its language is still chosen. */
    @Test
    fun withoutTheAiItSaysWhatCantBeRead() {
        Claude.available = false
        Languages.choose(app, Languages(setOf(Language.RUSSIAN)))
        open(add("Letters", letters::scan))
        assertNull("nothing is to be sent", model.askAi.value)
        assertEquals("Russian can't be read in this version. Choose another language.", model.message.value)
        assertTrue(letters.read.isEmpty())
        model.choose(Languages(setOf(Language.ENGLISH)))
        quiet()
        assertNull(model.message.value)
        assertTrue(model.pages.value.none { it == null })
    }

    @Test
    fun handwritingIsTypedOnlyIfWanted() {
        val doc = add("Letters", letters::scan)
        open(doc)
        ai.answers += """{"parts":[{"text":"Bring the keys","rows":null,"handwritten":true,"left":100,"top":120,"right":600,"bottom":160}]}"""
        // An error changes nothing.
        ai.problem = AiException("Claude can't be reached. Check the internet connection.")
        val before = model.pages.value
        model.wantAi(listOf(2))
        model.answerAi(true)
        quiet()
        assertEquals("Claude can't be reached. Check the internet connection.", model.message.value)
        assertEquals(before, model.pages.value)

        model.wantAi(listOf(2))
        model.answerAi(true)
        quiet()
        assertTrue(model.askTyped.value)
        model.answerTyped(false)
        assertEquals("Bring the keys", model.pages.value[2]!!.text)
        assertNull(model.converted.value)

        model.wantAi(listOf(2))
        model.answerAi(true)
        quiet()
        model.answerTyped(true)
        until("typed") { model.converted.value != null && model.busy.value == null }
        val made = make { model.makeConverted() }.single()
        assertEquals("Bring the keys", textIn(made)[2]!!.text)
        assertEquals("pages without handwriting keep theirs", "Kind regards, Tom Hill", textIn(made)[1]!!.text.lines().last())
        model.dropConverted()
        until("dropped") { own("typed.pdf") == null }
        assertEquals("Bring the keys", model.pages.value[2]!!.text)
    }

    @Test
    fun findsDetailsAndAsksTheAiForNames() {
        open(add("Letters", letters::scan))
        until("details") { model.details.value.isNotEmpty() }
        val kinds = model.details.value.map { it.kind }
        assertTrue("$kinds", kinds.containsAll(listOf(DetailKind.PHONE, DetailKind.EMAIL, DetailKind.DATE, DetailKind.IBAN)))
        ai.answers += """{"people":["Tom Hill"],"businesses":["Garden Tools Ltd"]}"""
        model.findNames()
        until("names") { model.names.value != null }
        assertEquals(listOf(DetailKind.NAME, DetailKind.BUSINESS), model.names.value!!.map { it.kind })
    }
}
