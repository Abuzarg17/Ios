package app.printjet.share

import android.app.Application
import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.TransactionTooLargeException
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.printjet.convert.Format
import app.printjet.eco.Eco
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.share.FakeShareTools.Companion.pdf
import app.printjet.share.FakeShareTools.Companion.picture
import app.printjet.share.FakeShareTools.Companion.plain
import app.printjet.shot
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.ShareScreen
import app.printjet.ui.ToolHost
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/** The share screen from the choice of a format to the file that another app gets. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xhdpi")
class ShareScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library get() = Library.of(app)
    private val tools = FakeShareTools()
    private val model get() = ViewModelProvider(rule.activity)[ShareModel::class.java]
    private val printed = mutableListOf<File>()

    /** How often the screen has closed; here it stays all the same. */
    private var closed = 0
    private val host = ToolHost({ closed++ }, { printed += it })
    private lateinit var media: FakeMedia
    private val mail = ComponentName("com.example.mail", "com.example.mail.Compose")

    @Before
    fun setUp() {
        ShareTools.current = tools
        // It remembers the folders of the test before.
        (FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
        media = Robolectric.buildContentProvider(FakeMedia::class.java).create("media").get()
        for ((app, name) in listOf(mail to "Mail", ComponentName("com.example.chat", "com.example.chat.Send") to "Chat")) installed(app, name)
    }

    @After
    fun tearDown() {
        ShareTools.current = object : ShareTools {}
    }

    private fun installed(component: ComponentName, name: String) {
        val pm = shadowOf(app.packageManager)
        pm.addOrUpdateActivity(ActivityInfo().apply {
            packageName = component.packageName
            this.name = component.className
            nonLocalizedLabel = name
            exported = true
        })
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) pm.addIntentFilterForActivity(component, IntentFilter(action).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataType("*/*")
        })
        if (component == mail) pm.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SENDTO).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("mailto")
        })
    }

    private fun doc(name: String, pages: Int = 1, folder: String? = null, set: (Doc) -> Doc = { it }): Doc =
        runBlocking { library.add(pdf(File(app.filesDir, "$name.pdf"), pages), folder = folder, set = set) }

    private fun outside(name: String, make: (File) -> Unit): Uri = Uri.fromFile(File(app.filesDir, name).also(make))

    /** Thrown when a file is handed to another app. */
    private var refuse: RuntimeException? = null

    private fun show(vararg files: Uri, dark: Boolean = false) {
        rule.setContent {
            val context = LocalContext.current
            val phone = remember {
                object : ContextWrapper(context) {
                    override fun startActivity(intent: Intent) = refuse?.let { throw it } ?: super.startActivity(intent)
                }
            }
            CompositionLocalProvider(LocalContext provides phone) {
                PrintJetTheme(darkTheme = dark) {
                    Surface(color = MaterialTheme.colorScheme.background) { ShareScreen(model, host) }
                }
            }
        }
        rule.runOnIdle { model.open(files.toList(), null) }
        done()
    }

    private fun done() {
        rule.until { model.work.value == null }
        rule.waitForIdle()
    }

    /** The line at the bottom says the format too. */
    private fun chip(text: String) = rule.onNode(hasText(text) and isSelectable())

    private fun choose(format: String) = chip(format).performScrollTo().performClick().also { rule.waitForIdle() }

    private fun tap(text: String) = rule.onNodeWithText(text).performScrollTo().performClick().also { rule.waitForIdle() }

    /** Opens the list of targets and takes one. */
    private fun send(to: String) {
        rule.onNode(hasText("Send file") or hasText("Send files")).performClick()
        // In the sheet: the screen under it can have a Chat of its own, from the last time, and the
        // sheet's apps come a moment after its other targets.
        fun inSheet(text: String) = rule.onAllNodes(hasText(text) and hasAnyAncestor(isDialog()))
        rule.until { inSheet("Chat").fetchSemanticsNodes().isNotEmpty() && inSheet("More").fetchSemanticsNodes().isNotEmpty() }
        inSheet(to).let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
        done()
    }

    private fun sent(): Intent = checkNotNull(shadowOf(rule.activity).nextStartedActivity) { "Nothing was sent. ${model.message.value}" }

    @Suppress("DEPRECATION")
    private fun files(i: Intent): List<File> =
        (i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: listOfNotNull(i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))).map { File(app.cacheDir, it.path!!) }

    @Test
    fun aDocumentGoesToAnAppAsPdfAndIsMarkedAndRemembered() {
        val doc = doc("Contract", 3)
        show(library.uriOf(doc))
        chip("PDF").assertIsSelected()
        rule.shot("share-one")
        send("Mail")
        val i = sent()
        assertEquals(listOf(Intent.ACTION_SEND, "application/pdf", mail, "PrintJet: Contract"), listOf(i.action, i.type, i.component, i.getStringExtra(Intent.EXTRA_SUBJECT)))
        assertTrue(i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("Contract.pdf", files(i).single().name)
        assertEquals("not changed at all", library.fileOf(doc).readBytes().toList(), files(i).single().readBytes().toList())
        rule.until { library.tree[doc.id]!!.shared }
        val used = library.tree[doc.id]!!.used
        assertEquals(listOf(Recent("PDF", ShareTarget.APP, mail)), Recents.all(app))
        assertEquals("Attached: Contract.pdf.", i.getStringExtra(Intent.EXTRA_TEXT))

        // The next time it is one tap away, unless that is hidden.
        rule.runOnIdle { model.open(listOf(library.uriOf(doc)), null) }
        done()
        rule.until { rule.onAllNodesWithText("Mail").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("share-recent")
        tap("Mail")
        done()
        assertEquals(mail, sent().component)
        rule.until { library.tree[doc.id]!!.used > used }
        tap("Hide")
        rule.onNodeWithText("Mail").assertDoesNotExist()
        assertFalse(Recents.shown(app))
    }

    @Test
    fun severalDocumentsGiveAPictureForEachPageAndAreSentTogether() {
        show(library.uriOf(doc("A", 2)), library.uriOf(doc("B", 1)))
        choose("JPG")
        send("Mail")
        val i = sent()
        assertEquals(Intent.ACTION_SEND_MULTIPLE, i.action)
        assertEquals("image/jpeg", i.type)
        assertEquals(listOf("A_1.jpg", "A_2.jpg", "B.jpg"), files(i).map { it.name })
        assertTrue(files(i).all { it.length() > 0 })
    }

    @Test
    fun aFolderIsSentAsItsFilesAndTwoOfOneNameGetNumbers() {
        val folder = runBlocking { library.addFolder("Bills") }
        val inner = runBlocking { library.addFolder("Old", folder.id) }
        doc("March", folder = folder.id)
        doc("March", folder = inner.id)
        show(library.uriOf(folder))
        send("Chat")
        val i = sent()
        assertEquals(listOf("March.pdf", "March_1.pdf"), files(i).map { it.name }.sorted())
        assertNull("only mail has a text", i.getStringExtra(Intent.EXTRA_TEXT))
        tap("Create ZIP archive")
        send("Chat")
        assertEquals("Bills.zip", files(sent()).single().name)
    }

    @Test
    fun allInOneZipWithThePasswordOnTheZipOnly() {
        show(library.uriOf(doc("A")), library.uriOf(doc("B")))
        tap("Create ZIP archive")
        // A dialog with a field to type in never comes to rest here, so what it gives is set directly.
        rule.runOnIdle { model.set(model.options.value.copy(password = "abc")) }
        rule.waitForIdle()
        rule.onNodeWithText("Set password").assertIsOn()
        rule.onNodeWithText("The ZIP opens only with it").assertExists()
        rule.shot("share-zip-locked")
        send("Mail")
        val i = sent()
        assertEquals("application/zip", i.type)
        val zip = files(i).single()
        assertEquals("PrintJet Archive.zip", zip.name)
        ZipFile(zip, "abc".toCharArray()).use { z ->
            assertTrue(z.isEncrypted)
            assertEquals(listOf("A.pdf", "B.pdf"), z.fileHeaders.map { it.fileName })
            val out = File(app.filesDir, "out")
            z.extractAll(out.path)
            PDDocument.load(File(out, "A.pdf")).use { assertFalse("the files in it are open", it.isEncrypted) }
        }
        assertEquals("ZIP with PDF", Recents.all(app).single().what)
    }

    @Test
    fun aPasswordOnAPdfLeavesTheDocumentOpenAndTheOthersFormatsOut() {
        val doc = doc("Secret", 2)
        show(library.uriOf(doc))
        choose("Word")
        rule.runOnIdle { model.set(model.options.value.copy(password = "abc")) }
        rule.waitForIdle()
        chip("PDF").assertIsSelected()
        chip("Word").assertIsNotEnabled()
        send("Mail")
        val out = files(sent()).single()
        assertEquals("Secret.pdf", out.name)
        PdfTools.unlock(out, File(app.filesDir, "o.pdf"), "abc")
        assertTrue(runCatching { PDDocument.load(out) }.isFailure)
        PDDocument.load(library.fileOf(doc)).close()
    }

    @Test
    fun compressShowsTheSizesAndLeavesPdfAndJpg() {
        val doc = doc("Report", 2) { it.copy(scanned = true) }
        val size = library.fileOf(doc).length()
        fun sizes(part: Int) = "${ShareRules.size(size)} → about ${ShareRules.size(size * part / 100)}"
        show(library.uriOf(doc), dark = true)
        rule.until { model.guess.value != null }
        rule.waitForIdle()
        rule.onNodeWithText(sizes(50)).assertExists("before it is turned on, to see whether it is worth it")
        rule.shot("share-sizes-dark")
        choose("Text")
        tap("Compress")
        rule.onNodeWithText("Compress").assertIsOn()
        chip("PDF").assertIsSelected()
        for (f in listOf("Word", "Excel", "Text", "PowerPoint")) chip(f).assertIsNotEnabled()
        chip("JPG").assertIsEnabled()
        rule.onNodeWithText(sizes(50)).assertExists()
        for (part in listOf(20, 50, 75)) rule.onNodeWithText("$part % smaller", substring = true).assertExists()
        rule.onNodeWithText("Optimal").assertIsSelected()
        rule.shot("share-compress-dark")
        tap("High")
        rule.onNodeWithText(sizes(25)).assertExists()
        send("Mail")
        assertTrue(files(sent()).single().length() < size)
        assertEquals(listOf("compress HIGH scan"), tools.asked)
    }

    @Test
    fun picturesGetFewerPixelsWhenTheyAreCompressed() {
        val uri = outside("Photo.png") { picture(it, 1001, 501) }
        show(uri)
        tap("Compress")
        chip("JPG").assertIsSelected()
        send("Mail")
        val out = files(sent()).single()
        assertEquals("Photo.jpg", out.name)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(out.path, it) }
        assertEquals("0.6 of each side", listOf(600, 300), listOf(size.outWidth, size.outHeight))
        assertEquals("PrintJet makes smaller pictures itself", emptyList<String>(), tools.asked)
    }

    @Test
    fun anotherFileGoesAsItIsOrConverted() {
        val uri = outside("Table.xlsx") { it.writeText("cells") }
        show(uri)
        chip("XLSX").assertIsSelected()
        rule.onNodeWithText("Convert to").assertExists()
        rule.onNodeWithText("Compress").assertIsNotEnabled()
        rule.onNodeWithText("Set password").assertIsNotEnabled()
        rule.shot("share-other")
        send("Mail")
        assertEquals("cells", files(sent()).single().readText())
        choose("PDF")
        rule.onNodeWithText("Set password").assertIsEnabled()
        send("Mail")
        assertEquals("Table.pdf", files(sent()).single().name)
        assertEquals(listOf("xlsx to PDF"), tools.asked)
    }

    @Test
    fun picturesOfPagesGoToThePhonesGallery() {
        val doc = doc("Notes", 2)
        show(library.uriOf(doc))
        choose("JPG")
        rule.onNodeWithText("Send files").performClick()
        rule.until { rule.onAllNodesWithText("Chat").fetchSemanticsNodes().isNotEmpty() && rule.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("share-targets")
        rule.onNodeWithText("Save to Gallery").performClick()
        done()
        assertNull(model.message.value)
        assertEquals(
            listOf("Notes_1.jpg", "Notes_2.jpg").map { listOf(it, "Pictures/PrintJet", "image/jpeg", 0) },
            media.entries.values.map { listOf(it.get("_display_name"), it.get("relative_path"), it.get("mime_type"), it.get("is_pending")) }
        )
        assertTrue(media.entries.keys.all { "images" in it.path!! && media.fileOf(it).length() > 0 })
        assertEquals("2 pictures saved to the album PrintJet", ShadowToast.getTextOfLatestToast())
        rule.until { library.tree[doc.id]!!.shared }
    }

    @Test
    fun severalFilesAreSavedToDownloadsAndAFullPhoneLeavesNone() {
        show(library.uriOf(doc("A")), library.uriOf(doc("B")))
        media.refuses = "B.pdf"
        send("Save to…")
        assertEquals("The phone is full. Delete something you no longer need, then try again.", model.message.value)
        assertEquals("nothing half done", 0, media.entries.size)
        rule.shot("share-full")
        media.refuses = null
        send("Save to…")
        assertEquals(listOf("A.pdf", "B.pdf"), media.entries.values.map { it.getAsString("_display_name") })
        assertEquals(setOf("Download"), media.entries.values.map { it.getAsString("relative_path") }.toSet())
        assertEquals("2 files saved to Downloads", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun oneFileIsNamedByTheUserAndTheMessageSaysWhere() {
        show(library.uriOf(doc("A")))
        send("Save to…")
        val i = sent()
        assertEquals(listOf(Intent.ACTION_CREATE_DOCUMENT, "A.pdf", "application/pdf"), listOf(i.action, i.getStringExtra(Intent.EXTRA_TITLE), i.type))
        val phone = Robolectric.buildContentProvider(FakeMedia::class.java).create("com.android.externalstorage.documents").get()
        val at = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload%2FBills%2FMine.pdf")
        phone.entries[at] = android.content.ContentValues().apply { put("_display_name", "Mine.pdf") }
        File(phone.folder, "primary:Download").mkdirs()
        phone.fileOf(at).parentFile!!.mkdirs()
        rule.runOnIdle { model.saveTo(at) }
        done()
        assertNull(model.message.value)
        assertTrue(phone.fileOf(at).length() > 0)
        assertEquals("Saved “Mine.pdf” to Download/Bills", ShadowToast.getTextOfLatestToast())
        // Once more without a file: Android closed PrintJet while the user chose the place.
        rule.runOnIdle { model.saveTo(at) }
        assertTrue(model.message.value!!.startsWith("The file wasn't saved"))
    }

    @Test
    fun textIsCopied() {
        show(library.uriOf(doc("A")), library.uriOf(doc("B")))
        choose("Text")
        send("Copy")
        assertEquals("Words of A\n\nWords of B", app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text)
        assertFalse("copied, not shared", library.docs.value.any { it.shared })
    }

    @Test
    fun printingGivesOneDocumentWithoutZipOrPassword() {
        show(library.uriOf(doc("A", 2)), outside("B.xlsx") { it.writeText("cells") })
        rule.runOnIdle { model.set(model.options.value.copy(zip = true, password = "x")) }
        rule.onNodeWithContentDescription("Print").performClick()
        done()
        rule.until { printed.size == 1 }
        assertEquals("2 documents.pdf", printed[0].name)
        PDDocument.load(printed[0]).use { assertEquals(3, it.numberOfPages) }

        // One Word file and one picture open in the print screen as they are; text becomes a PDF.
        for ((name, expected) in listOf("Letter.docx" to "Letter.docx", "Photo.jpg" to "Photo.jpg", "List.txt" to "List.pdf")) {
            rule.runOnIdle { model.open(listOf(outside(name) { if (it.extension == "jpg") picture(it) else it.writeText("x") }), null) }
            done()
            rule.onNodeWithContentDescription("Print").performClick()
            done()
            assertEquals(expected, printed.last().name)
        }
    }

    private fun locked(name: String) = outside(name) { PdfTools.protect(pdf(File(app.filesDir, "p.pdf"), 2), it, "1234") }

    @Test
    fun aLockedPdfIsSentAsItIsWithoutAskingForItsPassword() {
        val uri = locked("Bank.pdf")
        show(uri)
        send("Mail")
        assertEquals(File(uri.path!!).readBytes().toList(), files(sent()).single().readBytes().toList())
        choose("Text")
        rule.onNodeWithText("New file has no password").assertExists()
        rule.shot("share-opened")
    }

    /** Without the screen: a dialog with a field to type in never comes to rest here. */
    @Test
    fun aLockedPdfIsOpenedToBeChangedAndItsPasswordAskedForOnce() {
        val model = ShareModel(app)
        fun settled() = rule.until { model.work.value == null }
        fun made(): String = settled().let { checkNotNull(model.made.value) { "${model.message.value}" }.files.single().name }.also { model.taken() }
        model.open(listOf(locked("Bank.pdf")), null)
        settled()
        model.set(model.options.value.copy(format = Format.TEXT))
        model.start(ShareTarget.APP, mail)
        rule.until { model.locked.value != null }
        model.unlock("wrong")
        rule.until { model.locked.value?.wrong == true }
        model.unlock("1234")
        assertEquals("Bank.txt", made())
        model.start(ShareTarget.PRINT)
        assertEquals("asked once", "Bank.pdf", made())

        model.open(listOf(locked("Bank.pdf")), null)
        settled()
        model.start(ShareTarget.PRINT)
        rule.until { model.locked.value != null }
        model.unlock(null)
        settled()
        assertNull("the user changed their mind: no message", model.message.value)
        assertNull(model.made.value)
    }

    private fun send0() = rule.runOnIdle { model.start(ShareTarget.APP, mail) }

    @Test
    fun workCanBeCancelledAndAFailureSaysWhy() {
        show(library.uriOf(doc("A")))
        choose("Word")
        tools.before = { awaitCancellation() }
        send0()
        rule.waitForIdle()
        rule.onNodeWithText("Making the file…").assertExists()
        rule.shot("share-working")
        rule.onNodeWithText("Cancel").performClick()
        done()
        assertNull(model.message.value)
        assertNull(shadowOf(rule.activity).nextStartedActivity)
        tools.before = { error("This page can't be read.") }
        send0()
        done()
        rule.onNodeWithText("This page can't be read.").assertExists()
        tools.before = { throw IllegalStateException("boom") }
        send0()
        done()
        assertEquals("That didn't work. Try again, or choose another format.", model.message.value)
    }

    @Test
    fun androidsShareSheetIsRememberedToo() {
        val doc = doc("A")
        show(library.uriOf(doc))
        send("More")
        val sheet = sent()
        assertEquals(Intent.ACTION_CHOOSER, sheet.action)
        assertNotNull(sheet.getParcelableExtra<android.content.IntentSender>(Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER))
        val replaced = sheet.getBundleExtra(Intent.EXTRA_REPLACEMENT_EXTRAS)!!
        assertEquals("a text for mail only", setOf(mail.packageName), replaced.keySet())
        assertEquals("Attached: A.pdf.", replaced.getBundle(mail.packageName)!!.getString(Intent.EXTRA_TEXT))
        ShareChosen().onReceive(app, Intent().putExtra(ShareChosen.WHAT, "PDF").putExtra(ShareChosen.DOCS, arrayOf(doc.id)).putExtra(Intent.EXTRA_CHOSEN_COMPONENT, mail))
        rule.until { library.tree[doc.id]!!.shared }
        assertEquals(Recent("PDF", ShareTarget.APP, mail), Recents.all(app).single())
    }

    @Test
    fun leavingClearsTheCopiesAndAClosedAppFindsItsFilesAgain() {
        val uri = outside("Old name.pdf") { pdf(it, 1) }
        val saved = SavedStateHandle()
        val first = ShareModel(app, saved)
        first.open(listOf(uri), null)
        rule.until { first.rules.value.items.size == 1 }
        // The end of PrintJet: its folder stays, and nobody works in it any more.
        ShareModel.inUse.clear()
        val again = ShareModel(app, saved)
        rule.until { again.rules.value.items.size == 1 }
        assertEquals("Old name", again.rules.value.items.single().title)
        again.close()
        rule.until { File(app.cacheDir, "share").listFiles().orEmpty().isEmpty() }
        assertEquals("nothing comes back after that", 0, ShareModel(app, saved).rules.value.items.size)
    }

    /** PrintJet itself is open, and another app opens a file with it: that is a second window, with a share screen of its own. */
    @Test
    fun aSecondWindowLeavesTheFilesOfTheFirstAlone() {
        fun opened(name: String) = ShareModel(app).also { m ->
            m.open(listOf(outside(name) { picture(it) }), null)
            rule.until { m.work.value == null }
        }
        fun folders() = File(app.cacheDir, "share").list()!!.size
        val first = opened("First.jpg")
        val second = opened("Second.jpg")
        assertEquals(2, folders())
        ViewModelStore().apply { put("second", second) }.clear()
        rule.until { folders() == 1 }
        first.start(ShareTarget.APP, mail)
        rule.until { first.work.value == null }
        assertNull(first.message.value)
        assertEquals("First.jpg", first.made.value!!.files.single().name)
    }

    @Test
    fun theScreenClosesOnceTheFilesAreWhereTheyShouldBe() {
        tools.smallest = setOf("Letter")
        show(library.uriOf(doc("Letter", 2)))
        choose("Text")
        tools.before = { error("This page can't be read.") }
        send("Mail")
        assertEquals("a failure is read here", 0, closed)
        tools.before = {}
        send("Mail")
        rule.until { closed == 1 }
        send("Copy")
        rule.until { closed == 2 }
        choose("JPG")
        send("Save to Gallery")
        rule.until { closed == 3 }
        choose("PDF")
        send("Save to…")
        rule.runOnIdle { model.saveTo(null) }
        done()
        assertEquals("no place was chosen", 3, closed)
        send("Save to…")
        rule.runOnIdle { model.saveTo(phone("New.pdf", null)) }
        rule.until { closed == 4 }
        rule.onNodeWithContentDescription("Print").performClick()
        done()
        rule.until { printed.size == 1 }
        assertEquals("the print screen lies over this one", 4, closed)
        send("More")
        // An app was chosen, but in the sheet of another window.
        ShareChosen().onReceive(app, Intent().putExtra(ShareChosen.WHAT, "PDF").putExtra(Intent.EXTRA_CHOSEN_COMPONENT, mail))
        rule.waitForIdle()
        assertEquals("nothing chosen yet in this one", 4, closed)
        chosenInAndroidsSheet()
        rule.until { closed == 5 }
        tap("Compress")
        send("Mail")
        rule.onNodeWithText("Letter can't get any smaller, so it was left as it is.").assertIsDisplayed()
        assertEquals("there is something to read", 5, closed)
        rule.runOnIdle { model.close(); model.sent(MadeFiles(ShareTarget.APP, emptyList(), 0, "PDF", mail)) }
        rule.waitForIdle()
        assertEquals("left already: the tool under it stays", 5, closed)
    }

    /** What Android does when Mail is taken in its share sheet. */
    private fun chosenInAndroidsSheet() {
        val told = PendingIntent.getBroadcast(app, 0, Intent(app, ShareChosen::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE)
        ShareChosen().onReceive(app, Intent(shadowOf(told).savedIntent).putExtra(Intent.EXTRA_CHOSEN_COMPONENT, mail))
    }

    @Test
    fun aFileThatIsGoneIsLeftOut() {
        show(library.uriOf(doc("A")), Uri.fromFile(File(app.filesDir, "Gone.pdf")))
        assertEquals("Gone can't be opened, and may have been moved or deleted.", model.message.value)
        assertEquals(listOf("A"), model.rules.value.items.map { it.title })
        rule.runOnIdle { model.open(listOf(Uri.fromFile(File(app.filesDir, "Gone.pdf"))), null) }
        done()
        rule.onNodeWithText("Choose files").assertExists()
        rule.shot("share-empty")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xhdpi", fontScale = 2f)
    fun largeText() {
        show(library.uriOf(doc("A long name for a contract with the landlord", 12)), dark = true)
        rule.runOnIdle { model.set(model.options.value.copy(compress = true, format = Format.PDF)) }
        rule.until { model.guess.value != null }
        rule.shot("share-large")
    }

    @Test
    fun recentTargetsKeepTheNewestAndDoubleNone() {
        for (n in 1..5) Recents.add(app, Recent("PDF", ShareTarget.APP, ComponentName("p$n", "p$n.A")))
        Recents.add(app, Recent("PDF", ShareTarget.APP, ComponentName("p4", "p4.A")))
        assertEquals(listOf("p4", "p5", "p3"), Recents.all(app).map { it.app!!.packageName })
        Recents.add(app, Recent("PDF", ShareTarget.PRINT))
        assertEquals(Recent("PDF", ShareTarget.PRINT), Recents.all(app).first())
    }

    @Test
    fun everyKindOfTargetIsRememberedWithItsForm() {
        show(library.uriOf(doc("A", 2)))
        choose("JPG")
        send("Save to Gallery")
        choose("Text")
        send("Copy")
        rule.onNodeWithContentDescription("Print").performClick()
        done()
        rule.until { printed.size == 1 }
        assertEquals(listOf(Recent("Text", ShareTarget.PRINT), Recent("Text", ShareTarget.COPY), Recent("JPG", ShareTarget.GALLERY)), Recents.all(app))
        choose("PDF")
        rule.until { rule.onAllNodesWithText("Save to Gallery").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Save to Gallery").performScrollTo()
        rule.shot("share-recent-kinds")
        val before = media.entries.size
        tap("Save to Gallery")
        done()
        chip("JPG").assertIsSelected()
        assertEquals("two pictures more, with one tap", before + 2, media.entries.size)
        assertEquals(ShareTarget.GALLERY, Recents.all(app).first().target)

        rule.runOnIdle { model.set(model.options.value.copy(format = Format.PDF)) }
        send("Save to…")
        assertEquals("not saved yet", ShareTarget.GALLERY, Recents.all(app).first().target)
        rule.runOnIdle { model.saveTo(phone("New.pdf", null)) }
        done()
        assertEquals(Recent("PDF", ShareTarget.SAVE), Recents.all(app).first())
    }

    /** The rows are worked out a moment after a change: one from before it can still be tapped. */
    @Test
    fun aRecentTargetFromBeforeAPasswordWasSetDoesNotLoseIt() {
        Recents.add(app, Recent("PDF", ShareTarget.APP, mail))
        show(library.uriOf(doc("Secret", 2)))
        rule.until { rule.onAllNodesWithText("Mail").fetchSemanticsNodes().isNotEmpty() }
        // The tap comes before the screen has drawn the change.
        val tap = rule.onNodeWithText("Mail").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnUiThread {
            model.set(model.options.value.copy(password = "abc"))
            tap()
        }
        done()
        val out = files(sent()).single()
        assertTrue("it opens only with the password", runCatching { PDDocument.load(out) }.isFailure)

        Recents.add(app, Recent("JPG", ShareTarget.APP, mail))
        rule.runOnUiThread { assertTrue("a JPG can't have one: it goes as the PDF", model.repeat(Recent("JPG", ShareTarget.APP, mail))) }
        assertEquals(ShareOptions(Format.PDF, password = "abc"), model.options.value)
    }

    private fun restarted(open: List<Uri>, use: (ShareModel) -> Unit = {}): List<String> {
        val saved = SavedStateHandle()
        val first = ShareModel(app, saved)
        first.open(open, null)
        rule.until { first.work.value == null }
        assertTrue("${first.message.value}", first.rules.value.items.isNotEmpty())
        use(first)
        val again = ShareModel(app, saved)
        rule.until { again.work.value == null }
        return again.rules.value.items.map { it.title }
    }

    @Test
    fun aPrivateDocumentDoesNotComeBackAfterAndroidClosedPrintJet() {
        val pin = ItemLock("hash", false)
        val open = doc("Open")
        val locked = doc("With a PIN")
        val folder = runBlocking { library.addFolder("Private") }
        val inside = doc("Inside", folder = folder.id)
        runBlocking {
            library.update(locked.id) { it.copy(lock = pin) }
            library.update(folder.id) { it.copy(lock = pin) }
        }
        fun uris(vararg d: Doc) = d.map(library::uriOf)
        assertEquals(listOf("Open"), restarted(uris(open)))
        assertEquals(emptyList<String>(), restarted(uris(locked)))
        assertEquals("one of them is enough", emptyList<String>(), restarted(uris(open, locked)))
        assertEquals(emptyList<String>(), restarted(uris(inside)))
        assertEquals("a folder too", emptyList<String>(), restarted(uris(folder)))
        // Pages of it that another tool made a file of: Share works on a copy, but was given this one.
        val part = pdf(File(app.filesDir, "Page 2.pdf"), 1)
        val pages = listOf(Uri.fromFile(part))
        assertEquals(listOf("Page 2"), restarted(pages))
        Library.of(app).madeFrom(part, listOf(locked))
        assertEquals(emptyList<String>(), restarted(pages))
        // Opened with its password it is as private.
        val bank = listOf(locked("Bank.pdf"))
        assertEquals(listOf("Bank"), restarted(bank))
        assertEquals(emptyList<String>(), restarted(bank) { m ->
            m.start(ShareTarget.PRINT)
            rule.until { m.locked.value != null }
            m.unlock("1234")
            rule.until { m.work.value == null }
        })
    }

    /** A document of the phone's own files; null: a new one, empty as the file picker makes it. */
    private val phone by lazy { Robolectric.buildContentProvider(FakeMedia::class.java).create("com.android.externalstorage.documents").get() }

    private fun phone(name: String, text: String?): Uri {
        val at = Uri.parse("content://com.android.externalstorage.documents/document/$name")
        phone.entries[at] = android.content.ContentValues().apply { put("_display_name", name) }
        phone.fileOf(at).writeText(text.orEmpty())
        return at
    }

    @Test
    fun aFileThatWasThereBeforeIsNotDeletedUnlessWritingBegan() {
        show(library.uriOf(doc("A")))
        // Android closed PrintJet meanwhile.
        val old = phone("Old.pdf", "old")
        val new = phone("New.pdf", null)
        rule.runOnIdle { model.saveTo(old); model.saveTo(new) }
        rule.until { new !in phone.entries }
        assertEquals("old", phone.fileOf(old).readText())
        // Writing can't even begin.
        phone.refuses = "Old.pdf"
        send("Save to…")
        rule.runOnIdle { model.saveTo(old) }
        done()
        assertNotNull(model.message.value)
        assertTrue(old in phone.entries)
        assertEquals("old", phone.fileOf(old).readText())
    }

    @Test
    fun aNameWithAFullStopAndNoEndingKeepsItAndTheOtherAppSaysTheType() {
        shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("pdf", "application/pdf")
        val at = phone("Statement 03.2024", null)
        pdf(phone.fileOf(at), 2)
        phone.type = "application/pdf"
        show(at)
        assertEquals(listOf("Statement 03.2024", "pdf", 2), model.rules.value.items.single().let { listOf(it.title, it.extension, it.pages) })
        send("Mail")
        assertEquals("Statement 03.2024.pdf", files(sent()).single().name)
        phone.type = null
        rule.runOnIdle { model.open(listOf(at), null) }
        done()
        assertEquals("2024", model.rules.value.items.single().extension)
    }

    @Test
    fun aPdfThatMayBePrintedButNotCopiedIsPrinted() {
        val at = outside("Bank.pdf") { to ->
            PDDocument.load(pdf(File(app.filesDir, "p.pdf"), 1)).use { d ->
                d.protect(StandardProtectionPolicy("owner", "1234", AccessPermission().apply { setCanExtractContent(false) }).apply { encryptionKeyLength = 128 })
                d.save(to)
            }
        }
        val model = ShareModel(app)
        fun start(target: ShareTarget) {
            model.start(target)
            rule.until { model.locked.value != null || model.work.value == null }
            if (model.locked.value != null) model.unlock("1234")
            rule.until { model.work.value == null }
        }
        model.open(listOf(at), null)
        rule.until { model.work.value == null }
        start(ShareTarget.PRINT)
        assertNull(model.message.value)
        assertNotNull(model.made.value)
        model.taken()
        model.set(model.options.value.copy(format = Format.TEXT))
        start(ShareTarget.COPY)
        assertEquals("The owner of this PDF doesn't allow copying from it.", model.message.value)
    }

    @Test
    fun copiesWithoutTheirPasswordGoAsSoonAsTheFilesAreMade() {
        val model = ShareModel(app)
        fun left() = File(app.cacheDir, "share").walk().filter { it.isFile && it.parentFile!!.name != "in-0" }.map { it.name }.toList()
        fun start(target: ShareTarget): MadeFiles? {
            model.start(target, mail)
            rule.until { model.locked.value != null || model.work.value == null }
            if (model.locked.value != null) model.unlock("1234")
            rule.until { model.work.value == null }
            return model.made.value.also { model.taken() }
        }
        model.open(listOf(locked("Bank.pdf")), null)
        rule.until { model.work.value == null }
        model.set(model.options.value.copy(format = Format.TEXT))
        assertNotNull(start(ShareTarget.APP))
        assertEquals("sent", emptyList<String>(), left())
        tools.before = { error("No.") }
        assertNull(start(ShareTarget.APP))
        assertEquals("failed", emptyList<String>(), left())
        tools.before = {}
        model.set(model.options.value.copy(format = Format.PDF))
        val print = checkNotNull(start(ShareTarget.PRINT))
        assertEquals("the print screen reads it now", listOf("Bank.pdf"), left())
        model.done(print)
        rule.until { left().isEmpty() }
        model.set(model.options.value.copy(format = Format.TEXT))
        assertNotNull(start(ShareTarget.SAVE))
        assertEquals("only what is to be saved", listOf("Bank.txt"), left())
        model.saveTo(null)
        rule.until { left().isEmpty() }
    }

    @Test
    fun aBigPhotoIsHalvedWhileItIsRead() {
        show(outside("Wide.png") { plain(it, 8000, 4000) })
        tap("Compress")
        tap("Light")
        send("Mail")
        assertEquals("not 0.8 of 8000, for which all of it would be in memory", 4000 to 2000, sizeOf(files(sent()).single()))
    }

    private fun sizeOf(file: File) = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }.let { it.outWidth to it.outHeight }

    @Test
    fun aLongScreenshotKeepsItsWidth() {
        show(outside("Long.png") { plain(it, 1080, 9000) })
        choose("JPG")
        send("Mail")
        assertEquals(1080 to 9000, sizeOf(files(sent()).single()))
        tap("Compress")
        tap("Light")
        send("Mail")
        assertEquals(864 to 7200, sizeOf(files(sent()).single()))
    }

    @Test
    fun aPdfThatCantGetSmallerIsSentAsItIsAndStopsNoOther() {
        tools.smallest = setOf("Letter")
        val letter = doc("Letter")
        val photos = doc("Photos")
        show(library.uriOf(letter), library.uriOf(photos))
        tap("Compress")
        send("Mail")
        val out = files(sent())
        assertEquals(listOf("Letter.pdf", "Photos.pdf"), out.map { it.name })
        assertEquals(listOf(true, false), listOf(letter, photos).zip(out) { d, f -> library.fileOf(d).length() == f.length() })
        rule.onNodeWithText("Letter can't get any smaller, so it was left as it is.").assertIsDisplayed()
        rule.shot("share-not-smaller")
    }

    @Test
    fun whatAConvertedFileLacksIsSaid() {
        tools.notes = listOf("Page 2 couldn't be read and is missing.")
        show(library.uriOf(doc("Letter")), library.uriOf(doc("Photos")))
        choose("Text")
        send("Mail")
        rule.onNodeWithText("“Letter”: Page 2 couldn't be read and is missing. “Photos”: Page 2 couldn't be read and is missing.").assertIsDisplayed()
    }

    @Test
    fun theRealToolsWorkTogether() {
        ShareTools.current = object : ShareTools {}
        val letter = doc("Letter")
        show(library.uriOf(letter), outside("Photo.png") { picture(it, 400, 300) })
        choose("PDF")
        tap("Compress")
        tap("Create ZIP archive")
        rule.runOnIdle { model.set(model.options.value.copy(password = "abc")) }
        send("Mail")
        val zip = ZipFile(files(sent()).single(), "abc".toCharArray())
        assertEquals(listOf("Letter.pdf", "Photo.pdf"), zip.fileHeaders.map { it.fileName })
        assertTrue(zip.fileHeaders.all { it.isEncrypted })
        val to = File(app.filesDir, "unpacked").also { zip.extractAll(it.path) }
        assertEquals(listOf(1, 1), to.listFiles()!!.map { f -> PDDocument.load(f).use { it.numberOfPages } })
    }

    @Test
    fun aPdfAmongOtherFilesIsConvertedAndTheyGoAsTheyAre() {
        val word = outside("Notes.docx") { it.writeText("not opened at all") }
        show(library.uriOf(doc("Scan", 2)), word)
        chip("PDF").assertIsSelected()
        rule.onNodeWithText("For PDFs and pictures. The other files are sent as they are.").assertExists()
        rule.shot("share-mixed")
        choose("JPG")
        send("Mail")
        val i = sent()
        assertEquals(listOf("Scan_1.jpg", "Scan_2.jpg", "Notes.docx"), files(i).map { it.name })
        assertEquals("not opened at all", files(i).last().readText())
        assertEquals("*/*", i.type)
        assertEquals(listOf("pdf to JPG"), tools.asked)
    }

    /** The print screen asks Library.isPrivate, and keeps nothing of such a file. */
    @Test
    fun whatIsMadeForPrintingIsAsPrivateAsItsDocuments() {
        val open = doc("Open")
        val locked = doc("With a PIN")
        runBlocking { library.update(locked.id) { it.copy(lock = ItemLock("hash", false)) } }
        val model = ShareModel(app)
        fun printed(vararg files: Uri): Boolean {
            model.open(files.toList(), null)
            rule.until { model.work.value == null }
            model.start(ShareTarget.PRINT)
            rule.until { model.locked.value != null || model.work.value == null }
            if (model.locked.value != null) model.unlock("1234")
            rule.until { model.work.value == null }
            return library.isPrivate(model.made.value!!.files.map(Uri::fromFile)).also { model.taken() }
        }
        assertFalse(printed(library.uriOf(open), library.uriOf(doc("Other"))))
        assertTrue("one of two put together", printed(library.uriOf(open), library.uriOf(locked)))
        assertTrue("opened with its password", printed(locked("Bank.pdf")))
    }

    @Test
    fun paperIsCountedOnceForEachFileThatLeaves() {
        fun pages() = Eco.state(app).pages
        show(library.uriOf(doc("A", 3)))
        send("Mail")
        rule.until { pages() == 3 }
        send("Save to…")
        rule.runOnIdle { model.saveTo(phone("New.pdf", null)) }
        done()
        rule.until { pages() == 6 }
        choose("JPG")
        send("Save to Gallery")
        rule.until { pages() == 9 }
        // Android's share sheet: only once an app was chosen in it.
        choose("PDF")
        send("More")
        val sheet = sent().let { if (it.action == Intent.ACTION_CHOOSER) it else sent() }
        assertEquals(Intent.ACTION_CHOOSER, sheet.action)
        assertEquals(9, pages())
        chosenInAndroidsSheet()
        rule.until { pages() == 12 }
        // A full phone leaves nothing, so nothing left.
        choose("JPG")
        media.refuses = "A_2.jpg"
        send("Save to Gallery")
        assertNotNull(model.message.value)
        rule.onNodeWithContentDescription("Print").performClick()
        done()
        assertEquals("nor does paper save paper", 12, pages())
    }

    /** The documents count, not the files made of them: a ZIP has no pages, and a text is one. */
    @Test
    fun aDocumentCountsWithAllItsPagesInWhateverFormItLeaves() {
        fun pages() = Eco.state(app).pages
        show(library.uriOf(doc("A", 3)), library.uriOf(doc("B", 2)))
        val zip = ShareOptions(Format.PDF, zip = true)
        for ((i, form) in listOf(ShareOptions(Format.TEXT), ShareOptions(Format.PDF, password = "abc"), zip).withIndex()) {
            rule.runOnIdle { model.set(form) }
            send("Mail")
            rule.until { pages() > 5 * i }
            assertEquals("${form.format}, in a ZIP: ${form.zip}", 5 * (i + 1), pages())
        }
        send("Save to…")
        rule.runOnIdle { model.saveTo(phone("New.zip", null)) }
        done()
        rule.until { pages() == 20 }
        send("More")
        assertEquals("no app was chosen yet", 20, pages())
        val told = PendingIntent.getBroadcast(app, 0, Intent(app, ShareChosen::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE)
        ShareChosen().onReceive(app, Intent(shadowOf(told).savedIntent).putExtra(Intent.EXTRA_CHOSEN_COMPONENT, mail))
        rule.until { pages() == 25 }
    }

    @Test
    fun theFilesTellHowManyPagesALockedPdfHas() {
        val model = ShareModel(app)
        fun pages(form: Format): Int {
            model.set(ShareOptions(form))
            model.start(ShareTarget.APP, mail)
            rule.until { model.locked.value != null || model.work.value == null }
            if (model.locked.value != null) model.unlock("1234")
            rule.until { model.work.value == null }
            return checkNotNull(model.made.value) { "${model.message.value}" }.pages.also { model.taken() }
        }
        model.open(listOf(locked("Bank.pdf")), null)
        rule.until { model.work.value == null }
        assertEquals("as it is, nobody knows", 1, pages(Format.PDF))
        assertEquals(2, pages(Format.JPG))
    }

    @Test
    fun aScanThatGetsItsNameMeanwhileIsSentUnderIt() {
        val scan = doc("Scan 22 Dec")
        val old = library.uriOf(scan)
        show(old)
        runBlocking { library.update(scan.id) { it.copy(name = "Rental contract") } }
        rule.until { model.rules.value.items.single().title == "Rental contract" }
        send("Mail")
        assertEquals("Rental contract.pdf", files(sent()).single().name)
        // Opened with the address it had before.
        rule.runOnIdle { model.open(listOf(old), null) }
        done()
        assertEquals(scan.id, model.rules.value.items.single().doc)
        // And while its file is being made.
        choose("Text")
        tools.before = { library.update(scan.id) { it.copy(name = "Lease") } }
        send("Mail")
        assertNull(model.message.value)
        assertEquals("Rental contract.txt", files(sent()).single().name)
        choose("PDF")
        send("Mail")
        assertNull(model.message.value)
        assertEquals("Lease.pdf", generateSequence { shadowOf(rule.activity).nextStartedActivity }.last().let(::files).single().name)
    }

    @Test
    fun aDocumentRenamedWhileAnotherIsMadeIsStillFound() {
        val picture = outside("Photo.png") { picture(it) }
        val scan = doc("Scan 22 Dec")
        show(picture)
        var names = 0
        // After it: not read yet. Before it: read later, when all are copied, packed or put together.
        for (files in listOf(listOf(picture, library.uriOf(scan)), listOf(library.uriOf(scan), picture))) for (zip in listOf(false, true)) for (target in listOf(ShareTarget.APP, ShareTarget.PRINT)) {
            tools.before = {}
            rule.runOnIdle { model.open(files, null) }
            done()
            rule.runOnIdle { model.set(ShareOptions(Format.PDF, zip = zip)) }
            tools.before = { library.update(scan.id) { it.copy(name = "Name ${++names}") } }
            rule.runOnIdle { model.start(target, mail) }
            done()
            assertNull("$target, ZIP $zip, picture first: ${files[0] == picture}", model.message.value)
        }
        assertEquals(8, names)
        assertEquals(4, printed.size)
    }

    @Test
    fun aFolderAndADocumentInItAreSentOnce() {
        val folder = runBlocking { library.addFolder("Bills") }
        val inside = doc("May", folder = folder.id)
        show(library.uriOf(folder), library.uriOf(inside))
        assertEquals(listOf("May"), model.rules.value.items.map { it.title })
    }

    @Test
    fun androidsOwnPrintServiceIsNotAmongTheApps() {
        val prints = ComponentName("com.android.bips", "com.android.bips.ImagePrintActivity")
        installed(prints, "Default Print Service")
        assertEquals(listOf("Chat", "Mail"), ShareApps.find(app, "application/pdf", false).map { it.label })
        show(library.uriOf(doc("A")))
        send("More")
        assertTrue(prints in sent().getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!)
    }

    @Test
    fun manyFilesThatCantBeOpenedAreCounted() {
        val gone = (1..20).map { Uri.fromFile(File(app.filesDir, "Gone $it.pdf")) }
        show(library.uriOf(doc("Here")), *gone.toTypedArray())
        assertEquals("Gone 1, Gone 2, Gone 3 and 17 more can't be opened, and may have been moved or deleted.", model.message.value)
        rule.onNodeWithText("Send file").assertIsDisplayed()
        rule.shot("share-unread")
    }

    @Test
    fun anAppFromBeforeIsOfferedForOtherFilesToo() {
        Recents.add(app, Recent("DOCX", ShareTarget.APP, mail))
        Recents.add(app, Recent("PDF", ShareTarget.APP, mail))
        show(outside("Tune.mp3") { it.writeText("la") })
        rule.until { rule.onAllNodesWithText("Mail").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText("Mail").assertCountEquals(1)
        tap("Mail")
        done()
        assertEquals("Tune.mp3", files(sent()).single().name)
    }

    @Test
    fun aFailureIsSeenFromTheEndOfTheScreenAndTooManyFilesAreExplained() {
        // As Android fails when the addresses are more than 1 MB.
        refuse = RuntimeException("Failure from system", TransactionTooLargeException())
        for (t in listOf(ShareTarget.COPY, ShareTarget.PRINT)) Recents.add(app, Recent("Text", t))
        Recents.add(app, Recent("PDF", ShareTarget.APP, mail))
        show(library.uriOf(doc("A")))
        rule.until { rule.onAllNodesWithText("Mail").fetchSemanticsNodes().isNotEmpty() }
        tap("Mail")
        done()
        val text = "These are too many files for Android to hand over. Turn on Create ZIP archive to send them as one."
        rule.until { model.message.value == text }
        rule.waitForIdle()
        rule.onNodeWithText(text).assertIsDisplayed()
        rule.shot("share-message")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xhdpi", fontScale = 2f)
    fun largeTextWithMostOfWhatCanBeSaid() {
        Recents.add(app, Recent("ZIP with Text", ShareTarget.APP, mail))
        show(locked("Bank.pdf"), dark = true)
        rule.runOnIdle { model.set(model.options.value.copy(format = Format.TEXT)) }
        rule.onNodeWithText("New file has no password").performScrollTo()
        rule.shot("share-large-opened")
        rule.until { rule.onAllNodesWithText("Mail").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Mail").performScrollTo()
        rule.shot("share-large-recent")
    }

    private fun wide(name: String) {
        Recents.add(app, Recent("PDF", ShareTarget.APP, mail))
        show(library.uriOf(doc("Contract", 3) { it.copy(scanned = true) }))
        tap("Compress")
        rule.until { rule.onAllNodesWithText("Mail").fetchSemanticsNodes().isNotEmpty() && model.guess.value != null }
        rule.runOnIdle { model.say("This page can't be read.") }
        rule.shot("share-$name")
        rule.onNodeWithText("Send file").performClick()
        rule.until { rule.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("share-targets-$name")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun unfoldedAndTurned() = wide("932x704")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun unfolded() = wide("704x932")
}
