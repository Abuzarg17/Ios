package app.printjet.lock

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.FlipEdge
import app.printjet.JobNotifications
import app.printjet.JobOptions
import app.printjet.JobStage
import app.printjet.JobState
import app.printjet.HistoryEntry
import app.printjet.ManualDuplex
import app.printjet.PendingBacks
import app.printjet.PrintDocument
import app.printjet.PrintResult
import app.printjet.PrintStore
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.widget.PrinterWidgets
import app.printjet.widget.WidgetSnapshot
import app.printjet.widget.WidgetStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/** What earlier jobs left on the Home Screen and among the notifications, once a document gets a PIN. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PrivateNamesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val scope = CoroutineScope(Dispatchers.Default)
    private lateinit var library: Library

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        JobNotifications.ensureChannels(app)
        WidgetStore.reset(app)
        ManualDuplex.clear(app)
        library = Library(File(folder.root, "library"))
        scope.launch { hidePrivateNames(app, library) }
    }

    @After
    fun tearDown() {
        scope.cancel()
        WidgetStore.reset(app)
        ManualDuplex.clear(app)
    }

    private fun add(name: String) = runBlocking { library.add(File(folder.root, "$name.txt").apply { writeText("text") }) }
    private fun lock(id: String) = runBlocking { library.update(id) { it.copy(lock = ItemLock("x", false)) } }
    private fun printed(title: String, vararg from: String, done: PrintResult = PrintResult.Success("Printed on Office")) {
        val job = JobState(1, title, "Office", JobStage.Done(done), from = from.toList())
        notifications.notify(JobNotifications.ID_RESULT, JobNotifications.result(app, job, done))
        PrinterWidgets.onJob(app, job)
    }
    private fun shown() = notifications.activeNotifications.firstOrNull { it.id == JobNotifications.ID_RESULT }?.notification
    private fun until(done: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!done()) {
            assertTrue("not within 10 seconds", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun theNameGoesFromTheWidgetAndTheNotification() {
        val (contract, bill) = add("Contract") to add("Bill")
        printed("Contract")
        lock(bill.id)
        Thread.sleep(1500)
        assertEquals("another one's PIN changes nothing", "Printed Contract", WidgetStore.read(app).job)
        assertNotNull(shown())
        lock(contract.id)
        until { WidgetStore.read(app).job == null && shown() == null }
    }

    @Test
    fun whatOnlyHasAWordInCommonStays() {
        // A document named like another one's first word, one like the printer, one like what stands for a name.
        for (name in listOf("CV", "Office", "Document")) lock(add(name).id)
        printed("CV Anna", done = PrintResult.Failure("The printer is out of paper."))
        lock(add("Other").id)
        Thread.sleep(1500)
        assertEquals("Couldn't print CV Anna", WidgetStore.read(app).job)
        assertEquals("Couldn't print CV Anna", shown()!!.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun itGoesByTheDocumentNotByTheName() {
        val report = add("Report")
        val other = runBlocking { library.addFolder("Private") { it.copy(lock = ItemLock("x", false)) }.let { library.add(File(folder.root, "Report.txt"), folder = it.id) } }
        assertTrue(library.tree.isPrivate(other))
        // Of the same name as a private one, but not that one.
        printed("Report", report.id)
        lock(add("Third").id)
        Thread.sleep(1500)
        assertEquals("Printed Report", WidgetStore.read(app).job)
        assertNotNull(shown())
        // A name that says nothing, and a widget that was read again after a restart.
        printed("Übersetzung", report.id)
        assertEquals(listOf(report.id), WidgetSnapshot.fromJson(WidgetStore.read(app).toJson()).jobFrom)
        lock(report.id)
        until { WidgetStore.read(app).job == null && shown() == null }
    }

    @Test
    fun theFilesDecideWhatAJobIsCalled() {
        val contract = add("Contract")
        val picture = File(folder.root, "x.png").also { f -> f.outputStream().use { Bitmap.createBitmap(9, 9, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        fun doc(title: String) = PrintDocument.stage(app, listOf(Uri.fromFile(picture.copyTo(File(folder.root, "$title.png"), overwrite = true))), "image/png").let { (it as PrintDocument.Staged.Ready).doc }
        fun name(title: String, set: PrintDocument.() -> Unit) = doc(title).use { it.set(); library.tree.jobTitle(it) }
        assertEquals("Contract German", name("Contract German") { from = listOf(contract) })
        assertEquals("a password was typed", "Locked document", name("Statement") { isPrivate = true })
        lock(contract.id)
        assertEquals("locked since it was opened", "Locked document", name("Contract German") { from = listOf(contract) })
        assertEquals("nothing known but the name", "Locked document", name("Contract, page 3") {})
        assertEquals("Contract", name("Contract") { from = listOf(add("Bill")) })
    }

    @Test
    fun activityLosesTheNameTooAlsoOneTheDocumentHadBefore() {
        val (contract, bill) = add("Contract") to add("Bill")
        val store = PrintStore(app)
        store.clearHistory()
        fun entry(title: String, vararg from: String) = store.addHistory(HistoryEntry(title, 1, "Office", 1, true, "", from.toList()))
        // From an older PrintJet; of a document that got another name since; of others.
        entry("Will"); entry("Contract", contract.id); entry("Bill", bill.id); entry("Will", bill.id)
        runBlocking { library.update(contract.id) { it.copy(name = "Will") } }
        assertEquals(contract.id, HistoryEntry.fromJson(store.history()[2].toJson()).from.single())
        lock(contract.id)
        until { store.history().map { it.title } == listOf("Will", "Bill", "Locked document", "Locked document") }
        store.clearHistory()
    }

    @Test
    fun movedIntoTheSafeCountsToo() {
        val contract = add("Contract")
        printed("Contract")
        runBlocking { library.move(listOf(contract.id), Library.SAFE) }
        until { WidgetStore.read(app).job == null && shown() == null }
    }

    @Test
    fun aStackThatWaitsToBeTurnedOverStaysWithoutTheName() {
        val contract = add("Contract")
        val waiting = PendingBacks(1, "Contract", "k", "Office", "http://localhost", "ipp://localhost", "application/pdf", emptyList(), JobOptions(), 1, 2, FlipEdge.LONG, false, demo = true, from = listOf(contract.id))
        assertEquals("kept with it", waiting, PendingBacks.fromJson(waiting.toJson()))
        ManualDuplex.keep(app, waiting)
        notifications.notify(JobNotifications.ID_RESULT, JobNotifications.turnOver(app, waiting))
        lock(contract.id)
        until { ManualDuplex.current(app)?.title == "Locked document" && shown()?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.contains("Locked document") == true }
        assertEquals(2, shown()!!.actions.size)
        assertNull(shown()!!.extras.getCharSequence(Notification.EXTRA_TEXT)!!.let { t -> "Contract".takeIf { it in t } })
    }
}
