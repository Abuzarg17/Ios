package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import android.net.Uri
import app.printjet.AppModel
import app.printjet.ai.FakeClaude
import app.printjet.files.Library
import app.printjet.pdftools.Face
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.sign.Ink
import app.printjet.sign.Making
import app.printjet.sign.PaperPhoto
import app.printjet.sign.SignatureModel
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

/** The screens of making a signature from a photo, the list in Settings, and signing a document of My files. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class SignMakerTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val models get() = ViewModelProvider(rule.activity)
    private val signatures get() = models[SignatureModel::class.java]

    @Before
    fun listRead() = rule.until { signatures.saved != null }

    /** The row in Settings and what it opens. */
    @Composable
    private fun Settings() {
        var open by remember { mutableStateOf(false) }
        if (open) SignaturesPage { open = false } else SignSettings { open = true }
    }

    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun show(dark: Boolean = false, font: Float = 1f, content: @Composable () -> Unit) = rule.setContent {
        PrintJetTheme(darkTheme = dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    AdaptiveBox(Modifier.fillMaxSize()) { ProvideWindowLayout(it, content) }
                }
            }
        }
    }

    private fun photo(p: PaperPhoto) = File(app.cacheDir, "taken.jpg").also { f -> FileOutputStream(f).use { p.photo(3, 1500, 2000).first.compress(Bitmap.CompressFormat.JPEG, 92, it) } }

    private fun contract() = PaperPhoto(app).print("RENTAL AGREEMENT", 330f, 170f, 58f, "ClassicSans-Bold").body(260f, 1150f)
        .line(120f, 1450f, 520f, 1450f).line(720f, 1450f, 1120f, 1450f).print("Landlord", 120f, 1485f, 24f).print("Tenant", 720f, 1485f, 24f)
        .sign("Marta Kowalska", 130f, 1340f, 330f)
    private val two get() = contract().scrawl(11, 740f, 1340f, 330f)

    private fun ready() = rule.until { signatures.busy == null }
    private fun has(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun icon(what: String) = rule.onNodeWithContentDescription(what).performClick()

    /** From the crop screen over the list to the edited signature. */
    private fun walk(name: String) {
        signatures.picture(photo(two), search = false)
        ready()
        rule.until { has("Find signatures") }
        rule.shot("$name-1-crop")
        tap("Find signatures")
        ready()
        rule.until { has("Signatures found") }
        rule.shot("$name-2-found")
        icon("Signature 1 of 2")
        ready()
        rule.until { has("Edit signature") }
        rule.onNodeWithText("Reset").assertIsNotEnabled()
        rule.onNode(hasContentDescription("Signature. Draw on it", substring = true)).performTouchInput {
            down(Offset(width * 0.1f, height * 0.8f)); repeat(12) { moveBy(Offset(width * 0.06f, -4f)) }; up()
        }
        rule.onNodeWithText("Reset").performScrollTo().assertIsEnabled()
        Thread.sleep(300)
        rule.shot("$name-3-edit")
    }

    @Test
    fun fromAPhotoOverTheListToASavedSignature() {
        show { signatures.making?.let { SignatureMaker(signatures, it) } }
        walk("sign-light")
        // Back asks because of the line drawn, and leads to the list; the list asks too.
        icon("Back")
        rule.until { has("Leave without saving?") }
        rule.shot("sign-light-4-ask")
        tap("Leave")
        rule.until { signatures.making is Making.Found }
        icon("Back")
        rule.until { has("The signatures found here won't be kept.") }
        tap("Stay")
        tap("Crop it by hand")
        rule.until { has("Next") }
        // The found ones are still not saved.
        icon("Back")
        rule.until { has("The signature found here won't be kept.") }
        tap("Stay")
        tap("Next")
        ready()
        rule.until { has("Edit signature") }
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithText("Done").assertIsEnabled() }.isSuccess }
        tap("Done")
        rule.until { signatures.making == null && signatures.busy == null }
        assertEquals(1, signatures.saved!!.size)
    }

    @Test
    fun whatIsDoneToTheFrameCanBeTakenBack() {
        show { signatures.making?.let { SignatureMaker(signatures, it) } }
        signatures.picture(photo(two), search = false)
        ready()
        rule.until { has("Find signatures") }
        fun crop() = signatures.making as Making.Crop
        val (first, high) = crop().corners to crop().photo.height
        rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        // Taken in its middle, all of the frame moves: one step, however long the way.
        rule.onNodeWithContentDescription("Picture with a frame for the signature").performTouchInput { down(center); repeat(8) { moveBy(Offset(4f, 5f)) }; up() }
        val moved = crop().corners
        assertTrue(moved.topLeft.x > first.topLeft.x)
        icon("Frame the whole picture")
        assertEquals(crop().whole, crop().corners)
        rule.onNodeWithContentDescription("Frame the whole picture").assertIsNotEnabled()
        icon("Turn the picture")
        ready()
        assertEquals(high, crop().photo.width)
        rule.shot("sign-turned")
        icon("Undo")
        ready()
        assertEquals(high, crop().photo.height)
        icon("Undo")
        assertEquals(moved, crop().corners)
        icon("Undo")
        assertEquals(first, crop().corners)
        rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
    }

    @Test
    fun aDotShowsHowThickThePenOrTheEraserIsWhileThatIsSet() {
        show { signatures.making?.let { SignatureMaker(signatures, it) } }
        val red = 0xFFC62828.toInt()
        signatures.habits.color = red
        signatures.picture(photo(contract()), search = true)
        ready()
        rule.until { has("Edit signature") }
        val pad = "Signature. Draw on it, or pinch to zoom."
        assertEquals(Color.WHITE, rule.colourOf(pad, 18f))
        rule.held("Thickness") {
            rule.shot("sign-dot")
            assertEquals(red, rule.colourOf(pad, 18f))
        }
        assertEquals(Color.WHITE, rule.colourOf(pad, 18f))
        tap("Eraser")
        rule.held("Thickness") {
            rule.shot("sign-dot-eraser")
            assertEquals("white", Color.WHITE, rule.colourOf(pad, 20f))
            assertNotEquals("with an edge", Color.WHITE, rule.colourOf(pad, 16.5f))
        }
    }

    @Test
    fun twoFingersEnlargeWhatIsEditedAndLeaveNoLine() {
        show { signatures.making?.let { SignatureMaker(signatures, it) } }
        signatures.picture(photo(contract()), search = true)
        ready()
        // Done is offered once the ink is there; it is lifted on another thread, and two fingers enlarge only then.
        rule.until { rule.onAllNodes(hasText("Done") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val touch = signatures.making as Making.Touch
        rule.onNode(hasContentDescription("Signature. Draw on it", substring = true)).performTouchInput {
            down(0, center - Offset(30f, 0f)); moveBy(0, Offset(-3f, 0f)); down(1, center + Offset(30f, 0f))
            repeat(10) { updatePointerBy(0, Offset(-15f, 0f)); updatePointerBy(1, Offset(15f, 0f)); move() }
            up(0); up(1)
        }
        assertTrue(touch.pad.lines.isEmpty())
        // The same stroke on the screen is now a shorter and finer one on the signature.
        rule.onNode(hasContentDescription("Signature. Draw on it", substring = true)).performTouchInput { down(center); repeat(5) { moveBy(Offset(20f, 0f)) }; up() }
        val fine = touch.pad.lines.single().points
        assertTrue("${fine.last().x - fine.first().x}", fine.last().x - fine.first().x < 100f * touch.paper.width / 700 / 2)
        rule.shot("sign-zoomed")
        icon("Undo")
        assertTrue(touch.pad.lines.isEmpty())
        icon("Redo")
        assertEquals(1, touch.pad.lines.size)
        tap("Reset")
        assertFalse(touch.changed)
    }

    @Test
    fun nothingFoundSaysSoAndTheAiCanBeAsked() {
        show { signatures.making?.let { SignatureMaker(signatures, it) } }
        signatures.picture(photo(PaperPhoto(app).body(200f, 1500f)), search = true)
        ready()
        rule.until { has("No signature found. Put the frame around it yourself.") }
        rule.shot("sign-none")
        ai.answers += """{"signatures":[]}"""
        ai.whileAsking = { Thread.sleep(400) }
        tap("Find with AI")
        rule.until { has("Asking the AI…") }
        rule.shot("sign-asking")
        ready()
        rule.until { has("No signature found. Put the frame around it yourself.") }
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-night-xhdpi")
    fun darkAndNarrow() {
        show(dark = true) { signatures.making?.let { SignatureMaker(signatures, it) } }
        walk("sign-dark")
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun textTwiceAsLarge() {
        show(font = 2f) { signatures.making?.let { SignatureMaker(signatures, it) } }
        walk("sign-large")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun unfoldedAndTurned() {
        show { signatures.making?.let { SignatureMaker(signatures, it) } }
        walk("sign-wide")
        signatures.close()
        signatures.draw()
        rule.shot("sign-wide-4-draw")
    }

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun unfolded() {
        show { signatures.making?.let { SignatureMaker(signatures, it) } }
        walk("sign-tall")
    }

    /** Unfolding makes the pad larger; nothing recreates the activity, and what was drawn stays whole. */
    @Test
    fun aDrawingLivesThroughUnfolding() {
        var wide by mutableStateOf(300.dp)
        rule.setContent { PrintJetTheme(darkTheme = false) { Box(Modifier.width(wide)) { signatures.making?.let { SignatureMaker(signatures, it) } } } }
        signatures.draw()
        fun stroke(y: Float) = rule.onNodeWithContentDescription("Drawing area").performTouchInput { down(Offset(width * 0.05f, height * y)); repeat(9) { moveBy(Offset(width * 0.1f, 0f)) }; up() }
        rule.waitForIdle()
        wide = 200.dp
        rule.waitForIdle()
        stroke(0.3f)
        wide = 400.dp
        rule.waitForIdle()
        stroke(0.6f)
        tap("Done")
        rule.until { signatures.making == null }
        // The second line reaches further to both sides than the first pad did.
        val s = signatures.chosen!!
        assertTrue("${s.width}x${s.height}", s.width > 200 * 2 * 1.1f && s.height > 50)
    }

    /** Of Settings only the rows that fit are kept, so nothing that is being made may hang on one of them. */
    @Test
    fun inSettingsADrawingLivesThroughTurningAndBackAsks() {
        var high by mutableStateOf(850.dp)
        val app = models[AppModel::class.java]
        rule.setContent { PrintJetTheme(darkTheme = false) { Box(Modifier.height(high)) { BackLayer(false) { SettingsScreen(app) } } } }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Signatures"))
        tap("Signatures")
        rule.until { has("New signature") }
        tap("Draw")
        rule.until { has("Draw signature") }
        rule.onNodeWithContentDescription("Drawing area").performTouchInput { down(Offset(width * 0.2f, height * 0.4f)); repeat(9) { moveBy(Offset(width * 0.05f, 0f)) } }
        rule.shot("settings-drawing")
        rule.onNodeWithContentDescription("Drawing area").performTouchInput { up() }
        high = 330.dp
        rule.waitForIdle()
        val drawing = signatures.making as Making.Draw
        assertEquals(1, drawing.pad.lines.size)
        back()
        assertTrue(has("Leave without saving?"))
        tap("Stay")
        assertEquals(drawing, signatures.making)
        back()
        tap("Leave")
        rule.until { has("New signature") }
        back()
        rule.until { has("Settings") }
    }

    @Test
    fun undoAndTheRowsForANewOneAreWhereTheyAreNeeded() {
        repeat(7) { save("Name $it", 0xFF111111.toInt()) }
        show { Settings() }
        tap("Signatures")
        rule.until { has("New signature") }
        rule.onNodeWithContentDescription("Delete signature 7").performScrollTo()
        rule.onNodeWithText("From a document").performScrollTo()
        icon("Delete signature 7")
        rule.until { has("Signature deleted") }
        rule.onNodeWithText("Undo").assertIsDisplayed()
        rule.shot("settings-scrolled")
        slowDocument {
            rule.onNodeWithText("Opening the document…").assertIsDisplayed()
            rule.onNodeWithText("From a document", useUnmergedTree = true).assertIsDisplayed()
            rule.shot("settings-opening")
            rule.onNode(hasText("Gallery")).assertIsNotEnabled()
        }
        ready()
        rule.until { has("Crop signature") }
    }

    @Test
    @Config(qualifiers = "w411dp-h659dp-xhdpi")
    fun thePictureStaysLargeEnoughWithLargeText() {
        show(font = 2f) { signatures.making?.let { SignatureMaker(signatures, it) } }
        signatures.picture(photo(PaperPhoto(app).body(200f, 1500f)), search = true)
        ready()
        rule.until { has("No signature found. Put the frame around it yourself.") }
        rule.onNodeWithContentDescription("Picture with a frame for the signature").assertHeightIsAtLeast(300.dp)
        rule.shot("sign-none-large")
        rule.onNodeWithText("Find signatures").performScrollTo().assertIsDisplayed()
        rule.shot("sign-none-large-2")
    }

    private fun save(name: String, color: Int) {
        signatures.save(color) { Ink.typed(app, name, Face.GREAT_VIBES, 0f) }
        ready()
        Thread.sleep(3)
    }

    @Test
    fun settingsListTheSignaturesAndDeleteThemWithUndo() {
        show { Settings() }
        rule.until { has("None saved yet") }
        save("Marta Kowalska", 0xFF1A46B8.toInt())
        save("Jan Nowak", 0xFF111111.toInt())
        rule.until { has("2 saved on this phone") }
        tap("Signatures")
        rule.until { has("New signature") }
        rule.shot("settings-list")
        icon("Delete signature 1")
        rule.until { has("Signature deleted") }
        assertEquals(1, signatures.saved!!.size)
        rule.shot("settings-deleted")
        tap("Undo")
        rule.until { signatures.saved!!.size == 2 }
        tap("Draw")
        rule.until { has("Draw signature") }
        rule.shot("settings-draw")
        icon("Back")
        rule.until { has("New signature") }
        tap("Type")
        rule.until { has("Type signature") }
        rule.shot("settings-type")
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-night-xhdpi")
    fun settingsInTheDark() {
        save("Marta Kowalska", 0xFF1A46B8.toInt())
        show(dark = true) { Settings() }
        tap("Signatures")
        rule.until { has("New signature") }
        rule.shot("settings-dark")
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun signingUnfoldedAndTurned() = signs("wide")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun signingUnfolded() = signs("tall")

    @Test
    fun aDocumentOfMyFilesIsSignedAndMarked() = signs("page")

    /** Opens a document that takes long to arrive, does [meanwhile] and lets it arrive. */
    private fun slowDocument(meanwhile: () -> Unit) {
        val arrives = CountDownLatch(1)
        val picture = photo(two).readBytes()
        val uri = Uri.parse("content://cloud/slow")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { arrives.await(20, TimeUnit.SECONDS); picture.inputStream() }
        signatures.document(uri)
        rule.until { has("Opening the document…") }
        meanwhile()
        arrives.countDown()
        repeat(20) { Thread.sleep(50); rule.waitForIdle() }
    }

    private fun signs(name: String) {
        PdfTools.init(app)
        val f = File(app.filesDir, "Contract.pdf")
        PDDocument().use { d ->
            repeat(2) {
                val p = PDPage(PDRectangle.A4).also(d::addPage)
                PDPageContentStream(d, p).use { c -> c.drawImage(LosslessFactory.createFromImage(d, PaperPhoto(app).body(200f, 1100f).page), 0f, 0f, p.mediaBox.width, p.mediaBox.height) }
            }
            d.save(f)
        }
        val library = Library.of(app)
        val doc = runBlocking { library.add(f) }
        save("Marta Kowalska", 0xFF1A46B8.toInt())
        val model = models[PdfToolsModel::class.java]
        PageInView.leave(library.uriOf(doc), 1)
        model.open(listOf(library.uriOf(doc)))
        rule.until { model.files.value.isNotEmpty() && model.busy.value == null }
        var left = 0
        var shown: String? = null
        show { PdfToolScreen(PdfTask.SIGN, model, ToolHost(back = { left++ }, print = {}, show = { shown = it })) }
        assertTrue("it starts at the page that was read", has("Page 2 of 2"))
        rule.until { rule.onAllNodes(hasContentDescription("Page 2, 0 signatures")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Page 2, 0 signatures").performTouchInput { click(Offset(width * 0.5f, height * 0.8f)) }
        icon("More for this signature")
        rule.shot("$name-page-menu")
        assertFalse("nothing to change places with", has("Move forward") || has("Send back"))
        tap("Duplicate")
        rule.until { model.stamps.value.size == 2 }
        val copy = model.stamps.value.last()
        icon("More for this signature")
        assertFalse(has("Move forward"))
        rule.shot("$name-page-menu-2")
        tap("Send back")
        assertEquals(copy.id, model.stamps.value.first().id)
        icon("Remove signature")
        assertEquals(1, model.stamps.value.size)
        icon("Undo")
        assertEquals(2, model.stamps.value.size)
        rule.shot("$name-page")

        // Making another signature comes back to the same page.
        rule.onNodeWithContentDescription("Page 2, 2 signatures").performTouchInput { click(Offset(width * 0.5f, height * 0.3f)) }
        rule.until { has("Change") || model.stamps.value.size == 3 }
        if (has("Change")) tap("Change")
        rule.until { has("New signature") }
        rule.shot("$name-sheet")
        rule.onNodeWithText("Draw").performScrollTo().performClick()
        rule.until { has("Draw signature") }
        icon("Back")
        rule.until { has("Choose signature") }
        slowDocument { rule.onNodeWithContentDescription("Signature 1").performClick() }
        rule.until { has("Page 2 of 2") }
        assertNull("closing the list ends the opening", signatures.making)

        icon("Back")
        rule.until { has("Leave without saving?") }
        assertEquals(0, left)
        tap("Stay")
        tap("Save")
        tap("Replace “Contract”")
        rule.until { shown != null }
        assertEquals(doc.id, shown)
        assertTrue(library.docs.value.single { it.id == doc.id }.signed)
        // Now it is saved: Back doesn't ask.
        icon("Back")
        assertEquals(1, left)
        assertNull(model.message.value)
    }
}
