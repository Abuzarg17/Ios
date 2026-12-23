package app.printjet.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import app.printjet.ai.Claude
import app.printjet.ai.FakeClaude
import app.printjet.ai.SmartNames
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.files.Library
import app.printjet.lock.Safe
import app.printjet.pdftools.PdfTools
import app.printjet.text.DocText
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/** What the menu's dialogs do: rename, new folder, move and copy, the bin, find. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FileDialogsTest : DocActionsScreen() {

    @Test
    fun renamingRefusesBadAndTakenNames() {
        val report = pdf("Report")
        pdf("Letter")
        start()
        choose("Rename", report)
        rule.onNodeWithText("Rename").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("Letter")
        rule.onNodeWithText("Rename").assertIsNotEnabled()
        rule.onNodeWithText("There is already a file with this name.").assertExists()
        rule.shot("rename-taken")
        rule.onNode(hasSetTextAction()).performTextReplacement("a/b")
        rule.onNodeWithText("Rename").assertIsNotEnabled()
        rule.onNodeWithText("A name can't have any of these: \\ / ? % * | \" < > :").assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement(" Report 2026 ")
        tap("Rename")
        rule.until { now(report)!!.name == "Report 2026" }
        assertEquals("Report 2026.pdf", library.fileOf(now(report)!!).name)
        assertEquals("used after the other one was added", report.id, library.tree.recent().first().id)
        rule.until { rule.onAllNodesWithText("Rename file").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun movingGoesThroughTheFoldersAndCanMakeOne() {
        val bills = folder("Bills")
        val year = folder("2026", bills)
        val report = pdf("Report")
        val letter = pdf("Letter")
        folder("Home") { it.copy(icon = "home") }
        folder("Private") { it.copy(lock = lock) }
        start()
        choose("Move", report, letter)
        rule.onNodeWithText("Move 2 items").assertExists()
        rule.onNodeWithText("Move here").assertIsNotEnabled()
        rule.shot("move")
        tap("Bills")
        tap("2026")
        rule.onNodeWithText("No folders here.").assertExists()
        rule.onNodeWithContentDescription("Back to Bills").performClick()
        rule.onNodeWithContentDescription("Back to My files").assertExists()
        rule.onNodeWithText("Search folders").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("202")
        rule.onNodeWithText("My files / Bills").assertExists()
        rule.onNodeWithText("Move here").assertIsNotEnabled()
        tap("2026")
        rule.onNodeWithContentDescription("New folder").performClick()
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Folder 1", substring = true)).assertExists()
        rule.shot("new-folder")
        rule.onNodeWithText("Taxes").performClick()
        rule.onNodeWithText("Create folder").performScrollTo().performClick()
        rule.until { library.docs.value.any { it.name == "Taxes" } }
        val taxes = library.docs.value.single { it.name == "Taxes" }
        assertEquals(listOf(year.id, "taxes"), listOf(taxes.folder, taxes.icon))
        rule.until { rule.onAllNodesWithText("Create folder").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("Move here").assertIsEnabled().performClick()
        rule.until { now(report)!!.folder == taxes.id && now(letter)!!.folder == taxes.id }
        assertEquals(listOf("Report", "Letter"), library.tree.children(taxes.id).map { it.name })
        rule.until { ShadowToast.getTextOfLatestToast() == "2 items moved to “Taxes”" }
    }

    @Test
    fun aFolderIsNotOfferedAsItsOwnPlaceButCanBeCopiedIntoItself() {
        val bills = folder("Bills")
        val year = folder("2026", bills)
        pdf("March", 1, year)
        val other = folder("Other")
        val tree = library.tree
        assertEquals(listOf(other), tree.targets(null, "", setOf(bills.id)))
        assertEquals(emptyList<Doc>(), tree.targets(null, "2026", setOf(bills.id)))
        assertEquals(listOf(year), tree.targets(null, "2026", emptySet()))
        start()
        choose("Copy", bills)
        rule.onNodeWithText("Copy “Bills”").assertExists()
        tap("Copy here")
        rule.until { library.docs.value.any { it.name == "Bills (1)" } }
        val copy = library.docs.value.single { it.name == "Bills (1)" }
        assertEquals(listOf("2026", "March"), library.tree.under(copy.id).map { it.name })
        assertEquals("the original stays", 2, library.tree.under(bills.id).size)
    }

    @Test
    fun theSafeIsTheFirstPlaceAndOpensWithItsPin() {
        safeId = Library.SAFE
        val report = pdf("Report")
        folder("Bills")
        start()
        choose("Move", report)
        rule.shot("move-safe")
        tap("Safe")
        rule.onNodeWithText("Move here").assertIsEnabled().performClick()
        rule.until { now(report)!!.folder == Library.SAFE }
        rule.until { ShadowToast.getTextOfLatestToast() == "1 item moved to “Safe”" }
    }

    @Test
    fun theFirstDeletionExplainsTheBinTheNextOnesOfferUndo() {
        val docs = listOf("A", "B", "C").map { pdf(it) }
        start()
        rule.runOnIdle { model.show(docs[1].id) }
        choose("Delete", docs[1])
        rule.until { now(docs[1])!!.binned != null }
        rule.onNodeWithText("Got it").assertExists()
        rule.shot("bin-explained")
        assertNull("the open document closes", model.shown.value)
        tap("Undo")
        // Back in its place, not at the end.
        rule.until { library.tree.bin.isEmpty() && library.tree.children(null).map { it.name } == listOf("A", "B", "C") }

        choose("Delete", docs[0], docs[1])
        rule.until { rule.onAllNodesWithText("2 items moved to the bin").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("bin-undo")
        rule.onNodeWithText("Got it").assertDoesNotExist()
        tap("Undo")
        rule.until { library.tree.bin.isEmpty() && library.tree.children(null).map { it.name } == listOf("A", "B", "C") }
    }

    @Test
    fun theBinCanBeTurnedOffWhereItIsExplained() {
        val a = pdf("A")
        val old = pdf("Old")
        offMain { library.bin(listOf(old.id)) }
        start()
        choose("Delete", a)
        rule.until { rule.onAllNodesWithText("Turn off the bin").fetchSemanticsNodes().isNotEmpty() }
        tap("Turn off the bin")
        rule.onNodeWithText("Turn off the bin?").assertExists()
        rule.shot("bin-off")
        assertEquals("not before the answer", 2, library.docs.value.size)
        tap("Turn off")
        rule.until { library.docs.value.isEmpty() && !FilePrefs.bin(app) }
        assertFalse(library.fileOf(a).exists())
    }

    @Test
    fun aNewFolderIsNamedLockedAndMayNotBeTaken() {
        folder("Contracts")
        model = FilesModel(app)
        val made = mutableListOf<Doc>()
        rule.setContent {
            PrintJetTheme(darkTheme = true) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { NewFolderSheet(model, null, onMade = { made += it }) {} } }
        }
        rule.onNodeWithText("Contracts").assertDoesNotExist()
        rule.shot("new-folder-dark")
        rule.onNode(hasSetTextAction()).performTextReplacement("Contracts")
        rule.onNodeWithText("Create folder").assertIsNotEnabled()
        rule.onNodeWithText("There is already a folder with this name.").assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement("Letters")
        rule.onNode(isToggleable()).performScrollTo().performClick()
        rule.onNodeWithText("Create folder").performScrollTo().performClick()
        rule.until { made.size == 1 }
        assertEquals("Letters", made[0].name)
        assertNull("a name of the user's own has no picture", made[0].icon)
        // The sheet gives way to the PIN.
        rule.until { rule.onAllNodesWithText("Create folder").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun wordsAreFoundInOneDocument() {
        val report = pdf("Report", 3, words = listOf("The first page of the report", "Nothing to see on this one", "The END of the Report, at last"))
        start()
        choose("Search in document", report)
        rule.until { rule.onAllNodesWithText("Type a word.").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextReplacement("the report")
        rule.until { rule.onAllNodesWithText("Found 2 times").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("find")
        rule.onNodeWithText("Page 3").assertExists()
        tap("Page 3")
        rule.until { shown == listOf(report.id) }
        assertEquals("the document opens there", 2, PageInView.take(library.uriOf(report)))

        val found = find(listOf(straight("a b\n a  B c")), straight("A b"))
        assertEquals(listOf("a b", "a B"), found.map { it.words })
        assertEquals("a b ", found[1].before)
        assertEquals(emptyList<Found>(), find(listOf("text"), straight("  ")))
    }

    @Test
    fun largeTextFitsASmallPhone() {
        RuntimeEnvironment.setFontScale(2f)
        val report = pdf("Report of the whole year with a long name")
        folder("Bills of this and last year")
        start(dark = true)
        choose("Move", report)
        rule.shot("move-large-dark")
        rule.onNodeWithText("Move here").assertIsDisplayed()
        rule.onNodeWithContentDescription("New folder").performClick()
        rule.shot("new-folder-large-dark")
        rule.onNodeWithText("Create folder").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun whatIsDeletedFromTheSafeOrALockedFolderIsNotNamed() {
        explained()
        val hidden = add("Secret.txt")
        val inside = pdf("Will", 1, folder("Family") { it.copy(lock = lock) })
        val open = pdf("Report")
        offMain { library.move(listOf(hidden.id), Library.SAFE) }
        start()
        for (doc in listOf(hidden, inside)) {
            choose("Delete", doc)
            rule.until { rule.onAllNodesWithText("1 item moved to the bin").fetchSemanticsNodes().isNotEmpty() }
            tap("Undo")
            rule.until { now(doc)!!.binned == null }
            rule.until { rule.onAllNodesWithText("1 item moved to the bin").fetchSemanticsNodes().isEmpty() }
        }
        assertEquals("back in the Safe", Library.SAFE, now(hidden)!!.folder)
        choose("Delete", open)
        rule.until { rule.onAllNodesWithText("“Report” moved to the bin").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onAnUnfoldedFoldTurned() = onAFold("fold-wide", 932)

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun onAnUnfoldedFold() = onAFold("fold", 704)

    /** The sheets stay in the middle, at most 640 dp wide, with their buttons on the screen. */
    private fun onAFold(name: String, width: Int) {
        explained()
        val report = pdf("Report")
        folder("Bills")
        folder("Taxes")
        start()
        choose("Move", report)
        rule.shot("$name-move")
        val row = rule.onNodeWithText("Search folders").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$row", row.right - row.left <= 640.dp && row.left > 0.dp && row.right < width.dp)
        rule.onNodeWithText("Move here").assertIsDisplayed()
        rule.onNodeWithContentDescription("New folder").performClick()
        rule.waitForIdle()
        rule.shot("$name-new-folder")
        rule.onNodeWithText("Create folder").performScrollTo().assertIsDisplayed().performClick()
        rule.until { library.docs.value.count { it.isFolder } == 3 }
        rule.onNodeWithText("Cancel").performClick()
        choose("Delete", report)
        rule.until { rule.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("$name-undo")
    }

    @Test
    fun goingIntoAFolderNeedsOnlyItsOwnPin() {
        val calls = mutableListOf<String>()
        val unlock = Unlock(open = { _, then -> calls += "its own"; then() }, ask = { _, _ -> calls += "with all in it" })
        unlock.enter(folder("Private") { it.copy(lock = lock) }) { calls += "in" }
        unlock.enter(folder("Bills")) { calls += "in" }
        assertEquals(listOf("its own", "in", "in"), calls)
    }

    @Test
    fun aBrokenFileIsRefusedInPlainWords() {
        val broken = add("Broken.pdf")
        start()
        choose("Search in document", broken)
        rule.until { rule.onAllNodesWithText(DocText.NOT_READ).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aLongTextGivesOnlyTheFirstPlaces() {
        val pages = List(50) { "e ".repeat(5000).trim() }
        assertEquals(MOST_PLACES, find(pages, "e").size)
        var asked = 0
        find(pages, "x") { asked++ }
        assertEquals("it can be stopped at every page", 50, asked)
    }

    @Test
    fun movingStartsWhereTheDocumentIsAndCopyingInTheOpenFolder() {
        val bills = folder("Bills")
        val year = folder("2026", bills)
        val march = pdf("March", 1, year)
        start()
        choose("Move", march)
        rule.onNodeWithContentDescription("Back to Bills").assertExists()
        rule.onNodeWithText("Move here").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Back to Bills").performClick()
        tap("Move here")
        rule.until { now(march)!!.folder == bills.id }
        choose("Copy", march)
        rule.onNodeWithContentDescription("Back to My files").assertDoesNotExist()
        tap("Cancel")
        rule.runOnIdle { model.openFolder(bills.id) }
        choose("Copy", march)
        rule.onNodeWithContentDescription("Back to My files").assertExists()
    }

    @Test
    fun insideTheSafeItsFoldersAreFoundToo() {
        offMain { library.addFolder("Papers", Library.SAFE) }
        folder("Paper bin")
        val tree = library.tree
        assertEquals(listOf("Paper bin"), tree.targets(null, "paper", emptySet()).map { it.name })
        assertEquals(listOf("Paper bin", "Papers"), tree.targets(Library.SAFE, "paper", emptySet()).map { it.name })
    }

    @Test
    fun pagesGoToTheEndOfAnotherPdf() {
        explained()
        val report = pdf("Report", 2, words = listOf("one", "two"))
        val more = pdf("More", 1, words = listOf("three"))
        val secret = pdf("Secret", 1, words = listOf("four")).let { d -> offMain { library.update(d.id) { it.copy(lock = lock) }!! } }
        add("Note.txt")
        start()
        choose("Copy", more)
        rule.onNodeWithText("Note").assertDoesNotExist()
        rule.shot("copy-to-pdf")
        tap("Report")
        rule.onNodeWithText("Add the pages to the end of “Report”?").assertExists()
        rule.shot("add-pages")
        tap("Add")
        rule.until { now(report)!!.pages == 3 }
        rule.until { ShadowToast.getTextOfLatestToast() == "Pages added to “Report”" }
        assertNotNull(now(more))
        assertNull(now(more)!!.binned)

        asked.clear()
        choose("Move", secret)
        tap("Report")
        rule.onNodeWithText("“Secret” is then deleted. It gets the PIN of “Secret”.").assertExists()
        assertEquals("the place first", 0, asked.size)
        tap("Add")
        rule.until { now(secret)!!.binned != null }
        assertEquals(listOf(listOf(secret.id)), asked.map { l -> l.map { it.id } })
        assertEquals(4, now(report)!!.pages)
        assertEquals("what was private stays so", lock, now(report)!!.lock)
        val text = PDDocument.load(library.fileOf(now(report)!!)).use { PDFTextStripper().getText(it) }
        assertEquals(listOf("one", "two", "three", "four"), text.trim().split(Regex("\\s+")))

        // Only PDFs have pages to add.
        choose("Move", library.docs.value.single { it.name == "Note" })
        rule.onNodeWithText("Or add the pages to a PDF").assertDoesNotExist()
    }

    @Test
    fun aPdfWithAPasswordIsRefusedAndNothingGoes() {
        val report = pdf("Report")
        val open = File(app.cacheDir, "open.pdf").also { f -> library.fileOf(report).copyTo(f, overwrite = true) }
        val shut = File(app.cacheDir, "Shut.pdf").also { PdfTools.protect(open, it, "made up") }
        val locked = offMain { library.add(shut) }
        start()
        choose("Move", locked)
        tap("Report")
        tap("Add")
        rule.until { ShadowToast.getTextOfLatestToast() == "“Shut” has a password. Remove it first." }
        assertNull(now(locked)!!.binned)
        assertEquals(1, now(report)!!.pages)
        assertFalse(File(app.cacheDir, "add-pages").exists())
    }

    @Test
    fun aFileThatDoesntFitInMemoryIsToldAndPrintJetGoesOn() {
        start()
        rule.runOnIdle { model.work { throw OutOfMemoryError() } }
        rule.until { ShadowToast.getTextOfLatestToast() == "This file is too big for this phone." }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun theExplanationsButtonsFitLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        val a = pdf("A")
        start()
        choose("Delete", a)
        rule.until { rule.onAllNodesWithText("Undo").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("bin-explained-large")
        val undo = rule.onNodeWithText("Undo").getUnclippedBoundsInRoot()
        assertEquals("all of it can be seen", undo.bottom - undo.top, rule.onNodeWithText("Undo").getBoundsInRoot().run { bottom - top })
        val off = rule.onNodeWithText("Turn off the bin").getUnclippedBoundsInRoot()
        assertTrue("one below the other, $off $undo", undo.top >= off.bottom)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun onALowScreenThereIsRoomForTheList() {
        val report = pdf("Report")
        for (n in 1..6) folder("Folder $n")
        start()
        choose("Move", report)
        rule.shot("move-low")
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Folder 6"))
        rule.onNodeWithText("Folder 5").assertIsDisplayed()
        rule.onNodeWithText("Folder 6").assertIsDisplayed()
        tap("Cancel")
        choose("Rename", report)
        rule.shot("rename-low")
        rule.onNodeWithText("Rename").performScrollTo().assertIsDisplayed()
    }
}

/** The switch for names by AI, only where there is an AI. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class RenameByAiTest : DocActionsScreen() {
    @get:Rule
    val ai = FakeClaude.Rule()

    @Test
    fun theNamesOfNewScansCanBeLeftToTheAi() {
        val report = pdf("Report")
        start()
        choose("Rename", report)
        rule.shot("rename-ai")
        assertFalse(SmartNames.isOn(app))
        rule.onNode(isToggleable()).performClick()
        rule.waitForIdle()
        assertTrue(SmartNames.isOn(app))
        rule.onNode(isToggleable()).performClick()
        rule.waitForIdle()
        assertFalse(SmartNames.isOn(app))
        rule.onNodeWithText("Anthropic", substring = true).assertExists()
        tap("Cancel")
        rule.runOnIdle { Claude.available = false }
        choose("Rename", report)
        rule.onNode(isToggleable()).assertDoesNotExist()
    }
}
