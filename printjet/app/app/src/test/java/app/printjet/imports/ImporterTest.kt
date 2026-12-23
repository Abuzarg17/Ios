package app.printjet.imports

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.PrintDocument
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdfException
import app.printjet.pdftools.PdfTools
import app.printjet.scan.DocFilter
import app.printjet.scan.Look
import app.printjet.scan.PageStore
import app.printjet.scan.ScanImaging
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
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

/** What an import keeps, asks and undoes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ImporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library(File(tmp.root, "library")) }
    private var free = Long.MAX_VALUE
    private val importer by lazy { Importer(app, library) { free } }
    private lateinit var other: OtherApp

    @Before
    fun setUp() {
        PdfTools.init(app)
        other = OtherApp.start()
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "waited too long; the step is ${importer.step.value}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private inline fun <reified T : ImportStep> asks(): T {
        until { importer.step.value is T }
        return importer.step.value as T
    }

    private fun finished(): Imported {
        until { importer.done.value != null }
        return importer.done.value!!.also { importer.taken(it) }
    }

    /** Ended without a document. */
    private fun ended() {
        until { importer.step.value == null }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(importer.done.value)
        until { File(app.cacheDir, "imports").listFiles().orEmpty().isEmpty() }
    }

    private fun bring(vararg files: Uri, folder: String? = null) = importer.start(Incoming(files.toList(), folder = folder))

    private fun pdf(pages: Int = 1, password: String? = null, owner: String? = null) = PDDocument().use { d ->
        repeat(pages) { d.addPage(PDPage()) }
        if (password != null || owner != null) d.protect(StandardProtectionPolicy(owner ?: password, password.orEmpty(), if (owner == null) AccessPermission() else AccessPermission().apply { setCanModify(false) }))
        ByteArrayOutputStream().also { d.save(it) }.toByteArray()
    }

    private fun pagesOf(doc: Doc) = PageStore(File(library.side(doc), Library.SCAN)).pages.value

    private fun colorOf(f: File) = BitmapFactory.decodeFile(f.path).let { it.getPixel(it.width / 2, it.height / 2) }

    @Test
    fun picturesBecomeOneDocumentInOrderAndCanBeEdited() {
        bring(other.give("a.jpg", picture(Color.RED)), other.give("b.png", picture(Color.GREEN, format = Bitmap.CompressFormat.PNG)), other.give("c.jpg", picture(Color.BLUE)))
        val doc = finished().docs.single()
        assertEquals("pdf", doc.extension)
        assertEquals(3, doc.pages)
        assertTrue(doc.scanned)
        val colors = pagesOf(doc).map { colorOf(it.file) }
        assertTrue(Color.red(colors[0]) > 200 && Color.green(colors[0]) < 60)
        assertTrue(Color.green(colors[1]) > 200 && Color.red(colors[1]) < 60)
        assertTrue(Color.blue(colors[2]) > 200 && Color.red(colors[2]) < 60)
    }

    @Test
    fun onePictureKeepsItsName() {
        bring(other.give("Receipt March.jpg", picture()))
        assertEquals("Receipt March.pdf", finished().docs.single().fileName)
    }

    @Test
    fun whatIsClearInAPictureIsWhiteOnPaper() {
        bring(other.give("logo.png", picture(Color.TRANSPARENT, format = Bitmap.CompressFormat.PNG)))
        val c = colorOf(pagesOf(finished().docs.single()).single().file)
        assertTrue("white, not black", Color.red(c) > 240 && Color.green(c) > 240 && Color.blue(c) > 240)
    }

    @Test
    fun filesComeOneByOneAndPicturesTogetherInTheOpenFolder() {
        val folder = runBlocking { library.addFolder("Trip") }.id
        bring(other.give("one.jpg", picture()), other.give("Ticket.pdf", pdf(2)), other.give("two.jpg", picture()), other.give("Notes.txt", "hi".toByteArray()), folder = folder)
        val docs = finished().docs
        assertEquals(listOf("Ticket.pdf", "Notes.txt"), docs.take(2).map { it.fileName })
        assertEquals(3, docs.size)
        assertEquals(2, docs[2].pages)
        assertTrue(docs.all { it.folder == folder })
        assertEquals("hi", library.fileOf(docs[1]).readText())
        // A folder that is gone by now: at the top.
        runBlocking { library.bin(listOf(folder)) }
        bring(other.give("Notes.txt", "hi".toByteArray()), folder = folder)
        assertNull(finished().docs.single().folder)
    }

    @Test
    fun anotherAppsFilesAreKeptOnlyAfterYes() {
        val sent = Incoming(listOf(other.give("../../databases/evil.txt", "x".toByteArray())), foreign = true)
        importer.start(sent)
        assertEquals(listOf("evil.txt"), asks<ImportStep.Question>().names)
        importer.cancel()
        ended()
        assertTrue(library.docs.value.isEmpty())

        importer.start(sent)
        asks<ImportStep.Question>()
        importer.yes()
        assertEquals("evil.txt", finished().docs.single().fileName)
    }

    @Test
    fun sharedTextBecomesATextFileNamedAfterItsStart() {
        importer.start(Incoming(emptyList(), listOf("Milk, eggs and bread"), foreign = true))
        assertEquals(listOf("Milk, eggs.txt"), asks<ImportStep.Question>().names)
        importer.yes()
        val doc = finished().docs.single()
        assertEquals("Milk, eggs.txt", doc.fileName)
        assertEquals("Milk, eggs and bread", library.fileOf(doc).readText())
    }

    @Test
    fun passwordsAreAskedOneAfterAnotherAndTheFilesOpenWithoutThem() {
        bring(other.give("A.pdf", pdf(1, "one")), other.give("B.pdf", pdf(2, "two")), other.give("C.pdf", pdf(3)))
        assertEquals(ImportStep.Password("A.pdf", wrong = false, canSkip = true), asks<ImportStep.Password>())
        importer.yes("no")
        until { (importer.step.value as? ImportStep.Password)?.wrong == true }
        importer.yes("one")
        until { (importer.step.value as? ImportStep.Password)?.name == "B.pdf" }
        importer.yes("two")
        val docs = finished().docs
        assertEquals(listOf(1, 2, 3), docs.map { it.pages })
        docs.forEach { d -> PDDocument.load(library.fileOf(d)).use { assertFalse(it.isEncrypted) } }
    }

    @Test
    fun aLockedFileCanBeLeftOutButNotWhenAnotherAppSentIt() {
        val a = other.give("A.pdf", pdf(1, "one"))
        val b = other.give("B.pdf", pdf(2))
        bring(a, b)
        asks<ImportStep.Password>()
        importer.skip()
        assertEquals(listOf("B"), finished().docs.map { it.name })

        importer.start(Incoming(listOf(a, b), foreign = true))
        asks<ImportStep.Question>()
        importer.yes()
        assertFalse(asks<ImportStep.Password>().canSkip)
        importer.cancel()
        ended()
        assertEquals("nothing was added", 1, library.docs.value.size)
    }

    @Test
    fun damagedFilesAreAskedAboutBeforeAnythingIsAdded() {
        val good = other.give("Good.pdf", pdf())
        val bad = other.give("Bad.pdf", "%PDF-1.4 and then nothing".toByteArray())
        val word = other.give("Letter.docx", zip("other/thing.xml" to "x"))
        val broken = other.give("Photo.jpg", picture().copyOf(40))
        bring(good, bad, word, broken)
        val doubt = asks<ImportStep.Doubt>()
        assertEquals(listOf("Bad.pdf", "Letter.docx", "Photo.jpg").map { it to Flaw.UNREADABLE }, doubt.problems)
        assertTrue(doubt.canAdd && doubt.canSkip)
        assertTrue(library.docs.value.isEmpty())
        importer.skip()
        assertEquals(listOf("Good"), finished().docs.map { it.name })

        bring(bad, broken)
        assertFalse(asks<ImportStep.Doubt>().canSkip)
        importer.yes()
        val kept = finished().docs
        assertEquals("as they are", listOf("Bad.pdf", "Photo.jpg"), kept.map { it.fileName })
        assertArrayEquals(picture().copyOf(40), library.fileOf(kept[1]).readBytes())
    }

    @Test
    fun aFileTheOtherAppDoesntGiveIsSaidAndCantBeAdded() {
        bring(other.give("Gone.pdf", null, size = 10))
        val doubt = asks<ImportStep.Doubt>()
        assertEquals(listOf("Gone.pdf" to Flaw.GONE), doubt.problems)
        assertFalse(doubt.canAdd || doubt.canSkip)
        importer.cancel()
        ended()
    }

    @Test
    fun officeFilesWithAPasswordAreKnown() {
        val ole = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 1, 2, 3, 4, 5)
        bring(other.give("Pay.xlsx", ole))
        assertEquals(Flaw.LOCKED, asks<ImportStep.Doubt>().problems.single().second)
        importer.yes()
        assertEquals("Pay.xlsx", finished().docs.single().fileName)
        // The same start in an old .xls is what it should be.
        bring(other.give("Old.xls", ole), other.give("New.docx", zip("word/document.xml" to "<x/>")), other.give("Stuff.zip", zip("a.txt" to "a")))
        assertEquals(listOf("Old.xls", "New.docx", "Stuff.zip"), finished().docs.map { it.fileName })
    }

    @Test
    fun aRestrictedPdfOpensButKeepsItsPassword() {
        bring(other.give("Rules.pdf", pdf(1, "read", owner = "boss")))
        asks<ImportStep.Password>()
        importer.yes("read")
        val done = finished()
        assertTrue(done.notes.single().contains("Rules"))
        assertTrue(runCatching { PDDocument.load(library.fileOf(done.docs.single())).close() }.isFailure)
    }

    @Test
    fun aLockedPdfIsOpenedForPrintingUnlessItsOwnerForbidsThat() {
        val from = File(tmp.root, "in.pdf").apply { writeBytes(pdf(2, "read", owner = "boss")) }
        val to = File(tmp.root, "out.pdf")
        assertTrue(runCatching { PdfTools.unlockToPrint(app, from, to, "no") }.exceptionOrNull() is LockedPdfException)
        PdfTools.unlockToPrint(app, from, to, "read")
        PDDocument.load(to).use { assertEquals(2, it.numberOfPages) }
        val dir = File(tmp.root, "print").apply { mkdirs() }
        val open = PrintDocument.unlock(app, PrintDocument.Staged.Locked(from.copyTo(File(dir, "doc.pdf")), "in", dir), "read")
        assertNull("after a restart it isn't there without its password", open.savedState())
        open.close()

        PDDocument().use { d ->
            d.addPage(PDPage())
            d.protect(StandardProtectionPolicy("boss", "read", AccessPermission().apply { setCanPrint(false) }))
            d.save(from)
        }
        assertTrue(runCatching { PdfTools.unlockToPrint(app, from, to, "read") }.exceptionOrNull()?.message.orEmpty().contains("doesn't allow printing"))
    }

    @Test
    fun aFullPhoneAsksAndGoesOnWithoutAskingTheRestAgain() {
        val locked = other.give("A.pdf", pdf(1, "one"))
        free = 1000
        bring(locked)
        asks<ImportStep.NoRoom>()
        free = Long.MAX_VALUE
        importer.yes()
        asks<ImportStep.Password>()
        free = 1000
        importer.yes("one")
        asks<ImportStep.NoRoom>()
        assertTrue(library.docs.value.isEmpty())
        free = Long.MAX_VALUE
        importer.yes()
        assertEquals("the password is still known", "A", finished().docs.single().name)
    }

    @Test
    fun cancellingLeavesNothing() {
        importer.hold(true)
        bring(other.give("A.txt", "a".toByteArray()), other.give("B.txt", "b".toByteArray()))
        until { importer.step.value is ImportStep.Working }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertTrue("held while the user is asked", library.docs.value.isEmpty() && importer.done.value == null)
        importer.cancel()
        ended()
        assertTrue(library.docs.value.isEmpty())
        assertTrue(File(tmp.root, "library").listFiles().orEmpty().none { it.isDirectory })
        // And the next one works.
        bring(other.give("C.txt", "c".toByteArray()))
        assertEquals("C", finished().docs.single().name)
    }

    @Test
    fun whatIsStoppedWhileItSaysHowFarItIsStaysStopped() {
        lateinit var importer: Importer
        // The work, on a thread of its own, is about to show how far it is: Stop comes right then.
        val phone = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun startForegroundService(service: Intent): ComponentName? {
                importer.cancel()
                return null
            }
        }
        importer = Importer(phone, library) { free }
        importer.start(Incoming(listOf(other.give("A.txt", "a".toByteArray()))))
        until { !importer.isBusy }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("no window that nothing closes any more", importer.step.value)
        assertTrue(library.docs.value.isEmpty() && importer.done.value == null)
    }

    @Test
    fun whatWasKeptAlreadyGoesAgainWhenTheRestFails() {
        // Both are here, and then there is no room to keep them.
        var asked = 0
        val importer = Importer(app, library) { if (++asked <= 1) Long.MAX_VALUE else 0 }
        importer.start(Incoming(listOf(other.give("A.txt", "a".toByteArray()), other.give("B.txt", "b".toByteArray()))))
        until { importer.step.value == ImportStep.NoRoom }
        assertTrue(library.docs.value.isEmpty())
        importer.cancel()
        until { importer.step.value == null }
    }

    @Test
    fun aNewImportTakesThePlaceOfAnUnansweredQuestion() {
        importer.start(Incoming(listOf(other.give("A.txt", "a".toByteArray())), foreign = true))
        asks<ImportStep.Question>()
        importer.start(Incoming(listOf(other.give("B.txt", "b".toByteArray())), foreign = true))
        until { (importer.step.value as? ImportStep.Question)?.names == listOf("B.txt") }
        importer.yes()
        assertEquals("B", finished().docs.single().name)
        assertEquals(1, library.docs.value.size)
    }

    @Test
    fun afterStopTheNextImportDoesNotWaitForAFileThatHangs() {
        other.slow = CountDownLatch(1)
        val hanging = other.slow
        bring(other.give("Huge.txt", "a".toByteArray()))
        until { importer.step.value is ImportStep.Working }
        Thread.sleep(50)
        importer.cancel()
        other.slow = CountDownLatch(0)
        bring(other.give("Next.txt", "b".toByteArray()))
        assertEquals("Next", finished().docs.single().name)
        // The old one comes after all: nobody wants it any more.
        hanging.countDown()
        ended()
        assertEquals(listOf("Next"), library.docs.value.map { it.name })
    }

    @Test
    fun filesChosenOneAfterAnotherAllArrive() {
        bring(other.give("A.txt", "a".toByteArray()))
        assertTrue("it shows at once that something happens", importer.step.value is ImportStep.Working)
        bring(other.give("B.txt", "b".toByteArray()))
        until { library.docs.value.size == 2 }
        until { !importer.isBusy }
        assertEquals(setOf("A", "B"), library.docs.value.map { it.name }.toSet())
    }

    @Test
    fun aPdfMadeToBreakTheReaderIsUnreadable() {
        val nested = "%PDF-1.4\n1 0 obj\n<</Type/Catalog/Pages 2 0 R/X ${"[".repeat(100_000)}${"]".repeat(100_000)}>>\nendobj\n2 0 obj\n<</Type/Pages/Kids[]/Count 0>>\nendobj\ntrailer\n<</Root 1 0 R>>\n%%EOF"
        bring(other.give("Trap.pdf", nested.toByteArray()))
        assertEquals(listOf("Trap.pdf" to Flaw.UNREADABLE), asks<ImportStep.Doubt>().problems)
        importer.cancel()
        ended()
    }

    @Test
    fun aLongScreenshotStaysSharp() {
        bring(other.give("Chat.png", picture(Color.WHITE, 1080, 8000, Bitmap.CompressFormat.PNG)))
        val page = pagesOf(finished().docs.single()).single()
        assertEquals(1080 to 8000, ScanImaging.sizeOf(page.file))
        // A page is made as large as before.
        bring(other.give("Page.png", picture(Color.WHITE, 3000, 4500, Bitmap.CompressFormat.PNG)))
        assertEquals(2338 to 3508, ScanImaging.sizeOf(pagesOf(finished().docs.single()).single().file))
    }

    @Test
    fun aPhotoOfPaperIsCutOutAndCanBePutBack() {
        val corners = listOf(150f to 130f, 760f to 170f, 730f to 1040f, 110f to 1000f)
        app.getSharedPreferences("printjet-docscan", 0).edit().putString("filter", "BLACK_WHITE").commit()
        val brown = Color.rgb(90, 60, 40)
        bring(other.give("Letter.jpg", photoOf(brown, Color.rgb(235, 233, 228), corners)))
        val page = pagesOf(finished().docs.single()).single()
        val found = checkNotNull(page.corners) { "no sheet found" }
        found.all.zip(corners).forEach { (f, c) -> assertTrue("$f is not near $c", abs(f.x - c.first) < 12 && abs(f.y - c.second) < 12) }
        assertEquals("as the last scan", DocFilter.Mode.BLACK_WHITE, page.look.mode)
        assertEquals("the whole photo is still there", 900 to 1200, ScanImaging.sizeOf(page.file))

        for ((what, photo) in listOf(
            "a rug" to photoOf(Color.rgb(200, 195, 190), Color.rgb(150, 40, 40), corners),
            "a card in a screenshot" to photoOf(Color.rgb(90, 90, 90), Color.WHITE, listOf(100f to 200f, 800f to 200f, 800f to 1000f, 100f to 1000f)),
            "no paper" to picture(brown, 900, 1200)
        )) {
            bring(other.give("Photo.jpg", photo))
            val whole = pagesOf(finished().docs.single()).single()
            assertNull(what, whole.corners)
            assertEquals("$what stays as it is", Look.PLAIN, whole.look)
        }
    }

    @Test
    fun copiesForOtherAppsGoAfterADayAlsoWhenNoneIsAskedForAgain() {
        fun copy(name: String, hours: Long) = File(app.cacheDir, "picked/$name").apply {
            mkdirs()
            File(this, "Letter.pdf").writeText("x")
            setLastModified(System.currentTimeMillis() - hours * 60 * 60 * 1000)
        }
        val old = copy("old", 25)
        val new = copy("new", 23)
        Importer(app, library)
        until { !old.exists() }
        assertTrue("another app may still read it", new.exists())
    }

    @Test
    fun aGifStaysAsItIs() {
        val gif = "R0lGODlhAQABAIAAAAAAAP///yH5BAAAAAAALAAAAAABAAEAAAICRAEAOw=="
        bring(other.give("Dance.gif", android.util.Base64.decode(gif, 0)))
        val doc = finished().docs.single()
        assertEquals("Dance.gif", doc.fileName)
        assertEquals(Kind.PICTURE, doc.kind)
    }

    @Test
    fun aFileWithoutAUsefulNameIsKnownByWhatIsInIt() {
        bring(other.give("document", pdf()))
        assertEquals("document.pdf", finished().docs.single().fileName)
        bring(other.give(null, "x".toByteArray(), type = "text/plain"))
        assertEquals("txt", finished().docs.single().extension)
        bring(other.give("model.stl", "x".toByteArray()))
        assertEquals("other files stay what they are", "model.stl", finished().docs.single().fileName)
    }

    @Test
    fun aScannedPdfCanBeEditedAndAnotherIsLeftAlone() {
        // PrintJet's own PDF of pictures is one page, one JPEG: the same pages come out of it again.
        bring(other.give("a.jpg", picture(Color.RED, 620, 877)), other.give("b.jpg", picture(Color.BLUE, 620, 877)))
        val scan = finished().docs.single()
        val pages = pagesOf(scan).map { it.file.readBytes() }
        bring(other.give("Scan.pdf", library.fileOf(scan).readBytes()))
        val again = finished().docs.single()
        assertTrue("its pages can be edited", again.scanned)
        assertEquals(2, pagesOf(again).size)
        pagesOf(again).forEachIndexed { i, p -> assertArrayEquals(pages[i], p.file.readBytes()) }

        bring(other.give("Letter.pdf", pdf()))
        assertFalse(finished().docs.single().scanned)
    }
}
