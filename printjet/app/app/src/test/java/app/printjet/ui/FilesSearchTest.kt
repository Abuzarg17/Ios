package app.printjet.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.printjet.files.DocFilter
import app.printjet.files.FilesModel
import app.printjet.files.SearchIn
import app.printjet.onMain
import app.printjet.shot
import app.printjet.text.DocText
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The search of My files: its results, the page of one document, earlier searches, and its own filters. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FilesSearchTest : FilesTab() {

    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    private fun type(text: String) = rule.onNode(hasSetTextAction()).performTextReplacement(text)

    @Test
    fun everyPlaceInOneDocumentIsMarkedAndItOpensThere() {
        fill()
        val doc = runBlocking { library.add(pdf("Rules", "The rent, and what the rent includes", "Nothing about money", "Late rent")) }
        onMain { DocText.of(app, library, doc) }
        show()
        tap("Search")
        type("the rent")
        rule.until { shown("By content (1)") }
        type("rent")
        rule.until { model.found.value?.let { it.text == "rent" && !it.searching } == true }
        rule.onNodeWithText("Rules").performClick()
        rule.until { shown("1 of 3") && shown("Page 1") }
        Thread.sleep(500)
        rule.shot("hit-first")
        tap("Previous place")
        rule.until { shown("3 of 3") && shown("Page 3") }
        Thread.sleep(500)
        dark = true
        rule.shot("hit-last-dark")
        dark = false
        tap("Next place")
        rule.until { shown("1 of 3") }
        scale = 2f
        rule.waitForIdle()
        rule.shot("hit-large")
        scale = 1f
        rule.waitForIdle()
        tap("Previous place")
        rule.until { shown("3 of 3") }
        rule.onNodeWithText("Open").performClick()
        assertEquals(doc.id, model.shown.value)
        assertEquals("the viewer begins there", 2, PageInView.take(library.uriOf(doc)))
        rule.runOnIdle { model.show(null) }
        rule.until { shown("3 of 3") }
        back()
        rule.waitForIdle()
        assertNull(model.hit.value)
        rule.onNode(hasSetTextAction()).assertTextContains("rent")
    }

    @Test
    fun theFiltersOfTheSearchAreItsOwn() {
        fill()
        show()
        tap("Show the filters")
        rule.until { shown("Starred") }
        chip("TXT")
        rule.until { shown("Locked folders are left out") }
        rule.onNodeWithText("Got it").performClick()
        tap("Search")
        type("e")
        rule.until { shown("By name (9)") }
        chip("PDF")
        rule.until { shown("By name (2)") }
        back()
        rule.until { model.list.value!!.items.map { it.name } == listOf("Notes for the meeting on Monday") }
        tap("Close the filters")
        rule.until { shown("Bills") }
        tap("Search")
        assertTrue("none chosen", model.searchFilters.value.isEmpty())
    }

    @Test
    fun aFilterInTheSearchTellsOnceWhatIsLeftOut() {
        fill()
        show()
        tap("Search")
        type("e")
        rule.until { shown("By name (9)") }
        chip("PDF")
        rule.until { shown("Locked folders are left out") }
        assertTrue(shown("Documents in locked folders aren't searched. Open such a folder with its PIN to search in it."))
        rule.shot("search-filter-tip")
        rule.onNodeWithText("Got it").performClick()
        rule.until { shown("By name (2)") }
        chip("TXT")
        rule.until { shown("By name (3)") }
        assertFalse("told once", shown("Locked folders are left out"))
    }

    @Test
    fun whatIsFoundInTheTextKeepsTheOrderOfTheListWithFiltersToo() {
        runBlocking { for (n in listOf("C", "A", "B")) library.add(text("Report $n.txt")).let { DocText.keep(library, it, listOf("A report")) } }
        show()
        rule.runOnIdle { model.search("report"); model.filterSearch(DocFilter.TXT) }
        rule.until { model.found.value?.let { f -> !f.searching && f.byName.map { it.name } == listOf("Report A", "Report B", "Report C") } == true }
        assertEquals("only names go from A to Z", listOf("Report C", "Report A", "Report B"), model.found.value!!.byContent.map { it.doc.name })
    }

    @Test
    fun aFewOfEachKindShowFirst() {
        fill()
        runBlocking { for (n in 1..5) library.add(text("Report $n.txt")).let { DocText.keep(library, it, listOf("A report on $n")) } }
        show()
        rule.runOnIdle { model.search("report") }
        rule.until { shown("By content (5)") }
        rule.waitForIdle()
        rule.shot("search-first")
        assertEquals("three of each", 3 to true, rule.onAllNodes(hasText("A report on", substring = true)).fetchSemanticsNodes().size to shown("By name (5)"))
        rule.onAllNodes(hasText("Show all"))[0].performClick()
        rule.waitForIdle()
        assertEquals(5, rule.onAllNodes(hasText("A report on", substring = true)).fetchSemanticsNodes().size)
        rule.onNodeWithText("Show fewer").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Name").performClick()
        rule.until { shown("Report 5") }
        assertFalse("nothing to share the place with", shown("Show all"))
    }

    @Test
    fun earlierSearchesComeBackAndCanBeForgotten() {
        fill()
        show()
        tap("Search")
        for (t in listOf("water", "manual", "Water ")) {
            type(t)
            rule.onNode(hasSetTextAction()).performImeAction()
        }
        assertEquals("each once, the last first", listOf("Water", "manual"), model.earlier.value)
        back()
        tap("Search")
        rule.until { shown("Earlier searches") }
        rule.waitForIdle()
        rule.shot("search-earlier")
        assertEquals("after a restart too", model.earlier.value, FilesModel(app).earlier.value)
        rule.onNodeWithText("manual").performClick()
        rule.until { shown("By name (1)") }
        rule.onNode(hasSetTextAction()).assertTextContains("manual")
        type("")
        rule.until { shown("Earlier searches") }
        tap("Forget Water")
        assertEquals(listOf("manual"), model.earlier.value)
        rule.onNodeWithText("Clear").performClick()
        rule.waitForIdle()
        assertFalse(shown("Earlier searches"))
        // The tab Name has the open folder to choose from.
        rule.onNodeWithText("Name").performClick()
        rule.until { shown("Bills") && shown("Private") }
        assertFalse("only the folder itself", shown("Water"))
        chip("PDF")
        rule.until { model.found.value!!.byName.map { it.name }.toSet() == setOf("Electricity", "Water", "Manual", "Passport copy") }
        // The first filter of all, and a folder with a PIN.
        rule.until { shown("Locked folders are left out") }
        rule.onNodeWithText("Got it").performClick()
        rule.waitForIdle()
        rule.shot("search-name-empty")
    }

    @Test
    fun otherWordsShowTheirFirstResults() {
        runBlocking { for (n in 10..40) library.add(text("Sheet $n.txt")).let { DocText.keep(library, it, listOf("Paper about $n")) } }
        show()
        fun search(text: String) {
            rule.runOnIdle { model.search(text); model.searchIn(SearchIn.NAME) }
            rule.until { model.found.value?.text == text }
            rule.waitForIdle()
        }
        fun down() = rule.onNode(hasScrollToIndexAction()).performScrollToIndex(25)
        search("sheet")
        down()
        assertFalse(shown("By name (31)"))
        search("heet")
        rule.onNodeWithText("By name (31)").assertIsDisplayed()
        down()
        back()
        rule.waitForIdle()
        rule.runOnIdle { model.search("") }
        rule.waitForIdle()
        search("sheet")
        rule.onNodeWithText("By name (31)").assertIsDisplayed()
    }

    @Test
    fun aRenamedDocumentIsntSaidToBeDamaged() {
        val docs = runBlocking { listOf("One", "Two", "Three").map { library.add(pdf(it, "Words of $it")) } }
        show()
        // As it was when "Read all" was tapped.
        runBlocking { library.update(docs[1].id) { it.copy(name = "Second") }; library.delete(listOf(docs[2].id)) }
        rule.runOnIdle { model.read(docs) }
        rule.until { model.reading.value == null }
        assertNull(model.message.value?.text)
        assertNotNull(DocText.known(library, library.tree[docs[1].id]!!))
        assertFalse("nothing of a deleted one comes back", library.side(docs[2]).exists())
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-xhdpi")
    fun theQuestionAboutUnreadTextFitsSideways() {
        // For the dialog too: it takes the size of letters from the phone.
        RuntimeEnvironment.setFontScale(2f)
        rule.activityRule.scenario.recreate()
        fill()
        scale = 2f
        show()
        rule.runOnIdle { model.search("a"); model.searchIn(SearchIn.CONTENT) }
        rule.until { shown("Read more documents?") }
        rule.shot("search-unread-low")
        rule.onNodeWithText("Choose documents").performScrollTo().performClick()
        rule.until { shown("Which documents?") }
        rule.shot("search-unread-low-choose")
    }

    /** The text of the model is still the old one when the next letter comes. */
    @Test
    fun aLetterThatIsTakenBackAtOnceIsHeard() {
        val heard = mutableListOf<String>()
        rule.setContent { PrintJetTheme(darkTheme = false) { SearchField("", "Words", { heard += it }, {}) {} } }
        rule.onNode(hasSetTextAction()).performTextInput("a")
        rule.onNode(hasSetTextAction()).performTextReplacement("")
        assertEquals(listOf("a", ""), heard)
    }
}
