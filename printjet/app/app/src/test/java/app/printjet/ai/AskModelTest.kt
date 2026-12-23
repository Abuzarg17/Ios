package app.printjet.ai

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.FakeHttpServer
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.ui.Shortcut
import app.printjet.ui.Tool
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

/** The chat against a fake AI server: what is sent, what is kept, and what happens when it fails. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AskModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val chats = File(app.noBackupFilesDir, "ask")
    private val requests = Collections.synchronizedList(ArrayList<FakeHttpServer.Request>())
    private var reply: (Int) -> FakeHttpServer.Response = { answer("Hello **you**") }

    /** The small requests for what to ask next, which follow an answer by themselves. */
    private val suggesting = Collections.synchronizedList(ArrayList<FakeHttpServer.Request>())
    private var suggestions = "[]"
    /** Keeps the suggestions back until a test has seen that they are being asked for. */
    private var holdSuggestions: CountDownLatch? = null
    private val server = FakeHttpServer { r ->
        if (String(r.body).contains("\"json_schema\"") && String(r.body).contains("\"suggestions\"")) {
            suggesting += r
            holdSuggestions?.await(10, TimeUnit.SECONDS)
            answer("""{"suggestions":$suggestions}""")
        } else {
            requests += r
            reply(requests.size)
        }
    }
    private lateinit var model: AskModel

    @Before
    fun setUp() {
        PdfTools.init(app)
        model = newModel()
    }

    @After
    fun tearDown() = server.close()

    private fun newModel() = AskModel(app).also { it.newClaude = { Claude("test-key", "http://127.0.0.1:${server.port}") {} } }

    private fun event(json: String) = "event: x\ndata: $json\n\n"

    private fun answer(vararg texts: String, stop: String? = "end_turn") = FakeHttpServer.Response(200, buildString {
        append(event("""{"type":"message_start","message":{"id":"m"}}"""))
        append(event("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"secret"}}"""))
        for (t in texts) append(event(JSONObject().put("type", "content_block_delta").put("delta", JSONObject().put("type", "text_delta").put("text", t)).toString()))
        if (stop != null) append(event("""{"type":"message_delta","delta":{"stop_reason":"$stop"},"usage":{}}""") + event("""{"type":"message_stop"}"""))
    }.toByteArray())

    private fun error(code: Int, type: String, message: String = "internal words") =
        FakeHttpServer.Response(code, """{"type":"error","error":{"type":"$type","message":"$message"}}""".toByteArray())

    private fun pdf(name: String, pages: Int, password: String? = null): Uri {
        val f = File(tmp.root, "$name.pdf")
        PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) }
        if (password != null) File(tmp.root, "open").let { f.renameTo(it); PdfTools.protect(it, f, password) }
        return Uri.fromFile(f)
    }

    private fun picture(name: String): Uri {
        val f = File(tmp.root, "$name.jpg")
        f.outputStream().use { Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return Uri.fromFile(f)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            check(System.nanoTime() < end) { "timed out: $what" }
            Thread.sleep(10)
        }
    }

    private fun open(vararg uris: Uri) {
        model.open(uris.toList())
        waitFor("open") { !model.opening.value }
    }

    private fun ask(q: String) {
        model.ask(q)
        waitFor("answer") { model.writing.value == null }
    }

    private fun sent(i: Int) = JSONObject(String(requests[i].body))

    @Test
    fun asksAboutAPdfThenGoesOnWithAnotherDocument() {
        open(pdf("Letter", 2))
        ask("Summarize this.")
        assertEquals(listOf("Summarize this.", "Hello **you**"), model.turns.value.map { it.text })
        assertEquals("Letter", model.title.value)
        open(picture("a"), picture("b"))
        ask("And these?")

        val first = requests[0]
        assertEquals("/v1/messages", first.path)
        assertEquals("test-key", first.headers["x-api-key"])
        val body = sent(1)
        assertEquals("claude-sonnet-5-6", body.getString("model"))
        assertEquals("default", body.getString("fallbacks"))
        val m = body.getJSONArray("messages")
        assertEquals(listOf("user", "assistant", "user"), (0 until 3).map { m.getJSONObject(it).getString("role") })
        fun types(i: Int) = m.getJSONObject(i).getJSONArray("content").let { c -> (0 until c.length()).map { c.getJSONObject(it).getString("type") } }
        assertEquals(listOf("document", "text"), types(0))
        assertEquals(listOf("image", "image", "text"), types(2))
        // The start of the chat is sent unchanged, or the API couldn't reuse what it has read.
        assertEquals(sent(0).getJSONArray("messages").getJSONObject(0).toString(), m.getJSONObject(0).toString())
        assertEquals("ephemeral", body.getJSONObject("cache_control").getString("type"))
    }

    @Test
    fun keepsAnsweredChatsForTheNextRunAndDeletesThem() {
        open(pdf("Kept", 1))
        ask("One")
        model.closeChat()
        waitFor("history") { model.history.value.size == 1 }
        File(chats, "leftover").mkdirs()

        val next = newModel()
        waitFor("history") { next.history.value.size == 1 }
        assertFalse(File(chats, "leftover").exists())
        next.openSaved(next.history.value[0])
        waitFor("open") { next.turns.value.size == 2 }
        next.ask("Two")
        waitFor("answer") { next.turns.value.size == 4 && next.writing.value == null }
        assertEquals("document", sent(1).getJSONArray("messages").getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("type"))
        next.closeChat()
        waitFor("history") { next.chat.value == null && next.history.value.size == 1 }
        next.delete(next.history.value)
        waitFor("deleted") { chats.listFiles().orEmpty().isEmpty() }
    }

    @Test
    fun aChatWithoutAnAnswerLeavesNothingBehind() {
        open(pdf("Unused", 1))
        model.closeChat()
        waitFor("deleted") { chats.listFiles().orEmpty().isEmpty() }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun chatsWithoutADocument() {
        model.startWithoutDocument()
        ask("What is a promissory note?")
        assertEquals("What is a promissory note?", model.title.value)
        assertEquals(2, model.turns.value.size)
    }

    @Test
    fun aLockedPdfAsksForItsPasswordAndIsSentWithoutIt() {
        open(pdf("Locked", 1, "open sesame"))
        assertEquals(false, model.locked.value?.wrong)
        model.unlock("wrong")
        waitFor("open") { !model.opening.value }
        assertEquals(true, model.locked.value?.wrong)
        model.unlock("open sesame")
        waitFor("open") { !model.opening.value }
        assertNull(model.locked.value)
        val f = model.attached.value!!.files.single().file
        PDDocument.load(f).use { assertFalse(it.isEncrypted) }
        assertEquals(listOf(f), model.chat.value!!.listFiles()!!.toList())
    }

    @Test
    fun aFailureGivesTheQuestionAndTheDocumentBack() {
        reply = { error(401, "authentication_error") }
        open(pdf("Doc", 1))
        ask("Why?")
        assertEquals("Why?", model.input.value)
        assertEquals("Doc", model.attached.value?.name)
        assertTrue(model.turns.value.isEmpty())
        assertEquals("The AI key doesn't work any more. It has to be replaced in a new build.", model.message.value)
        assertEquals(1, requests.size)
    }

    @Test
    fun aBusyServerIsTriedAgainButNeverAfterPartOfAnAnswer() {
        reply = { n -> if (n < 3) error(529, "overloaded_error") else answer("Fine") }
        model.startWithoutDocument()
        ask("One")
        assertEquals("Fine", model.turns.value.last().text)
        assertEquals(3, requests.size)
        reply = { answer("Half an", stop = null) }
        ask("Two")
        assertEquals(4, requests.size)
        assertEquals("The connection broke off. Try again.", model.message.value)
        assertEquals("Two", model.input.value)
        assertEquals(2, model.turns.value.size)
    }

    @Test
    fun aRefusalShowsNoPartOfTheAnswer() {
        reply = { answer("Partly", stop = "refusal") }
        model.startWithoutDocument()
        ask("One")
        assertTrue(model.turns.value.isEmpty())
        assertEquals("The AI declined to answer this.", model.message.value)
    }

    @Test
    fun leavingWhileTheAiThinksKeepsEarlierAnswersOnly() {
        model.startWithoutDocument()
        ask("One")
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        reply = { asked.countDown(); go.await(10, TimeUnit.SECONDS); answer("Late") }
        model.ask("Two")
        waitFor("request") { asked.count == 0L }
        model.closeChat()
        assertNull(model.writing.value)
        go.countDown()
        waitFor("history") { model.history.value.size == 1 }
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(model.writing.value)
        assertTrue(model.turns.value.isEmpty())
        model.openSaved(model.history.value[0])
        waitFor("open") { model.turns.value.isNotEmpty() }
        assertEquals(listOf("One", "Hello **you**"), model.turns.value.map { it.text })
    }

    @Test
    fun stoppingGivesTheQuestionBackWhenNothingWasWritten() {
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        reply = { asked.countDown(); go.await(10, TimeUnit.SECONDS); answer("Late") }
        model.startWithoutDocument()
        model.ask("One")
        waitFor("request") { asked.count == 0L }
        model.stop()
        waitFor("stopped") { model.writing.value == null }
        go.countDown()
        assertEquals("One", model.input.value)
        assertNull(model.message.value)
        assertEquals(1, requests.size)
    }

    @Test
    fun aBrokenFileSaysSoOnTheStartScreen() {
        val f = File(tmp.root, "bad.pdf").apply { writeText("not a pdf") }
        open(Uri.fromFile(f))
        assertNull(model.chat.value)
        assertEquals("This file can't be read. It may be damaged.", model.message.value)
    }

    @Test
    fun aQuestionWithASchemaGivesJsonAndTriesAgain() {
        val schema = JSONObject("""{"type":"object","properties":{"shop":{"type":["string","null"]}},"required":["shop"],"additionalProperties":false}""")
        reply = { n -> if (n == 1) answer("""{"shop":""", stop = "schema_enforcement_failed") else answer("""{"shop":""", """"Corner Shop"}""") }
        val picture = File(tmp.root, "receipt.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val claude = Claude("test-key", "http://127.0.0.1:${server.port}") {}
        assertEquals("Corner Shop", claude.extract("Which shop?", listOf(Attachment(picture, "image/jpeg")), schema)?.getString("shop"))
        assertEquals(2, requests.size)
        val sent = JSONObject(String(requests[1].body))
        val format = sent.getJSONObject("output_config").getJSONObject("format")
        assertEquals("json_schema", format.getString("type"))
        assertEquals("object", format.getJSONObject("schema").getString("type"))
        val content = sent.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("image", content.getJSONObject(0).getString("type"))
        assertEquals("Which shop?", content.getJSONObject(1).getString("text"))
        assertFalse("nothing reads it again, and keeping it costs a quarter more", sent.has("cache_control"))
        // Half an answer is of no use here, unlike in a chat.
        reply = { answer("""{"shop":""", stop = "max_tokens") }
        val e = runCatching { claude.extract("Which shop?", emptyList(), schema) }.exceptionOrNull()
        assertEquals("This is too much for the AI at once. Choose fewer pages.", e?.message)
    }

    private fun text(name: String, text: String): Uri = Uri.fromFile(File(tmp.root, "$name.txt").apply { writeText(text) })

    private fun content(i: Int) = sent(i).getJSONArray("messages").let { m -> m.getJSONObject(m.length() - 1).getJSONArray("content") }

    /** Work of many questions goes by these marks: it goes on, stops, or is tried again later. */
    @Test
    fun aFailureSaysWhatItIsAbout() {
        fun failed(base: String = "http://127.0.0.1:${server.port}") = assertThrows(AiException::class.java) {
            Claude("test-key", base) {}.extract("Read this.", emptyList(), JSONObject())
        }
        reply = { error(400, "invalid_request_error", "Could not process image") }
        failed().let { assertTrue(it.message, it.thisOnly); assertFalse(it.retry) }
        reply = { error(404, "not_found_error", "model: x") }
        failed().let { assertFalse(it.message, it.thisOnly); assertFalse(it.retry) }
        reply = { error(529, "overloaded_error") }
        failed().let { assertFalse(it.message, it.thisOnly); assertTrue(it.retry) }
        // Nobody listens there.
        failed("http://127.0.0.1:1").let { assertFalse(it.message, it.thisOnly); assertTrue(it.retry) }
    }

    @Test
    fun aTaskWaitsForItsDocumentAndThenRuns() {
        model.start(AskTask.MAKE_SHORTER.request("English"))
        assertTrue(model.choosing.value)
        assertTrue(requests.isEmpty())
        model.endChoosing(picked = true)
        model.attach(listOf(pdf("Letter", 1)))
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("Make shorter", model.turns.value[0].shown)
        assertEquals(AskTask.MAKE_SHORTER.request("English").text, content(0).getJSONObject(1).getString("text"))
    }

    @Test
    fun aTaskGivenUpDoesNotRunLater() {
        model.start(AskTask.REWRITE.request("English"))
        model.endChoosing(picked = false)
        open(pdf("Letter", 1))
        assertTrue(requests.isEmpty())
        assertEquals("Letter", model.attached.value?.name)
    }

    @Test
    fun aTaskWithoutADocumentAsksForTheText() {
        model.start(AskTask.CHECK_GRAMMAR.request("English"))
        model.startWithoutDocument()
        assertEquals("Check for grammar", model.asking.value?.title)
        model.input.value = "He go home."
        model.send()
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertNull(model.asking.value)
        assertEquals("", model.input.value)
        assertEquals("Check for grammar: He go home.", model.turns.value[0].shown)
        assertTrue(content(0).getJSONObject(0).getString("text").endsWith("What I give you for it:\nHe go home."))
    }

    @Test
    fun aShortcutFromHomeRunsOnTheFile() {
        model.open(listOf(pdf("Bill", 1)), Shortcut.FIND_MISLEADING)
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("Find misleading info", model.turns.value[0].shown)
        assertTrue(model.direct)
    }

    @Test
    fun followUpsComeAfterTheAnswerAndGoWithTheNextQuestion() {
        suggestions = """["List the dates"," Make a table ","Who signed it?","list the dates","This one is far too long to be shown anywhere","Write a reply","Find the total"]"""
        open(pdf("Letter", 1))
        assertTrue("an opened document isn't sent by itself", suggesting.isEmpty())
        ask("Summarise this.")
        waitFor("suggestions") { model.suggestions.value.isNotEmpty() }
        assertEquals(listOf("List the dates", "Make a table", "Write a reply"), model.suggestions.value)
        assertFalse("only the answer goes along, not the document", String(suggesting[0].body).contains("\"document\""))
        ask("List the dates")
        waitFor("suggestions") { suggesting.size == 2 && model.suggestions.value.isNotEmpty() }
        // What was done isn't offered again.
        assertEquals(listOf("Make a table", "Write a reply", "Find the total"), model.suggestions.value)
        model.input.value = "Next"
        model.send()
        assertTrue(model.suggestions.value.isEmpty())
        waitFor("answer") { model.writing.value == null }
    }

    @Test
    fun tooFewSuggestionsAreNone() {
        suggestions = """["List the dates","Make a table"]"""
        model.startWithoutDocument()
        ask("Hello")
        waitFor("asked") { suggesting.size == 1 }
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(model.suggestions.value.isEmpty())
        assertNull(model.message.value)
    }

    @Test
    fun suggestionsForADocumentOnlyWhenAskedFor() {
        suggestions = """["One","Two","Three","Four","Five","Six","Seven"]"""
        open(pdf("Letter", 1))
        val seen = CountDownLatch(1).also { holdSuggestions = it }
        model.suggestForDocument()
        assertTrue(model.suggesting.value)
        seen.countDown()
        waitFor("suggestions") { !model.suggesting.value }
        assertEquals(listOf("One", "Two", "Three", "Four", "Five"), model.suggestions.value)
        assertTrue(String(suggesting[0].body).contains("\"document\""))
        model.removeAttached()
        assertTrue(model.suggestions.value.isEmpty())
    }

    @Test
    fun aCutOffAnswerGoesOn() {
        reply = { n -> if (n == 1) answer("First half", stop = "max_tokens") else answer("Second half") }
        model.startWithoutDocument()
        ask("Tell me everything")
        assertTrue(model.turns.value.last().cutOff)
        assertEquals("First half", model.turns.value.last().text)
        model.goOn()
        waitFor("answer") { model.turns.value.size == 4 && model.writing.value == null }
        assertEquals(listOf("Tell me everything", "First half", "Go on", "Second half"), model.turns.value.map { it.shown })
        assertFalse(model.turns.value.last().cutOff)
        model.closeChat()
        waitFor("history") { model.history.value.size == 1 }
        model.openSaved(model.history.value[0])
        waitFor("open") { model.turns.value.size == 4 }
        assertTrue(model.turns.value[1].cutOff)
        assertEquals("Go on", model.turns.value[2].label)
    }

    @Test
    fun aLongDocumentOffersAPartWhichGoesIntoANewChat() {
        open(pdf("Book", 605))
        val big = model.tooBig.value!!
        assertEquals(TooBig.Where.FIRST, big.where)
        assertNull(model.attached.value)
        assertTrue(requests.isEmpty())
        val chat = model.chat.value
        model.input.value = "Who wrote it?"
        model.choosePart()
        model.usePages(3, 7)
        waitFor("part") { model.attached.value != null && !model.opening.value }
        assertTrue(model.chat.value != chat)
        assertEquals("Who wrote it?", model.input.value)
        assertEquals("pages 3 to 7", model.attached.value?.part)
        PDDocument.load(model.attached.value!!.files.single().file).use { assertEquals(5, it.numberOfPages) }
        waitFor("old chat gone") { chats.listFiles().orEmpty().size == 1 }
    }

    @Test
    fun aWaitingTaskGoesAlongWithThePart() {
        model.start(AskTask.SUMMARISE.request("English"))
        model.endChoosing(picked = true)
        model.attach(listOf(text("Long", "word ".repeat(130_000))))
        waitFor("too big") { model.tooBig.value != null && !model.opening.value }
        model.choosePart()
        model.useText("Only these words.")
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("Summarise", model.turns.value[0].shown)
        val source = content(0).getJSONObject(0).getJSONObject("source")
        assertEquals("text/plain", source.getString("media_type"))
        assertEquals("Only these words.", source.getString("data"))
    }

    @Test
    fun whatTheAiItselfFindsTooLongOffersAPart() {
        reply = { error(400, "invalid_request_error", "prompt is too long: 1200000 tokens > 1000000 maximum") }
        open(pdf("Dense", 3))
        ask("Why?")
        assertEquals(TooBig.Where.FIRST, model.tooBig.value?.where)
        model.leaveTooBig()
        assertEquals("Dense", model.attached.value?.name)
        assertEquals("Why?", model.input.value)
        reply = { answer("Fine") }
        model.ask("Why?")
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
    }

    @Test
    fun aFailedTaskIsTriedAgainWithOneTap() {
        reply = { n -> if (n == 1) error(401, "authentication_error") else answer("Fine") }
        model.open(listOf(pdf("Doc", 1)), Shortcut.SIMPLIFY)
        waitFor("failed") { model.message.value != null && model.writing.value == null }
        assertEquals("", model.input.value)
        assertEquals(Fix.RETRY, model.fix.value)
        model.fix()
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("Simplify", model.turns.value[0].shown)
    }

    @Test
    fun theHistoryKnowsTheChatsAboutADocument() {
        val letter = pdf("Letter", 1)
        open(letter)
        ask("One")
        model.closeChat()
        waitFor("history") { model.history.value.size == 1 }
        model.startWithoutDocument()
        ask("Two")
        model.closeChat()
        waitFor("history") { model.history.value.size == 2 }
        open(letter)
        ask("Three")
        val saved = model.history.value
        assertEquals(listOf("One"), model.aboutThis(saved).map { it.question })
        assertEquals("Letter", model.aboutThis(saved).single().title)
        // Deleting everything keeps the chat that is open.
        model.delete(model.history.value)
        waitFor("deleted") { chats.listFiles().orEmpty().size == 1 }
        assertEquals(2, model.turns.value.size)
    }

    @Test
    fun aLongAnswerBecomesAWordFileInMyFiles() {
        reply = { answer("# Report on **spring**\n\n" + "Many words. ".repeat(30)) }
        model.startWithoutDocument()
        ask("Report")
        assertTrue(model.suitsWord(1))
        var saved: Boolean? = null
        CoroutineScope(Dispatchers.Main).launch { saved = model.saveWord(1) }
        waitFor("saved") { saved != null }
        assertEquals(true, saved)
        val doc = Library.of(app).tree[model.turns.value[1].word!!]!!
        assertEquals("Report on sprin", doc.name)
        assertEquals("docx", doc.extension)
        saved = null
        CoroutineScope(Dispatchers.Main).launch { saved = model.saveWord(1, Library.SAFE) }
        waitFor("saved") { saved != null }
        assertEquals("the tools were opened there", Library.SAFE, Library.of(app).tree[model.turns.value[1].word!!]!!.folder)
    }

    /** An answer can hold something of everything that was asked about; a part is no less private than the whole. */
    @Test
    fun whatComesOutOfAChatAboutALockedDocumentIsLockedToo() {
        val library = Library.of(app)
        val locked = runBlocking { library.add(File(pdf("Diagnosis", 1).path!!)) { it.copy(lock = ItemLock("1", false)) } }
        val plain = runBlocking { library.add(File(pdf("Menu", 1).path!!)) }
        reply = { answer("Many words. ".repeat(30)) }
        open(library.uriOf(locked))
        ask("What is it?")
        open(library.uriOf(plain))
        ask("And this?")
        var saved: Boolean? = null
        CoroutineScope(Dispatchers.Main).launch { saved = model.saveWord(3) }
        waitFor("saved") { saved != null }
        assertEquals("1", library.tree[model.turns.value[3].word]?.lock?.pin)
        assertEquals("the document itself, to be replaced there", library.uriOf(plain), file(Tool.SIGN))
        model.closeChat()

        val part = pdf("Page 2", 1)
        library.madeFrom(File(part.path!!), listOf(locked))
        open(part)
        ask("What is it?")
        val copy = file(Tool.SIGN)!!
        assertFalse("a part of it isn't the document", copy == library.uriOf(locked))
        assertTrue(library.isPrivate(listOf(copy)))
        // Known for later, too.
        model.closeChat()
        val chat = model.history.value.first()
        model.openSaved(chat)
        waitFor("the chat again") { model.document() != null }
        assertFalse(file(Tool.SIGN) == library.uriOf(locked))
    }

    /** The document for another tool. */
    private fun file(tool: Tool): Uri? {
        var made: Uri? = null
        var done = false
        CoroutineScope(Dispatchers.Main).launch { made = model.fileFor(model.document()!!, tool); done = true }
        waitFor("the file") { done }
        return made
    }

    @Test
    fun aShortAnswerNeedsNoWordFile() {
        model.startWithoutDocument()
        ask("Hello")
        assertFalse(model.suitsWord(1))
    }
}
