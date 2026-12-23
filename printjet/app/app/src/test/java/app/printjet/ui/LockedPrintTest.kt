package app.printjet.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.AppModel
import app.printjet.DemoPrinters
import app.printjet.DocState
import app.printjet.JobNotifications
import app.printjet.JobOptions
import app.printjet.FlipEdge
import app.printjet.MainActivity
import app.printjet.ManualDuplex
import app.printjet.PageSet
import app.printjet.PendingBacks
import app.printjet.PrintDocument
import app.printjet.PrintJobService
import app.printjet.PrintJobs
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.lock.LOCKED_DOCUMENT
import app.printjet.lock.LockState
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import app.printjet.lock.privateOnes
import java.io.File
import java.time.Duration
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Private documents on the print screen, and side 2 of one that waits: PrintJet itself, with made-up documents. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class LockedPrintTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library get() = Library.of(app)
    private val locks get() = Locks.of(app)

    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var activity: MainActivity
    private val model get() = ViewModelProvider(activity)[AppModel::class.java]

    @Before
    fun setUp() = runBlocking {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        PrintJobs.reset()
        ManualDuplex.clear(app)
        library.delete(library.docs.value.map { it.id })
        locks.change { LockState() }
    }

    @After
    fun tearDown() {
        if (::scenario.isInitialized) scenario.close()
        PrintJobs.reset()
        ManualDuplex.clear(app)
        runBlocking { locks.change { LockState() } }
    }

    private fun wait(done: () -> Boolean) = rule.waitUntil(20_000) { shadowOf(Looper.getMainLooper()).idle(); done() }
    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun lock(pin: String) = runBlocking { ItemLock(Pins.keep(pin), false) }

    private fun safe() = runBlocking { Pins.keep("1111").let { k -> locks.change { it.copy(safe = k) } } }

    private fun start() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity = it }
        rule.waitForIdle()
    }

    private fun picture(name: String, folder: String? = null, lock: ItemLock? = null): Doc = runBlocking {
        val f = File(app.cacheDir, "$name.png")
        f.outputStream().use { Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        library.add(f, folder = folder) { it.copy(lock = lock) }
    }

    private fun print(vararg docs: Doc) {
        rule.runOnIdle { model.open(docs.map(library::uriOf)) }
        wait { model.document.value is DocState.Ready && shows("Copies") }
    }

    private fun type(pin: String) {
        wait { rule.onAllNodes(hasContentDescription("0 of 4 digits entered")).fetchSemanticsNodes().isNotEmpty() }
        for (d in pin) rule.onNodeWithText("$d").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    }

    private fun leave() {
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    private fun isSecret() = activity.window.attributes.flags and FLAG_SECURE != 0

    // ---- The print screen ----

    @Test
    fun aDocumentOfTheSafeIsBehindThePinOnceItWasLeft() {
        safe()
        start()
        print(picture("Passport", folder = Library.SAFE))
        assertFalse("not asked while PrintJet isn't left", shows("Enter the PIN of the Safe."))
        assertTrue("no picture among the recent apps", isSecret())
        rule.runOnIdle { model.update(model.settings.value.copy(copies = 7)) }
        val doc = (model.document.value as DocState.Ready).doc
        rule.runOnIdle { model.choosePages(doc) { it.copy(set = PageSet.ODD) } }
        leave()
        wait { shows("Enter the PIN of the Safe.") }
        assertFalse("nothing of it shows", shows("Copies"))
        rule.onNodeWithText("Cancel").performClick()
        wait { !shows("Enter the PIN of the Safe.") }
        assertTrue(shows("This document is locked"))
        assertFalse(shows("Copies"))
        rule.onNodeWithText("Enter PIN").performClick()
        type("2222")
        wait { shows("Wrong PIN. Try again.") }
        type("1111")
        wait { shows("Copies") }
        assertEquals("what was chosen stays", 7, model.settings.value.copies)
        assertEquals(PageSet.ODD, model.pageChoice.set)
        assertTrue("the same document", (model.document.value as DocState.Ready).doc === doc)
        // Each time.
        leave()
        wait { shows("Enter the PIN of the Safe.") }
    }

    @Test
    fun documentsOutsideTheSafeStayAsOnTheirOwnScreen() {
        val folder = runBlocking { library.addFolder("Medical") { it.copy(lock = lock("3333")) } }
        safe()
        start()
        for (doc in listOf(picture("Menu"), picture("Passport", lock = lock("2222")), picture("Blood test", folder = folder.id))) {
            print(doc)
            assertFalse(doc.name, isSecret())
            leave()
            assertTrue("no question for ${doc.name}", shows("Copies"))
            assertFalse(shows("Enter its PIN."))
        }
        // One of several is enough.
        print(picture("Menu two"), picture("Will", folder = Library.SAFE))
        assertTrue(isSecret())
        leave()
        wait { shows("Enter the PIN of the Safe.") }
        type("1111")
        wait { shows("Copies") }
        rule.runOnIdle { model.closeDocument() }
        wait { !isSecret() }
    }

    @Test
    fun backFromPrintJetsOwnScreenAsksOnlyAfterTenMinutes() {
        safe()
        start()
        print(picture("Passport", folder = Library.SAFE))
        rule.runOnIdle { locks.onOwnScreen() }
        leave()
        assertTrue(shows("Copies"))
        assertFalse(shows("Enter the PIN of the Safe."))
        rule.runOnIdle { locks.onOwnScreen() }
        scenario.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Locks.OWN_SCREEN_MS + 1000))
        scenario.moveToState(Lifecycle.State.RESUMED)
        wait { shows("Enter the PIN of the Safe.") }
    }

    @Test
    fun theAppsOwnPinComesFirst() {
        safe()
        start()
        print(picture("Passport", folder = Library.SAFE))
        runBlocking { Pins.keep("9999").let { k -> locks.change { it.copy(app = k) } } }
        leave()
        wait { shows("Enter your PIN") }
        assertFalse("one after the other", shows("Enter the PIN of the Safe."))
        type("9999")
        wait { shows("Enter the PIN of the Safe.") }
        type("1111")
        wait { shows("Copies") }
    }

    // ---- Side 2 ----

    private fun sideTwoOf(doc: Doc, title: String = LOCKED_DOCUMENT) = PendingBacks(
        jobId = 77, title = title, printerKey = "k", printerName = DemoPrinters.list[2].title, httpUrl = "", printerUri = "", mime = "image/jpeg",
        files = emptyList(), options = JobOptions(), sheets = 2, pages = 3, flip = FlipEdge.LONG, booklet = false, demo = true, from = listOf(doc.id)
    ).also { ManualDuplex.keep(app, it) }

    private fun tapNotification(p: PendingBacks) {
        val intent = shadowOf(JobNotifications.printSide2Intent(app, p)).savedIntent
        scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
        rule.waitForIdle()
    }

    private fun started() = generateSequence { shadowOf(app).nextStartedService }.any { it.action == PrintJobService.ACTION_PRINT_BACKS }

    @Test
    fun sideTwoFromTheNotificationPrintsAfterThePin() {
        val p = sideTwoOf(picture("Passport", lock = lock("1111")))
        start()
        tapNotification(p)
        wait { shows("Enter its PIN.") }
        assertFalse(started())
        rule.onNodeWithText("Cancel").performClick()
        wait { !shows("Enter its PIN.") }
        assertFalse(started())
        assertNotNull("it goes on waiting", ManualDuplex.current(app))
        tapNotification(p)
        type("1111")
        wait { started() }
        assertEquals(2, PrintJobs.state.value?.side)
    }

    @Test
    fun aStackOfAnOlderPrintJetFindsItsDocumentByItsName() {
        val doc = picture("Passport")
        ManualDuplex.keep(app, sideTwoOf(doc, "Passport (signed)").copy(from = emptyList()))
        start()
        runBlocking { library.update(doc.id) { it.copy(lock = lock("1111")) } }
        // PrintJet takes the name out, and has to keep whose PIN it is.
        wait { ManualDuplex.current(app)?.title == LOCKED_DOCUMENT }
        assertEquals(listOf(doc.id), ManualDuplex.current(app)?.from)
        tapNotification(ManualDuplex.current(app)!!)
        wait { shows("Enter its PIN.") }
        assertFalse(started())

        ManualDuplex.keep(app, sideTwoOf(doc, "Passport").copy(from = emptyList()))
        assertEquals("before the name is gone, too", listOf(doc.id), library.tree.privateOnes(ManualDuplex.current(app)!!).map { it.id })
    }

    @Test
    fun theNotificationTappedWhileThePrintScreenAsksLeavesOneQuestion() {
        safe()
        val p = sideTwoOf(picture("Passport", lock = lock("2222")))
        start()
        print(picture("Will", folder = Library.SAFE))
        leave()
        wait { shows("Enter the PIN of the Safe.") }
        tapNotification(p)
        wait { shows("Enter its PIN.") }
        assertFalse("one at a time", shows("Enter the PIN of the Safe."))
        rule.onNodeWithText("Cancel").performClick()
        wait { shows("Enter the PIN of the Safe.") }
        type("1111")
        wait { shows("Copies") }
        assertNotNull(ManualDuplex.current(app))
    }

    @Test
    fun openedFromTheRecentAppsTheOldTapCountsNoMore() {
        val p = sideTwoOf(picture("Passport", lock = lock("1111")))
        start()
        val intent = shadowOf(JobNotifications.printSide2Intent(app, p)).savedIntent
        rule.runOnIdle { assertFalse(model.openIntent(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))) }
        assertNull(model.side2.value)
        rule.runOnIdle { assertTrue(model.openIntent(intent)) }
        wait { shows("Enter its PIN.") }
    }

    @Test
    fun aDocumentReopenedKnowsWhereItCameFromAndIsGoneOnceItIsPrivate() {
        val doc = picture("Passport")
        start()
        print(doc)
        val state = (model.document.value as DocState.Ready).doc.savedState()!!
        assertEquals(listOf(doc.id), PrintDocument.reopen(app, state).from.map { it.id })
        runBlocking { library.update(doc.id) { it.copy(lock = lock("1111")) } }
        assertTrue("it has a PIN now", runCatching { PrintDocument.reopen(app, state) }.isFailure)
    }

    @Test
    fun anOldNotificationOfAnotherJobAsksForNothing() {
        val doc = picture("Passport", lock = lock("1111"))
        val old = sideTwoOf(doc)
        start()
        ManualDuplex.keep(app, old.copy(jobId = 78))
        tapNotification(old)
        wait { model.side2.value == null }
        rule.waitForIdle()
        assertFalse(shows("Enter its PIN."))
        assertFalse(started())
    }

    @Test
    fun theCardOnHomeAsksForAPrivateDocumentOnly() {
        val doc = picture("Passport", lock = lock("1111"))
        sideTwoOf(doc)
        start()
        rule.onNodeWithText("Print side 2").performClick()
        wait { shows("Enter its PIN.") }
        assertFalse(started())
        type("1111")
        wait { started() }

        PrintJobs.reset()
        sideTwoOf(picture("Menu"), "Menu")
        wait { shows("Side 2 of Menu is waiting") }
        rule.onNodeWithText("Print side 2").performClick()
        wait { started() }
        assertFalse(shows("Enter its PIN."))
    }
}
