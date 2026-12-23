package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Print
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Library
import app.printjet.pages.keepObjects
import app.printjet.pages.signed
import app.printjet.pages.wordPdf
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.Signature
import app.printjet.pdftools.Stamp
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.sign.Making
import app.printjet.sign.SignatureModel
import app.printjet.sign.SignatureStore
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The colour on the paper called [pad], in the middle and [up] dp over its lower edge. */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.colourOf(pad: String, up: Float): Int {
    waitForIdle()
    val view = activity.window.decorView
    val screen = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    val at = onNodeWithContentDescription(pad).fetchSemanticsNode().boundsInWindow
    return screen.getPixel(at.center.x.toInt(), (at.bottom - up * density.density).toInt())
}

/** Takes the slider [name] a third of its way to the right and does [look] before the finger is lifted. */
internal fun AndroidComposeTestRule<*, out ComponentActivity>.held(name: String, look: () -> Unit) {
    val slider = onNodeWithContentDescription(name)
    slider.performTouchInput { down(center); repeat(6) { moveBy(Offset(width * 0.05f, 0f)) } }
    look()
    slider.performTouchInput { up() }
}

/** Placing and moving a signature with the finger, and drawing one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class SignScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun until(done: () -> Boolean) = rule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); done() }

    @Test
    fun tapPlacesDragMovesAndTheCornerResizes() {
        PdfTools.init(app)
        val f = File(app.filesDir, "Contract.pdf")
        PDDocument().use { d -> repeat(2) { d.addPage(PDPage()) }; d.save(f) }
        val ink = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLACK) }
        val signature = SignatureStore(app).save(ink, 0xFF1A46B8.toInt())
        val model = PdfToolsModel(app)
        model.add(listOf(Uri.fromFile(f)), single = true)
        until { model.busy.value == null }
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                val stamps by model.stamps.collectAsState()
                SignBody(model, model.files.value.single(), stamps, signature, null, true, {}, Modifier)
            }
        }
        until { runCatching { rule.onNodeWithContentDescription("Page 1, 0 signatures").fetchSemanticsNode() }.isSuccess }
        rule.onNodeWithContentDescription("Page 1, 0 signatures").performTouchInput { click(Offset(width * 0.4f, height * 0.6f)) }
        rule.waitForIdle()
        val placed = model.stamps.value.single()
        assertEquals(0.4f, placed.x, 0.01f)
        assertEquals(0.6f, placed.y, 0.01f)

        val page = rule.onNodeWithContentDescription("Page 1, 1 signature")
        page.performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(10) { moveBy(Offset(width * 0.02f, -height * 0.03f)) }
            up()
        }
        rule.waitForIdle()
        val moved = model.stamps.value.single()
        assertEquals(0.6f, moved.x, 0.03f)
        assertEquals(0.3f, moved.y, 0.04f)
        assertEquals(placed.width, moved.width, 0.0001f)

        // The corner, dragged straight away from the middle to twice the distance.
        page.performTouchInput {
            val half = Offset(moved.width * width / 2, moved.width * width * 0.4f / 2)
            down(Offset(moved.x * width, moved.y * height) + half)
            repeat(10) { moveBy(half / 10f) }
            up()
        }
        rule.waitForIdle()
        val large = model.stamps.value.single()
        assertEquals(moved.width * 2, large.width, moved.width * 0.2f)
        assertEquals(0f, large.angle, 0.5f)
        assertEquals(moved.x, large.x, 0.0001f)

        rule.onNodeWithContentDescription("More for this signature").performClick()
        rule.onNodeWithText("All pages").performClick()
        // The pages' sizes are read first.
        until { model.stamps.value.size == 2 && model.busy.value == null }
        assertEquals(listOf(0, 1), model.stamps.value.map { it.page }.sorted())
        rule.onNodeWithContentDescription("Remove signature").performClick()
        rule.onNodeWithText("Remove from all pages").performClick()
        rule.waitForIdle()
        assertTrue(model.stamps.value.isEmpty())
    }

    /** The frame of Sign, Watermark and other tools. */
    @Test
    fun replacingADocumentSaysWhatItLoses() {
        PdfTools.init(app)
        val library = Library.of(app)
        val doc = runBlocking(Dispatchers.IO) { library.add(signed(wordPdf(app, "Contract", listOf("one", "two")))) }
        keepObjects(library, doc)
        val shown = mutableListOf<String>()
        val model = PdfToolsModel(app)
        model.add(listOf(library.uriOf(doc)), single = true)
        until { model.busy.value == null }
        rule.setContent {
            PrintJetTheme {
                PdfFrame(
                    model, ToolHost(back = {}, print = {}, show = { shown += it }), "Watermark", Icons.Outlined.Print, "", { listOf("Contract.pdf") }, { listOf(wordPdf(app, "new", listOf("one"))) },
                    ready = true, summary = { "" }, detail = { null }
                ) { _, _, _ -> }
            }
        }
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Replace “Contract”").performClick()
        rule.onNodeWithText("Its digital signature is lost. What was added with Edit PDF can't be changed any more. Save as a new file to keep both.").assertExists()
        assertTrue(shown.isEmpty())
        rule.onNodeWithText("Replace").performClick()
        until { shown == listOf(doc.id) }
    }

    @Test
    fun drawnLinesBecomeASignature() {
        val signatures = SignatureModel(app)
        rule.setContent { PrintJetTheme(darkTheme = false) { signatures.making?.let { SignatureMaker(signatures, it) } } }
        fun stroke(y: Float) = rule.onNodeWithContentDescription("Drawing area").performTouchInput {
            down(Offset(width * 0.2f, height * y)); repeat(12) { moveBy(Offset(width * 0.05f, 0f)) }; up()
        }
        /** The height of the signature that comes of two strokes and [then]. */
        fun height(then: () -> Unit): Int {
            signatures.draw()
            rule.onNodeWithText("Done").assertIsNotEnabled()
            stroke(0.3f); stroke(0.7f)
            then()
            rule.onNodeWithText("Done").assertIsEnabled().performClick()
            until { signatures.making == null }
            return signatures.chosen!!.height
        }
        val two = height {}
        assertTrue(height { rule.onNodeWithContentDescription("Undo").performClick() } < two / 3)
        assertEquals(two, height { rule.onNodeWithContentDescription("Undo").performClick(); rule.onNodeWithContentDescription("Redo").performClick() })
        assertEquals(3, signatures.saved!!.size)

        signatures.draw()
        stroke(0.5f)
        rule.onNodeWithText("Clear").performClick()
        rule.onNodeWithText("Done").assertIsNotEnabled()
        stroke(0.5f)
        // Back asks first.
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Stay").performClick()
        assertTrue(signatures.making is Making.Draw)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Leave").performClick()
        rule.waitForIdle()
        assertNull(signatures.making)
        assertEquals(3, signatures.saved!!.size)
    }

    private fun SemanticsNodeInteraction.stroke(y: Float) = performTouchInput { down(Offset(width * 0.2f, height * y)); repeat(12) { moveBy(Offset(width * 0.05f, 0f)) }; up() }

    @Test
    fun thinToBoldIsForWhatIsDrawnAlready() {
        val signatures = SignatureModel(app)
        rule.setContent { PrintJetTheme(darkTheme = false) { signatures.making?.let { SignatureMaker(signatures, it) } } }
        fun height(weight: Float): Int {
            signatures.draw()
            rule.onNodeWithContentDescription("Drawing area").stroke(0.5f)
            rule.onNodeWithContentDescription("Thin to bold").performSemanticsAction(SemanticsActions.SetProgress) { it(weight) }
            rule.onNodeWithText("Done").performClick()
            until { signatures.making == null }
            return signatures.chosen!!.height
        }
        val (thin, bold) = listOf(0.5f, 2.5f).map(::height)
        assertTrue("$thin $bold", bold > thin + 6)
    }

    @Test
    fun theEraserIsOnlyThereWhileSomethingIsDrawn() {
        val signatures = SignatureModel(app)
        rule.setContent { PrintJetTheme(darkTheme = false) { signatures.making?.let { SignatureMaker(signatures, it) } } }
        signatures.draw()
        val pad = rule.onNodeWithContentDescription("Drawing area")
        val eraser = rule.onNodeWithText("Eraser")
        eraser.assertIsNotEnabled()
        rule.shot("sign-empty")
        for (emptied in listOf({ rule.onNodeWithText("Clear").performClick() }, { rule.onNodeWithContentDescription("Undo").performClick() })) {
            pad.stroke(0.5f)
            eraser.assertIsEnabled().performClick().assertIsSelected()
            emptied()
            eraser.assertIsNotEnabled().assertIsNotSelected()
            // What comes now is ink again.
            pad.stroke(0.5f)
            rule.onNodeWithText("Done").assertIsEnabled()
            rule.onNodeWithText("Clear").performClick()
        }
    }

    @Test
    fun aDotShowsHowThickThePenIsWhileThatIsSet() {
        val signatures = SignatureModel(app)
        val blue = 0xFF1A46B8.toInt()
        signatures.habits.color = blue
        rule.setContent { PrintJetTheme(darkTheme = false) { signatures.making?.let { SignatureMaker(signatures, it) } } }
        signatures.draw()
        rule.onNodeWithContentDescription("Drawing area").stroke(0.3f)
        assertEquals(Color.WHITE, rule.colourOf("Drawing area", 18f))
        rule.held("Thin to bold") {
            rule.shot("sign-dot-draw")
            assertEquals(blue, rule.colourOf("Drawing area", 18f))
            assertEquals("not larger than the pen", Color.WHITE, rule.colourOf("Drawing area", 16f + 5f * signatures.habits.pen + 2f))
        }
        assertEquals(Color.WHITE, rule.colourOf("Drawing area", 18f))
    }

    @Test
    fun nearlyStraightBecomesStraight() {
        val s = Stamp(1, Signature(File("x"), 0, 2, 1), 0, 0f, 0f)
        assertEquals(listOf(0f, 90f, -20f), listOf(2f, 91.5f, -20f).map { s.copy(angle = it).straightened().angle })
    }
}
