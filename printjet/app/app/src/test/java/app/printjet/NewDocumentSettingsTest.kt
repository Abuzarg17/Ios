package app.printjet

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.imports.OtherApp
import app.printjet.imports.keepPrinted
import app.printjet.pdftools.PdfTools
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Modifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The owner: "Previous print I might have printed in photo paper, or 9-in-1 page… when I print a
 * new thing, it shouldn't take the old." And: "settings like size and layout should be same. Once
 * we save it, it should be same." So a new document keeps the lasting choices (paper size,
 * quality, colour, Size and position…) and drops the ones made for one document (copies, pages
 * per sheet, two-sided, photo paper, which pages). Within the open document, changes stay.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class NewDocumentSettingsTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        PrintJobs.reset()
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        ManualDuplex.clear(app)
        ManualDuplex.forget()
    }

    /** Every field away from its default. */
    private val everythingChanged = PrintSettings(
        copies = 3,
        color = false,
        paper = Paper.LETTER,
        sides = TwoSided.MANUAL,
        fit = Fit.FILL,
        collate = false,
        layout = Layout.UP9,
        borderLines = true,
        flip = FlipEdge.SHORT,
        reverseBacks = false,
        rotateBacks = true,
        docFit = Fit.ACTUAL,
        scalePercent = 140,
        orientation = Orientation.LANDSCAPE,
        margins = Margins.NONE,
        position = Position.TOP,
        paperType = PaperType.PHOTO,
        quality = Quality.BEST
    )

    private val kept = setOf(
        "paper", "quality", "color",
        "fit", "docFit", "scalePercent", "orientation", "margins", "position",
        "flip", "reverseBacks", "rotateBacks", "collate"
    )
    private val reset = setOf("copies", "layout", "borderLines", "sides", "paperType")

    private fun fields() = PrintSettings::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
        .onEach { it.isAccessible = true }

    @Test
    fun forNewDocumentKeepsTheLastingChoicesAndResetsTheRest() {
        val names = fields().map { it.name }.toSet()
        // A field added to PrintSettings must be put in one of the two lists.
        assertEquals("every field is either kept or reset", names, kept + reset)
        assertTrue(kept.intersect(reset).isEmpty())
        val defaults = PrintSettings()
        for (f in fields()) assertNotEquals("fixture sets ${f.name}", f.get(defaults), f.get(everythingChanged))

        val fresh = everythingChanged.forNewDocument()
        for (f in fields()) {
            val want = if (f.name in kept) f.get(everythingChanged) else f.get(defaults)
            assertEquals(f.name, want, f.get(fresh))
        }
        assertEquals(
            PrintSettings(
                copies = 1, color = false, paper = Paper.LETTER, sides = TwoSided.ONE, fit = Fit.FILL, collate = false,
                layout = Layout.SINGLE, borderLines = false, flip = FlipEdge.SHORT, reverseBacks = false, rotateBacks = true,
                docFit = Fit.ACTUAL, scalePercent = 140, orientation = Orientation.LANDSCAPE, margins = Margins.NONE,
                position = Position.TOP, paperType = PaperType.PLAIN, quality = Quality.BEST
            ),
            fresh
        )
    }

    // ---- through the model ----

    private fun photos(n: Int, tag: String): List<Uri> = (0 until n).map { i ->
        val f = File(app.cacheDir, "$tag-$i.png")
        FileOutputStream(f).use { Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        Uri.fromFile(f)
    }

    /** The same from another app: PrintJet takes no path to a file from an intent, least of all into its own folders. */
    private fun shared(n: Int, tag: String): List<Uri> =
        photos(n, tag).map { other.give("$tag.png", File(it.path!!).readBytes(), "image/png") }

    private val other by lazy { OtherApp.start() }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < end)
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun AppModel.ready(): PrintDocument? = (document.value as? DocState.Ready)?.doc

    /** Opens with [how] and waits until a document other than [before] is on screen. */
    private fun AppModel.openNow(before: PrintDocument?, how: AppModel.() -> Unit): PrintDocument {
        how()
        waitFor("the document") {
            check(document.value !is DocState.Failed) { "didn't open: ${document.value}" }
            ready().let { it != null && it !== before }
        }
        return ready()!!
    }

    private fun model(handle: SavedStateHandle = SavedStateHandle(), printer: DiscoveredPrinter = DemoPrinters.list[1]) =
        AppModel(app, handle).apply {
            setDemo(true)
            choose(printer)
        }

    /** What the owner described: photo paper, 9 in 1, two-sided by hand… plus Letter, Best, B&W, landscape. */
    private val documentA = PrintSettings(
        copies = 2, color = false, paper = Paper.LETTER, sides = TwoSided.MANUAL, layout = Layout.UP9,
        borderLines = true, orientation = Orientation.LANDSCAPE, paperType = PaperType.PHOTO, quality = Quality.BEST
    )

    private val expectedForB = PrintSettings(
        copies = 1, color = false, paper = Paper.LETTER, sides = TwoSided.ONE, layout = Layout.SINGLE,
        borderLines = false, orientation = Orientation.LANDSCAPE, paperType = PaperType.PLAIN, quality = Quality.BEST
    )

    @Test
    fun documentBDropsDocumentAsOneOffChoicesButKeepsTheLastingOnes() {
        val model = model()
        val a = model.openNow(null) { open(photos(4, "a")) }
        model.update(documentA)
        model.choosePages(a) { PagePicker.toggle(it, 4, 1) }
        assertEquals(documentA, model.settings.value)

        model.openNow(a) { open(photos(3, "b")) }
        assertEquals(expectedForB, model.settings.value)
        assertEquals("all pages", PageChoice(), model.pageChoice)
    }

    @Test
    fun everyWayOfOpeningADocumentStartsTheSameWay() {
        val model = model()
        var doc: PrintDocument? = null
        val ways: List<Pair<String, AppModel.() -> Unit>> = listOf(
            "the photo picker" to { open(photos(2, "w")) },
            "Share" to {
                openIntent(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, shared(1, "share")[0]))
            },
            "Share, several" to {
                openIntent(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/png").putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(shared(2, "many"))))
            },
            "Open with" to { openIntent(Intent(Intent.ACTION_VIEW).setDataAndType(shared(1, "view")[0], "image/png")) },
            "Print to <printer> in the share menu" to {
                openIntent(
                    Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, shared(1, "direct")[0])
                        .putExtra(androidx.core.content.pm.ShortcutManagerCompat.EXTRA_SHORTCUT_ID, "printer:" + DemoPrinters.list[1].key)
                )
            },
            "a document made in the app" to {
                openMade("Couldn't make it.") { ctx ->
                    PrintDocument.actualSizeImage(ctx, Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888), 300, "Passport photos")
                }
            }
        )
        for ((name, how) in ways) {
            model.update(documentA)
            doc = model.openNow(doc, how)
            assertEquals(name, expectedForB, model.settings.value)
            assertEquals(name, PageChoice(), model.pageChoice)
        }
        // Text, links and the test page are drawn with PdfDocument, which Robolectric can't run;
        // the settings are set the moment they are asked for, before they are drawn.
        for ((name, how) in listOf<Pair<String, AppModel.() -> Unit>>(
            "shared text" to { openText("Hello there", "A note") },
            "the test page" to { openTestPage() }
        )) {
            model.update(documentA)
            model.how()
            assertEquals(name, expectedForB, model.settings.value)
            assertEquals(name, PageChoice(), model.pageChoice)
        }
    }

    @Test
    fun theLastingChoicesAreRememberedForTheNextRunToo() {
        model().apply {
            openNow(null) { open(photos(2, "first-run")) }
            update(documentA)
        }
        // PrintJet starts again later (nothing open): the next document keeps paper, quality, colour…
        val later = model()
        later.openNow(null) { open(photos(2, "next-run")) }
        assertEquals(expectedForB, later.settings.value)
    }

    @Test
    fun choicesMadeOnTheOpenDocumentStayThroughPrintAgain() {
        val model = model()
        model.openNow(null) { open(photos(3, "again")) }
        val chosen = PrintSettings(copies = 2, layout = Layout.UP4, paperType = PaperType.PHOTO, borderLines = true, paper = Paper.A4)
        model.update(chosen)

        repeat(2) { round ->
            model.print(listOf(0, 1, 2))
            Robolectric.buildService(PrintJobService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, round + 1)
            waitFor("the job") { model.job.value?.stage is JobStage.Done }
            // The job screen: hidden and shown again, then Print again.
            model.hideJob()
            model.showJob()
            model.dismissJob()
            assertEquals("round $round", chosen, model.settings.value)
        }
        // Both jobs went with the two copies chosen.
        assertEquals(listOf(6, 6), PrintStore(app).history().map { it.pages })
    }

    @Test
    fun choicesStayThroughSideTwoOfTwoSidedByHand() {
        // The Canon demo printer can't print both sides itself.
        val model = model(printer = DemoPrinters.list[2])
        model.openNow(null) { open(photos(3, "manual")) }
        val chosen = PrintSettings(sides = TwoSided.MANUAL, paperType = PaperType.PHOTO, layout = Layout.UP2, paper = Paper.A4)
        model.update(chosen)
        model.print(listOf(0, 1, 2))
        Robolectric.buildService(PrintJobService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
        waitFor("turn over") { model.job.value?.stage is JobStage.TurnOver }
        assertTrue(ManualDuplex.printSide2(app))
        Robolectric.buildService(PrintJobService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 2)
        waitFor("side 2") { model.job.value?.stage is JobStage.Done }
        model.dismissJob()
        assertEquals(chosen, model.settings.value)
    }

    @Test
    fun anotherPrinterForTheOpenDocumentKeepsItsChoices() {
        val model = model()
        model.openNow(null) { open(photos(2, "switch")) }
        model.update(documentA)
        model.choose(DemoPrinters.list[0])
        assertEquals(documentA, model.settings.value)
    }

    /** What Android keeps of the saved state when it closes the app: parcelled and read back. */
    private fun afterProcessDeath(handle: SavedStateHandle): SavedStateHandle {
        val out = Bundle()
        for (key in handle.keys()) out.putBundle(key, handle.get<Bundle>(key))
        val parcel = Parcel.obtain()
        try {
            out.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            val back = Bundle.CREATOR.createFromParcel(parcel)
            back.classLoader = javaClass.classLoader
            return SavedStateHandle(back.keySet().associateWith { back.getBundle(it) })
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun theOpenDocumentComesBackWithItsOwnChoicesAfterAndroidClosesTheApp() {
        val handle = SavedStateHandle()
        val model = model(handle)
        val a = model.openNow(null) { open(photos(2, "death-a")) }
        model.update(documentA)
        val b = model.openNow(a) { open(photos(3, "death-b"), into = "bills") }
        val chosen = expectedForB.copy(copies = 4, layout = Layout.UP2, paperType = PaperType.PHOTO)
        model.update(chosen)
        model.choosePages(b) { PagePicker.toggle(it, 3, 2) }

        val after = AppModel(app, afterProcessDeath(handle))
        waitFor("the document again") { after.document.value is DocState.Ready }
        assertEquals(b.id, after.ready()!!.id)
        assertEquals("the folder it would be saved in", "bills", after.ready()!!.into)
        assertEquals(chosen, after.settings.value)
        assertEquals(setOf(0, 1), PagePicker.ticked(3, after.pageChoice))
    }

    /** Whoever opens PrintJet next would see it without the PIN or the password. */
    @Test
    fun aPrivateDocumentDoesNotComeBack() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(File(photos(1, "private")[0].path!!)) { it.copy(lock = ItemLock("1", false)) } }
        val part = photos(1, "part")[0].also { library.madeFrom(File(it.path!!), listOf(doc)) }
        for (uri in listOf(library.uriOf(doc), part)) {
            val handle = SavedStateHandle()
            val open = model(handle).openNow(null) { open(listOf(uri)) }
            assertEquals("kept from here it has the PIN, too", "1", runBlocking { keepPrinted(app, open) }.lock?.pin)
            assertComesBack(false, handle)
        }
        val pdf = File(app.cacheDir, "bank.pdf")
        PdfTools.init(app)
        PDDocument().use { d -> d.addPage(PDPage()); d.save(pdf) }
        // Robolectric's own PDF reader opens a locked one without a word, so here it is opened by hand.
        val dir = File(app.cacheDir, "print-input/bank").apply { mkdirs() }
        val locked = File(dir, "doc.pdf").also { PdfTools.protect(pdf, it, "1234") }
        val unlocked = PrintDocument.unlock(app, PrintDocument.Staged.Locked(locked, "Bank", dir), "1234")
        assertNull("opened with its password", unlocked.savedState())
        unlocked.close()
        val ordinary = SavedStateHandle()
        model(ordinary).openNow(null) { open(photos(1, "ordinary")) }
        assertComesBack(true, ordinary)
    }

    private fun assertComesBack(expected: Boolean, handle: SavedStateHandle) =
        assertEquals(expected, AppModel(app, afterProcessDeath(handle)).document.value != null)

    @Test
    fun oldSavedSettingsDoNotCrash() {
        val prefs = app.getSharedPreferences("printjet-store", 0)
        prefs.edit()
            .putString("printer", "demo-EPSON XP-4100")
            .putString("settings:demo-EPSON XP-4100", """{"copies":"lots","paper":"A0","layout":"UP12","twoSided":true}""")
            .commit()
        val model = model()
        model.openNow(null) { open(photos(1, "old")) }
        assertEquals(1, model.settings.value.copies)
        assertEquals(Layout.SINGLE, model.settings.value.layout)
        assertEquals(TwoSided.ONE, model.settings.value.sides)
    }
}
