package app.printjet.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.files.Reminder
import app.printjet.lock.Safe
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * What [what] gives, with the main thread going on meanwhile. After a tap runBlocking could wait
 * for ever: the app's own change holds the library's lock until the main thread takes it up again.
 */
internal fun <T> offMain(what: suspend () -> T): T {
    val job = CoroutineScope(Dispatchers.IO).async { what() }
    val end = System.currentTimeMillis() + 15_000
    while (!job.isCompleted) {
        check(System.currentTimeMillis() < end) { "The library didn't answer." }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(2)
    }
    return runBlocking { job.await() }
}

/** My files with made-up documents, the menu of [menuOf], and its dialogs. */
abstract class DocActionsScreen {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    protected val app = ApplicationProvider.getApplicationContext<Application>()
    protected val library = Library.of(app)
    protected val opened = mutableListOf<Pair<Tool, List<Uri>>>()
    protected val printed = mutableListOf<File>()
    protected val shown = mutableListOf<String>()
    protected val asked = mutableListOf<List<Doc>>()

    /** Whether the user types the right PIN. */
    protected var pinIsRight = true
    protected var safeId: String? = null
    protected lateinit var actions: DocActions
    protected lateinit var model: FilesModel
    protected var menuOf by mutableStateOf(emptyList<String>())

    protected fun add(name: String, folder: Doc? = null, set: (Doc) -> Doc = { it }) = offMain {
        val f = File(app.cacheDir, name).apply { writeText("made up") }
        library.add(f, folder = folder?.id, set = set)
    }

    protected fun pdf(name: String, pages: Int = 1, folder: Doc? = null, words: List<String> = emptyList()) = offMain {
        PdfTools.init(app)
        val f = File(app.cacheDir, "$name.pdf")
        PDDocument().use { d ->
            repeat(pages) { i ->
                val page = PDPage().also(d::addPage)
                words.getOrNull(i)?.let { w -> PDPageContentStream(d, page).use { it.beginText(); it.setFont(PDType1Font.HELVETICA, 12f); it.newLineAtOffset(50f, 700f); it.showText(w); it.endText() } }
            }
            d.save(f)
        }
        library.add(f, folder = folder?.id)
    }

    protected fun folder(name: String, inside: Doc? = null, set: (Doc) -> Doc = { it }) = offMain { library.addFolder(name, inside?.id, set) }
    protected val lock = ItemLock("made up", false)
    protected fun now(doc: Doc) = library.tree[doc.id]

