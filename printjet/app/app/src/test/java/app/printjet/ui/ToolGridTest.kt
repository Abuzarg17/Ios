package app.printjet.ui

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.DocState
import app.printjet.docscan.DocScanModel
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.imports.keepPrinted
import app.printjet.pages.PagesModel
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tools on Home, and what every tool does with the file it starts with and the one it makes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ToolGridTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun pdf(name: String, pages: Int): File {
        PdfTools.init(app)
        return File(app.filesDir, "$name.pdf").also { f -> PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) } }
    }

    @Test
    fun everyToolOfThisBuildHasATile() {
        val actions = Section.here(app).flatMap { it.actions(app) }
        val started = mutableListOf<Action>()
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        for (s in Section.here(app)) ToolGrid(s.actions(app)) { started += it }
                    }
                }
            }
        }
        rule.shot("tool-grid")
        for (a in actions) rule.onNodeWithText(a.title).performScrollTo().performClick()
        assertEquals(actions, started)
        assertEquals("every tool stands in one group", Tool.all.toSet(), actions.filterIsInstance<Action.Whole>().map { it.tool }.toSet())
        assertEquals("and only once, with a name of its own", actions.size, actions.map { it.title }.toSet().size)
        assertEquals("names are unique", Tool.entries.size, Tool.entries.map { it.title }.toSet().size)
        assertFalse("tools with AI are only in private builds", Tool.all.any { it.ai })
        assertFalse(Section.AI in Section.here(app))
    }

    @Test
    fun aToolStartsWithTheFileItIsGivenAndForgetsItWhenLeft() {
        lateinit var tools: Tools
        rule.setContent { tools = rememberTools() }
        val model = ViewModelProvider(rule.activity)[PdfToolsModel::class.java]
        rule.runOnIdle { tools.open(Tool.SIGN, listOf(Uri.fromFile(pdf("Contract", 2)))) }
        rule.until { model.busy.value == null }
        assertEquals("Contract", model.files.value.single().name)
        // From one tool to the next with a new file: the same view model, left and opened at once.
        rule.runOnIdle { tools.open(Tool.WATERMARK, listOf(Uri.fromFile(pdf("Letter", 1)))) }
        rule.until { model.busy.value == null }
        assertEquals("Letter", model.files.value.single().name)
        rule.runOnIdle { tools.close() }
        rule.until { model.files.value.isEmpty() }
        assertNull(tools.current)
    }

    @Test
    fun aToolOpenedFromAToolGoesBackToIt() {
        lateinit var tools: Tools
        lateinit var host: ToolHost
        rule.setContent {
            tools = rememberTools()
            host = remember(tools) { ToolHost(tools::close, {}, open = { t, f -> tools.open(t, f) }, start = { s, f -> tools.open(s.tool, f, s) }) }
        }
        val model = ViewModelProvider(rule.activity)[PdfToolsModel::class.java]
        rule.runOnIdle { host.open(Tool.SIGN, listOf(Uri.fromFile(pdf("Contract", 2)))) }
        rule.until { model.busy.value == null }
        rule.runOnIdle { host.open(Tool.SHARE, listOf(Uri.fromFile(pdf("Contract", 2)))) }
        assertEquals(Tool.SHARE, tools.current)
        rule.runOnIdle { host.back() }
        assertEquals(Tool.SIGN, tools.current)
        assertEquals("the tool under it kept its file", "Contract", model.files.value.single().name)
        // Merge works with the same view model as Sign: Sign is left, so Back doesn't show it with Merge's files.
        rule.runOnIdle { host.start(Shortcut.HIDE, emptyList()); host.open(Tool.MERGE, listOf(Uri.fromFile(pdf("Letter", 1)))) }
        rule.until { model.busy.value == null }
        rule.runOnIdle { host.back() }
        assertEquals(Tool.EDIT, tools.current)
        rule.runOnIdle { host.back() }
        assertNull(tools.current)
        rule.runOnIdle { host.open(Tool.ZIP, emptyList()); host.open(Tool.SHARE, emptyList()); tools.closeAll() }
        assertNull(tools.current)
    }

    @Test
    fun whatIsntSavedStaysUnderWhatAWidgetAsksFor() {
        lateinit var tools: Tools
        rule.setContent { tools = rememberTools() }
        val model = ViewModelProvider(rule.activity)[PagesModel::class.java]
        rule.runOnIdle { tools.open(Tool.QR); tools.open(Tool.PAGES, listOf(Uri.fromFile(pdf("Letter", 2)))) }
        rule.until { model.busy.value == null && model.edit.value != null }
        rule.runOnIdle { model.delete(setOf(model.edit.value!!.pages.first().id)); tools.makeRoom() }
        assertEquals("one of its pages was taken out", Tool.PAGES, tools.current)
        assertEquals(1, model.edit.value?.pages?.size)
        // What was asked for opens over it, and Back comes to it.
        rule.runOnIdle { tools.open(Tool.SCAN); tools.close() }
        assertEquals(Tool.PAGES to 1, tools.current to model.edit.value?.pages?.size)
        rule.runOnIdle { model.undo(); tools.makeRoom() }
        assertNull("nothing to lose: it closes, and the code reader under it is long closed", tools.current)
        rule.until { model.files.value.isEmpty() }
    }

    @Test
    fun aDocumentFromMyFilesCanBeReplacedByTheResult() {
        val library = Library.of(app)
        val folder = runBlocking { library.addFolder("Bills") }
        val doc = runBlocking { library.add(pdf("Report", 1), folder = folder.id) }
        val made = File(app.cacheDir, "Report (new).pdf").also { pdf("Three", 3).copyTo(it) }
        lateinit var output: Output
        val shown = mutableListOf<String>()
        val from = listOf(library.uriOf(doc))
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                output = rememberOutput(ToolHost({}, {}, show = { shown += it }), {}, { listOf("Report (new).pdf") }, from, AutoFolder.CONVERTED, mark = { it.copy(signed = true) }) { listOf(made) }
                Row { SaveButton(output, enabled = true) }
            }
        }
        rule.onNodeWithText("Save").performClick()
        rule.shot("save-menu")
        rule.onNodeWithText("Replace “Report”").performClick()
        rule.until { library.tree[doc.id]!!.pages == 3 }
        val now = library.tree[doc.id]!!
        assertEquals(listOf("Report", folder.id), listOf(now.name, now.folder))
        assertEquals(made.length(), library.fileOf(now).length())
        assertTrue(now.signed)

        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("In My files, as a new file").performClick()
        rule.until { library.docs.value.size == 3 }
        val new = library.docs.value.last()
        assertEquals("kept beside the document it was made from", listOf("Report (new)", folder.id), listOf(new.name, new.folder))
        assertTrue(new.signed)
        assertNotNull(output.replaces)
        rule.until { shown.size == 2 }
        assertEquals("each opens once it is saved", listOf(doc.id, new.id), shown)
    }

    @Test
    fun aResultFromElsewhereGoesToTheFolderOfItsKind() {
        val library = Library.of(app)
        val side = File(app.cacheDir, "side").apply { File(this, Library.SCAN).mkdirs() }
        val shown = mutableListOf<String>()
        val around = mutableListOf<String>()
        val said = mutableListOf<String?>()
        val outputs = mutableListOf<Output>()
        rule.setContent {
            outputs.clear()
            val host = ToolHost({}, {}, show = { shown += it }, showAround = { around += it })
            outputs += rememberOutput(host, { said += it }, { listOf("Card.pdf") }, auto = AutoFolder.ID_CARDS, side = { side }) { listOf(pdf("Card", 1)) }
            outputs += rememberOutput(host, {}, { listOf("1.pdf", "2.pdf") }, auto = AutoFolder.CONVERTED) { listOf(pdf("1", 1), pdf("2", 1)) }
            outputs += rememberOutput(host, {}, { listOf("Loose.pdf") }) { listOf(pdf("Loose", 1)) }
            outputs += rememberOutput(host, {}, { listOf("3.pdf", "4.pdf") }) { listOf(pdf("3", 1), pdf("4", 1)) }
        }
        rule.waitForIdle()
        fun kept(name: String) = library.docs.value.firstOrNull { it.name == name }
        fun folder(name: String) = library.tree[kept(name)!!.folder]?.name
        rule.runOnIdle { outputs[0].keep() }
        rule.until { shown.size == 1 }
        assertEquals("ID cards", folder("Card"))
        assertTrue("with its editable pages", kept("Card")!!.scanned)
        rule.runOnIdle { outputs[1].keep() }
        rule.until { shown.size == 2 }
        assertEquals(listOf("Converted files", "Converted files"), listOf(folder("1"), folder("2")))
        assertEquals("several files: their folder opens", kept("1")!!.folder, shown.last())
        rule.runOnIdle { outputs[2].keep() }
        rule.until { shown.size == 3 }
        assertNull(kept("Loose")!!.folder)
        rule.runOnIdle { outputs[3].keep() }
        rule.until { around.isNotEmpty() }
        assertEquals("several at the top: it opens", listOf(listOf(kept("3")!!.id), 3), listOf(around, shown.size))
        assertEquals("no problems", emptyList<String?>(), said)
    }

    @Test
    fun whatIsScannedInAFolderStaysThere() {
        val library = Library.of(app)
        val bills = runBlocking { library.addFolder("Bills") }
        var cameras = 0
        val tools = Tools(mutableStateOf(emptyList()), mutableStateOf(null), { cameras++ }, { true }, ViewModelProvider(rule.activity))
        val scan = ViewModelProvider(rule.activity)[DocScanModel::class.java]
        lateinit var host: ToolHost
        lateinit var output: Output
        var kept: Doc? = null
        rule.setContent {
            host = rememberHost(tools, remember { AppModel(app) }) { _, _ -> }
            output = rememberOutput(host, {}, { listOf("Scan.pdf") }, auto = AutoFolder.SCANS, onKept = { kept = it.single() }) { listOf(pdf("Scan", 1)) }
        }
        /** Keeps a scan in My files; the folder it is in. */
        fun keep(): String? {
            kept = null
            rule.runOnIdle { output.keep() }
            rule.until { kept != null && !output.working }
            return kept!!.folder
        }

        rule.runOnIdle { host.scanInto(bills.id) }
        assertEquals("the camera starts", listOf(Tool.DOC_SCAN, 1), listOf(tools.current, cameras))
        assertEquals(bills.id, keep())
        rule.runOnIdle { host.open(Tool.SHARE, emptyList()) }
        assertEquals("also what a tool opened from the scan makes", bills.id, keep())
        assertEquals("no other folder was made", listOf(bills.id), library.docs.value.filter { it.isFolder }.map { it.id })
        rule.runOnIdle { tools.closeAll(); host.scanInto(Library.SAFE) }
        assertEquals(Library.SAFE, keep())
        assertEquals("its pages are private from the start", Library.SAFE, scan.into)

        rule.runOnIdle { tools.closeAll(); host.open(Tool.DOC_SCAN, emptyList()) }
        assertNull(scan.into)
        val home = keep()
        assertEquals("from Home, as always", "Documents", library.tree[home]?.name)
        rule.runOnIdle { tools.closeAll(); host.scanInto(bills.id) }
        runBlocking { library.bin(listOf(bills.id)) }
        assertEquals("the folder went to the bin meanwhile", home, keep())
    }

    @Test
    fun whatIsPrintedFromAToolIsKeptInItsFolder() {
        val library = Library.of(app)
        val bills = runBlocking { library.addFolder("Bills") }
        val tools = Tools(mutableStateOf(emptyList()), mutableStateOf(null), {}, { true }, ViewModelProvider(rule.activity))
        val model = AppModel(app)
        lateinit var host: ToolHost
        rule.setContent { host = rememberHost(tools, model) { _, _ -> } }
        /** Opens a scan in the print screen and saves it in My files from there; the folder it is in. */
        fun kept(open: (File) -> Unit): String? {
            rule.runOnIdle { open(pdf("Scan", 1)) }
            rule.until { model.document.value is DocState.Ready }
            val doc = runBlocking { keepPrinted(app, (model.document.value as DocState.Ready).doc) }
            rule.runOnIdle { model.closeDocument() }
            return doc.folder
        }

        rule.runOnIdle { host.scanInto(bills.id) }
        assertEquals(bills.id, kept { host.print(it) })
        rule.runOnIdle { tools.closeAll(); host.scanInto(Library.SAFE) }
        assertEquals("from Share", Library.SAFE, kept { host.printCopy(it) {} })
        rule.runOnIdle { tools.closeAll() }
        assertNull("no tool is open any more", kept { host.print(it) })
    }

    @Test
    fun theFolderOfAScanIsKnownWhenAndroidClosedPrintJetBehindTheCamera() {
        val restart = StateRestorationTester(rule)
        lateinit var tools: Tools
        restart.setContent { tools = rememberTools() }
        // Any tool shows it; this one starts no camera.
        rule.runOnIdle { tools.open(Tool.ZIP, into = "bills") }
        restart.emulateSavedInstanceStateRestore()
        assertEquals(Tool.ZIP to "bills", tools.current to tools.into)
    }

    @Test
    fun whoeverLeavesHearsNoMoreOfTheWork() {
        val said = mutableListOf<String?>()
        val there = mutableStateOf(true)
        val go = CompletableDeferred<Unit>()
        lateinit var output: Output
        rule.setContent {
            if (there.value) output = rememberOutput(ToolHost({}, {}), { said += it }, { listOf("a.pdf") }) {
                withContext(NonCancellable) { go.await() }
                error("Its folder is gone.")
            }
        }
        rule.runOnIdle { output.keep() }
        rule.runOnIdle { there.value = false }
        rule.waitForIdle()
        go.complete(Unit)
        rule.waitForIdle()
        assertEquals(emptyList<String?>(), said)
    }

    @Test
    fun whatIsMadeFromAPartOfALockedDocumentIsLockedToo() {
        val library = Library.of(app)
        val folder = runBlocking { library.addFolder("Bills") }
        val doc = runBlocking { library.add(pdf("Report", 3), folder = folder.id) { it.copy(lock = ItemLock("1234", fingerprint = false)) } }
        val part = pdf("Page 2", 1)
        library.madeFrom(part, listOf(doc))
        lateinit var output: Output
        var printed: File? = null
        rule.setContent { output = rememberOutput(ToolHost({}, { printed = it }), {}, { listOf("Signed.pdf") }, listOf(Uri.fromFile(part)), AutoFolder.CONVERTED) { listOf(pdf("Signed", 1)) } }
        rule.runOnIdle { output.keep() }
        rule.until { library.docs.value.size == 3 }
        val made = library.docs.value.last()
        assertEquals(listOf("Signed", folder.id, "1234"), listOf(made.name, made.folder, made.lock?.pin))
        assertNull("it is only a part of it", output.replaces)
        // The print screen is told, too.
        rule.runOnIdle { output.print() }
        rule.until { printed != null }
        assertTrue(library.isPrivate(listOf(Uri.fromFile(printed!!))))
    }

    @Test
    fun aDocumentOpensWhereItWasLeftAndOnlyOnce() {
        val (a, b) = listOf("a", "b").map { Uri.parse("file:///$it.pdf") }
        PageInView.leave(a, 56)
        assertEquals("another one was opened", 0, PageInView.take(b))
        assertEquals("long ago by then", 0, PageInView.take(a))
        PageInView.leave(a, 56)
        assertEquals(listOf(56, 0), listOf(PageInView.take(a), PageInView.take(a)))
    }

    /** A place on the phone, where the file picker has made an empty file. */
    open class Phone : ContentProvider() {
        val file by lazy { File(context!!.cacheDir, "picked").apply { writeText("") } }
        override fun onCreate() = true
        /** Reading it, as the cleaning up after a save that failed does, waits for this. */
        var read: CountDownLatch? = null
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (mode == "r") read?.await(10, TimeUnit.SECONDS)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = null.also { if (method == "android:deleteDocument") file.delete() }
        override fun getType(uri: Uri) = "application/pdf"
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    @Test
    fun aPlaceOnThePhoneHoldsTheWholeFileOrNone() {
        val phone = Robolectric.setupContentProvider(Phone::class.java, "phone")
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.parse("content://phone/document/1")))
                }
            }
        }
        var made: () -> File = { error("There is no room for it.") }
        val said = mutableListOf<String?>()
        var saved = 0
        lateinit var output: Output
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                output = rememberOutput(ToolHost({}, {}), { said += it }, { listOf("Letter.pdf") }, onSaved = { saved++ }) { listOf(made()) }
            }
        }
        assertTrue(phone.file.exists())
        rule.runOnIdle { output.saveTo() }
        rule.until { said.isNotEmpty() && !phone.file.exists() }
        assertEquals(listOf<String?>("There is no room for it."), said)
        assertEquals(0, saved)

        // A file that was there before, and is to be replaced, stays as it was.
        phone.file.writeText("older")
        rule.runOnIdle { output.saveTo() }
        rule.until { said.size == 2 && !output.working }
        assertEquals("older", phone.file.readText())

        val letter = pdf("Letter", 2)
        made = { letter }
        rule.runOnIdle { output.saveTo() }
        rule.until { saved == 1 }
        assertArrayEquals(letter.readBytes(), phone.file.readBytes())
        assertEquals(2, said.size)
    }

    @Test
    fun aSaveThatFailedIsStillAtWorkUntilItHasCleanedUp() {
        val phone = Robolectric.setupContentProvider(Phone::class.java, "phone")
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.parse("content://phone/document/1")))
                }
            }
        }
        val said = mutableListOf<String?>()
        lateinit var output: Output
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                output = rememberOutput(ToolHost({}, {}), { said += it }, { listOf("Letter.pdf") }) { error("There is no room for it.") }
            }
        }
        val read = CountDownLatch(1)
        phone.read = read
        rule.runOnIdle { output.saveTo() }
        rule.until { said.isNotEmpty() }
        // A save that began now could have its file taken away.
        assertTrue(output.working)
        read.countDown()
        rule.until { !output.working }
        assertFalse(phone.file.exists())
    }

    @Test
    fun aFileFromElsewhereOrOfAnotherTypeReplacesNothing() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(pdf("Report", 1)) }
        val outputs = mutableListOf<Output>()
        rule.setContent {
            outputs.clear()
            for ((name, from) in listOf(
                "a.pdf" to listOf(Uri.fromFile(pdf("Elsewhere", 1))),
                "a.jpg" to listOf(library.uriOf(doc)),
                "a.pdf" to emptyList(),
                "a.pdf" to listOf(library.uriOf(doc), library.uriOf(doc)),
                "a.pdf" to listOf(library.uriOf(doc))
            )) outputs += rememberOutput(ToolHost({}, {}), {}, { listOf(name) }, from) { emptyList() }
        }
        rule.waitForIdle()
        assertEquals(listOf(false, false, false, false, true), outputs.map { it.replaces != null })
    }
}
