package app.printjet.imports

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.DocState
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.ui.AddButton
import app.printjet.ui.ImportScreen
import app.printjet.ui.PdfAppSetting
import app.printjet.ui.PickScreen
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.PrintScreen
import app.printjet.ui.Shortcut
import app.printjet.ui.Tool
import app.printjet.ui.ToolHost
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The way of a file from another app, or from the +, through the questions to the opened document; and back out. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ImportScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library get() = Library.of(app)
    private val importer get() = Importer.of(app)
    private lateinit var other: OtherApp
    private lateinit var model: AppModel

    private var dark by mutableStateOf(false)
    private var large by mutableStateOf(1f)
    private var inUse by mutableStateOf<Tool?>(null)
    private val opened = mutableListOf<String>()
    private val host = ToolHost(
        back = {}, print = {}, open = { tool, files -> opened += "$tool ${files.map { it.lastPathSegment }}" },
        start = { s: Shortcut, files -> opened += "$s ${files.map { it.lastPathSegment }}" }, show = { id -> opened += "show ${library.tree[id]?.fileName}" }
    )

    @Before
    fun setUp() {
        PdfTools.init(app)
        other = OtherApp.start()
        model = AppModel(app)
        importer.cancel()
        runBlocking { library.delete(library.docs.value.map { it.id }) }
    }

    @After
    fun tearDown() = importer.cancel()

    private fun show(importer: Importer = this.importer, content: @Composable () -> Unit = {}) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, large)) {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize()) { content() }
                ImportScreen(model, host, inUse, importer)
            }
        }
    }

    private fun there(text: String) = rule.until { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun tap(text: String) {
        there(text)
        rule.onNodeWithText(text).performClick()
    }

    /** As it looks, dark, and with the largest letters (dialogs take those only from the phone: @Config(fontScale = 2f)). */
    private fun shots(name: String) {
        rule.shot("import-$name")
        dark = true
        rule.shot("import-$name-dark")
        dark = false
        large = 2f
        rule.shot("import-$name-200")
        large = 1f
        rule.waitForIdle()
    }

    private fun pdf(text: String) = PDDocument().use { d ->
        val page = PDPage().also(d::addPage)
        PDPageContentStream(d, page).use { s -> s.beginText(); s.setFont(PDType1Font.HELVETICA_BOLD, 40f); s.newLineAtOffset(72f, 650f); s.showText(text); s.endText() }
        ByteArrayOutputStream().also { d.save(it) }.toByteArray()
    }

    private fun send(entry: Entry, vararg files: Uri) = model.openIntent(
        Intent(if (files.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setComponent(ComponentName(app.packageName, entry.className)).setType("*/*").apply {
            if (files.size == 1) putExtra(Intent.EXTRA_STREAM, files[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.toList()))
        }
    )

    @Test
    fun aSharedFileIsKeptAfterTheQuestionAndOpens() {
        show()
        assertTrue(send(Entry.SAVE, other.give("Holiday plan.pdf", pdf("Plan"))))
        there("Add to My files?")
        shots("question")
        assertTrue(library.docs.value.isEmpty())
        tap("Add")
        rule.until { opened.isNotEmpty() }
        assertEquals(listOf("show Holiday plan.pdf"), opened)
        assertNull("the print screen stays as it was", model.document.value)
    }

    @Test
    fun manyFilesAreNamedAndCountedInTheQuestion() {
        show()
        send(Entry.SAVE, *Array(8) { other.give("Photo from the summer trip to the lake number ${it + 1}.jpg", picture()) })
        there("Add 8 files to My files?")
        there("and 3 more")
        shots("question-many")
        tap("Cancel")
        rule.until { importer.step.value == null }
        assertTrue(library.docs.value.isEmpty())
    }

    @Test
    fun theChosenToolOpensWithTheFile() {
        show()
        send(Entry.SIGN, other.give("Contract.pdf", pdf("Contract")))
        tap("Add")
        rule.until { opened.size == 2 }
        assertEquals(listOf("show Contract.pdf", "SIGN [Contract.pdf]"), opened)
    }

    @Test
    fun aToolInUseIsNotClosedWithoutAsking() {
        inUse = Tool.MERGE
        show()
        send(Entry.SAVE, other.give("Contract.pdf", pdf("Contract")))
        tap("Add")
        there("Added to My files")
        shots("later")
        assertTrue(opened.isEmpty())
        tap("Later")
        assertTrue(opened.isEmpty())
        assertEquals(1, library.docs.value.size)
    }

    // The question for a password is in ImportPasswordTest.

    @Test
    fun aDocumentReadyToPrintIsNotClosedWithoutAsking() {
        show()
        model.openIntent(Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, other.give("Tickets.pdf", pdf("Tickets"))))
        rule.until { model.document.value is DocState.Ready }
        send(Entry.SAVE, other.give("Contract.pdf", pdf("Contract")))
        tap("Add")
        there("Added to My files")
        shots("later-print")
        assertTrue(opened.isEmpty())
        tap("Open")
        assertEquals(listOf("show Contract.pdf"), opened)
    }

    @Test
    fun givingUpGoesBackToTheOtherAppIfPrintJetWasOnlyOpenedForThat() {
        var left = 0
        rule.setContent { PrintJetTheme { ImportScreen(model, host, inUse, onNothing = { left++ }) } }
        fun giveUp() {
            send(Entry.SAVE, other.give("Contract.pdf", pdf("Contract")))
            tap("Cancel")
            rule.waitForIdle()
        }
        giveUp()
        assertEquals("PrintJet was open before", 0, left)
        model.isOnlyForImport = true
        giveUp()
        assertEquals(1, left)
        // Something has been opened since: this is PrintJet now.
        send(Entry.SAVE, other.give("Letter.pdf", pdf("Letter")))
        tap("Add")
        rule.until { opened.isNotEmpty() }
        giveUp()
        assertEquals(1, left)
    }

    @Test
    fun aLongImportFromThePlusAsksForNotificationsOnce() {
        model.notificationsAsked = false
        show()
        importer.start(Incoming(List(10) { other.give("Note $it.txt", "a".toByteArray()) }))
        rule.until { opened.isNotEmpty() }
        assertTrue(model.notificationsAsked)
    }

    @Test
    fun severalDamagedFilesAreSaidInOneSentence() {
        show()
        importer.start(Incoming(listOf(other.give("One.jpg", picture().copyOf(40)), other.give("Two.jpg", picture().copyOf(40)))))
        there("Nothing has been added yet. PrintJet can keep them as they are, but may not be able to show them.")
    }

    @Test
    fun aDamagedFileIsSaidAndTheOthersCanStillCome() {
        show()
        importer.start(Incoming(listOf(other.give("Old photo.jpg", picture().copyOf(40)), other.give("Letter.pdf", pdf("Hello")))))
        there("This file can't be opened")
        shots("doubt")
        tap("Add the others only")
        rule.until { opened.isNotEmpty() }
        assertEquals(listOf("show Letter.pdf"), opened)
    }

    @Test
    fun aSlowImportShowsItsProgressAndCanBeStopped() {
        other.slow = CountDownLatch(1)
        show()
        importer.start(Incoming(listOf(other.give("A.txt", "a".toByteArray()), other.give("B.txt", "b".toByteArray()))))
        there("Adding file 1 of 2")
        shots("working")
        tap("Cancel")
        there("Stop adding?")
        shots("stop")
        tap("Keep adding")
        there("Adding file 1 of 2")
        tap("Cancel")
        tap("Stop")
        other.slow.countDown()
        rule.until { importer.step.value == null }
        assertTrue(library.docs.value.isEmpty() && opened.isEmpty())
    }

    @Test
    fun aFullPhoneGoesOnOnceThereIsSpace() {
        var free = 0L
        val full = Importer(app, library) { free }
        show(importer = full)
        full.start(Incoming(listOf(other.give("A.txt", "a".toByteArray()))))
        there("Not enough space")
        shots("no-room")
        tap("Free up space")
        assertEquals(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, shadowOf(rule.activity).nextStartedActivity.action)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        free = Long.MAX_VALUE
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.until { opened.isNotEmpty() }
        assertEquals(listOf("show A.txt"), opened)
    }

    @Test
    fun theFirstWordFileOffersAPdfOnce() {
        app.getSharedPreferences("printjet-import", 0).edit().clear().commit()
        show()
        val word = zip("word/document.xml" to "<x/>")
        importer.start(Incoming(listOf(other.give("Letter.docx", word))))
        there("Convert to PDF?")
        shots("word")
        tap("Convert")
        rule.until { opened.size == 2 }
        assertEquals("TO_PDF [Letter.docx]", opened[1])
        importer.start(Incoming(listOf(other.give("Next.docx", word))))
        rule.until { opened.size == 3 }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithText("Convert to PDF?").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun thePlusOffersItsSources() {
        show { Box(Modifier.fillMaxSize()) { AddButton(host, Modifier.align(Alignment.BottomEnd).padding(16.dp)) } }
        rule.onNodeWithContentDescription("Add to My files").performClick()
        there("From other apps")
        shots("plus")
        tap("From other apps")
        there("Choose Save in PrintJet")
        shots("plus-help")
        tap("Camera")
        assertEquals(listOf("DOC_SCAN []"), opened)
        rule.waitForIdle()

        // Photos: Android's picker.
        rule.onNodeWithContentDescription("Add to My files").performClick()
        tap("Files")
        rule.waitForIdle()
        val picker = shadowOf(rule.activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
        assertTrue(picker.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertTrue("nothing without a file", picker.intent.hasCategory(Intent.CATEGORY_OPENABLE))
    }

    @Test
    fun theCameraOfThePlusIsForTheOpenFolder() {
        val scans = mutableListOf<String?>()
        val files = ToolHost(back = {}, print = {}, scanInto = { scans += it })
        var folder by mutableStateOf<String?>("bills")
        show { Box(Modifier.fillMaxSize()) { AddButton(files, folder = folder) } }
        fun camera() {
            rule.onNodeWithContentDescription("Add to My files").performClick()
            tap("Camera")
            rule.waitForIdle()
        }
        camera()
        folder = null
        camera()
        assertEquals(listOf("bills", null), scans)
    }

    @Test
    fun anOpenDocumentCanBeKeptFromThePrintScreen() {
        show { val s by model.document.collectAsState(); s?.let { PrintScreen(model, it, onBack = {}, onPrinters = {}) } }
        model.openIntent(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(other.give("a.jpg", picture(Color.RED)), other.give("b.jpg", picture(Color.BLUE)))))
        rule.until { model.document.value is DocState.Ready }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Save in My files").assertIsEnabled()
        shots("keep")
        rule.onNodeWithContentDescription("Save in My files").performClick()
        rule.until { library.docs.value.size == 1 }
        val doc = library.docs.value.single()
        assertEquals(2, doc.pages)
        assertTrue(doc.scanned)
        rule.waitForIdle()
        rule.until { runCatching { rule.onNodeWithContentDescription("Saved in My files").assertIsNotEnabled() }.isSuccess }
        assertTrue("still open for printing", model.document.value is DocState.Ready)
    }

    @Test
    fun keepingGoesOnWhenThePrintScreenIsClosed() {
        val photos = arrayListOf(other.give("a.jpg", picture(Color.RED)), other.give("b.jpg", picture(Color.BLUE)))
        model.openIntent(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, photos))
        rule.until { model.document.value is DocState.Ready }
        val doc = (model.document.value as DocState.Ready).doc
        rule.runOnUiThread {
            model.keep(doc)
            model.keep(doc)
            model.closeDocument()
        }
        rule.until { model.keeping.value.isEmpty() }
        assertEquals("once, whole", listOf(2), library.docs.value.map { it.pages })
    }

    @Test
    fun aDocumentFromMyFilesIsThereAlready() {
        val doc = runBlocking { library.add(File(app.filesDir, "Letter.pdf").apply { writeBytes(pdf("Letter")) }) }
        show { val s by model.document.collectAsState(); s?.let { PrintScreen(model, it, onBack = {}, onPrinters = {}) } }
        model.open(listOf(library.uriOf(doc)))
        rule.until { rule.onAllNodesWithContentDescription("Saved in My files").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Saved in My files").assertIsNotEnabled()
    }

    @Test
    fun aDocumentShownLargeIsNotShownAgainAfterARestart() {
        runBlocking { library.add(File(app.filesDir, "Diary.pdf").apply { writeBytes(pdf("Diary")) }) }
        val restart = StateRestorationTester(rule)
        restart.setContent { PrintJetTheme { PickScreen(fits = { true }, several = false, onCancel = {}, onFiles = {}) } }
        rule.until { rule.onAllNodesWithContentDescription("Look at Diary").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Look at Diary").performClick()
        there("Use this file")
        // It may have a PIN, which was entered before.
        restart.emulateSavedInstanceStateRestore()
        there("Choose a file")
        assertTrue(rule.onAllNodesWithText("Use this file").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun anotherAppTakesAFileAndSeesNoMoreThanItAskedFor() {
        runBlocking {
            fun file(name: String, bytes: ByteArray) = File(app.filesDir, name).apply { writeBytes(bytes) }
            library.add(file("Rental contract with the city office.pdf", pdf("Contract")))
            library.add(file("Invoice.pdf", pdf("Invoice")))
            library.add(file("Cat.jpg", picture(Color.rgb(200, 120, 40), 300, 200)))
            library.add(file("Hidden.pdf", pdf("Secret")), folder = Library.SAFE)
            val gone = library.add(file("Gone.pdf", pdf("Gone")))
            library.bin(listOf(gone.id))
            val locked = library.addFolder("Private papers")
            library.update(locked.id) { it.copy(lock = ItemLock("x", false)) }
            library.add(file("Diary.pdf", pdf("Diary")), folder = locked.id)
        }
        var given: List<File>? = null
        var types by mutableStateOf(listOf("*/*"))
        show { PickScreen(fits = { PickActivity.fits(it, types) }, several = false, onCancel = {}, onFiles = { given = it }) }
        there("Invoice")
        there("Private papers")
        for (hidden in listOf("Hidden", "Gone", "Diary")) assertTrue(hidden, rule.onAllNodesWithText(hidden).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithText("Use").assertIsNotEnabled()
        rule.onNodeWithText("Invoice").performClick()
        Thread.sleep(800)
        shots("pick")
        rule.onNodeWithContentDescription("Look at Invoice").performClick()
        there("Use this file")
        Thread.sleep(500)
        shots("pick-large")
        tap("Use this file")
        rule.until { given != null }
        assertEquals("Invoice.pdf", given!!.single().name)

        val answer = PickActivity.answer(app, given!!)
        assertEquals("content", answer.data?.scheme)
        assertEquals("only to read", Intent.FLAG_GRANT_READ_URI_PERMISSION, answer.flags)
        assertTrue("a copy, not the file in My files", given!!.single().path.startsWith(File(app.cacheDir, "picked").path))
    }

    @Test
    fun theKindTheOtherAppWants() {
        fun wanted(i: Intent) = PickActivity.wanted(i)
        assertEquals(listOf("image/*"), wanted(Intent().setType("image/*")))
        assertEquals(listOf("application/pdf", "image/png"), wanted(Intent().setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "image/png"))))
        val cat = runBlocking { library.add(File(app.filesDir, "Cat.jpg").apply { writeBytes(picture()) }) }
        assertTrue(PickActivity.fits(cat, listOf("image/*")) && PickActivity.fits(cat, listOf("*/*")))
        assertTrue(!PickActivity.fits(cat, listOf("application/pdf")))
    }

    @Test
    fun settingsSayWhichAppOpensPdfsAndHowToChangeIt() {
        val reader = ComponentName("org.example.reader", "org.example.reader.Main")
        shadowOf(app.packageManager).apply {
            addActivityIfNotPresent(reader)
            addIntentFilterForActivity(reader, IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("content")
                addDataType("application/pdf")
                priority = 100
            })
            getInternalMutablePackageInfo(reader.packageName).applicationInfo!!.nonLocalizedLabel = "Reader"
        }
        assertEquals(PdfApp.Other("Reader", reader.packageName), PdfApp.now(app))
        show { Column { PdfAppSetting() } }
        there("Reader opens them now.")
        shots("setting")
        tap("Open PDFs with PrintJet")
        there("Continue")
        shots("setting-dialog")
        tap("Continue")
        rule.waitForIdle()
        val settings = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settings.action)
        assertEquals("package:org.example.reader", settings.dataString)
    }

    @Test
    fun theEmptyPageForAndroidsQuestionIsNotOpened() {
        val question = PdfApp.question(app)
        assertEquals(false, model.openIntent(question.setComponent(ComponentName(app.packageName, Entry.PRINT.className))))
        assertNull(model.document.value)
        assertEquals(false, model.openIntent(question.setComponent(ComponentName(app.packageName, Entry.SAVE.className))))
        assertNull(importer.step.value)
    }
}
