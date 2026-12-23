package app.printjet.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.printjet.files.DocSort
import app.printjet.files.FilesModel
import app.printjet.files.Reminder
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.until
import java.io.File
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

/** The Files tab as somebody uses it: open, sort, filter, star, search. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FilesScreenTest : FilesTab() {

    @Test
    fun theListShowsWhatThereIs() {
        fill()
        show()
        rule.until { listOf("Rental agreement", "Garden").all { File(library.side(library.tree[id(it)]!!), "thumb.jpg").isFile } }
        rule.waitForIdle()
        for (t in listOf("My files", "Bills", "3 items", "No items", "3 pages")) assertTrue(t, shown(t))
        rule.shot("files-grid-light")
        // Drawn narrower beside "3 items", but as large to a finger as any other button.
        rule.onNodeWithContentDescription("Menu of Bills").assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
        dark = true
        rule.shot("files-grid-dark")
        tap("Show as a list")
        assertTrue(shown("PDF · 2 pages"))
        rule.shot("files-list-dark")
        dark = false
        rule.shot("files-list-light")
        scale = 2f
        rule.shot("files-list-large")
        tap("Show as tiles")
        rule.runOnIdle { model.sortBy(DocSort.CREATED_NEW) }
        rule.waitForIdle()
        rule.shot("files-grid-large")
        rule.runOnIdle { model.select(library.docs.value.map { it.id }.toSet()) }
        rule.waitForIdle()
        rule.shot("files-select-large")
        rule.runOnIdle { model.search("a") }
        rule.waitForIdle()
        rule.shot("search-large")
        assertFalse("nothing of a locked one is drawn or kept", File(library.side(library.tree[id("Passport copy")]!!), "thumb.jpg").exists())
        assertTrue("remembered", FilesModel(app).grid.value)
    }

    @Test
    fun aReminderThatHasPassedHasASignOfItsOwn() {
        val now = System.currentTimeMillis()
        runBlocking {
            library.addFolder("Bills") { it.copy(reminder = Reminder(1, "", now + 3_600_000)) }
            library.addFolder("Flat") { it.copy(reminder = Reminder(1)) }
            library.add(text("Lease.txt")) { it.copy(reminder = Reminder(now + 3_000)) }
        }
        show()
        fun sign(name: String, what: String) = rule.onNode(hasText(name) and hasContentDescription(what)).assertExists()
        sign("Bills", "Has a reminder")
        sign("Flat", "Its reminder has passed")
        rule.shot("files-reminders")
        // This one passes while PrintJet is in the background.
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep((now + 3_010 - System.currentTimeMillis()).coerceAtLeast(0))
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        sign("Lease", "Its reminder has passed")
    }

    @Test
    fun foldersOpenAndBackLeavesThem() {
        fill()
        show()
        rule.onNodeWithText("Bills").performClick()
        rule.until { shown("Electricity") }
        assertFalse(shown("Manual"))
        rule.onNodeWithText("Electricity").performClick()
        rule.until { model.shown.value == id("Electricity") }
        rule.runOnIdle { model.show(null) }
        rule.waitForIdle()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.until { shown("Manual") }
        rule.onNodeWithText("Empty").performClick()
        rule.until { shown("Nothing in here yet") }
        rule.shot("files-empty-folder")
    }

    @Test
    fun theOrderIsChosenOnceForAllFolders() {
        fill()
        show()
        rule.onNodeWithText("Custom").performClick()
        rule.waitForIdle()
        rule.shot("files-sort")
        rule.onNodeWithText("Name, A to Z").performClick()
        rule.until { model.list.value!!.items.first().name == "Bills" && model.list.value!!.items[1].name == "Budget" }
        rule.onNodeWithText("Bills").performClick()
        rule.until { model.list.value!!.items.map { it.name } == listOf("Electricity", "Meter", "Water") }
        rule.onNodeWithText("Name, A to Z").performClick()
        rule.waitForIdle()
        assertFalse("only at the top", shown("Recent"))
        assertEquals("remembered", DocSort.NAME_UP, FilesModel(app).sort.value)
        rule.onAllNodesWithText("Name, A to Z").onLast().performClick()
        rule.runOnIdle { model.openFolder(null); model.sortBy(DocSort.RECENT) }
        rule.until { model.list.value!!.let { it.sort == DocSort.RECENT && it.folder == null } }
        val recent = model.list.value!!.items.map { it.name }
        assertTrue("of all folders", "Water" in recent)
        assertFalse("not of locked ones", "Diary" in recent || "Bills" in recent)
        // The way to the bin and the Safe is there in this order too.
        runBlocking { library.bin(listOf(id("Manual"))) }
        rule.until { shown("Bin") && shown("Safe") }
        rule.waitForIdle()
        rule.shot("files-recent-places")
        rule.onNodeWithText("Bin").performClick()
        rule.until { shown("Manual") }
    }

    @Test
    fun aFolderIsAsLargeAsWhatItHolds() {
        fill()
        show()
        fun sorted(by: DocSort): List<String> {
            rule.runOnIdle { model.sortBy(by) }
            rule.until { model.list.value!!.sort == by }
            return model.list.value!!.items.map { it.name }
        }
        assertEquals("after the documents", listOf("Bills", "Private", "Empty"), sorted(DocSort.SIZE_LARGE).takeLast(3))
        assertEquals(listOf("Empty", "Private", "Bills"), sorted(DocSort.SIZE_SMALL).takeLast(3))
    }

    @Test
    fun aTapOnTheNameOfTheOpenFolderRenamesIt() {
        fill()
        show()
        rule.onNodeWithText("My files").assertHasNoClickAction()
        val bills = id("Bills")
        rule.runOnIdle { model.openFolder(bills) }
        rule.until { shown("Electricity") }
        rule.onNodeWithText("Bills").performClick()
        rule.until { shown("Rename folder") }
        rule.onNode(hasSetTextAction()).performTextReplacement("Bills 2026")
        rule.onNodeWithText("Rename").performScrollTo().performClick()
        rule.until { library.tree[bills]!!.name == "Bills 2026" && !shown("Rename folder") }
        // Not in the bin, where nothing can be changed.
        runBlocking { library.bin(listOf(bills)) }
        rule.until { shown("Manual") }
        rule.runOnIdle { model.openFolder(bills) }
        rule.until { shown("Electricity") }
        rule.onNodeWithText("Bills 2026").assertHasNoClickAction()
    }

    @Test
    fun filtersListDocumentsOfAllFoldersAndTellOnceWhatIsLeftOut() {
        fill()
        show()
        tap("Show the filters")
        rule.until { model.list.value!!.items.none { it.isFolder } }
        assertEquals("every document but the one in the locked folder", 10, model.list.value!!.items.size)
        rule.shot("files-filter-all")
        chip("PDF")
        rule.until { model.list.value!!.items.map { it.name }.toSet() == setOf("Electricity", "Water", "Manual", "Passport copy") }
        rule.until { shown("Locked folders are left out") }
        rule.shot("files-filter-tip")
        rule.onNodeWithText("Got it").performClick()
        chip("TXT")
        rule.until { model.list.value!!.items.size == 5 }
        assertFalse("told once", shown("Locked folders are left out"))
        rule.shot("files-filter")
        chip("All")
        rule.until { model.list.value!!.let { l -> l.filters?.isEmpty() == true && l.items.size == 10 } }
        chip("Shared")
        rule.until { shown("No document fits") }
        rule.shot("files-filter-nothing")
        rule.onNodeWithText("Show all").performClick()
        rule.until { model.list.value!!.let { l -> l.filters?.isEmpty() == true && l.items.size == 10 } }
        tap("Close the filters")
        rule.until { shown("Bills") }
    }

    @Test
    fun whatIsMarkedGoesToMergeInTheOrderOfTheTaps() {
        fill()
        show()
        val both = listOf("Manual", "Rental agreement")
        assertEquals("the list has them the other way round", both.reversed(), names().filter { it in both })
        tap("Select")
        for (name in both) rule.onNodeWithText(name).performClick()
        rule.onNodeWithText("Selected: 2").assertExists()
        rule.onNodeWithText("More").performClick()
        rule.onNodeWithText("Merge").performClick()
        rule.until { opened.isNotEmpty() }
        assertEquals(Tool.MERGE to both.map { library.uriOf(library.tree[id(it)]!!) }, opened.single())
    }

    @Test
    fun theFirstStarSaysWhereToFindThem() {
        fill()
        show()
        rule.onNodeWithContentDescription("Star Manual").performClick()
        rule.until { library.tree[id("Manual")]!!.starred && shown("Find starred documents again") }
        rule.shot("files-star")
        rule.onNodeWithText("Got it").performClick()
        rule.onNodeWithContentDescription("Take the star off Manual").performClick()
        rule.until { !library.tree[id("Manual")]!!.starred }
        rule.onNodeWithContentDescription("Star Manual").performClick()
        rule.until { library.tree[id("Manual")]!!.starred }
        assertFalse(shown("Find starred documents again"))
    }

    @Test
    fun searchLooksAtNamesAndContents() {
        fill()
        DocText.keep(library, library.tree[id("Electricity")]!!, listOf("The amount due for March is 40 euros"))
        DocText.keep(library, library.tree[id("Passport copy")]!!, listOf("Amount of secrets"))
        show()
        tap("Search")
        rule.waitForIdle()
        rule.onNodeWithText("Names and text of documents").assertExists()
        rule.onNode(hasSetTextAction()).performTextInput("AMOUNT")
        rule.until { shown("By content (2)") }
        assertTrue(shown("By name (0)"))
        rule.onNodeWithText("Read text").assertIsDisplayed()
        assertTrue("nothing of its text", shown("Locked"))
        assertFalse(shown("Amount of secrets"))
        rule.shot("search-all")
        rule.onNodeWithText("Electricity").performClick()
        rule.until { shown("1 of 1") }
        Thread.sleep(500)
        rule.shot("search-hit")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Name").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("e")
        rule.until { shown("By name (9)") }
        assertFalse("not in locked folders", shown("Diary"))
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertNull(model.search.value)
        rule.until { shown("Bills") }
    }

    @Test
    fun whatHasNoTextYetCanBeReadForTheSearch() {
        fill()
        runBlocking { library.add(File(app.cacheDir, "Broken.pdf").apply { writeText("no pdf") }) }
        DocText.keep(library, library.tree[id("Garden")]!!, listOf(""))
        DocText.keep(library, library.tree[id("Meter")]!!, listOf(""))
        show()
        tap("Search")
        rule.onNode(hasSetTextAction()).performTextInput("tenant")
        rule.onNodeWithText("Content").performClick()
        rule.until { shown("Read more documents?") }
        rule.shot("search-unread")
        rule.onNodeWithText("Choose documents").performClick()
        rule.onNodeWithText("Rental agreement.pdf").performClick()
        rule.shot("search-unread-choose")
        rule.onNodeWithText("Read").performClick()
        rule.until { shown("By content (1)") }
        rule.shot("search-unread-left")
        rule.onNodeWithText("Read text").performClick()
        rule.onNodeWithText("Read all 6").performClick()
        rule.until { model.reading.value == null && model.found.value!!.unread.isEmpty() }
        assertEquals("One document couldn't be read. It may have a password.", model.message.value?.text)
        assertNotNull(DocText.known(library, library.tree[id("Electricity")]!!))
    }
}
