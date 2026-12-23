package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.files.AutoFolder
import app.printjet.files.Library
import app.printjet.math.Exercises
import app.printjet.math.MathModel
import app.printjet.pdftools.PdfTools
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** From the photo of an exercise to its solution. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class MathScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val printed = mutableListOf<File>()
    private val shown = mutableListOf<String>()
    private var left = 0

    /** A sheet with an exercise in its middle: white there, red around it. */
    private fun photo(w: Int = 1200, h: Int = 1600): File {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(b).apply {
            drawColor(Color.rgb(200, 60, 60))
            drawRect(w * 0.09f, h * 0.34f, w * 0.91f, h * 0.66f, Paint().apply { color = Color.WHITE })
            drawText("2x² − 8x + 6 = 0", w * 0.15f, h * 0.52f, Paint().apply { color = Color.BLACK; textSize = w * 0.09f })
        }
        return File.createTempFile("photo", ".jpg", app.cacheDir).also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
    }

    private fun show(model: MathModel, dark: Boolean = false, text: Float = 1f) = rule.setContent {
        PrintJetTheme(darkTheme = dark) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, text)) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AdaptiveBox { layout ->
                        ProvideWindowLayout(layout) { MathScreen(model, ToolHost({ left++ }, { printed += it }, show = { shown += it })) }
                    }
                }
            }
        }
    }

    private fun started(file: File = photo()): MathModel = MathModel(app).also { m ->
        m.open(listOf(Uri.fromFile(file)))
        rule.until { m.busy.value == null }
        assertNotNull(m.message.value, m.photo.value)
    }

    private fun solved(answer: String = Exercises.equation): MathModel {
        ai.answers.clear()
        ai.answers += answer
        return started().also { m -> m.solve(); rule.until { m.busy.value == null }; assertNotNull(m.message.value, m.solution.value) }
    }

    private fun back() = rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }

    @Test
    fun anExerciseIsFramedAndSolved() {
        ai.answers += Exercises.equation
        val model = MathModel(app)
        show(model)
        rule.shot("math-start")
        val file = photo()
        var sent: Bitmap? = null
        ai.whileAsking = { sent = BitmapFactory.decodeFile(ai.asked.last().files.single().file.path) }
        rule.runOnIdle { model.open(listOf(Uri.fromFile(file))) }
        rule.until { model.photo.value != null }
        rule.shot("math-frame")
        rule.onNodeWithText("Solve").performClick()
        rule.until { model.solution.value != null }
        // Only the white part was in the frame, twice as wide as high.
        val b = sent!!
        assertEquals(listOf(960, 480), listOf(b.width, b.height))
        for ((x, y) in listOf(3 to 3, 956 to 3, 3 to 476, 956 to 476)) assertTrue("$x $y", Color.green(b.getPixel(x, y)) > 200)
        rule.shot("math-solution")
        val exercise = rule.onNodeWithText("Solve \u20662x² − 8x + 6 = 0\u2069.").fetchSemanticsNode().boundsInRoot.top
        assertTrue("the exercise comes first", exercise < rule.onNodeWithText("1. Write down the formula").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    fun theFrameFollowsTheFinger() {
        val model = started()
        show(model)
        val before = model.photo.value!!.frame
        rule.onNodeWithContentDescription("Photo with a frame around the exercise").performTouchInput {
            // The photo is fitted to the width, less 16 dp at each side.
            val margin = 16 * density
            val k = (width - 2 * margin) / 1200
            val at = Offset(margin, (height - 1600 * k) / 2) + before.bottomRight * k
            down(at); moveTo(at + Offset(10f, 60f)); moveTo(at + Offset(20f, 120f)); up()
        }
        rule.waitForIdle()
        val now = model.photo.value!!.frame
        assertTrue("$now", now.bottomRight.y > before.bottomRight.y + 50)
        assertEquals(before.topLeft, now.topLeft)
    }

    @Test
    fun solvingCanBeCancelled() {
        ai.answers += Exercises.equation
        val go = CountDownLatch(1)
        ai.whileAsking = { go.await(10, TimeUnit.SECONDS) }
        val model = started()
        show(model)
        rule.onNodeWithText("Solve").performClick()
        rule.until { ai.asked.isNotEmpty() }
        rule.onNodeWithText("Solving…").assertExists()
        rule.shot("math-solving")
        rule.onNodeWithText("Cancel").performClick()
        assertNull(model.busy.value)
        go.countDown()
        rule.waitForIdle()
        Thread.sleep(200)
        rule.waitForIdle()
        assertNull("the late answer is not shown", model.solution.value)
        assertNull(model.message.value)
        rule.onNodeWithText("Solve").assertExists()
    }

    @Test
    fun whatIsNotRecognisedCanBeTriedAgainAtOnce() {
        ai.answers += listOf(Exercises.nothing, Exercises.equation)
        val model = started()
        show(model, dark = true)
        rule.onNodeWithText("Solve").performClick()
        rule.until { model.message.value != null && model.busy.value == null }
        rule.onNodeWithText("No exercise could be read there", substring = true).assertExists()
        rule.shot("math-not-recognised")
        ai.problem = AiException("The AI is busy. Try again in a minute.")
        rule.onNodeWithText("Solve").performClick()
        rule.until { model.message.value == "The AI is busy. Try again in a minute." && model.busy.value == null }
        rule.onNodeWithText("Solve").performClick()
        rule.until { model.solution.value != null }
        rule.shot("math-solution-dark")
    }

    @Test
    fun tooMuchAtOnceAsksForASmallerFrame() {
        ai.problem = AiException("This is too much for the AI at once. Choose fewer pages.", tooLong = true)
        val model = started()
        model.solve()
        rule.until { model.busy.value == null }
        assertEquals("This is too much for the AI at once. Fit the frame around fewer exercises.", model.message.value)
        assertNotNull("the photo stays", model.photo.value)
    }

    @Test
    fun withoutInternetNothingIsSent() {
        val model = started()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        rule.runOnIdle { model.solve() }
        assertTrue(model.message.value!!.startsWith("There is no internet"))
        assertTrue(ai.asked.isEmpty())
        assertNotNull("the photo stays", model.photo.value)
    }

    @Test
    fun theAnswerIsInThePhonesLanguage() {
        RuntimeEnvironment.setQualifiers("+de-rDE")
        solved(Exercises.german)
        assertTrue(ai.asked.single().prompt.take(2000), ai.asked.single().prompt.contains("German (Germany) (de-DE)"))
    }

    @Test
    fun leavingAsksFirst() {
        val model = solved()
        show(model)
        back()
        rule.onNodeWithText("Delete this solution?").assertExists()
        rule.shot("math-leave")
        rule.onNodeWithText("Cancel").performClick()
        assertNotNull(model.solution.value)
        back()
        rule.onNodeWithText("Delete").performClick()
        rule.waitForIdle()
        assertNull(model.solution.value)
        assertNotNull("back at the photo", model.photo.value)
        rule.runOnIdle { model.solve() }
        rule.until { model.solution.value != null }
        rule.onNodeWithContentDescription("Delete").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.until { rule.onAllNodesWithText("Take a photo").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("still in the tool", 0, left)
        rule.until { File(app.noBackupFilesDir, "math").listFiles().orEmpty().none { it.extension == "jpg" } }
    }

    @Test
    fun theSolutionIsKeptAndPrintedAsAnA4Pdf() {
        RuntimeEnvironment.setQualifiers("+en-rUS")
        val model = solved()
        show(model)
        rule.onNodeWithContentDescription("Print").performClick()
        rule.until { printed.isNotEmpty() && model.busy.value == null }
        PdfTools.init(app)
        PDDocument.load(printed.single()).use {
            assertEquals("A4 in America too", 595f, it.getPage(0).mediaBox.width, 1f)
            val text = PDFTextStripper().getText(it)
            assertTrue(text, text.indexOf("Exercise") in 0 until text.indexOf("Write down the formula"))
        }
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("In My files").performClick()
        rule.until { shown.isNotEmpty() }
        val library = Library.of(app)
        val doc = library.docs.value.single { it.id == shown.single() }
        assertEquals("pdf", doc.extension)
        assertEquals(model.name, doc.name)
        assertEquals(AutoFolder.MATH, library.autoOf(library.docs.value.single { it.id == doc.folder }))
    }

    @Test
    fun aFigureStandsWithItsExercise() {
        val model = solved(Exercises.geometry)
        assertNotNull(model.figure(model.solution.value!!))
        show(model)
        rule.until { runCatching { rule.onNodeWithContentDescription("The exercise").fetchSemanticsNode() }.isSuccess }
        rule.shot("math-figure")
        assertNull("others have none", solved().let { it.figure(it.solution.value!!) })
    }

    private val notes get() = File(app.noBackupFilesDir, "math/math.json")

    @Test
    fun itIsStillThereAfterAndroidClosedTheApp() {
        val first = solved()
        val frame = first.photo.value!!.frame
        rule.until { notes.readText().contains("recognised") }
        // Twice: the first one writes everything down again.
        MathModel(app).let { m -> rule.until { m.busy.value == null && m.photo.value != null } }
        val again = MathModel(app)
        rule.until { again.busy.value == null }
        assertEquals(first.from, again.from)
        assertEquals("Write down the formula", again.solution.value!!.steps.first().title)
        assertEquals(frame, again.photo.value!!.frame)
        assertEquals(first.name, again.name)
        rule.runOnIdle { again.close() }
        rule.until { !notes.exists() }
        assertNull(MathModel(app).busy.value)
    }

    @Test
    fun aNewPhotoComesWithoutTheOldSolution() {
        val first = solved()
        rule.runOnIdle { first.open(listOf(Uri.fromFile(photo()))) }
        // The notes come last; without them the next one starts empty.
        rule.until { first.busy.value == null && notes.exists() }
        val again = MathModel(app)
        rule.until { again.busy.value == null }
        assertNotNull(again.photo.value)
        assertNull(again.solution.value)
    }

    @Test
    fun nothingOfAPrivateDocumentStays() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(photo()) }
        val uri = library.uriOf(doc)
        ai.answers += Exercises.equation
        val model = MathModel(app)
        model.open(listOf(uri))
        rule.until { model.busy.value == null }
        val folder = File(app.noBackupFilesDir, "math")
        rule.until { File(folder, "math.json").exists() }
        // Into the Safe while it is open here.
        runBlocking { library.move(listOf(doc.id), Library.SAFE) }
        rule.runOnIdle { model.solve() }
        rule.until { model.busy.value == null && !File(folder, "math.json").exists() }
        assertNotNull(model.solution.value)
        val next = MathModel(app)
        rule.until { next.busy.value == null }
        assertNull(next.photo.value)
        assertNull(next.solution.value)
        assertTrue(folder.walk().none { it.extension == "jpg" })
    }

    @Test
    fun cancelledBeforeItIsSentNothingIsSent() {
        ai.answers += Exercises.equation
        val model = started()
        rule.runOnUiThread { model.solve(); model.cancel() }
        rule.waitForIdle()
        Thread.sleep(500)
        rule.waitForIdle()
        assertTrue(ai.asked.isEmpty())
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun unfoldedOnItsSide() {
        val model = started()
        show(model)
        rule.shot("math-frame-wide")
        val picture = rule.onNodeWithContentDescription("Photo with a frame around the exercise").fetchSemanticsNode().boundsInRoot
        val button = rule.onNodeWithText("Solve").fetchSemanticsNode().boundsInRoot
        assertTrue("beside the photo", button.left >= picture.right)
        ai.answers += Exercises.equation
        rule.runOnIdle { model.solve() }
        rule.until { model.solution.value != null }
        rule.shot("math-solution-wide")
    }

    /** As with Android's three buttons: [bottom] and [right] in dp. */
    private fun bar(bottom: Int, right: Int) = rule.runOnUiThread {
        val d = rule.activity.resources.displayMetrics.density
        val bars = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, (right * d).toInt(), (bottom * d).toInt())).build()
        fun tell(v: View) {
            ViewCompat.dispatchApplyWindowInsets(v, bars)
            if (v is ViewGroup) for (n in 0 until v.childCount) tell(v.getChildAt(n))
        }
        tell(rule.activity.findViewById(android.R.id.content))
    }

    private val photoBounds get() = rule.onNodeWithContentDescription("Photo with a frame around the exercise").fetchSemanticsNode().boundsInRoot

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun thePhotoKeepsClearOfTheNavigationBar() {
        val model = started()
        rule.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
        show(model)
        val before = photoBounds
        bar(bottom = 48, right = 0)
        rule.waitForIdle()
        rule.shot("math-frame-bar")
        assertEquals(before.bottom - 96, photoBounds.bottom, 1f)
        bar(bottom = 0, right = 48)
        rule.waitForIdle()
        assertTrue(rule.onNodeWithText("Fit the frame", substring = true).fetchSemanticsNode().boundsInRoot.right <= (932 - 48) * 2)
    }

    private fun solveIsInSight(name: String, text: Float) {
        ai.answers += Exercises.nothing
        val model = started()
        show(model, text = text)
        rule.runOnIdle { model.solve() }
        rule.until { model.message.value != null && model.busy.value == null }
        rule.waitForIdle()
        rule.shot(name)
        val button = rule.onNodeWithText("Solve")
        button.assertIsDisplayed()
        assertTrue(button.fetchSemanticsNode().size.height >= 48 * 2 - 16)
        assertTrue("a photo to work with", photoBounds.height > 200)
    }

    @Test
    @Config(qualifiers = "w659dp-h411dp-xhdpi")
    fun solveIsInSightOnALowWindow() = solveIsInSight("math-low", 2f)

    @Test
    fun solveIsInSightWithLargeText() = solveIsInSight("math-message-large", 2f)

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun unfolded() {
        show(started())
        rule.shot("math-frame-unfolded")
    }

    @Test
    @Config(qualifiers = "w411dp-h659dp-xhdpi")
    fun folded() {
        show(started())
        rule.shot("math-frame-folded")
    }

    @Test
    fun aPictureCanBeTurnedAndABrokenOneIsRefused() {
        val model = started(photo(1600, 1000))
        rule.runOnIdle { model.turn() }
        rule.until { model.busy.value == null }
        assertEquals(listOf(1000, 1600), model.photo.value!!.picture.let { listOf(it.width, it.height) })
        rule.runOnIdle { model.open(listOf(Uri.fromFile(File(app.cacheDir, "broken.jpg").apply { writeText("no picture") }))) }
        rule.until { model.busy.value == null }
        assertEquals("This picture can't be read. Choose another one.", model.message.value)
        assertNull(model.photo.value)
        assertFalse(File(app.noBackupFilesDir, "math").listFiles().orEmpty().any { it.extension == "jpg" })
    }

    @Test
    fun largeText() {
        show(started(), text = 2f)
        rule.shot("math-frame-large")
    }

    @Test
    fun largeTextInTheSolution() {
        show(solved(), dark = true, text = 2f)
        rule.shot("math-solution-large")
    }
}
