package app.printjet.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.files.Library
import app.printjet.onMain
import app.printjet.shot
import app.printjet.until
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bin, new folders, what closes by itself, and the recent documents on Home. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FilesBinTest : FilesTab() {

    @Test
    fun theBinShowsUpWithUndoAndCanBeEmptied() {
        fill()
        show()
        assertFalse(shown("Bin"))
        tap("Menu of Manual")
        rule.onNodeWithText("Delete").performScrollTo().performClick()
        rule.until { shown("“Manual” moved to the bin") }
        assertEquals("said once", 1, rule.onAllNodesWithText("moved to the bin", substring = true).fetchSemanticsNodes().size)
        rule.onNodeWithText("Undo").performClick()
        rule.until { library.tree[id("Manual")]!!.binned == null }
        onMain { library.bin(listOf(id("Bills"))); Thread.sleep(5); library.bin(listOf(id("Manual"))) }
        rule.until { shown("Bin") }
        rule.shot("files-with-bin")
        rule.onNodeWithText("Bin").performClick()
        rule.until { model.list.value!!.items.map { it.name } == listOf("Manual", "Bills") }
        rule.shot("bin")
        rule.onNodeWithText("Manual").performClick()
        rule.waitForIdle()
        assertNull("it can't be opened here", model.shown.value)
        rule.onNodeWithText("Restore").performClick()
        rule.until { library.tree[id("Manual")]!!.binned == null }
        onMain { library.bin(listOf(id("Manual"))) }
        rule.until { model.list.value!!.items.map { it.name } == listOf("Manual", "Bills") }
        rule.runOnIdle { model.search("wat") }
        rule.until { shown("Water") }
        rule.runOnIdle { model.search(null) }
        rule.waitForIdle()
        rule.onNodeWithText("Bills").performClick()
        rule.until { shown("Water") }
        tap("Back")
        rule.until { model.list.value!!.folder == FilesModel.binOf(null) }
        tap("Menu of the bin")
        rule.onNodeWithText("Empty the bin").performClick()
        rule.shot("bin-empty-ask")
        val ids = listOf(id("Bills"), id("Water"), id("Manual"))
        rule.onNodeWithText("Empty").performClick()
        rule.until { shown("The bin is empty") }
        assertFalse("nothing to bring back any more", shown("Undo"))
        rule.shot("bin-empty")
        assertTrue(ids.none { library.tree[it] != null })
        tap("Menu of the bin")
        rule.onNodeWithText("Turn the bin off").performClick()
        rule.onNodeWithText("Turn off").performClick()
        rule.until { !FilePrefs.bin(app) && model.folder.value == null }
        assertNotNull(library.tree[id("Garden")])
    }

    @Test
    fun aNewFolderHasTheDateAndRefusesWrongNames() {
        show()
        // The Safe stands above: something is in here.
        rule.onNodeWithText("No documents here yet").assertExists()
        rule.shot("files-first")
        tap("New folder")
        rule.shot("files-new-folder")
        rule.onNode(hasSetTextAction()).performTextReplacement("a/b")
        rule.onNodeWithText("Create folder").performScrollTo().performClick()
        assertEquals(0, library.docs.value.size)
        rule.onNode(hasSetTextAction()).performTextReplacement("Letters")
        rule.onNodeWithText("Create folder").performScrollTo().performClick()
        rule.until { shown("Letters") && !shown("Create folder") }
        assertEquals("Letters", library.docs.value.single().name)
    }

    @Test
    fun leavingClosesTheSafeAndLockedFolders() {
        fill()
        runBlocking { library.add(text("Hidden.txt"), folder = Library.SAFE) }
        show()
        for (closed in listOf(Library.SAFE, Library.DECOY, id("Private"), FilesModel.binOf(Library.SAFE))) {
            rule.runOnIdle { model.openFolder(closed) }
            rule.until { model.list.value!!.folder == closed }
            there = false
            rule.waitForIdle()
            assertNull(closed, model.folder.value)
            there = true
            rule.waitForIdle()
        }
        rule.runOnIdle { model.openFolder(id("Bills")); model.show(id("Hidden")) }
        rule.waitForIdle()
        rule.runOnIdle { model.closeLocked(leftApp = true) }
        assertNull(model.shown.value)
        assertEquals("others stay open", id("Bills"), model.folder.value)
        rule.runOnIdle { model.show(id("Passport copy")); model.closeLocked(leftApp = true) }
        assertEquals("work on an open document goes on", id("Passport copy"), model.shown.value)
        rule.runOnIdle { model.closeLocked(leftApp = false) }
        assertNull(model.shown.value)
    }

    @Test
    fun theBinSaysNothingOfTheSafe() {
        fill()
        runBlocking {
            for ((name, safe) in listOf("Will" to Library.SAFE, "Decoy" to Library.DECOY)) library.bin(listOf(library.add(text("$name.txt"), folder = safe).id))
        }
        show()
        assertFalse("not even that there is something", shown("Bin"))
        runBlocking { library.bin(listOf(id("Manual"))) }
        rule.until { shown("Bin") }
        assertEquals("not counted", 1, model.list.value!!.bin.size)
        rule.onNodeWithText("Bin").performClick()
        rule.until { model.list.value!!.items.map { it.name } == listOf("Manual") }
        rule.runOnIdle { model.search("i") }
        rule.until { model.found.value?.text == "i" }
        assertTrue("not found", model.found.value!!.byName.isEmpty())
        rule.runOnIdle { model.search(null); model.emptyBin(FilesModel.binOf(null)) }
        rule.until { shown("The bin is empty") }
        assertNotNull("emptied only what it shows", library.tree[id("Will")])
        assertNotNull(library.tree[id("Decoy")])
    }

    @Test
    fun theSafeShowsAndGivesBackWhatWasDeletedInIt() {
        fill()
        runBlocking { for ((name, safe) in listOf("Will" to Library.SAFE, "Decoy" to Library.DECOY)) library.add(text("$name.txt"), folder = safe) }
        show()
        rule.runOnIdle { model.openFolder(Library.SAFE) }
        rule.until { shown("Will") }
        runBlocking { library.bin(listOf(id("Manual"), id("Decoy"))); library.bin(listOf(id("Will"))) }
        rule.until { shown("Bin") }
        assertEquals("only its own", listOf("Will"), model.list.value!!.bin.map { it.name })
        rule.onNodeWithText("Bin").performClick()
        rule.until { model.list.value!!.items.map { it.name } == listOf("Will") }
        runBlocking { library.restore(listOf(id("Will"))) }
        rule.until { model.list.value!!.items.isEmpty() }
        assertEquals(Library.SAFE, library.tree[id("Will")]!!.folder)
        rule.runOnIdle { model.openFolder(Library.SAFE) }
        rule.until { shown("Will") }
        rule.runOnIdle { model.move(listOf(library.tree[id("Will")]!!), Library.DECOY) }
        rule.until { shown("“Will” moved to the Safe") }
        rule.runOnIdle { model.openFolder(null) }
        rule.until { shown("Bills") }
        rule.waitForIdle()
        assertFalse("its name goes with the Safe", shown("“Will” moved to the Safe"))
    }

    @Test
    fun aFolderThatIsDeletedWhileOpenIsLeft() {
        fill()
        show()
        rule.runOnIdle { model.openFolder(id("Bills")) }
        rule.until { shown("Water") }
        runBlocking { library.bin(listOf(id("Bills"))) }
        rule.until { model.folder.value == null && shown("Manual") }
    }

    @Test
    fun whatComesFirstLaterIsSeenAtOnce() {
        fill()
        show()
        runBlocking { library.bin(listOf(id("Photos"))) }
        rule.until { model.list.value!!.bin.isNotEmpty() }
        rule.waitForIdle()
        rule.onNodeWithText("Bin").assertIsDisplayed()
        there = false
        rule.until { shown("Budget") }
        rule.waitForIdle()
        runBlocking { library.add(text("New.txt")) }
        rule.until { model.recent.value!!.second.first().name == "New" }
        rule.waitForIdle()
        rule.onNodeWithText("New").assertIsDisplayed()
    }

    @Test
    fun whatIsOpenedIsTheFirstOfTheRecentDocuments() {
        fill()
        there = false
        show()
        val old = library.tree[id("Electricity")]!!
        // The list is made on another thread: it may still lack the last one.
        rule.until { model.recent.value?.second?.last()?.id == old.id }
        rule.runOnIdle { model.show(old.id) }
        rule.until { model.recent.value!!.second.first().id == old.id }
        rule.waitForIdle()
        rule.onNodeWithText("Electricity").assertIsDisplayed()
        assertEquals("what is in it is as old as before", old.changed, library.tree[old.id]!!.changed)
        rule.runOnIdle { model.star(library.tree[id("Water")]!!) }
        rule.until { library.tree[id("Water")]!!.starred }
        assertEquals("a star isn't use, and the same after a restart", old.id, Library(library.dir).tree.recent().first().id)
    }

    @Test
    fun homeShowsTheTenUsedLast() {
        there = false
        show()
        assertFalse("nothing while there are none", shown("Recent documents"))
        fill()
        runBlocking { repeat(4) { library.add(text("Extra $it.txt")) } }
        rule.until { shown("Extra 3") }
        val ten = model.recent.value!!.second
        assertEquals(10, ten.size)
        assertEquals(ten.map { it.changed }.sortedDescending(), ten.map { it.changed })
        rule.waitForIdle()
        rule.shot("recent-home")
        rule.onNodeWithText("Extra 3").performClick()
        assertEquals(id("Extra 3"), model.shown.value)
        tap("Menu of Extra 3")
        rule.onNodeWithText("Share").performClick()
        assertEquals(Tool.SHARE, opened.single().first)
        rule.onNodeWithText("See all").performClick()
        assertNull("the document from before isn't in front of it", model.shown.value)
        there = true
        rule.until { model.list.value?.folder == FilesModel.RECENT && shown("Last used first") }
        assertEquals("all of them, not of locked folders", 14, model.list.value!!.items.size)
        rule.shot("recent-all")
    }
}
