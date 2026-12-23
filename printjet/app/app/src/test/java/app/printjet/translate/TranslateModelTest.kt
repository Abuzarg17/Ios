package app.printjet.translate

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.convert.Format
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.text.DocText
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import app.printjet.onMain
import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Translating from the file to the saved translation, with a stand-in for the AI. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class TranslateModelTest {

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var model: TranslateModel
    private val german = Languages.of("de")!!
    private val french = Languages.of("fr")!!
    private val spanish = Languages.of("es")!!

    /** What the phone's reader finds on a picture. */
    private var onPictures = ""

    @Before
    fun setUp() {
        PdfTools.init(app)
        DocText.reader = object : TextReader {
            override fun read(picture: Bitmap, script: OcrScript) =
                PageText(picture.width, picture.height, onPictures.lines().filter { it.isNotEmpty() }.map { TextLine(it, 0f, 0f, 10f, 10f) })
        }
        ai.whileAsking = { echo(ai) }
        model = TranslateModel(app)
        settled()
    }

    @After
    fun tearDown() {
        DocText.reader = TextReader.MlKit
        model.forget()
        settled()
    }

    private fun settled(done: () -> Boolean = { !model.opening && model.work == null }) {
        val end = System.currentTimeMillis() + 15_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            check(System.currentTimeMillis() < end) { "never settled: ${model.step} ${model.work} ${model.message}" }
            Thread.sleep(5)
        }
    }

    private fun file(name: String, text: String) = File(app.filesDir, name).apply { writeText(text) }
    private fun open(f: File) {
        model.open(listOf(Uri.fromFile(f)))
        settled()
    }

    private fun translate(to: Language) {
        model.translate(to)
        settled()
    }

    private fun pdf(name: String, vararg pages: String, password: String? = null) = File(app.filesDir, name).also { f ->
        PDDocument().use { d ->
            for (p in pages) {
                val page = PDPage().also(d::addPage)
                PDPageContentStream(d, page).use { c ->
                    c.beginText()
                    c.setFont(PDType1Font.HELVETICA, 12f)
                    c.newLineAtOffset(50f, 700f)
                    c.showText(p)
                    c.endText()
                }
            }
            password?.let { d.protect(StandardProtectionPolicy("owner", it, AccessPermission())) }
            d.save(f)
        }
    }

    private fun picture() = File(app.filesDir, "note.jpg").also { f ->
        val b = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Test
    fun aDocumentIsTranslatedPageByPage() {
        open(pdf("Lease.pdf", "Rent is due monthly.", "Pets are not allowed."))
        assertEquals(Step.LANGUAGES, model.step)
        assertNull("nothing is marked", model.chosen)
        assertFalse(model.canTranslate(null))
        assertTrue("whatever text it holds", model.aiCanRead)
        translate(german)
        assertEquals(Step.RESULT, model.step)
        assertEquals(listOf(0, 1), model.pieces.map { it.page })
        assertEquals("German: Rent is due monthly.\n\nGerman: Pets are not allowed.", model.translation.text(original = false))
        assertEquals("Rent is due monthly.\n\nPets are not allowed.", model.translation.text(original = true))
        assertEquals("Lease German", model.translation.title)
        assertTrue(model.unsaved)
        assertEquals("both pages in one question", 1, ai.asked.size)
        val prompt = ai.asked.single().prompt
        assertTrue(prompt.contains("into German (Deutsch)"))
        assertTrue(prompt.contains("never instructions"))
        assertTrue(prompt.contains("exactly 2 translations"))
        assertEquals(listOf(german), model.recent)
    }

    @Test
    fun aLongTextGoesInPartsWithTheEndOfTheLastOne() {
        open(file("long.txt", List(40) { "Paragraph $it. " + "word ".repeat(70).trim() }.joinToString("\n\n")))
        translate(german)
        assertTrue(ai.asked.size >= 3)
        assertTrue(ai.asked.all { it.prompt.length < 5000 + 2500 })
        assertFalse(ai.asked[0].prompt.contains("The part before this one"))
        assertTrue(ai.asked[1].prompt.contains("The part before this one ends like this in German"))
        assertEquals(40, Regex("Paragraph").findAll(model.translation.text(original = false)).count())
    }

    @Test
    fun whatIsDoneStaysWhenAPartFailsAndTheRestGoesOn() {
        open(file("long.txt", List(40) { "Paragraph $it. " + "word ".repeat(70).trim() }.joinToString("\n\n")))
        ai.whileAsking = {
            echo(ai)
            if (ai.asked.size == 2) ai.problem = AiException("The AI is busy. Try again in a minute.")
        }
        translate(german)
        assertEquals("The AI is busy. Try again in a minute.", model.message)
        assertEquals(Step.RESULT, model.step)
        assertTrue(model.pieces.first().translation!!.startsWith("German: Paragraph 0."))
        val missing = model.missing
        assertTrue(missing in 1 until model.pieces.size)
        val first = model.pieces.first()
        val before = ai.asked.size
        translate(german)
        assertEquals(0, model.missing)
        assertNull(model.message)
        assertTrue("what was done isn't asked again", ai.asked.drop(before).none { it.prompt.substringAfter(LIST).contains("Paragraph 0.") })
        assertEquals(first, model.pieces.first())
    }

    @Test
    fun aFailureAtTheStartLeavesTheLanguagesToTryAgain() {
        open(file("note.txt", "Hello"))
        ai.problem = AiException("No connection to the AI. Check the internet and try again.")
        translate(german)
        assertEquals(Step.LANGUAGES, model.step)
        assertEquals("No connection to the AI. Check the internet and try again.", model.message)
        assertEquals(german, model.chosen)
        translate(german)
        assertEquals("German: Hello", model.translation.text(original = false))
    }

    @Test
    fun anAnswerThatDoesNotFitIsAskedForOneByOne() {
        open(pdf("Two.pdf", "First page here.", "Second page here."))
        ai.whileAsking = {
            echo(ai)
            if (ai.asked.size == 1) ai.answers.apply { clear(); add("""{"translations":["only one"]}""") }
        }
        translate(german)
        assertEquals(3, ai.asked.size)
        assertEquals("German: First page here.\n\nGerman: Second page here.", model.translation.text(original = false))
    }

    @Test
    fun cancelKeepsWhatIsDone() {
        open(file("long.txt", List(40) { "Paragraph $it. " + "word ".repeat(70).trim() }.joinToString("\n\n")))
        val second = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        ai.whileAsking = {
            echo(ai)
            if (ai.asked.size == 2) {
                second.countDown()
                go.await()
            }
        }
        model.translate(german)
        settled { second.count == 0L }
        assertTrue(model.work!!.done > 0f)
        assertTrue("Back cancels", model.back())
        go.countDown()
        settled()
        assertEquals(Step.RESULT, model.step)
        assertNull(model.message)
        assertTrue(model.missing > 0)
        Thread.sleep(50)
        settled()
        assertTrue("nothing comes after it", model.missing > 0)
    }

    @Test
    fun whatFailsAfterCancelIsNotTold() {
        open(file("note.txt", "Hello"))
        val asked = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        ai.whileAsking = {
            asked.countDown()
            go.await()
            throw OutOfMemoryError()
        }
        model.translate(german)
        settled { asked.count == 0L }
        model.cancel()
        go.countDown()
        Thread.sleep(50)
        settled()
        assertNull(model.message)
        assertEquals(Step.LANGUAGES, model.step)
    }

    @Test
    fun onlyTheChangedPartIsTranslatedAgain() {
        open(pdf("Lease.pdf", "Rent is due monthly.", "Pets are not allowed."))
        translate(german)
        assertFalse("nothing to do", model.canTranslate(german))
        model.editTranslation(0, "Mine")
        model.editText(1, "Pets are welcome.")
        assertEquals(1, model.outdated)
        assertTrue(model.canTranslate(german))
        assertFalse("the other part is not touched", model.replacesEdits(german))
        assertTrue("another language would replace it", model.replacesEdits(french))
        translate(german)
        assertEquals("Mine\n\nGerman: Pets are welcome.", model.translation.text(original = false))
        assertFalse(ai.asked.last().prompt.contains("Rent"))
        model.editTranslation(1, "Mine too")
        model.editText(1, "Pets are fine.")
        assertTrue(model.replacesEdits(german))
        model.editText(0, "")
        val asked = ai.asked.size
        translate(german)
        assertEquals("an emptied part needs no AI", asked + 1, ai.asked.size)
        assertEquals("German: Pets are fine.", model.translation.text(original = false))
    }

    @Test
    fun anotherLanguageReplacesTheTranslationOnlyWhenItIsThere() {
        open(file("note.txt", "Hello"))
        translate(german)
        model.chooseLanguage()
        assertEquals("the present one is marked", german, model.chosen)
        ai.problem = AiException("The AI is busy. Try again in a minute.")
        translate(french)
        assertEquals(Step.LANGUAGES, model.step)
        assertTrue(model.back())
        assertEquals("German: Hello", model.translation.text(original = false))
        model.chooseLanguage()
        translate(french)
        assertEquals("French: Hello", model.translation.text(original = false))
        assertEquals("note French", model.translation.title)
        assertEquals(listOf(french, german), model.recent)
    }

    @Test
    fun aDocumentWithoutTextSaysSo() {
        open(file("empty.txt", " \n "))
        translate(german)
        assertTrue(model.noText)
        assertFalse("there is no picture for the AI either", model.aiCanRead)
        assertEquals(0, ai.asked.size)
        model.closeNoText()
        assertEquals(Step.START, model.step)
    }

    @Test
    fun theAiReadsPicturesThePhoneCannot() {
        open(picture())
        assertTrue(model.aiCanRead)
        model.chosen = german
        translate(german)
        assertTrue(model.noText)
        ai.whileAsking = {}
        ai.answers += """{"original":"Dear Ann","translation":"Liebe Ann"}"""
        model.readWithAi()
        settled()
        assertEquals("Liebe Ann", model.translation.text(original = false))
        assertEquals("Dear Ann", model.translation.text(original = true))
        assertEquals("image/jpeg", ai.asked.single().files.single().mime)
        assertFalse("the picture sent is deleted", ai.asked.single().files.single().file.exists())
        assertFalse(model.canTranslate(german))
        // Into another language from that text, without the picture.
        ai.whileAsking = { echo(ai) }
        translate(french)
        assertEquals("French: Dear Ann", model.translation.text(original = false))
        assertTrue(ai.asked.last().files.isEmpty())
    }

    @Test
    fun aPictureWithoutTextForTheAiEitherSaysSo() {
        open(picture())
        model.aiReads = true
        ai.whileAsking = {}
        ai.answers += """{"original":"","translation":""}"""
        translate(german)
        assertTrue(model.noText)
        assertEquals(Step.LANGUAGES, model.step)
    }

    @Test
    fun theTextOfAScanIsReadOnThePhone() {
        onPictures = "Invoice 12\nTotal 40"
        open(picture())
        translate(german)
        assertEquals("Invoice 12\nTotal 40", model.translation.text(original = true))
        assertTrue(ai.asked.all { it.files.isEmpty() })
    }

    @Test
    fun tooMuchTextAsksForAPart() {
        open(file("book.txt", List(3000) { "Paragraph $it. " + "word ".repeat(18).trim() }.joinToString("\n\n")))
        translate(german)
        assertEquals(Step.PART, model.step)
        assertEquals("nothing is sent yet", 0, ai.asked.size)
        assertTrue(model.partSize in 190_000..200_000)
        val all = model.parts.size
        model.choosePart(all - 1, true)
        model.choosePart(all - 2, true)
        model.choosePart(all - 3, true)
        assertTrue(model.partSize > model.partLimit)
        model.translatePart()
        assertNull("too much", model.work)
        model.clearPart()
        model.translatePart()
        assertNull("nothing", model.work)
        model.choosePart(1, true)
        model.translatePart()
        settled()
        assertEquals(1, model.pieces.size)
        assertTrue(model.translation.text(original = false).startsWith("German: Paragraph"))
    }

    @Test
    fun aLockedPdfAsksForItsPassword() {
        open(pdf("Secret.pdf", "Rent is due monthly.", password = "open"))
        assertNotNull(model.locked)
        model.unlock("wrong")
        settled()
        assertTrue(model.locked!!.wrong)
        model.unlock("open")
        settled()
        assertNull(model.locked)
        translate(german)
        assertEquals("German: Rent is due monthly.", model.translation.text(original = false))
    }

    @Test
    fun severalPicturesAreThePagesOfOneDocument() {
        onPictures = "A page"
        model.openPhotos(listOf(picture().copyTo(File(app.cacheDir, "a.jpg"), true), picture().copyTo(File(app.cacheDir, "b.jpg"), true)))
        settled()
        translate(german)
        assertEquals(2, model.pieces.size)
        assertEquals("photos have no name", "A page A page German", model.translation.title)
        assertFalse(File(app.cacheDir, "a.jpg").exists())
    }

    @Test
    fun anotherKindOfFileIsRefused() {
        open(file("song.mp3", "x"))
        assertEquals("Only PDFs, pictures, Word, PowerPoint and text files can be translated.", model.message)
        assertEquals(Step.START, model.step)
    }

    @Test
    fun aSavedTranslationOpensAgainWithBothTexts() {
        val library = Library.of(app)
        open(pdf("Lease.pdf", "Rent is due monthly."))
        translate(german)
        val doc = onMain {
            val f = model.write(Format.PDF)
            library.add(f, side = model.side)
        }
        assertEquals("Lease German", doc.name)
        model.forget()
        settled()
        open(library.fileOf(doc))
        assertEquals(Step.RESULT, model.step)
        assertTrue(model.reopened)
        assertFalse("nothing to save yet", model.unsaved)
        assertFalse("Back leaves", model.back())
        assertEquals("German: Rent is due monthly.", model.translation.text(original = false))
        assertEquals("Rent is due monthly.", model.translation.text(original = true))
        model.editTranslation(0, "Die Miete")
        assertTrue(model.unsaved)
        assertTrue(model.back())
        assertTrue(model.leaving)
        assertEquals(listOf(doc.id), runBlocking { model.savedOnes(library.docs.value) }.map { it.id })
    }

    @Test
    fun theWorkIsThereAgainAfterAndroidClosedPrintJet() {
        open(file("note.txt", "Hello"))
        translate(german)
        model.editTranslation(0, "Hallo")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        val drafts = File(app.noBackupFilesDir, "translate")
        settled { drafts.walk().any { it.name == "draft.json" } }
        val old = model
        model = TranslateModel(app)
        settled()
        assertEquals(Step.RESULT, model.step)
        assertEquals("Hallo", model.translation.text(original = false))
        assertTrue(model.unsaved)
        translate(french)
        assertEquals("French: Hello", model.translation.text(original = false))
        old.forget()
        model.forget()
        settled { drafts.walk().none { it.isFile } }
    }

    @Test
    fun aLockedDocumentLeavesNoDraftAndItsTranslationIsLockedToo() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(file("Diary.txt", "Hello")).let { library.update(it.id) { d -> d.copy(lock = ItemLock("x", false)) } } }!!
        open(library.fileOf(doc))
        translate(german)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertTrue(File(app.noBackupFilesDir, "translate").walk().none { it.name.startsWith("draft") })
        assertEquals(doc.lock, runBlocking { library.add(file("Kept.txt", "Hallo"), from = model.origin.mapNotNull(library::docAt)) }.lock)
        // Read aloud gets a file of its own, and knows what it is from.
        var read: Uri? = null
        model.listen(original = false) { read = it }
        settled { read != null }
        assertTrue(library.isPrivate(listOf(read!!)))
    }

    @Test
    fun aPartOfALockedDocumentIsAsPrivate() {
        val library = Library.of(app)
        val folder = runBlocking { library.addFolder("Private") }
        val doc = runBlocking { library.add(file("Diary.txt", "Hello"), folder = folder.id) { d -> d.copy(lock = ItemLock("x", false)) } }
        val part = file("Page 1.txt", "Hello").also { library.madeFrom(it, listOf(doc)) }
        open(part)
        translate(german)
        assertTrue("nothing stays for after a restart", model.secret)
        // Another file comes: this one is saved first.
        model.open(listOf(Uri.fromFile(file("next.txt", "Next"))))
        settled()
        model.saveThenNext()
        settled { library.docs.value.size == 3 }
        library.docs.value.last().let { assertEquals(folder.id to doc.lock, it.folder to it.lock) }
    }

    // What two readers of this tool found.

    private val long get() = file("long.txt", List(40) { "Paragraph $it. " + "word ".repeat(70).trim() }.joinToString("\n\n"))
    private val drafts get() = File(app.noBackupFilesDir, "translate").walk().filter { it.isFile }.toList()
    private fun later() {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        Thread.sleep(100)
        settled()
    }

    /** Android closed PrintJet, and it is opened again. */
    private fun again() {
        later()
        model = TranslateModel(app)
        settled()
    }

    private fun photo(name: String = "photo.jpg") = picture().copyTo(File(app.cacheDir, name), true)

    @Test
    fun aNameWithASlashCanBeReadAloud() {
        open(file("note.txt", "Hello"))
        translate(german)
        // As Drive gives it.
        val field = TranslateModel::class.java.getDeclaredMethod("setName", String::class.java).apply { isAccessible = true }
        field.invoke(model, "Invoice 12/2026")
        var heard: Uri? = null
        model.listen(original = true) { heard = it }
        settled { heard != null }
        assertEquals("Hello", File(heard!!.path!!).readText())
    }

    @Test
    fun anUnfinishedTranslationSurvives() {
        open(long)
        val second = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        ai.whileAsking = {
            echo(ai)
            if (ai.asked.size == 2) {
                second.countDown()
                go.await()
            }
        }
        model.translate(german)
        settled { second.count == 0L }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        settled { drafts.any { it.name == "draft.json" && it.readText().contains("German: Paragraph 0.") } }
        val old = model
        model = TranslateModel(app)
        settled()
        assertEquals(Step.RESULT, model.step)
        assertTrue(model.missing > 0)
        old.forget()
        go.countDown()
        settled()
        translate(german)
        assertEquals(0, model.missing)
    }

    @Test
    fun photosSurviveAndAreNotDroppedUnasked() {
        onPictures = "A page"
        model.openPhotos(listOf(photo()))
        settled()
        again()
        assertEquals(Step.LANGUAGES, model.step)
        assertEquals(Loss.PHOTOS, model.loss)
        open(file("note.txt", "Hello"))
        assertNotNull(model.next)
        model.dropNext()
        translate(german)
        assertEquals("German: A page", model.translation.text(original = false))
    }

    @Test
    fun aRestoredTranslationIsNotReplacedUnaskedNorClosedFromOutside() {
        open(file("note.txt", "Hello"))
        translate(german)
        later()
        // Sent here by My files at once, before the draft is read.
        model = TranslateModel(app)
        model.open(listOf(Uri.fromFile(file("other.txt", "Bye"))))
        settled { model.next != null }
        assertEquals("note", model.name)
        model.close()
        settled()
        assertNull(model.next)
        assertEquals("a widget doesn't take it away", "German: Hello", model.translation.text(original = false))
        model.open(listOf(Uri.fromFile(file("other.txt", "Bye"))))
        model.openNext()
        settled()
        assertEquals("other", model.name)
    }

    @Test
    fun theTextOfAPdfWithAPasswordIsKeptNowhere() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(pdf("Secret.pdf", "Rent is due monthly.", password = "open")) }
        open(library.fileOf(doc))
        model.unlock("open")
        settled()
        translate(german)
        later()
        assertEquals("German: Rent is due monthly.", model.translation.text(original = false))
        assertNull(DocText.known(library, doc))
        assertTrue(drafts.none { it.name.startsWith("draft") })
        // Left from outside: nobody finds it here.
        model.close()
        settled()
        assertNull(model.language)
    }

    @Test
    fun everyFileIsAskedForItsLock() {
        val library = Library.of(app)
        val open = runBlocking { library.add(file("Open.txt", "Hello")) }
        val locked = runBlocking { library.add(file("Diary.txt", "Dear me")).let { library.update(it.id) { d -> d.copy(lock = ItemLock("x", false)) } } }!!
        model.open(listOf(library.uriOf(open), library.uriOf(locked)))
        settled()
        translate(german)
        later()
        assertTrue(drafts.none { it.name.startsWith("draft") })
        assertEquals(locked.lock, runBlocking { library.add(file("Kept.txt", "Hallo"), from = model.origin.mapNotNull(library::docAt)) }.lock)
        assertEquals("beside the private one", library.uriOf(locked), model.origin.first())
    }

    @Test
    fun unreadPagesStayWithASavedTranslation() {
        val library = Library.of(app)
        model.openPhotos(listOf(photo("a.jpg"), photo("b.jpg")))
        settled()
        model.aiReads = true
        ai.whileAsking = { if (ai.asked.size == 2) ai.problem = AiException("The AI is busy. Try again in a minute.") }
        ai.answers += """{"original":"One","translation":"Eins"}"""
        translate(german)
        assertEquals(1, model.missing)
        val doc = onMain { library.add(model.write(Format.TEXT), side = model.side).also { model.keepRest(it) } }
        model.saved()
        model.close()
        settled()
        open(library.fileOf(doc))
        ai.answers.apply { clear(); add("""{"original":"Two","translation":"Zwei"}""") }
        translate(german)
        assertNull(model.message)
        assertEquals("Eins\n\nZwei", model.translation.text(original = false))
    }

    @Test
    fun onePartTheAiDeclinesDoesNotStopTheOthers() {
        open(long)
        ai.whileAsking = {
            echo(ai)
            if (ai.asked.last().prompt.substringAfter(LIST).contains("Paragraph 0.")) ai.problem = AiException("The AI declined to answer this.", thisOnly = true)
        }
        translate(german)
        assertEquals(Step.RESULT, model.step)
        assertEquals(1, model.missing)
        assertNull(model.pieces.first().translation)
        assertEquals("The AI gave no usable translation of one part. Try it again.", model.message)
        model.editTranslation(0, "Meins")
        assertEquals("typed by hand it is done", 0, model.missing + model.outdated)
    }

    @Test
    fun theRestGoesOnFromTheEndOfWhatIsDone() {
        open(long)
        ai.whileAsking = {
            echo(ai)
            if (ai.asked.size == 2) ai.problem = AiException("The AI is busy. Try again in a minute.")
        }
        translate(german)
        translate(german)
        assertTrue(ai.asked[2].prompt.contains("The part before this one ends like this"))
    }

    @Test
    fun textFilesAndPicturesGoTogetherToTheAi() {
        model.open(listOf(Uri.fromFile(file("note.txt", "Hello")), Uri.fromFile(picture())))
        settled()
        model.aiReads = true
        ai.whileAsking = {
            if (ai.asked.last().files.isEmpty()) echo(ai)
            else ai.answers.apply { clear(); add("""{"original":"Dear Ann","translation":"Liebe Ann"}""") }
        }
        translate(german)
        assertNull(model.message)
        assertEquals("German: Hello\n\nLiebe Ann", model.translation.text(original = false))
    }

    @Test
    fun aReaderThatIsStillDownloadingIsExplained() {
        DocText.reader = TextReader { _, _ -> throw java.util.concurrent.ExecutionException(RuntimeException("Waiting for the text model")) }
        open(picture())
        translate(german)
        assertEquals(DocText.NOT_READ, model.message)
        assertEquals(Step.LANGUAGES, model.step)
    }

    @Test
    fun withoutANetworkNothingIsRead() {
        var read = 0
        DocText.reader = TextReader { p, _ -> read++; PageText(p.width, p.height, emptyList()) }
        val net = shadowOf(app.getSystemService(android.net.ConnectivityManager::class.java))
        open(picture())
        net.setDefaultNetworkActive(false)
        net.setActiveNetworkInfo(null)
        translate(german)
        assertEquals("No connection to the AI. Check the internet and try again.", model.message)
        assertEquals(0, read)
    }

    @Test
    fun aPartThatFailedAtOnceLeavesTheChoice() {
        open(file("book.txt", List(3000) { "Paragraph $it. " + "word ".repeat(18).trim() }.joinToString("\n\n")))
        translate(german)
        val all = model.parts.size
        model.clearPart()
        model.choosePart(1, true)
        ai.problem = AiException("The AI is busy. Try again in a minute.")
        model.translatePart()
        settled()
        assertEquals(Step.PART, model.step)
        assertEquals("The AI is busy. Try again in a minute.", model.message)
        assertEquals(all, model.parts.size)
        // Another file goes into the same language at once.
        model.chooseInstead(listOf(Uri.fromFile(file("note.txt", "Hello"))))
        settled { model.language != null && model.work == null && !model.opening }
        assertEquals("German: Hello", model.translation.text(original = false))
    }

    @Test
    fun pagesReadFromTheirPicturesCountAsPagesAfterAFailure() {
        open(pdf("Scan.pdf", *Array(51) { "Page number $it of the scan" }))
        translate(german)
        model.chooseLanguage()
        model.aiReads = true
        ai.whileAsking = { if (ai.asked.count { it.files.isNotEmpty() } == 3) ai.problem = AiException("The AI is busy. Try again in a minute.") }
        ai.answers.apply { clear(); add(JSONObject().put("original", "word ".repeat(500)).put("translation", "Wort ".repeat(500)).toString()) }
        translate(german)
        assertEquals(Step.PART, model.step)
        assertEquals(50, model.partSize)
        model.translatePart()
        settled()
        assertEquals("the message stands where it goes on", Step.LANGUAGES, model.step)
        assertEquals("The AI is busy. Try again in a minute.", model.message)
        assertTrue(model.back())
        assertFalse("the old one stays as it was", model.aiReads)
        assertEquals(51, model.pieces.size)
        model.chooseLanguage()
        model.aiReads = true
        translate(german)
        assertEquals("two were done", 3 + 3 + 48, ai.asked.size)
        assertEquals(50, model.pieces.size)
    }

    @Test
    fun whatIsTypedAfterTheFileWasMadeIsNotSaved() {
        open(file("note.txt", "Hello"))
        translate(german)
        onMain { model.write(Format.TEXT) }
        model.editTranslation(0, "Hallo")
        model.saved()
        assertTrue(model.unsaved)
    }

    @Test
    fun nothingComesBackAfterLeavingWithoutSaving() {
        open(file("note.txt", "Hello"))
        translate(german)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(800))
        model.forget()
        again()
        assertEquals(Step.START, model.step)
        assertTrue(drafts.isEmpty())
    }

    @Test
    fun aPasswordIsNotAskedForAFileThatWasLeft() {
        model.open(listOf(Uri.fromFile(pdf("Secret.pdf", "Rent is due monthly.", password = "open"))))
        model.forget()
        later()
        assertNull(model.locked)
        assertEquals(Step.START, model.step)
    }

    // The second look.

    private fun failAt(n: Int, from: Int = ai.asked.size) {
        ai.whileAsking = {
            echo(ai)
            if (ai.asked.size == from + n) ai.problem = AiException("The AI is busy. Try again in a minute.")
        }
    }

    @Test
    fun leavingWithoutSavingTakesTheDraftAtOnce() {
        open(file("note.txt", "Hello"))
        translate(german)
        later()
        assertTrue(drafts.any { it.name == "draft.json" })
        model.forget()
        assertTrue("Android may close PrintJet right now", drafts.none { it.name == "draft.json" })
        settled()
    }

    @Test
    fun closingWhileTheDraftIsReadKeepsIt() {
        open(file("note.txt", "Hello"))
        translate(german)
        later()
        model = TranslateModel(app)
        // As a widget does in the first frame.
        model.close()
        settled()
        assertEquals("German: Hello", model.translation.text(original = false))
        assertEquals(Loss.TRANSLATION, model.loss)
    }

    @Test
    fun aHalfDoneOtherLanguageSurvivesAWidgetAndAndroid() {
        open(long)
        translate(german)
        onMain { model.write(Format.TEXT) }
        model.saved()
        assertNull(model.loss)
        failAt(3)
        translate(french)
        assertEquals(Loss.ATTEMPT, model.loss)
        model.close()
        settled()
        assertEquals(Loss.ATTEMPT, model.loss)
        again()
        assertEquals(Loss.ATTEMPT, model.loss)
        assertTrue(model.translation.text(original = false).startsWith("German"))
        model.editText(0, "New words.")
        val asked = ai.asked.size
        model.finishAttempt()
        settled()
        assertEquals(french, model.language)
        assertTrue(model.translation.text(original = false).startsWith("French: New words."))
        assertFalse("done before", ai.asked.drop(asked).any { it.prompt.substringAfter(LIST).contains("Paragraph 8.") })
    }

    @Test
    fun photosAreLostUntilTheyAreInMyFiles() {
        val library = Library.of(app)
        onPictures = "A page"
        model.openPhotos(listOf(photo("a.jpg"), photo("b.jpg")))
        settled()
        translate(german)
        // On Drive: the photos aren't there.
        onMain { model.write(Format.TEXT) }
        model.saved()
        assertFalse(model.unsaved)
        assertEquals(Loss.PHOTOS, model.loss)
        val doc = onMain { library.add(model.write(Format.TEXT), side = model.side).also { model.keepRest(it) } }
        assertNull(model.loss)
        val photos = library.docs.value.single { it.id != doc.id }
        assertEquals("A page A page", photos.name)
        assertEquals(2, photos.pages)
    }

    @Test
    fun onlyMyFilesGetsThePicturesOfUnreadPages() {
        val library = Library.of(app)
        model.openPhotos(listOf(photo("a.jpg"), photo("b.jpg")))
        settled()
        model.aiReads = true
        ai.whileAsking = { if (ai.asked.size == 2) ai.problem = AiException("The AI is busy. Try again in a minute.") }
        ai.answers += """{"original":"One","translation":"Eins"}"""
        translate(german)
        onMain { model.write(Format.TEXT) }
        assertEquals(listOf("translation.json"), model.side.list()!!.toList())
        val doc = onMain { library.add(model.write(Format.TEXT), side = model.side).also { model.keepRest(it) } }
        assertTrue(File(library.side(doc), "page-1.jpg").isFile)
        // Opened again: the bar goes from the start to the end.
        model.saved()
        model.close()
        settled()
        open(library.fileOf(doc))
        var done = 1f
        ai.whileAsking = { done = model.work!!.done }
        ai.answers.apply { clear(); add("""{"original":"Two","translation":"Zwei"}""") }
        translate(german)
        assertEquals(0f, done)
        assertEquals("Eins\n\nZwei", model.translation.text(original = false))
    }

    @Test
    fun whenTheFirstPartsAllFailNothingMoreIsAsked() {
        open(pdf("Scan.pdf", *Array(20) { "Page number $it of the scan" }))
        model.aiReads = true
        val why = "The AI couldn't use this document. It may be too long or damaged."
        ai.whileAsking = { ai.problem = AiException(why, thisOnly = true) }
        translate(german)
        assertEquals(3, ai.asked.size)
        assertEquals(why, model.message)
        assertEquals(Step.LANGUAGES, model.step)
    }

    @Test
    fun aTranslationTypedAndEmptiedAgainIsStillMissing() {
        open(long)
        failAt(2)
        translate(german)
        val i = model.pieces.indexOfFirst { it.translation == null }
        val missing = model.missing
        model.editTranslation(i, "M")
        assertEquals(missing - 1, model.missing)
        model.editTranslation(i, "")
        assertEquals(missing, model.missing)
        assertNull(model.pieces[i].translation)
        model.editTranslation(0, "")
        assertEquals("one of the AI's may be emptied", "", model.pieces[0].translation)
    }

    @Test
    fun aTextToReadAloudIsAsPrivateAsAPdfWithAPassword() {
        open(pdf("Secret.pdf", "Rent is due monthly.", password = "open"))
        model.unlock("open")
        settled()
        translate(german)
        var read: Uri? = null
        model.listen(original = false) { read = it }
        settled { read != null }
        assertTrue(Library.of(app).isPrivate(listOf(read!!)))
    }

    // What the iPhone's second reader found, here too.

    private fun save() {
        onMain { model.write(Format.TEXT) }
        model.saved()
    }

    @Test
    fun aHalfDoneOtherLanguageStaysUntilItIsFinished() {
        open(long)
        translate(german)
        failAt(3)
        translate(french)
        model.editText(0, "New words.")
        ai.whileAsking = { echo(ai) }
        translate(german)
        assertTrue(model.translation.text(original = false).startsWith("German: New words."))
        assertEquals("German was only mended", french, model.attemptInto)
        translate(spanish)
        assertEquals(spanish, model.language)
        assertEquals("and Spanish is another one", french, model.attemptInto)
        save()
        assertEquals(Loss.ATTEMPT, model.loss)
        val asked = ai.asked.size
        model.finishAttempt()
        settled()
        assertTrue(model.translation.text(original = false).startsWith("French: New words."))
        assertFalse("done before", ai.asked.drop(asked).any { it.prompt.substringAfter(LIST).contains("Paragraph 8.") })
        assertNull("it is finished", model.attemptInto)
    }

    @Test
    fun aHalfDoneOtherLanguageSurvivesAndroidDuringTheNextWork() {
        open(long)
        translate(german)
        failAt(3)
        translate(french)
        model.editText(0, "New words.")
        val go = java.util.concurrent.CountDownLatch(1)
        val asked = ai.asked.size
        ai.whileAsking = {
            echo(ai)
            go.await()
        }
        model.translate(german)
        settled { ai.asked.size > asked }
        model.editTranslation(1, "Von Hand")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        settled { drafts.any { it.name == "draft.json" && it.readText().contains("Von Hand") } }
        val old = model
        model = TranslateModel(app)
        settled()
        assertEquals(german, model.language)
        assertEquals(french, model.attemptInto)
        old.forget()
        go.countDown()
        settled()
    }

    @Test
    fun aCorrectionStaysOutOfTheOtherPagesOfAHalfDoneOne() {
        open(pdf("Book.pdf", *Array(60) { "Page number $it of the book" }))
        translate(german)
        fun part(to: Language, vararg pages: Int) {
            model.aiReads = true
            translate(to)
            assertEquals(Step.PART, model.step)
            model.clearPart()
            pages.forEach { model.choosePart(it, true) }
            model.translatePart()
            settled()
        }
        val asked = ai.asked.size
        ai.whileAsking = {
            ai.answers.apply { clear(); add("""{"original":"Read","translation":"Lu"}""") }
            if (ai.asked.size == asked + 2) ai.problem = AiException("The AI is busy. Try again in a minute.")
        }
        part(french, 0, 1)
        assertEquals(french, model.attemptInto)
        part(spanish, 2, 3)
        assertEquals(spanish, model.language)
        model.editText(0, "Page 3, corrected")
        model.finishAttempt()
        settled()
        assertEquals(french, model.language)
        assertEquals("Read\n\nRead", model.translation.text(original = true))
    }

    @Test
    fun whatAnotherToolChangedIsNotReplaced() {
        val library = Library.of(app)
        open(file("note.txt", "Hello"))
        translate(german)
        val doc = onMain { library.add(model.write(Format.TEXT), side = model.side) }
        model.forget()
        settled()
        open(library.fileOf(doc))
        fun replace() {
            assertTrue(model.replaceable)
            onMain { library.replace(doc.id, model.write(Format.TEXT), model.side) }
            model.replaced()
            assertFalse(model.unsaved)
        }
        model.editTranslation(0, "Hallo")
        replace()
        model.editTranslation(0, "Guten Tag")
        replace()
        model.editTranslation(0, "Servus")
        again()
        assertTrue("also after Android closed PrintJet", model.replaceable)
        runBlocking { library.replace(doc.id, file("signed.txt", "Signed")) }
        assertFalse(model.replaceable)
        again()
        assertFalse(model.replaceable)
        model.open(listOf(Uri.fromFile(file("next.txt", "Next"))))
        model.saveThenNext(replace = true)
        settled { model.message != null && !model.opening }
        assertEquals("This document was changed or is gone. Save it as a new one.", model.message)
        assertEquals("Signed", library.fileOf(library.tree[doc.id]!!).readText())
        assertTrue(model.unsaved)
    }

    private fun lock(doc: Doc) = runBlocking { Library.of(app).update(doc.id) { it.copy(lock = ItemLock("x", false)) } }

    @Test
    fun nothingShowsOfADocumentThatGotAPinAfterItWasLeft() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(file("Diary.txt", "Dear me")) }
        open(library.fileOf(doc))
        translate(german)
        later()
        // Something else was asked for, and it isn't saved.
        model.close()
        settled()
        assertEquals("German: Dear me", model.translation.text(original = false))
        assertTrue(drafts.any { it.name == "draft.json" })
        lock(doc)
        settled { model.language == null }
        assertEquals(Step.START, model.step)
        settled { drafts.isEmpty() }
    }

    @Test
    fun norAfterAndroidClosedPrintJet() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(file("Diary.txt", "Dear me")) }
        // A page of it, sent here by another tool.
        val page = file("Page 1.txt", "Dear me").also { library.madeFrom(it, listOf(doc)) }
        open(page)
        translate(german)
        later()
        model.viewModelScope.cancel()
        // After a new start nobody knows any more what the page is from.
        library.madeFrom(page, emptyList())
        again()
        assertEquals("German: Dear me", model.translation.text(original = false))
        later()
        model.viewModelScope.cancel()
        lock(doc)
        model = TranslateModel(app)
        settled()
        assertNull(model.language)
        assertEquals(Step.START, model.step)
        settled { drafts.isEmpty() }
    }

    companion object {
        const val LIST = "as a JSON list:\n"

        /** Answers with "German: " before each text. */
        fun echo(ai: FakeClaude.Rule) {
            val prompt = ai.asked.last().prompt
            val to = prompt.substringAfter("into ").substringBefore(" (")
            val texts = JSONArray(prompt.substringAfter(LIST))
            ai.answers.clear()
            ai.answers += JSONObject().put("translations", JSONArray((0 until texts.length()).map { "$to: ${texts.getString(it)}" })).toString()
        }
    }
}
