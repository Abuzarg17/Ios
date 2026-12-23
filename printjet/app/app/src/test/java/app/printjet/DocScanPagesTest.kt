package app.printjet

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.activity.result.IntentSenderRequest
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import app.printjet.docscan.CropBy
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.Leaving
import app.printjet.docscan.stored
import app.printjet.docscan.turned
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.files.ItemLock
import app.printjet.ui.PageInView
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter.Mode
import app.printjet.scan.Fix
import app.printjet.scan.JpegInfo
import app.printjet.scan.Look
import app.printjet.scan.PageSize
import app.printjet.scan.PageStore
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.docscan.TextReader
import java.io.File
import java.nio.file.Files
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/** What can be done to the pages of Scan document, without its screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DocScanPagesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = app.getSharedPreferences("printjet-docscan", 0)
    private val dir = Files.createTempDirectory("scans").toFile()
    private lateinit var doc: DocScanModel

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        File(app.noBackupFilesDir, "scans").deleteRecursively()
        doc = model()
    }

    private fun model(saved: SavedStateHandle = SavedStateHandle()) = DocScanModel(app, saved).also { m ->
        m.reader = TextReader { b, _ -> PageText(b.width, b.height, listOf(TextLine("${b.width} by ${b.height}", 5f, 5f, 60f, 20f))) }
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            assertTrue("in time", System.currentTimeMillis() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun idle() = until { doc.busy.value == null }

    private fun <T> wait(work: suspend () -> T): T {
        val job = GlobalScope.async(Dispatchers.Default) { work() }
        until { job.isCompleted }
        return runBlocking { job.await() }
    }

    private fun photo(name: String, w: Int = 300, h: Int = 400, colour: Int = Color.WHITE): Uri =
        Uri.fromFile(MadeUpPhotos.jpeg(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }, File(dir, "$name.jpg")))

    private val list get() = doc.pages.pages.value

    private fun add(vararg names: String) {
        val n = list.size
        doc.addPages(names.map { photo(it) })
        until { list.size == n + names.size && doc.busy.value == null }
    }

    private fun page(n: Int) = list[n]

    @Test
    fun aFilterIsForOnePageOrForAllAndIsRemembered() {
        add("a", "b", "c")
        assertEquals("first time: Original at 50", List(3) { Look(Mode.ORIGINAL, 50) }, list.map { it.look })
        doc.setMode(page(1), Mode.CLEAR)
        until { page(1).look.mode == Mode.CLEAR }
        doc.setStrength(page(1), 80)
        until { page(1).look.strength == 80 }
        assertEquals(Mode.ORIGINAL, page(0).look.mode)
        assertNotNull(doc.offer.value)
        doc.applyToAll()
        until { list.all { it.look == Look(Mode.CLEAR, 80) } }
        assertNull(doc.offer.value)
        // Another filter has a strength of its own; back at Clear it is 80 again.
        doc.setMode(page(0), Mode.GREY)
        until { page(0).look == Look(Mode.GREY, 50) }
        doc.setMode(page(0), Mode.CLEAR)
        until { page(0).look == Look(Mode.CLEAR, 80) }
        add("d")
        assertEquals(Look(Mode.CLEAR, 80), page(3).look)
    }

    @Test
    fun turnsMadeInARowAreAddedToTheOtherPages() {
        add("a", "b")
        doc.rotate(page(1), 90)
        until { page(1).rotation == 90 }
        doc.applyToAll()
        until { page(0).rotation == 90 }
        doc.rotate(page(0), 90)
        doc.rotate(page(0), 90)
        until { page(0).rotation == 270 }
        doc.applyToAll()
        until { page(1).rotation == 270 }
        assertEquals(270, page(0).rotation)
        // A single page has nothing to apply to.
        doc.remove(page(1))
        until { list.size == 1 }
        doc.setSize(page(0), PageSize.A5)
        assertNull(doc.offer.value)
    }

    @Test
    fun aCleanUpIsAddedToTheOtherPagesAndTakesNothingFromThem() {
        add("a", "b")
        val (a, b) = list
        doc.pages.change { it.copy(fixes = if (it.id == a.id) setOf(Fix.SHARPEN) else setOf(Fix.FINGERS)) }
        File(photo("shade").path!!).let { MadeUpPhotos.jpeg(MadeUpPhotos.lit(MadeUpPhotos.page(), shadow = true), page(0).file) }
        doc.cleanUp(page(0), Fix.LIGHT)
        until { Fix.LIGHT in page(0).fixes && doc.busy.value == null }
        doc.applyToAll()
        until { Fix.LIGHT in page(1).fixes }
        assertEquals(setOf(Fix.SHARPEN, Fix.LIGHT), page(0).fixes)
        assertEquals("its own stays, and the first page's older one doesn't come", setOf(Fix.FINGERS, Fix.LIGHT), page(1).fixes)
        assertEquals(b.id, page(1).id)
    }

    @Test
    fun everyNewOfficePageGetsAPaperOfItsOwn() {
        add("a")
        doc.setMode(page(0), Mode.OFFICE)
        until { page(0).look.mode == Mode.OFFICE }
        add(*Array(24) { "p$it" })
        assertTrue(list.all { it.look.mode == Mode.OFFICE })
        assertTrue("${list.map { it.look.texture }}", list.map { it.look.texture }.distinct().size > 1)
    }

    @Test
    fun autoColourRemembersOneStrengthForColourAndOneForTheRest() {
        val colour = Uri.fromFile(MadeUpPhotos.jpeg(MadeUpPhotos.page(colours = true), File(dir, "colour.jpg")))
        doc.addPages(listOf(photo("plain"), colour))
        until { list.size == 2 && doc.busy.value == null }
        doc.setMode(page(0), Mode.AUTO)
        doc.setStrength(page(0), 90)
        until { page(0).look == Look(Mode.AUTO, 90) }
        doc.setMode(page(1), Mode.AUTO)
        until { page(1).look.mode == Mode.AUTO }
        assertEquals("not the one for black and white", 50, page(1).look.strength)
        doc.addPages(listOf(photo("plain2"), Uri.fromFile(MadeUpPhotos.jpeg(MadeUpPhotos.page(colours = true), File(dir, "colour2.jpg")))))
        until { list.size == 4 && doc.busy.value == null }
        assertEquals(listOf(90, 50), list.drop(2).map { it.look.strength })
    }

    @Test
    fun aRetakeThatWasGivenUpReplacesNothing() {
        add("a", "b")
        val before = list
        doc.retake(page(0))
        // The scanner was left without a page (ui/Tools.kt).
        doc.scannerClosed()
        add("c")
        assertEquals(before, list.take(2))
        // Or photos come in while the mark is still there.
        doc.retake(page(0))
        doc.addPages(listOf(photo("d")), findPaper = true)
        until { list.size == 4 && doc.busy.value == null }
        assertTrue(before.all { it.file.isFile })
        assertEquals(before, list.take(2))
        doc.dropCrop()
        add("e")
        assertEquals("nor later", 5, list.size)
    }

    @Test
    fun theCropOffersWhatWasDoneToTheFirstPageAfterSwipingOn() {
        add("a", "b", "c")
        doc.openCrop(page(0).id)
        until { doc.crop != null }
        val s = doc.crop!!
        val half = Corners.of(listOf(Offset(0f, 0f), Offset(200f, 0f), Offset(200f, 300f), Offset(0f, 300f)))
        s.pages.forEach { s.step(it, CropBy.DRAG, half) }
        doc.expandCrop(s, s.pages[0])
        s.at = 1
        assertEquals(CropBy.EXPAND, s.offer)
        doc.cropAll(s)
        assertEquals(s.pages.map { it.whole }, s.pages.map { s.corners(it) })
    }

    @Test
    fun aFingerInANewPhotoIsFoundAndOffered() {
        val b = MadeUpPhotos.withFingers(MadeUpPhotos.page())
        doc.addPages(listOf(photo("empty"), Uri.fromFile(MadeUpPhotos.jpeg(b, File(dir, "f.jpg")))), findPaper = true)
        until { doc.crop != null }
        assertNull("after the crop", doc.finger.value)
        doc.dropCrop()
        until { doc.finger.value != null }
        assertEquals(page(1).id, doc.finger.value)
        assertEquals(page(1).id, doc.goTo.value)
    }

    @Test
    fun aPictureThatCannotBeAddedLeavesNoCopy() {
        val copy = File(app.cacheDir, "pictures/broken.jpg").apply { parentFile!!.mkdirs(); writeText("no picture") }
        doc.addPages(listOf(Uri.fromFile(copy)), findPaper = true)
        until { doc.busy.value == null && doc.message.value != null }
        assertEquals("1 page couldn't be added.", doc.message.value)
        assertFalse(copy.exists())
        assertTrue(list.isEmpty())
    }

    @Test
    fun aPageIsRetakenInItsPlace() {
        add("a", "b", "c")
        val old = page(1)
        val others = listOf(page(0).id, page(2).id)
        doc.retake(old)
        doc.addPages(listOf(photo("new", 200, 200)))
        until { list.none { it.id == old.id } && list.size == 3 && doc.busy.value == null }
        assertEquals(others, listOf(page(0).id, page(2).id))
        assertEquals(200 to 200, ScanImaging.sizeOf(page(1).file))
        assertFalse(old.file.exists())
        assertEquals(page(1).id, doc.goTo.value)
        // The next pictures go to the end again.
        add("d")
        assertEquals(page(3).id, doc.goTo.value)
    }

    @Test
    fun thePagesOfAnOlderVersionKeepTheFilterTheyHad() {
        fun old(filter: String?): List<ScanPage> {
            File(app.noBackupFilesDir, "scans").deleteRecursively()
            prefs.edit().clear().apply { filter?.let { putString("filter", it) } }.commit()
            val before = File(app.noBackupFilesDir, "scans/camera").apply { mkdirs() }
            File(photo("old").path!!).copyTo(File(before, "scan-1.jpg"))
            File(before, "pages.json").writeText("""[{"id":"1","file":"scan-1.jpg","rotation":90,"dpi":0}]""")
            return model().pages.pages.value
        }
        assertEquals(Look(Mode.BLACK_WHITE), old(null).single().look)
        assertEquals(90, old("GREY").single().rotation)
        assertEquals(Look(Mode.GREY), old("GREY").single().look)
        assertEquals(Look.PLAIN, old("ORIGINAL").single().look)
        assertTrue(old(null).single().file.isFile)
    }

    @Test
    fun everythingAboutAPageSurvivesARestart() {
        add("a")
        val corners = Corners.of(listOf(Offset(10f, 20f), Offset(280f, 25f), Offset(290f, 390f), Offset(5f, 380f)))
        val full = page(0).copy(rotation = 270, look = Look(Mode.OFFICE, 35, 2), corners = corners, size = PageSize.LEGAL, fixes = setOf(Fix.LIGHT, Fix.FINGERS))
        doc.pages.change { full }
        assertEquals(listOf(full), model().pages.pages.value)
        assertEquals(listOf(full), PageStore(doc.pages.dir).pages.value)
    }

    @Test
    fun cornersTurnWithThePageAndBack() {
        val c = Corners.of(listOf(Offset(10f, 20f), Offset(280f, 25f), Offset(290f, 390f), Offset(5f, 380f)))
        for (turn in listOf(0, 90, 180, 270)) {
            val (w, h) = if (turn % 180 == 0) 300f to 400f else 400f to 300f
            val t = c.turned(turn, w, h)
            assertTrue("$turn sound", t.isSound())
            assertTrue("$turn first is left above", t.topLeft.x < w / 2 && t.topLeft.y < h / 2)
            assertEquals("$turn", c, t.stored(turn, w, h))
        }
        assertEquals(Offset(380f, 10f), c.turned(90, 400f, 300f).topRight)
    }

    @Test
    fun cropIsUndoneStepByStepAndSavedForAllPagesTogether() {
        add("a", "b")
        doc.rotate(page(1), 90)
        until { page(1).rotation == 90 }
        doc.openCrop(page(1).id)
        until { doc.crop != null }
        val s = doc.crop!!
        val (first, second) = s.pages
        assertEquals(1, s.at)
        assertEquals(400f to 300f, second.width to second.height)
        assertFalse(s.canUndo(second))
        val half = Corners.of(listOf(Offset(0f, 0f), Offset(200f, 0f), Offset(200f, 300f), Offset(0f, 300f)))
        s.drag(second, half)
        s.dragged(second)
        assertEquals(CropBy.DRAG, s.last(second))
        doc.expandCrop(s, second)
        assertEquals(CropBy.EXPAND, s.last(second))
        assertEquals(CropBy.EXPAND, s.offer)
        s.undo(second)
        assertEquals(half, s.corners(second))
        s.step(first, CropBy.DRAG, Corners.of(listOf(Offset(0f, 0f), Offset(300f, 0f), Offset(300f, 100f), Offset(0f, 100f))))
        // Back asks first; then all is saved.
        assertTrue(doc.back())
        assertEquals(Leaving.CROP, doc.leaving)
        doc.leaving = null
        doc.saveCrop()
        until { list.all { it.corners != null } }
        assertNull(doc.crop)
        val a = ScanImaging.render(page(0), 1000)!!
        val b = ScanImaging.render(page(1).copy(size = PageSize.ORIGINAL), 1000)!!
        assertEquals("the left half of the turned page", 200 to 300, b.width to b.height)
        assertTrue(a.width > a.height)
        assertEquals("the original stays", 300 to 400, ScanImaging.sizeOf(page(0).file))
        // Expand gives the whole picture back.
        doc.openCrop(page(1).id)
        until { doc.crop != null }
        doc.expandCrop(doc.crop!!, doc.crop!!.pages[1])
        doc.saveCrop()
        until { page(1).corners == null }
    }

    @Test
    fun photosAreCroppedToTheirPaperAndCropOpensWhereThereIsNone() {
        val at = floatArrayOf(190f, 120f, 900f, 230f, 780f, 1240f, 80f, 1090f)
        val table = MadeUpPhotos.jpeg(MadeUpPhotos.lit(MadeUpPhotos.onTable(MadeUpPhotos.page(), 1000, 1333, at)), File(dir, "table.jpg"))
        doc.addPages(listOf(Uri.fromFile(table), photo("empty")), findPaper = true)
        until { doc.crop != null }
        assertEquals(2, list.size)
        val c = page(0).corners!!.all
        for (i in 0..3) assertEquals(0f, (c[i] - Offset(at[2 * i], at[2 * i + 1])).getDistance(), 15f)
        assertEquals(page(1).id, doc.crop!!.pages[doc.crop!!.at].page.id)
        assertEquals(setOf(page(1).id), doc.crop!!.notFound)
    }

    private fun pdf(page: ScanPage, quality: PictureQuality = PictureQuality.HIGH): Pair<Pair<Int, Int>, Pair<Int, Int>> {
        val out = File(dir, "out.pdf")
        ScanImaging.writePdf(listOf(page), out, quality = quality)
        return PDDocument.load(out).use { d ->
            val p = d.getPage(0)
            val image = p.resources.xObjectNames.map { p.resources.getXObject(it) }.filterIsInstance<PDImageXObject>().single()
            (Math.round(p.mediaBox.width) to Math.round(p.mediaBox.height)) to (image.width to image.height)
        }
    }

    @Test
    fun everyPageSizeAndQualityInThePdf() {
        add("a")
        val p = page(0).copy(look = Look.PLAIN)
        val upright = mapOf(PageSize.ORIGINAL to (632 to 842), PageSize.A4 to (595 to 842), PageSize.A5 to (420 to 595), PageSize.CARD to (162 to 270), PageSize.LETTER to (612 to 792), PageSize.LEGAL to (612 to 1008))
        for ((size, points) in upright) {
            val (page, picture) = pdf(p.copy(size = size))
            assertEquals("$size", points.first.toDouble(), page.first.toDouble(), 1.0)
            assertEquals("$size", points.second.toDouble(), page.second.toDouble(), 1.0)
            assertEquals("the scanner's own JPEG goes in as it is", 300 to 400, picture)
            assertEquals("a page on its side", page.second to page.first, pdf(p.copy(size = size, rotation = 90)).first)
        }
        assertEquals("HD: 300 dots an inch", 2480.0, pdf(p.copy(size = PageSize.A4), PictureQuality.HD).second.first.toDouble(), 2.0)
        assertEquals(3508.0, pdf(p.copy(size = PageSize.A4), PictureQuality.HD).second.second.toDouble(), 2.0)
        assertEquals("not with Original size", 300 to 400, pdf(p.copy(size = PageSize.ORIGINAL), PictureQuality.HD).second)
        assertEquals("a small JPEG for Low", 400, pdf(p.copy(size = PageSize.ORIGINAL), PictureQuality.LOW).second.second)
        assertNotNull(JpegInfo.read(p.file))
    }

    /** With PRINTJET_PDF_OUT=<dir>: a page of every size, black and white in between, for pdftotext and pdfimages. */
    @Test
    fun pdfForManualCheck() {
        val to = System.getenv("PRINTJET_PDF_OUT")?.let(::File)?.apply { mkdirs() } ?: return
        doc.addPages(listOf(Uri.fromFile(MadeUpPhotos.jpeg(MadeUpPhotos.lit(MadeUpPhotos.page(colours = true), shadow = true), File(dir, "p.jpg")))))
        until { list.size == 1 && doc.busy.value == null }
        val pages = PageSize.entries.flatMapIndexed { i, s ->
            listOf(page(0).copy(size = s, look = Look(Mode.entries[i])), page(0).copy(size = s, look = Look(Mode.BLACK_WHITE), rotation = 90))
        }
        for (q in PictureQuality.entries) ScanImaging.writePdf(
            pages, File(to, "scan-$q.pdf"), quality = q,
            textFor = { p -> if (p.rotation == 0) PageText(1200, 1700, listOf(TextLine("Garden club: plan for spring", 110f, 140f, 1000f, 205f))) else null }
        )
    }

    @Test
    fun aScanInMyFilesIsEditedAndReplaced() {
        val library = Library.of(app)
        add("a", "b")
        val f = wait { doc.buildPdf(searchable = true) }
        val made = wait { library.add(f, "Club plan", side = doc.side()) }
        doc.kept()
        until { list.isEmpty() }
        assertTrue(made.scanned)
        // Something new is on the desk when the document is opened: it stays.
        add("fresh")

        doc.open(listOf(library.uriOf(made)), null)
        until { doc.editing.value != null && doc.busy.value == null }
        assertEquals(2, list.size)
        assertEquals("Club plan", doc.name)
        assertFalse(doc.isChanged)
        assertFalse("nothing to ask", doc.back())
        doc.rotate(page(0), 90)
        until { doc.isChanged }
        assertTrue(doc.back())
        assertEquals(Leaving.DOCUMENT, doc.leaving)
        assertEquals("the document itself is as before", 0, PageStore(File(library.side(made), Library.SCAN)).pages.value[0].rotation)

        // PrintJet is closed by Android and comes back.
        val saved = SavedStateHandle(mapOf("editing" to made.id))
        assertTrue(model(saved).let { it.editing.value?.id == made.id && it.isChanged && it.pages.pages.value.size == 2 })

        // Or something else opens: the changes wait.
        doc.close()
        assertNull(doc.editing.value)
        assertEquals(1, list.size)
        doc.open(listOf(library.uriOf(made)), null)
        until { doc.editing.value != null && doc.busy.value == null }
        assertTrue(doc.isChanged)
        val again = wait { doc.buildPdf(searchable = true) }
        wait { library.replace(made.id, again, doc.side()) }
        doc.kept()
        until { doc.editing.value == null }
        assertEquals("the new scan is still there", 1, list.size)
        assertEquals(90, PageStore(File(library.side(library.tree[made.id]!!), Library.SCAN)).pages.value[0].rotation)

        // Discard: the document stays as it is.
        doc.open(listOf(library.uriOf(made)), null)
        until { doc.editing.value != null && doc.busy.value == null }
        assertFalse(doc.isChanged)
        doc.remove(page(0))
        until { list.size == 1 }
        doc.discard()
        assertEquals(2, PageStore(File(library.side(made), Library.SCAN)).pages.value.size)
    }

    /** A scan of [names] in My files. */
    private fun kept(vararg names: String, set: (Doc) -> Doc = { it }): Doc {
        add(*names)
        val f = wait { doc.buildPdf(searchable = true) }
        return wait { Library.of(app).add(f, names.joinToString(" "), side = doc.side(), set = set) }.also { doc.kept(); until { list.isEmpty() } }
    }

    private fun edit(d: Doc) {
        doc.open(listOf(Library.of(app).uriOf(d)), null)
        until { doc.editing.value?.id == d.id && doc.busy.value == null }
    }

    private fun work(d: Doc) = File(app.noBackupFilesDir, "scans/doc-${d.id}")
    private fun side(d: Doc) = PageStore(File(Library.of(app).side(d), Library.SCAN)).pages.value

    @Test
    fun thePasswordOfANewScanIsNotForADocumentThatIsEdited() {
        val made = kept("p", "q")
        add("fresh")
        doc.setPassword("1234")
        edit(made)
        doc.rotate(page(0), 90)
        until { doc.isChanged }
        val f = wait { doc.buildPdf(searchable = true) }
        PDDocument.load(f).use { assertFalse(it.isEncrypted) }
        wait { Library.of(app).replace(made.id, f, doc.side()) }
        doc.kept()
        until { doc.editing.value == null && !work(made).exists() }
        assertEquals("its pages can still be edited", listOf(90, 0), side(made).map { it.rotation })
        assertEquals("the new scan keeps its own", "1234", doc.password.value)
        assertNull(doc.side())
    }

    @Test
    fun aPrivateDocumentLeavesNothingBehind() {
        val made = kept("r", "s") { it.copy(lock = ItemLock("1", false)) }
        val saved = SavedStateHandle()
        doc = model(saved)
        edit(made)
        assertNull("not opened again after a restart", saved.get<String>("editing"))
        doc.rotate(page(0), 90)
        until { doc.isChanged }
        assertTrue(work(made).exists())
        // Android closes PrintJet: the next start clears up.
        assertNull(model(saved).editing.value)
        until { !work(made).exists() }
        // Or something else closes the tool.
        doc.close()
        edit(made)
        doc.rotate(page(0), 90)
        until { doc.isChanged }
        doc.close()
        until { !work(made).exists() }
        edit(made)
        assertFalse(doc.isChanged)
        doc.close()
    }

    @Test
    fun aScanOfPagesFromAPrivateDocumentIsAsPrivate() {
        val library = Library.of(app)
        val card = wait { library.add(File(photo("card").path!!), "Card") { it.copy(lock = ItemLock("1", false)) } }
        fun fromCard() {
            val picture = photo("from-card")
            library.madeFrom(File(picture.path!!), listOf(card))
            doc.open(listOf(picture), null)
            until { doc.busy.value == null && list.isNotEmpty() && doc.crop != null }
            doc.dropCrop()
        }
        add("own")
        fromCard()
        assertTrue(doc.isPrivate)
        assertEquals(listOf(card.id), doc.sources.map { it.id })
        assertTrue("asks before it goes", doc.back())
        assertEquals(Leaving.DOCUMENT, doc.leaving)
        val made = wait { library.add(doc.buildPdf(), side = doc.side(), from = doc.sources, set = doc::asPrivate) }
        assertEquals(card.lock, made.lock)
        // Left unsaved, only the private page goes.
        doc.close()
        until { list.size == 1 }
        assertFalse(doc.isPrivate)
        assertFalse(doc.back())
        // The same after a restart.
        fromCard()
        assertEquals(2, list.size)
        assertEquals(1, model().pages.pages.value.size)
        // In the place of a document without a PIN, it gets it, too.
        doc = model()
        doc.clear()
        until { list.isEmpty() }
        val open = kept("t")
        edit(open)
        fromCard()
        assertEquals(card.lock, wait { library.replace(open.id, doc.buildPdf(), doc.side(), doc::asPrivate) }!!.lock)
    }

    /** Begun with the + there: whoever opens the tool next would see it without the PIN. */
    @Test
    fun aScanForTheSafeIsNotKeptInTheTool() {
        val saved = SavedStateHandle()
        doc = model(saved)
        add("own")
        assertFalse(doc.isPrivate)
        doc.into = Library.SAFE
        add("pass")
        assertTrue(doc.isPrivate && doc.isSecret)
        // Android closes PrintJet with the tool open, e.g. behind the camera: there is no other copy.
        doc = model(saved)
        assertEquals(2, list.size)
        assertTrue("asks before it goes", doc.back())
        assertEquals(Leaving.DOCUMENT, doc.leaving)
        // Left unsaved, it goes; what was there before stays.
        doc.close()
        until { list.size == 1 }
        assertFalse(doc.isPrivate)
        // PrintJet was swiped away with the tool open: the next start clears up.
        doc.into = Library.SAFE
        add("visa")
        assertEquals(1, model().pages.pages.value.size)
    }

    @Test
    fun closingStopsADocumentThatIsStillOpening() {
        val made = kept("u")
        doc.open(listOf(Library.of(app).uriOf(made)), null)
        doc.close()
        repeat(40) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertNull(doc.editing.value)
        assertNull(doc.busy.value)
    }

    @Test
    fun aDocumentOpensAtThePageThatWasBeingRead() {
        val made = kept("v", "w")
        PageInView.leave(Library.of(app).uriOf(made), 1)
        edit(made)
        assertEquals(page(1).id, doc.goTo.value)
        doc.close()
    }

    @Test
    fun theDocumentGoesWithItsOnlyPage() {
        val made = kept("x")
        edit(made)
        var left = false
        doc.deleteDocument { left = true }
        until { left }
        assertNull(doc.editing.value)
        assertNotNull(Library.of(app).tree[made.id]!!.binned)
        until { !work(made).exists() }
    }

    @Test
    fun removedPagesLeaveNoTextBehind() {
        add("a", "b")
        wait { doc.buildPdf(searchable = true) }
        val folder = doc.pages.dir.parentFile!!
        fun texts() = folder.walk().filter { it.isFile && it.name != "pages.json" && it.extension == "json" }.map { it.name }.toList()
        assertEquals(3, texts().size)
        doc.clear()
        until { list.isEmpty() && texts().isEmpty() }
    }

    @Test
    fun savingOnThePhoneKeepsThePagesHere() {
        add("a")
        wait { doc.buildPdf(searchable = true) }
        doc.kept()
        repeat(10) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals("they aren't in My files", 1, list.size)
        doc.saving = true
        assertTrue(doc.back())
        assertEquals(Leaving.SAVING, doc.leaving)
    }

    @Test
    fun aLockedPdfTakesNoOpenPagesAlong() {
        add("a")
        doc.setPassword("1234")
        assertNull(doc.side())
        doc.kept()
        assertEquals("they are nowhere else, so they stay", 1, list.size)
    }

    @Test
    fun textIsReadAgainOnlyForPagesThatChanged() {
        val read = ArrayList<String>()
        add("a", "b")
        doc.reader = TextReader { b, _ -> read += "${b.width}x${b.height}"; PageText(b.width, b.height, listOf(TextLine("words", 5f, 5f, 60f, 20f))) }
        wait { doc.buildPdf(searchable = true) }
        assertEquals(2, read.size)
        doc.setMode(page(0), Mode.GREY)
        doc.move(page(0), 1)
        doc.rotate(page(1), 90)
        until { list.any { it.rotation == 90 } && list.any { it.look.mode == Mode.GREY } }
        wait { doc.buildPdf(searchable = true) }
        assertEquals("only the turned page", 3, read.size)
    }

    @Test
    fun cleanUpSwitchesOnAndOffAndSaysWhenThereIsNothing() {
        val b = MadeUpPhotos.withFingers(MadeUpPhotos.page())
        doc.addPages(listOf(Uri.fromFile(MadeUpPhotos.jpeg(b, File(dir, "f.jpg"))), photo("empty")))
        until { list.size == 2 }
        idle()
        doc.cleanUp(page(0), null)
        idle()
        assertEquals(setOf(Fix.FINGERS), page(0).fixes)
        doc.cleanUp(page(0), Fix.SHARPEN)
        idle()
        assertEquals(Fix.SHARPEN.none, doc.message.value)
        assertEquals(setOf(Fix.FINGERS), page(0).fixes)
        doc.cleanUp(page(1), null)
        idle()
        assertEquals("Nothing on this page needs cleaning up.", doc.message.value)
        doc.cleanUp(page(0), Fix.FINGERS)
        until { page(0).fixes.isEmpty() }
        doc.cleanUp(page(0), Fix.FINGERS)
        until { page(0).fixes.isNotEmpty() }
        idle()
        doc.revertCleanUp()
        until { list.all { it.fixes.isEmpty() } }
    }

    @Test
    fun aFullPhoneSaysSoBeforeTheCameraOpens() {
        doc.room = { 1000 }
        doc.openScanner(Robolectric.buildActivity(Activity::class.java).get())
        assertTrue(doc.noRoom)
        assertNull(doc.request.value)
    }

    @Test
    fun oneCameraOpensHoweverOftenItIsAskedFor() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val request = IntentSenderRequest.Builder(PendingIntent.getActivity(app, 0, Intent(app, Activity::class.java), PendingIntent.FLAG_IMMUTABLE).intentSender).build()
        val ready = ArrayList<(IntentSenderRequest) -> Unit>()
        val failed = ArrayList<(String) -> Unit>()
        doc.room = { Long.MAX_VALUE }
        doc.scanner = { _, onReady, onError -> ready += onReady; failed += onError }
        doc.openScanner(activity)
        doc.openScanner(activity)
        assertEquals("tapped twice while Play services starts", 1, ready.size)
        failed[0]("Not now.")
        assertEquals("Not now.", doc.message.value)
        doc.openScanner(activity)
        assertEquals("asked again after a failure", 2, ready.size)
        doc.close()
        ready[1](request)
        assertNull("the tool was left before the answer came", doc.request.value)
        doc.openScanner(activity)
        ready[2](request)
        assertEquals(request, doc.takeRequest())
        doc.openScanner(activity)
        assertEquals("tapped once more while the camera opens", 3, ready.size)
        doc.scannerClosed()
        doc.openScanner(activity)
        assertEquals("the next scan", 4, ready.size)
        ready[3](request)
        doc.close()
        assertNull("the tool was left before it opened", doc.request.value)
    }
}
