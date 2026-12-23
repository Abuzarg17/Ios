package app.printjet.ui

import android.os.Looper
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.lock.LockState
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import app.printjet.shot
import app.printjet.until
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** My files with the real PIN dialogs: what the list shows of locked things and of the Safe, and what asks before it works. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class LockedFilesTest : FilesTab() {

    private val locks get() = Locks.of(app)

    @Before
    fun setUp() = runBlocking {
        val safe = Pins.keep("3333")
        locks.change { LockState(safe = safe) }
        locks.forgetUnused()
    }

    @After
    fun tearDown() = runBlocking { locks.change { LockState() } }

    private fun add(name: String, pin: String? = null, folder: String? = null): Doc = runBlocking {
        val lock = pin?.let { ItemLock(Pins.keep(it), false) }
        library.add(pdf(name, "Made up"), folder = folder) { it.copy(lock = lock) }
    }

    private fun folder(name: String, pin: String? = null) = runBlocking {
        val lock = pin?.let { ItemLock(Pins.keep(it), false) }
        library.addFolder(name) { it.copy(lock = lock) }
    }

    private fun type(pin: String) {
        for (d in pin) rule.onNodeWithText("$d").performScrollTo().performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        rule.waitForIdle()
    }

    /** Until the pictures of [names] are there. */
    private fun pictures(vararg names: String) {
        rule.until { names.all { library.side(library.tree[id(it)]!!).resolve("thumb.jpg").isFile } }
        rule.waitForIdle()
    }

    private fun choose(of: String, what: String) {
        rule.onNodeWithContentDescription("Menu of $of").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText(what).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** LOC-7, LOC-23. */
    @Test
    fun theMenuAsksForThePinsBeforeItWorks() {
        val secret = add("Secret", "1111")
        val room = folder("Room")
        val deep = runBlocking { library.addFolder("Deep", room.id) }
        add("Inner", "2222", deep.id)
        show()
        choose("Secret", "Share")
        assertTrue("nothing yet", opened.isEmpty())
        type("9999")
        rule.until { shown("Wrong PIN. Try again.") }
        assertTrue(opened.isEmpty())
        type("1111")
        rule.until { opened.map { it.first } == listOf(Tool.SHARE) }
        assertEquals(listOf(library.uriOf(secret)), opened.single().second)

        // Two folders down.
        choose("Room", "Delete")
        rule.until { shown("Inner") && shown("Enter its PIN.") }
        rule.shot("folder-asks")
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.waitForIdle()
        assertNull(library.tree[room.id]!!.binned)
        choose("Room", "Delete")
        type("2222")
        rule.until { library.tree[room.id]!!.binned != null }
    }

    /** LOC-8, LOC-17, LOC-18, LOC-24. */
    @Test
    fun theListShowsNothingOfWhatIsInside() {
        add("Secret", "1111")
        val room = folder("Private", "2222")
        add("Diary", folder = room.id)
        add("Will", folder = Library.SAFE)
        add("Manual")
        show()
        pictures("Manual")
        assertTrue("the names stay", shown("Secret") && shown("Private"))
        for (name in listOf("Secret", "Diary")) assertFalse("no picture of $name", library.side(library.tree[id(name)]!!).resolve("thumb.jpg").exists())
        rule.shot("locked-list")
        assertEquals(setOf("Secret", "Manual"), library.tree.recent().map { it.name }.toSet())
        tap("Show the filters")
        chip("PDF")
        rule.until { model.list.value!!.items.map { it.name }.toSet() == setOf("Secret", "Manual") }
        rule.until { shown("Locked folders are left out") }
    }

    @Test
    fun whatIsAskedInALockedFolderGoesWhenItCloses() {
        val room = folder("Private", "2222")
        add("Diary", folder = room.id)
        add("Will", "1111", room.id)
        show()
        locks.opened(listOf(room.lock!!.pin))
        fun goes(question: String, ask: () -> Unit) {
            rule.runOnIdle { model.openFolder(room.id) }
            rule.until { shown("Diary") }
            ask()
            rule.until { shown(question) }
            // As when PrintJet is left.
            rule.runOnIdle { model.leftApp(0, forOwn = false) }
            rule.until { model.list.value!!.folder == null }
            rule.waitForIdle()
            assertFalse(question, shown(question))
        }
        goes("Rename file") { choose("Diary", "Rename") }
        goes("Enter its PIN.") { rule.onNodeWithText("Will").performClick() }
        goes("Create folder") { tap("New folder") }
    }

    /** LOC-11, LOC-15, LOC-26. */
    @Test
    fun theSafeStandsFirstTakesDocumentsAndCanBeHidden() {
        add("Contract")
        add("Will", folder = Library.SAFE)
        show()
        pictures("Contract")
        assertTrue(shown("Safe"))
        rule.onNodeWithText("Safe").performClick()
        rule.until { shown("Enter its PIN.") }
        assertNull(model.folder.value)
        type("3333")
        rule.until { model.list.value!!.folder == Library.SAFE }
        // In tests the list comes on another thread, and Compose can miss it while the dialog closes: it changes once more.
        runBlocking { library.update(id("Will")) { it.copy(starred = true) } }
        rule.until { shown("Will") }
        pictures("Will")
        assertEquals("what is added now goes in there", Library.SAFE, model.list.value!!.into)
        rule.runOnIdle { model.up() }
        rule.until { shown("Contract") }

        choose("Contract", "Move")
        // The list under the sheet has one, too.
        rule.onAllNodesWithText("Safe").onLast().performClick()
        rule.until { shown("Enter its PIN.") }
        type("3333")
        rule.until { rule.onAllNodes(hasText("Move here") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.shot("move-in-safe")
        rule.onNodeWithText("Move here").performClick()
        rule.until { library.tree[id("Contract")]!!.folder == Library.SAFE }

        rule.onNodeWithContentDescription("Menu of the Safe").performClick()
        rule.waitForIdle()
        rule.shot("safe-menu")
        rule.onNodeWithText("Hide").performClick()
        rule.waitForIdle()
        type("3333")
        rule.until { shown("The Safe is hidden") }
        rule.onNodeWithText("OK").performClick()
        rule.until { !shown("Safe") }
    }
}
