package app.printjet.ui

import org.robolectric.Shadows.shadowOf
import kotlinx.coroutines.runBlocking
import java.time.Duration
import app.printjet.lock.Pins
import app.printjet.lock.Locks
import app.printjet.lock.LockState
import androidx.compose.ui.test.performScrollTo
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import app.printjet.files.DocSort
import app.printjet.files.Library
import app.printjet.shot
import app.printjet.until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Selecting and dragging in the Files tab. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FilesDragTest : FilesTab() {

    /** A finger from one item to others; [hold]: after a long press. */
    private fun drag(from: String, hold: Boolean, vararg to: Pair<String, Offset>, shot: String? = null) {
        fun place(name: String) = rule.onNode(hasText(name)).fetchSemanticsNode().boundsInRoot
        // The rows come with the list, which is made on another thread.
        rule.until { (listOf(from) + to.map { it.first }).all(::shown) }
        val start = place(from).center
        val ways = to.map { (name, at) -> place(name).let { Offset(it.left + it.width * at.x, it.top + it.height * at.y) } }
        val root = rule.onNode(isRoot())
        root.performTouchInput { down(start) }
        if (hold) rule.mainClock.advanceTimeBy(700)
        root.performTouchInput {
            var last = start
            for (w in ways) {
                for (i in 1..5) moveTo(last + (w - last) * (i / 5f), delayMillis = 20)
                last = w
            }
        }
        rule.waitForIdle()
        shot?.let(rule::shot)
        root.performTouchInput { up() }
        rule.waitForIdle()
    }

    /** Waits until the rows stand as the library has them: a finger is put where a row is on the screen. */
    private fun drawn() = rule.until {
        val tops = names().take(6).map { rule.onAllNodes(hasText(it)).fetchSemanticsNodes().singleOrNull()?.boundsInRoot?.top }
        tops.all { it != null } && tops.filterNotNull() == tops.filterNotNull().sorted()
    }

    private val middle = Offset(0.5f, 0.4f)

    @Test
    fun selectingMarksAllOrSomeAndEndsWithBack() {
        fill()
        show()
        tap("Select")
        rule.onNodeWithText("Selected: 0").assertExists()
        rule.onNodeWithText("Manual").performClick()
        rule.onNodeWithText("Selected: 1").assertExists()
        rule.onNodeWithText("Manual").assertIsOn()
        rule.onNodeWithText("Bills").assertIsOff()
        rule.shot("files-select")
        rule.onNodeWithText("Select all").performClick()
        rule.onNodeWithText("Selected: 10").assertExists()
        rule.onNodeWithText("Deselect all").performClick()
        rule.onNodeWithText("Selected: 0").assertExists()
        rule.onNodeWithText("Manual").performClick()
        rule.onNodeWithText("Share").performClick()
        assertEquals(Tool.SHARE, opened.single().first)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertNull(model.selected.value)
        assertTrue(shown("My files"))
    }

    @Test
    fun aLongPressSelectsAndAFingerSidewaysMarksARun() {
        fill()
        show()
        drag("Bills", hold = true)
        assertEquals("it doesn't open", setOf(id("Bills")), model.selected.value)
        assertNull(model.folder.value)
        rule.runOnIdle { model.select(emptySet()) }
        drag("Bills", hold = false, "Private" to middle, "Garden" to middle)
        assertEquals(setOf("Bills", "Private", "Empty", "Rental agreement", "Manual", "Garden"), model.selected.value!!.map { library.tree[it]!!.name }.toSet())
        drag("Garden", hold = false, "Manual" to middle)
        assertEquals("the first was marked: these aren't any more", setOf("Bills", "Private", "Empty", "Rental agreement"), model.selected.value!!.map { library.tree[it]!!.name }.toSet())
    }

    @Test
    fun aFingerPastTheEndsMarksUpToThem() {
        runBlocking { for (n in listOf("One", "Two", "Three", "Four")) library.add(text("$n.txt")) }
        show()
        fun marked() = model.selected.value!!.map { library.tree[it]!!.name }.toSet()
        rule.runOnIdle { model.select(emptySet()) }
        // The Safe, One and Two stand in the first row.
        drag("Two", hold = false, "Safe" to middle)
        assertEquals("the Safe is before the first of them", setOf("One", "Two"), marked())
        rule.runOnIdle { model.select(emptySet()) }
        // Three and Four are left of what is below Two.
        drag("Two", hold = false, "One" to middle, "Two" to middle, "Two" to Offset(0.5f, 1.6f))
        assertEquals("past the last of them", setOf("Two", "Three", "Four"), marked())
        rule.runOnIdle { model.select(emptySet()) }
        drag("Four", hold = false, "Three" to middle, "Two" to Offset(0.5f, -0.4f))
        assertEquals("above the list", setOf("One", "Two", "Three", "Four"), marked())
    }

    @Test
    fun droppedOnAFolderItMovesThereAndUndoBringsItBack() {
        fill()
        show()
        val before = names()
        drawn()
        drag("Manual", hold = true, "Bills" to middle, shot = "files-drag-folder")
        rule.until { library.tree[id("Manual")]!!.folder == id("Bills") }
        assertNull(model.selected.value)
        rule.until { shown("“Manual” moved to “Bills”") }
        rule.shot("files-moved")
        rule.onNodeWithText("Undo").performClick()
        rule.until { names() == before }
        // Several that are marked go together.
        rule.runOnIdle { model.select(setOf(id("Garden"), id("Manual"))) }
        rule.waitForIdle()
        drawn()
        drag("Garden", hold = true, "Empty" to middle, shot = "files-drag-two")
        rule.until { library.tree.children(id("Empty")).map { it.name } == listOf("Manual", "Garden") }
        rule.until { model.selected.value == null }
    }

    @Test
    fun droppedOnTheSafeItGoesInWithThePin() {
        val pin = runBlocking { Pins.keep("3333") }
        runBlocking { Locks.of(app).change { LockState(safe = pin) } }
        fill()
        show()
        drag("Manual", hold = true, "Safe" to middle)
        rule.until { shown("Enter its PIN.") }
        assertNull(library.tree[id("Manual")]!!.folder)
        for (d in "3333") rule.onNodeWithText("$d").performScrollTo().performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        rule.until { library.tree[id("Manual")]!!.folder == Library.SAFE }
    }

    @Test
    fun aDocumentOnADocumentMakesAFolder() {
        fill()
        show()
        val before = names()
        drag("Garden", hold = true, "Manual" to middle)
        rule.until { model.message.value?.text?.startsWith("New folder") == true }
        val folder = library.tree.children(null)[4]
        assertTrue(folder.name, folder.isFolder && folder.name.endsWith("Folder 1"))
        assertEquals(listOf("Manual", "Garden"), library.tree.children(folder.id).map { it.name })
        rule.until { shown("Undo") }
        rule.onNodeWithText("Undo").performClick()
        rule.until { names() == before }
        assertNull(library.tree[folder.id])
    }

    @Test
    fun droppedBetweenOthersItStaysThere() {
        fill()
        show()
        drag("Garden", hold = true, "Rental agreement" to Offset(0.05f, 0.4f), shot = "files-drag-between")
        rule.until { names().take(5) == listOf("Bills", "Private", "Empty", "Garden", "Rental agreement") }
        assertEquals("after a restart too", names(), Library(library.dir).tree.children(null).map { it.name })
        // Without a finger.
        rule.runOnIdle { action("Garden", "Move one place back") }
        rule.until { names().take(4) == listOf("Bills", "Private", "Garden", "Empty") }
        rule.runOnIdle { model.sortBy(DocSort.NAME_UP) }
        rule.until { model.list.value!!.sort == DocSort.NAME_UP }
        val order = names()
        drag("Bills", hold = true, "Budget" to Offset(0.95f, 0.4f))
        rule.waitForIdle()
        assertEquals("sorted by name nothing can be arranged", order, names())
    }

    @Test
    fun rowsAreDraggedLikeTiles() {
        fill()
        rule.runOnIdle { model.setGrid(false) }
        show()
        drag("Manual", hold = true, "Bills" to middle, shot = "files-drag-row-folder")
        rule.until { library.tree[id("Manual")]!!.folder == id("Bills") }
        rule.until { shown("Undo") }
        rule.onNodeWithText("Undo").performClick()
        rule.until { library.tree[id("Manual")]!!.folder == null }
        drawn()
        drag("Garden", hold = true, "Rental agreement" to Offset(0.5f, 0.05f), shot = "files-drag-row-between")
        rule.until { names().take(5) == listOf("Bills", "Private", "Empty", "Garden", "Rental agreement") }
        drawn()
        drag("Garden", hold = true, "Rental agreement" to Offset(0.5f, 0.95f))
        rule.until { names().take(5) == listOf("Bills", "Private", "Empty", "Rental agreement", "Garden") }
        drawn()
        drag("Garden", hold = true, "Rental agreement" to middle)
        rule.until { model.message.value?.text?.startsWith("New folder") == true }
    }

    @Test
    fun theGapBetweenTwoTilesIsAPlaceToo() {
        fill()
        show()
        // Two dp left of a tile in the middle column.
        val row = names().drop(1).take(3)
        val left = row.maxBy { n -> rule.onNode(hasText(n)).fetchSemanticsNode().boundsInRoot.left.let { if (it > 500) 0f else it } }
        val gap = with(rule.density) { -2.dp.toPx() } / rule.onNode(hasText(left)).fetchSemanticsNode().boundsInRoot.width
        drag("Garden", hold = true, left to Offset(gap, 0.4f), shot = "files-drag-gap")
        rule.until { names().indexOf("Garden") == names().indexOf(left) - 1 }
    }

    @Test
    fun aFingerThatStopsTheListSelectsNothing() {
        fill()
        show()
        val root = rule.onNode(isRoot())
        rule.mainClock.autoAdvance = false
        root.performTouchInput { swipe(Offset(centerX, height * 0.8f), Offset(centerX, height * 0.6f), 40) }
        rule.mainClock.advanceTimeBy(32)
        root.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(900)
        root.performTouchInput { up() }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertNull(model.selected.value)
    }
}
