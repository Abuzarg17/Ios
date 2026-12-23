package app.printjet.ui

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Looper
import android.os.Vibrator
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.PrintJetApp
import app.printjet.files.Doc
import app.printjet.files.FilesModel
import app.printjet.files.ItemLock
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.lock.Biometrics
import app.printjet.lock.LockState
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import app.printjet.lock.Safe
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The lock screen, PINs of documents and folders, the Safe, and the settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class LockScreensTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library get() = Library.of(app)
    private val locks get() = Locks.of(app)

    /** A phone with a sensor; [answer] is what the finger does, once it is there. */
    private class Finger(var support: Biometrics.Support) : Biometrics {
        var answer = CompletableDeferred<Boolean>()
        val asked = mutableListOf<String>()
        override fun support(context: Context) = support
        override suspend fun ask(activity: Activity, title: String): Boolean {
            asked += title
            return answer.await()
        }
    }

    private val finger = Finger(Biometrics.Support.NONE)
    private val phone = Biometrics.phone

    @Before
    fun setUp() = runBlocking {
        Biometrics.phone = finger
        library.delete(library.docs.value.map { it.id })
        locks.change { LockState() }
        locks.forgetUnused()
    }

    @After
    fun tearDown() {
        Biometrics.phone = phone
    }

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) = rule.setContent {
        PrintJetTheme(darkTheme = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box { content() } } }
    }

    private fun file(name: String) = File(app.cacheDir, name).apply { writeText("text") }
    private fun doc(name: String, pin: String? = null, finger: Boolean = false, folder: String? = null): Doc =
        runBlocking { library.add(file("$name.txt"), folder = folder) { d -> d.copy(lock = pin?.let { ItemLock(runBlocking { Pins.keep(it) }, finger) }) } }

    private fun setApp(pin: String, finger: Boolean = false) = runBlocking { Pins.keep(pin).let { k -> locks.change { it.copy(app = k, appFingerprint = finger) } } }
    private fun setSafe(real: String, decoy: String? = null) = runBlocking {
        val (r, d) = Pins.keep(real) to decoy?.let { Pins.keep(it) }
        locks.change { it.copy(safe = r, decoy = d) }
    }

    private fun shows(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun empty() = rule.onAllNodes(hasContentDescription("0 of 4 digits entered")).fetchSemanticsNodes().isNotEmpty()

    private fun type(pin: String) {
        rule.until { empty() }
        for (d in pin) rule.onNodeWithText("$d").performScrollTo().performClick()
        // The moment in which the last dot is seen.
        if (pin.length == Pins.LENGTH) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    }

    /** Types a wrong one; it is refused and cleared. */
    private fun miss(pin: String, text: String = "Wrong PIN. Try again.") {
        type(pin)
        rule.until { shows(text) && empty() }
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()
    private fun dialogTap(text: String) = rule.onNodeWithText(text).performClick()

    /** Long enough for PINs that nothing uses any more to be forgotten. */
    private fun later() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(3000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        rule.waitForIdle()
    }

    /** PrintJet is left for as long, and opened again. */
    private fun leave() {
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.mainClock.advanceTimeBy(3000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
    }

    // ---- The app ----

    @Test
    fun theAppIsLockedOnEveryReturnAndStaysAsItWas() {
        setApp("1357")
        show { AppLock { var text by remember { mutableStateOf("") }; OutlinedTextField(text, { text = it }) } }
        rule.onNode(hasSetTextAction()).performTextInput("half a sentence")
        assertTrue("no screenshots", rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)

        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.until { shows("Enter your PIN") }
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        rule.shot("app-lock")
        miss("1358")
        rule.shot("app-lock-wrong")
        assertTrue(shadowOf(app.getSystemService(Vibrator::class.java)).milliseconds == 300L)
        type("13")
        rule.onNodeWithContentDescription("Delete the last digit").performClick()
        for (d in "357") rule.onNodeWithText("$d").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        rule.until { !shows("Enter your PIN") }
        rule.onNodeWithText("half a sentence").assertExists()
        assertFalse(locks.isAppLocked)

        // Back from PrintJet's own camera.
        locks.onOwnScreen()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertFalse(shows("Enter your PIN"))
        rule.onNodeWithText("half a sentence").assertExists()

        runBlocking { locks.change { it.copy(app = null) } }
        rule.waitForIdle()
        assertTrue("screenshots again", rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
    }

    @Test
    fun fiveWrongPinsBringAWaitThatClosingPrintJetDoesNotEnd() {
        setApp("1357")
        runBlocking { locks.change { it.copy(tries = emptyMap()) } }
        show { AppLock { Text("My files") } }
        rule.runOnIdle { locks.onStop(0) }
        rule.until { shows("Enter your PIN") }
        repeat(4) { miss("000$it") }
        val wait = "Too many wrong PINs. Try again in 30 seconds."
        miss("0004", wait)
        rule.shot("app-lock-wait")
        for (d in "1357") rule.onNodeWithText("$d").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        rule.waitForIdle()
        assertTrue("not even the right one", empty() && locks.isAppLocked)
        assertTrue("written down", Locks(locks.file).waits(LockState.APP) > 0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        rule.mainClock.advanceTimeBy(31_000)
        rule.until { !shows(wait) && locks.waits(LockState.APP) == 0L }
        type("1357")
        rule.until { !locks.isAppLocked }
        rule.until { locks.state.value.tries.isEmpty() }
    }

    @Test
    fun aLockedStartMakesNothingBeforeThePin() {
        setApp("1357")
        locks.onStop(0)
        var made = 0
        show(dark = true) { AppLock { remember { made++ }; Text("My files") } }
        rule.until { shows("Enter your PIN") }
        rule.shot("app-lock-dark")
        assertEquals(0, made)
        assertFalse("no way out here", shows("Forgot it? Remove all PINs"))
        type("1357")
        rule.until { shows("My files") }
    }

    @Test
    fun theFingerprintOpensTheAppAndCancelLeavesThePad() {
        finger.support = Biometrics.Support.READY
        setApp("1357", finger = true)
        locks.onStop(0)
        show { AppLock { Text("My files") } }
        rule.until { finger.asked.size == 1 }
        rule.shot("app-lock-finger")
        finger.answer.complete(false)
        rule.waitForIdle()
        assertTrue(shows("Enter your PIN"))
        finger.answer = CompletableDeferred()
        // It comes by itself again after leaving.
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.until { finger.asked.size == 2 }
        finger.answer.complete(false)
        rule.waitForIdle()
        finger.answer = CompletableDeferred(true)
        rule.onNodeWithContentDescription("Use fingerprint or face").performClick()
        rule.until { shows("My files") }
    }

    @Test
    fun theLockScreenComesBackOnTopIfThePhonesPromptGivesNoFocusBack() {
        finger.support = Biometrics.Support.READY
        setApp("1357", finger = true)
        locks.onStop(0)
        show { AppLock { Text("My files") } }
        rule.until { finger.asked.size == 1 }
        val first = ShadowDialog.getLatestDialog()
        fun focus(has: Boolean) = rule.runOnUiThread { first.window!!.decorView.dispatchWindowFocusChanged(has) }
        fun wait() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(1000); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); rule.waitForIdle() }
        focus(false)
        wait()
        assertSame("not over the prompt", first, ShadowDialog.getLatestDialog())
        // Cancelled, and the focus comes back.
        finger.answer.complete(false)
        rule.waitForIdle()
        focus(true)
        wait()
        assertSame(first, ShadowDialog.getLatestDialog())

        finger.answer = CompletableDeferred()
        rule.onNodeWithContentDescription("Use fingerprint or face").performClick()
        rule.until { finger.asked.size == 2 }
        focus(false)
        finger.answer.complete(false)
        wait()
        assertNotSame("a message lies over it", first, ShadowDialog.getLatestDialog())
        assertTrue(shows("Enter your PIN"))
    }

    @Test
    fun backOnTheLockScreenLeavesPrintJet() {
        setApp("1357")
        locks.onStop(0)
        show { AppLock { Text("My files") } }
        rule.until { shows("Enter your PIN") }
        fun back() { rule.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }; rule.waitForIdle() }
        shadowOf(rule.activity).setIsTaskRoot(true)
        back()
        assertFalse("PrintJet stays as it was, behind", rule.activity.isFinishing)
        // Opened by another app, in that one's task: it would go to the background as a whole.
        shadowOf(rule.activity).setIsTaskRoot(false)
        back()
        assertTrue(rule.activity.isFinishing)
    }

    @Test
    fun numbersRunFromLeftToRightInEveryLanguage() {
        val d = doc("Contract")
        show { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { LockDialog(d) {} } }
        fun x(key: String) = rule.onNodeWithText(key).fetchSemanticsNode().boundsInRoot.left
        assertTrue(x("1") < x("2") && x("2") < x("3"))
    }

    @Test
    fun whatIsBehindTheLockScreenCountsAsCovered() {
        setApp("1357")
        var covered: Boolean? = null
        show { AppLock { BackLayer(covered = false) { covered = LocalCovered.current; Text("My files") } } }
        rule.waitForIdle()
        assertEquals("the camera may run", false, covered)
        rule.runOnIdle { locks.onStop(0) }
        rule.until { shows("Enter your PIN") }
        assertEquals(true, covered)
        rule.runOnIdle { locks.unlockApp() }
        rule.until { covered == false }
    }

    // ---- Documents and folders ----

    private lateinit var unlock: Unlock
    private val done = mutableListOf<String>()

    private fun ask(vararg docs: Doc, name: String = "done") = rule.runOnIdle { unlock.ask(docs.toList()) { done += name } }

    @Test
    fun aDocumentGetsAPinTypedTwiceAndLosesItWithIt() {
        val d = doc("Contract")
        var open by mutableStateOf(true)
        show { if (open) LockDialog(d) { open = false } }
        rule.shot("lock-create")
        type("2468")
        rule.until { shows("Enter it again") }
        miss("2469", "Not the same PIN. Try again.")
        rule.shot("lock-again")
        type("2468")
        rule.until { library.tree[d.id]?.lock != null }
        assertFalse(open)
        assertTrue(runBlocking { Pins.matches("2468", library.tree[d.id]!!.lock!!.pin) })
        assertTrue("it stays open for who made it", library.tree[d.id]!!.lock!!.pin in locks.open.value.pins)
        assertTrue("and counts as used", library.tree[d.id]!!.used >= d.changed)

        rule.runOnIdle { open = true }
        rule.until { shows("Enter its PIN to remove it.") }
        rule.shot("lock-remove")
        type("2468")
        rule.until { library.tree[d.id]?.lock == null }
    }

    @Test
    fun severalPinsAreAskedOneAfterTheOtherAndCancelStopsIt() {
        val free = doc("Free")
        val room = runBlocking { library.addFolder("Room") }
        doc("Letter", "1111", folder = room.id)
        val other = doc("Other", "2222")
        show { unlock = rememberUnlock() }
        ask(free, name = "free")
        assertEquals(listOf("free"), done)
        // The folder has no PIN, but something in it has.
        ask(room, other)
        rule.until { shows("Letter") && shows("Enter its PIN. 1 of 2") }
        rule.shot("unlock")
        miss("2222")
        type("1111")
        rule.until { shows("Other") }
        dialogTap("Cancel")
        rule.waitForIdle()
        assertEquals(listOf("free"), done)
        ask(room, other)
        type("1111")
        rule.until { shows("Other") }
        type("2222")
        rule.until { done.size == 2 }
        ask(room, other, name = "again")
        assertEquals("open while they are in use", "again", done.last())
        locks.forgetUnused()
        ask(other)
        rule.until { shows("Other") }
    }

    @Test
    fun wrongPinsOfADocumentAreCountedForItAlone() {
        val (letter, other) = doc("Letter", "1111") to doc("Other", "2222")
        show { unlock = rememberUnlock() }
        ask(letter)
        repeat(4) { miss("000$it") }
        dialogTap("Cancel")
        ask(letter)
        miss("0004", "Too many wrong PINs. Try again in 30 seconds.")
        dialogTap("Cancel")
        ask(letter)
        rule.until { shows("Too many wrong PINs. Try again in 30 seconds.") }
        rule.onNodeWithText("Forgot it? Remove all PINs").assertExists()
        dialogTap("Cancel")
        ask(other)
        type("2222")
        rule.until { done.size == 1 }
    }

    @Test
    fun leftInTheMiddleOfSeveralPinsTheyAreAskedAgain() {
        val docs = arrayOf(doc("Letter", "1111"), doc("Other", "2222"))
        show { AppLock { unlock = rememberUnlock() } }
        ask(*docs)
        type("1111")
        rule.until { shows("Other") }
        leave()
        type("2222")
        rule.until { shows("Letter") }
        assertEquals("the first one was entered before", emptyList<String>(), done)
        type("1111")
        rule.until { done.size == 1 }
    }

    @Test
    fun afterLeavingAnOpenDocumentStaysButItsFolderAsksAgain() {
        val room = room()
        val letter = library.docs.value.single { it.name == "Letter" }
        val files = FilesModel(app)
        show { AppLock { ForgetPins(files) { false }; unlock = rememberUnlock() } }
        rule.runOnIdle { locks.opened(listOf(room.lock!!.pin)); files.show(letter.id) }
        later()
        assertTrue("open", locks.open.value.pins.isNotEmpty())
        leave()
        assertEquals("it stays", letter.id, files.shown.value)
        ask(room)
        rule.until { shows("Room") }
        assertEquals(emptyList<String>(), done)
    }

    @Test
    fun leftBeforeTheNewPinOfTheSafeIsMadeTheOldOneIsAskedAgain() {
        setSafe("1111", "2222")
        show { AppLock { LockSettings() } }
        dialogTap("Change PIN")
        type("1111")
        rule.until { shows("Create a new PIN") }
        leave()
        rule.until { !shows("Create a new PIN") }
        // Who has only the false one could be told by this, too.
        dialogTap("False PIN")
        type("1111")
        rule.until { shows("The false PIN is on") }
        leave()
        rule.until { !shows("The false PIN is on") }
        dialogTap("Change PIN")
        rule.until { shows("Enter the PIN you have now.") }
    }

    @Test
    fun theOfferOfAFalsePinDoesNotOpenTheSafeAfterLeaving() {
        val opened = mutableListOf<String>()
        lateinit var safe: Safe
        show { AppLock { safe = rememberSafe() } }
        rule.runOnIdle { safe.open { opened += it } }
        type("1111")
        type("1111")
        rule.until { shows("Add a false PIN?") }
        leave()
        rule.until { !shows("Add a false PIN?") }
        assertEquals(emptyList<String>(), opened)
        rule.runOnIdle { safe.open { opened += it } }
        rule.until { shows("Enter its PIN.") }
    }

    @Test
    fun aWaitThatAnotherWindowBroughtRunsDownHereToo() {
        val letter = doc("Letter", "1111")
        show { unlock = rememberUnlock() }
        ask(letter)
        rule.until { empty() }
        runBlocking { repeat(5) { locks.tried(letter.lock!!.pin, right = false) } }
        type("1111")
        val wait = "Too many wrong PINs. Try again in 30 seconds."
        rule.until { shows(wait) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        rule.mainClock.advanceTimeBy(31_000)
        rule.until { !shows(wait) }
        type("1111")
        rule.until { done.size == 1 }
    }

    @Test
    fun aDamagedListIsToldOnceAndSaysTheWayToTheSafe() {
        val dir = File(app.cacheDir, "damaged").apply { deleteRecursively(); mkdirs() }
        for (n in listOf("a", "b")) File(File(dir, n).apply { mkdirs() }, "$n.txt").writeText("text")
        val found = Library(dir)
        locks.seal()
        var shown by mutableStateOf(true)
        show { if (shown) StraysNote(found) }
        rule.until { shows("Look in the Safe") }
        assertTrue(rule.onAllNodes(hasText("2 have lost their folder and PIN", substring = true)).fetchSemanticsNodes().size == 1)
        assertTrue(rule.onAllNodes(hasText("Remove all PINs", substring = true)).fetchSemanticsNodes().size == 1)
        rule.shot("strays")
        dialogTap("OK")
        rule.until { !shows("Look in the Safe") }
        rule.runOnIdle { shown = false }
        rule.runOnIdle { shown = true }
        rule.waitForIdle()
        assertFalse("told once", shows("Look in the Safe"))
    }

    @Test
    fun oneFingerprintOpensAllThatAllowIt() {
        finger.support = Biometrics.Support.READY
        val docs = arrayOf(doc("A", "1111", finger = true), doc("B", "2222", finger = true), doc("C", "3333"))
        show { unlock = rememberUnlock() }
        finger.answer.complete(true)
        ask(*docs)
        rule.until { shows("C") }
        assertEquals(listOf("A"), finger.asked)
        type("3333")
        rule.until { done.isNotEmpty() }
    }

    @Test
    fun aDocumentInALockedFolderOrTheSafeAsksForThatPin() {
        val room = runBlocking { val k = Pins.keep("1111"); library.addFolder("Room") { it.copy(lock = ItemLock(k, false)) } }
        val letter = doc("Letter", folder = room.id)
        setSafe("3333", "4444")
        val secret = doc("Secret", folder = Library.SAFE)
        show { unlock = rememberUnlock() }
        ask(letter)
        rule.until { shows("Room") }
        type("1111")
        rule.until { done.size == 1 }
        ask(secret)
        rule.until { shows("Enter the PIN of the Safe.") }
        miss("4444")
        type("3333")
        rule.until { done.size == 2 }
    }

    @Test
    fun whatWasUnlockedIsForgottenOnceItIsClosed() {
        val d = doc("Contract", "1111")
        val files = FilesModel(app)
        var working by mutableStateOf(false)
        show { ForgetPins(files) { working } }
        rule.runOnIdle { locks.opened(listOf(d.lock!!.pin)); files.show(d.id) }
        fun wait() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(3000); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3)); rule.waitForIdle() }
        wait()
        assertTrue("open", locks.open.value.pins.isNotEmpty())
        rule.runOnIdle { working = true; files.show(null) }
        wait()
        assertTrue("a tool works on it", locks.open.value.pins.isNotEmpty())
        rule.runOnIdle { working = false }
        wait()
        assertTrue("closed", locks.open.value.pins.isEmpty())
    }

    @Test
    fun aFingerprintThatIsNotSetUpLeadsToThePhonesSettings() {
        finger.support = Biometrics.Support.NOT_SET_UP
        val d = doc("Contract")
        show { LockDialog(d) {} }
        rule.onNodeWithText("Fingerprint or face").performScrollTo().performClick()
        rule.shot("finger-missing")
        dialogTap("Open settings")
        assertEquals(Settings.ACTION_SECURITY_SETTINGS, shadowOf(rule.activity).nextStartedActivity.action)
        rule.onNode(isOff()).assertExists()
        // Back without one, then with one.
        fun away() { rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED); rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED); rule.waitForIdle() }
        away()
        rule.onNode(isOff()).assertExists()
        finger.support = Biometrics.Support.READY
        away()
        rule.onNode(isOn()).assertExists()
    }

    @Test
    fun aPhoneWithoutAPageForItsLockOpensAllItsSettings() {
        finger.support = Biometrics.Support.NOT_SET_UP
        val all = ComponentName("org.example.settings", "org.example.settings.Main")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(all)
            addIntentFilterForActivity(all, IntentFilter(Settings.ACTION_SETTINGS).apply { addCategory(Intent.CATEGORY_DEFAULT) })
        }
        val d = doc("Contract")
        show { LockDialog(d) {} }
        shadowOf(app).checkActivities(true)
        tap("Fingerprint or face")
        dialogTap("Open settings")
        assertEquals(Settings.ACTION_SETTINGS, shadowOf(rule.activity).nextStartedActivity?.action)
    }

    @Test
    fun theFingerprintSwitchStartsAsItWasLeftLastTime() {
        finger.support = Biometrics.Support.READY
        val (first, second) = doc("Contract") to doc("Letter")
        var open by mutableStateOf<Doc?>(first)
        show {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { LockSettings() }
            open?.let { d -> LockDialog(d) { open = null } }
        }
        val switch = isToggleable() and hasText("Fingerprint or face")
        rule.onNode(switch).assertIsOn()
        tap("Fingerprint or face")
        type("2468"); rule.until { shows("Enter it again") }; type("2468")
        rule.until { library.tree[first.id]?.lock != null }
        assertFalse(library.tree[first.id]!!.lock!!.fingerprint)

        rule.runOnIdle { open = second }
        rule.onNode(switch).assertIsOff()
        rule.runOnIdle { open = null }
        // That of the app counts too.
        tap("App PIN")
        rule.onNode(switch).assertIsOff()
        tap("Fingerprint or face")
        type("1357"); rule.until { shows("Enter it again") }; type("1357")
        rule.until { locks.state.value.appFingerprint }
        rule.runOnIdle { open = second }
        rule.onNode(switch).assertIsOn()
    }

    @Test
    fun aDocumentsFingerprintWaitsForTheAppPin() {
        finger.support = Biometrics.Support.READY
        setApp("1357", finger = false)
        val d = doc("Contract", "1111", finger = true)
        show { AppLock { unlock = rememberUnlock() } }
        ask(d)
        rule.until { finger.asked == listOf("Contract") }
        // PrintJet is left while the phone still asks, and the finger comes too late.
        val late = finger.answer
        finger.answer = CompletableDeferred()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        late.complete(true)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.until { shows("Enter your PIN") }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        rule.waitForIdle()
        assertTrue("locked: nothing opens", done.isEmpty())
        assertEquals("and nothing is asked", 1, finger.asked.size)
        rule.runOnIdle { locks.unlockApp() }
        rule.until { finger.asked.size == 2 }
        finger.answer.complete(true)
        rule.until { done.isNotEmpty() }
    }

    @Test
    fun aFingerprintOfferedJustAsTheAppLocksDoesNotOpenADocument() {
        finger.support = Biometrics.Support.READY
        setApp("1357")
        val d = doc("Contract", "1111", finger = true)
        show { unlock = rememberUnlock() }
        ask(d)
        rule.until { finger.asked.size == 1 }
        rule.runOnIdle { locks.onStop(0) }
        finger.answer.complete(true)
        rule.waitForIdle()
        assertTrue(done.isEmpty())
        assertTrue(shows("Contract"))
    }

    @Test
    fun openingAFolderDoesNotAskForWhatIsInside() {
        val room = runBlocking { library.addFolder("Room") }
        doc("Letter", "1111", folder = room.id)
        show { unlock = rememberUnlock() }
        rule.runOnIdle { unlock.open(listOf(room)) { done += "open" } }
        assertEquals(listOf("open"), done)
        ask(room, name = "deleted")
        rule.until { shows("Letter") }
        assertEquals(listOf("open"), done)
    }

    @Test
    fun aSafeWithoutAPinAsksForNone() {
        val secret = doc("Secret", folder = Library.SAFE)
        show { unlock = rememberUnlock() }
        ask(secret)
        assertEquals(listOf("done"), done)
    }

    @Test
    fun whatANewStartBringsBackIsClosedUntilItsPinIsEntered() {
        val d = doc("Contract", "1111")
        val room = runBlocking { val k = Pins.keep("2222"); library.addFolder("Room") { it.copy(lock = ItemLock(k, false)) } }
        val free = doc("Free")
        setSafe("3333")
        fun started(folder: String?, doc: String?) = FilesModel(app).apply { openFolder(folder); show(doc) }
        val all = listOf(started(null, d.id), started(room.id, null), started(Library.SAFE, null), started(null, free.id))
        show { all.forEach { ForgetPins(it) { true } } }
        rule.waitForIdle()
        assertEquals(listOf(null, null, null, free.id), all.map { it.shown.value })
        assertEquals(listOf(null, null, null, null), all.map { it.folder.value })
    }

    @Test
    fun whatIsOpenStaysOpenWhenTheScreenIsMadeAgain() {
        val d = doc("Contract", "1111")
        locks.opened(listOf(d.lock!!.pin), Library.SAFE)
        val files = FilesModel(app).apply { openFolder(Library.SAFE); show(d.id) }
        show { ForgetPins(files) { true } }
        rule.waitForIdle()
        assertEquals(listOf(Library.SAFE, d.id), listOf(files.folder.value, files.shown.value))
    }

    @Test
    fun whatAToolInOneWindowWorksOnStaysOpenWhenAnotherWindowCloses() {
        val (a, b) = doc("Contract", "1111") to doc("Letter", "2222")
        val (first, second) = FilesModel(app) to FilesModel(app)
        var working by mutableStateOf(true)
        locks.opened(listOf(a.lock!!.pin))
        // Side by side on a split screen.
        show { ForgetPins(first) { working }; ForgetPins(second) { false } }
        fun wait() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(3000); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3)); rule.waitForIdle() }
        wait()
        assertEquals(setOf(a.lock!!.pin), locks.open.value.pins)
        rule.runOnIdle { working = false; first.show(a.id); locks.opened(listOf(b.lock!!.pin)); second.show(b.id) }
        wait()
        assertEquals(setOf(a.lock!!.pin, b.lock!!.pin), locks.open.value.pins)
        rule.runOnIdle { second.show(null) }
        wait()
        assertEquals(setOf(a.lock!!.pin), locks.open.value.pins)
    }

    @Test
    fun theBinOfTheSafeIsTheSafe() {
        setSafe("3333")
        val files = FilesModel(app)
        show { ForgetPins(files) { false } }
        fun wait() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(3000); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3)); rule.waitForIdle() }
        rule.runOnIdle { locks.opened(safe = Library.SAFE); files.openFolder(FilesModel.binOf(Library.SAFE)) }
        wait()
        assertEquals(Library.SAFE, locks.open.value.safe)
        rule.runOnIdle { files.openFolder(FilesModel.binOf(null)) }
        wait()
        assertNull(locks.open.value.safe)
        // A new start brings it back without its PIN.
        val again = FilesModel(app).apply { openFolder(FilesModel.binOf(Library.SAFE)) }
        rule.activity.setContent { ForgetPins(again) { false } }
        rule.waitForIdle()
        assertNull(again.folder.value)
    }

    @Test
    fun aPrintJetInTheBackgroundForgetsNoPins() {
        val d = doc("Contract", "1111")
        val files = FilesModel(app)
        show { ForgetPins(files) { false } }
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // The other PrintJet opens a document.
        locks.opened(listOf(d.lock!!.pin))
        fun wait() { rule.mainClock.advanceTimeBy(3000); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3)) }
        wait()
        assertTrue(locks.open.value.pins.isNotEmpty())
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle(); wait(); rule.waitForIdle()
        assertTrue(locks.open.value.pins.isEmpty())
    }

    /** A folder with the PIN 1111; "Letter" is in it. */
    private fun room(): Doc {
        val room = runBlocking { val k = Pins.keep("1111"); library.addFolder("Room") { it.copy(lock = ItemLock(k, false)) } }
        doc("Letter", folder = room.id)
        return room
    }

    @Test
    fun aFolderThatClosesAsPrintJetIsLeftIsForgottenAtOnce() {
        val room = room()
        val files = FilesModel(app)
        show { ForgetPins(files) { false } }
        rule.runOnIdle { locks.opened(listOf(room.lock!!.pin)); files.openFolder(room.id) }
        later()
        assertTrue("open", locks.open.value.pins.isNotEmpty())
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.runOnUiThread { files.leftApp(0, forOwn = false) }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(files.folder.value)
        assertTrue("the list for other apps asks", locks.open.value.pins.isEmpty())
    }

    @Test
    fun aListToChooseFromAsksForAPinOnce() {
        doc("Will", "2222", folder = room().id)
        val files = FilesModel(app)
        val got = mutableListOf<Int>()
        lateinit var choose: () -> Unit
        show {
            ForgetPins(files) { false }
            choose = rememberFilePicker(remember { Kind.entries.toSet() }, several = true) { got += it.size }
        }
        rule.runOnIdle { choose() }
        dialogTap("Room")
        type("1111")
        rule.until { shows("Letter") }
        later()
        dialogTap("Letter")
        rule.waitForIdle()
        assertTrue("the folder is open", shows("Choose 1 file"))
        later()
        dialogTap("Will")
        rule.waitForIdle()
        assertTrue("only its own", shows("Enter its PIN."))
        type("2222")
        rule.until { shows("Choose 2 files") }
        dialogTap("Choose 2 files")
        rule.until { got == listOf(2) }
        later()
        assertTrue("next time it asks again", locks.open.value.pins.isEmpty())
    }

    @Test
    fun theListForOtherAppsForgetsItsPins() {
        room()
        var open by mutableStateOf(true)
        show { if (open) PickScreen(fits = { true }, several = false, onCancel = {}, onFiles = {}) }
        fun enter() {
            rule.until { shows("Room") }
            dialogTap("Room")
            type("1111")
            rule.until { shows("Letter") }
        }
        enter()
        later()
        assertTrue("open as long as the list", locks.open.value.pins.isNotEmpty())
        rule.runOnIdle { open = false }
        later()
        assertTrue(locks.open.value.pins.isEmpty())
        rule.runOnIdle { open = true }
        enter()
        leave()
        assertFalse("PrintJet was left", shows("Letter"))
        enter()
    }

    @Test
    fun aListToChooseFromGoesOutOfALockedFolderWhenPrintJetIsLeft() {
        room()
        val bills = runBlocking { library.addFolder("Bills") }
        doc("March", folder = bills.id)
        lateinit var choose: () -> Unit
        show { choose = rememberFilePicker(remember { Kind.entries.toSet() }) {} }
        rule.runOnIdle { choose() }
        dialogTap("Bills")
        leave()
        // Still in there: it has no PIN.
        rule.onNodeWithContentDescription("Back to My files").performClick()
        dialogTap("Room")
        type("1111")
        rule.until { shows("Letter") }
        leave()
        assertFalse(shows("Letter"))
        assertTrue("at the top", shows("March"))
    }

    @Test
    fun theListsForAPlaceDoSoToo() {
        val room = room()
        val letter = library.docs.value.single { it.name == "Letter" }
        val files = FilesModel(app)
        var list by mutableStateOf("Move")
        show {
            when (list) {
                "Move" -> FolderChooser(
                    files, listOf(letter), copy = false, start = room.id, unlock = rememberUnlock(), safe = rememberSafe(),
                    onFolder = {}, onDocument = {}, onDismiss = {}
                )
                "Move pages" -> PageTargetSheet("Move 1 page to", library.tree, letter, move = true, onDismiss = {}, onTarget = {})
                else -> PageTargets(1, move = true, own = null, onChoose = {}, onDismiss = {})
            }
        }
        // The first two start where the document is.
        for (each in listOf("Move", "Move pages", "Pages tool")) {
            rule.runOnIdle { list = each }
            if (each == "Pages tool") {
                dialogTap("Room")
                type("1111")
            }
            rule.until { shows("Room") && !shows("My files") }
            leave()
            assertTrue(each, shows("My files"))
        }
    }

    /** Android closes PrintJet in the background, and makes its screen again when the user comes back. */
    @Test
    fun afterARestartTheListForPagesIsAtTheTop() {
        room()
        val d = doc("Contract")
        fun start() {
            rule.activity.setContent {
                PrintJetTheme(darkTheme = false) { PageTargetSheet("Move 1 page to", library.tree, d, move = true, onDismiss = {}, onTarget = {}) }
            }
            rule.waitForIdle()
        }
        start()
        dialogTap("Room")
        type("1111")
        rule.until { shows("Room") && !shows("My files") }
        rule.activityRule.scenario.recreate()
        start()
        assertTrue(shows("My files"))
    }

    @Test
    fun thePhonesOwnLockIsFollowedByNoAppPin() {
        setApp("1357")
        val d = doc("Contract", "1111")
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        show { AppLock { unlock = rememberUnlock() } }
        ask(d)
        tap("Forgot it? Remove all PINs")
        dialogTap("Continue")
        rule.waitForIdle()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        assertFalse(locks.isAppLocked)
        assertTrue(shows("Remove all PINs?"))
    }

    @Test
    fun aDocumentIsChosenAndGetsItsPin() {
        lateinit var set: () -> Unit
        var none = 0
        show { set = rememberPinSetter { none++ } }
        rule.runOnIdle { set() }
        assertEquals("nothing to choose from", 1, none)
        doc("Letter", "1111")
        val d = doc("Contract")
        rule.runOnIdle { set() }
        rule.until { shows("Choose a file") }
        assertFalse("only what is in My files", shows("On this phone"))
        assertTrue(shows("Has a PIN already"))
        dialogTap("Letter")
        rule.waitForIdle()
        assertTrue(shows("Choose a file"))
        rule.shot("pin-choose")
        dialogTap("Contract")
        rule.until { shows("Create a PIN") }
        assertFalse(shows("Choose a file"))
        type("2468"); rule.until { shows("Enter it again") }; type("2468")
        rule.until { library.tree[d.id]?.lock != null }
        assertEquals(1, none)
    }

    @Test
    fun theTileSetPinAsksForADocument() {
        doc("Contract")
        LastSection.set(app, Section.EDIT)
        val model = AppModel(app).also { it.setDemo(true) }
        show { PrintJetApp(model, checkUpdates = false) }
        rule.onNodeWithContentDescription("All tools").performClick()
        tap("Set PIN")
        rule.until { shows("Choose a file") }
        dialogTap("Contract")
        rule.until { shows("Create a PIN") }
    }

    // ---- The Safe ----

    private lateinit var safe: Safe
    private val opened = mutableListOf<String>()
    private fun openSafe() = rule.runOnIdle { safe.open { opened += it } }

    @Test
    fun theFirstTapMakesItsPinAndOffersAFalseOne() {
        show { safe = rememberSafe() }
        assertTrue(safe.visible)
        openSafe()
        rule.shot("safe-create")
        type("3333"); rule.until { shows("Enter it again") }; type("3333")
        rule.until { shows("Set a false PIN") }
        rule.shot("safe-offer")
        dialogTap("Set a false PIN")
        rule.until { shows("Create a false PIN") }
        miss("3333", "This PIN can't be used here. Choose another one.")
        rule.shot("safe-false")
        type("4444"); rule.until { shows("Enter it again") }; type("4444")
        rule.until { shows("The false PIN is set") }
        rule.shot("safe-false-set")
        dialogTap("OK")
        rule.until { opened == listOf(Library.SAFE) }

        openSafe()
        rule.until { shows("Safe") }
        rule.shot("safe-open")
        miss("5555")
        type("4444")
        rule.until { opened.size == 2 }
        openSafe()
        type("3333")
        rule.until { opened == listOf(Library.SAFE, Library.DECOY, Library.SAFE) }
    }

    @Test
    fun theSafeIsHiddenWithItsPin() {
        setSafe("3333")
        show { safe = rememberSafe() }
        rule.runOnIdle { safe.hide() }
        type("3333")
        rule.until { shows("The Safe is hidden") }
        rule.shot("safe-hidden")
        rule.until { !safe.visible }
        assertFalse(locks.state.value.safeVisible)
    }

    @Test
    fun removingAllPinsFromTheSafesOwnDialogSaysSoAndLeavesNoNewQuestion() {
        setSafe("3333")
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        show { safe = rememberSafe() }
        openSafe()
        rule.onNodeWithText("Forgot it? Remove all PINs").performScrollTo().performClick()
        dialogTap("Continue")
        rule.waitForIdle()
        shadowOf(rule.activity).run { val i = nextStartedActivityForResult; rule.runOnUiThread { receiveResult(i.intent, Activity.RESULT_OK, null) } }
        rule.until { shows("All PINs are removed") }
        assertNull(locks.state.value.safe)
        dialogTap("OK")
        rule.waitForIdle()
        assertFalse(shows("Create a PIN for the Safe"))
        assertFalse(shows("Enter its PIN."))
        assertTrue(opened.isEmpty())
    }

    // ---- Settings ----

    @Test
    fun hidingAndShowingTheSafeInSettingsAskItsPin() {
        setSafe("3333", "4444")
        settings()
        tap("Safe")
        rule.until { shows("Hide the Safe") }
        type("3333")
        rule.until { shows("The Safe is hidden") }
        dialogTap("OK")
        rule.until { !locks.state.value.safeVisible }
        tap("Safe")
        rule.until { shows("Show the Safe") }
        rule.shot("safe-show")
        miss("5555")
        assertFalse(locks.state.value.safeVisible)
        // The false one does the same.
        type("4444")
        rule.until { locks.state.value.safeVisible }
        assertFalse(shows("Show the Safe"))
    }

    @Test
    fun aRowOfTheSettingsIsOneSwitchWithItsName() {
        settings()
        rule.onAllNodes(isToggleable()).assertCountEquals(2)
        rule.onNode(isToggleable() and hasText("App PIN")).assertIsOff()
        rule.onNode(isToggleable() and hasText("Safe")).assertIsOn()
    }

    @Test
    fun aSafeWithoutAPinIsHiddenAndShownAtOnce() {
        settings()
        tap("Safe")
        rule.until { shows("The Safe is hidden") }
        dialogTap("OK")
        rule.until { !locks.state.value.safeVisible }
        tap("Safe")
        rule.until { locks.state.value.safeVisible }
    }

    private fun settings(dark: Boolean = false) = show(dark) { Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { LockSettings() } }

    @Test
    fun theAppPinIsTurnedOnAndOffInSettings() {
        finger.support = Biometrics.Support.READY
        settings()
        rule.shot("lock-settings")
        tap("App PIN")
        rule.shot("app-pin-create")
        type("1357"); rule.until { shows("Enter it again") }; type("1357")
        rule.until { locks.state.value.app != null }
        assertTrue("on by itself where the phone can", locks.state.value.appFingerprint)
        assertFalse(locks.isAppLocked)
        finger.answer.complete(false)
        tap("App PIN")
        rule.until { shows("Turn off the app PIN") }
        miss("0000")
        type("1357")
        rule.until { locks.state.value.app == null }
        assertFalse(locks.state.value.appFingerprint)
    }

    @Test
    fun theFalsePinDoesNotGiveItselfAway() {
        setSafe("3333", "4444")
        doc("Decoy", folder = Library.DECOY)
        doc("Third", folder = Library.DECOY_OF_DECOY)
        settings(dark = true)
        rule.shot("lock-settings-dark")
        // With the false PIN it looks as if there were none, and one can be made.
        tap("False PIN")
        type("4444")
        rule.until { shows("Create a false PIN") }
        type("5555"); rule.until { shows("Enter it again") }; type("5555")
        rule.until { shows("The false PIN is set") }
        dialogTap("OK")
        // A Safe of its own: with the same files it would give itself away.
        assertEquals(Library.DECOY_OF_DECOY, runBlocking { locks.safePin("5555") }?.folder)
        assertEquals(Library.DECOY, runBlocking { locks.safePin("4444") }?.folder)
        // Changing "the" PIN with it changes the false one only.
        tap("Change PIN")
        type("4444")
        rule.until { shows("Create a new PIN") }
        type("6666"); rule.until { shows("Enter it again") }; type("6666")
        rule.until { runBlocking { locks.safePin("6666") } != null }
        assertEquals(Library.DECOY, runBlocking { locks.safePin("6666") }?.folder)
        assertEquals(Library.SAFE, runBlocking { locks.safePin("3333") }?.folder)
        // The real one shows it and can turn it off.
        tap("False PIN")
        type("3333")
        rule.until { shows("The false PIN is on") }
        rule.shot("false-on")
        dialogTap("Turn off")
        rule.until { locks.state.value.decoy == null }
        assertNull(locks.state.value.spare)
        assertEquals(listOf("Safe", "Safe (1)"), library.docs.value.filter { it.isFolder }.map { it.name }.sorted())
    }

    @Test
    fun allPinsGoOnlyAfterThePhonesOwnLock() {
        setSafe("3333")
        val d = doc("Contract", "1111")
        val phone = shadowOf(app.getSystemService(KeyguardManager::class.java))
        settings()
        tap("Remove all PINs")
        rule.shot("remove-all")
        phone.setIsDeviceSecure(false)
        dialogTap("Continue")
        rule.until { shows("Your phone has no lock") }
        rule.shot("remove-no-lock")
        dialogTap("Cancel")
        assertTrue(library.tree[d.id]!!.lock != null)

        phone.setIsDeviceSecure(true)
        tap("Remove all PINs")
        dialogTap("Continue")
        rule.waitForIdle()
        fun answer(code: Int) = shadowOf(rule.activity).run { val i = nextStartedActivityForResult; rule.runOnUiThread { receiveResult(i.intent, code, null) } }
        answer(Activity.RESULT_CANCELED)
        rule.waitForIdle()
        assertTrue(library.tree[d.id]!!.lock != null)
        dialogTap("Continue")
        rule.waitForIdle()
        answer(Activity.RESULT_OK)
        rule.until { shows("All PINs are removed") }
        assertNull(library.tree[d.id]!!.lock)
        assertNull(locks.state.value.safe)
        dialogTap("OK")
        rule.waitForIdle()
        assertTrue(shows("No file or folder has one"))
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 2f)
    fun largeTextOnASmallPhone() {
        val d = doc("The contract with the landlord")
        var open by mutableStateOf(true)
        show { Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { LockSettings() }; if (open) LockDialog(d) { open = false } }
        rule.shot("small-create")
        rule.runOnIdle { open = false }
        rule.shot("small-settings")
        runBlocking { val k = Pins.keep("1111"); library.update(d.id) { it.copy(lock = ItemLock(k, false)) } }
        rule.runOnIdle { open = true }
        rule.shot("small-ask")
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun aSmallPhone() {
        finger.support = Biometrics.Support.READY
        val d = doc("Contract")
        show { LockDialog(d) {} }
        rule.shot("small-normal")
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun aPhoneOnItsSide() {
        val d = doc("Contract", "1111")
        show { LockDialog(d) {} }
        rule.shot("side")
        type("1111")
        rule.until { library.tree[d.id]?.lock == null }
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun anOpenFold() {
        locks.onStop(0)
        var open by mutableStateOf(true)
        val d = doc("Contract", "1111")
        show { Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { LockSettings() }; if (open) LockDialog(d) { open = false } }
        rule.shot("fold-ask")
        rule.runOnIdle { open = false }
        rule.shot("fold-settings")
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun anOpenFoldTurned() {
        setApp("1357")
        locks.onStop(0)
        show { AppLock { Text("My files") } }
        rule.until { shows("Enter your PIN") }
        rule.shot("fold-app-lock")
        type("1357")
        rule.until { shows("My files") }
    }
}
