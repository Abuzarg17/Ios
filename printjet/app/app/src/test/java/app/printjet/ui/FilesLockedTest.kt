package app.printjet.ui

import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.FilesModel
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.lock.LockState
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import app.printjet.scan.PageText
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.until
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What My files says of the Safe and of locked folders, and to whom: with the real PIN dialogs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FilesLockedTest : FilesTab() {

    private val locks get() = Locks.of(app)

    @Before
    fun noPins() = runBlocking {
        locks.change { LockState() }
        locks.forgetUnused()
    }

    @After
    fun realReader() {
        DocText.reader = TextReader.MlKit
    }

    private fun lock(pin: String) = ItemLock(runBlocking { Pins.keep(pin) }, false)
    private fun type(pin: String) {
        rule.until { rule.onAllNodes(hasContentDescription("0 of 4 digits entered")).fetchSemanticsNodes().isNotEmpty() }
        for (d in pin) rule.onNodeWithText("$d").performClick()
        // The moment in which the last dot is seen.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    }
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }

    /** A folder with a PIN, and a document in it. */
    private fun medical(): Doc = runBlocking {
        val folder = library.addFolder("Medical") { it.copy(lock = lock("1111")) }
        library.add(pdf("Blood test", "All is well"), folder = folder.id)
        folder
    }

    @Test
    fun emptyingTheBinAsksForThePinsAndThenEmptiesIt() {
        val doc = runBlocking { library.add(text("Contract.txt")) { it.copy(lock = lock("1111")) } }
        runBlocking { library.bin(listOf(doc.id)) }
        show()
        rule.runOnIdle { model.openFolder(FilesModel.binOf(null)) }
        rule.until { shown("Contract") }
        tap("Menu of the bin")
        rule.onNodeWithText("Empty the bin").performClick()
        rule.onNodeWithText("Empty").performClick()
        rule.until { shown("Enter its PIN.") }
        assertNotNull(library.tree[doc.id])
        rule.shot("bin-empty-pin")
        type("1111")
        rule.until { library.tree[doc.id] == null }
    }

    @Test
    fun aFolderDeletedForGoodAsksForWhatWasBinnedOutOfItEarlier() {
        val (folder, doc) = runBlocking {
            val folder = library.addFolder("Work")
            val doc = library.add(text("Contract.txt"), folder = folder.id) { it.copy(lock = lock("1111")) }
            library.bin(listOf(doc.id))
            library.bin(listOf(folder.id))
            folder to doc
        }
        assertEquals(listOf(folder.id, doc.id), library.tree.allOf(listOf(library.tree[folder.id]!!)).map { it.id })
        show()
        rule.runOnIdle { model.openFolder(FilesModel.binOf(null)) }
        rule.until { shown("Work") }
        tap("Menu of Work")
        rule.onNodeWithText("Delete").performClick()
        rule.until { shown("Enter its PIN.") }
        dialogCancel()
        assertNotNull("still there", library.tree[doc.id])
        tap("Menu of Work")
        rule.onNodeWithText("Delete").performClick()
        type("1111")
        rule.until { library.tree[doc.id] == null && library.tree[folder.id] == null }
    }

    private fun dialogCancel() {
        rule.onNodeWithText("Cancel").performClick()
        rule.until { !shown("Enter its PIN.") }
    }

    @Test
    fun theMessageGoesWithTheTab() {
        fill()
        show()
        rule.runOnIdle { model.move(listOf(library.tree[id("Manual")]!!), Library.SAFE) }
        rule.until { shown("“Manual” moved to the Safe") }
        there = false
        rule.waitForIdle()
        there = true
        rule.waitForIdle()
        assertNull("nobody can take it out of the Safe again without the PIN", model.message.value)
        assertFalse(shown("“Manual” moved to the Safe"))
        // The same for what a locked folder says when it is left.
        rule.runOnIdle { model.openFolder(id("Private")) }
        rule.runOnIdle { model.move(listOf(library.tree[id("Diary")]!!), id("Empty")) }
        rule.until { shown("“Diary” moved to “Empty”") }
        rule.runOnIdle { model.up() }
        rule.waitForIdle()
        assertFalse(shown("“Diary” moved to “Empty”"))
    }

    @Test
    fun undoGivesBackToTheTopWhenTheFolderHasGone() {
        fill()
        val (secret, room) = runBlocking { library.addFolder("Room", Library.SAFE).let { library.add(text("Will.txt"), folder = it.id) to it } }
        show()
        for ((doc, folder, top) in listOf(Triple(id("Water"), id("Bills"), null), Triple(secret.id, room.id, Library.SAFE))) {
            rule.runOnIdle { model.move(listOf(library.tree[doc]!!), id("Empty")) }
            rule.until { library.tree[doc]!!.folder == id("Empty") && model.message.value != null }
            val undo = model.message.value!!.undo!!
            runBlocking { library.delete(listOf(folder)) }
            rule.runOnIdle { undo() }
            rule.until { library.tree[doc]!!.folder == top }
        }
    }

    @Test
    fun readingForTheSearchStopsWhenItsFolderIsLocked() {
        fill()
        val room = runBlocking { library.addFolder("Room", Library.SAFE) }
        val docs = runBlocking { listOf("Will", "Deed").map { library.add(picture(it), folder = room.id) } }
        val page = runBlocking { library.add(picture("Diary, page 1"), folder = id("Private")) }
        // A picture takes its time on a phone. Here it takes until the end: a text file could be through before one looks.
        val held = CountDownLatch(1)
        DocText.reader = TextReader { p, _ -> held.await(); PageText(p.width, p.height, emptyList()) }
        show()
        fun reading(from: String?, some: List<Doc>, then: () -> Unit) = rule.runOnIdle {
            model.openFolder(from)
            model.read(some)
            assertEquals(some.first().name, model.reading.value?.name)
            then()
            model.reading.value?.name.also { model.stopReading() }
        }
        assertNull("the tab is left", reading(Library.SAFE, docs) { model.closeLocked(leftApp = false) })
        assertNull("the app is left", reading(Library.SAFE, docs) { model.closeLocked(leftApp = true) })
        assertNull("back out of the Safe", reading(Library.SAFE, docs) { model.up() })
        assertNull("out of a locked folder", reading(id("Private"), listOf(page)) { model.up() })
        assertEquals("still in the Safe", "Will", reading(room.id, docs) { model.up() })
        assertEquals("nothing secret", "Garden", reading(null, listOf(library.tree[id("Garden")]!!)) { model.openFolder(id("Bills")) })
        rule.waitForIdle()
        assertNull(model.reading.value)
        // Another one can begin at once, and what is left of the last one doesn't end it.
        rule.runOnIdle { model.read(listOf(library.tree[id("Manual")]!!)) }
        held.countDown()
        rule.until { model.reading.value == null }
        assertNotNull(DocText.known(library, library.tree[id("Manual")]!!))
    }

    @Test
    fun theBinDoesntSayWhatCameFromALockedFolder() {
        fill()
        val folder = medical()
        val doc = id("Blood test")
        runBlocking { library.bin(listOf(id("Manual"), doc)) }
        show()
        rule.onNodeWithText("Bin").performClick()
        rule.until { shown("Manual") && shown("From a locked folder") }
        rule.until { File(library.side(library.tree[id("Manual")]!!), "thumb.jpg").isFile }
        rule.waitForIdle()
        rule.shot("bin-locked")
        assertFalse(shown("Blood test"))
        assertFalse("no picture", File(library.side(library.tree[doc]!!), "thumb.jpg").exists())
        tap("Search")
        rule.onNode(hasSetTextAction()).performTextInput("blood")
        rule.until { model.found.value?.let { it.text == "blood" && !it.searching } == true }
        assertTrue("not even found", model.found.value!!.byName.isEmpty())
        rule.runOnIdle { model.search(null) }
        rule.until { shown("From a locked folder") }
        rule.onNodeWithText("From a locked folder").performClick()
        rule.until { shown("Medical") && shown("Enter its PIN.") }
        type("1111")
        rule.until { shown("Blood test") }
        assertNull("only its name: it can't be opened here", model.shown.value)
        rule.onNodeWithText("Blood test").performClick()
        rule.onNodeWithText("Restore").assertExists()
        rule.onNodeWithText("Restore").performClick()
        rule.until { library.tree[doc]!!.binned == null }
        assertEquals(folder.id, library.tree[doc]!!.folder)
        // Left and opened again: hidden again.
        runBlocking { library.bin(listOf(doc)) }
        rule.until { shown("Blood test") }
        rule.runOnIdle { model.up(); model.openFolder(FilesModel.binOf(null)) }
        rule.until { shown("From a locked folder") }
        assertFalse(shown("Blood test"))
        assertEquals("the folder itself has only its lock", "Medical", library.tree.veil(library.tree[folder.id]!!, emptySet()).name)
    }

    @Test
    fun theSafeClosesBehindAPickerThatTakesTooLong() {
        fill()
        show()
        rule.runOnIdle {
            model.openFolder(Library.SAFE)
            model.leftApp(1000, forOwn = true)
            model.cameBack(1000 + Locks.OWN_SCREEN_MS)
            assertEquals("ten minutes are enough for a picture", Library.SAFE, model.folder.value)
            model.leftApp(1000, forOwn = true)
            model.cameBack(1001 + Locks.OWN_SCREEN_MS)
            assertNull(model.folder.value)
            model.openFolder(Library.SAFE)
            model.cameBack(Long.MAX_VALUE)
            assertEquals("counted from the last time only", Library.SAFE, model.folder.value)
            model.leftApp(5, forOwn = false)
            assertNull(model.folder.value)
        }
    }

    @Test
    fun theFoundDocumentClosesWithItsSearch() {
        fill()
        DocText.keep(library, library.tree[id("Diary")]!!, listOf("Dear diary"))
        DocText.keep(library, library.tree[id("Manual")]!!, listOf("Dear reader"))
        show()
        rule.runOnIdle { model.openFolder(id("Private")); model.search("dear"); model.openHit(id("Diary")) }
        rule.until { shown("1 of 1") }
        rule.runOnIdle { model.closeLocked(leftApp = true) }
        rule.waitForIdle()
        rule.runOnIdle { model.search("dear") }
        rule.until { shown("By content (1)") }
        assertNull("no page opens by itself", model.hit.value)
        rule.runOnIdle { model.openHit(id("Manual")); model.search(null); model.search("dear") }
        assertNull(model.hit.value)
    }

    @Test
    fun aLockedDocumentShowsItsWordsAfterItsPin() {
        val doc = runBlocking { library.add(pdf("Contract", "Rent")) { it.copy(lock = lock("1111")) } }
        DocText.keep(library, doc, listOf("The rent is 900"))
        show()
        rule.runOnIdle { model.search("rent") }
        rule.until { shown("Contract") && shown("Locked") }
        rule.onNodeWithText("Contract").performClick()
        rule.until { shown("Enter its PIN.") }
        assertFalse(shown("The rent is 900"))
        type("1111")
        rule.until { shown("The rent is 900") }
        rule.runOnIdle { model.closeLocked(leftApp = true) }
        rule.waitForIdle()
        assertFalse("closed with the app", shown("The rent is 900"))
    }

    @Test
    fun theSearchGoesOnInALockedFolderAfterItsPin() {
        val folder = medical()
        DocText.keep(library, library.tree[id("Blood test")]!!, listOf("All is well"))
        show()
        rule.runOnIdle { model.search("blood") }
        rule.until { shown("Nothing found") && shown("Not searched: locked folders") }
        rule.shot("search-locked")
        rule.onNodeWithText("Open it to search in it").performClick()
        rule.until { shown("Enter its PIN.") }
        type("1111")
        rule.until { model.folder.value == folder.id && shown("Blood test") }
        assertEquals("the words stay", "blood", model.search.value)
        rule.runOnIdle { model.keepSearch() }
        assertTrue("nothing searched for in here is remembered", model.earlier.value.isEmpty())
        rule.runOnIdle { model.openFolder(Library.SAFE); model.keepSearch() }
        assertTrue(model.earlier.value.isEmpty())
        back()
        assertNull(model.search.value)
    }
}
