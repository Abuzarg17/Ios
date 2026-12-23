package app.printjet.markup

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.Signature
import app.printjet.text.DocText
import app.printjet.text.LittleTextTest
import app.printjet.ui.PageInView
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Steps, tools and saving of Edit PDF, without its screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class MarkupModelTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val model = MarkupModel(app)

    @After
    fun tearDown() {
        DocText.reader = TextReader.MlKit
    }

    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "This took too long; message: ${model.message.value}" }
            Thread.sleep(5)
        }
    }

    /** Runs [work] while the main thread goes on. */
    private fun <T> run(work: suspend () -> T): T {
        val job = CoroutineScope(Dispatchers.Main.immediate).async { work() }
        until { job.isCompleted }
        return runBlocking { job.await() }
    }

    private fun pdf(vararg texts: String): File {
        PdfTools.init(app)
        return File(app.filesDir, "Letter.pdf").also { f ->
            PDDocument().use { d ->
                for (t in texts) {
                    val page = PDPage(PDRectangle(400f, 600f)).also(d::addPage)
                    if (t.isNotEmpty()) PDPageContentStream(d, page).use { c -> c.beginText(); c.setFont(PDType1Font.HELVETICA, 14f); c.newLineAtOffset(50f, 500f); c.showText(t); c.endText() }
                }
                d.save(f)
            }
        }
    }

    private fun open(from: Uri) {
        model.open(listOf(from))
        until { model.files.value.isNotEmpty() && model.busy.value == null }
    }

    private fun words(f: File) = PDDocument.load(f).use { PDFTextStripper().getText(it) }

    private fun shape(kind: ShapeKind, x: Float, y: Float) { model.choose(MarkTool.SHAPES); model.place(model.prefs.shape(kind)); model.put(Offset(x, y)) }

    @Test
    fun oneChangeIsOneStep() {
        open(Uri.fromFile(pdf("One", "Two")))
        shape(ShapeKind.OVAL, 200f, 200f)
        val first = model.marks
        // A finger that moves reports many places.
        val held = model.marks.items
        for (x in 1..9) model.move(held, Offset(x * 5f, 0f))
        model.done()
        assertEquals(245f, model.one!!.x, 0.01f)
        model.undo()
        assertEquals(first, model.marks)
        assertTrue(model.canRedo)
        model.redo()
        assertEquals(245f, model.marks.items.single().x, 0.01f)
        model.undo()
        shape(ShapeKind.STAR, 100f, 100f)
        assertFalse("something new ends redo", model.canRedo)

        // Undoing something on another page goes there.
        model.turnTo(1)
        model.undo()
        assertEquals(0, model.page)
        assertEquals(1, model.marks.items.size)
        model.undo()
        assertFalse(model.canUndo)
        assertFalse(model.unsaved)
    }

    @Test
    fun undoLeavesTheOptionsOpen() {
        open(Uri.fromFile(pdf("One")))
        shape(ShapeKind.OVAL, 200f, 200f)
        model.openPanel(Panel.OPTIONS)
        model.change { (it as Shape).copy(line = 4f) }
        model.done()
        model.undo()
        assertEquals(10f, (model.one!!.look as Shape).line, 0f)
        assertEquals(Panel.OPTIONS, model.panel)
        model.redo()
        assertEquals(4f, (model.one!!.look as Shape).line, 0f)
        assertEquals(Panel.OPTIONS, model.panel)
        model.undo()
        model.undo()
        assertTrue(model.marks.isEmpty)
        assertNull("there is nothing left to change", model.panel)
    }

    @Test
    fun aTextIsNoStepBeforeItIsTyped() {
        open(Uri.fromFile(pdf("One")))
        model.choose(MarkTool.TEXT)
        model.put(Offset(200f, 200f))
        model.move(listOf(model.one!!), Offset(50f, 0f))
        model.done()
        model.change { (it as Words).retyped("Robin") }
        model.finish()
        assertEquals("Robin", (model.marks.items.single().look as Words).text)
        model.undo()
        assertTrue("no empty text is left", model.marks.isEmpty)
        assertFalse(model.canUndo)
    }

    /** Opens the only text that the page itself has. */
    private fun editPageText() {
        model.choose(MarkTool.PAGE_TEXT)
        until { model.pieces != null }
        model.piece = model.pieces!!.single { it.text != null }
        model.editPiece()
        until { model.one != null }
    }

    @Test
    fun theTextOfThePageStaysThePagesWhenItIsOnlyEnlarged() {
        open(Uri.fromFile(pdf("Hello there")))
        editPageText()
        // As two fingers do when they enlarge the page.
        model.done()
        model.finish()
        assertTrue(model.marks.isEmpty)
        assertFalse(model.unsaved)
    }

    @Test
    fun aColourThatIsTakenBackStaysTakenBack() {
        open(Uri.fromFile(pdf("Hello there")))
        editPageText()
        val was = (model.one!!.look as Words).color
        for (c in listOf(Color.RED, was)) { model.change { (it as Words).copy(color = c) }; model.done() }
        model.finish()
        assertEquals(was, (model.marks.items.single().look as Words).color)
        model.undo()
        assertEquals(Color.RED, (model.marks.items.single().look as Words).color)
        model.undo()
        assertTrue("the page's own again", model.marks.isEmpty)
    }

    @Test
    fun copiesLandWhereTheySay() {
        open(Uri.fromFile(pdf("One", "Two", "Three")))
        shape(ShapeKind.RECTANGLE, 200f, 200f)
        val one = model.one!!
        assertEquals("98 x 34 dp, 1.3 times, on a page 400 wide", 34f * 1.3f * 400 / 360, one.h, 0.01f)
        model.duplicate()
        assertEquals(one.x + one.h * 0.15f, model.one!!.x, 0.01f)
        assertEquals(one.y + one.h * 0.15f, model.one!!.y, 0.01f)
        assertEquals(model.one, model.marks.items.last())
        model.delete()

        model.choose(MarkTool.FORMS)
        model.place(model.prefs.date)
        model.put(Offset(100f, 500f))
        model.onAllPages()
        assertEquals(listOf(0, 1, 2), model.marks.items.filter { it.look is Words }.map { it.page })
        assertEquals(1, model.marks.items.filter { it.look is Words }.map { it.middle }.distinct().size)
        model.undo()
        assertEquals("all copies are one step", 1, model.marks.items.count { it.look is Words })
        assertEquals(listOf(16f), listOf(MarkKind.DOT).map { model.choose(MarkTool.FORMS); model.place(Mark(it, 1)); model.put(Offset(50f, 50f)); model.marks.items.last().w })
    }

    @Test
    fun toolsRememberTheirLastOptions() {
        assertEquals(Shape(ShapeKind.STAR, 0xFFDFDFE4.toInt(), null, 10f, true), model.prefs.shape(ShapeKind.STAR))
        assertEquals(Shape(ShapeKind.LINE, null, 0xFF000000.toInt(), 10f, true), model.prefs.shape(ShapeKind.LINE))
        assertEquals(Words(size = 16f, color = 0xFF000000.toInt()), model.prefs.text)
        assertEquals(Brush(0xFFDDF145.toInt(), 20f, 0.3f), model.prefs.pen)
        open(Uri.fromFile(pdf("One")))
        shape(ShapeKind.OVAL, 200f, 200f)
        model.openPanel(Panel.OPTIONS)
        model.change { (it as Shape).copy(line = 4f, edge = 7) }
        model.finish()
        val again = MarkupPrefs(app)
        assertEquals(Shape(ShapeKind.HEXAGON, 0xFFDFDFE4.toInt(), 7, 4f, true), again.shape(ShapeKind.HEXAGON))
        assertEquals("lines have their own", 10f, again.shape(ShapeKind.WAVE).line, 0f)

        model.choose(MarkTool.TEXT)
        model.put(Offset(100f, 100f))
        model.change { (it as Words).copy(text = "Hello", size = 30f, font = Font.CAVEAT, back = 7) }
        model.finish()
        assertEquals("all but the background", Words(size = 30f, font = Font.CAVEAT), again.text)
        assertEquals("dates have their own", 16f, again.date.size, 0f)
        model.place(again.date)
        model.put(Offset(100f, 200f))
        model.openPanel(Panel.OPTIONS)
        model.change { (it as Words).copy(size = 12f, back = 7) }
        model.finish()
        assertEquals(12f, again.date.size, 0f)
        assertNull(again.date.back)
        model.choose(MarkTool.HIDE)
        model.color(5)
        model.stop()
        model.choose(MarkTool.HIDE)
        assertTrue("automatic each time", model.autoColor)
    }

    @Test
    fun whatIsRubbedOutCompletelyIsGone() {
        open(Uri.fromFile(pdf("One")))
        model.choose(MarkTool.MARK_UP)
        model.brush { it.copy(size = 10f, opacity = 1f) }
        fun draw(a: Offset, b: Offset) = model.add(model.stroke(a, null)!!.copy(points = listOf(a, b)))
        draw(Offset(50f, 50f), Offset(150f, 50f))
        model.stop()
        model.select(setOf(model.marks.items.single().id))
        model.erase()
        model.brush { it.copy(size = 60f) }
        draw(Offset(45f, 50f), Offset(100f, 50f))
        model.stop()
        assertEquals("half of it is left", 1, model.marks.items.size)
        model.select(setOf(model.marks.items.single().id))
        model.erase()
        assertEquals("as large as it was last", 60f, model.sketch!!.brush.size, 0f)
        draw(Offset(45f, 50f), Offset(155f, 50f))
        model.stop()
        assertEquals(0, model.marks.items.size)
        assertEquals("the rubber has its own size", 10f, model.prefs.pen.size, 0f)
    }

    @Test
    fun objectsOfADocumentCanBeChangedAgainButNothingHiddenIsKept() {
        val library = Library.of(app)
        val doc = run { library.add(pdf("Secret number 4711", "Second page")) }
        open(library.uriOf(doc))
        model.choose(MarkTool.TEXT)
        model.put(Offset(200f, 300f))
        model.change { (it as Words).copy(text = "On the first page") }
        model.finish()
        model.turnTo(1)
        val ink = File(app.filesDir, "ink.png").also { f -> FileOutputStream(f).use { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(Color.BLACK) }.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        model.sign(Signature(ink, 1, 40, 20))
        until { model.placing is Signed }
        model.put(Offset(200f, 300f))
        // The saved signature is deleted: the one on the page stays.
        ink.delete()
        model.turnTo(0)
        model.choose(MarkTool.HIDE)
        model.add(model.stroke(Offset(40f, 97f), null)!!.copy(points = listOf(Offset(40f, 97f), Offset(200f, 97f)), width = 40f))
        val out = run { model.make() }.single()
        assertEquals("Letter (edited).pdf", out.name)
        assertFalse("Secret" in words(out))
        assertTrue("Second page" in words(out))
        val new = run { library.replace(doc.id, out, model.side(), model::marked) }!!
        assertTrue(new.signed)
        val left = library.side(new).walk().filter { it.isFile }.toList()
        assertEquals(setOf("base.pdf", "markup.json", "0.png"), left.map { it.name }.toSet())
        assertFalse("Secret" in words(left.single { it.name == "base.pdf" }))
        model.close()
        until { model.files.value.isEmpty() }

        open(library.uriOf(new))
        // Below the cover is the page's picture now; the text under it went into that, too.
        assertEquals(1, model.marks.items.size)
        assertTrue(model.marks.items.single().look is Signed)
        assertFalse(model.unsaved)
        model.select(setOf(model.marks.items.single().id))
        model.delete()
        assertTrue(model.unsaved)
        val again = run { model.make() }.single()
        assertNull("nothing left to keep", model.side())
        assertTrue("Second page" in words(again))
    }

    @Test
    fun aScanWithAPrintedLineOffersAllItsText() {
        var found = listOf("Dear Ms Carter,", "thank you for the friendly welcome last week.")
        DocText.reader = TextReader { b, _ -> PageText(b.width, b.height, found.mapIndexed { i, l -> TextLine(l, 100f, 200f + 60 * i, 100f + 20 * l.length, 230f + 60 * i) }) }
        fun texts(line: String): List<String?> {
            open(Uri.fromFile(LittleTextTest.scan(File(app.cacheDir, "scan.pdf"), line)))
            model.choose(MarkTool.PAGE_TEXT)
            until { model.pieces != null }
            return model.pieces!!.mapNotNull { it.text }
        }
        assertEquals(listOf(LittleTextTest.LINE) + found, texts(LittleTextTest.LINE))
        found = listOf("EXIT")
        assertEquals("a photo's words aren't the page's", listOf(LittleTextTest.TITLE), texts(LittleTextTest.TITLE))
    }

    @Test
    fun textInAPictureIsReadAndWrittenAgain() {
        DocText.reader = TextReader { b, _ ->
            val k = b.width / 400f
            PageText(b.width, b.height, listOf(TextLine("Old words", 50 * k, 90 * k, 120 * k, 106 * k)))
        }
        open(Uri.fromFile(pdf("")))
        model.choose(MarkTool.PAGE_TEXT)
        until { model.pieces != null }
        val piece = model.pieces!!.single()
        assertEquals("Old words", piece.text)
        model.piece = piece
        model.editPiece()
        until { model.panel == Panel.TYPE }
        assertEquals("as long as it was", 70f, model.one!!.w - 2 * Lettering.PAD, 6f)
        model.finish()
        assertTrue("unchanged, nothing happens", model.marks.isEmpty)

        model.choose(MarkTool.PAGE_TEXT)
        until { model.pieces != null }
        model.piece = model.pieces!!.single()
        model.editPiece()
        until { model.panel == Panel.TYPE }
        model.change { (it as Words).copy(text = "New words") }
        model.finish()
        assertEquals(listOf(Patch(Color.WHITE), "New words"), model.marks.items.map { i -> (i.look as? Words)?.text ?: i.look })
        assertTrue("New words" in words(run { model.make() }.single()))
        model.choose(MarkTool.PAGE_TEXT)
        until { model.pieces != null }
        assertEquals("what is papered over isn't offered again", 0, model.pieces!!.size)
    }

    @Test
    fun picturesKeepTheirPlaceWhenCutOrReplaced() {
        open(Uri.fromFile(pdf("One")))
        fun picture(w: Int, h: Int) = File(app.cacheDir, "in-$w.png").also { f -> FileOutputStream(f).use { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b -> b.eraseColor(Color.GREEN) }.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        model.picture(picture(300, 200), replace = false)
        until { model.placing is Photo }
        model.put(Offset(200f, 200f))
        val was = model.one!!
        assertEquals(1.5f, was.w / was.h, 0.01f)
        model.crop(listOf(Offset(0f, 0f), Offset(0.5f, 0f), Offset(0.5f, 1f), Offset(0f, 1f)))
        model.done()
        assertEquals(was.w / 2, model.one!!.w, 0.1f)
        assertEquals(was.h, model.one!!.h, 0.1f)
        model.change { (it as Photo).copy(opacity = 0.4f) }
        model.done()
        model.picture(picture(100, 100), replace = true)
        until { (model.one!!.look as Photo).width == 100 }
        assertEquals(was.middle, model.one!!.middle)
        assertEquals(1f, model.one!!.w / model.one!!.h, 0.01f)
        assertEquals(0.4f, (model.one!!.look as Photo).opacity, 0f)
        assertNotEquals(was, model.one)
        run { model.make() }
    }

    @Test
    fun aFrameChoosesWhatItTouches() {
        open(Uri.fromFile(pdf("One")))
        shape(ShapeKind.OVAL, 100f, 100f)
        shape(ShapeKind.OVAL, 300f, 500f)
        model.choose(MarkTool.SELECT)
        assertFalse(model.selectIn(Rect(180f, 250f, 220f, 300f)))
        assertTrue(model.selectIn(Rect(0f, 0f, 110f, 110f)))
        assertEquals(model.marks.items[0].id, model.one!!.id)
        model.choose(MarkTool.BLUR)
        model.blur(Rect(-50f, 10f, 100f, 60f))
        assertEquals(Rect(0f, 10f, 100f, 60f), model.one!!.bounds)
    }

    @Test
    fun savedTextsGoInAtTheCursor() {
        assertEquals("by Robin!", TextFieldValue("by !", TextRange(3)).with("Robin").text)
        assertEquals(TextRange(8), TextFieldValue("by !", TextRange(3)).with("Robin").selection)
        assertEquals("by Robin", TextFieldValue("by me", TextRange(5, 3)).with("Robin").text)
        val t = Templates(app)
        assertEquals(listOf("Name", "Address", "Institution", "Position", "Email"), t.all.map { it.name })
        t.save(t.all[0], "Other", "Robin")
        t.save(null, "  Club ", "Chess")
        t.save(null, "   ", "Nothing")
        assertEquals(listOf(Template("Name", "Robin", true), Template("Club", "Chess")), Templates(app).all.filter { it.value.isNotEmpty() })
        t.delete(t.all[0])
        t.delete(t.all.last())
        assertEquals(5, Templates(app).all.size)
    }

    private fun square(color: Int, w: Int = 40, h: Int = 40) = File(app.cacheDir, "square-$color.png").also { f ->
        FileOutputStream(f).use { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun type(text: String, x: Float, y: Float) {
        model.choose(MarkTool.TEXT)
        model.put(Offset(x, y))
        model.change { (it as Words).retyped(text) }
        model.finish()
    }

    @Test
    fun anotherDocumentsPicturesAreNotShown() {
        val look = Photo(square(Color.RED), 40, 40)
        model.art.load(listOf(look))
        assertEquals(Color.RED, model.art.loaded(look)!!.getPixel(5, 5))
        open(Uri.fromFile(pdf("One")))
        model.close()
        until { model.files.value.isEmpty() && model.art.loaded(look) == null }
        assertNull("a file of the next one can have the same name", model.art.loaded(look))
    }

    @Test
    fun manyPicturesStayLoaded() {
        val looks = List(14) { Photo(File(app.cacheDir, "p$it.jpg").also { f -> FileOutputStream(f).use { o -> Bitmap.createBitmap(1600, 1600, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 60, o) } }, 1600, 1600) }
        assertTrue(model.art.load(looks))
        assertTrue(looks.all { model.art.loaded(it) != null })
        assertFalse("nothing is read again", model.art.load(looks))
    }

    @Test
    fun choosingWhatHasGoneChoosesNothing() {
        open(Uri.fromFile(pdf("Hello there")))
        model.choose(MarkTool.PAGE_TEXT)
        until { model.pieces != null }
        model.piece = model.pieces!!.single { it.text != null }
        model.editPiece()
        until { model.one != null }
        val paper = model.marks.items.first()
        // Left as it was, it is the page's again: what was touched isn't there any more.
        model.select(setOf(paper.id))
        assertTrue(model.selected.isEmpty())
        assertTrue(model.marks.isEmpty)
        model.align(Side.LEFT)
        assertFalse(model.unsaved)
    }

    @Test
    fun theRubberIsForItsOwnPage() {
        open(Uri.fromFile(pdf("One", "Two")))
        model.choose(MarkTool.MARK_UP)
        model.add(Stroke(listOf(Offset(50f, 50f), Offset(150f, 50f)), 10f, Color.RED))
        model.stop()
        val drawn = model.marks.items.single()
        model.select(setOf(drawn.id))
        model.erase()
        model.turnTo(1)
        assertNull("the tool ends with the page", model.sketch)
        assertEquals(drawn, model.marks.items.single())
    }

    @Test
    fun severalOfOneKindChangeInOneStep() {
        open(Uri.fromFile(pdf("One")))
        shape(ShapeKind.OVAL, 100f, 200f)
        shape(ShapeKind.STAR, 300f, 200f)
        model.finish()
        val both = model.marks
        model.select(both.items.map { it.id }.toSet())
        assertEquals(2, model.alike.size)
        model.openPanel(Panel.OPTIONS)
        model.change { (it as Shape).copy(fill = Color.GREEN) }
        assertEquals(listOf<Int?>(Color.GREEN, Color.GREEN), model.marks.items.map { (it.look as Shape).fill })
        model.finish()
        model.undo()
        assertEquals(both, model.marks)
        type("Text", 200f, 400f)
        model.select(model.marks.items.map { it.id }.toSet())
        assertTrue("of two kinds", model.alike.isEmpty())
    }

    @Test
    fun aShapeKeepsItsProportionsAtFirst() {
        open(Uri.fromFile(pdf("One")))
        shape(ShapeKind.RECTANGLE, 100f, 200f)
        assertEquals(model.one!!.w, model.one!!.h, 0.01f)
        model.openPanel(Panel.OPTIONS)
        model.change { (it as Shape).copy(ratio = false, line = 4f) }
        model.finish()
        shape(ShapeKind.OVAL, 300f, 200f)
        assertTrue((model.one!!.look as Shape).ratio)
        assertEquals(4f, (model.one!!.look as Shape).line, 0f)
    }

    @Test
    fun allPagesAgainTakesThePlaceOfTheFirstCopies() {
        open(Uri.fromFile(pdf("One", "Two", "Three")))
        shape(ShapeKind.OVAL, 100f, 200f)
        val one = model.one!!
        model.onAllPages()
        assertEquals(3, model.marks.items.size)
        model.select(setOf(one.id))
        model.move(listOf(model.one!!), Offset(50f, 0f))
        model.done()
        model.onAllPages()
        assertEquals(3, model.marks.items.size)
        assertTrue(model.marks.items.all { kotlin.math.abs(it.x - 150f) < 0.01f })
        model.select(setOf(one.id))
        model.duplicate()
        assertNull("a duplicate is one of its own", model.one!!.set)
    }

    @Test
    fun onAnotherSizeOfPageCopiesFit() {
        PdfTools.init(app)
        val file = File(app.filesDir, "Sizes.pdf").also { f ->
            PDDocument().use { d -> for ((w, h) in listOf(600f to 800f, 300f to 300f, 3000f to 4000f)) d.addPage(PDPage(PDRectangle(w, h))); d.save(f) }
        }
        open(Uri.fromFile(file))
        type("A line that takes most of the width of its page, from left to right", 300f, 400f)
        model.select(setOf(model.marks.items.single().id))
        model.onAllPages()
        val (first, small, large) = model.marks.items
        assertTrue("${small.w}", small.w <= 300f && small.bounds.left >= 0f)
        assertEquals("still one line", 1, Lettering.layout(app, small.look as Words, small.w, 300f).lineCount)
        assertEquals("as large for its page", 5f, (large.look as Words).size / (first.look as Words).size, 0.1f)

        val signature = Signature(square(Color.BLACK, 40, 20), Color.BLACK, 40, 20)
        model.sign(signature)
        until { model.placing != null }
        model.put(Offset(300f, 600f))
        model.onAllPages()
        val signed = model.marks.items.filter { it.look is Signed }
        assertEquals("by the side that is shorter for it", signed[0].w * 300 / 800, signed[1].w, 0.01f)
        assertTrue(signed.all { kotlin.math.abs(it.w / it.h - 2f) < 0.01f })
    }

    @Test
    fun aReplacedPictureStaysInItsFrame() {
        open(Uri.fromFile(pdf("One")))
        model.picture(square(Color.RED, 80, 40), replace = false)
        until { model.placing != null }
        model.put(Offset(200f, 200f))
        val was = model.one!!
        model.picture(square(Color.BLUE, 40, 80), replace = true)
        until { (model.one!!.look as Photo).height == 80 }
        val now = model.one!!
        assertEquals(was.middle, now.middle)
        assertEquals(was.h, now.h, 0.01f)
        assertEquals(was.h / 2, now.w, 0.01f)
    }

    @Test
    fun aLongerTextStaysWhereItBegins() {
        open(Uri.fromFile(pdf("One")))
        type("Rob", 200f, 200f)
        val was = model.marks.items.single()
        assertEquals("placed around the finger", 200f, was.x, 0.5f)
        model.select(setOf(was.id))
        model.openPanel(Panel.TYPE)
        model.change { (it as Words).copy(text = "") }
        model.change { (it as Words).copy(text = "Robin Example") }
        assertEquals(was.bounds.left, model.one!!.bounds.left, 0.5f)
        assertEquals(was.bounds.top, model.one!!.bounds.top, 0.5f)
    }

    @Test
    fun aPictureOfThePageThatWasOnlyOpenedStaysThePages() {
        PdfTools.init(app)
        val file = File(app.filesDir, "Picture.pdf").also { f ->
            PDDocument().use { d ->
                val page = PDPage(PDRectangle(400f, 600f)).also(d::addPage)
                val picture = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject.createFromFileByContent(square(Color.RED), d)
                PDPageContentStream(d, page).use { it.drawImage(picture, 100f, 300f, 100f, 100f) }
                d.save(f)
            }
        }
        open(Uri.fromFile(file))
        model.choose(MarkTool.PAGE_TEXT)
        until { model.pieces != null }
        model.piece = model.pieces!!.single()
        model.editPiece()
        until { model.one != null }
        model.openPanel(Panel.OPTIONS)
        model.finish()
        assertTrue(model.marks.isEmpty)
        assertFalse(model.unsaved)
    }

    @Test
    fun aPartOfThePageIsPlacedSavedAndShared() {
        val library = Library.of(app)
        val doc = run { library.add(pdf("One", "Two")) }
        open(library.uriOf(doc))
        val area = Rect(40f, 80f, 140f, 120f)
        model.choose(MarkTool.SELECT)
        model.framing(true)
        assertFalse("only a dot", model.frame(Rect(10f, 10f, 11f, 11f)))
        assertTrue(model.frame(area))

        var shared: File? = null
        model.sharePart { shared = it }
        until { shared != null }
        val b = android.graphics.BitmapFactory.decodeFile(shared!!.path)
        assertEquals(100f / 40, b.width.toFloat() / b.height, 0.05f)
        assertTrue("the letters are in it", (0 until b.width).any { x -> (0 until b.height).any { y -> Color.green(b.getPixel(x, y)) < 80 } })
        assertEquals("known as made from it", listOf(doc.id), library.sourcesOf(listOf(Uri.fromFile(shared!!))).map { it.id })

        until { model.busy.value == null }
        var name = ""
        model.keepPart { name = it }
        until { name.isNotEmpty() }
        val kept = library.docs.value.single { it.name == name }
        PDDocument.load(library.fileOf(kept)).use { assertEquals(100f, it.getPage(0).mediaBox.width, 0.01f) }

        until { model.busy.value == null }
        name = ""
        model.keepPart(Library.SAFE) { name = it }
        until { name.isNotEmpty() }
        assertEquals("the tools were opened there", 1, library.docs.value.count { it.name == name && it.folder == Library.SAFE })

        until { model.busy.value == null }
        model.placePart()
        until { model.one != null }
        assertEquals(100f, model.one!!.w, 0.01f)
        assertTrue(model.one!!.look is Photo)
        model.undo()
        assertTrue(model.marks.isEmpty)
    }

    @Test
    fun whatIsDrawnWhileItIsSavedIsNotSaved() {
        open(Uri.fromFile(pdf("One")))
        shape(ShapeKind.OVAL, 100f, 200f)
        model.finish()
        run { model.make() }
        shape(ShapeKind.STAR, 300f, 200f)
        model.wasSaved()
        assertTrue(model.unsaved)
        model.undo()
        assertFalse(model.unsaved)
    }

    @Test
    fun savedTextsStayOutOfAndroidsBackup() {
        Templates(app).save(null, "Club", "Harbour Chess Club")
        assertTrue(Templates(app).all.any { it.value == "Harbour Chess Club" })
        val told = File(app.dataDir, "shared_prefs").listFiles().orEmpty().filter { "Harbour" in it.readText() }
        assertEquals(emptyList<File>(), told)
        assertTrue(app.noBackupFilesDir.walk().any { it.isFile && "Harbour" in it.readText() })
    }

    @Test
    fun itStartsAtThePageThatWasBeingRead() {
        val from = Uri.fromFile(pdf("One", "Two", "Three"))
        PageInView.leave(from, 2)
        open(from)
        assertEquals(2, model.page)
    }
}
