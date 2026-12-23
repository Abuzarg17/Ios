package app.printjet.idcard

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.printjet.Fit
import app.printjet.PrintDocument
import app.printjet.PrintRunner
import app.printjet.PrintSettings
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.docscan.TextReader
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfTools
import app.printjet.scan.Corners
import app.printjet.scan.DocFilter
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import app.printjet.ui.Shortcut
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The steps from a card to its page, what is kept and what is deleted, and the PDF that comes out. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class IdCardModelTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val cache = File(app.cacheDir, "pictures")
    private val photos = File(app.noBackupFilesDir, "idcard")

    private fun model(saved: SavedStateHandle = SavedStateHandle()) = IdCardModel(app, saved).also { it.reader = TextReader { p, _ -> PageText(p.width, p.height, emptyList()) } }

    /** Android ends the process. */
    private fun ends(vararg models: IdCardModel) = ViewModelStore().run {
        models.forEachIndexed { i, m -> put("$i", m) }
        clear()
    }

    private fun <T> await(block: suspend () -> T): T = runBlocking {
        val job = async(Dispatchers.Default) { block() }
        while (!job.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        job.await()
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "took too long" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun IdCardModel.take(picture: Bitmap = MadeUpCards.card(), chosen: Boolean = false, at: SideAt? = null) {
        expect(at)
        add(MadeUpCards.file(cache, picture), chosen)
        until { busy.value == null }
    }

    private fun near(a: Int, b: Int) = listOf<(Int) -> Int>(Color::red, Color::green, Color::blue).all { abs(it(a) - it(b)) < 30 }

    /** In a picture of a PDF page red and blue may have changed places (see TestApp). */
    private fun nearPdf(a: Int, b: Int) = near(a, b) || near(a, Color.rgb(Color.blue(b), Color.green(b), Color.red(b)))

    @Test
    fun oneSideIsFirstAndTheChoiceIsRemembered() {
        val first = model()
        assertEquals(listOf(IdType.CARD, false, IdPaper.A4), first.state.value.run { listOf(type, both, paper) })
        first.choose(IdType.CARD, both = true)
        assertTrue(model().state.value.both)
        // A passport in between doesn't change it.
        model().choose(IdType.PASSPORT, both = false)
        assertTrue(model().state.value.both)
        first.take()
        first.choose(IdType.CARD, both = false)
        assertTrue("not once a photo is there", first.state.value.both)
    }

    @Test
    fun bothSidesComeOneAfterTheOtherOntoOnePage() {
        val m = model()
        m.choose(IdType.CARD, both = true)
        m.take()
        assertEquals("its frame first", SideAt(0, 0), m.state.value.crop?.at)
        m.cropDone()
        assertTrue(m.state.value.needsBack)
        val front = m.state.value.pages[0][0]
        m.take(MadeUpCards.card(back = true))
        assertEquals(SideAt(0, 1), m.state.value.crop?.at)
        // The same side again: the front stays, and there are still two.
        m.take(MadeUpCards.card(back = true), at = SideAt(0, 1))
        m.cropDone()
        assertEquals(listOf(2), m.state.value.pages.map { it.size })
        assertEquals(front, m.state.value.pages[0][0])
        assertFalse(m.state.value.needsBack)
        assertTrue("the photos handed over are gone", cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun theFrontAloneIsAPageAndTheBackCanStillCome() {
        val m = model()
        m.choose(IdType.CARD, both = true)
        m.take()
        m.cropDone()
        m.frontOnly()
        assertFalse(m.state.value.needsBack)
        assertEquals(listOf(1), m.state.value.pages.map { it.size })
        m.setPaper(IdPaper.ORIGINAL)
        m.addBack()
        assertTrue(m.state.value.needsBack)
        assertEquals("two sides need a page", IdPaper.A4, m.state.value.paper)
    }

    @Test
    fun withOneSideEachPhotoIsAPageAndHasNoFrameFirst() {
        val m = model()
        m.take()
        assertNull(m.state.value.crop)
        m.take(MadeUpCards.card(back = true))
        assertEquals(listOf(1, 1), m.state.value.pages.map { it.size })
        // A photo from the gallery isn't cut out yet.
        m.take(MadeUpCards.photo(), chosen = true)
        assertEquals(SideAt(2, 0), m.state.value.crop?.at)
        assertTrue(m.cropUnsaved)
        m.cropCancel()
        assertEquals("not wanted", 2, m.state.value.pages.size)
    }

    @Test
    fun aRetakenPhotoCanBeTakenBack() {
        val m = model()
        m.take()
        val old = m.state.value.pages
        m.take(MadeUpCards.photo(), chosen = true, at = SideAt(0, 0))
        assertTrue(m.state.value.pages != old)
        m.cropCancel()
        assertEquals(old, m.state.value.pages)
        m.take(MadeUpCards.photo(), chosen = true, at = SideAt(0, 0))
        m.take(MadeUpCards.photo(), chosen = true, at = SideAt(0, 0))
        m.cropCancel()
        assertEquals("however often it was taken", old, m.state.value.pages)
        m.turn(SideAt(0, 0))
        m.remove(SideAt(0, 0))
        assertTrue(m.state.value.pages.isEmpty())
        m.undo()
        m.undo()
        assertEquals(old, m.state.value.pages)
        assertTrue(m.undoable.value.isEmpty())
    }

    @Test
    fun aCardInAPhotoIsFoundAndOtherShapesAreNot() {
        val m = model()
        val seen = mutableListOf<Int>()
        // In the small picture that is looked at.
        m.finder = { b -> seen += maxOf(b.width, b.height); MadeUpCards.leaning.scaled(b.width / 2800f) }
        m.take(MadeUpCards.photo(), chosen = true)
        assertEquals(listOf(1000), seen)
        m.state.value.pages[0][0].corners.all.zip(MadeUpCards.leaning.all) { a, b -> assertTrue("$a $b", (a - b).getDistance() < 4) }
        m.take()
        assertEquals("a scan that is a card already isn't searched", 1, seen.size)
        m.finder = { Corners.all(500f, 500f) }
        m.take(MadeUpCards.photo(), chosen = true)
        assertEquals("a square is no card", Corners.all(2800f, 2100f), m.state.value.crop?.corners)
        m.finder = { null }
        m.auto()
        until { m.busy.value == null }
        assertTrue(m.message.value!!.startsWith("No clear edges"))
        m.frame(MadeUpCards.leaning)
        m.whole()
        assertEquals(Corners.all(2800f, 2100f), m.state.value.crop?.corners)
    }

    @Test
    fun originalMakesTwoPagesOfTwoSides() {
        val m = model()
        m.choose(IdType.CARD, both = true)
        repeat(2) { m.take(MadeUpCards.card(it == 1)); m.cropDone() }
        val (front, back) = m.state.value.pages.single()
        m.setPaper(IdPaper.LEGAL)
        assertEquals(1, m.state.value.pages.size)
        m.setPaper(IdPaper.ORIGINAL)
        assertEquals(listOf(listOf(front), listOf(back)), m.state.value.pages)
        val pdf = await { m.makePdf(IdUse.SAVE) }
        PdfTools.init(app)
        PDDocument.load(pdf).use { d ->
            assertEquals(2, d.numberOfPages)
            for (page in d.pages) assertEquals(listOf(240.48f, 149.76f), listOf(page.mediaBox.width, page.mediaBox.height))
        }
        PdfPictures.use(pdf) { p ->
            assertTrue("with its corners, as photographed", nearPdf(p.draw(0, 1f).getPixel(1, 1), Color.rgb(20, 90, 160)))
        }
        m.undo()
        assertEquals("until it is undone", listOf(listOf(front, back)), m.state.value.pages)
        assertEquals(IdPaper.LEGAL, m.state.value.paper)
    }

    @Test
    fun aCardAlwaysStartsOnA4AndAPassportOnceASizeWasChosenOnTheLast() {
        val m = model()
        m.take()
        assertEquals(IdPaper.A4, model().also { it.choose(IdType.PASSPORT, false) }.state.value.paper)
        m.setPaper(IdPaper.LETTER)
        assertEquals(IdPaper.A4, model().state.value.paper)
        assertEquals(IdPaper.LETTER, model().also { it.choose(IdType.PASSPORT, false) }.state.value.paper)
        // The next card starts on A4 again, but nobody chose that.
        m.close()
        m.take()
        assertEquals(IdPaper.LETTER, model().also { it.choose(IdType.PASSPORT, false) }.state.value.paper)
    }

    /** What pdfbox reads of the pictures on a page: each one's matrix, in points from the left lower corner. */
    private fun pictures(pdf: File): List<List<Float>> = Regex("q ([-\\d. ]+) cm /Im\\d Do").findAll(String(pdf.readBytes(), Charsets.ISO_8859_1)).map { m -> m.groupValues[1].split(' ').map { it.toFloat() } }.toList()

    @Test
    fun theCardsOnThePdfHaveTheirRealSize() {
        val m = model()
        m.choose(IdType.CARD, both = true)
        m.reader = TextReader { p, _ -> PageText(p.width, p.height, listOf(TextLine("SAMPLE ${p.width > p.height}", p.width * 0.4f, p.height * 0.3f, p.width * 0.6f, p.height * 0.4f))) }
        m.take()
        m.cropDone()
        m.take(MadeUpCards.card(back = true, width = 1040, height = 1670))
        m.cropDone()
        m.setName("Sara / card")
        val pdf = await { m.makePdf(IdUse.SAVE) }
        assertEquals("Sara   card.pdf", pdf.name)
        val (front, back) = pictures(pdf)
        assertEquals("85 mm wide, 53 mm high", listOf(240.48f, 0f, 0f, 149.76f), front.take(4))
        assertEquals("upright, as it was photographed", listOf(149.76f, 0f, 0f, 240.48f), back.take(4))
        assertEquals((595.44f - 240.48f) / 2, front[4], 0.01f)
        assertEquals("the gap is 8 % of the page", 841.68f * 0.08f, front[5] - (back[5] + back[3]), 0.01f)
        assertEquals(841.68f / 2, (front[5] + back[5] + back[3]) / 2, 0.01f)
        val raw = String(pdf.readBytes(), Charsets.ISO_8859_1)
        assertTrue("300 dots an inch", raw.contains("/Width 1002 /Height 624") && raw.contains("/Width 624 /Height 1002"))
        assertTrue(raw.contains("/PrintScaling /None"))
        PdfTools.init(app)
        PDDocument.load(pdf).use { d ->
            assertEquals(listOf(595.44f, 841.68f), d.getPage(0).mediaBox.run { listOf(width, height) })
            val words = mutableListOf<Pair<Float, Float>>()
            val text = object : PDFTextStripper() {
                override fun writeString(text: String, at: MutableList<com.tom_roush.pdfbox.text.TextPosition>) {
                    words += at.first().xDirAdj to at.first().yDirAdj
                    super.writeString(text, at)
                }
            }.getText(d)
            assertEquals(listOf("SAMPLE true", "SAMPLE false"), text.trim().lines())
            assertEquals("over the words of the front", front[4] + 240.48f * 0.4f, words[0].first, 0.5f)
            assertEquals(841.68f - front[5] - 149.76f * 0.62f, words[0].second, 1.5f)
        }
        PdfPictures.use(pdf) { p ->
            val page = p.draw(0, 300 / 72f)
            System.getenv("PRINTJET_SHOTS")?.let { File(it).mkdirs(); File(it, "idcard-pdf.png").outputStream().use { o -> page.compress(Bitmap.CompressFormat.PNG, 100, o) }; pdf.copyTo(File(it, "idcard.pdf"), overwrite = true) }
            assertTrue("white around it", nearPdf(page.getPixel(730, 1300), Color.WHITE))
            assertTrue("the card's edge", nearPdf(page.getPixel(748, 1300), Color.rgb(20, 90, 160)))
            assertTrue("its corner is round", nearPdf(page.getPixel(742, 992), Color.WHITE))
        }
        PrintDocument.open(app, listOf(Uri.fromFile(pdf)), "application/pdf").use { d ->
            assertTrue("PrintJet prints it at that size", d.actualSize)
            assertEquals(Fit.ACTUAL, d.settingsFor(PrintSettings()).docFit)
        }
        // Forms and labels from elsewhere ask for no scaling as well: they keep Fit and Fill.
        PDDocument().use { d ->
            d.addPage(PDPage())
            d.documentCatalog.cosObject.setItem("ViewerPreferences", COSDictionary().apply { setName("PrintScaling", "None") })
            d.save(File(app.filesDir, "Letter.pdf"))
        }
        PrintDocument.open(app, listOf(Uri.fromFile(File(app.filesDir, "Letter.pdf"))), "application/pdf").use { assertFalse("others as chosen", it.actualSize) }
        assertTrue("made, but not in its place yet", m.unsaved)
        m.saved()
        assertFalse("saved: it can be left", m.unsaved)
        m.turn(SideAt(0, 0))
        assertTrue(m.unsaved)
    }

    @Test
    fun aCrookedCardComesOutStraight() {
        val m = model()
        m.finder = { b -> MadeUpCards.leaning.scaled(b.width / 2800f) }
        m.take(MadeUpCards.photo(), chosen = true)
        m.cropDone()
        val picture = IdPictures.card(m.state.value.pages[0][0], 1002, 624)
        val card = MadeUpCards.card(width = 1002, height = 624)
        for ((x, y) in listOf(8 to 8, 994 to 8, 994 to 616, 8 to 616, 198 to 288, 198 to 450, 80 to 400, 900 to 300)) assertTrue("$x $y", near(picture.getPixel(x, y), card.getPixel(x, y)))
        m.turn(SideAt(0, 0))
        val upright = IdPictures.card(m.state.value.pages[0][0], 624, 1002)
        assertTrue("turned clockwise", near(upright.getPixel(624 - 288, 198), card.getPixel(198, 288)))
    }

    @Test
    fun theFilterIsOneForBothSides() {
        val m = model()
        m.choose(IdType.CARD, both = true)
        repeat(2) { m.take(MadeUpCards.card(it == 1)); m.cropDone() }
        m.setFilter(DocFilter.Mode.GREY)
        val pdf = await { m.makePdf(IdUse.PRINT) }
        PdfPictures.use(pdf) { p ->
            val page = p.draw(0, 1f)
            for (y in 240 until 600 step 3) for (x in 180 until 410 step 3) page.getPixel(x, y).let { assertTrue("$x $y", abs(Color.red(it) - Color.blue(it)) < 4) }
        }
        assertTrue("printing isn't saving", m.unsaved)
        assertEquals("the next card has its own colours", DocFilter.Mode.ORIGINAL, model().state.value.filter)
    }

    @Test
    fun withoutTheTextThereIsStillAPdf() {
        val m = model()
        m.reader = TextReader { _, _ -> error("still downloading") }
        m.take()
        assertTrue(await { m.makePdf(IdUse.SHARE) }.length() > 1000)
        assertTrue(m.message.value!!.startsWith("The text couldn't be read"))
        m.say(null)
        await { m.makePdf(IdUse.PRINT) }
        assertNull("not needed for printing", m.message.value)
    }

    @Test
    fun nothingStaysWhenTheToolIsLeft() {
        val m = model()
        m.take()
        val pdf = await { m.makePdf(IdUse.SHARE) }
        assertTrue(pdf.isFile && photos.walk().any { it.isFile })
        m.close()
        until { !pdf.exists() && photos.walk().none { it.isFile } }
        assertTrue(m.state.value.pages.isEmpty())
        assertFalse(m.unsaved)
        // Left in the middle of taking one in, and used again at once.
        m.add(MadeUpCards.file(cache, MadeUpCards.card()), chosen = false)
        m.close()
        m.take(MadeUpCards.card(back = true))
        until { photos.walk().count { it.isFile } == 1 }
        assertEquals(m.state.value.pages[0][0].file, photos.walk().single { it.isFile })
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aPhotoIsKeptUprightAndWithoutWhereItWasTaken() {
        val f = MadeUpCards.file(cache, MadeUpCards.card())
        ExifInterface(f.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "52/1,0/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            saveAttributes()
        }
        val m = model()
        m.add(f, chosen = false)
        until { m.busy.value == null }
        val side = m.state.value.pages[0][0]
        assertEquals(listOf(1040, 1670), listOf(side.width, side.height))
        assertFalse(side.isWide)
        assertNull(ExifInterface(side.file.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE))
    }

    @Test
    fun everythingIsThereAgainAfterAndroidClosedPrintJet() {
        val saved = SavedStateHandle()
        val m = model(saved)
        m.choose(IdType.CARD, both = true)
        m.take()
        m.frame(MadeUpCards.leaning.scaled(0.5f))
        m.setName("Sara")
        m.expect(SideAt(0, 0))
        val state = m.state.value
        // The camera is in front, and the photo arrives in the new run.
        val again = model(SavedStateHandle.createHandle(saved.savedStateProvider().saveState(), null))
        assertEquals(state.toString(), again.state.value.toString())
        again.add(MadeUpCards.file(cache, MadeUpCards.card(back = true)), chosen = false)
        until { again.busy.value == null }
        assertEquals("in the place of the front", 1, again.state.value.pages.single().size)
        assertTrue(again.state.value.pages[0][0] != state.pages[0][0])
        // Another run without the tool: they go, and the PDF for other apps too.
        lateinit var pdf: File
        await { pdf = again.makePdf(IdUse.SHARE) }
        assertTrue(pdf.exists())
        await { IdCardModel.clearUp(app) }
        assertTrue("not while they are open in another window", pdf.exists() && again.state.value.pages[0][0].file.exists())
        ends(m, again)
        await { IdCardModel.clearUp(app) }
        assertTrue(photos.walk().none { it.isFile })
        assertFalse(pdf.exists())
    }

    @Test
    fun aPhotoTakenAgainCanBeTakenBackAlsoAfterAndroidClosedPrintJet() {
        val saved = SavedStateHandle()
        val m = model(saved)
        m.take()
        val old = m.state.value.pages
        m.take(MadeUpCards.photo(), chosen = true, at = SideAt(0, 0))
        val again = model(SavedStateHandle.createHandle(saved.savedStateProvider().saveState(), null))
        assertTrue("the frame of the new one is open", again.cropUnsaved)
        again.cropCancel()
        assertEquals(old, again.state.value.pages)
    }

    @Test
    fun picturesFromElsewhereAreRecognised() {
        val m = model()
        fun open(vararg p: Bitmap) {
            m.open(p.map { Uri.fromFile(MadeUpCards.file(cache, it)) })
            until { m.busy.value == null }
        }
        open(MadeUpCards.card(), MadeUpCards.card(back = true))
        assertNull(m.message.value)
        assertEquals("two pictures of a card are its sides", listOf(2), m.state.value.pages.map { it.size })
        assertTrue("the copies are gone", cache.listFiles().orEmpty().isEmpty())
        m.reader = TextReader { p, _ -> PageText(p.width, p.height, listOf(TextLine("P<UTOSAMPLE<<SARA<<<<<<<<<<<<<<<<<<<<<<<<<<<", 0f, 0f, 9f, 9f))) }
        open(MadeUpCards.passport(), MadeUpCards.passport())
        assertEquals(IdType.PASSPORT, m.state.value.type)
        assertEquals(listOf(1, 1), m.state.value.pages.map { it.size })
        val bad = File(app.filesDir, "bad.jpg").apply { writeText("no picture") }
        m.open(listOf(Uri.fromFile(bad)))
        until { m.busy.value == null }
        assertEquals("This picture can't be read.", m.message.value)
        assertTrue("a file of the user's stays", bad.isFile)
        assertNotNull(m.state.value)
    }

    @Test
    fun withoutItsLastSideTheToolStartsAgainOnA4() {
        val m = model()
        m.choose(IdType.CARD, both = true)
        m.take()
        m.cropDone()
        m.frontOnly()
        m.setPaper(IdPaper.ORIGINAL)
        val before = m.state.value
        m.remove(SideAt(0, 0))
        assertEquals(listOf(true, IdPaper.A4), m.state.value.run { listOf(both, paper) })
        idLayout(m.state.value.type, m.state.value.paper, listOf(true, true))
        m.undo()
        assertEquals(before, m.state.value)
    }

    private val passportLine = "P<UTOSAMPLE<<SARA<<<<<<<<<<<<<<<<<<<<<<<<<<<"

    @Test
    fun cardsAndPassportsDoNotShareASize() {
        val m = model()
        m.reader = TextReader { p, _ -> PageText(p.width, p.height, if (p.height > p.width) listOf(TextLine(passportLine, 0f, 0f, p.width.toFloat(), 9f)) else listOf("SAMPLE", "SARA").map { TextLine(it, 0f, 0f, 9f, 9f) }) }
        fun open(vararg p: Bitmap) {
            m.open(p.map { Uri.fromFile(MadeUpCards.file(cache, it)) })
            until { m.busy.value == null }
        }
        open(MadeUpCards.card(), MadeUpCards.passport())
        assertEquals(IdType.CARD, m.state.value.type)
        assertEquals("a passport is no back", listOf(1), m.state.value.pages.map { it.size })
        assertTrue(m.message.value!!.startsWith("Only the cards are here."))
        open(MadeUpCards.passport(), MadeUpCards.card())
        assertEquals(IdType.PASSPORT, m.state.value.type)
        assertEquals(1, m.state.value.pages.size)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aPageWithTwoSidesStaysACard() {
        val m = model()
        m.choose(IdType.CARD, both = true)
        repeat(2) { m.take(MadeUpCards.card(it == 1)); m.cropDone() }
        m.setType(IdType.PASSPORT)
        assertEquals(IdType.CARD, m.state.value.type)
    }

    @Test
    fun copiesFromOthersGoAlsoWhenTheToolIsLeftBeforeItGetsToThem() {
        val m = model()
        m.open(List(3) { Uri.fromFile(MadeUpCards.file(cache, MadeUpCards.card())) })
        m.close()
        until { cache.listFiles().orEmpty().isEmpty() && photos.walk().none { it.isFile } }
        // From Scan document they come in a folder of their own.
        val files = await { IdCardModel.handOver(app) { dir -> List(3) { MadeUpCards.file(dir, MadeUpCards.card()) } } }
        await { IdCardModel.clearUp(app) }
        assertTrue("not cleared up on their way", files.all { it.isFile })
        m.open(files.map(Uri::fromFile))
        m.close()
        until { photos.walk().none { it.isFile } }
        assertTrue(runCatching { await { IdCardModel.handOver(app) { dir -> MadeUpCards.file(dir, MadeUpCards.card()); error("full") } } }.isFailure)
        assertTrue(photos.walk().none { it.isFile })
        // What never arrived goes the next day, not a photo that another tool waits for.
        val (lost, new) = List(2) { MadeUpCards.file(cache, MadeUpCards.card()) }
        lost.setLastModified(System.currentTimeMillis() - 25 * 60 * 60 * 1000L)
        await { IdCardModel.clearUp(app) }
        assertEquals(listOf(false, true), listOf(lost.exists(), new.exists()))
    }

    @Test
    fun pagesOfAScanAreNotAddedToItAgain() {
        val m = model()
        val files = await { IdCardModel.handOver(app) { dir -> listOf(MadeUpCards.file(dir, MadeUpCards.card())) } }
        m.open(files.map(Uri::fromFile))
        until { m.busy.value == null }
        assertTrue(await { m.asPhotos() }.isEmpty())
        m.take()
        assertEquals("only the new one", 1, await { m.asPhotos() }.size)
    }

    @Test
    fun nothingOfAPrivateDocumentIsKeptAndItsPicturesStayPrivate() {
        val library = Library.of(app)
        val saved = SavedStateHandle()
        val m = model(saved)
        val doc = await { library.add(MadeUpCards.file(File(app.filesDir, "own"), MadeUpCards.card())) }
        fun kept() = SavedStateHandle.createHandle(saved.savedStateProvider().saveState(), null).get<Bundle>("idcard")!!.containsKey("state")
        m.open(listOf(library.uriOf(doc)))
        until { m.busy.value == null }
        assertTrue(kept())
        await { library.update(doc.id) { it.copy(lock = ItemLock("1", false)) } }
        assertFalse(kept())
        val page = await { m.asPhotos() }.single()
        assertTrue(library.isPrivate(listOf(Uri.fromFile(page))))
        assertEquals("nothing comes back", 0, model(SavedStateHandle.createHandle(saved.savedStateProvider().saveState(), null)).state.value.pages.size)
        m.remove(SideAt(0, 0))
        assertEquals("nor with Undo", 0, model(SavedStateHandle.createHandle(saved.savedStateProvider().saveState(), null)).also { it.undo() }.state.value.pages.size)
    }

    @Test
    fun aPhotoThatArrivesDuringOtherWorkWaits() {
        val m = model()
        m.add(MadeUpCards.file(cache, MadeUpCards.card()), chosen = false)
        m.add(MadeUpCards.file(cache, MadeUpCards.card(back = true)), chosen = false)
        until { m.busy.value == null && m.state.value.pages.size == 2 }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aSignedCardStillPrintsAtItsRealSizeAndSharp() {
        val m = model()
        m.take()
        val pdf = await { m.makePdf(IdUse.SAVE) }
        PdfTools.init(app)
        val signed = File(app.filesDir, "signed.pdf")
        PDDocument.load(pdf).use { d ->
            // As large as a real one: the mark is no longer within the last part of the file.
            d.getPage(0).cosObject.setItem("Extra", d.document.createCOSStream().apply { createOutputStream().use { it.write(ByteArray(200_000) { i -> (i * 31 % 251).toByte() }) } })
            d.save(signed)
        }
        val raw = String(signed.readBytes(), Charsets.ISO_8859_1)
        assertTrue(raw.indexOf("/PrintJetRealSize") in 0 until raw.length - 65_536)
        PrintDocument.open(app, listOf(Uri.fromFile(signed)), "application/pdf").use { d ->
            assertTrue(d.actualSize)
            assertEquals(300, PrintRunner.pdfDpi(d, PrintSettings()))
        }
    }

    @Test
    fun theTilePassportStartsWithAPassport() {
        val m = model()
        m.open(emptyList(), Shortcut.PASSPORT)
        assertEquals(IdType.PASSPORT, m.state.value.type)
        m.close()
        // A picture that doesn't look like one is still what was asked for.
        m.open(listOf(Uri.fromFile(MadeUpCards.file(cache, MadeUpCards.card()))), Shortcut.PASSPORT)
        until { m.busy.value == null }
        assertEquals(IdType.PASSPORT, m.state.value.type)
        assertEquals(1, m.state.value.pages.size)
    }

    @Test
    fun theTypeCanBeChangedAndACardCanBecomeADocument() {
        val m = model()
        m.take()
        m.setType(IdType.PASSPORT)
        assertEquals("a wide one lies on its side", listOf(496.8f, 0f, 0f, 352.8f), pictures(await { m.makePdf(IdUse.PRINT) }).single().take(4))
        m.frame(MadeUpCards.leaning)
        val cut = await { m.asPhotos() }.single()
        val size = android.graphics.BitmapFactory.decodeFile(cut.path)
        assertEquals(listOf(1670, 1040), listOf(size.width, size.height))
        assertEquals(Offset.Zero, m.state.value.pages[0][0].corners.topLeft)
    }
}
