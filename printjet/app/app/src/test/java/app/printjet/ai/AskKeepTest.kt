package app.printjet.ai

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.FakeHttpServer
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.ScanPage
import app.printjet.text.DocText
import app.printjet.ui.Shortcut
import app.printjet.ui.Tool
import app.printjet.ui.pageLimit
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the chat keeps, what it must not keep, and where text and documents are when something goes wrong. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AskKeepTest {

    @get:Rule(order = 0)
    val ai = FakeClaude.Rule()

    @get:Rule(order = 1)
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val chats = File(app.noBackupFilesDir, "ask")
    private val library get() = Library.of(app)
    private val state = SavedStateHandle()
    private lateinit var model: AskModel

    @Before
    fun setUp() {
        PdfTools.init(app)
        ai.answers += "Fine"
        model = AskModel(app, state)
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

    /** Time for something that must not happen. */
    private fun settle() = repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }

    private fun pdf(name: String, pages: Int = 1, password: String? = null): File {
        val f = File(tmp.root, "$name.pdf")
        PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) }
        if (password != null) File(tmp.root, "open").let { f.renameTo(it); PdfTools.protect(it, f, password) }
        return f
    }

    private fun photo(name: String, color: Int = Color.GRAY): File = File(tmp.root, "$name.jpg").also { f ->
        f.outputStream().use { o -> Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 80, o) }
    }

    private fun text(name: String, text: String): File = File(tmp.root, name).apply { writeText(text) }

    private fun attach(vararg files: File) = open(*files.map(Uri::fromFile).toTypedArray())

    private fun open(vararg uris: Uri) {
        model.attach(uris.toList())
        waitFor("open") { !model.opening.value }
    }

    private fun take(vararg files: File) {
        model.attachPhotos(files.toList())
        waitFor("open") { !model.opening.value }
    }

    private fun ask(q: String) {
        val before = ai.asked.size
        val turns = model.turns.value.size
        model.ask(q)
        waitFor("answer") { model.writing.value == null }
        // An answer is followed by the request for follow-ups.
        if (model.turns.value.size > turns) waitFor("follow-ups") { ai.asked.size >= before + 2 }
    }

    /** The next question fails, and not the request for follow-ups that may be on its way. */
    private fun fails(e: AiException) {
        settle()
        ai.problem = e
    }

    /** Leaves the chat, and waits for its place in the history. */
    private fun leave(shown: Int) {
        model.closeChat()
        settle()
        waitFor("history") { model.history.value.size == shown }
    }

    private fun open(chat: SavedChat) {
        model.openSaved(chat)
        waitFor("open") { model.chat.value != null }
    }

    // Work that isn't sent yet.

    @Test
    fun aPhotoAndATextStayWhenTheChatIsLeft() {
        take(photo("p"))
        model.input.value = "What is this plant?"
        assertFalse("nothing is lost, so nobody is asked", model.loses())
        leave(1)
        val draft = model.history.value.single()
        assertEquals("Photo" to "", draft.title to draft.question)
        open(draft)
        assertEquals("What is this plant?", model.input.value)
        assertTrue(model.attached.value!!.files.single().file.exists())
        model.send()
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        leave(1)
        assertEquals("What is this plant?", model.history.value.single().question)
        assertFalse(File(model.history.value.single().dir, "draft.json").exists())
    }

    @Test
    fun aDocumentThatIsStillElsewhereLeavesNothingBehind() {
        attach(pdf("Letter"))
        leave(0)
        waitFor("deleted") { chats.listFiles().orEmpty().isEmpty() }
    }

    @Test
    fun aQuestionLeftWithoutItsAnswerStays() {
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        ai.whileAsking = { asked.countDown(); go.await(10, TimeUnit.SECONDS) }
        take(photo("p"))
        model.ask("What is it?")
        waitFor("asked") { asked.count == 0L }
        model.closeChat()
        go.countDown()
        waitFor("history") { model.history.value.size == 1 }
        settle()
        open(model.history.value.single())
        assertEquals("What is it?", model.input.value)
        assertTrue(model.attached.value!!.files.single().file.exists())
    }

    @Test
    fun theOpenChatComesBackAfterAndroidClosedPrintJet() {
        attach(pdf("Letter"))
        ask("One")
        model.input.value = "Half a quest"
        model.keepDraft()
        settle()
        val next = AskModel(app, SavedStateHandle(state.keys().associateWith { state.get<Any?>(it) }))
        waitFor("back") { next.chat.value != null }
        assertEquals(listOf("One", "Fine"), next.turns.value.map { it.text })
        assertEquals("Half a quest", next.input.value)
        assertEquals("Letter", next.title.value)
    }

    /** The camera is another app: Android closes PrintJet under it on small phones. */
    @Test
    fun aPhotoArrivesInTheChatItWasTakenFor() {
        attach(pdf("Letter"))
        ask("One")
        settle()
        val next = AskModel(app, SavedStateHandle(state.keys().associateWith { state.get<Any?>(it) }))
        next.attachPhotos(listOf(photo("p")))
        waitFor("photo") { next.attached.value != null }
        assertEquals(2, next.turns.value.size)
        assertEquals(model.chat.value, next.chat.value)
    }

    @Test
    fun aPrivateDocumentLeavesNoDraftAndSaysSoBefore() {
        val doc = runBlocking { library.add(pdf("Diagnosis")) { it.copy(lock = ItemLock("1234", false)) } }
        open(library.uriOf(doc))
        assertFalse(model.loses())
        model.input.value = "Is it serious?"
        assertTrue(model.loses())
        model.keepDraft()
        settle()
        assertFalse(File(model.chat.value!!, "draft.json").exists())
        assertTrue(AskModel(app, SavedStateHandle(state.keys().associateWith { state.get<Any?>(it) })).also { settle() }.chat.value == null)
    }

    @Test
    fun atTheStartFilesThatNothingShowsAreCleared() {
        attach(pdf("Letter"))
        ask("One")
        val used = model.turns.value[0].attached!!.files.single().file
        val dir = model.chat.value!!
        // Added and not asked about when Android closed PrintJet.
        val lost = File(dir, "doc-lost.pdf").apply { writeText("x") }
        Thread.sleep(5)
        AskModel(app)
        waitFor("cleared") { !lost.exists() }
        assertTrue(used.exists())
        assertEquals(1, chats.listFiles()!!.size)
    }

    // When there is no answer.

    @Test
    fun aTextForATaskComesBackWithTheTaskWhenTheAnswerFails() {
        model.start(AskTask.CHECK_GRAMMAR.request("English"))
        model.startWithoutDocument()
        fails(AiException("No connection.", retry = true))
        model.input.value = "He go home."
        model.send()
        waitFor("failed") { model.message.value != null }
        assertEquals("He go home.", model.input.value)
        assertEquals("Check for grammar", model.asking.value?.title)
        model.input.value = "He go home now."
        model.fix()
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("Check for grammar: He go home now.", model.turns.value[0].shown)
        assertEquals("", model.input.value)
    }

    @Test
    fun aTextForATaskComesBackAfterStop() {
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        ai.whileAsking = { asked.countDown(); go.await(10, TimeUnit.SECONDS) }
        model.start(Idea.RECIPE)
        model.input.value = "Potatoes and eggs"
        model.send()
        waitFor("asked") { asked.count == 0L }
        // Typed while the AI was thinking.
        model.input.value = "And for two?"
        model.stop()
        settle()
        go.countDown()
        waitFor("stopped") { model.writing.value == null }
        assertEquals("Potatoes and eggs\nAnd for two?", model.input.value)
        assertEquals("Recipe", model.asking.value?.title)
        assertNull(model.message.value)
    }

    @Test
    fun aStoppedAnswerGetsNoSuggestions() {
        val asked = CountDownLatch(1)
        val go = CountDownLatch(1)
        var extra = 0
        model.newClaude = {
            object : Claude("test") {
                override fun ask(turns: List<Turn>, onText: (String) -> Unit): String {
                    onText("Half an answer")
                    asked.countDown()
                    go.await(10, TimeUnit.SECONDS)
                    return "Half an answer"
                }
                override fun stop() = go.countDown()
                override fun extract(prompt: String, files: List<Attachment>, schema: JSONObject): JSONObject? = null.also { extra++ }
            }
        }
        model.startWithoutDocument()
        model.ask("Tell me all")
        waitFor("asked") { asked.count == 0L }
        model.stop()
        waitFor("stopped") { model.writing.value == null }
        settle()
        assertEquals("Half an answer", model.turns.value.last().text)
        assertEquals(0, extra)
    }

    @Test
    fun anAnswerWithoutAWordBeforeTheLimitIsTooMuch() {
        ai.answers.clear()
        ai.answers += Claude.CUT_OFF
        attach(pdf("Dense", 10))
        ask("Why?")
        assertNotNull(model.tooBig.value)
        assertEquals("Why?", model.input.value)
        assertFalse(File(model.chat.value!!, "chat.json").exists())
    }

    @Test
    fun aChatWithoutADocumentThatGotTooLongOffersANewOne() {
        model.startWithoutDocument()
        fails(AiException("Choose fewer pages.", tooBig = true))
        ask("One")
        assertEquals("This text is too long for the AI. Shorten it, then send it again.", model.message.value)
        ask("One")
        fails(AiException("Choose fewer pages.", tooBig = true))
        ask("Two")
        assertEquals(Fix.NEW_CHAT, model.fix.value)
        val old = model.chat.value
        model.fix()
        assertTrue(model.chat.value != old)
        assertEquals("Two", model.input.value)
        assertTrue(model.turns.value.isEmpty())
    }

    @Test
    fun anAnswerStaysWhenTheChatCannotBeKept() {
        model.startWithoutDocument()
        // Writing fails, as on a full phone.
        File(model.chat.value!!, "chat.json.part").mkdirs()
        ask("One")
        assertEquals(listOf("One", "Fine"), model.turns.value.map { it.text })
        assertEquals("This chat couldn't be kept in the history. The phone may be full.", model.message.value)
        assertEquals("", model.input.value)
    }

    @Test
    fun theTaskOfTheSheetIsForgottenOnceAFileWasLookedFor() {
        model.start(AskTask.SUMMARISE.request("English"))
        model.endChoosing(picked = true)
        // Nothing was picked there; the start screen's own button.
        model.startWithoutDocument()
        assertNull(model.asking.value)
    }

    // Parts of what is too big.

    @Test
    fun aRefusalSaysHowMuchFits() {
        fails(AiException("Too much.", tooBig = true, share = 0.4))
        attach(pdf("Dense", 10))
        ask("Why?")
        assertEquals(0.4, model.tooBig.value!!.share!!, 0.001)
        assertEquals(4, pageLimit(model.tooBig.value!!.doc, 0.4))
        // A part of a part is numbered as in the whole.
        model.choosePart()
        model.usePages(5, 8)
        waitFor("part") { model.attached.value == null && model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("pages 5 to 8", model.turns.value[0].attached?.part)
        fails(AiException("Too much.", tooBig = true))
        ask("And now?")
        ai.problem = null
        model.leaveTooBig()
        leave(1)

        fails(AiException("Too much.", tooBig = true))
        attach(pdf("Dense", 10))
        ask("Why?")
        model.choosePart()
        fails(AiException("Too much.", tooBig = true))
        model.usePages(4, 9)
        waitFor("refused again") { model.tooBig.value?.doc?.part == "pages 4 to 9" }
        model.choosePart()
        model.usePages(6, 7)
        waitFor("part") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("pages 6 to 7", model.turns.value[0].attached?.part)
        PDDocument.load(model.turns.value[0].attached!!.files.single().file).use { assertEquals(2, it.numberOfPages) }
    }

    @Test
    fun aPartOfASecondDocumentStaysInTheChatIfItFits() {
        attach(pdf("Contract", 2))
        ask("One")
        val chat = model.chat.value
        attach(text("Laws.txt", "word ".repeat(130_000)))
        assertEquals(TooBig.Where.ADDED, model.tooBig.value?.where)
        model.choosePart()
        model.useText("Only these words.")
        waitFor("part") { model.attached.value != null && !model.opening.value }
        assertEquals(chat, model.chat.value)
        assertEquals(2, model.turns.value.size)
        assertNull(model.cutting.value)
        ask("Compare them")
        assertEquals(2, ai.asked.last { it.prompt == "Compare them" }.files.size)
        assertTrue(model.turns.value[2].attached!!.files.single().file.path.startsWith(chat!!.path))
    }

    @Test
    fun cancellingWhileThePagesAreCutOutStaysInTheOldChat() {
        fails(AiException("Too much.", tooBig = true))
        attach(pdf("Dense", 400))
        ask("Why?")
        val chat = model.chat.value
        val asked = ai.asked.size
        model.choosePart()
        model.usePages(1, 390)
        model.leaveTooBig()
        assertFalse(model.opening.value)
        settle()
        waitFor("part gone") { chats.listFiles()!!.size == 1 }
        assertEquals(chat, model.chat.value)
        assertEquals("Why?", model.input.value)
        assertEquals("Dense", model.attached.value?.name)
        assertEquals(asked, ai.asked.size)
        assertNull(model.message.value)
    }

    @Test
    fun whatIsTypedMeanwhileMovesIntoTheNewChat() {
        attach(pdf("Dense", 10))
        fails(AiException("Too much.", tooBig = true))
        model.open(emptyList(), Shortcut.SUMMARISE)
        model.input.value = "And who signed it?"
        waitFor("refused") { model.tooBig.value != null }
        model.choosePart()
        model.usePages(1, 2)
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("And who signed it?", model.input.value)
    }

    // Private documents.

    @Test
    fun aChatStaysLockedWhenItsDocumentGotAPinLaterAndIsGone() {
        val doc = runBlocking { library.add(pdf("Diagnosis")) }
        open(library.uriOf(doc))
        ask("One")
        leave(1)
        runBlocking { library.update(doc.id) { it.copy(lock = ItemLock("1234", false)) } }
        waitFor("noted") { model.history.value.single().pinned == setOf(doc.id) }
        assertEquals(listOf(doc.id), model.pinned(model.history.value.single()).map { it.id })
        runBlocking { library.delete(listOf(doc.id)) }
        settle()
        val next = AskModel(app)
        waitFor("history") { next.history.value.size == 1 }
        val chat = next.history.value.single()
        assertEquals("Locked document", next.titleOf(chat))
        next.openSaved(chat)
        settle()
        assertNull(next.chat.value)
        assertTrue(next.message.value!!.startsWith("This chat can't be opened"))
    }

    @Test
    fun onlyTheDocumentThatHadThePinCounts() {
        val locked = runBlocking { library.add(pdf("Diagnosis")) { it.copy(lock = ItemLock("1234", false)) } }
        val plain = runBlocking { library.add(pdf("Menu")) }
        open(library.uriOf(locked))
        ask("One")
        open(library.uriOf(plain))
        ask("Two")
        leave(1)
        runBlocking { library.delete(listOf(plain.id)) }
        settle()
        val chat = model.history.value.single()
        assertEquals(listOf(locked.id), model.pinned(chat).map { it.id })
        open(chat)
        assertEquals(4, model.turns.value.size)
    }

    @Test
    fun aDocumentThatMovesIntoTheSafeTakesItsChatOutOfTheHistory() {
        val doc = runBlocking { library.add(pdf("Will")) }
        runBlocking { library.add(pdf("Menu")) }
        open(library.uriOf(doc))
        ask("One")
        leave(1)
        runBlocking { library.move(listOf(doc.id), Library.SAFE) }
        waitFor("hidden") { model.history.value.isEmpty() }
        assertEquals(1, chats.listFiles()!!.size)
        runBlocking { library.move(listOf(doc.id), null) }
        waitFor("back") { model.history.value.size == 1 }
        runBlocking { library.move(listOf(doc.id), Library.SAFE) }
        waitFor("hidden") { model.history.value.isEmpty() }
        // Nobody could find it any more.
        runBlocking { library.delete(listOf(doc.id)) }
        waitFor("deleted") { chats.listFiles()!!.isEmpty() }
    }

    @Test
    fun aChatAboutAPdfWithAPasswordIsNotKept() {
        attach(pdf("Payslip", 1, "sesame"))
        model.unlock("sesame")
        waitFor("open") { model.attached.value != null && !model.opening.value }
        assertFalse(model.kept.value)
        ask("How much?")
        assertTrue(model.loses())
        assertTrue(library.isPrivate(listOf(fileFor(Tool.SIGN)!!)))
        leave(0)
        waitFor("deleted") { chats.listFiles().orEmpty().isEmpty() }
    }

    /** It isn't in My files yet, so no document says that it is private. */
    @Test
    fun aChatAboutAScanForTheSafeIsNotKept() {
        model.openScan(listOf(ScanPage("1", photo("pass"))), secret = true)
        waitFor("open") { model.attached.value != null && !model.opening.value }
        assertFalse(model.kept.value)
        assertTrue(library.isPrivate(listOf(fileFor(Tool.SIGN)!!)))
        leave(0)
        waitFor("deleted") { chats.listFiles().orEmpty().isEmpty() }
    }

    @Test
    fun aChatIsKeptAgainOnceTheSafeDocumentIsRemoved() {
        val doc = runBlocking { library.add(pdf("Will"), folder = Library.SAFE) }
        open(library.uriOf(doc))
        assertFalse(model.kept.value)
        model.removeAttached()
        assertTrue(model.kept.value)
        ask("Something else")
        leave(1)
    }

    private fun fileFor(tool: Tool): Uri? {
        var made: Uri? = null
        var done = false
        CoroutineScope(Dispatchers.Main).launch { made = model.fileFor(model.document()!!, tool); done = true }
        waitFor("the file") { done }
        return made
    }

    @Test
    fun convertIsOnlyOfferedForWhatItCanTurnIntoSomething() {
        fun offered(file: File): List<Tool> {
            open(library.uriOf(runBlocking { library.add(file) }))
            val doc = model.document()!!
            assertNotNull("a text file of My files", model.original(doc))
            return model.tools(doc).also { model.removeAttached() }
        }
        assertEquals(listOf(Tool.CONVERT), offered(text("Notes.txt", "Buy paint")))
        assertEquals("nothing for a web page", emptyList<Tool>(), offered(text("Page.html", "<p>Buy paint</p>")))
    }

    @Test
    fun theCopyForAnotherToolGoesWithTheChat() {
        attach(photo("a"), photo("b"))
        ask("One")
        val copy = File(fileFor(Tool.SIGN)!!.path!!)
        assertTrue(copy.exists())
        leave(1)
        waitFor("deleted") { !copy.exists() }
    }

    // Documents.

    @Test
    fun morePicturesJoinThoseThatWait() {
        take(photo("a"))
        take(photo("b"))
        assertEquals("Photos" to 2, model.attached.value!!.let { it.name to it.pages })
        assertTrue(model.attached.value!!.files.all { it.file.exists() })
        ask("Compare them")
        assertEquals(2, ai.asked.first().files.size)
    }

    @Test
    fun anotherKindOfDocumentAsksBeforeItReplaces() {
        take(photo("a"))
        attach(pdf("Letter"))
        assertEquals("Letter", model.replacing.value?.name)
        assertEquals("Photo", model.attached.value?.name)
        model.replace(false)
        assertEquals("Photo", model.attached.value?.name)
        assertTrue(model.attached.value!!.files.single().file.exists())
        attach(pdf("Letter"))
        model.replace(true)
        assertEquals("Letter", model.attached.value?.name)
        assertNull(model.replacing.value)
    }

    @Test
    fun photosOfOtherThingsAreOtherDocuments() {
        take(photo("a", Color.RED))
        ask("One")
        leave(1)
        take(photo("b", Color.BLUE))
        ask("Two")
        assertTrue(model.aboutThis(model.history.value).isEmpty())
        leave(2)
        take(photo("a", Color.RED))
        assertEquals(listOf("One"), model.aboutThis(model.history.value).map { it.question })
    }

    @Test
    fun aMessageAboutMissingPicturesStays() {
        model.start(AskTask.SUMMARISE.request("English"))
        model.endChoosing(picked = true)
        model.attachPhotos(listOf(photo("a")))
        // As ui/Pictures.kt does it: after the pictures.
        model.say("2 pictures can't be read.")
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        assertEquals("2 pictures can't be read.", model.message.value)
    }

    /** Another app's files, each with its name, its kind and what to do before it is read. */
    class OtherFiles : ContentProvider() {
        val types = HashMap<String, String>()
        override fun onCreate() = true
        override fun getType(uri: Uri) = types[uri.lastPathSegment]
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }
        override fun insert(uri: Uri, v: ContentValues?) = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }

    private val others by lazy { Robolectric.buildContentProvider(OtherFiles::class.java).create("test.others").get() }

    private fun elsewhere(name: String, type: String, bytes: ByteArray, before: () -> Unit = {}): Uri {
        others.types[name] = type
        val uri = Uri.Builder().scheme("content").authority("test.others").appendPath(name).build()
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { before(); bytes.inputStream() }
        return uri
    }

    @Test
    fun everyTextFileIsRead() {
        open(elsewhere("Costs.csv", "text/csv", "Rent;640".toByteArray()))
        assertEquals("Costs", model.attached.value?.name)
        assertEquals("Rent;640", model.attached.value!!.files.single().file.readText())
        model.removeAttached()
        val word = File(tmp.root, "x.docx").also { Markdown.writeDocx("Dear Asha", it) }
        open(elsewhere("Letter v1.2", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", word.readBytes()))
        assertNull(model.message.value)
        assertTrue(model.attached.value!!.files.single().file.readText().contains("Dear Asha"))
    }

    @Test
    fun aSlowFileOfAChatThatWasLeftDoesNotTakeTheNewOneAway() {
        attach(pdf("Letter"))
        ask("One")
        val reading = CountDownLatch(1)
        val go = CountDownLatch(1)
        model.attach(listOf(elsewhere("Slow.txt", "text/plain", "Late".toByteArray()) { reading.countDown(); go.await(10, TimeUnit.SECONDS) }))
        waitFor("reading") { reading.count == 0L }
        model.closeChat()
        // The history doesn't wait for the file.
        waitFor("history") { model.history.value.size == 1 }
        open(model.history.value.single())
        attach(pdf("Second"))
        go.countDown()
        settle()
        assertEquals("Second", model.attached.value?.name)
        assertTrue(model.attached.value!!.files.single().file.exists())
    }

    @Test
    fun aSeeThroughPictureStandsOnWhite() {
        val f = File(tmp.root, "logo.png")
        f.outputStream().use { o -> Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { setPixel(3, 3, Color.BLACK) }.compress(Bitmap.CompressFormat.PNG, 100, o) }
        attach(f)
        val sent = android.graphics.BitmapFactory.decodeFile(model.attached.value!!.files.single().file.path)
        assertTrue(Color.red(sent.getPixel(150, 150)) > 240)
    }

    // The history, and Word files.

    @Test
    fun aChatIsNamedAfterItsDocumentOnceItHasOne() {
        model.startWithoutDocument()
        ask("What is a lease?")
        attach(pdf("Lease"))
        ask("And this?")
        leave(1)
        assertEquals("Lease" to "What is a lease?", model.history.value.single().let { it.title to it.question })
    }

    @Test
    fun anAnswerInPiecesIsOneWordFileAndTheChatKeepsItsPlace() {
        ai.answers.clear()
        ai.answers += listOf("Der Mietvertrag" + Claude.CUT_OFF, "{}", "beginnt im Mai.", "{}")
        attach(pdf("Lease"))
        model.start(AskTask.TRANSLATE.request("German"))
        waitFor("answer") { model.turns.value.size == 2 && model.writing.value == null }
        settle()
        model.goOn()
        waitFor("answer") { model.turns.value.size == 4 && model.writing.value == null }
        assertEquals(false to true, model.suitsWord(1) to model.suitsWord(3))
        val before = JSONObject(File(model.chat.value!!, "chat.json").readText()).getLong("time")
        Thread.sleep(20)
        var saved = false
        CoroutineScope(Dispatchers.Main).launch { saved = model.saveWord(3) }
        waitFor("saved") { saved }
        val word = library.fileOf(library.tree[model.turns.value[3].word]!!)
        assertEquals("Der Mietvertrag beginnt im Mai.", runBlocking { DocText.read(app, word).joinToString("\n").trim() })
        val after = JSONObject(File(model.chat.value!!, "chat.json").readText())
        assertEquals(before, after.getLong("time"))
        assertEquals(model.turns.value[3].word, after.getJSONArray("turns").getJSONObject(3).getString("word"))
    }

    // Languages, and Stop.

    @Test
    fun suggestionsComeInTheLanguageOfTheUser() {
        val phone = Locale.getDefault()
        try {
            Locale.setDefault(Locale("hi", "IN"))
            assertTrue(Suggestions.forDocument(emptyList(), null).contains("Write them in Hindi."))
            attach(pdf("Brief"))
            model.start(AskTask.SUMMARISE.request())
            waitFor("asked") { ai.asked.size == 2 }
            assertTrue(ai.asked[1].prompt.contains("Write them in Hindi."))
            ask("Wer hat das geschrieben?")
            waitFor("asked") { ai.asked.size == 4 }
            assertTrue(ai.asked[3].prompt.contains("the language of this sentence of mine: \"Wer hat das geschrieben?\""))
        } finally {
            Locale.setDefault(phone)
        }
    }

    @Test
    fun speechListensInTheLanguageOfTheKeyboard() {
        fun Intent.language() = getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)
        assertEquals("ru-RU", speechIntent(app, "ru-RU").language())
        assertEquals(listOf("ru-RU", "en-US"), speechIntent(app, "ru-RU").getStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES))
        for (none in listOf(null, "", "zz")) assertEquals("en-US", speechIntent(app, none).language())
        assertFalse(speechIntent(app, "en-GB").hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH))
    }

    @Test
    fun whatWasStoppedBeforeItWasSentIsNotSent() {
        var requests = 0
        FakeHttpServer { requests++; FakeHttpServer.Response(200) }.use { server ->
            val c = Claude("test-key", "http://127.0.0.1:${server.port}") {}
            c.stop()
            assertEquals("", c.ask(listOf(Turn(true, "One"))) {})
            assertEquals(0, requests)
        }
    }

    @Test
    fun theApiSaysHowMuchItReads() {
        val refusal = """{"error":{"type":"invalid_request_error","message":"prompt is too long: 1250000 tokens > 1000000 maximum"}}"""
        FakeHttpServer { FakeHttpServer.Response(400, refusal.toByteArray()) }.use { server ->
            val e = assertThrows(AiException::class.java) { Claude("test-key", "http://127.0.0.1:${server.port}") {}.ask(listOf(Turn(true, "One"))) {} }
            assertTrue(e.tooBig)
            assertEquals(0.8, e.share!!, 0.001)
        }
    }
}
