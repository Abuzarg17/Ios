package app.printjet.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.AskModel
import app.printjet.ai.AskTask
import app.printjet.ai.Attached
import app.printjet.ai.Attachment
import app.printjet.ai.Claude
import app.printjet.ai.Dictation
import app.printjet.ai.FakeClaude
import app.printjet.ai.TooBig
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import org.robolectric.shadows.ShadowToast

/** The screens of Ask AI, with a stand-in for the AI and for the phone's speech service. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class AskScreenTest {

    @get:Rule(order = 0)
    val ai = FakeClaude.Rule()

    @get:Rule(order = 1)
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library get() = Library.of(app)
    private val model by lazy { AskModel(app) }
    private val speech = Dictation.create
    private var left = 0
    private val opened = mutableListOf<Pair<Any, List<Uri>>>()
    private val shown = mutableListOf<String>()

    @After
    fun tearDown() {
        Dictation.create = speech
    }

    private val host = ToolHost(
        back = { left++ }, print = {}, open = { t, f -> opened += t to f }, start = { s, f -> opened += s to f }, show = { shown += it }
    )

    private fun show(dark: Boolean = false, font: Float = 1f) = rule.setContent {
        PrintJetTheme(darkTheme = dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                Surface(color = MaterialTheme.colorScheme.background) { AskScreen(model, host) }
            }
        }
    }

    private fun pdf(name: String, pages: Int, line: String = "Rent for the flat in Hill Road: 640 a month"): File {
        PdfTools.init(app)
        return File(app.cacheDir, "$name.pdf").also { f ->
            PDDocument().use { d ->
                repeat(pages) { n ->
                    val page = PDPage().also(d::addPage)
                    PDPageContentStream(d, page).use { c ->
                        repeat(12) { i ->
                            c.beginText()
                            c.setFont(PDType1Font.HELVETICA, 18f)
                            c.newLineAtOffset(72f, 700f - i * 40)
                            c.showText(if (i == 0) "Page ${n + 1}" else line)
                            c.endText()
                        }
                    }
                }
                d.save(f)
            }
        }
    }

    private fun inLibrary(file: File, folder: String? = null): Doc = runBlocking { library.add(file, folder = folder) }

    private fun open(doc: Doc, shortcut: Shortcut? = null) = open(library.uriOf(doc), shortcut)

    private fun open(uri: Uri, shortcut: Shortcut? = null) {
        rule.runOnUiThread { model.open(listOf(uri), shortcut) }
        rule.until { !model.opening.value && model.writing.value == null && (shortcut == null || model.turns.value.size > 1 || model.tooBig.value != null) }
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()

    private fun send(text: String) {
        rule.runOnUiThread { model.input.value = text }
        rule.onNodeWithContentDescription("Send").performClick()
        rule.until { model.writing.value == null }
    }

    private val follow = """{"suggestions":["List the dates","Write a reply","Explain the deposit"]}"""
    private val long = "The contract is about a flat in **Hill Road**.\n\n- Rent: 640 a month\n- Deposit: two months' rent\n- Notice: three months, in writing\n\n" +
        "It begins on 1 March and has no end date. The tenant pays for heating and water; small repairs up to 75 are the tenant's too."

    private fun aChat(dark: Boolean = false, font: Float = 1f): Doc {
        ai.answers += listOf(long, follow)
        val doc = inLibrary(pdf("Tenancy agreement", 3))
        show(dark, font)
        open(doc, Shortcut.SUMMARISE)
        rule.until { model.suggestions.value.isNotEmpty() }
        return doc
    }

    private fun history() {
        ai.answers += listOf("Yes.", "{}", "No.", "{}")
        val doc = inLibrary(pdf("Gas bill", 1))
        open(doc)
        send("How much is due?")
        rule.runOnUiThread(model::closeChat)
        rule.until { model.history.value.size == 1 }
        rule.runOnUiThread(model::startWithoutDocument)
        send("What is a promissory note?")
        rule.runOnUiThread(model::closeChat)
        rule.until { model.history.value.size == 2 }
    }

    @Test
    fun theStartScreen() {
        show()
        rule.shot("ask-start")
        history()
        rule.shot("ask-start-history")
        rule.onNodeWithText("Gas bill").performScrollTo().performClick()
        rule.until { model.turns.value.size == 2 }
        rule.onNodeWithText("How much is due?").assertExists()
    }

    @Test
    fun theStartScreenInTheDark() {
        show(dark = true)
        history()
        rule.shot("ask-start-dark")
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun theStartScreenWithLargeText() {
        show(font = 2f)
        rule.shot("ask-start-large")
        rule.onNodeWithText("Bedtime story").performScrollTo()
        rule.shot("ask-start-large-2")
    }

    @Test
    fun aTaskFromTheListAsksForADocumentFirst() {
        show()
        rule.onNodeWithText("More").performScrollTo().performClick()
        rule.shot("ask-tasks")
        rule.onNodeWithText("Check for logic").performScrollTo().performClick()
        rule.onNodeWithText("Check for logic: which document?").assertExists()
        rule.shot("ask-source")
        ai.answers += listOf("It is sound.", follow)
        rule.onNodeWithText("Type or paste the text instead").performScrollTo().performClick()
        rule.onNodeWithText("Type or paste the text.").assertExists()
        rule.shot("ask-asking")
        send("All cats are grey. Tom is grey. So Tom is a cat.")
        assertEquals(2, model.turns.value.size)
        assertTrue(ai.asked[0].prompt.endsWith("So Tom is a cat."))
    }

    /** A picture of what AskLanguageTest taps on. */
    @Test
    fun choosingALanguage() {
        val picked = mutableListOf<String>()
        rule.setContent { PrintJetTheme(darkTheme = false) { Surface { LanguageChoice("English", {}, { picked += it }) } } }
        rule.shot("ask-language")
        rule.onNodeWithText("German").performScrollTo().performClick()
        assertEquals(listOf("German"), picked)
    }

    @Test
    fun aTranslationCanBeKeptAsWordHoweverShort() {
        ai.answers += listOf("Hallo", "{}")
        show()
        open(inLibrary(pdf("Letter", 1)))
        rule.runOnUiThread { model.start(AskTask.TRANSLATE.request("German")) }
        rule.until { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("Translate this into German. Give only the translation.", ai.asked[0].prompt)
        rule.onNodeWithText("Save as Word").assertExists()
    }

    @Test
    fun anAnswerAndWhatComesAfterIt() {
        val doc = aChat()
        rule.shot("ask-chat")
        tap("Sign")
        rule.until { opened.size == 1 }
        tap("Add text")
        rule.until { opened.size == 2 }
        assertEquals(listOf(Tool.SIGN to listOf(library.uriOf(doc)), Shortcut.ADD_TEXT to listOf(library.uriOf(doc))), opened)

        rule.onNodeWithText("Save as Word").performScrollTo().performClick()
        rule.until { model.turns.value[1].word != null }
        tap("Open")
        assertEquals(listOf(model.turns.value[1].word), shown)
        runBlocking { library.bin(shown) }
        rule.until { rule.onAllNodesWithText("Save as Word").fetchSemanticsNodes().isNotEmpty() }

        ai.answers.clear()
        ai.answers += listOf("1 March.", "{}")
        rule.onNodeWithText("List the dates").performScrollTo().performClick()
        rule.until { model.turns.value.size == 4 && model.writing.value == null }
        assertEquals("List the dates", model.turns.value[2].text)
        rule.onNodeWithText("Follow-up questions").assertDoesNotExist()
    }

    @Test
    fun aChatInTheDark() {
        aChat(dark = true)
        rule.shot("ask-chat-dark")
        rule.onNodeWithContentDescription("More").performClick()
        rule.shot("ask-menu-dark")
        val rows = listOf("History", "New chat", "Show the document", "Show its text").map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertTrue("$rows", rows.zipWithNext().all { (a, b) -> a < b })
    }

    private fun SemanticsNodeInteraction.tapOn(word: String) {
        val layout = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        val at = layout.single().run { getBoundingBox(layoutInput.text.indexOf(word) + 1).center }
        performTouchInput { click(at) }
    }

    @Test
    fun anAnswerWithAllItsShapes() {
        ai.answers += listOf(
            "The form is [here](https://example.com/form).\n\n> The flat must be *clean* and **empty**.\n\n- [ ] Read the meter\n- [x] Tell the landlord\n\n" +
                "```\n  640.00\n+  75.00\n```\n\n| To | Sum |\n|---|---|\n| Asha<br>Hill Road 1 | 715 |\n\n- مکان کا کرایہ", "{}"
        )
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        send("How do I move out?")
        rule.shot("ask-shapes")
        val urdu = rule.onNodeWithText("مکان کا کرایہ").fetchSemanticsNode().boundsInRoot
        assertTrue("its bullet stands before it, on the right", rule.onNodeWithText("•").fetchSemanticsNode().boundsInRoot.left >= urdu.right)
        assertNull("nothing opens by itself", shadowOf(rule.activity).nextStartedActivity)
        rule.onNodeWithText("The form is here (https://example.com/form).").tapOn("https")
        val opened = shadowOf(rule.activity).nextStartedActivity
        assertEquals(listOf(Intent.ACTION_VIEW, "https://example.com/form"), listOf(opened.action, opened.dataString))
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun aChatWithLargeText() {
        aChat(font = 2f)
        rule.shot("ask-chat-large")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onAnUnfoldedPhoneTurned() = wide("932")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun onAnUnfoldedPhone() = wide("704")

    /** The chat stays readable, 640 dp at most, and the pages of a long document fill the window. */
    private fun wide(name: String) {
        show()
        rule.shot("ask-start-$name")
        ai.answers += listOf(long, follow)
        open(inLibrary(pdf("Tenancy agreement", 3)), Shortcut.SUMMARISE)
        rule.until { model.suggestions.value.isNotEmpty() }
        rule.shot("ask-chat-$name")
        val answer = rule.onNodeWithText("It begins on", substring = true).fetchSemanticsNode().boundsInRoot.width
        assertTrue("$answer", answer <= 640 * rule.density.density)
        rule.onNodeWithContentDescription("Back").performClick()
        open(inLibrary(pdf("Yearbook", 604)))
        tap("Choose a part")
        rule.waitForIdle()
        if (System.getenv("PRINTJET_SHOTS") != null) Thread.sleep(1500)
        rule.shot("ask-part-pages-$name")
        rule.onNodeWithText("Text").performClick()
        rule.shot("ask-part-reading-$name")
    }

    @Test
    fun aNewDocumentGetsSuggestionsOnATap() {
        ai.answers += """{"suggestions":["List what to pay","Find the notice period","Explain the deposit","Check the rent increase","Write to the landlord"]}"""
        show()
        open(inLibrary(pdf("Tenancy agreement", 3)))
        assertTrue(ai.asked.isEmpty())
        tap("Suggest questions")
        rule.until { model.suggestions.value.size == 5 }
        rule.shot("ask-suggestions")
    }

    @Test
    fun aCutOffAnswerHasGoOn() {
        ai.answers += listOf("The first half" + Claude.CUT_OFF, "{}", "and the second", "{}")
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        send("Tell me everything")
        tap("Go on")
        rule.until { model.turns.value.size == 4 && model.writing.value == null }
        // Now it is what the chat shows for the request.
        rule.onAllNodesWithText("Go on").assertCountEquals(1)
    }

    @Test
    fun choosingPagesOfALongDocument() {
        show()
        open(inLibrary(pdf("Yearbook", 604)))
        rule.shot("ask-too-big")
        tap("Choose a part")
        rule.waitForIdle()
        rule.until { rule.onAllNodesWithText("600 pages").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("To page").performTextReplacement("604")
        rule.onNodeWithText("Use").assertIsNotEnabled()
        rule.onNodeWithText("To page").performTextReplacement("8")
        rule.onNodeWithContentDescription("Page 3").performClick().assertIsSelected()
        rule.onNodeWithText("6 pages").assertExists()
        if (System.getenv("PRINTJET_SHOTS") != null) Thread.sleep(1500)
        rule.shot("ask-part-pages")
        rule.onNodeWithText("Use").assertIsEnabled().performClick()
        rule.until { model.attached.value != null && !model.opening.value }
        assertEquals("pages 3 to 8", model.attached.value?.part)
        rule.onNodeWithText("Pages 3 to 8").assertExists()
    }

    @Test
    fun choosingTextOfALongDocument() {
        val line = "The garden has apple trees, a pond and a small shed with tools."
        val f = File(app.cacheDir, "Long story.txt").apply { writeText((1..11_000).joinToString("\n") { "$it. $line" }) }
        show()
        open(inLibrary(f))
        tap("Choose a part")
        rule.until { rule.onAllNodesWithText("1. $line").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Pages").assertDoesNotExist()
        rule.onNodeWithText("13 characters").assertExists()
        rule.onNodeWithText("8. $line").performTouchInput { click(Offset(20f, height / 2f)) }
        rule.waitForIdle()
        val before = characters()
        assertTrue("$before", before > 400)
        rule.shot("ask-part-text")
        // The end follows the finger.
        rule.onNodeWithContentDescription("End of the part").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, 30f)) }
            up()
        }
        rule.waitForIdle()
        assertTrue("${characters()}", characters() > before)
        tap("As much as fits")
        rule.waitForIdle()
        assertTrue("${characters()}", characters() in 599_800..600_000)
        rule.onNodeWithText("Use").assertIsEnabled().performClick()
        rule.until { model.attached.value != null && !model.opening.value }
        rule.onNodeWithText("Part of the text").assertExists()
    }

    private fun characters(): Int = rule.onAllNodesWithText(" characters", substring = true).onLast().fetchSemanticsNode()
        .config[SemanticsProperties.Text].first().text.filter(Char::isDigit).toInt()

    @Test
    fun theHistoryInsideAChat() {
        show()
        history()
        ai.answers.clear()
        ai.answers += listOf("Yes.", "{}")
        open(library.docs.value.first { it.name == "Gas bill" })
        send("Is it paid?")
        rule.onNodeWithContentDescription("More").performClick()
        tap("History")
        rule.shot("ask-history")
        // The open chat isn't among them.
        rule.onNodeWithText("Is it paid?", substring = true).assertDoesNotExist()
        // It begins with the chats about the open document.
        rule.onNodeWithText("What is a promissory note?").assertDoesNotExist()
        tap("All chats")
        rule.onNodeWithText("What is a promissory note?").assertExists()
        tap("This document")
        rule.onNodeWithText("What is a promissory note?").assertDoesNotExist()
        rule.onNodeWithText("How much is due?", substring = true).assertExists()
        tap("Delete all")
        rule.onNodeWithText("Delete all chats about this document?").assertExists()
        tap("Delete")
        rule.until { model.history.value.none { it.question == "How much is due?" } }
        assertTrue(model.history.value.any { it.question == "What is a promissory note?" })
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Is it paid?").assertExists()
    }

    @Test
    fun theDocumentAndItsText() {
        aChat()
        rule.onNodeWithContentDescription("More").performClick()
        tap("Show the document")
        rule.until { rule.onAllNodesWithContentDescription("Page 1 of 3").fetchSemanticsNodes().isNotEmpty() }
        // Drawing takes PdfBox a while; only the picture needs it.
        if (System.getenv("PRINTJET_SHOTS") != null) Thread.sleep(4000)
        rule.shot("ask-document")
        rule.onNodeWithContentDescription("Page 1 of 3").assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("More").performClick()
        tap("Show its text")
        rule.until { model.text.value.text != null }
        rule.shot("ask-text")
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Follow-up questions").assertExists()
        assertEquals(0, left)
        // The chat was opened with a document from outside: Back goes there.
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, left)
        assertNull(model.chat.value)
    }

    @Test
    fun aProblemStaysInTheChatWithAWayOut() {
        ai.answers += "Fine"
        ai.problem = AiException("The connection broke off. Try again.")
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        send("Hello")
        rule.shot("ask-problem")
        tap("Try again")
        rule.until { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("", model.input.value)
    }

    @Test
    fun aChatAboutTheSafeIsNotKept() {
        ai.answers += listOf("Secret.", "{}")
        val doc = inLibrary(pdf("Will", 1), folder = Library.SAFE)
        show()
        open(doc)
        send("What does it say?")
        rule.onNodeWithText("isn't kept", substring = true).assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("its answers go", substring = true).assertExists()
        rule.shot("ask-leave")
        tap("Stay")
        assertNotNull(model.chat.value)
        rule.onNodeWithContentDescription("Back").performClick()
        tap("Leave")
        rule.until { model.chat.value == null && File(app.noBackupFilesDir, "ask").listFiles().orEmpty().isEmpty() }
        assertTrue(model.history.value.isEmpty())
    }

    private class FakeSpeech : Dictation {
        var onText: (String) -> Unit = {}
        var onEnd: (String?) -> Unit = {}
        var stopped = false
        override fun start(onText: (String) -> Unit, onEnd: (String?) -> Unit) { this.onText = onText; this.onEnd = onEnd }
        override fun stop() { stopped = true }
        override fun close() = Unit
    }

    @Test
    fun speakingAQuestion() {
        val fake = FakeSpeech()
        Dictation.create = { fake }
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        rule.onNodeWithContentDescription("Speak your question").performClick()
        rule.shot("ask-speak-why")
        tap("Cancel")
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        rule.onNodeWithContentDescription("Speak your question").performClick()
        rule.runOnUiThread { fake.onText("when is") }
        rule.runOnUiThread { fake.onText("when is the rent due") }
        rule.onNodeWithText("Listening.", substring = true).assertExists()
        rule.shot("ask-listening")
        rule.onNodeWithContentDescription("Stop listening").performClick()
        assertTrue(fake.stopped)
        rule.runOnUiThread { fake.onEnd(null) }
        rule.onNodeWithText("when is the rent due").assertExists()
        rule.onNodeWithContentDescription("Send").assertIsEnabled()
        rule.onNodeWithContentDescription("Clear the text").performClick()
        assertEquals("", model.input.value)
    }

    @Test
    fun withoutASpeechServiceThereIsNoMicrophone() {
        Dictation.create = { null }
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        rule.onNodeWithContentDescription("Speak your question").assertDoesNotExist()
        rule.onNodeWithContentDescription("Send").assertIsNotEnabled()
    }

    @Test
    fun whatIsTypedCanGoOnBySpeaking() {
        val fake = FakeSpeech()
        Dictation.create = { fake }
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        rule.runOnUiThread { model.input.value = "when is the" }
        rule.shot("ask-typed")
        rule.onNodeWithContentDescription("Go on speaking").performClick()
        rule.runOnUiThread { fake.onText("rent due") }
        rule.runOnUiThread { fake.onEnd(null) }
        assertEquals("when is the rent due", model.input.value)
    }

    @Test
    fun eachQuestionOpensItsOwnDocument() {
        ai.answers += "Yes."
        show()
        open(inLibrary(pdf("Contract", 2)))
        send("Is it signed?")
        open(inLibrary(pdf("Bill", 1)))
        send("And this?")
        rule.onNodeWithText("Contract · 2 pages").performScrollTo().performClick()
        rule.until { rule.onAllNodesWithContentDescription("Page 1 of 2").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Bill · 1 page").performScrollTo().performClick()
        rule.until { rule.onAllNodesWithContentDescription("Page 1 of 1").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aSecondDocumentAsksBeforeItReplacesTheFirst() {
        show()
        open(inLibrary(pdf("Contract", 2)))
        open(inLibrary(pdf("Bill", 1)))
        rule.shot("ask-replace")
        tap("Keep")
        assertEquals("Contract", model.attached.value?.name)
    }

    @Test
    fun workThatWasLeftStandsInTheHistory() {
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        rule.runOnUiThread { model.input.value = "Which papers do I need for" }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.until { model.history.value.size == 1 }
        rule.onNodeWithText("Not sent yet", substring = true).performScrollTo()
        rule.shot("ask-draft")
        rule.onNodeWithText("Which papers do I need for").performClick()
        rule.until { model.chat.value != null }
        assertEquals("Which papers do I need for", model.input.value)
    }

    /** A private document leaves no draft, so the user is asked. */
    @Test
    fun leavingATextAboutALockedDocumentIsAsked() {
        ai.answers += "Fine."
        val doc = runBlocking { library.add(pdf("Diagnosis", 1)) { it.copy(lock = ItemLock("1234", false)) } }
        show()
        open(doc)
        rule.runOnUiThread { model.input.value = "Is it serious?" }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Leave this chat?").assertExists()
        // The chat itself is kept.
        rule.onNodeWithText("Answers stay in the history.", substring = true).assertExists()
        rule.shot("ask-leave-text")
        tap("Stay")
        send("Is it serious?")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.until { model.history.value.size == 1 }
        rule.onNodeWithText("Is it serious?", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Locked", substring = true).performScrollTo()
        // The PIN comes first.
        rule.onNodeWithText("Diagnosis").performClick()
        rule.waitForIdle()
        assertNull(model.chat.value)
        rule.shot("ask-locked")
    }

    @Test
    fun aChatThatCannotBeOpenedSaysSoWhereItIsSeen() {
        show()
        rule.runOnUiThread { model.say("This chat can't be opened.") }
        rule.onNodeWithText("Bedtime story").performScrollTo()
        rule.onNodeWithText("This chat can't be opened.").assertIsDisplayed()
    }

    @Test
    fun theAnswerGetsTheRoomOfTheKeyboard() {
        ai.answers += "Fine."
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        // Ready to type.
        rule.onNode(hasSetTextAction()).assertIsFocused()
        send("Hello")
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun suggestionsAreReadableWithLargeText() {
        ai.answers += listOf("Fine.", """{"suggestions":["Explain the deposit in detail","List the dates","Write a reply"]}""")
        show(font = 2f)
        rule.runOnUiThread(model::startWithoutDocument)
        send("Hello")
        rule.until { model.suggestions.value.size == 3 }
        val lines = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("Explain the deposit in detail").performScrollTo().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
        assertFalse(lines.single().hasVisualOverflow)
        rule.shot("ask-suggestions-large")
    }

    @Test
    @Config(sdk = [30])
    fun anOlderPhoneSaysThatTheTextWasCopied() {
        ai.answers += "Fine."
        show()
        rule.runOnUiThread(model::startWithoutDocument)
        send("Hello")
        tap("Copy")
        assertEquals("Text copied", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun partsOfPicturesFollowTheirSize() {
        val doc = Attached("Scan", List(20) { n -> Attachment(File(app.cacheDir, "s$n.jpg").apply { outputStream().channel.use { it.write(java.nio.ByteBuffer.wrap(byteArrayOf(1)), 2L * 1024 * 1024 - 1) } }, "image/jpeg") }, 20)
        rule.setContent { PrintJetTheme(darkTheme = false) { Surface { AskPart(model, TooBig("Too big.", doc, TooBig.Where.FIRST)) } } }
        rule.onNodeWithText("11 pages").assertExists()
        rule.onNodeWithText("Use").assertIsEnabled()
        rule.onNodeWithText("To page").performTextReplacement("12")
        rule.onNodeWithText("About 24 MB: up to 22 at once").assertExists()
        rule.onNodeWithText("Use").assertIsNotEnabled()
        assertEquals(12, pageLimit(doc, 0.6))
    }

    @Test
    fun rangesOfPagesAndText() {
        assertEquals(600, likelyPages(700, 1000, 600))
        assertEquals(50, likelyPages(100, 2 * Claude.MAX_BYTES, 600))
        assertEquals(1, likelyPages(1, 50 * Claude.MAX_BYTES, 600))
        assertEquals(2..8, moveRange(4..8, 2))
        assertEquals(4..12, moveRange(4..8, 12))
        assertEquals(5..12, moveRange(4..12, 5))
        assertEquals(4..11, moveRange(4..12, 11))

        val text = "One line\n\n" + "word ".repeat(400) + "\n" + "x".repeat(2000)
        val pieces = TextPieces(text)
        assertEquals(text, pieces.starts.indices.joinToString("") { text.substring(pieces.range(it)) })
        assertTrue(pieces.starts.indices.all { pieces.range(it).count() <= 600 })
        assertEquals(0, pieces.at(3))
        assertEquals(pieces.starts.lastIndex, pieces.at(text.length))
        assertEquals("One line\n\nword", text.substring(TextPieces.firstWords(text)))
        assertEquals(text.indices, TextPieces.fill(text, 50, 10_000))
        assertFalse(text.substring(TextPieces.fill(text, 0, 1002)).endsWith("wo"))
        assertTrue(TextPieces.fill(text, 0, 1002).count() <= 1002)
    }
}
