package app.printjet.ui

import android.app.Application
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.assertNotNull
import android.os.Looper
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.printjet.convert.Format
import app.printjet.convert.NoTextException
import app.printjet.docscan.TextReader
import app.printjet.files.Doc
import app.printjet.files.ItemLock
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.PageStore
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.screenRule
import app.printjet.share.FakeShareTools
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.until
import app.printjet.zip.Packed
import app.printjet.zip.Space
import app.printjet.zip.ZipModel
import app.printjet.zip.Zipper
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The ZIP tool with files of My files: what is packed and unpacked, where it goes, and what is asked. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ZipScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library.of(app) }
    private val shown = mutableListOf<String>()
    private val today = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date())
    private lateinit var model: ZipModel

    @Before
    fun setUp() {
        PdfTools.init(app)
        // Not from a ViewModelProvider: it keeps the application of the first test, with its folders.
        model = ZipModel(app)
    }

    @After
    fun tearDown() {
        Space.free = { it.usableSpace }
        DocText.reader = TextReader.MlKit
    }

    private fun show(dark: Boolean = false) = rule.setContent {
        PrintJetTheme(darkTheme = dark) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { ZipScreen(model, ToolHost({}, {}, show = { shown += it })) }
        }
    }

    private fun file(name: String, text: String = name) = File(app.cacheDir, "made/$name").apply { parentFile!!.mkdirs(); writeText(text) }

    private fun pdf(name: String, password: String? = null): File {
        val f = File(app.cacheDir, "made/$name.pdf").apply { parentFile!!.mkdirs() }
        PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) }
        if (password == null) return f
        return File(app.cacheDir, "made/locked/$name.pdf").apply { parentFile!!.mkdirs() }.also { PdfTools.protect(f, it, password) }
    }

    private fun add(f: File, folder: String? = null): Doc = runBlocking { library.add(f, folder = folder) }
    private fun folder(name: String, folder: String? = null): Doc = runBlocking { library.addFolder(name, folder) }
    private fun zip(name: String, password: String? = null, vararg files: Pair<String, File>): File =
        File(app.cacheDir, "made/$name").apply { parentFile!!.mkdirs() }.also { runBlocking { Zipper.pack(files.map { (p, f) -> Packed(p, f) }, it, password) } }

    private fun open(vararg docs: Doc) = rule.runOnIdle { model.open(docs.map(library::uriOf)) }
    private fun untilDone(n: Int = 1) = rule.until { shown.size == n && model.work.value == null }
    private fun entries(d: Doc) = java.util.zip.ZipFile(library.fileOf(d)).use { z -> z.entries().toList().map { it.name } }

    /** Everything in a folder, as paths. */
    private fun inside(folder: String): Set<String> = library.tree.under(folder).map { d ->
        (library.tree.around(d).dropWhile { it.id != folder }.drop(1).map { it.name } + if (d.isFolder) "${d.name}/" else d.fileName).joinToString("/")
    }.toSet()

    /**
     * What the password dialog does with its buttons. A dialog with a text field never comes to rest
     * in these tests (it isn't laid out), so nothing may wait for the screen while it is open.
     */
    private fun answer(password: String?) = rule.runOnUiThread { model.unlock(password) }

    @Test
    fun filesWithoutPdfsArePackedAtOnceIntoTheirFolder() {
        val bills = folder("Bills")
        val a = add(file("a.txt"), bills.id)
        val b = add(file("b.csv"), bills.id)
        show()
        rule.shot("zip-start")
        open(a, b)
        untilDone()
        val zip = library.tree[shown.single()]!!
        assertEquals(listOf("$today, Archive 1.zip", bills.id), listOf(zip.fileName, zip.folder))
        assertEquals(listOf("a.txt", "b.csv"), entries(zip))
        // The number goes on through the day, also when the first one is gone.
        runBlocking { library.delete(listOf(zip.id)) }
        open(a)
        untilDone(2)
        assertEquals("$today, Archive 2", library.tree[shown.last()]!!.name)
        runBlocking { library.add(library.fileOf(library.tree[shown.last()]!!), "$today, Archive 3", bills.id) }
        open(a)
        untilDone(3)
        assertEquals("a taken name is passed over", "$today, Archive 4", library.tree[shown.last()]!!.name)
        // A new day starts at 1.
        app.getSharedPreferences("printjet-zip", 0).edit().putString("day", "2026-01-01").commit()
        val c = add(file("c.txt"))
        open(c)
        untilDone(4)
        assertEquals(listOf("$today, Archive 1", null), library.tree[shown.last()]!!.let { listOf(it.name, it.folder) })
        assertTrue("nothing is left behind", File(app.cacheDir, "zip").list().isNullOrEmpty())
    }

    @Test
    fun aFolderKeepsItsStructureAndItsPdfsGoInAsChosen() {
        val house = folder("House")
        val inner = folder("2026", house.id)
        folder("Empty", house.id)
        add(pdf("Rent"), inner.id)
        add(file("notes.txt"), house.id)
        val gone = add(file("old.txt"), house.id)
        runBlocking { library.bin(listOf(gone.id)) }
        model.formatsOf = { if (it == Kind.PDF) Format.entries.reversed() else emptyList() }
        model.convert = { f, to, dir, name, onProgress ->
            assertEquals("Rent.pdf", f.name)
            onProgress(0.5f)
            (1..2).map { File(dir, "${name}_$it.${to.extension}").apply { writeText("page $it") } }
        }
        show(dark = true)
        open(house)
        rule.until { model.formats.value.isNotEmpty() && model.work.value == null }
        assertEquals("in the usual order", Format.entries, model.formats.value)
        rule.onNodeWithText("PDF").assertIsSelected()
        rule.onNodeWithText("2 files · ", substring = true).assertExists()
        rule.shot("zip-format-dark")
        rule.onNodeWithText("JPG").performClick()
        rule.onNodeWithText("Create ZIP").performClick()
        untilDone()
        assertEquals(setOf("House/2026/Rent_1.jpg", "House/2026/Rent_2.jpg", "House/Empty/", "House/notes.txt"), entries(library.tree[shown.last()]!!).toSet())
        rule.onNodeWithText("PDF").performClick()
        rule.onNodeWithText("Create ZIP").performClick()
        untilDone(2)
        assertTrue("House/2026/Rent.pdf" in entries(library.tree[shown.last()]!!))
    }

    @Test
    fun aDocumentWithoutTextGoesInAsAPdf() {
        val house = folder("House")
        for (name in listOf("Letter", "Photo", "Cat")) add(pdf(name), house.id)
        model.formatsOf = { listOf(Format.TEXT) }
        model.convert = { _, to, dir, name, _ ->
            if (name != "Letter") throw NoTextException()
            listOf(File(dir, "$name.${to.extension}").apply { writeText("Dear Ann") })
        }
        show()
        open(house)
        rule.until { model.formats.value.isNotEmpty() && model.work.value == null }
        rule.onNodeWithText("Text").performClick()
        rule.onNodeWithText("Create ZIP").performClick()
        rule.until { model.done.value?.note != null }
        rule.shot("zip-no-text")
        rule.onNodeWithText("Packed, but not all as Text").assertExists()
        rule.onNodeWithText("“Photo”, “Cat”. They are in the ZIP as PDFs.", substring = true).assertExists()
        rule.onNodeWithText("Show ZIP").performClick()
        untilDone()
        assertEquals(setOf("House/Letter.txt", "House/Photo.pdf", "House/Cat.pdf"), entries(library.tree[shown.single()]!!).toSet())
    }

    @Test
    fun aPageThatCouldntBeReadIsNamed() {
        val texts = mutableListOf(listOf("Page one"), emptyList())
        DocText.reader = TextReader { b, _ -> PageText(b.width, b.height, texts.removeAt(0).ifEmpty { error("not there yet") }.map { TextLine(it, 10f, 10f, 200f, 30f) }) }
        val house = folder("House")
        add(pdf("Scan"), house.id)
        show()
        open(house)
        rule.until { model.formats.value.isNotEmpty() && model.work.value == null }
        rule.onNodeWithText("Text").performClick()
        rule.onNodeWithText("Create ZIP").performClick()
        rule.until { model.done.value != null }
        assertEquals("“Scan”: Page 2 couldn't be read and is missing.", model.done.value!!.note)
    }

    /** A PDF of one page that names Adobe's security for certificates. */
    private fun certified(): String {
        val pdf = StringBuilder("%PDF-1.6\n")
        val at = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>",
            "<< /Filter /Adobe.PubSec /SubFilter /adbe.pkcs7.s5 /V 4 /Length 128 >>"
        ).mapIndexed { i, o -> pdf.length.also { pdf.append("${i + 1} 0 obj\n$o\nendobj\n") } }
        val table = pdf.length
        pdf.append("xref\n0 5\n0000000000 65535 f \n").append(at.joinToString("") { "%010d 00000 n \n".format(it) })
        return pdf.append("trailer\n<< /Root 1 0 R /Encrypt 4 0 R /Size 5 /ID [<00> <00>] >>\nstartxref\n$table\n%%EOF\n").toString()
    }

    private fun unfolded(picture: String) {
        val a = add(pdf("Rent"))
        model.formatsOf = { listOf(Format.JPG) }
        show()
        open(a)
        rule.until { model.formats.value.isNotEmpty() && model.work.value == null }
        rule.onNodeWithText("Create ZIP").assertIsEnabled()
        rule.shot(picture)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w704dp-h932dp-mdpi")
    fun fitsUnfolded() = unfolded("zip-unfolded")

    @Test
    @Config(sdk = [34], qualifiers = "w932dp-h704dp-mdpi")
    fun fitsUnfoldedAndTurned() = unfolded("zip-unfoldedandturned")

    @Test
    fun cancellingAsksAndTheWorkWaits() {
        val a = add(pdf("Rent"))
        var halfway = CountDownLatch(1)
        model.formatsOf = { listOf(Format.JPG) }
        model.convert = { _, _, dir, _, onProgress ->
            onProgress(0.3f)
            halfway.await()
            listOf(File(dir, "x.jpg").apply { writeText("x") })
        }
        // The stand-in blocks, as real work does: not on the main thread.
        val blocking = model.convert
        model.convert = { f, to, dir, name, p -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { blocking(f, to, dir, name, p) } }
        show()
        open(a)
        rule.until { model.formats.value.isNotEmpty() && model.work.value == null }
        rule.onNodeWithText("JPG").performClick()
        rule.onNodeWithText("Create ZIP").performClick()
        rule.until { model.work.value?.part == 0.3f }
        rule.shot("zip-working")
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Stop packing?").assertExists()
        rule.shot("zip-cancel")
        halfway.countDown()
        Thread.sleep(300)
        rule.waitForIdle()
        assertEquals("nothing is made while the question is open", 1, library.docs.value.size)
        rule.onNodeWithText("Go on").performClick()
        untilDone()
        assertEquals(2, library.docs.value.size)

        halfway = CountDownLatch(1)
        rule.onNodeWithText("Create ZIP").performClick()
        rule.until { model.work.value?.part == 0.3f }
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Stop").performClick()
        halfway.countDown()
        rule.until { model.work.value == null }
        assertEquals("no second ZIP", 2, library.docs.value.size)
        assertNull("no message", model.message.value)
    }

    @Test
    fun noRoomIsSaidAndNothingIsMade() {
        val a = add(file("a.txt"))
        val z = add(zip("Post.zip", null, "a.txt" to file("a.txt")))
        Space.free = { 1000 }
        show()
        open(a)
        rule.until { model.message.value != null && model.work.value == null }
        rule.shot("zip-no-room")
        assertTrue(model.message.value!!.contains(Space.MESSAGE))
        rule.runOnIdle { model.say(null) }
        open(z)
        rule.until { model.message.value != null && model.work.value == null }
        assertTrue(model.message.value!!.contains(Space.MESSAGE))
        assertEquals(2, library.docs.value.size)
        Space.free = { it.usableSpace }
        rule.onNode(hasText("Unpack") and hasClickAction()).assertIsEnabled()
    }

    @Test
    fun anArchiveUnpacksIntoAFolderBesideIt() {
        val post = folder("Post")
        val z = add(zip("Bills.zip", null, "March/Rent.pdf" to pdf("Rent"), "March/Letters/a.txt" to file("a.txt"), "README" to file("r"), "Empty/" to app.cacheDir, "in.zip" to file("in.zip")), post.id)
        show()
        open(z)
        untilDone()
        val made = library.tree[shown.last()]!!
        assertEquals(listOf("Bills", post.id, true), listOf(made.name, made.folder, made.isFolder))
        assertEquals(setOf("March/", "March/Rent.pdf", "March/Letters/", "March/Letters/a.txt", "README", "Empty/", "in.zip"), inside(made.id))
        assertEquals("PDFs are documents with pages", 2, library.docs.value.single { it.name == "Rent" }.pages)
        open(z)
        untilDone(2)
        assertEquals("Bills (1)", library.tree[shown.last()]!!.name)
        assertTrue("the archive stays", library.fileOf(z).exists())
        assertTrue("nothing is left behind", File(app.cacheDir, "zip").list().isNullOrEmpty())
    }

    @Test
    fun aLockedArchiveAsksUntilThePasswordIsRight() {
        val z = add(zip("Secret.zip", "abc", "a.txt" to file("a.txt"), "Pay.pdf" to pdf("Pay", "abc")))
        show(dark = true)
        open(z)
        rule.until { model.locked.value != null }
        answer("nope")
        rule.until { model.locked.value?.wrong == true }
        assertEquals("nothing is made before", 1, library.docs.value.size)
        answer("abc")
        untilDone()
        // The PDF in it had the same password: not asked again.
        assertEquals(setOf("a.txt", "Pay.pdf"), inside(shown.last()))
        assertEquals("open now", 2, library.docs.value.single { it.name == "Pay" }.pages)

        open(z)
        rule.until { model.locked.value != null }
        answer(null)
        rule.until { model.work.value == null }
        assertNull(model.message.value)
        assertEquals("cancelled: no folder", 1, library.docs.value.count { it.isFolder })
    }

    @Test
    fun aLockedPdfInsideAsksForItselfAndIsNeverLost() {
        val z = add(zip("Pay.zip", null, "May.pdf" to pdf("May", "one"), "June.pdf" to pdf("June", "two"), "July.pdf" to pdf("July", "one"), "a.txt" to file("a.txt")))
        show()
        open(z)
        rule.until { model.locked.value?.name == "May.pdf" }
        answer("one")
        rule.until { model.locked.value?.name == "June.pdf" }
        answer("one")
        rule.until { model.locked.value?.wrong == true }
        answer(null)
        untilDone()
        assertEquals(setOf("May.pdf", "June.pdf", "July.pdf", "a.txt"), inside(shown.last()))
        assertEquals("June stays locked, July had May's password", mapOf("May" to 2, "June" to 0, "July" to 2), library.docs.value.filter { it.kind == Kind.PDF }.associate { it.name to it.pages })
    }

    /** A PDF secured with a certificate opens with no password; one whose owner forbids changes stays as it is. */
    @Test
    fun aPdfThatCannotBeOpenedStaysLockedAndTheRestIsUnpacked() {
        val owned = File(app.cacheDir, "made/Owned.pdf")
        PDDocument.load(pdf("Plain")).use { d ->
            d.protect(StandardProtectionPolicy("owner", "abc", AccessPermission().apply { setCanModify(false); setCanAssembleDocument(false) }).apply { encryptionKeyLength = 128 })
            d.save(owned)
        }
        val certified = file("Certified.pdf", certified())
        val was = PdfPictures.opener
        // As Android's PdfRenderer: it knows no such security.
        PdfPictures.opener = { f -> if ("Adobe.PubSec" in f.readText(Charsets.ISO_8859_1)) throw SecurityException("unsupported security scheme") else was(f) }
        try {
            val z = add(zip("Mail.zip", "abc", "a.txt" to file("a.txt"), "Certified.pdf" to certified, "Owned.pdf" to owned, "Plain.pdf" to pdf("Plain")))
            show()
            open(z)
            rule.until { model.locked.value != null }
            answer("abc")
            rule.until { model.done.value?.note != null }
            rule.shot("unpack-locked-note")
            rule.onNodeWithText("“Certified”, “Owned”", substring = true).assertExists()
            rule.onNodeWithText("Show files").performClick()
            untilDone()
            assertEquals(setOf("a.txt", "Certified.pdf", "Owned.pdf", "Plain.pdf"), inside(shown.last()))
            assertEquals(2, library.docs.value.single { it.name == "Plain" }.pages)
        } finally {
            PdfPictures.opener = was
        }
    }

    @Test
    fun aDocumentThatGetsAnotherNameMeanwhileIsStillPacked() {
        val rent = add(pdf("Rent"))
        val notes = add(file("notes.txt"))
        model.formatsOf = { listOf(Format.JPG) }
        model.convert = { f, _, dir, name, _ ->
            assertTrue("the file is where it is now", f.exists())
            // The other one gets its new name while this one is converted.
            library.update(notes.id) { it.copy(name = "List") }
            listOf(File(dir, "$name.jpg").apply { writeText("x") })
        }
        show()
        open(rent, notes)
        rule.until { model.formats.value.isNotEmpty() && model.work.value == null }
        runBlocking { library.update(rent.id) { it.copy(name = "Rent in March") } }
        rule.onNodeWithText("Create ZIP").performClick()
        untilDone()
        assertEquals(listOf("Rent.pdf", "notes.txt"), entries(library.tree[shown.last()]!!))
        rule.onNodeWithText("JPG").performClick()
        rule.onNodeWithText("Create ZIP").performClick()
        untilDone(2)
        assertEquals(listOf("Rent.jpg", "notes.txt"), entries(library.tree[shown.last()]!!))
    }

    @Test
    fun anArchiveThatGetsAnotherNameWhileItsPasswordIsAskedIsStillUnpacked() {
        val z = add(zip("Secret.zip", "abc", "a.txt" to file("a.txt")))
        show()
        open(z)
        rule.until { model.locked.value != null }
        runBlocking { library.update(z.id) { it.copy(name = "Letters") } }
        answer("abc")
        untilDone()
        assertEquals(setOf("a.txt"), inside(shown.last()))
    }

    @Test
    fun picturesBecomeScansOfOnePage() {
        val picture = FakeShareTools.picture(File(app.cacheDir, "made/Holiday.jpg").apply { parentFile!!.mkdirs() })
        val drawing = FakeShareTools.picture(File(app.cacheDir, "made/Drawing.png"))
        val z = add(zip("Pictures.zip", null, "2026/Holiday.jpg" to picture, "Drawing.png" to drawing, "Broken.jpg" to file("Broken.jpg")))
        show()
        open(z)
        untilDone()
        assertEquals(setOf("2026/", "2026/Holiday.pdf", "Drawing.pdf", "Broken.jpg"), inside(shown.last()))
        for (name in listOf("Holiday", "Drawing")) {
            val d = library.docs.value.single { it.name == name }
            assertEquals(listOf(true, 1), listOf(d.scanned, d.pages))
            assertEquals(1, PageStore(File(library.side(d), Library.SCAN)).pages.value.size)
        }
    }

    @Test
    fun whatAndroidClosedInTheMiddleIsGoneAtTheNextStart() {
        val left = listOf("zip/unpacked/0/file.pdf", "compress/pdf1.pdf", "compressed/1/Pay.pdf").map { File(app.cacheDir, it).apply { parentFile!!.mkdirs(); writeText("open now") } }
        ZipModel.clearOld(app)
        assertTrue(left.none { it.exists() })
        rule.until { !File(app.cacheDir, "zip-old").exists() }
    }

    @Test
    fun theLastStepCannotBeStopped() {
        val a = add(file("a.txt"))
        show()
        var stopped = false
        rule.runOnUiThread { model.pack(listOf(library.uriOf(a))) }
        rule.until {
            if (model.work.value?.canStop == false) rule.runOnUiThread { model.cancel(); stopped = stopped || model.leaving.value }
            shown.isNotEmpty()
        }
        assertFalse("no question that isn't true any more", stopped)
    }

    @Test
    fun severalArchivesGoOneAfterTheOtherAndABadOneIsNamed() {
        val good = add(zip("One.zip", null, "a.txt" to file("a.txt")))
        val rar = add(file("Two.rar", "Rar!\u001A\u0007"))
        val tar = add(File(checkNotNull(javaClass.getResource("/archives/pax.tar.gz")).toURI()))
        show()
        open(good, rar, tar)
        rule.until { model.message.value != null && model.work.value == null }
        rule.shot("unpack-problem")
        assertTrue(model.message.value, model.message.value!!.startsWith("Two.rar: This archive couldn't be unpacked"))
        assertEquals(setOf("One", "pax"), library.tree.children(null).filter { it.isFolder }.map { it.name }.toSet())
        assertEquals("what is left to do", listOf("Two.rar"), model.items.value.map { it.name })
    }

    @Test
    fun cancellingUnpackingTakesTheHalfMadeFolderAway() {
        val z = add(zip("Many.zip", null, *(1..60).map { "f/$it.txt" to file("$it.txt") }.toTypedArray()))
        show()
        open(z)
        rule.until { model.work.value != null || shown.isNotEmpty() }
        rule.runOnIdle { model.cancel() }
        rule.until { model.work.value == null }
        // Cancel can come too late; the screen then opens the folder, a moment after the work has ended.
        rule.waitForIdle()
        if (shown.isEmpty()) assertEquals(listOf("Many"), library.docs.value.map { it.name })
        assertNull(model.message.value)
    }

    /** What [cancellingUnpackingTakesTheHalfMadeFolderAway] meets now and then: everything is added, the copies are being cleared away. */
    @Test
    fun aCancelThatComesWhenAllIsUnpackedIsTooLate() {
        val z = add(zip("Two.zip", null, "a.txt" to file("a.txt"), "b.txt" to file("b.txt")))
        val main = shadowOf(Looper.getMainLooper())
        rule.runOnUiThread { model.unpack(listOf(library.uriOf(z))) }
        // Turn by turn, to stop right after the one in which the work hears that all is added.
        rule.waitUntil(15_000) {
            // Looked at first: a turn that waits before all is on the list can't be the one that says so.
            val waiting = !main.isIdle
            (library.docs.value.size == 4).also { if (!it && waiting) main.runOneTask() }
        }
        // If adding was over at once, the work went on in the same turn and has heard of it: there may be no turn left to wait for.
        if (model.work.value?.canStop == true) {
            rule.waitUntil(15_000) { !main.isIdle || model.work.value?.canStop != true }
            if (model.work.value?.canStop == true) main.runOneTask()
        }
        rule.runOnUiThread { model.cancel() }
        rule.until { model.work.value == null }
        assertNotNull("the folder is there, so the screen is told of it", model.done.value)
    }

    @Test
    fun cancellingALaterArchiveShowsTheOnesThatAreDone() {
        val first = add(zip("One.zip", null, "a.txt" to file("a.txt")))
        val second = add(zip("Two.zip", "abc", "Certified.pdf" to file("Certified.pdf", certified()), "Plain.pdf" to pdf("Plain")))
        val was = PdfPictures.opener
        var there = CountDownLatch(1)
        var goOn = CountDownLatch(1)
        PdfPictures.opener = { f ->
            if ("Adobe.PubSec" in f.readText(Charsets.ISO_8859_1)) throw SecurityException("unsupported security scheme")
            there.countDown()
            goOn.await(20, TimeUnit.SECONDS)
            was(f)
        }
        fun openUpToTheMiddleOfTheSecond() {
            there = CountDownLatch(1)
            goOn = CountDownLatch(1)
            open(first, second)
            rule.until { model.locked.value != null }
            answer("abc")
            rule.until { there.count == 0L }
        }
        try {
            show()
            openUpToTheMiddleOfTheSecond()
            rule.onNodeWithText("Cancel").performClick()
            goOn.countDown()
            // Nothing is said about the PDF of the second archive that would have stayed locked.
            untilDone()
            assertEquals("One", library.tree[shown.single()]!!.name)
            assertEquals("the second one leaves nothing", listOf("One"), library.docs.value.filter { it.isFolder }.map { it.name })
            assertNull(model.message.value)
            assertTrue("nothing is left behind", File(app.cacheDir, "zip").list().isNullOrEmpty())

            // The tool is left instead: nothing turns up afterwards.
            openUpToTheMiddleOfTheSecond()
            rule.runOnUiThread { model.close() }
            goOn.countDown()
            rule.until { model.work.value == null }
            rule.waitForIdle()
            assertEquals(1, shown.size)
            assertNull(model.done.value)
        } finally {
            PdfPictures.opener = was
        }
    }

    @Test
    fun filesFromElsewhereArePackedIntoTheTopOfMyFiles() {
        show()
        rule.onNodeWithText("Pack files").assertIsEnabled()
        rule.runOnIdle { model.pack(listOf(Uri.fromFile(file("a.txt")), Uri.fromFile(zip("b.zip", null, "x" to file("x"))))) }
        untilDone()
        val zip = library.tree[shown.single()]!!
        assertNull(zip.folder)
        assertEquals(listOf("a.txt", "b.zip"), entries(zip))
        rule.runOnIdle { model.close() }
        rule.until { rule.onAllNodesWithText("Pack files").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aPartOfALockedDocumentIsLockedInTheArchiveToo() {
        val doc = add(file("Diary.txt")).let { d -> runBlocking { library.update(d.id) { it.copy(lock = ItemLock("1", false)) } }!! }
        val part = file("page.txt").also { library.madeFrom(it, listOf(doc)) }
        show()
        rule.runOnIdle { model.pack(listOf(Uri.fromFile(part))) }
        untilDone()
        assertEquals("1", library.tree[shown.single()]?.lock?.pin)
    }
}
