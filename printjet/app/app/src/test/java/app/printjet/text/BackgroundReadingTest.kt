package app.printjet.text

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker.Result
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.DemoPrinters
import app.printjet.PrintDocument
import app.printjet.PrintJobs
import app.printjet.PrintRunner
import app.printjet.PrintSettings
import app.printjet.UpdateChecker
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Documents are read by themselves only when the user wants that and nothing else is going on. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class BackgroundReadingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val letters = Letters(Letters.INVOICE, Letters.LETTER)
    private val work get() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("printjet-reading").get()

    @Before
    fun before() {
        // A print job that another test left in this process would make the reading wait.
        PrintJobs.reset()
        val end = System.currentTimeMillis() + 10_000
        while (PrintRunner.busy && System.currentTimeMillis() < end) Thread.sleep(20)
        assertFalse("another test still prints", PrintRunner.busy)
        UpdateChecker.foreground = false
        PdfTools.init(app)
        DocText.reader = letters
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        Languages.choose(app, Languages(setOf(Language.ENGLISH)))
    }

    @After
    fun after() {
        DocText.reader = TextReader.MlKit
        ReadingService.show(app, MutableStateFlow(null))
        for (p in listOf("printjet-text", "printjet-docscan")) app.getSharedPreferences(p, 0).edit().clear().commit()
    }

    private fun add(name: String, folder: String? = null): Doc = runBlocking { library.add(letters.scan(File(tmp.root, "$name.pdf")), folder = folder) }

    private fun run() = runBlocking { TestListenableWorkerBuilder<ReadingWorker>(app).build().doWork() }

    @Test
    fun offUntilItIsTurnedOn() {
        BackgroundReading.wake(app)
        assertTrue(work.isEmpty())
        BackgroundReading.set(app, true)
        assertEquals(WorkInfo.State.ENQUEUED, work.single().state)
        BackgroundReading.set(app, false)
        assertTrue(work.all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun readsAllThatIsNotHidden() {
        BackgroundReading.set(app, true)
        val one = add("One")
        val two = add("Two")
        val safe = add("Private", Library.SAFE)
        assertEquals(Result.success(), run())
        for (d in listOf(one, two)) assertEquals(2, DocText.known(library, library.tree[d.id]!!)!!.size)
        assertNull("the Safe is left alone", DocText.known(library, safe))
        letters.read.clear()
        assertEquals(Result.success(), run())
        assertTrue("nothing twice", letters.read.isEmpty())
    }

    @Test
    fun waitsWhileTheUserReadsAndGoesOnWhereItStopped() {
        BackgroundReading.set(app, true)
        val doc = add("One")
        val byHand = MutableStateFlow<Reading?>(null)
        ReadingService.show(app, byHand)
        letters.before = { byHand.value = Reading(1, 1, 0, 1, false) }
        assertEquals(Result.retry(), run())
        assertEquals("one page was done", listOf(0), letters.read.map { it.first })
        assertNull(DocText.known(library, doc))
        byHand.value = null
        letters.before = {}
        assertEquals(Result.success(), run())
        assertEquals(listOf(0, 1), letters.read.map { it.first })
        assertNotNull(DocText.known(library, doc))
    }

    @Test
    fun waitsWhileSomethingIsPrinted() {
        BackgroundReading.set(app, true)
        add("One")
        val picture = File(tmp.root, "a.png").also { f -> f.outputStream().use { letters.picture(1, 200).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        assertTrue(PrintJobs.start(app, DemoPrinters.list[0], PrintDocument.open(app, listOf(Uri.fromFile(picture)), "image/png"), listOf(0), PrintSettings()))
        assertEquals(Result.retry(), run())
        assertTrue(letters.read.isEmpty())
        PrintJobs.reset()
        assertEquals(Result.success(), run())
    }

    @Test
    fun waitsWhilePrintJetIsOnTheScreen() {
        BackgroundReading.set(app, true)
        add("One")
        UpdateChecker.foreground = true
        assertEquals(Result.retry(), run())
        assertTrue(letters.read.isEmpty())
        UpdateChecker.foreground = false
        assertEquals(Result.success(), run())
    }

    @Test
    fun neverAsksTheAi() {
        BackgroundReading.set(app, true)
        val doc = add("One")
        Languages.choose(app, Languages(setOf(Language.RUSSIAN)))
        assertEquals(Result.success(), run())
        assertTrue(letters.read.isEmpty())
        assertNull(DocText.known(library, doc))
    }

    @Test
    fun aPageThatFailsIsTriedLaterAndTheOthersAreKept() {
        BackgroundReading.set(app, true)
        val doc = add("One")
        letters.before = { if (it == 0) error("not now") }
        assertEquals(Result.retry(), run())
        assertEquals(listOf(false, true), DocText.layout(library, doc).map { it != null })
        assertFalse(ReadingService.active)
    }
}
