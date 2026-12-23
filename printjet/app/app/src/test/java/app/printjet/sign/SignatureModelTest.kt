package app.printjet.sign

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.pdftools.Face
import app.printjet.pdftools.PdfTools
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject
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

/** From a photo or a document to a saved signature: none, one or several found, the AI, and the list of saved ones. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class SignatureModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var model: SignatureModel
    private val left get() = File(app.cacheDir, "signature-photo").walk().filter { it.isFile }.toList()

    @Before
    fun setUp() {
        model = SignatureModel(app)
        waitFor { model.saved != null }
    }

    private fun waitFor(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!done()) {
            check(System.currentTimeMillis() < end) { "timed out: ${model.making} ${model.busy} ${model.message}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun ready() = waitFor { model.busy == null }

    private fun file(b: Bitmap) = File.createTempFile("picture", ".jpg", tmp.root).also { f -> FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
    private fun page() = PaperPhoto(app).body(200f, 1100f)
    private val one get() = page().scrawl(11, 300f, 1300f, 330f)
    private val two get() = page().scrawl(11, 150f, 1300f, 330f).scrawl(13, 720f, 1300f, 330f)

    private fun open(p: PaperPhoto, search: Boolean): File = file(p.page).also { model.picture(it, search); ready() }

    @Test
    fun aPhotoFromTheCameraGoesStraightToTouchingUpTheOnlySignature() {
        assertTrue("on at first", model.auto)
        val page = one
        val photo = open(page, search = true)
        val touch = model.making as Making.Touch
        assertFalse("the photo isn't kept", photo.exists())
        assertFalse(touch.changed)
        // Back shows the photo with the frame around what was found.
        model.back()
        val crop = model.making as Making.Crop
        val there = page.signed.single()
        assertEquals(there.left.toFloat(), crop.corners.topLeft.x, 25f)
        assertEquals(there.bottom.toFloat(), crop.corners.bottomRight.y, 25f)
        model.back()
        assertNull(model.making)
    }

    @Test
    fun withSeveralOneIsChosenAndWithNoneTheFrameStays() {
        val page = two
        open(page, search = false)
        assertTrue("a picture from the gallery isn't searched by itself", model.making is Making.Crop)
        model.search(); ready()
        val found = model.making as Making.Found
        assertEquals(2, found.cuts.size)
        assertTrue(found.cuts[0].box.left < found.cuts[1].box.left)
        model.pick(found.cuts[1]); ready()
        val touch = model.making as Making.Touch
        assertEquals(page.signed[1].width().toFloat(), touch.paper.width.toFloat(), 60f)
        model.back()
        assertEquals("back to the list", found, model.making)
        model.byHand()
        assertTrue(model.making is Making.Crop)
        model.close()

        open(page(), search = true)
        assertTrue(model.making is Making.Crop)
        assertTrue(model.message!!.startsWith("No signature found"))
        model.close()
        assertNull(model.message)
    }

    @Test
    fun touchedUpInkIsSavedAndResetTakesTheChangesBack() {
        open(one, search = true)
        val touch = model.making as Making.Touch
        val w = touch.paper.width
        val h = touch.paper.height
        val ink = Ink.lifted(touch.paper, touch.strength)
        fun saved() = Ink.drawn(touch.pad.lines.toList(), w, h, ink)
        val plain = saved()!!
        // Rubbing out the left half.
        touch.pad.add(InkLine(listOf(InkPoint(w * 0.25f, 0f, w * 0.5f), InkPoint(w * 0.25f, h.toFloat(), w * 0.5f)), erase = true))
        assertTrue(touch.changed)
        assertTrue(saved()!!.width < plain.width * 0.6f)
        touch.pad.undo()
        assertEquals(plain.width, saved()!!.width)
        touch.pad.redo()
        touch.strength = 0.9f
        touch.reset()
        assertFalse(touch.changed)
        assertEquals(Making.STRENGTH, touch.strength)
        touch.pad.add(InkLine(listOf(InkPoint(2f, 2f, 6f), InkPoint(w - 2f, 2f, 6f))))
        assertTrue("a line drawn over the whole width counts", saved()!!.width >= w - 12)

        model.save(Color.BLUE) { saved() }; ready()
        assertNull(model.making)
        assertEquals(model.chosen, model.saved!!.single())
        assertEquals(Color.BLUE, model.chosen!!.color)
        assertTrue(File(app.noBackupFilesDir, "signatures").listFiles()!!.single().isFile)
        waitFor { left.isEmpty() }

        // Everything rubbed out: nothing is saved, and it says so.
        model.save(Color.BLUE) { null }; ready()
        assertTrue(model.message!!.startsWith("There is no ink"))
        assertEquals(1, model.saved!!.size)
    }

    @Test
    fun thicknessGoesFromZeroToAHundred() {
        assertEquals(1f, Ink.touch(0f, false), 0.01f)
        assertEquals(4f, Ink.touch(20f, false), 0.01f)
        assertEquals(16f, Ink.touch(100f, false), 0.01f)
        assertEquals(12f, Ink.touch(20f, true), 0.01f)
    }

    @Test
    fun picturesThatAreTooSmallOrNoneAreRefusedWithASentence() {
        for ((w, h) in listOf(49 to 400, 400 to 49)) {
            model.picture(file(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)), true); ready()
            assertTrue(model.message!!, model.message!!.contains("too small"))
            assertNull(model.making)
        }
        model.picture(file(Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888)), false); ready()
        assertTrue(model.making is Making.Crop)
        model.close()
        model.picture(File(tmp.root, "x.jpg").also { it.writeText("no picture") }, true); ready()
        assertTrue(model.message!!.contains("can't be read"))
    }

    @Test
    fun theAiFindsWhatIsAskedForWithSpaceAround() {
        open(one, search = false)
        val crop = model.making as Making.Crop
        val s = PaperPhoto(app).scrawl(11, 300f, 1300f, 330f).signed.single()
        ai.answers += """{"signatures":[{"left":${s.left},"top":${s.top},"right":${s.right},"bottom":${s.bottom}},{"left":5,"top":5,"right":5,"bottom":9}]}"""
        model.search(withAi = true); ready()
        assertEquals(model.message, 1, ai.asked.size)
        assertEquals(1, ai.asked.single().files.size)
        assertTrue("one box makes sense: straight on", model.making is Making.Touch)
        model.back()
        val c = crop.corners
        assertTrue("${c.topLeft} $s", c.topLeft.x < s.left - 10 && c.topLeft.y < s.top - 10 && c.bottomRight.x > s.right + 10 && c.bottomRight.y > s.bottom + 10)
        waitFor { left.isEmpty() }

        ai.problem = AiException("The AI is busy. Try again in a minute.")
        model.search(withAi = true); ready()
        assertEquals("The AI is busy. Try again in a minute.", model.message)
        assertTrue(model.making is Making.Crop)

        // Cancelled while it is asked: nothing comes of it.
        ai.whileAsking = { Thread.sleep(300) }
        model.search(withAi = true)
        assertEquals("Asking the AI", model.busy)
        waitFor { ai.asked.size == 3 }
        model.cancel()
        assertNull(model.busy)
        Thread.sleep(400)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(model.making is Making.Crop)
        assertNull(model.message)
    }

    @Test
    fun theAisBoxesAreScaledToThePhotoAndStayInside() {
        val answer = JSONObject("""{"signatures":[{"left":-20,"top":60,"right":60,"bottom":300},{"left":50,"top":50,"right":10,"bottom":90}]}""")
        // 60 x 40 of 100 x 100: 8 pixels of space, then twice as large.
        assertEquals(listOf(Rect(0, 104, 136, 200)), SignatureSearch.boxes(answer, 100, 100, 200, 200))
    }

    @Test
    fun aPageOfADocumentIsAPictureToo() {
        PdfTools.init(app)
        val signed = one.page
        val f = File(tmp.root, "Contract.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle.A4))
            val p = PDPage(PDRectangle.A4).also(d::addPage)
            PDPageContentStream(d, p).use { it.drawImage(LosslessFactory.createFromImage(d, signed), 0f, 0f, PDRectangle.A4.width, PDRectangle.A4.height) }
            d.save(f)
        }
        model.document(Uri.fromFile(f)); ready()
        var crop = model.making as Making.Crop
        assertEquals(2, crop.document!!.pages)
        assertEquals(0, crop.page)
        model.turnTo(1); ready()
        crop = model.making as Making.Crop
        assertEquals(1, crop.page)
        model.search(); ready()
        assertTrue(model.making is Making.Touch)
        model.close()
        waitFor { left.isEmpty() }
        assertTrue("the document itself stays", f.isFile)

        val locked = File(tmp.root, "Locked.pdf")
        PdfTools.protect(f, locked, "secret")
        model.document(Uri.fromFile(locked)); ready()
        assertEquals("Locked.pdf", model.locked!!.name)
        assertFalse(model.locked!!.wrong)
        model.unlock("no"); ready()
        assertTrue(model.locked!!.wrong)
        model.unlock("secret"); ready()
        assertNull(model.locked)
        assertTrue(model.making is Making.Crop)

        model.close()
        model.document(Uri.fromFile(file(signed))); ready()
        assertNull((model.making as Making.Crop).document)
        model.close()
        model.document(Uri.fromFile(File(tmp.root, "bad.pdf").also { it.writeText("%PDF-1.4 broken") })); ready()
        assertTrue(model.message!!, model.message!!.contains("can't be"))
        waitFor { left.isEmpty() }
    }

    @Test
    fun turningKeepsTheFrameOnTheSameThing() {
        open(one, search = true)
        model.back()
        val before = model.making as Making.Crop
        model.turn(); ready()
        val after = model.making as Making.Crop
        assertEquals(before.photo.height, after.photo.width)
        assertEquals(before.corners.height, after.corners.width, 0.5f)
        assertEquals(before.photo.height - before.corners.bottomLeft.y, after.corners.topLeft.x, 0.5f)
        assertEquals(before.corners.bottomLeft.x, after.corners.topLeft.y, 0.5f)
        repeat(3) { model.turn(); ready() }
        assertEquals(before.corners.topLeft.x, (model.making as Making.Crop).corners.topLeft.x, 0.5f)
    }

    @Test
    fun theFrameAndTheTurnsCanBeTakenBackOneByOne() {
        open(one, search = false)
        val crop = model.making as Making.Crop
        val first = crop.corners
        model.undoCrop()
        assertEquals("nothing yet", first, crop.corners)
        crop.put(crop.whole)
        crop.put(crop.whole)
        assertEquals("the same frame is no step", 1, crop.steps.size)
        model.search(); ready()
        model.back()
        val there = crop.corners
        model.turn(); ready()
        model.turn(); ready()
        val turned = model.making as Making.Crop
        assertTrue(turned.found)
        // The finger moves it in many small ways, and is lifted once.
        repeat(5) { turned.corners = turned.corners.scaled(0.99f) }
        turned.step()
        assertEquals(5, turned.steps.size)

        model.undoCrop()
        assertEquals(crop.photo.width - there.bottomRight.x, turned.corners.topLeft.x, 0.5f)
        repeat(2) { model.undoCrop(); ready() }
        val back = model.making as Making.Crop
        assertTrue("not a pixel is different", back.photo.sameAs(crop.photo))
        assertTrue("still found", back.found)
        there.all.zip(back.corners.all).forEach { (a, b) -> assertEquals(0f, (a - b).getDistance(), 0.5f) }
        model.undoCrop()
        assertEquals(crop.whole, back.corners)
        model.undoCrop()
        assertEquals(first, back.corners)
        assertTrue(back.steps.isEmpty())
    }

    @Test
    fun deletedSignaturesComeBackWithUndoAndGoWithTheNextStart() {
        fun make(n: Int) { model.save(n) { Bitmap.createBitmap(30 + n, 20, Bitmap.Config.ARGB_8888).also { it.eraseColor(Ink.BLACK) } }; ready(); Thread.sleep(3) }
        (1..3).forEach(::make)
        val (c, b, a) = model.saved!!
        assertEquals(31, a.width)
        assertEquals("the new one is in use", c, model.chosen)
        model.delete(c)
        waitFor { model.saved!!.size == 2 }
        assertEquals(b, model.chosen)
        assertTrue("pages that use it keep it", c.file.isFile)
        model.delete(a)
        waitFor { model.saved!!.size == 1 }
        model.undoDelete()
        waitFor { model.saved!!.size == 2 }
        assertEquals(listOf(b, a), model.saved)
        model.undoDelete()
        waitFor { model.saved!!.size == 3 }
        assertEquals(listOf(c, b, a), model.saved)
        assertTrue(model.deleted.isEmpty())
    }

    @Test
    fun aSeeThroughPictureIsInkOnWhitePaper() {
        val photo = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        val ink = PaperPhoto(app).scrawl(11, 300f, 1300f, 500f)
        val at = ink.signed.single()
        for (y in 0 until at.height()) for (x in 0 until at.width()) {
            val dark = 255 - Color.green(ink.page.getPixel(at.left + x, at.top + y))
            if (dark > 60) photo.setPixel(300 + x, 300 + y, Color.argb(dark, 0, 0, 0))
        }
        val png = File(tmp.root, "clear.png").also { f -> FileOutputStream(f).use { photo.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        model.picture(png, search = true); ready()
        val touch = model.making as Making.Touch
        assertEquals(at.width().toFloat(), Ink.fromPhoto(touch.paper, touch.strength)!!.width.toFloat() , at.width() * 0.15f)
    }

    @Test
    fun cancelledWhileThePictureIsMadeReadyNothingIsSent() {
        open(one, search = false)
        ai.answers += """{"signatures":[]}"""
        model.search(withAi = true)
        model.cancel()
        Thread.sleep(1500)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ai.asked.isEmpty())
        assertTrue(model.making is Making.Crop)
    }

    @Test
    fun nothingElseBeginsWhileOneIsOpened() {
        val slow = file(one.page)
        model.document(Uri.fromFile(slow))
        model.draw()
        model.type()
        assertNull("the document would take its place", model.making)
        val late = file(one.page)
        model.picture(late, search = true)
        assertFalse(late.exists())
        ready()
        assertTrue(model.making is Making.Crop)
        // A picture that took long to arrive doesn't push a drawing aside either.
        model.close()
        model.draw()
        val drawing = model.making
        val later = file(one.page)
        model.picture(later, search = true); ready()
        assertEquals(drawing, model.making)
        assertFalse(later.exists())
        assertTrue(model.message!!.startsWith("The picture wasn't used"))
    }

    @Test
    fun aNewOneBeginsWithWhatTheLastOneWasMadeWith() {
        model.habits.run { color = Color.RED; pen = 2f; thickness = 60f; face = Face.CAVEAT; bold = 0.5f }
        model.save(Color.RED) { Bitmap.createBitmap(30, 20, Bitmap.Config.ARGB_8888).also { it.eraseColor(Ink.BLACK) } }; ready()
        SignatureModel(app).habits.run { assertEquals(listOf(Color.RED, 2f, 60f, Face.CAVEAT, 0.5f), listOf(color, pen, thickness, face, bold)) }
    }

    @Test
    fun theSwitchForPhotosIsRemembered() {
        model.findAtOnce(false)
        assertFalse(SignatureModel(app).auto)
    }
}