    protected fun start(dark: Boolean = false, tester: StateRestorationTester? = null) {
        // It outlives a screen, and so a test.
        binned.value = emptyList()
        model = FilesModel(app)
        val unlock = Unlock { docs, then ->
            asked += docs
            if (pinIsRight) then()
        }
        val content: @Composable () -> Unit = {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box {
                        actions = rememberDocActions(
                            model, ToolHost({}, { printed += it }, open = { t, f -> opened += t to f }, show = { shown += it }), unlock,
                            Safe(safeId != null, { then -> safeId?.let(then) }, {})
                        )
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            actions.menu(menuOf.mapNotNull { library.tree[it] }).forEach { a ->
                                DropdownMenuItem(text = { Text(a.title) }, onClick = a.run, leadingIcon = { Icon(a.icon, contentDescription = null) })
                            }
                        }
                        BinNotes(model, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
        if (tester == null) rule.setContent(content) else tester.setContent(content)
        rule.waitForIdle()
    }

    protected fun titles(vararg docs: Doc) = actions.menu(docs.toList().map { now(it) ?: it }).map { it.title }
    protected fun choose(title: String, vararg docs: Doc) {
        rule.runOnIdle { actions.menu(docs.map { now(it)!! }).single { it.title == title }.run() }
        rule.waitForIdle()
    }

    protected fun tap(text: String) = rule.onNodeWithText(text).performClick()
    protected fun explained() = app.getSharedPreferences("printjet-doc-actions", 0).edit().putBoolean("explained", true).commit()
}

/** The menu of documents and folders: what is in it, what it does, and the PINs it asks for. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class DocActionsTest : DocActionsScreen() {

    @Test
    fun aDocumentsMenuHasWhatFitsItInOrder() {
        start()
        assertEquals(
            listOf(
                "Share", "Print", "Edit PDF", "Sign", "Read aloud", "Search in document", "Lock", "Convert", "Compress", "Pack", "Merge", "Split",
                "Star", "Set reminder", "Rename", "Copy", "Move", "Delete"
            ), titles(pdf("Report", 2))
        )
        val end = listOf("Star", "Set reminder", "Rename", "Copy", "Move", "Delete")
        assertFalse("one page can't be split", "Split" in titles(pdf("One", 1)))
        assertEquals(listOf("Share", "Print", "Read aloud", "Search in document", "Lock", "Convert", "Pack") + end, titles(add("Photo.jpg")))
        assertEquals(listOf("Share", "Lock", "Convert", "Pack") + end, titles(add("Table.xlsx")))
        assertEquals(listOf("Share", "Lock", "Unpack") + end, titles(add("Old.zip")))
        assertEquals(listOf("Share", "Lock", "Pack") + end, titles(add("Song.mp3")))
        assertEquals(listOf("Share", "Print", "Read aloud", "Search in document", "Lock", "Convert", "Pack") + end, titles(add("Letter.doc")))
        assertEquals("a Word file by its kind, but PrintJet can't read it", listOf("Share", "Lock", "Pack") + end, titles(add("Draft.odt")))
        val held = add("Note.txt") { it.copy(lock = lock, starred = true, reminder = Reminder(Long.MAX_VALUE)) }
        assertEquals(listOf("Unlock", "Remove star", "Edit reminder"), titles(held).filter { it in setOf("Lock", "Unlock", "Star", "Remove star", "Set reminder", "Edit reminder") })
        assertEquals(emptyList<String>(), actions.menu(emptyList()).map { it.title })
        rule.runOnIdle { menuOf = listOf(library.docs.value.first { it.name == "Report" }.id) }
        rule.shot("menu-document")
    }

    @Test
    fun aFoldersMenuAndThatOfSeveral() {
        start()
        val empty = folder("Empty")
        assertEquals(listOf("Lock", "Set reminder", "Rename", "Move", "Copy", "Delete"), titles(empty))
        val bills = folder("Bills")
        val deep = folder("2026", bills)
        val march = pdf("March", 3, deep)
        assertEquals(listOf("Share", "Lock", "Convert", "Pack", "Set reminder", "Rename", "Move", "Copy", "Delete"), titles(bills))

        val a = pdf("A", 1)
        val b = pdf("B", 5)
        val zip = add("Old.zip")
        val song = add("Song.mp3")
        assertEquals(listOf("Share", "Pack", "Merge", "Move", "Copy", "Delete"), titles(a, b))
        assertEquals(listOf("Share", "Unpack", "Move", "Copy", "Delete"), titles(zip, add("New.zip")))
        assertEquals("not all can be converted or merged", listOf("Share", "Pack", "Move", "Copy", "Delete"), titles(a, song))
        assertEquals("only one document can be split, not what is marked", listOf("Share", "Convert", "Pack", "Merge", "Move", "Copy", "Delete"), titles(b, empty))
        assertTrue("pictures become one file together", "Convert" in titles(add("One.jpg"), add("Two.png")))
        for (none in listOf("Table.csv", "Page.html", "Data.xml", "Letter.odt")) assertFalse(none, "Convert" in titles(add(none)))
        assertFalse("Convert" in titles(add("A.docx"), add("B.docx")))
        assertEquals(listOf("Move", "Copy", "Delete"), titles(empty, folder("Empty too")))

        // The documents in it; sharing and packing get the folder itself.
        add("Clip.mp4", deep)
        choose("Share", bills)
        choose("Convert", bills)
        choose("Pack", bills, a)
        choose("Merge", b, a)
        assertEquals(listOf(Tool.SHARE, Tool.CONVERT, Tool.ZIP, Tool.MERGE), opened.map { it.first })
        assertEquals("a folder is shared as one, so it keeps its name", listOf(library.uriOf(bills)), opened[0].second)
        assertEquals("what can be converted", listOf(library.uriOf(now(march)!!)), opened[1].second)
        assertEquals(listOf(library.uriOf(bills), library.uriOf(a)), opened[2].second)
        assertEquals("in the order they were marked", listOf("B.pdf", "A.pdf"), opened[3].second.map { File(it.path!!).name })
        choose("Print", a)
        assertEquals(listOf(library.fileOf(a)), printed)
    }

    @Test
    fun everythingThatUsesALockedDocumentAsksForItsPin() {
        explained()
        start()
        val bills = folder("Bills")
        val secret = pdf("Secret", 2, bills)
        offMain { library.update(secret.id) { it.copy(lock = lock) } }
        pinIsRight = false
        for (title in listOf("Share", "Print", "Edit PDF", "Sign", "Read aloud", "Search in document", "Convert", "Compress", "Pack", "Merge", "Split", "Set reminder", "Rename", "Delete")) {
            asked.clear()
            choose(title, secret)
            assertEquals(title, listOf(listOf(secret.id)), asked.map { l -> l.map { it.id } })
        }
        // A folder is handed over whole: Unlock looks for the locked ones inside.
        for (title in listOf("Share", "Convert", "Pack", "Delete")) {
            asked.clear()
            choose(title, bills)
            assertEquals(title, listOf(listOf(bills.id)), asked.map { l -> l.map { it.id } })
        }
        // The place first, then the PINs; the folder's own name isn't behind the PIN of what it holds.
        for (title in listOf("Move", "Copy")) {
            asked.clear()
            choose(title, secret)
            assertEquals(0, asked.size)
            if (title == "Move") rule.onNodeWithContentDescription("Back to My files").performClick()
            tap("$title here")
            rule.waitForIdle()
            assertEquals(title, listOf(listOf(secret.id)), asked.map { l -> l.map { it.id } })
        }
        asked.clear()
        choose("Rename", bills)
        rule.onNodeWithText("Rename folder").assertExists()
        assertEquals(0, asked.size)

        assertEquals("nothing was done", emptyList<Any>(), opened + printed)
        assertEquals(2, library.docs.value.size)
        assertNull(now(secret)!!.binned)
        assertEquals(bills.id, now(secret)!!.folder)
    }

    @Test
    fun withoutABinDeletingAsksAndIsForGood() {
        FilePrefs.setBin(app, false)
        val bills = folder("Bills")
        val march = pdf("March", 1, bills)
        pdf("April", 1, bills)
        start()
        rule.runOnIdle { model.openFolder(bills.id) }
        choose("Delete", bills)
        rule.onNodeWithText("Delete “Bills”?").assertExists()
        rule.onNodeWithText("The 2 files inside go too. This can't be undone.").assertExists()
        rule.shot("delete-for-good")
        tap("Cancel")
        rule.waitForIdle()
        assertEquals(3, library.docs.value.size)
        choose("Delete", bills)
        tap("Delete")
        rule.until { library.docs.value.isEmpty() }
        assertFalse(library.fileOf(march).exists())
        assertNull("back to where it was", model.folder.value)
    }

    @Test
    fun deletingAnAutomaticFolderWarns() {
        explained()
        val id = offMain { library.folderFor(AutoFolder.RECEIPTS) }
        start()
        choose("Delete", library.tree[id]!!)
        rule.onNodeWithText("New documents for “Receipts” will be kept at the top", substring = true).assertExists()
        rule.shot("delete-automatic")
        tap("Delete")
        rule.until { library.tree[id]!!.binned != null }
        assertNull(offMain { library.folderFor(AutoFolder.RECEIPTS) })
    }

    @Test
    fun deletingForGoodAsksForAllThatGoesAndRestoringForNothing() {
        val a = add("A.txt") { it.copy(lock = lock) }
        val b = add("B.txt") { it.copy(lock = lock) }
        val work = folder("Work")
        val will = add("Will.txt", work) { it.copy(lock = lock) }
        offMain { library.bin(listOf(will.id)); library.bin(listOf(a.id, b.id, work.id)) }
        start()
        pinIsRight = false
        choose("Delete", a, b, work)
        rule.waitForIdle()
        assertEquals(setOf(a.id, b.id, work.id, will.id), asked.single().map { it.id }.toSet())
        assertTrue("without the PIN nothing goes", listOf(a, b, work, will).all { now(it) != null })
        choose("Restore", a, b)
        rule.until { now(a)?.binned == null && now(b)?.binned == null }
        assertEquals("restoring asks for nothing", 1, asked.size)
        pinIsRight = true
        choose("Delete", work)
        rule.until { now(work) == null && now(will) == null }
    }

    @Test
    fun withTheBinOffAFolderAsksForWhatWasBinnedOutOfIt() {
        val work = folder("Work")
        val will = add("Will.txt", work) { it.copy(lock = lock) }
        offMain { library.bin(listOf(will.id)) }
        FilePrefs.setBin(app, false)
        try {
            start()
            pinIsRight = false
            choose("Delete", work)
            rule.until { asked.isNotEmpty() }
            assertTrue(will.id in asked.single().map { it.id })
            assertNotNull(now(will))
        } finally {
            FilePrefs.setBin(app, true)
        }
    }

    @Test
    fun theBinsMenuRestoresDeletesAndEmpties() {
        val bills = folder("Bills")
        val march = pdf("March", 1, bills)
        val note = pdf("Note")
        val gone = pdf("Gone")
        val kept = pdf("Kept")
        offMain { library.bin(listOf(bills.id, note.id, gone.id)) }
        start()
        assertEquals(listOf("Restore", "Delete", "Empty bin"), titles(note))
        assertEquals(listOf("Restore", "Delete", "Empty bin"), titles(march, note))
        choose("Restore", march, note)
        rule.until { now(march)!!.folder == null && now(note)!!.binned == null }
        assertFalse(library.tree.isBinned(now(march)!!))
        offMain { library.move(listOf(march.id), bills.id) }
        val year = folder("2026", bills)
        choose("Restore", year, bills)
        rule.until { now(bills)!!.binned == null }
        rule.waitForIdle()
        assertEquals("with its folder", bills.id, now(year)!!.folder)
        offMain { library.move(listOf(march.id), null); library.bin(listOf(bills.id)) }
        choose("Delete", gone)
        rule.until { now(gone) == null }
        choose("Empty bin", bills)
        rule.onNodeWithText("Empty the bin?").assertExists()
        rule.shot("empty-bin")
        tap("Cancel")
        rule.waitForIdle()
        assertNotNull(now(bills))
        choose("Empty bin", bills)
        tap("Empty")
        rule.until { now(bills) == null }
        assertEquals(setOf("March", "Note", "Kept"), library.docs.value.map { it.name }.toSet())
        assertNotNull(now(kept))
    }

    @Test
    fun aStarIsSetAndTakenAway() {
        val a = pdf("A")
        start()
        choose("Star", a)
        rule.until { now(a)!!.starred }
        choose("Remove star", a)
        rule.until { !now(a)!!.starred }
    }

    @Test
    fun whatComesBackOutOfAFolderOfTheSafeStaysInTheSafe() {
        val hidden = folder("Hidden").let { f -> offMain { library.move(listOf(f.id), Library.SAFE) }; now(f)!! }
        val will = pdf("Will", 1, hidden)
        val open = pdf("Report")
        offMain { library.bin(listOf(hidden.id, open.id)) }
        start()
        choose("Restore", will)
        rule.until { !library.tree.isBinned(now(will)!!) }
        assertEquals(Library.SAFE, now(will)!!.folder)

        asked.clear()
        choose("Empty bin", hidden)
        tap("Empty")
        rule.until { now(hidden) == null }
        assertNotNull("the other bin isn't emptied", now(open))
        assertEquals("its PINs are asked", listOf(listOf(hidden.id)), asked.map { l -> l.map { it.id } })
    }

    @Test
    fun noDialogComesBackWithoutItsPinAfterAndroidClosedTheApp() {
        val secret = pdf("Secret").let { d -> offMain { library.update(d.id) { it.copy(lock = lock) }!! } }
        FilePrefs.setBin(app, false)
        val tester = StateRestorationTester(rule)
        start(tester = tester)
        for ((entry, title) in listOf("Rename" to "Rename file", "Delete" to "Delete “Secret”?", "Move" to "Move “Secret”", "Search in document" to "Search in “Secret”")) {
            choose(entry, secret)
            rule.until { rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            tester.emulateSavedInstanceStateRestore()
            rule.waitForIdle()
            rule.onNodeWithText(title).assertDoesNotExist()
        }
        assertNotNull(now(secret))
    }
}
