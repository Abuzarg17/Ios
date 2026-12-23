package app.printjet.convert

import android.app.Application
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.JobNotifications
import app.printjet.UpdateChecker
import app.printjet.UpdateNotifications
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.imports.ImportService
import app.printjet.listen.ListenService
import app.printjet.office.OfficeFile
import app.printjet.pdftools.PdfTools
import app.printjet.remind.Reminders
import app.printjet.text.ReadingService
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowPowerManager

/** The conversion in the background: where the result goes, one at a time, stopping, and its notifications. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ConversionsTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library get() = Library.of(app)
    private val notes = app.getSystemService(NotificationManager::class.java)
    private val latches = ArrayList<CountDownLatch>()
    private val dir get() = File(Conversions.folder(app), "in").apply { mkdirs() }

    @Before
    fun setUp() {
        PdfTools.init(app)
        Conversions.cancel()
        Conversions.seen(app)
    }

    @After
    fun after() {
        latches.forEach { it.countDown() }
        Conversions.cancel()
        until { Conversions.atRest }
        Conversions.seen(app)
        Converters.office = OfficeFile::toPdf
        UpdateChecker.foreground = false
    }

    private fun until(done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < end) { "too slow: ${Conversions.state.value}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun end(): Conversion.Stage {
        until { !Conversions.running }
        return Conversions.state.value!!.stage
    }

    private fun report() = Samples.report(File(dir, "report.pdf"))
    private fun order(to: Format, file: File = report(), doc: Doc? = null) = ConvertOrder("Report", file.extension, listOf(file), dir, to, from = listOfNotNull(doc))

    /** A Word file whose conversion waits until it is let go. */
    private fun slow(): CountDownLatch = CountDownLatch(1).also { l ->
        latches += l
        Converters.office = { _, _, to -> runInterruptible { l.await(20, TimeUnit.SECONDS) }; Samples.report(to) }
    }

    private fun letter() = File(dir, "letter.docx").apply { writeText("x") }

    @Test
    fun whatIsMadeGoesToConvertedFiles() {
        Conversions.start(app, order(Format.WORD))
        assertEquals(ConvertService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        val done = end() as Conversion.Stage.Done
        assertEquals("Report.docx", done.doc.fileName)
        assertEquals(runBlocking { library.folderFor(AutoFolder.CONVERTED) }, done.doc.folder)
        assertEquals("Converted files", done.folder)
        assertEquals("PDF to DOCX", Conversions.state.value!!.change)
        assertTrue(library.fileOf(done.doc).length() > 1000)
        assertEquals("only what was put in stays in the cache", listOf("in"), Conversions.folder(app).list()!!.toList())
    }

    @Test
    fun whatTheNewDocumentLacksIsTold() {
        Converters.office = { _, _, to -> Samples.report(to); listOf("Charts in sheets are left out.") }
        Conversions.start(app, order(Format.PDF, letter()))
        assertEquals(listOf("Charts in sheets are left out."), (end() as Conversion.Stage.Done).notes)
    }

    @Test
    fun severalPicturesAreAZip() {
        Conversions.start(app, order(Format.JPG))
        val doc = (end() as Conversion.Stage.Done).doc
        assertEquals("Report.zip", doc.fileName)
        ZipFile(library.fileOf(doc)).use { z -> assertEquals(listOf("Report_1.jpg", "Report_2.jpg"), z.entries().asSequence().map { it.name }.toList()) }
        Conversions.seen(app)
        Conversions.start(app, order(Format.JPG, Samples.pdf(File(dir, "one.pdf"), { at(60f, 60f, "Alone") })))
        assertEquals("one page is a JPG", "Report.jpg", (end() as Conversion.Stage.Done).doc.fileName)
    }

    @Test
    fun theResultStandsBesideItsSource() {
        val folder = runBlocking { library.addFolder("School") }
        val source = runBlocking { library.add(report(), "Report", folder.id) { it.copy(lock = ItemLock("x", false)) } }
        Conversions.start(app, order(Format.TEXT, report(), source))
        val made = (end() as Conversion.Stage.Done).doc
        assertEquals(folder.id, made.folder)
        assertEquals("behind the same PIN", ItemLock("x", false), made.lock)
        val top = runBlocking { library.add(report(), "Report") }
        Conversions.seen(app)
        Conversions.start(app, order(Format.TEXT, report(), top))
        assertEquals("Converted files", (end() as Conversion.Stage.Done).folder)
    }

    @Test
    fun aFailureIsToldAndLeavesNothing() {
        val before = library.tree.docs.size
        Conversions.start(app, order(Format.TEXT, File(dir, "broken.pdf").apply { writeText("x") }))
        assertEquals("This file can't be converted. It may be damaged.", (end() as Conversion.Stage.Failed).message)
        assertEquals(before, library.tree.docs.size)
        assertNotNull("told outside the app", shadowOf(notes).getNotification(ConvertNotes.ID_RESULT))
        Conversions.seen(app)
        assertNull(Conversions.state.value)
        assertNull(shadowOf(notes).getNotification(ConvertNotes.ID_RESULT))
    }

    @Test
    fun aStoppedOneLeavesNothing() {
        val latch = slow()
        val before = library.tree.docs.size
        Conversions.start(app, order(Format.PDF, letter()))
        assertTrue(Conversions.running)
        Conversions.release(dir)
        assertTrue("still needed", File(dir, "letter.docx").exists())
        Conversions.cancel()
        assertNull(Conversions.state.value)
        latch.countDown()
        until { Conversions.folder(app).list()!!.isEmpty() }
        assertEquals(before, library.tree.docs.size)
        assertNull(Conversions.state.value)
    }

    @Test
    fun aNewOneTakesThePlaceOfTheOneThatRuns() {
        val latch = slow()
        Conversions.start(app, order(Format.PDF, letter()))
        Conversions.start(app, ConvertOrder("Second", "pdf", listOf(report()), dir, Format.TEXT))
        latch.countDown()
        assertEquals("Second.txt", (end() as Conversion.Stage.Done).doc.fileName)
        assertFalse(library.tree.docs.any { it.fileName == "Report.pdf" })
    }

    @Test
    fun theNotificationsTellWhatHappensAndHaveCancel() {
        slow()
        Conversions.start(app, order(Format.PDF, letter()))
        val service = Robolectric.buildService(ConvertService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        val n = shadowOf(service.get()).lastForegroundNotification
        assertEquals("Converting Report", shadowOf(n).contentTitle)
        assertEquals("DOCX to PDF", shadowOf(n).contentText)
        assertEquals("Cancel", n.actions.single().title)
        val cancel = shadowOf(n.actions.single().actionIntent).savedIntent
        service.get().onStartCommand(cancel, 0, 2)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertFalse(Conversions.running)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test
    fun whatElseGoesOnLeavesItsNotificationAlone() {
        slow()
        Conversions.start(app, order(Format.PDF, letter()))
        val service = Robolectric.buildService(ConvertService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        // Adding files comes and goes at once here, as there are none. With the same number it would take the conversion's notification with it.
        Robolectric.buildService(ImportService::class.java).create().startCommand(0, 1).destroy()
        assertEquals("Converting Report", shadowOf(shadowOf(notes).getNotification(ConvertNotes.ID_RUNNING)).contentTitle)
        service.destroy()
        val others = listOf(ReadingService.ID, ListenService.ID, ImportService.ID, Reminders.NOTIFICATION, JobNotifications.ID_ONGOING, JobNotifications.ID_RESULT, UpdateNotifications.ID, UpdateNotifications.ID_UPDATED)
        assertEquals("two with one number would replace each other", others.distinct(), others)
        assertFalse(ConvertNotes.ID_RUNNING in others || ConvertNotes.ID_RESULT in others)
    }

    @Test
    fun thePhoneStaysAwakeUntilItIsDone() {
        val latch = slow()
        Conversions.start(app, order(Format.PDF, letter()))
        val service = Robolectric.buildService(ConvertService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        val lock = ShadowPowerManager.getLatestWakeLock()
        assertTrue("with the screen off it would stand still", lock.isHeld)
        latch.countDown()
        end()
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertFalse(lock.isHeld)
        service.destroy()
    }

    @Test
    fun aPrivateFileIsntNamedInNotifications() {
        val source = runBlocking { library.add(report(), "Diary") { it.copy(lock = ItemLock("x", false)) } }
        Conversions.start(app, order(Format.TEXT, report(), source))
        end()
        val n = shadowOf(shadowOf(notes).getNotification(ConvertNotes.ID_RESULT))
        assertEquals("Tap to open it.", n.contentText)
        assertEquals("Converting a file", shadowOf(ConvertNotes.running(app, Conversions.state.value)).contentTitle)
    }

    @Test
    fun aTapOnTheResultOpensIt() {
        Conversions.start(app, order(Format.TEXT))
        val doc = (end() as Conversion.Stage.Done).doc
        val n = shadowOf(notes).getNotification(ConvertNotes.ID_RESULT)
        assertEquals("File converted", shadowOf(n).contentTitle)
        val open: Intent = shadowOf(n.contentIntent).savedIntent
        assertEquals(doc.id, open.getStringExtra(AppModel.EXTRA_DOC))
        Conversions.seen(app)
        UpdateChecker.foreground = true
        Conversions.start(app, order(Format.TEXT))
        end()
        assertNull("PrintJet itself shows it when it is open", shadowOf(notes).getNotification(ConvertNotes.ID_RESULT))
    }

    @Test
    fun anyNameWillDo() {
        for (name in listOf("Invoice 12/2026", "../../Out", "Long ".repeat(80))) {
            Conversions.start(app, ConvertOrder(name, "pdf", listOf(report()), dir, Format.JPG))
            val doc = (end() as Conversion.Stage.Done).doc
            assertEquals("zip", doc.extension)
            assertTrue(library.fileOf(doc).length() > 1000)
            Conversions.seen(app)
        }
        assertEquals("nothing lies outside", listOf("in"), Conversions.folder(app).list()!!.toList())
        assertFalse(File(Conversions.folder(app).parentFile, "Out.zip").exists() || File(app.cacheDir, "Out.zip").exists())
    }

    /** Opened over a scan that was begun with the + there: it has no document yet that the result could stand beside. */
    @Test
    fun whatIsMadeFromAScanForTheSafeGoesThereToo() {
        val model = ConvertModel(app)
        model.open(listOf(Uri.fromFile(report())), null)
        until { !model.opening }
        model.choose(Format.TEXT)
        model.start(Library.SAFE)
        assertEquals(Library.SAFE, (end() as Conversion.Stage.Done).doc.folder)
        model.close()
    }

    /** Through the screen's model, as files marked in My files come. */
    private fun together(vararg docs: Doc): Doc {
        val model = ConvertModel(app)
        model.open(docs.map(library::uriOf), null)
        until { !model.opening }
        model.choose(Format.PDF)
        model.start()
        return (end() as Conversion.Stage.Done).doc.also { model.close() }
    }

    private fun photo(name: String, folder: String? = null, set: (Doc) -> Doc = { it }) =
        runBlocking { library.add(Samples.picture(File(dir, "$name.jpg"), 300, 400, name), folder = folder, set = set) }

    @Test
    fun theResultIsAsPrivateAsTheMostPrivateOfItsFiles() {
        val lock = ItemLock("x", false)
        val made = together(photo("Open"), photo("Hidden") { it.copy(lock = lock) })
        assertEquals("the second one's PIN", lock, made.lock)
        assertTrue(Conversions.state.value!!.private)
        Conversions.seen(app)
        val safe = together(photo("Open too"), photo("In the Safe", Library.SAFE))
        assertTrue("it doesn't leave the Safe", library.tree.isInSafe(safe))
    }

    @Test
    fun aPrivateSourceThatGoesMeanwhileKeepsItsResultPrivate() {
        val lock = ItemLock("x", false)
        val folder = runBlocking { library.addFolder("Private") { it.copy(lock = lock) } }
        for (gone in listOf<suspend (String) -> Unit>({ library.bin(listOf(it)) }, { library.delete(listOf(it)) })) {
            val source = runBlocking { library.add(report(), "Diary", folder.id) }
            val latch = slow()
            Conversions.start(app, order(Format.PDF, letter(), source))
            runBlocking { gone(source.id) }
            latch.countDown()
            val made = (end() as Conversion.Stage.Done).doc
            assertTrue("in ${library.tree[made.folder]?.name}", library.tree.isPrivate(made))
            Conversions.seen(app)
        }
    }

    @Test
    fun oneStoppedWhileItWaitsLeavesNothingEither() {
        val busy = CountDownLatch(1).also { latches += it }
        // Goes on for a while after it was stopped.
        Converters.office = { _, _, to -> busy.await(20, TimeUnit.SECONDS); Samples.report(to) }
        Conversions.start(app, order(Format.PDF, letter()))
        until { Conversions.folder(app).list()!!.size > 1 }
        val second = File(Conversions.folder(app), "in-2").apply { mkdirs() }
        Conversions.start(app, ConvertOrder("Second", "pdf", listOf(Samples.report(File(second, "a.pdf"))), second, Format.TEXT))
        shadowOf(Looper.getMainLooper()).idle()
        Conversions.release(second)
        Conversions.cancel()
        Conversions.start(app, ConvertOrder("Third", "pdf", listOf(report()), dir, Format.TEXT))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the third waits for the first", Conversion.Stage.Running(0f), Conversions.state.value!!.stage)
        busy.countDown()
        assertEquals("Third.txt", (end() as Conversion.Stage.Done).doc.fileName)
        until { !second.exists() }
    }

    @Test
    fun stoppedWhileItIsPutIntoMyFilesItIsntThere() {
        val before = library.tree.docs.count { !it.isFolder }
        // Hears of the new document on the thread that adds it.
        val watch = CoroutineScope(Dispatchers.Unconfined).launch { library.docs.collect { all -> if (all.any { it.fileName == "Report.txt" }) Conversions.cancel() } }
        Conversions.start(app, order(Format.TEXT))
        until { Conversions.atRest }
        watch.cancel()
        assertNull(Conversions.state.value)
        assertEquals(before, library.tree.docs.count { !it.isFolder })
    }

    @Test
    fun aNameWithoutAnEndingStaysWhole() {
        val model = ConvertModel(app)
        for ((name, type) in listOf("Rent 12.05.2026" to "application/pdf", "Dr. Smith" to "application/pdf", "Bill 3.5/6" to "application/pdf", "Report.pdf" to "application/pdf")) {
            val uri = Other.offer(name, type) { report().inputStream() }
            model.open(listOf(uri), null)
            until { !model.opening }
            assertEquals(name.removeSuffix(".pdf"), model.sources.single().name)
            assertEquals("pdf", model.sources.single().extension)
        }
        model.close()
    }

    @Test
    fun aFileThatWasLeftWhileItLoadedSaysNothing() {
        val left = CountDownLatch(1).also { latches += it }
        val reading = CountDownLatch(1)
        val slow = Other.offer("Slow.pdf", "application/pdf") {
            object : java.io.InputStream() {
                override fun read(): Int {
                    reading.countDown()
                    left.await(20, TimeUnit.SECONDS)
                    throw java.io.IOException("connection lost")
                }
            }
        }
        val model = ConvertModel(app)
        model.open(listOf(slow), null)
        until { reading.count == 0L }
        model.open(listOf(Uri.fromFile(report())), null)
        until { !model.opening }
        left.countDown()
        repeat(40) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertNull(model.message)
        assertEquals("report", model.sources.single().name)
        model.close()
    }

    /** Another app's files. */
    class Other : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(names[uri.lastPathSegment]!!.first)) }
        override fun getType(uri: Uri) = names[uri.lastPathSegment]!!.second
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

        companion object {
            private val names = HashMap<String, Pair<String, String>>()

            fun offer(name: String, type: String, open: () -> java.io.InputStream): Uri {
                val app = ApplicationProvider.getApplicationContext<Application>()
                if (app.packageManager.resolveContentProvider("made.up", 0) == null) Robolectric.setupContentProvider(Other::class.java, "made.up")
                val id = "${names.size}"
                names[id] = name to type
                return Uri.parse("content://made.up/$id").also { u -> shadowOf(app.contentResolver).registerInputStreamSupplier(u) { open() } }
            }
        }
    }
}
