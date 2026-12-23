package app.printjet.ui

import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import app.printjet.markup.frame
import androidx.compose.ui.test.longClick
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Library
import app.printjet.markup.Drawing
import app.printjet.markup.Mark
import app.printjet.markup.MarkKind
import app.printjet.markup.MarkTool
import app.printjet.markup.MarkupModel
import app.printjet.markup.Panel
import app.printjet.markup.Photo
import app.printjet.markup.Shape
import app.printjet.markup.ShapeKind
import app.printjet.markup.Signed
import app.printjet.markup.Templates
import app.printjet.markup.Words
import app.printjet.pages.signed
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.sign.SignatureModel
import app.printjet.sign.SignatureStore
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The fingers on the page, and every panel of Edit PDF. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class MarkupScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val model by lazy { MarkupModel(app) }
    private var left = 0

    /** Smaller than the screen, for a phone that is folded; null: all of it. */
    private var window by mutableStateOf<DpSize?>(null)
    private var folds by mutableStateOf(emptyList<WindowFold>())
    private val host = ToolHost(back = { left++ }, print = {})

    private fun form(): File {
        PdfTools.init(app)
        return File(app.filesDir, "Club form.pdf").also { f ->
            PDDocument().use { d ->
                repeat(3) { n ->
                    val page = PDPage(PDRectangle.A4).also(d::addPage)
                    PDPageContentStream(d, page).use { c ->
                        fun say(text: String, y: Float, size: Float = 12f) { c.beginText(); c.setFont(PDType1Font.HELVETICA, size); c.newLineAtOffset(60f, y); c.showText(text); c.endText() }
                        say("Membership form, sheet ${n + 1}", 760f, 20f)
                        listOf("Name", "Street", "Town", "Member since", "Signature").forEachIndexed { i, t ->
                            say(t, 700f - i * 50)
                            c.moveTo(180f, 696f - i * 50); c.lineTo(520f, 696f - i * 50); c.stroke()
                        }
                        listOf("Swimming", "Chess", "Hiking").forEachIndexed { i, t -> say(t, 420f - i * 30); c.addRect(180f, 416f - i * 30, 14f, 14f); c.stroke() }
                        say("Account number 1234 5678", 300f)
                    }
                }
                d.save(f)
            }
        }
    }

    private fun show(shortcut: Shortcut? = null, dark: Boolean = false, font: Float = 1f) {
        // Made here: AndroidX's own factory keeps the application of the first test in the process, and its signatures.
        ViewModelProvider(rule.activity, viewModelFactory { initializer { SignatureModel(app) } })[SignatureModel::class.java]
        model.open(listOf(Uri.fromFile(form())), shortcut)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                PrintJetTheme(darkTheme = dark) {
                    CompositionLocalProvider(LocalWindowFolds provides folds) {
                        AdaptiveBox(window?.let { Modifier.requiredSize(it.width, it.height) } ?: Modifier.fillMaxSize()) { layout ->
                            ProvideWindowLayout(layout) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { MarkupScreen(model, host) } }
                        }
                    }
                }
            }
        }
        rule.until { model.files.value.isNotEmpty() && model.busy.value == null }
        rule.until { runCatching { page.fetchSemanticsNode() }.isSuccess }
        rule.waitForIdle()
    }

    private val page get() = rule.onNodeWithContentDescription("Page 1")

    private fun bounds(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot()

    /** A place on the page, as parts of the area it stands in. */
    private fun tap(x: Float, y: Float) { page.performTouchInput { click(Offset(width * x, height * y)) }; rule.waitForIdle() }

    private fun drag(x: Float, y: Float, x2: Float, y2: Float) {
        page.performTouchInput {
            down(Offset(width * x, height * y))
            repeat(10) { n -> moveTo(Offset(width * (x + (x2 - x) * (n + 1) / 10), height * (y + (y2 - y) * (n + 1) / 10))) }
            up()
        }
        rule.waitForIdle()
    }

    private fun press(text: String) { rule.onNodeWithText(text).performClick(); rule.waitForIdle() }

    @Test
    fun textIsPlacedByATapTypedMovedAndDroppedWhenEmpty() {
        show()
        rule.shot("markup-tools")
        press("Text")
        rule.shot("markup-tap")
        tap(0.6f, 0.2f)
        assertEquals(Panel.TYPE, model.panel)
        rule.onNode(hasSetTextAction()).performTextInput("Robin Example")
        rule.waitForIdle()
        rule.shot("markup-typing")
        press("Done")
        val placed = model.marks.items.single()
        assertEquals("Robin Example", (placed.look as Words).text)
        rule.shot("markup-text-chosen")

        press("Properties")
        rule.shot("markup-text-options")
        press("Done")

        page.performTouchInput {
            val z = minOf(width / 595f, height / 842f)
            val at = Offset(width / 2 + (placed.x - 297.5f) * z, height / 2 + (placed.y - 421) * z)
            down(at)
            repeat(10) { moveBy(Offset(-6f, 20f)) }
            up()
        }
        rule.waitForIdle()
        val moved = model.marks.items.single()
        assertTrue("down: ${placed.y} to ${moved.y}", moved.y > placed.y + 80)
        assertTrue(moved.x < placed.x - 10)
        model.undo()
        assertEquals(placed, model.marks.items.single())

        // Nothing typed: nothing stays, and there is nothing to undo for it.
        model.select(emptySet())
        rule.waitForIdle()
        press("Text")
        tap(0.5f, 0.7f)
        assertEquals(2, model.marks.items.size)
        press("Done")
        assertEquals(1, model.marks.items.size)
        model.undo()
        assertTrue(model.marks.isEmpty)
    }

    @Test
    fun strokesAreUndoneOneByOneAndBecomeOneObject() {
        show(Shortcut.MARK_UP)
        assertEquals(MarkTool.MARK_UP, model.tool)
        drag(0.2f, 0.1f, 0.8f, 0.12f)
        drag(0.2f, 0.3f, 0.8f, 0.32f)
        rule.shot("markup-pen")
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(1, model.sketch!!.strokes.size)
        rule.onNodeWithContentDescription("Redo").performClick()
        assertEquals(2, model.sketch!!.strokes.size)

        // Two fingers move the page; the first of them doesn't leave a dot.
        page.performTouchInput {
            down(0, Offset(width * 0.4f, height * 0.5f))
            down(1, Offset(width * 0.6f, height * 0.5f))
            repeat(5) { moveBy(0, Offset(-20f, 0f)); moveBy(1, Offset(20f, 0f)) }
            up(0); up(1)
        }
        rule.waitForIdle()
        assertEquals(2, model.sketch!!.strokes.size)
        press("Done")
        val drawing = model.marks.items.single().look as Drawing
        assertEquals(2, drawing.strokes.size)
        assertFalse(drawing.covers)
        // 30 % of the first colour, and as thick as the slider says.
        assertEquals(0x4CDDF145, drawing.strokes[0].color)
        assertEquals(20f, drawing.strokes[0].width, 0.1f)

        model.select(setOf(model.marks.items.single().id))
        rule.waitForIdle()
        press("Erase")
        rule.shot("markup-erase")
        assertEquals(drawing.strokes, (model.marks.items.single().look as Drawing).strokes)
        press("Done")
    }

    @Test
    fun hideTakesThePagesColourUntilOneIsChosen() {
        show(Shortcut.HIDE)
        assertTrue(model.autoColor)
        model.color(Color.BLACK)
        assertFalse(model.autoColor)
        model.autoColor(true)
        rule.waitForIdle()
        drag(0.2f, 0.64f, 0.6f, 0.64f)
        assertEquals("the paper's white", Color.WHITE, model.sketch!!.strokes.single().second.color)
        model.autoColor(false)
        assertEquals(Color.WHITE, model.sketch!!.brush.color)
        rule.waitForIdle()
        rule.shot("markup-hide")
        press("Done")
        assertEquals(setOf(0), model.marks.covered)
    }

    @Test
    fun aFormIsTickedDatedAndSigned() {
        val ink = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888).also { b -> for (x in 10 until 190) for (t in 0..5) b.setPixel(x, 40 + (30 * kotlin.math.sin(x / 9.0)).toInt() + t, Color.BLACK) }
        SignatureStore(app).save(ink, 0xFF1A46B8.toInt())
        show(Shortcut.FORMS)
        rule.shot("markup-forms")
        press("Cross")
        // It stays in the hand: a form has many boxes.
        tap(0.35f, 0.5f)
        tap(0.35f, 0.6f)
        assertEquals(listOf(MarkKind.CROSS, MarkKind.CROSS), model.marks.items.map { (it.look as Mark).kind })
        assertEquals("4 % of the shorter side", 595 * 0.04f, model.marks.items[0].w, 0.1f)
        press("Done")

        press("Forms")
        press("Today's date")
        tap(0.5f, 0.35f)
        val date = model.one!!.look as Words
        assertEquals(java.time.LocalDate.now().toEpochDay(), date.day)
        press("Properties")
        rule.shot("markup-date-options")
        press("Done")
        model.select(emptySet())
        rule.waitForIdle()

        press("Forms")
        rule.onNodeWithText("Signature").performScrollTo().performClick()
        rule.waitForIdle()
        rule.until { runCatching { rule.onNodeWithText("Choose signature").fetchSemanticsNode() }.isSuccess }
        rule.shot("markup-signatures")
        rule.onNodeWithText("Choose signature").performTouchInput { click(Offset(centerX, height * 2.5f)) }
        // The page takes no taps while the signature is read.
        rule.until { model.placing is Signed && model.busy.value == null }
        rule.waitForIdle()
        tap(0.6f, 0.42f)
        assertEquals(595 * 0.35f, model.one!!.w, 1f)
        rule.until { model.art.loaded(model.one!!.look) != null }
        Thread.sleep(200)
        rule.shot("markup-signed")
        rule.onNodeWithText("All pages").performScrollTo().performClick()
        assertEquals(listOf(0, 1, 2), model.marks.items.filter { it.look is Signed }.map { it.page })
    }

    @Test
    fun shapesArePickedPulledAndTurned() {
        show(Shortcut.SHAPES)
        rule.shot("markup-shapes")
        rule.onNodeWithContentDescription("Star").performClick()
        rule.waitForIdle()
        tap(0.5f, 0.5f)
        val star = model.one!!
        assertEquals(ShapeKind.STAR, (star.look as Shape).kind)
        rule.shot("markup-shape-chosen")
        press("Edit")
        rule.shot("markup-shape-options")
        press("Done")

        // The page is drawn to the width or the height of its place, whichever is less.
        page.performTouchInput {
            val z = minOf(width / 595f, height / 842f)
            val corner = Offset(width / 2 + (star.x + star.w / 2 - 297.5f) * z + 8, height / 2 + (star.y + star.h / 2 - 421) * z + 8)
            down(corner)
            repeat(10) { moveBy(Offset(10f, 10f)) }
            up()
        }
        rule.waitForIdle()
        val large = model.one!!
        assertTrue("${star.w} to ${large.w}", large.w > star.w * 1.3f)
        assertEquals("keeps its proportions", star.w / star.h, large.w / large.h, 0.01f)
        assertEquals("the other corner stays", star.x - star.w / 2, large.x - large.w / 2, 0.5f)
    }

    @Test
    fun aDraggedFrameIsBlurredAndAnotherChoosesSeveral() {
        show(Shortcut.BLUR)
        drag(0.1f, 0.1f, 0.7f, 0.2f)
        assertEquals(setOf(0), model.marks.covered)
        Thread.sleep(200)
        rule.shot("markup-blur")
        model.duplicate()
        model.select(emptySet())
        rule.waitForIdle()
        press("Select")
        drag(0.05f, 0.05f, 0.9f, 0.5f)
        assertEquals(2, model.selected.size)
        rule.shot("markup-select")
        press("Align")
        rule.shot("markup-align")
        press("Align left")
        val (a, b) = model.marks.items.map { it.bounds.left }
        assertEquals(a, b, 0.01f)
    }

    @Test
    fun theOwnTextOfThePageIsChanged() {
        show()
        rule.onNodeWithText("Edit text").performScrollTo().performClick()
        rule.until { model.pieces != null }
        rule.waitForIdle()
        rule.shot("markup-page-text")
        model.piece = model.pieces!!.single { it.text == "Street" }
        rule.waitForIdle()
        press("Edit")
        assertEquals("Street", (model.one!!.look as Words).text)
        // Left as it was, it is the page's own again.
        press("Done")
        assertTrue(model.marks.isEmpty)

        rule.onNodeWithText("Edit text").performScrollTo().performClick()
        rule.until { model.pieces != null }
        model.piece = model.pieces!!.single { it.text == "Street" }
        rule.waitForIdle()
        press("Edit")
        rule.onNode(hasSetTextAction()).performTextInput(" and number")
        Thread.sleep(500)
        rule.waitForIdle()
        rule.shot("markup-page-text-changed")
        press("Done")
        assertEquals("Street and number", (model.marks.items.single().look as Words).text)
        assertEquals(1, model.marks.gone.getValue(0).size)
    }

    private fun back() { rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }

    @Test
    fun leavingAsksWhenSomethingIsNotSaved() {
        show()
        assertFalse("nothing to ask", rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        rule.onNodeWithText("Shapes").performScrollTo()
        press("Shapes")
        rule.onNodeWithContentDescription("Oval").performClick()
        rule.waitForIdle()
        tap(0.5f, 0.5f)
        back()
        assertTrue("first the choice ends", model.selected.isEmpty())
        back()
        rule.shot("markup-leave")
        assertEquals(0, left)
        press("Leave")
        assertEquals(1, left)
        assertNull(model.tool)
    }

    @Test
    fun coloursAreMixed() {
        show(Shortcut.MARK_UP)
        rule.onNodeWithContentDescription("Colour: mix a colour").performClick()
        rule.waitForIdle()
        rule.shot("markup-colour")
        press("Use")
        assertTrue(model.sketch!!.brush.color ushr 24 == 255)
    }

    @Test
    fun savedTextsAreUsedAndChanged() {
        Templates(app).let { t -> t.save(t.all.first(), "", "Robin Example"); t.save(null, "Club", "Harbour Chess Club") }
        show(Shortcut.ADD_TEXT)
        tap(0.5f, 0.3f)
        rule.onNode(hasSetTextAction()).performTextInput("by ")
        rule.onNodeWithContentDescription("Saved texts").performClick()
        rule.waitForIdle()
        rule.shot("markup-templates")
        press("Name")
        assertEquals("by Robin Example", (model.one!!.look as Words).text)
        rule.onNodeWithContentDescription("Saved texts").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Change saved texts").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Delete saved texts").performClick()
        rule.waitForIdle()
        rule.shot("markup-templates-all")
        rule.onNodeWithContentDescription("Delete Club").performClick()
        rule.waitForIdle()
        assertEquals(5, Templates(app).all.size)
    }

    @Test
    fun aPictureIsChangedAndCropped() {
        val photo = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b)
            c.drawColor(Color.rgb(120, 180, 230))
            c.drawCircle(150f, 130f, 70f, android.graphics.Paint().also { it.color = Color.rgb(250, 210, 80) })
            c.drawRect(0f, 280f, 600f, 400f, android.graphics.Paint().also { it.color = Color.rgb(90, 150, 80) })
        }
        val file = File(app.cacheDir, "photo.png").also { f -> f.outputStream().use { photo.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        show(Shortcut.ADD_IMAGE)
        rule.shot("markup-image")
        model.stop()
        model.picture(file, replace = false)
        rule.until { model.placing is Photo && model.busy.value == null }
        rule.waitForIdle()
        tap(0.5f, 0.6f)
        rule.until { model.art.loaded(model.one!!.look) != null }
        press("Edit")
        Thread.sleep(200)
        rule.shot("markup-image-options")
        rule.onNodeWithText("Flip across").performScrollTo().performClick()
        assertTrue((model.one!!.look as Photo).flipX)
        rule.onNodeWithText("Crop").performScrollTo().performClick()
        rule.until { runCatching { rule.onNodeWithText("Whole picture").fetchSemanticsNode() }.isSuccess }
        rule.shot("markup-crop")
        press("Done")
        assertEquals(4, (model.one!!.look as Photo).crop!!.size)
        assertEquals(Panel.OPTIONS, model.panel)
    }

    @Test
    fun aDotShowsThePenWhileItsSizeChanges() {
        show(Shortcut.MARK_UP)
        rule.onNodeWithContentDescription("Size").performTouchInput { down(Offset(width * 0.2f, height / 2f)); moveTo(Offset(width * 0.8f, height / 2f)) }
        rule.waitForIdle()
        rule.shot("markup-dot")
        assertTrue(model.sketch!!.brush.size > 60f)
        rule.onNodeWithContentDescription("Size").performTouchInput { up() }
    }

    @Test
    fun theDocumentIsReplacedAndKeepsItsObjects() {
        val library = Library.of(app)
        val doc = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { library.add(form()) }
        val shown = mutableListOf<String>()
        model.open(listOf(library.uriOf(doc)), null)
        val host = ToolHost(back = {}, print = {}, show = { shown += it })
        rule.setContent { PrintJetTheme { MarkupScreen(model, host) } }
        rule.until { runCatching { page.fetchSemanticsNode() }.isSuccess }
        model.choose(MarkTool.SHAPES)
        model.place(model.prefs.shape(ShapeKind.OVAL))
        rule.waitForIdle()
        tap(0.5f, 0.5f)
        press("Save")
        rule.shot("markup-save")
        press("Replace “Club form”")
        rule.until { shown.isNotEmpty() }
        assertEquals(listOf(doc.id), shown)
        assertTrue(File(library.side(doc), "markup/markup.json").isFile)
    }

    @Test
    fun aSignatureThatIsLostIsAskedAbout() {
        val library = Library.of(app)
        val doc = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) { library.add(signed(form())) }
        val shown = mutableListOf<String>()
        model.open(listOf(library.uriOf(doc)), null)
        rule.setContent { PrintJetTheme { MarkupScreen(model, ToolHost(back = {}, print = {}, show = { shown += it })) } }
        rule.until { runCatching { page.fetchSemanticsNode() }.isSuccess }
        model.choose(MarkTool.SHAPES)
        model.place(model.prefs.shape(ShapeKind.OVAL))
        rule.waitForIdle()
        tap(0.5f, 0.5f)
        press("Save")
        press("Replace “Club form”")
        rule.onNodeWithText("Its digital signature is lost. Save as a new file to keep both.").assertExists()
        assertTrue(shown.isEmpty())
        press("Replace")
        rule.until { shown.isNotEmpty() }
    }

    @Test
    fun anObjectIsSizedAndTurnedWithoutSeeingIt() {
        show(Shortcut.SHAPES)
        rule.onNodeWithContentDescription("Oval").performClick()
        rule.waitForIdle()
        tap(0.5f, 0.5f)
        val was = model.one!!
        fun act(label: String) {
            val node = rule.onNodeWithContentDescription("Oval").fetchSemanticsNode()
            rule.runOnUiThread { node.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].single { it.label == label }.action() }
            rule.waitForIdle()
        }
        act("Make larger")
        assertEquals(was.w * 1.2f, model.one!!.w, 0.5f)
        act("Make smaller")
        assertTrue(model.one!!.w < was.w * 1.2f)
        act("Turn right")
        assertEquals(15f, model.one!!.angle, 0.01f)
        val x = model.one!!.x
        act("Move left")
        assertEquals(x - 10f, model.one!!.x, 0.01f)
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun onAWideWindowTheToolsStandBesideThePage() {
        show()
        rule.shot("markup-932-tools")
        val area = bounds(page)
        val done = bounds(rule.onNodeWithText("Save"))
        assertTrue("$area", area.bottom - area.top > 560.dp && area.right <= done.left)
        assertTrue("all tools can be seen", bounds(rule.onNodeWithText("Edit text")).right <= 932.dp)
        press("Text")
        tap(0.5f, 0.3f)
        rule.onNode(hasSetTextAction()).performTextInput("Robin Example")
        rule.waitForIdle()
        assertEquals("the page is as large as before", area, bounds(page))
        rule.shot("markup-932-typing")
        press("Done")
        rule.shot("markup-932-chosen")
        press("Properties")
        rule.shot("markup-932-options")
        press("Done")
        model.choose(MarkTool.HIDE)
        rule.waitForIdle()
        rule.shot("markup-932-hide")
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun onATallWindowTheyStandBelow() {
        show()
        rule.shot("markup-704-tools")
        assertTrue(bounds(page).right - bounds(page).left > 690.dp)
        press("Text")
        tap(0.5f, 0.3f)
        rule.onNode(hasSetTextAction()).performTextInput("Robin Example")
        press("Done")
        press("Properties")
        rule.shot("markup-704-options")
    }

    @Test
    @Config(qualifiers = "w932dp-h932dp-xhdpi")
    @OptIn(ExperimentalTestApi::class)
    fun foldingKeepsWhatIsOnThePageAndWhatIsTyped() {
        window = DpSize(704.dp, 932.dp)
        show()
        press("Text")
        tap(0.7f, 0.2f)
        val text = rule.onNode(hasSetTextAction())
        text.performTextInput("Robin Example")
        text.performTextInputSelection(TextRange(5))
        rule.waitForIdle()
        page.performTouchInput {
            down(0, Offset(width * 0.65f, height * 0.25f))
            down(1, Offset(width * 0.75f, height * 0.25f))
            repeat(5) { moveBy(0, Offset(-20f, 0f)); moveBy(1, Offset(20f, 0f)) }
            up(0); up(1)
        }
        rule.waitForIdle()
        /** Where the page's text is seen, from the middle of the area, in widths of the text. */
        fun seen(): Pair<Float, Float> {
            val area = bounds(page)
            val item = bounds(rule.onNodeWithContentDescription("Text: Robin Example"))
            val w = item.right - item.left
            return ((item.left + item.right) - (area.left + area.right)) / 2 / w to ((item.top + item.bottom) - (area.top + area.bottom)) / 2 / w
        }
        val before = seen()
        for (size in listOf(DpSize(411.dp, 659.dp), DpSize(932.dp, 704.dp), DpSize(704.dp, 932.dp))) {
            window = size
            rule.waitForIdle()
            assertEquals("$size", before.first, seen().first, 0.35f)
            assertEquals("$size", before.second, seen().second, 0.35f)
            assertEquals("the cursor", TextRange(5), text.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        }
        assertEquals(Panel.TYPE, model.panel)
    }

    @Test
    @Config(qualifiers = "w932dp-h932dp-xhdpi")
    fun halfOpenThePageEndsAtTheFold() {
        val fold = 352 * 2
        window = DpSize(932.dp, 704.dp)
        folds = listOf(WindowFold(0, fold, 932 * 2, fold, vertical = false, separating = true))
        show()
        val line = bounds(rule.onNodeWithContentDescription("Next page")).top
        assertTrue("page ${bounds(page)}, tools from $line", bounds(page).bottom <= line)
        rule.shot("markup-half-open")
        assertTrue(bounds(page).bottom <= 353.dp && line >= 351.dp)
    }

    @Test
    fun backClosesOneThingAfterTheOther() {
        show()
        press("Text")
        tap(0.5f, 0.3f)
        rule.onNode(hasSetTextAction()).performTextInput("Hello")
        back()
        assertEquals(null, model.panel)
        assertEquals(1, model.selected.size)
        back()
        assertEquals(0, model.selected.size)
        back()
        rule.onNodeWithText("Leave without saving?").assertExists()
        assertEquals(0, left)
        press("Leave")
        assertEquals(1, left)
    }

    @Test
    fun dark() {
        show(Shortcut.ADD_TEXT, dark = true)
        tap(0.5f, 0.3f)
        rule.onNode(hasSetTextAction()).performTextInput("Robin Example")
        rule.shot("markup-dark-typing")
        press("Done")
        rule.shot("markup-dark-chosen")
        press("Properties")
        rule.shot("markup-dark-options")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
    fun smallWithLargeText() {
        show(font = 2f)
        rule.shot("markup-small-tools")
        model.choose(MarkTool.HIDE)
        rule.waitForIdle()
        rule.shot("markup-small-hide")
        model.stop()
        model.choose(MarkTool.TEXT)
        rule.waitForIdle()
        tap(0.5f, 0.4f)
        rule.onNode(hasSetTextAction()).performTextInput("Robin Example")
        rule.shot("markup-small-typing")
        press("Done")
        press("Properties")
        rule.shot("markup-small-options")
    }

    @Test
    fun undoWhileTypingTakesBackOneThingAfterTheOther() {
        show(Shortcut.ADD_TEXT)
        tap(0.5f, 0.3f)
        val field = rule.onNode(hasSetTextAction())
        field.performTextInput("Robin")
        rule.onNodeWithContentDescription("Bold").performClick()
        field.performTextInput(" Example")
        rule.waitForIdle()
        fun look() = model.one!!.look as Words
        fun undo() { rule.onNodeWithContentDescription("Undo").performClick(); rule.waitForIdle() }
        assertEquals("Robin Example", look().text)
        undo()
        assertEquals("Robin", look().text)
        assertTrue(look().bold)
        // The field shows it as well: typing goes on from there.
        field.performTextInput("!")
        rule.waitForIdle()
        assertEquals("Robin!", look().text)
        undo()
        undo()
        assertEquals("Robin", look().text)
        assertFalse(look().bold)
        assertEquals(Panel.TYPE, model.panel)
        undo()
        assertTrue(model.marks.isEmpty)
        assertNull(model.panel)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aPartOfATextIsMadeBoldAndALineGetsADot() {
        show()
        press("Text")
        tap(0.5f, 0.3f)
        rule.onNode(hasSetTextAction()).performTextInput("Pay by Friday")
        rule.onNode(hasSetTextAction()).performTextInputSelection(TextRange(7, 13))
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Bold").performClick()
        rule.onNodeWithContentDescription("Colour: Red").performScrollTo().performClick()
        rule.waitForIdle()
        rule.shot("markup-parts")
        val look = model.one!!.look as Words
        assertFalse(look.bold)
        assertTrue(look.spans.single().let { it.from == 7 && it.to == 13 && it.letters.bold })
        rule.onNodeWithContentDescription("List").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInputSelection(TextRange(15))
        rule.onNode(hasSetTextAction()).performTextInput("\n")
        rule.waitForIdle()
        rule.shot("markup-list")
        assertEquals("• Pay by Friday\n• ", (model.one!!.look as Words).text)
    }

    @Test
    fun severalObjectsHaveOneFrameAndCommonOptions() {
        show()
        listOf(ShapeKind.OVAL to 200f, ShapeKind.STAR to 400f).forEach { (k, x) -> model.place(model.prefs.shape(k)); model.put(Offset(x, 300f)) }
        val was = model.marks.items
        model.select(was.map { it.id }.toSet())
        rule.waitForIdle()
        rule.shot("markup-group")
        assertTrue("the options first", bounds(rule.onNodeWithText("Properties")).left < bounds(rule.onNodeWithText("Align")).left)
        press("Properties")
        rule.shot("markup-group-options")
        press("Done")
        page.performTouchInput {
            val z = minOf(width / 595f, height / 842f)
            val f = was.frame()
            val corner = Offset(width / 2 + (f.right - 297.5f) * z, height / 2 + (f.bottom - 421) * z)
            down(corner)
            repeat(10) { moveBy(Offset(10f, 6f)) }
            up()
        }
        rule.waitForIdle()
        val now = model.marks.items
        assertTrue("${was[0].w} to ${now[0].w}", now.zip(was).all { (a, b) -> a.w > b.w * 1.1f })
        assertEquals("the corner across stays", was.frame().left, now.frame().left, 0.5f)
        model.undo()
        assertEquals(was, model.marks.items)
    }

    @Test
    fun aColourIsTakenFromThePage() {
        show()
        model.place(model.prefs.shape(ShapeKind.RECTANGLE).copy(fill = Color.rgb(10, 120, 60)))
        model.put(Offset(300f, 300f))
        model.finish()
        model.select(emptySet())
        model.place(model.prefs.shape(ShapeKind.OVAL))
        model.put(Offset(300f, 600f))
        rule.waitForIdle()
        model.openPanel(Panel.OPTIONS)
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Fill: mix a colour").performScrollTo().performClick()
        rule.waitForIdle()
        rule.shot("markup-colour-page")
        rule.onNodeWithText("Take it from the page").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.shot("markup-pipette")
        val z = page.fetchSemanticsNode().size.let { minOf(it.width / 595f, it.height / 842f) }
        page.performTouchInput { click(Offset(width / 2 + (300 - 297.5f) * z, height / 2 + (300 - 421) * z)) }
        rule.waitForIdle()
        assertNull(model.picking)
        assertEquals("also of what was added", Color.rgb(10, 120, 60), (model.one!!.look as Shape).fill)
        assertEquals("kept in the line", Color.rgb(10, 120, 60), model.prefs.own("fill"))
    }

    @Test
    fun aPartOfThePageIsFramed() {
        show()
        press("Select")
        rule.shot("markup-select")
        press("Area")
        drag(0.2f, 0.2f, 0.7f, 0.4f)
        rule.shot("markup-part")
        fun pull(at: Offset, by: Offset) {
            page.performTouchInput {
                val z = minOf(width / 595f, height / 842f)
                down(Offset(width / 2 + (at.x - 297.5f) * z, height / 2 + (at.y - 421) * z))
                repeat(10) { moveBy(by * (z / 10)) }
                up()
            }
            rule.waitForIdle()
        }
        val first = model.part!!
        pull(first.bottomRight, Offset(50f, 40f))
        val larger = model.part!!
        assertEquals(first.right + 50, larger.right, 1f)
        assertEquals(first.bottom + 40, larger.bottom, 1f)
        assertEquals("the corner across stays", first.left, larger.left, 0.1f)
        pull(larger.center, Offset(-20f, 60f))
        val moved = model.part!!
        assertEquals(larger.left - 20, moved.left, 1f)
        assertEquals(larger.top + 60, moved.top, 1f)
        assertEquals(larger.width, moved.width, 0.1f)
        rule.shot("markup-part-moved")
        press("Put on the page")
        rule.until { model.one != null && model.busy.value == null }
        rule.waitForIdle()
        rule.until { model.art.loaded(model.one!!.look) != null }
        Thread.sleep(200)
        rule.shot("markup-part-placed")
        assertTrue(model.one!!.look is Photo)
    }

    @Test
    fun aFingerThatRestsOnAnObjectOpensIt() {
        show()
        model.place(model.prefs.shape(ShapeKind.OVAL))
        model.put(Offset(297.5f, 421f))
        model.finish()
        model.select(emptySet())
        rule.waitForIdle()
        page.performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertEquals(1, model.selected.size)
        assertEquals(Panel.OPTIONS, model.panel)
    }

    @Test
    fun thePanelsFitWithVeryLargeText() {
        window = DpSize(360.dp, 720.dp)
        show(font = 2f)
        listOf(200f, 400f).forEach { x -> model.place(model.prefs.shape(ShapeKind.STAR)); model.put(Offset(x, 300f)) }
        model.select(model.marks.items.map { it.id }.toSet())
        model.openPanel(Panel.ALIGN)
        rule.waitForIdle()
        rule.shot("markup-align-large")
        val wide = rule.onNodeWithText("Align bottom").performScrollTo().getUnclippedBoundsInRoot()
        assertTrue("$wide", wide.right <= rule.onNodeWithText("Done").getUnclippedBoundsInRoot().right + 60.dp)
        model.select(emptySet())
        model.choose(MarkTool.TEXT)
        model.put(Offset(300f, 500f))
        rule.waitForIdle()
        rule.shot("markup-typing-large")
        model.finish()
        model.choose(MarkTool.SELECT)
        model.framing(true)
        model.frame(androidx.compose.ui.geometry.Rect(100f, 100f, 300f, 200f))
        rule.waitForIdle()
        rule.shot("markup-part-large")
    }
}
