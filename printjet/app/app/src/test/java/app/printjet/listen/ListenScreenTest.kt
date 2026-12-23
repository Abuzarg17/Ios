package app.printjet.listen

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.ui.ListenScreen
import app.printjet.ui.PageInView
import app.printjet.ui.PrintJetTheme
import app.printjet.ui.Tool
import app.printjet.ui.ToolHost
import app.printjet.ui.clock
import app.printjet.ui.rememberListen
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The reader: getting the text, reading by itself, following along, summaries, and what can go wrong. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ListenScreenTest {

    private val rule = screenRule<ComponentActivity>()
    private val voice = FakeVoice.Rule()
    private val ai = FakeClaude.Rule()

    // The voice first: the reader stops before it goes.
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(voice).around(ai).around(rule)

    private val app = ApplicationProvider.getApplicationContext<Application>()
    // Made here: Android's factory keeps the application of the first test in the process.
    private val model by lazy { ListenModel(app) }
    private val player get() = Player.of(app)
    private val now get() = player.now.value
    private var left = 0

    /** What the reader of pictures finds, page after page. */
    private var inPictures: (Int) -> String = { "Page read from a picture, number ${it + 1}." }
    private var pictures = 0

    init {
        DocText.reader = TextReader { picture, _ -> PageText(picture.width, picture.height, listOf(TextLine(inPictures(pictures++), 0f, 0f, 10f, 10f))) }
    }

    @After
    fun after() {
        DocText.reader = TextReader.MlKit
    }

    /** With documents in My files, open one first: without a file the reader asks for one at once. */
    private fun show(dark: Boolean = false, large: Float = 1f) = rule.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, large)) {
            PrintJetTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ListenScreen(model, ToolHost({ left++; model.close() }, {})) }
            }
        }
    }

    private fun open(file: File) {
        rule.runOnIdle { model.open(listOf(Uri.fromFile(file))) }
        rule.until { model.work.value == null }
    }

    /** [owner]: nothing is needed to open it, but its owner forbids copying from it. [unseen]: the text lies under a scan. */
    private fun pdf(name: String, pages: List<List<String>>, password: String? = null, owner: Boolean = false, unseen: Boolean = false): File {
        PdfTools.init(app)
        return File(app.filesDir, "$name.pdf").also { f ->
            PDDocument().use { d ->
                for (lines in pages) {
                    val page = PDPage().also(d::addPage)
                    if (lines.isNotEmpty()) PDPageContentStream(d, page).use { c ->
                        lines.forEachIndexed { i, line ->
                            c.beginText()
                            c.setFont(PDType1Font.HELVETICA, 12f)
                            if (unseen) c.setRenderingMode(RenderingMode.NEITHER)
                            c.newLineAtOffset(72f, 700f - i * 16)
                            c.showText(line)
                            c.endText()
                        }
                    }
                }
                password?.let { d.protect(StandardProtectionPolicy(it, it, AccessPermission())) }
                if (owner) d.protect(StandardProtectionPolicy("owner", "", AccessPermission().apply { setCanExtractContent(false); setCanExtractForAccessibility(false) }))
                d.save(f)
            }
        }
    }

    private val letter = listOf(
        "Rental agreement", "",
        "This agreement is made between the landlord and the tenant for the",
        "flat in Garden Street 12. The rent is 750 pounds a month, and it is",
        "due on the first day. The deposit is two months of rent.", "",
        "The tenant keeps the flat in good order. Small repairs up to 80 pounds",
        "are paid by the tenant; for larger ones the landlord is told at once.", "",
        "The agreement can be ended by both with three months of notice. The",
        "keys are given back on the last day, and the meters are read together."
    )

    private fun text(name: String, words: String) = File(app.filesDir, "$name.txt").apply { writeText(words) }

    private fun has(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aPdfIsReadByItselfAndShownWhileItReads() {
        show()
        rule.shot("listen-empty")
        open(pdf("Rental agreement", listOf(letter, letter)))
        assertEquals(Status.PLAYING, now!!.status)
        assertEquals("Rental agreement", voice.said.first())
        assertEquals("en", now!!.language.language)
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        rule.runOnIdle { voice.next(); voice.next(); voice.word(14) }
        rule.waitForIdle()
        rule.shot("listen-text")
        assertTrue(has("Page 1"))
        rule.onNodeWithContentDescription("Pause").performClick()
        assertEquals(Status.PAUSED, now!!.status)
        rule.onNodeWithContentDescription("Play").performClick()
        assertEquals(Status.PLAYING, now!!.status)

        rule.onNodeWithContentDescription("Show the pages").performClick()
        rule.until { rule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("listen-pages")
        // On to the second page: it comes into sight.
        rule.runOnIdle { while (now!!.let { it.script.sentences[it.script.sentenceAt(it.place)].page } == 0) voice.next() }
        rule.until { rule.onAllNodesWithContentDescription("Page 2").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, left)
        assertNull(now)
        assertTrue(voice.last.closed)
    }

    @Test
    fun aTapOnASentenceGoesThereAndTheSliderToo() {
        show()
        open(text("Notes", "The first sentence is here. The second one is this.\n\nAnother paragraph."))
        rule.onNodeWithText("Another paragraph.").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("Another paragraph.", voice.last.waiting.first().text)
        rule.onNodeWithContentDescription("Position").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        rule.waitForIdle()
        assertEquals(0, now!!.place)
        rule.onNodeWithContentDescription("Speed").performClick()
        rule.shot("listen-speed")
        rule.onNodeWithText("1.5×").performClick()
        assertEquals(1.5f, now!!.speed)
        rule.onNodeWithContentDescription("Forward 10 seconds").performClick()
        assertEquals(Status.ENDED, now!!.status)
        rule.onNodeWithContentDescription("Back 10 seconds").performClick()
        assertEquals(Status.PLAYING, now!!.status)
    }

    @Test
    fun onlyTheFirstTenPagesUntilAllAreAskedFor() {
        show()
        open(pdf("Long", (1..12).map { listOf("This is the text of page $it.") }))
        assertEquals(10, now!!.script.sentences.size)
        rule.onNodeWithText("Pages 1 to 10 of 12").assertIsDisplayed()
        rule.runOnIdle { repeat(3) { voice.next() } }
        rule.shot("listen-more")
        rule.onNodeWithText("Read all pages").performClick()
        rule.until { now!!.script.sentences.size == 12 }
        assertEquals("goes on where it was", "This is the text of page 4.", voice.last.waiting.first().text)
        rule.until { model.work.value == null }
        assertFalse(has("Pages 1 to 10"))
    }

    @Test
    fun onlyTheFirst12000CharactersOfATextFile() {
        show()
        open(text("Book", "Every word counts here. ".repeat(1000)))
        assertTrue(now!!.script.text.length in 11_900..12_000)
        rule.onNodeWithText("Read all").performClick()
        rule.until { now!!.script.text.length > 23_000 }
        rule.until { model.work.value == null }
        assertFalse(has("The beginning of the text"))
    }

    @Test
    fun aScanIsRecognisedFirstWithItsPercent() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(pdf("Scan", List(4) { emptyList() })) }
        val third = CountDownLatch(1)
        inPictures = { if (it == 2) third.await(20, TimeUnit.SECONDS); "Recognised page ${it + 1} of the paper." }
        model.open(listOf(library.uriOf(doc)))
        show()
        rule.until { has("Recognising text: 50 %") }
        rule.shot("listen-recognising")
        assertEquals("the time it is at, but not yet how long it takes", 1, rule.onAllNodesWithText("00:00").fetchSemanticsNodes().size)
        third.countDown()
        rule.until { model.work.value == null }
        assertEquals(4, pictures)
        assertEquals("Recognised page 1 of the paper.", voice.said.first())
        assertFalse(has("Recognising text"))
        assertEquals("kept with the document", 4, DocText.known(library, doc)!!.size)
        rule.runOnIdle { voice.next(); model.close() }
        // Again: from the beginning, without reading the pictures again.
        open(library.fileOf(doc))
        assertEquals(4, pictures)
        assertEquals(0, now!!.place)
    }

    @Test
    fun closingTheRecognitionClosesTheReader() {
        val wait = CountDownLatch(1)
        inPictures = { wait.await(20, TimeUnit.SECONDS); "Too late." }
        show()
        rule.runOnIdle { model.open(listOf(Uri.fromFile(pdf("Scan", List(2) { emptyList() })))) }
        rule.until { has("Recognising text") }
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(1, left)
        wait.countDown()
        rule.until { model.reading.value == null }
        assertNull(now)
        assertEquals(emptyList<String>(), voice.said)
    }

    @Test
    fun aDocumentWithoutTextSaysSoAndCanBeReadInAnotherWriting() {
        inPictures = { "" }
        show()
        open(pdf("Drawing", listOf(emptyList())))
        rule.onNodeWithText("No text found").assertIsDisplayed()
        rule.shot("listen-no-text")
        inPictures = { "यह घर का अनुबंध है और दोनों ने हस्ताक्षर किए हैं।" }
        rule.onNodeWithText("Devanagari").performClick()
        rule.until { now?.isOn == true }
        assertEquals("hi", now!!.language.language)
        assertEquals(OcrScript.DEVANAGARI, OcrScript.chosen(app))
        OcrScript.choose(app, OcrScript.LATIN)

        open(text("Empty", " \n"))
        rule.onNodeWithText("Close").performClick()
        assertEquals(1, left)
    }

    /** Without the dialog: a text field in one keeps every test from being idle, whatever it is about. */
    @Test
    fun aPdfWithAPasswordAsksForIt() {
        val file = pdf("Secret", listOf(letter), password = "open")
        fun wait() = rule.until { model.work.value == null }
        model.open(listOf(Uri.fromFile(file)))
        wait()
        assertEquals("Secret" to false, model.locked.value!!.run { name to wrong })
        assertNull(model.reading.value)
        model.unlock("wrong")
        wait()
        assertTrue(model.locked.value!!.wrong)
        model.unlock("open")
        wait()
        assertNull(model.locked.value)
        show()
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        assertEquals("Secret", model.reading.value!!.name)
    }

    @Test
    fun otherFilesAreRefusedAndDamagedOnesToo() {
        show()
        open(File(app.filesDir, "Budget.xlsx").apply { writeText("x") })
        assertTrue(has("can't read this kind of file aloud"))
        open(File(app.filesDir, "Broken.pdf").apply { writeText("not a pdf") })
        assertTrue(has("can't be read"))
        open(File(app.filesDir, "Gone.pdf"))
        assertTrue(has("can't be opened"))
        rule.shot("listen-refused")
        assertTrue(File(app.cacheDir, "listen").listFiles().orEmpty().none { it.isDirectory && it.name.contains("Budget") })
    }

    @Test
    fun recognitionThatFailsIsToldAndPlayTriesAgain() {
        var loaded = false
        inPictures = { if (!loaded) throw java.util.concurrent.ExecutionException("not loaded", null) else "Now it works." }
        show()
        open(pdf("Scan", listOf(emptyList())))
        assertTrue(has(DocText.NOT_READ))
        loaded = true
        rule.onNodeWithContentDescription("Play").performClick()
        rule.until { now?.isOn == true }
        assertEquals("Now it works.", voice.said.single())
    }

    @Test
    fun nothingIsSentWithoutAText() {
        var loaded = false
        inPictures = { if (!loaded) throw java.util.concurrent.ExecutionException("not loaded", null) else "Now it works." }
        ai.answers += "It works now."
        show()
        model.next = Part.SUMMARY
        open(pdf("Scan", listOf(emptyList())))
        assertTrue(has(DocText.NOT_READ))
        assertEquals(0, ai.asked.size)
        loaded = true
        rule.onNodeWithContentDescription("Play").performClick()
        rule.until { now?.isOn == true }
        assertTrue(ai.asked.single().prompt.contains("Now it works."))
        assertEquals("It works now.", voice.said.single())
    }

    @Test
    fun itFollowsUntilTheUserLooksElsewhere() {
        show()
        open(text("Long", (1..60).joinToString("\n\n") { "This is paragraph number $it." }))
        rule.runOnIdle { repeat(30) { voice.next() } }
        rule.waitForIdle()
        rule.onNodeWithText("This is paragraph number 31.").assertIsDisplayed()
        rule.onNodeWithText("This is paragraph number 31.").performTouchInput { swipeDown(centerY, centerY + 900f) }
        rule.waitForIdle()
        rule.shot("listen-elsewhere")
        rule.runOnIdle { voice.next() }
        rule.onNodeWithText("Back to where it reads").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("This is paragraph number 32.").assertIsDisplayed()
        assertFalse(has("Back to where it reads"))
        // A tap on a sentence.
        rule.onNodeWithText("This is paragraph number 33.").performClick()
        assertEquals("This is paragraph number 33.", voice.last.waiting.first().text)
    }

    @Test
    fun aSummaryIsWrittenKeptAndReadUnderItsOwnName() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(pdf("Rental agreement", listOf(letter))) }
        ai.answers += "This is a **rental agreement** for a flat. The rent is 750 pounds a month."
        open(library.fileOf(doc))
        show()
        assertEquals("nothing is sent unasked", 0, ai.asked.size)
        rule.runOnIdle { voice.next(); voice.next() }
        val before = now!!.place
        rule.onNodeWithText("AI summary").performClick()
        rule.until { now?.isOn == true && model.work.value == null }
        assertEquals("This is a rental agreement for a flat.", voice.last.waiting.first().text)
        assertTrue(ai.asked.single().prompt.contains("The deposit is two months of rent."))
        assertEquals("the title and the tab", 2, rule.onAllNodesWithText("AI summary").fetchSemanticsNodes().size)
        rule.shot("listen-summary")
        rule.onNodeWithText("Full text").performClick()
        assertEquals("goes on where it was", before, now!!.place)

        // The same text: the summary is there. Another text: a new one.
        rule.runOnIdle { model.close() }
        rule.runOnIdle { model.next = Part.SUMMARY; model.open(listOf(library.uriOf(doc))) }
        rule.until { now?.isOn == true && model.work.value == null }
        assertEquals(1, ai.asked.size)
        assertEquals("This is a rental agreement for a flat.", voice.last.waiting.first().text)
        rule.runOnIdle { model.close() }
        runBlocking { library.replace(doc.id, pdf("Changed", listOf(listOf("The rent is now 800 pounds a month.")))) }
        ai.answers += "The rent went up."
        ai.answers.removeAt(0)
        rule.runOnIdle { model.next = Part.SUMMARY; model.open(listOf(library.uriOf(library.tree[doc.id]!!))) }
        rule.until { now?.isOn == true && model.work.value == null }
        assertEquals(2, ai.asked.size)
        assertEquals("The rent went up.", voice.said.last())
    }

    @Test
    fun aSummaryThatFailsIsToldAndPlayAsksAgain() {
        ai.problem = AiException("No connection to the AI. Check the internet and try again.")
        ai.answers += "Two people signed it."
        show()
        open(text("Contract", "It is signed by both of us, and that is the end of it."))
        rule.onNodeWithText("AI summary").performClick()
        rule.until { has("No connection to the AI") }
        assertNull(now)
        rule.shot("listen-summary-failed")
        rule.onNodeWithContentDescription("Play").performClick()
        rule.until { now?.isOn == true }
        assertEquals("Two people signed it.", voice.said.last())
    }

    @Test
    fun afterASummaryThatFailedTheTextIsReadAgain() {
        ai.problem = AiException("No connection to the AI. Check the internet and try again.")
        show()
        open(text("Contract", "It is signed by both of us, and that is the end of it."))
        rule.onNodeWithText("AI summary").performClick()
        rule.until { has("No connection to the AI") }
        rule.onNodeWithText("Full text").performClick()
        assertEquals("It is signed by both of us, and that is the end of it.", voice.last.waiting.first().text)
        rule.waitForIdle()
        assertFalse("nobody asks for the summary any more", has("No connection to the AI"))
    }

    @Test
    fun aSummaryBeingWrittenCanBeLeft() {
        val wait = CountDownLatch(1)
        ai.answers += "Too late."
        ai.whileAsking = { wait.await(20, TimeUnit.SECONDS) }
        show()
        open(text("Contract", "It is signed by both of us, and that is the end of it."))
        rule.onNodeWithText("AI summary").performClick()
        rule.until { ai.asked.size == 1 }
        rule.shot("listen-summarising")
        rule.onNodeWithText("Full text").performClick()
        wait.countDown()
        rule.waitForIdle()
        assertEquals("It is signed by both of us, and that is the end of it.", voice.last.waiting.first().text)
        assertNull(model.reading.value!!.summary)
    }

    @Test
    fun theOpenDocumentAsksWhatToListenTo() {
        val opened = mutableListOf<Pair<Tool, Uri>>()
        val file = Uri.fromFile(text("Contract", "It is signed."))
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val listen = rememberListen(ToolHost({}, {}, open = { t, f -> opened += t to f.single() }))
                    Button(onClick = { listen(file) }) { Text("Listen") }
                }
            }
        }
        rule.onNodeWithText("Listen").performClick()
        rule.shot("listen-choice")
        rule.onNodeWithText("AI summary").performClick()
        assertEquals(listOf(Tool.LISTEN to file), opened)
        val model = ViewModelProvider(rule.activity)[ListenModel::class.java]
        assertEquals(Part.SUMMARY, model.next)
        rule.onNodeWithText("Listen").performClick()
        rule.onNodeWithText("Full text").performClick()
        assertEquals(Part.TEXT, model.next)
        assertEquals(2, opened.size)
    }

    @Test
    fun anotherLanguageAndAMissingVoice() {
        voice.languages = listOf(Locale("en", "GB"), Locale("fra", "FRA"), Locale("de", "DE"))
        show()
        open(text("Vertrag", "Il contratto è per la casa e non può essere cambiato con una lettera."))
        assertEquals(Problem.NO_VOICE, now!!.problem)
        assertTrue(has("no voice for Italian"))
        rule.shot("listen-no-voice")
        rule.onNodeWithContentDescription("Language: Italian").performClick()
        rule.waitForIdle()
        rule.shot("listen-languages")
        rule.onNodeWithText("French (France)").performClick()
        assertNull(now!!.problem)
        rule.onNodeWithContentDescription("Play").performClick()
        assertEquals(Status.PLAYING, now!!.status)
        assertEquals("fra", voice.last.used!!.first.language)
    }

    @Test
    fun theNameOfALockedDocumentIsNotShownOnTheLockScreen() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(text("Diagnosis", "It is only a cold.")).also { d -> library.update(d.id) { it.copy(lock = ItemLock("x", false)) } } }
        open(library.fileOf(doc))
        show()
        assertEquals("PrintJet", now!!.title)
        assertTrue(has("Diagnosis"))
        // The same for what Translate made of it.
        open(text("Diagnosis French", "Ce n'est qu'un rhume.").also { library.madeFrom(it, listOf(doc)) })
        assertEquals("PrintJet", now!!.title)
        open(text("Notes", "It is raining today."))
        assertEquals("Notes", now!!.title)
    }

    @Test
    fun itGoesOnWhenAndroidClosesTheScreen() {
        show()
        open(text("Notes", "The first sentence is here. The second one is this."))
        rule.runOnIdle { ViewModelStore().apply { put("listen", model) }.clear() }
        assertEquals(Status.PLAYING, now!!.status)
        val again = ListenModel(app)
        assertEquals("Notes", again.reading.value!!.name)
        assertTrue(again.reading.value!!.file.exists())
    }

    @Test
    fun darkAndLarge() {
        voice.languages = listOf(Locale("en", "GB"))
        show(dark = true, large = 2f)
        open(pdf("Rental agreement for the flat in Garden Street", listOf(letter)))
        rule.runOnIdle { player.speed(1.25f); repeat(3) { voice.next() } }
        rule.waitForIdle()
        rule.shot("listen-dark-large")
        rule.onNodeWithContentDescription("Speed").assertIsDisplayed()
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
        rule.onNodeWithContentDescription("Language", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-xhdpi")
    fun lyingDown() {
        show(dark = true)
        open(pdf("Rental agreement", listOf(letter)))
        rule.runOnIdle { repeat(6) { voice.next() } }
        rule.waitForIdle()
        rule.shot("listen-land")
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed()
    }

    private fun wide(name: String) {
        show()
        open(pdf("Rental agreement", List(3) { letter }))
        rule.runOnIdle { repeat(3) { voice.next() } }
        rule.waitForIdle()
        rule.shot("listen-$name")
        // The words and the bar at the bottom are at most 640 dp wide, in the middle.
        val middle = rule.onRoot().getUnclippedBoundsInRoot().right / 2
        val speed = rule.onNodeWithContentDescription("Speed").getUnclippedBoundsInRoot()
        val language = rule.onNodeWithContentDescription("Language", substring = true).getUnclippedBoundsInRoot()
        assertTrue("$speed $language", speed.left >= middle - 321.dp && language.right <= middle + 321.dp)
        val words = rule.onAllNodesWithText("Garden Street", substring = true).onFirst().getUnclippedBoundsInRoot()
        assertTrue("$words", words.right - words.left <= 641.dp && words.left >= middle - 321.dp)
        rule.onNodeWithContentDescription("Show the pages").performClick()
        rule.until { rule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty() }
        rule.shot("listen-$name-pages")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun unfoldedAndTurned() = wide("932x704")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun unfolded() = wide("704x932")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun foldingKeepsReadingAndTheSentenceInSight() {
        var width by mutableStateOf(704.dp)
        rule.setContent {
            PrintJetTheme(darkTheme = false) { Box(Modifier.width(width)) { ListenScreen(model, ToolHost({ left++ }, {})) } }
        }
        open(text("Long", (1..40).joinToString("\n\n") { "Paragraph number $it fills one line here, and two when folded." }))
        // Low on the screen; the lines above it get twice as many.
        rule.runOnIdle { repeat(11) { voice.next() } }
        rule.waitForIdle()
        val read = "Paragraph number 12 "
        rule.onNodeWithText(read, substring = true).assertIsDisplayed()
        val place = now!!.place
        val said = voice.said.size
        rule.runOnIdle { width = 360.dp }
        rule.waitForIdle()
        rule.onNodeWithText(read, substring = true).assertIsDisplayed()
        assertTrue(now!!.isOn)
        assertEquals(place, now!!.place)
        assertEquals("nothing is said twice", said, voice.said.size)
    }

    /** From Home there is no file yet; from My files there is one. */
    @Test
    fun withoutAFileItAsksForOneAtOnce() {
        val letter = add(text("Letter", "It is raining today."))
        add(File(app.filesDir, "Budget.xlsx").apply { writeText("x") })
        var there by mutableStateOf(true)
        rule.setContent {
            PrintJetTheme(darkTheme = false) { if (there) ListenScreen(model, ToolHost({ there = false; model.close() }, {})) }
        }
        rule.onNodeWithText("On this phone").assertExists()
        rule.shot("listen-choose")
        assertFalse("only what can be read", has("Budget"))
        rule.onNodeWithText("Letter").performClick()
        rule.until { voice.said.size == 1 && model.work.value == null }
        rule.onNodeWithText("On this phone").assertDoesNotExist()

        rule.onNodeWithContentDescription("Back").performClick()
        rule.waitForIdle()
        rule.runOnIdle { model.open(listOf(Library.of(app).uriOf(letter))); there = true }
        rule.until { voice.said.size == 2 && model.work.value == null }
        rule.onNodeWithText("On this phone").assertDoesNotExist()

        // What is wrong with the file it was given comes first.
        rule.onNodeWithContentDescription("Back").performClick()
        open(File(app.filesDir, "Gone.pdf"))
        rule.runOnIdle { there = true }
        rule.waitForIdle()
        assertTrue(has("can't be opened"))
        rule.onNodeWithText("On this phone").assertDoesNotExist()
        rule.onNodeWithText("Choose a file").performClick()
        rule.onNodeWithText("On this phone").assertExists()
    }

    private fun add(file: File) = runBlocking { Library.of(app).add(file) }

    private fun side(doc: Doc) = Library.of(app).side(doc).walk().filter { it.isFile }.map { it.name }.toList()

    private fun copies(): List<String> = try {
        File(app.cacheDir, "listen").walk().filter { it.isFile }.map { it.name }.toList()
    } catch (e: AssertionError) {
        copies() // A folder was deleted while the walk went into it: look again.
    }

    /** Whoever searches My files afterwards would find the text without the password. */
    @Test
    fun aPdfWithAPasswordLeavesNothingBehind() {
        val library = Library.of(app)
        val doc = add(pdf("Secret", listOf(letter), password = "open"))
        // As an earlier version left it.
        DocText.keep(library, doc, listOf("An old text."))
        ai.answers += "It is about a flat."
        model.open(listOf(library.uriOf(doc)))
        rule.until { model.locked.value != null && model.work.value == null }
        model.unlock("open")
        rule.until { now?.isOn == true && model.work.value == null }
        assertEquals("Rental agreement", voice.said.first())
        assertEquals("nor is its name on the lock screen", "PrintJet", now!!.title)
        rule.runOnIdle { model.choose(Part.SUMMARY) }
        rule.until { voice.said.last() == "It is about a flat." }
        assertEquals("nothing new was kept", listOf("text.json"), side(doc))
        assertEquals(listOf("An old text."), DocText.known(library, doc))
        rule.runOnIdle { model.close() }
        rule.until { copies().isEmpty() }
    }

    @Test
    fun aPdfThatMayNotBeCopiedFromIsReadButNotKept() {
        val library = Library.of(app)
        val doc = add(pdf("Terms", listOf(letter), owner = true))
        open(library.fileOf(doc))
        show()
        assertEquals("Rental agreement", voice.said.first())
        assertNull(model.locked.value)
        assertEquals(emptyList<String>(), side(doc))
    }

    @Test
    fun aRecognisedPageIsNeverRecognisedAgain() {
        val doc = add(pdf("Long scan", List(12) { emptyList() }))
        open(Library.of(app).fileOf(doc))
        show()
        assertEquals(10, pictures)
        rule.runOnIdle { model.close() }
        open(Library.of(app).fileOf(doc))
        assertEquals("the first ten were there", 10, pictures)
        assertTrue(now!!.isOn)
        assertNull("nobody takes it for the whole text", DocText.known(Library.of(app), doc))
        rule.onNodeWithText("Read all pages").performClick()
        rule.until { model.work.value == null }
        assertEquals(12, pictures)
        assertEquals(12, DocText.known(Library.of(app), doc)!!.size)
    }

    @Test
    fun aRecognitionThatWasStoppedKeepsItsPages() {
        val doc = add(pdf("Scan", List(4) { emptyList() }))
        val third = CountDownLatch(1)
        inPictures = { if (it == 2) third.await(20, TimeUnit.SECONDS); "Recognised page ${it + 1} of the paper." }
        model.open(listOf(Library.of(app).uriOf(doc)))
        show()
        rule.until { pictures == 3 }
        rule.runOnIdle { model.close() }
        third.countDown()
        rule.until { copies().isEmpty() }
        val before = pictures
        open(Library.of(app).fileOf(doc))
        assertTrue("$before, then $pictures", pictures - before <= 2)
        assertEquals("Recognised page 1 of the paper.", voice.said.first())
    }

    @Test
    fun anotherWritingCanBeChosenTheSecondTimeToo() {
        inPictures = { "Yah ghar ka anubandh hai aur donon ne." }
        val doc = add(pdf("Hindi", listOf(emptyList())))
        open(Library.of(app).fileOf(doc))
        show()
        rule.runOnIdle { model.close() }
        open(Library.of(app).fileOf(doc))
        assertEquals(1, pictures)
        assertTrue(model.reading.value!!.recognised)
        inPictures = { "यह घर का अनुबंध है और दोनों ने हस्ताक्षर किए हैं।" }
        rule.onNodeWithContentDescription("Language", substring = true).performClick()
        rule.onNodeWithText("Devanagari").performClick()
        rule.until { now?.isOn == true && model.work.value == null }
        assertEquals("hi", now!!.language.language)
        assertTrue(DocText.known(Library.of(app), doc)!!.single().contains("घर"))
        assertFalse(model.reading.value!!.wrong)
    }

    @Test
    fun aTextWithoutWordsIsNotKept() {
        inPictures = { "" }
        val doc = add(pdf("Drawing", listOf(emptyList())))
        open(Library.of(app).fileOf(doc))
        show()
        rule.onNodeWithText("No text found").assertIsDisplayed()
        assertEquals(emptyList<String>(), side(doc))
        rule.onNodeWithText("Close").performClick()
        open(Library.of(app).fileOf(doc))
        rule.onNodeWithText("Devanagari").assertIsDisplayed()
    }

    /** A scan made with PrintJet has the text found then unseen on its pages: that is what was wrong. */
    @Test
    fun anotherWritingIsLookedForInTheScanItself() {
        val doc = add(pdf("Scan", listOf(listOf("Wrong letters that were found once")), unseen = true))
        inPictures = { "These are the right ones." }
        open(Library.of(app).fileOf(doc))
        show()
        assertEquals("Wrong letters that were found once", voice.said.last())
        assertEquals(0, pictures)
        rule.runOnIdle { model.recogniseAs(OcrScript.LATIN) }
        rule.until { now?.isOn == true && model.work.value == null }
        assertEquals("These are the right ones.", voice.said.last())
        assertEquals(listOf("These are the right ones."), DocText.known(Library.of(app), doc))
        // What stands on a page as text is right as it is.
        open(pdf("Typed", listOf(listOf("Words that everybody can see here"), emptyList())))
        rule.runOnIdle { model.recogniseAs(OcrScript.LATIN) }
        rule.until { now?.isOn == true && model.work.value == null }
        assertEquals(listOf("Words that everybody can see here", "These are the right ones."), model.reading.value!!.pages)
    }

    @Test
    fun aWritingThatIsntLoadedYetCanBeTriedAgain() {
        inPictures = { "" }
        val doc = add(pdf("Hindi", listOf(emptyList())))
        open(Library.of(app).fileOf(doc))
        show()
        inPictures = { throw java.util.concurrent.ExecutionException("not loaded", null) }
        rule.onNodeWithText("Devanagari").performClick()
        rule.until { has(DocText.NOT_READ) }
        rule.waitForIdle()
        rule.shot("listen-not-loaded")
        inPictures = { "" }
        rule.onNodeWithContentDescription("Play").performClick()
        rule.until { has("No text found") }
        // The one that is chosen already.
        inPictures = { "यह घर का अनुबंध है और दोनों ने हस्ताक्षर किए हैं।" }
        rule.onNodeWithText("Devanagari").performClick()
        rule.until { now?.isOn == true }
        assertEquals("hi", now!!.language.language)
    }

    @Test
    fun anotherWritingShowsItsPercentAndCanBeStopped() {
        val doc = add(pdf("Scan", List(4) { emptyList() }))
        open(Library.of(app).fileOf(doc))
        show()
        val wait = CountDownLatch(1)
        val from = pictures
        inPictures = { if (it == from + 2) wait.await(20, TimeUnit.SECONDS); "Something else on page ${it - from + 1}." }
        rule.runOnIdle { model.recogniseAs(OcrScript.LATIN) }
        rule.until { has("Recognising text: 50 %") }
        rule.shot("listen-again")
        rule.onNodeWithText("Cancel").performClick()
        wait.countDown()
        rule.waitForIdle()
        assertEquals("still open", 0, left)
        assertNull(now)
        assertEquals("the old text stays until there is a new one", "Page read from a picture, number 1.", DocText.known(Library.of(app), doc)!!.first())
        rule.onNodeWithContentDescription("Play").performClick()
        rule.until { now?.isOn == true }
        assertTrue(voice.said.last { "page" in it }.startsWith("Something else"))
    }

    @Test
    fun readAllAlsoReadsAfterAnotherWritingWasStopped() {
        show()
        open(add(pdf("Long scan", List(12) { emptyList() })).let(Library.of(app)::fileOf))
        val wait = CountDownLatch(1)
        inPictures = { wait.await(20, TimeUnit.SECONDS); "Something else." }
        rule.runOnIdle { model.recogniseAs(OcrScript.LATIN) }
        rule.until { pictures == 11 }
        rule.onNodeWithText("Cancel").performClick()
        wait.countDown()
        rule.onNodeWithText("Read all pages").performClick()
        rule.until { model.work.value == null }
        assertTrue(now!!.isOn)
        assertEquals(List(12) { "Something else." }, model.reading.value!!.pages)
    }

    @Test
    fun readingBeginsAtThePageInView() {
        val file = pdf("Book", (1..30).map { listOf("This is the text of page $it.") })
        show()
        PageInView.leave(Uri.fromFile(file), 14)
        open(file)
        assertEquals("This is the text of page 15.", voice.said.first())
        rule.onNodeWithText("Pages 1 to 24 of 30").assertIsDisplayed()
        rule.runOnIdle { voice.next() }
        rule.onNodeWithText("Read all pages").performClick()
        rule.until { model.work.value == null }
        assertEquals("goes on where it was", "This is the text of page 16.", voice.last.waiting.first().text)
        open(file)
        assertEquals("only the first time", "This is the text of page 1.", voice.last.waiting.first().text)
    }

    @Test
    fun aTapBesideAHeadingReadsTheHeading() {
        show()
        open(text("Invoice", "Invoice 12\n\nPlease pay the amount within two weeks."))
        rule.onNodeWithText("Invoice 12").performTouchInput { click(Offset(width - 5f, centerY)) }
        assertEquals("Invoice 12", voice.last.waiting.first().text)
    }

    @Test
    fun scrollingWithoutAFingerAlsoStopsFollowing() {
        show()
        open(text("Long", (1..60).joinToString("\n\n") { "This is paragraph number $it." }))
        rule.runOnIdle { repeat(20) { voice.next() } }
        rule.waitForIdle()
        assertFalse("its own scrolling doesn't", has("Back to where it reads"))
        // As TalkBack does.
        rule.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 900f) }
        rule.waitForIdle()
        rule.onNodeWithText("Back to where it reads").assertIsDisplayed()
    }

    private fun barIsWhole(large: Float) {
        voice.languages = listOf(Locale.FRANCE)
        show(large = large)
        open(pdf("Rental agreement", listOf(letter)))
        assertEquals(Problem.NO_VOICE, now!!.problem)
        rule.waitForIdle()
        rule.shot("listen-bar-$large")
        val bottom = rule.onRoot().getUnclippedBoundsInRoot().bottom
        for (name in listOf("Play", "Language: English", "Speed")) {
            val at = rule.onNodeWithContentDescription(name, substring = true).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$name $at", at.bottom <= bottom && at.bottom - at.top >= 40.dp)
        }
        assertTrue(has("no voice for English"))
    }

    @Test
    fun theBarStaysWholeWithLargeText() = barIsWhole(2f)

    @Test
    @Config(qualifiers = "w740dp-h360dp-land-xhdpi")
    fun theBarStaysWholeLyingDown() = barIsWhole(1f)

    @Test
    fun thePagesAreThereBeforeTheTextAndCanBeEnlarged() {
        val wait = CountDownLatch(1)
        inPictures = { wait.await(20, TimeUnit.SECONDS); "Now there is a text." }
        show()
        rule.runOnIdle { model.open(listOf(Uri.fromFile(pdf("Scan", List(3) { emptyList() })))) }
        rule.until { rule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty() }
        wait.countDown()
        rule.until { model.work.value == null }
        rule.onNodeWithContentDescription("Show the pages").performClick()
        fun page() = rule.onNodeWithContentDescription("Page 1").getUnclippedBoundsInRoot().let { it.right - it.left }
        rule.until { rule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty() }
        val fitted = page()
        rule.onNodeWithContentDescription("Page 1").performTouchInput { doubleClick(Offset(centerX, 200f)) }
        rule.waitForIdle()
        assertTrue("${page()} from $fitted", page() > fitted * 2.3f)
        rule.shot("listen-enlarged")
        rule.onNodeWithContentDescription("Page 1").performTouchInput { doubleClick(Offset(centerX, 200f)) }
        rule.waitForIdle()
        assertEquals(fitted.value, page().value, 1f)
        rule.onNodeWithContentDescription("Page 1").performTouchInput { pinch(Offset(300f, 300f), Offset(200f, 300f), Offset(400f, 300f), Offset(600f, 300f)) }
        rule.waitForIdle()
        assertTrue("${page()} from $fitted", page() > fitted * 1.8f)
    }

    /** Swiped away while it reads: the next one to open PrintJet finds nothing. */
    @Test
    fun nothingIsLeftWhenPrintJetIsSwipedAway() {
        show()
        open(text("Diagnosis", "It is only a cold. It will be over soon."))
        assertEquals(1, copies().size)
        rule.runOnIdle { ListenModel.forget(app) }
        assertNull(model.reading.value)
        assertNull(now)
        rule.until { copies().isEmpty() }
        assertNull(ListenModel(app).reading.value)
    }

    @Test
    fun aPrivateDocumentIsGoneWithTheScreenUnlessItIsRead() {
        val doc = add(text("Diagnosis", "It is only a cold.")).also { d -> runBlocking { Library.of(app).update(d.id) { it.copy(lock = ItemLock("x", false)) } } }
        open(Library.of(app).fileOf(doc))
        show()
        rule.runOnIdle { ViewModelStore().apply { put("listen", model) }.clear() }
        assertNull("no service reads it", ListenModel(app).reading.value)
    }

    @Test
    fun aSlowFileLeavesNoCopyWhenTheReaderIsLeft() {
        val uri = Uri.parse("content://slow.app/letter.txt")
        val wait = CountDownLatch(1)
        val asked = CountDownLatch(1)
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { asked.countDown(); wait.await(20, TimeUnit.SECONDS); "A letter.".byteInputStream() }
        show()
        rule.runOnIdle { model.open(listOf(uri)) }
        rule.until { asked.count == 0L }
        rule.runOnIdle { model.close() }
        wait.countDown()
        Thread.sleep(300)
        rule.until { copies().isEmpty() && File(app.cacheDir, "listen").listFiles().orEmpty().isEmpty() }
        assertNull(model.reading.value)
    }

    @Test
    fun timesHaveNoHours() {
        assertEquals(listOf("00:00", "00:59", "01:05", "75:00"), listOf(0f, 59.9f, 65f, 4500f).map(::clock))
    }
}
