package app.printjet.convert

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.FakeClaude
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.office.OfficeFile
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.ui.ConvertNotice
import app.printjet.ui.ConvertScreen
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.Shortcut
import app.printjet.ui.ToolHost
import app.printjet.until
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Convert screen, from the choice of a file to its result. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ConvertScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val model by lazy { ConvertModel(app) }
    private val latch = CountDownLatch(1)
    private var shown: String? = null

    @Before
    fun setUp() {
        PdfTools.init(app)
        Conversions.cancel()
        Conversions.seen(app)
        app.getSharedPreferences("printjet-convert", 0).edit().putBoolean("asked", true).commit()
        Converters.office = { _, _, to -> runInterruptible { latch.await(20, TimeUnit.SECONDS) }; Samples.report(to) }
    }

    @After
    fun after() {
        latch.countDown()
        Conversions.cancel()
        rule.until { Conversions.atRest }
        Conversions.seen(app)
        Converters.office = OfficeFile::toPdf
    }

    private fun show(dark: Boolean = false, text: Float = 1f) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, text)) {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val host = ToolHost(back = {}, print = {}, show = { shown = it })
                    ConvertScreen(model, host)
                    ConvertNotice(host)
                }
            }
        }
    }

    private fun load(file: File, shortcut: Shortcut? = null) = load(listOf(Uri.fromFile(file)), shortcut)
    private fun load(files: List<Uri>, shortcut: Shortcut? = null) {
        rule.runOnUiThread { model.open(files, shortcut) }
        rule.until { !model.opening }
    }

    private fun report() = Samples.report(File(tmp.root, "Meeting report.pdf"))
    private fun letter() = File(tmp.root, "Letter to the club.docx").apply { writeText("x") }
    private fun has(text: String, part: Boolean = false) = rule.onAllNodesWithText(text, substring = part).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun format(text: String) = rule.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun types(): Set<String> = shadowOf(rule.activity).nextStartedActivityForResult.intent.getStringArrayExtra("android.intent.extra.MIME_TYPES")!!.toSet()

    @Test
    fun fromAFileToItsResult() {
        show()
        rule.waitForIdle()
        val some = Kind.PDF.mimes + Kind.WORD.mimes + Kind.PICTURE.mimes
        assertTrue("without a tap", types().containsAll(some))
        rule.shot("convert-empty")
        tap("Choose a file")
        rule.waitForIdle()
        assertTrue(types().containsAll(some))
        load(report())
        assertTrue(has("PDF · 2 pages"))
        for (f in listOf("JPG", "Word", "Excel", "Text", "PowerPoint")) rule.onNode(hasText(f) and hasClickAction()).assertHeightIsAtLeast(48.dp)
        assertFalse("not what it is already", has("Looks the same everywhere"))
        assertTrue(has("A picture of each page, together in a ZIP"))
        rule.shot("convert-formats")
        format("Excel")
        rule.until { has("File converted") }
        assertTrue(has("PDF to XLSX"))
        rule.shot("convert-done")
        tap("Open file")
        rule.waitForIdle()
        assertEquals("Meeting report.xlsx", Library.of(app).tree[shown!!]!!.fileName)
        assertFalse(has("File converted"))
    }

    @Test
    fun aTileAsksForAFittingFileAndStartsAtOnce() {
        rule.runOnUiThread { model.open(emptyList(), Shortcut.TO_WORD) }
        show()
        rule.waitForIdle()
        assertEquals((Kind.PDF.mimes + Kind.PICTURE.mimes).toSet(), types())
        assertNull("only once", shadowOf(rule.activity).nextStartedActivityForResult)
        assertTrue(has("Convert to Word") && has("It becomes a Word file. Your file stays as it is."))
        rule.shot("convert-tile")
        rule.runOnUiThread { model.load(listOf(Uri.fromFile(report()))) }
        rule.until { has("File converted") }
        assertTrue(has("PDF to DOCX"))
        tap("Skip")
        rule.waitForIdle()
        assertNull(shown)
        // A file that can't become what the tile says.
        load(letter(), Shortcut.TO_EXCEL)
        assertTrue(has("Letter to the club can't become Excel. Choose another format."))
        rule.shot("convert-cant")
    }

    @Test
    fun theResultSaysWhatItLacks() {
        Converters.office = { _, _, to -> Samples.report(to); listOf("Charts and pictures in sheets are left out.") }
        show(dark = true, text = 1.5f)
        load(letter())
        format("PDF")
        rule.until { has("File converted") }
        assertTrue(has("Charts and pictures in sheets are left out."))
        rule.shot("convert-done-notes")
    }

    @Test
    fun onlyOneAtATime() {
        show()
        load(letter())
        format("PDF")
        rule.waitForIdle()
        assertTrue(has("Converting Letter to the club") && has("DOCX to PDF") && has("It goes on while PrintJet is open."))
        rule.shot("convert-running")
        load(report())
        format("Text")
        rule.waitForIdle()
        assertTrue(has("Still converting"))
        rule.shot("convert-still")
        tap("Continue current")
        rule.waitForIdle()
        assertTrue(Conversions.running && Conversions.state.value!!.name == "Letter to the club")
        format("Text")
        rule.waitForIdle()
        tap("Stop it, convert new")
        latch.countDown()
        rule.until { has("File converted") }
        assertTrue(has("PDF to TXT"))
        assertFalse(has("Still converting"))
    }

    @Test
    fun cancelAndFailure() {
        show()
        load(letter())
        format("PDF")
        rule.waitForIdle()
        tap("Cancel")
        rule.waitForIdle()
        assertFalse(has("Converting Letter to the club"))
        assertTrue("the file is still chosen", has("Letter to the club"))
        Converters.office = { _, _, _ -> error("This Word file has a password.") }
        format("JPG")
        rule.until { has("Letter to the club wasn't converted") }
        assertTrue(has("This Word file has a password."))
        rule.shot("convert-failed")
        tap("OK")
    }

    @Test
    fun aLockedPdfAsksForItsPassword() {
        val locked = File(tmp.root, "Secret.pdf")
        PdfTools.protect(report(), locked, "1234")
        // Without the screen: a text field in a dialog never comes to rest in these tests.
        load(locked, Shortcut.TO_TEXT)
        assertFalse(model.locked!!.wrong)
        rule.runOnUiThread { model.unlock("4321") }
        rule.until { !model.opening }
        assertTrue(model.locked!!.wrong)
        rule.runOnUiThread { model.unlock("1234") }
        rule.until { !model.opening }
        assertNull(model.locked)
        val copy = model.sources.single()
        assertTrue(copy.hadPassword && copy.secret)
        show()
        rule.until { has("File converted") }
        assertTrue(has("PDF to TXT"))
    }

    @Test
    fun whatCantBeConvertedIsTold() {
        show()
        load(File(tmp.root, "Songs.zip").apply { writeText("x") })
        assertTrue(has("ZIP files can't be converted.") && has("Choose a file"))
        load(File(tmp.root, "Broken.pdf").apply { writeText("x") })
        assertTrue(has("Broken", part = true) && has("Choose a file"))
        load(listOf(Uri.fromFile(report()), Uri.fromFile(letter())))
        assertTrue(has("Only scans and pictures can be converted together. Choose one file at a time."))
    }

    @Test
    fun severalPicturesBecomeOneFile() {
        show()
        load(listOf("a.jpg", "b.jpg").map { Uri.fromFile(Samples.picture(File(tmp.root, it), 300, 400, "Page")) })
        assertTrue(has("a and 1 more") && has("One PDF with all pages"))
        rule.shot("convert-several")
        format("PDF")
        rule.until { has("File converted") }
        assertTrue(has("JPG to PDF"))
    }

    @Test
    fun withoutAiNothingIsSaidAboutIt() {
        show()
        load(report())
        assertFalse(has("Better layout with AI"))
    }

    @Test
    fun aiIsAChoiceForEachFile() = FakeClaude.Rule().let { r ->
        r.apply(object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                r.answers += """{"pages":["# Bill","Page two"]}"""
                show()
                load(report())
                val ai = rule.onNodeWithText("Better layout with AI").performScrollTo()
                ai.assertIsOff()
                assertTrue(has("For Word and Excel. The pages are sent to Anthropic, on the internet."))
                rule.shot("convert-ai")
                ai.performClick()
                format("Word")
                rule.until { has("File converted") }
                assertEquals(1, r.asked.size)
                tap("Skip")
                load(report())
                rule.onNodeWithText("Better layout with AI").performScrollTo().assertIsOff()
            }
        }, org.junit.runner.Description.EMPTY).evaluate()
    }

    /** An Office file doesn't say how many pages it has. */
    @Test
    fun severalPicturesAreAnnouncedAsAZip() {
        show()
        load(letter())
        assertTrue(has("A picture of each page; several come in a ZIP"))
        load(Samples.pdf(File(tmp.root, "Note.pdf"), { at(60f, 80f, "The next meeting is in March.") }))
        assertTrue(has("A picture of the page"))
    }

    @Test
    fun aiSaysThatItDoesNotKnowCorrections() = FakeClaude.Rule().let { r ->
        r.apply(object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                show()
                val library = Library.of(app)
                val doc = runBlocking(Dispatchers.IO) { library.add(report()).also { DocText.keep(library, it, listOf("Report", "Corrected")) } }
                load(listOf(library.uriOf(doc)))
                assertTrue(has("For Word and Excel. The pages are sent to Anthropic, on the internet. What you corrected in Get text isn't used."))
            }
        }, org.junit.runner.Description.EMPTY).evaluate()
    }

    @Test
    fun looksInTheDark() {
        show(dark = true)
        load(letter())
        format("PDF")
        rule.waitForIdle()
        rule.shot("convert-dark-running")
        latch.countDown()
        rule.until { has("File converted") }
        rule.shot("convert-dark-done")
        tap("Skip")
        load(report())
        rule.shot("convert-dark-formats")
    }

    private fun unfolded(name: String) {
        show()
        load(letter())
        format("PDF")
        rule.waitForIdle()
        rule.shot("convert-$name")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onAnUnfoldedFoldTurned() = unfolded("fold-wide")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun onAnUnfoldedFold() = unfolded("fold-tall")

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun bigTextOnASmallPhone() {
        show(text = 2f)
        load(letter())
        format("PDF")
        rule.waitForIdle()
        rule.shot("convert-big-running")
        load(report())
        rule.shot("convert-big-formats")
        format("PowerPoint")
        rule.waitForIdle()
        rule.shot("convert-big-still")
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun howFarItIsComesIntoViewAfterTheTap() {
        // Its pages wait, so that it is still at work. TestApp sets this anew for each test.
        val before = PdfPictures.opener
        PdfPictures.opener = { f -> latch.await(20, TimeUnit.SECONDS); before(f) }
        show(text = 2f)
        load(report())
        // The last format, far below the place where the progress stands.
        format("JPG")
        rule.until { Conversions.running }
        rule.waitForIdle()
        rule.onNodeWithText("Converting Meeting report").assertIsDisplayed()
        rule.shot("convert-big-into-view")
    }

    @Test
    fun onlyFilesThatCanBecomeItAreOffered() {
        val library = Library.of(app)
        fun add(name: String) = runBlocking { library.add(File(tmp.root, name).apply { writeText("x") }) }
        show()
        rule.waitForIdle()
        // What Convert asks for when it opens is seen in another test.
        types()
        // Nothing in My files can become it, so the phone's own chooser opens.
        add("Table.csv"); add("Page.html"); add("Draft.odt")
        rule.runOnUiThread { model.open(emptyList(), Shortcut.TO_PDF) }
        rule.waitForIdle()
        val pdf = types()
        assertTrue(pdf.toString(), pdf.containsAll(listOf("text/plain", "application/msword", "application/rtf", "image/*")))
        assertFalse(pdf.toString(), pdf.any { it in setOf("text/csv", "text/*", "text/html", "application/xml", "application/pdf") || "opendocument" in it })
        rule.runOnUiThread { model.open(emptyList(), Shortcut.TO_JPG) }
        rule.waitForIdle()
        assertFalse(types().any { it.startsWith("text/") || it == "application/rtf" })
        add("Notes.txt"); add("Old.rtf"); add("Plan.docx")
        rule.runOnUiThread { model.open(emptyList(), Shortcut.TO_PDF) }
        rule.waitForIdle()
        assertTrue(has("Notes") && has("Old") && has("Plan"))
        assertFalse(has("Table") || has("Page") || has("Draft"))
        rule.shot("convert-chooser")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
    }

    @Test
    fun aPasswordThatIsLostIsTold() {
        val locked = File(tmp.root, "Secret.pdf")
        PdfTools.protect(report(), locked, "1234")
        load(locked)
        rule.runOnUiThread { model.unlock("1234") }
        rule.until { !model.opening }
        show()
        assertTrue(has("New file has no password"))
        rule.shot("convert-password")
        load(report())
        assertFalse(has("New file has no password"))
    }
}
