package app.printjet.ui

import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.PrintJetApp
import app.printjet.PrintJetRoot
import app.printjet.PrintJobs
import app.printjet.Readiness
import app.printjet.ai.Claude
import app.printjet.ai.FakeClaude
import app.printjet.eco.Eco
import app.printjet.eco.Level
import app.printjet.files.FilesModel
import app.printjet.lock.Locks
import app.printjet.lock.Pins
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Home, the page with all tools, and the tips. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class HomeScreenTest {

    @get:Rule(order = 0)
    val ai = FakeClaude.Rule()

    @get:Rule(order = 1)
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun app(dark: Boolean = false) {
        val model = AppModel(app).also { it.setDemo(true) }
        rule.setContent {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { PrintJetApp(model, checkUpdates = false) }
            }
        }
        rule.waitForIdle()
    }

    private fun scrollTo(text: String) = rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performClick()
    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }.also { rule.waitForIdle() }
    private fun allTools() = rule.onNodeWithContentDescription("All tools").performClick()

    /** The running job is one for the whole process: what another test left would lie over the app. */
    @Before
    fun noJobFromAnotherTest() = PrintJobs.reset()

    @Test
    fun theGroupsHoldWhatTheyShouldInTheirOrder() {
        fun titles(s: Section) = s.actions(app).map { it.title }
        // TOO-16: the sixteen first, then PrintJet's own.
        assertEquals(
            listOf(
                "Add page", "Get text", "Compress", "Mark up", "Hide", "Sign", "Add text", "Merge", "Add image", "Split", "Watermark", "Set PIN",
                "Add shapes", "Blur", "Add footer", "Add numbering"
            ),
            titles(Section.EDIT).take(16)
        )
        assertEquals(listOf("To TXT", "To XLS", "To DOC", "To PDF", "To PPT", "To JPG"), titles(Section.CONVERT).take(6))
        assertEquals(listOf("Ask AI", "Summarise", "Finish writing", "Make shorter", "Simplify"), titles(Section.AI).take(5))
        for (t in listOf("Scan document", "ID card", "Measure", "Count", "Passport", "Math", "QR code")) assertTrue(t, t in titles(Section.SCAN))
        val all = Section.entries.flatMap { it.actions(app) }
        assertEquals(Tool.entries.toSet(), all.filterIsInstance<Action.Whole>().map { it.tool }.toSet())
        assertEquals("every part of a tool has a tile", Shortcut.entries.toSet(), all.filterIsInstance<Action.Part>().map { it.shortcut }.toSet())
        assertTrue("each says what it is for", all.all { it.hint.isNotBlank() })
    }

    @Test
    fun whatThePhoneOrTheBuildCannotDoIsNotShown() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        assertFalse(Action.Whole(Tool.DOC_SCAN) in Section.SCAN.actions(app))
        assertTrue("a photo from the gallery does", Action.Whole(Tool.ID_CARD) in Section.SCAN.actions(app))
        Claude.available = false
        assertEquals(listOf(Section.SCAN, Section.EDIT, Section.CONVERT), Section.here(app))
        assertFalse(Section.SCAN.actions(app).any { it.title in listOf("Count", "Math", "Receipts") })
    }

    @Test
    fun homeShowsEachGroupAndSeeAllOpensIt() {
        app()
        rule.shot("home-1")
        for (s in Section.entries) {
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("See all, ${s.tab}"))
            // Not a tap: where the list stops, the round + may lie over it.
            rule.onNodeWithContentDescription("See all, ${s.tab}").performSemanticsAction(SemanticsActions.OnClick)
            rule.onNodeWithText("All tools").assertExists()
            rule.onNode(hasText(s.tab) and isSelectable()).assertIsSelected()
            back()
        }
        rule.shot("home-3")
        scrollTo("Convert")
        rule.shot("home-2")
        // The tab that was open last is the one that opens next time.
        allTools()
        rule.onNode(hasText("AI") and isSelectable()).assertIsSelected()
        rule.onNode(hasText("Convert") and isSelectable()).performClick()
        assertEquals(Section.CONVERT, LastSection.get(app))
        rule.onNodeWithText("Only the words").assertExists()
        rule.onNodeWithText("The main points of a text").assertDoesNotExist()
        rule.shot("tools-convert")
    }

    @Test
    fun aToolOpenedFromAllToolsGoesBackThere() {
        app()
        allTools()
        rule.shot("tools-scan")
        tap("Printer scan")
        rule.waitForIdle()
        back()
        rule.onNodeWithText("All tools").assertExists()
        back()
        rule.onNodeWithText("Print").assertExists()
        // The Home tab leaves the page too.
        allTools()
        tap("Home")
        rule.onNodeWithText("All tools").assertDoesNotExist()
    }

    @Test
    fun theSearchBeginsOnHomeAndBackEndsIt() {
        app()
        val files = ViewModelProvider(rule.activity)[FilesModel::class.java]
        scrollTo("Search your documents")
        tap("Search your documents")
        assertEquals("", files.search.value)
        rule.onNode(hasText("Files") and hasClickAction()).assertIsSelected()
        rule.runOnIdle { files.search(null) }
        rule.waitForIdle()
        rule.onNode(hasText("Home") and hasClickAction()).assertIsSelected()
        // A search that was left for another tab doesn't bring Home back.
        tap("Search your documents")
        tap("Files")
        rule.runOnIdle { files.search(null) }
        rule.waitForIdle()
        rule.onNode(hasText("Files") and hasClickAction()).assertIsSelected()
    }

    @Test
    fun setPinLeadsToMyFiles() {
        app()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("See all, Edit"))
        rule.onNodeWithContentDescription("See all, Edit").performClick()
        rule.shot("tools-edit")
        rule.onNodeWithText("Set PIN").performScrollTo().performClick()
        rule.onNode(hasText("Files") and hasClickAction()).assertIsSelected()
    }

    @Test
    fun tipsAreClosedOneByOneOrHiddenTogetherAndComeBack() {
        val started = mutableListOf<Action>()
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { AllToolsScreen(Section.EDIT, {}, { started += it }, {}) }
            }
        }
        val edit = Tip.entries.filter { it.section == Section.EDIT }
        assertEquals(9, Tip.entries.size)
        assertEquals(6, edit.size)
        rule.onNodeWithText(edit[0].title).assertExists()
        rule.onNodeWithText("Next tip").performClick()
        rule.onNodeWithText(edit[1].title).assertExists()
        rule.shot("tip-mark-up")
        rule.onAllNodes(hasText(edit[1].action.title) and hasClickAction())[0].performClick()
        assertEquals(edit[1].action, started.single())
        rule.onNodeWithContentDescription("Close tip").performClick()
        rule.onNodeWithText(edit[1].title).assertDoesNotExist()
        rule.onNodeWithText(edit[2].title).assertExists()
        assertEquals("remembered", edit - edit[1], Tips(app).of(Section.EDIT).filter { it.section == Section.EDIT })
        rule.onNodeWithText("Hide tips").performClick()
        rule.onNodeWithContentDescription("Close tip").assertDoesNotExist()
        assertFalse(Tips(app).anyOpen)
        rule.onNodeWithText("Show tips").performClick()
        assertEquals("all, those of the tab first", edit + (Tip.entries - edit.toSet()), Tips(app).of(Section.EDIT))
    }

    private fun tools(section: Section) = rule.setContent {
        PrintJetTheme(darkTheme = false) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { AllToolsScreen(section, {}, {}, {}) }
        }
    }

    @Test
    fun tipsShownAgainAreInView() {
        tools(Section.EDIT)
        rule.onNodeWithText("Hide tips").performClick()
        rule.onNodeWithText("Show tips").performClick()
        rule.onNodeWithText(Tip.ADD_TEXT.title).assertIsDisplayed()
        // Also from further down.
        rule.onNodeWithText("Hide tips").performClick()
        rule.onNodeWithText("Read aloud").performScrollTo()
        rule.onNodeWithText("Show tips").performClick()
        rule.onNodeWithText(Tip.ADD_TEXT.title).assertIsDisplayed()
    }

    @Test
    fun everyTabHasTipsAndOnlyThoseOfThisBuildCount() {
        Claude.available = false
        tools(Section.CONVERT)
        val here = Tip.entries - setOf(Tip.COUNT, Tip.MATH)
        assertEquals(here, Tips(app).of(Section.CONVERT))
        repeat(here.size) { rule.onNodeWithContentDescription("Close tip").performClick() }
        rule.onNodeWithText("Show tips").performClick()
        rule.onNodeWithText(Tip.ID_CARD.title).assertIsDisplayed()
    }

    @Test
    fun aTileSaysWhatItIsForAndNotAsWhatATapDoes() {
        rule.setContent { PrintJetTheme(darkTheme = false) { ToolGrid(listOf(Action.Whole(Tool.QR)), {}) } }
        val tile = rule.onNodeWithContentDescription("QR code, Read codes and barcodes").assertHasClickAction().fetchSemanticsNode()
        assertNull(tile.config[SemanticsActions.OnClick].label)
    }

    @Test
    fun theSearchOpensOverADocumentThatWasLeftOpen() {
        app()
        val files = ViewModelProvider(rule.activity)[FilesModel::class.java]
        rule.runOnIdle { files.show("letter") }
        scrollTo("Search your documents")
        tap("Search your documents")
        assertNull(files.shown.value)
        assertEquals("", files.search.value)
    }

    @Test
    fun paperSavedOpensFromSettingsAndBackReturnsThere() {
        app()
        tap("Settings")
        scrollTo("Paper saved")
        rule.shot("settings-eco")
        tap("Paper saved")
        rule.onNodeWithText("Levels").assertExists()
        tap("Keep the paper?")
        rule.onNodeWithText("Choose a document").assertExists()
        back()
        rule.onNodeWithText("Levels").assertExists()
        back()
        rule.onNodeWithText("Paper tips").assertExists()
        // The tab leaves the page too, as on Home.
        tap("Paper saved")
        tap("Keep the paper?")
        tap("Settings")
        rule.onNodeWithText("Choose a document").assertDoesNotExist()
        rule.onNodeWithText("Levels").assertDoesNotExist()
        rule.onNodeWithText("Paper tips").assertExists()
        rule.onNode(hasText("Settings") and hasClickAction()).assertIsSelected()
    }

    private fun printerCards(shot: String) {
        val model = AppModel(app).also { it.setDemo(true) }
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val printer by model.selected.collectAsState()
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                        for (r in listOf(Readiness.NONE, Readiness.SEARCHING, Readiness.OFFLINE)) PrinterCard(null, r, null, null, {})
                        printer?.let { PrinterCard(it, Readiness.ATTENTION, "Yellow ink low · 8% left", null, {}) }
                    }
                }
            }
        }
        rule.onNodeWithText("No printer selected").assertExists()
        rule.onNodeWithText("Not selected").assertDoesNotExist()
        rule.onNodeWithText("Needs attention").assertExists()
        rule.shot(shot)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun thePrinterCardOnASmallPhone() = printerCards("printer-360")

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun thePrinterCardOnASmallPhoneWithSlightlyLargerText() {
        RuntimeEnvironment.setFontScale(1.3f)
        printerCards("printer-360-130")
        val name = rule.onNodeWithText("HP LaserJet Pro M404n").fetchSemanticsNode().boundsInRoot
        val status = rule.onNodeWithText("Needs attention").fetchSemanticsNode().boundsInRoot
        assertTrue("the status is below the name", status.top >= name.bottom)
    }

    @Test
    @Config(qualifiers = "w360dp-h1400dp-xhdpi")
    fun thePrinterCardOnASmallPhoneWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        printerCards("printer-360-200")
    }

    private fun wide(shot: String) {
        app()
        rule.shot("home-$shot")
        allTools()
        rule.shot("tools-$shot")
        val row = rule.onNodeWithText("Printer scan").fetchSemanticsNode()
        with(rule.density) { assertTrue("at most 640 dp wide", row.boundsInRoot.width.toDp() <= 640.dp) }
        back()
        rule.onNodeWithContentDescription("Paper saved").performClick()
        rule.shot("eco-$shot")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onAnUnfoldedFold() = wide("932")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun onAnUnfoldedFoldUpright() = wide("704")

    @Test
    fun aHintIsShownUntilItIsClosed() {
        val shown = mutableStateOf(true)
        rule.setContent { PrintJetTheme(darkTheme = false) { if (shown.value) Hint("test", "Look here") } }
        rule.onNodeWithText("Look here").assertExists()
        rule.onNodeWithContentDescription("Close hint").performClick()
        rule.onNodeWithText("Look here").assertDoesNotExist()
        shown.value = false
        rule.waitForIdle()
        shown.value = true
        rule.waitForIdle()
        rule.onNodeWithText("Look here").assertDoesNotExist()
    }

    @Test
    fun aLevelIsToldOnHomeAndNotOverATool() {
        app()
        allTools()
        tap("Printer scan")
        rule.waitForIdle()
        rule.runOnIdle { Eco.count(app, 26) }
        rule.waitForIdle()
        rule.onNodeWithText("Got it").assertDoesNotExist()
        back()
        rule.onNodeWithText("First leaves reached").assertExists()
        rule.shot("eco-level")
        rule.onNodeWithText("Got it").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Got it").assertDoesNotExist()
        assertEquals(Level.FIRST_LEAVES, Eco.state(app).told)
        assertNull(Eco.state(app).news)
    }

    @Test
    fun theFirstPageIsOnlyAcknowledged() {
        app()
        rule.runOnIdle { Eco.count(app, 1) }
        rule.onNodeWithText("Seed reached").assertExists()
        rule.onNodeWithText("Share achievement").assertDoesNotExist()
        rule.onNodeWithText("Got it").performClick()
        rule.onNodeWithContentDescription("1 page saved").assertExists()
        rule.runOnIdle { Eco.count(app, 24) }
        rule.onNodeWithText("Share achievement").assertExists()
    }

    @Test
    fun aLevelIsNotToldOverTheLockScreen() {
        fun shows(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        val model = AppModel(app).also { it.setDemo(true) }
        rule.setContent { PrintJetRoot(model, checkUpdates = false) }
        val locks = Locks.of(app)
        runBlocking { val pin = Pins.keep("1357"); locks.change { it.copy(app = pin) } }
        rule.runOnIdle { locks.onStop(0); Eco.count(app, 26) }
        rule.until { shows("Enter your PIN") }
        assertFalse(shows("First leaves reached"))
        rule.runOnIdle { locks.unlockApp() }
        rule.until { shows("First leaves reached") }
    }

    @Test
    fun theLeafShowsHowManyPages() {
        app()
        rule.onNodeWithContentDescription("Paper saved").assertHasClickAction()
        rule.runOnIdle { Eco.told(app, Level.TREE); Eco.count(app, 1234) }
        rule.onNodeWithContentDescription("1,234 pages saved").assertHasClickAction()
        rule.shot("home-leaf")
        rule.onNodeWithContentDescription("1,234 pages saved").performClick()
        rule.onNodeWithText("Levels").assertExists()
    }

    @Test
    @Config(qualifiers = "w411dp-h1400dp-xhdpi")
    fun theHintCanAlwaysBeClosedAndLeavesNoGap() {
        app()
        val add = rule.onNodeWithContentDescription("Add to My files").fetchSemanticsNode().boundsInRoot
        val close = rule.onNodeWithContentDescription("Close hint", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("wherever it is scrolled to, the + is beside it", close.right < add.left)
        rule.onNodeWithContentDescription("Close hint", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.shot("home-no-hint")
        val search = rule.onNodeWithText("Search your documents").fetchSemanticsNode().boundsInRoot
        val next = rule.onNodeWithContentDescription("See all, Scan").fetchSemanticsNode().boundsInRoot
        with(rule.density) { assertTrue("${(next.top - search.bottom).toDp()}", (next.top - search.bottom).toDp() < 28.dp) }
    }

    @Test
    fun homeInTheDark() {
        app(dark = true)
        rule.shot("home-dark-1")
        scrollTo("Edit documents")
        rule.shot("home-dark-2")
        allTools()
        rule.shot("tools-dark")
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun homeWithLargeTextOnASmallPhone() {
        RuntimeEnvironment.setFontScale(2f)
        Eco.count(app, 1234)
        Eco.told(app, Level.TREE)
        app()
        rule.shot("home-200-1")
        scrollTo("Photos")
        rule.shot("home-200-2")
        scrollTo("Search your documents")
        rule.shot("home-200-3")
        scrollTo("Edit documents")
        rule.shot("home-200-4")
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("See all, Edit"))
        rule.onNodeWithContentDescription("See all, Edit").performClick()
        rule.shot("tools-200")
    }
}
