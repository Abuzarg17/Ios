package app.printjet.lock

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Doc
import app.printjet.files.FilesModel
import app.printjet.files.ItemLock
import app.printjet.files.Library
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

/** How PINs are kept, when the app locks itself, what stays open, and the Safe's three folders. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocksTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var library: Library
    private lateinit var locks: Locks

    private fun file(name: String) = File(folder.root, name).apply { writeText("text") }

    @Before
    fun setUp() {
        library = Library(File(folder.root, "library"))
        locks = Locks(File(folder.root, "locks.json"))
    }

    private suspend fun withAppPin() = Pins.keep("1234").let { kept -> locks.change { it.copy(app = kept) } }

    @Test
    fun aPinIsKeptAsASaltedSlowHash() = runBlocking {
        val kept = Pins.keep("0412")
        assertTrue(kept.substringBefore(':').toInt() >= 100_000)
        assertFalse("not the PIN", "0412" in kept.substringAfter(':'))
        assertNotEquals("a salt of its own", kept, Pins.keep("0412"))
        assertTrue(Pins.matches("0412", kept))
        assertFalse(Pins.matches("0413", kept))
        assertFalse(Pins.matches("0412", null))
        assertFalse(Pins.matches("0412", "damaged"))
    }

    @Test
    fun theStateIsKeptAndAStartWithAnAppPinIsLocked() = runBlocking {
        assertFalse(locks.isAppLocked)
        assertTrue("on for the first PIN", locks.state.value.nextFingerprint)
        withAppPin()
        locks.change { it.copy(appFingerprint = true, safeVisible = false, nextFingerprint = false) }
        assertFalse("nobody has to enter what they have just made", locks.isAppLocked)
        val again = Locks(locks.file)
        assertEquals(locks.state.value, again.state.value)
        assertTrue(again.isAppLocked)
        again.change { it.copy(app = null) }
        assertFalse(again.isAppLocked)
        assertFalse(Locks(locks.file).isAppLocked)
    }

    @Test
    fun leavingLocksButPrintJetsOwnCameraDoesNot() = runBlocking {
        fun leave(now: Long) { locks.onPause(); locks.onStop(now) }
        fun back(now: Long) { locks.onStart(now); locks.onResume() }
        leave(0); back(5)
        assertFalse("no PIN, nothing to lock", locks.isAppLocked)
        withAppPin()

        leave(0)
        assertTrue("locked before anybody can see it again", locks.isAppLocked)
        back(1)
        assertTrue(locks.isAppLocked)
        locks.unlockApp()

        locks.onOwnScreen(); leave(0); back(60_000)
        assertFalse("back from the camera", locks.isAppLocked)
        leave(70_000); back(70_001)
        assertTrue("the next time it is an ordinary return", locks.isAppLocked)
        locks.unlockApp()

        locks.onOwnScreen(); leave(0); back(Locks.OWN_SCREEN_MS + 1)
        assertTrue("away for too long", locks.isAppLocked)
        locks.unlockApp()

        // A share sheet that is closed again: PrintJet is paused, never stopped.
        locks.onOwnScreen(); locks.onPause(); locks.onResume()
        leave(0)
        assertTrue(locks.isAppLocked)
        locks.unlockApp()

        // A permission question whose answer opens the camera, before PrintJet has resumed.
        locks.onOwnScreen(); locks.onPause(); locks.onOwnScreen(); locks.onResume()
        leave(0); back(1000)
        assertFalse(locks.isAppLocked)
    }

    @Test
    fun anOwnScreenThatNeverCameIsNoReasonNotToLock() = runBlocking {
        withAppPin()
        // Started as PrintJet was being left already.
        locks.onPause(); locks.onOwnScreen(); locks.onStop(0)
        locks.onStart(1); locks.onResume(); locks.unlockApp()
        locks.onPause(); locks.onStop(2)
        assertTrue(locks.isAppLocked)
        // Android refused it without a word.
        var now = 0L
        val other = Locks(locks.file) { now }
        other.unlockApp()
        other.onOwnScreen()
        now = 60_000
        other.onPause(); other.onStop(now)
        assertTrue(other.isAppLocked)
    }

    @Test(timeout = 60_000)
    fun aSafeThatHoldsSomethingIsNeverOpenToWhoeverMakesItsPin() = runBlocking {
        // Its PIN is gone, with its file or as PrintJet was closed before it was sealed.
        Library(File(app.noBackupFilesDir, "library")).add(file("secret.txt"), folder = Library.SAFE)
        val real = Library.of(app)
        assertEquals(1, real.docs.value.size)
        assertEquals(LockState.SEALED, Locks.of(app).state.value.safe)
        // Written down on the main thread, which this test blocks.
        val end = System.nanoTime() + 10_000_000_000
        while (Locks(Locks.of(app).file).state.value.safe == null && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("also after PrintJet was closed", LockState.SEALED, Locks(Locks.of(app).file).state.value.safe)
        Locks.of(app).removeAll(real)
        assertNull(Locks.of(app).state.value.safe)
    }

    /** The phone's clock since it was started, in seconds. */
    private var up = 50_000L
    private fun started() = Locks(locks.file) { up * 1000 }
    private fun Locks.left(key: String = "doc") = waits(key) / 1000
    private fun Locks.wrong(times: Int, key: String = "doc") = runBlocking { repeat(times) { tried(key, right = false) } }

    @Test
    fun fromTheFifthWrongPinOnThereIsAWait() {
        locks = started()
        assertEquals(
            "more and more, up to a quarter of an hour", listOf<Long>(0, 0, 0, 0, 30, 60, 300, 900, 900, 900),
            List(10) { locks.wrong(1); locks.left() }
        )
        assertEquals("only for that one", 0, locks.left("other"))
        up += 600
        assertEquals("it runs down", 300, locks.left())
        assertEquals("also after PrintJet was closed", 300, started().left())
        up += 300
        assertEquals(0, locks.left())
        locks.wrong(1)
        assertEquals("the next wrong one waits as long", 900, locks.left())
        up += 900
        runBlocking { locks.tried("doc", right = true) }
        locks.wrong(4)
        assertEquals("a right one ends the counting", 0, locks.left())
    }

    @Test
    fun aRestartOfThePhoneBeginsTheWaitAgain() {
        locks = started()
        locks.wrong(8)
        up = 20
        val again = started()
        assertEquals(900, again.left())
        // It is written down that it began again.
        val end = System.nanoTime() + 10_000_000_000
        while ("50000000" in locks.file.readText() && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        up = 620
        assertEquals("nobody is locked out", 300, again.left())
        assertEquals("closing PrintJet doesn't begin it once more", 300, started().left())
    }

    @Test
    fun theFalsePinDoesNotHelpToLookForTheRealOne() = runBlocking {
        locks = started()
        val (real, decoy) = Pins.keep("1111") to Pins.keep("2222")
        locks.change { it.copy(safe = real, decoy = decoy) }
        for (pin in listOf("0001", "0002", "2222", "0003", "0004", "2222", "0005")) locks.tried(LockState.SAFE, right = locks.askedSafe(pin) != null)
        assertEquals(30, locks.left(LockState.SAFE))
        repeat(5) { locks.tried(LockState.NEW_SAFE, right = true) }
        assertEquals("nor does making new ones", 30, locks.left(LockState.NEW_SAFE))
        locks.askedSafe("1111")
        assertEquals("the real one ends the counting", 0, locks.left(LockState.SAFE))
        up += 90_000
        locks.wrong(1)
        assertEquals("after a day nothing is left of it", setOf("doc"), locks.state.value.tries.keys)
    }

    @Test
    fun wrongPinsCountEvenIfTheyCannotBeSaved() {
        val inTheWay = File(folder.root, "full").apply { writeText("a file, not a folder") }
        locks = Locks(File(inTheWay, "locks.json")) { up * 1000 }
        locks.wrong(5)
        assertEquals(30, locks.left())
    }

    @Test
    fun pinsThatCannotBeReadLeaveTheSafeClosedAndNobodyLockedOut() = runBlocking {
        withAppPin()
        val secret = library.add(file("secret.txt"), folder = Library.SAFE)
        locks.file.writeText("{")
        val again = started()
        assertFalse(again.isAppLocked)
        assertNull("no PIN opens it", again.safePin("1234"))
        assertTrue(again.state.value.safe != null)
        again.removeAll(library)
        assertFalse("but the phone's own lock does", library.tree.isInSafe(library.tree[secret.id]!!))
        assertNull(started().state.value.safe)
        assertNull("the first start has no Safe's PIN", Locks(File(folder.root, "new.json")).state.value.safe)
    }

    @Test
    fun afterLeavingNoPinCountsAnyMore() {
        fun open() = locks.run { opened(listOf("folder", "doc"), Library.SAFE); useAll("tool") }
        locks.onStart(0, "a"); locks.onResume()
        open()
        locks.onPause(); locks.onStop(1, "a")
        assertEquals("though a tool is still at work", Locks.Open(), locks.open.value)
        locks.onStart(2, "a"); locks.onResume()

        open()
        locks.onOwnScreen(); locks.onPause(); locks.onStop(3, "a")
        locks.onStart(1000, "a"); locks.onResume()
        assertEquals("back from the camera", Locks.Open(setOf("folder", "doc"), Library.SAFE), locks.open.value)
        locks.onOwnScreen(); locks.onPause(); locks.onStop(1000, "a")
        locks.onStart(1001 + Locks.OWN_SCREEN_MS, "a"); locks.onResume()
        assertEquals("away for too long", Locks.Open(), locks.open.value)

        open()
        locks.onPause(); locks.onStart(5, "b"); locks.onResume(); locks.onStop(6, "a")
        assertEquals("another window of PrintJet came over it", setOf("folder", "doc"), locks.open.value.pins)
        locks.onPause(); locks.onStop(7, "b")
        assertEquals(Locks.Open(), locks.open.value)
        assertEquals(3, locks.leaves)
    }

    private fun keepOpen(docs: List<Doc>, folder: String?) {
        locks.use("window", library.tree, docs, folder)
        locks.forgetUnused()
    }

    @Test
    fun whatAnotherWindowUsesStaysOpenToo() = runBlocking {
        val a = library.add(file("a.txt")) { it.copy(lock = ItemLock("a", false)) }
        val b = library.add(file("b.txt")) { it.copy(lock = ItemLock("b", false)) }
        // A tool works on a; then a second window opens b.
        locks.opened(listOf("a"))
        locks.useAll("first")
        locks.opened(listOf("b"), Library.SAFE)
        locks.use("second", library.tree, listOf(b), FilesModel.binOf(Library.SAFE))
        locks.forgetUnused()
        assertEquals("the bin of the Safe is the Safe", Locks.Open(setOf("a", "b"), Library.SAFE), locks.open.value)
        locks.use("second", library.tree, emptyList(), FilesModel.binOf(null))
        locks.forgetUnused()
        assertEquals("the first one's tool still works", Locks.Open(setOf("a")), locks.open.value)
        locks.close("first")
        locks.forgetUnused()
        assertEquals(Locks.Open(), locks.open.value)
        assertEquals("a", a.lock!!.pin)
    }

    @Test
    fun whatAClosedWindowUsedIsForgottenAfterAMoment() {
        fun wait(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        locks.opened(listOf("a"), Library.SAFE)
        locks.useAll("list")
        locks.close("list")
        wait(500)
        assertEquals("the tool that gets it is about to start", Locks.Open(setOf("a"), Library.SAFE), locks.open.value)
        wait(1000)
        assertEquals(Locks.Open(), locks.open.value)
    }

    @Test
    fun whatIsInUseStaysOpenAndTheRestIsForgotten() = runBlocking {
        val room = library.addFolder("Private") { it.copy(lock = ItemLock("folder", false)) }
        val doc = library.add(file("a.txt"), folder = room.id) { it.copy(lock = ItemLock("doc", false)) }
        val safe = library.add(file("b.txt"), folder = Library.SAFE)
        locks.opened(listOf("folder", "doc", "other"), Library.SAFE)
        keepOpen(listOf(doc), null)
        assertEquals(Locks.Open(setOf("folder", "doc")), locks.open.value)
        locks.opened(safe = Library.SAFE)
        keepOpen(listOf(room), room.id)
        assertEquals(Locks.Open(setOf("folder")), locks.open.value)
        locks.opened(safe = Library.SAFE)
        keepOpen(listOf(safe), null)
        assertEquals("a document of the Safe is open", Library.SAFE, locks.open.value.safe)
        keepOpen(emptyList(), Library.SAFE)
        assertEquals("the Safe itself is open", Library.SAFE, locks.open.value.safe)
        keepOpen(emptyList(), null)
        assertEquals(Locks.Open(), locks.open.value)
    }

    @Test
    fun removingAllPinsEmptiesBothSafesIntoOrdinaryFoldersAndKeepsTheAppPin() = runBlocking {
        withAppPin()
        val (real, decoy) = Pins.keep("1111") to Pins.keep("2222")
        locks.change { it.copy(safe = real, decoy = decoy) }
        assertEquals(SafePin.REAL, locks.safePin("1111"))
        assertEquals(SafePin.FALSE, locks.safePin("2222"))
        assertNull(locks.safePin("3333"))
        val secret = library.add(file("secret.txt"), folder = Library.SAFE) { it.copy(lock = ItemLock("x", false)) }
        val binned = library.add(file("binned.txt"), folder = Library.SAFE)
        library.bin(listOf(binned.id))
        val shown = library.add(file("shown.txt"), folder = Library.DECOY)
        val third = library.add(file("third.txt"), folder = Library.DECOY_OF_DECOY)
        val room = library.addFolder("Private") { it.copy(lock = ItemLock("y", true)) }

        locks.removeAll(library)
        val tree = library.tree
        assertTrue(library.docs.value.all { it.lock == null })
        assertEquals("Safe", tree[tree[secret.id]!!.folder]!!.name)
        assertEquals("Safe (1)", tree[tree[shown.id]!!.folder]!!.name)
        assertEquals("Safe (2)", tree[tree[third.id]!!.folder]!!.name)
        assertEquals("still in the bin", listOf(binned.id), tree.bin.map { it.id })
        assertEquals("and back from there it isn't in a Safe", tree[secret.id]!!.folder, tree[binned.id]!!.folder)
        assertEquals(null, tree[room.id]!!.folder)
        assertEquals(listOf(null, null), locks.state.value.let { listOf(it.safe, it.decoy) })
        assertTrue("the app PIN stays", Pins.matches("1234", locks.state.value.app))
    }

    @Test
    fun turningTheFalsePinOffMovesOnlyItsFiles() = runBlocking {
        val (real, decoy) = Pins.keep("1111") to Pins.keep("2222")
        locks.change { it.copy(safe = real, decoy = decoy, spare = decoy) }
        val third = library.add(file("third.txt"), folder = Library.DECOY_OF_DECOY)
        locks.removeFalsePin(library, SafePin.FALSE)
        assertEquals("Safe", library.tree[library.tree[third.id]!!.folder]!!.name)
        assertNull(locks.state.value.spare)
        assertEquals("only the false one's own", SafePin.FALSE, locks.safePin("2222"))
        locks.change { it.copy(spare = decoy) }
        val fourth = library.add(file("fourth.txt"), folder = Library.DECOY_OF_DECOY)
        val secret = library.add(file("secret.txt"), folder = Library.SAFE)
        val shown = library.add(file("shown.txt"), folder = Library.DECOY)
        locks.removeFalsePin(library, SafePin.REAL)
        assertFalse("nothing is lost", library.tree.isInSafe(library.tree[fourth.id]!!))
        assertEquals(Library.SAFE, library.tree[secret.id]!!.folder)
        assertEquals("Safe (1)", library.tree[library.tree[shown.id]!!.folder]!!.name)
        assertNull(locks.safePin("2222"))
        assertEquals(SafePin.REAL, locks.safePin("1111"))
    }

    @Test
    fun theThirdSafeIsOneLikeTheOthers() = runBlocking {
        val hidden = library.add(file("third.txt"), folder = Library.DECOY_OF_DECOY)
        assertTrue(library.tree.isInSafe(hidden))
        assertTrue(library.tree.isPrivate(hidden))
        assertEquals("after a new start", Library.DECOY_OF_DECOY, Library(File(folder.root, "library")).tree[hidden.id]!!.folder)
        library.bin(listOf(hidden.id))
        library.restore(listOf(hidden.id))
        assertEquals("back from the bin", Library.DECOY_OF_DECOY, library.tree[hidden.id]!!.folder)
    }

    @Test
    fun namesOfLockedDocumentsDoNotShowOutside() = runBlocking {
        val room = library.addFolder("Private") { it.copy(lock = ItemLock("x", false)) }
        library.add(file("Contract.txt"), folder = room.id)
        library.add(file("Will.txt"), folder = Library.SAFE)
        library.add(file("Bill.txt"))
        library.add(file("CV.txt")) { it.copy(lock = ItemLock("y", false)) }
        library.add(file("Third.txt"), folder = Library.DECOY_OF_DECOY)
        val tree = library.tree
        for (t in listOf("Contract", "Contract (signed)", "contract.pdf", "Will", "Third", "CV page 3", "CV, page 12", "CV, pages 2-4", "CV, 3 pages", "CV pages 1-3", "CV 3 pages", "CV (merged) (1).pdf")) assertEquals(t, "Locked document", tree.publicTitle(t))
        for (t in listOf("Bill", "Contractor", "Willow", "3 photos", "CV Anna", "CV Anna.pdf", "CV, Anna")) assertEquals(t, tree.publicTitle(t))
    }
}
