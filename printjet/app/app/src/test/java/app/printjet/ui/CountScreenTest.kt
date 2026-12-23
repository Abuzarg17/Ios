package app.printjet.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.count.CountKind
import app.printjet.count.CountModel
import app.printjet.count.CountPhotos
import app.printjet.count.CountQuestion
import app.printjet.count.CountState
import app.printjet.count.CountStep
import app.printjet.count.Counter
import app.printjet.count.CountStore
import app.printjet.count.MadePhoto
import app.printjet.files.ItemLock
import app.printjet.files.Library
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Counting from the photo to the saved page, as the user does it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class CountScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val left = mutableListOf<Unit>()
    private val shown = mutableListOf<String>()
    private val printed = mutableListOf<File>()
    private lateinit var model: CountModel
    private val s get() = model.state.value

    private var dark by mutableStateOf(false)
    private var text by mutableStateOf(1f)

    private fun start(dark: Boolean = false, text: Float = 1f) {
        this.dark = dark
        this.text = text
        model = CountModel(app)
        val host = ToolHost({ left += Unit }, { printed += it }, show = { shown += it })
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, this.text)) {
                PrintJetTheme(darkTheme = this.dark) {
                    Surface(color = MaterialTheme.colorScheme.background) { CountScreen(model, host) }
                }
            }
        }
    }

    private fun MadePhoto.file() = write(File(app.filesDir, "made"))

    /** The answer that marks [things] of a photo that goes to the AI as it is. */
    private fun boxes(things: List<Rect>) = """{"many":false,"boxes":[${things.joinToString { "[${it.left.toInt()},${it.top.toInt()},${it.right.toInt()},${it.bottom.toInt()}]" }}]}"""

    private fun idle() = rule.until { model.busy.value == null }
    private fun text(t: String) = rule.onNodeWithText(t)
    private fun icon(t: String) = rule.onNodeWithContentDescription(t)
    private fun has(t: String) = rule.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty()
    private fun photo(): SemanticsNodeInteraction = rule.onNodeWithContentDescription("Photo", substring = true)

    /** Where a place of the photo is on the screen, while it isn't enlarged. */
    private fun at(p: Offset): Offset {
        val size = photo().fetchSemanticsNode().size
        val zoom = Zoom().apply { picture = Size(s.photo!!.width.toFloat(), s.photo!!.height.toFloat()); frame = Size(size.width.toFloat(), size.height.toFloat()); margin = 32f }
        return zoom.toScreen(p)
    }

    private fun tap(p: Offset) {
        val on = at(p)
        photo().performTouchInput { down(on); up() }
        rule.waitForIdle()
    }

    private fun openCoins(kind: CountKind): MadePhoto {
        val coins = CountPhotos.coins()
        model.setKind(kind)
        model.choose(Uri.fromFile(coins.file()))
        rule.waitForIdle()
        idle()
        // The picture is read on another thread.
        rule.until { runCatching { photo().fetchSemanticsNode() }.isSuccess }
        return coins
    }

    @Test
    fun oneIsTappedFramedAndAllLikeItAreMarked() {
        start()
        rule.shot("count-start")
        val coins = openCoins(CountKind.OTHER)
        assertEquals("nothing is sent before a tap", 0, ai.asked.size)
        text("Tap one to show what to count.").assertExists()
        rule.shot("count-tap")
        val one = coins.things[4]
        ai.answers += """{"box":[${one.left.toInt()},${one.top.toInt()},${one.right.toInt()},${one.bottom.toInt()}]}"""
        ai.answers += boxes(coins.things)
        tap(Offset(-20f, 600f))
        assertEquals("beside the photo", 0, ai.asked.size)
        tap(one.center)
        rule.until { s.step == CountStep.FRAME }
        assertEquals(one.left, s.frame!!.left, 1f)
        rule.shot("count-frame")
        rule.onAllNodesWithText("Count")[1].performClick()
        rule.until { s.step == CountStep.RESULT }
        text("23 objects").assertExists()
        assertEquals("numbered row by row", Counter.inOrder(coins.things).map { it.top.toInt() }, s.marks.map { it.top.toInt() })
        rule.shot("count-result")
        text("Next").performClick()
        rule.until { runCatching { rule.onNodeWithContentDescription("Page with", substring = true).fetchSemanticsNode() }.isSuccess }
        rule.shot("count-page")
    }

    @Test
    fun aNamedKindIsCountedAtOnceAndCorrectedByHand() {
        start(dark = true)
        val coins = CountPhotos.coins()
        ai.answers += boxes(coins.things.drop(1))
        openCoins(CountKind.COINS)
        rule.until { s.step == CountStep.RESULT }
        assertEquals("no example", 1, ai.asked.single().files.size)
        rule.onNodeWithContentDescription("Specify details").assertDoesNotExist()
        text("22 objects").assertExists()
        icon("Undo").assertIsNotEnabled()

        icon("Add marks").performClick()
        text("Tap where a mark is missing.").assertExists()
        val wide = s.marks.map { it.width }.average().toFloat()
        val high = s.marks.map { it.height }.average().toFloat()
        val missing = coins.things[0].center
        tap(missing)
        text("23 objects").assertExists()
        s.marks.last().let {
            assertEquals(missing.x, it.center.x, 3f)
            assertEquals("0.8 of the average width", wide * 0.8f, it.width, 0.1f)
            assertEquals("the average height", high, it.height, 0.1f)
        }
        // Two taps quickly after each other are two marks, not an enlarged photo.
        tap(Offset(30f, 30f)); tap(Offset(1570f, 1170f))
        text("25 objects").assertExists()
        rule.shot("count-add-dark")

        icon("Remove marks").performClick()
        val first = s.marks[0]
        tap(first.center)
        assertEquals(24, s.marks.size)
        assertFalse(first in s.marks)
        tap(first.center)
        assertEquals("no mark there any more", 24, s.marks.size)
        repeat(4) { icon("Undo").performClick() }
        assertEquals("step by step back", 22, s.marks.size)
        icon("Undo").assertIsNotEnabled()
        icon("Remove marks").performClick()
        text("Not right yet? Correct it with + and −.").assertExists()
    }

    @Test
    fun aSwipeGathersMarksAndAsksOnce() {
        start()
        val coins = CountPhotos.coins()
        ai.answers += boxes(coins.things)
        openCoins(CountKind.COINS)
        rule.until { s.step == CountStep.RESULT }
        icon("Remove marks").performClick()
        val some = listOf(s.marks[0], s.marks[5], s.marks[9])
        val way = some.map { at(it.center) }
        photo().performTouchInput { down(way[0]); way.drop(1).forEach { moveTo(it) } }
        rule.waitForIdle()
        rule.shot("count-swipe")
        assertEquals("not before the finger is lifted", 23, s.marks.size)
        photo().performTouchInput { up() }
        rule.waitForIdle()
        rule.shot("count-swipe-ask")
        text("Cancel").performClick()
        assertEquals(23, s.marks.size)

        photo().performTouchInput { down(way[0]); way.drop(1).forEach { moveTo(it) }; up() }
        rule.waitForIdle()
        text("Remove").performClick()
        rule.waitForIdle()
        assertTrue(some.none { it in s.marks })
        val now = s.marks.size
        assertTrue(now <= 20)
        rule.onNodeWithText("$now objects").assertExists()
        icon("Undo").performClick()
        assertEquals("one step", 23, s.marks.size)

        // A second finger ends a swipe without effect.
        photo().performTouchInput { down(0, way[0]); moveTo(0, way[1]); down(1, Offset(20f, 20f)); moveTo(1, Offset(30f, 30f)); up(1); up(0) }
        rule.waitForIdle()
        assertFalse(has("Remove"))
        assertEquals(23, s.marks.size)
    }

    @Test
    fun everySwipeAsksAlsoAfterTheMarksChanged() {
        start()
        ai.answers += boxes(CountPhotos.coins().things)
        openCoins(CountKind.COINS)
        rule.until { s.step == CountStep.RESULT }
        icon("Remove marks").performClick()
        tap(s.marks[3].center)
        assertEquals(22, s.marks.size)
        fun swipe() {
            val way = listOf(s.marks[0], s.marks[5]).map { at(it.center) }
            photo().performTouchInput { down(way[0]); moveTo(way[1]); up() }
            rule.waitForIdle()
        }
        swipe()
        text("Remove").performClick()
        rule.waitForIdle()
        val now = s.marks.size
        assertTrue("$now", now <= 20)
        swipe()
        text("Remove").assertExists()
        text("Cancel").performClick()
        icon("Undo").performClick()
        swipe()
        text("Remove").assertExists()
    }

    @Test
    fun aMarkIsRedWhileTheFingerIsOnIt() {
        start()
        ai.answers += boxes(CountPhotos.coins().things)
        openCoins(CountKind.COINS)
        rule.until { s.step == CountStep.RESULT }
        icon("Remove marks").performClick()
        val m = s.marks[0]
        // Inside the frame, beside the coin's number or dot.
        val on = at(m.topLeft + Offset(m.width * 0.5f, m.height * 0.15f))
        fun redder(): Float {
            rule.waitForIdle()
            val v = rule.activity.window.decorView
            val p = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
            val there = photo().fetchSemanticsNode().positionInWindow + on
            return p.getPixel(there.x.toInt(), there.y.toInt()).let { android.graphics.Color.red(it) - android.graphics.Color.blue(it) } / 255f
        }
        val before = redder()
        photo().performTouchInput { down(at(m.center)) }
        rule.waitForIdle()
        assertTrue("$before, then ${redder()}", redder() > before + 0.05f)
        // A second finger comes: nothing goes, nothing stays red.
        photo().performTouchInput { down(1, Offset(20f, 20f)) }
        rule.waitForIdle()
        assertEquals(before, redder(), 0.02f)
        photo().performTouchInput { up(1); up(0) }
        rule.waitForIdle()
        assertEquals(23, s.marks.size)
    }

    private fun counted(kind: CountKind = CountKind.COINS): MadePhoto {
        ai.answers += boxes(CountPhotos.coins().things)
        return openCoins(kind).also { rule.until { s.step == CountStep.RESULT } }
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))

    private val index = File(app.noBackupFilesDir, "count/count.json")

    private fun kept(): List<String> = File(app.noBackupFilesDir, "count").listFiles().orEmpty().map { it.name }

    @Test
    fun sharingAndPrintingKeepNothing() {
        start()
        counted()
        text("Next").performClick()
        icon("Share").performClick()
        rule.until { shadowOf(app).nextStartedActivity != null || shadowOf(rule.activity).nextStartedActivity != null }
        rule.waitForIdle()
        assertFalse(s.kept)
        icon("Print").performClick()
        rule.until { printed.size == 1 }
        rule.waitForIdle()
        assertFalse(s.kept)
        icon("Back").performClick()
        icon("Back").performClick()
        text("Leave without saving?").assertExists()
        assertEquals(0, left.size)
    }

    @Test
    fun whileThePageIsBeingSavedNothingElseStartsAndBackWaits() {
        start()
        counted()
        text("Next").performClick()
        text("Save").performClick()
        text("In My files").performClick()
        // Before the work on the other thread has come back.
        rule.activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(CountStep.PAGE, s.step)
        rule.until { shown.size == 1 }
        assertEquals(1, Library.of(app).docs.value.count { !it.isFolder })
        assertTrue(s.kept)
        rule.waitForIdle()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals("then it goes back again", CountStep.RESULT, s.step)
    }

    private fun lockedPicture(library: Library) =
        runBlocking { library.add(CountPhotos.coins().file()).let { d -> library.update(d.id) { it.copy(lock = ItemLock("made-up", false)) }!! } }

    @Test
    fun aPrivatePictureLeavesNothingBehindAndItsPageIsPrivateToo() {
        val library = Library.of(app)
        val doc = lockedPicture(library)
        val from = library.uriOf(doc)
        assertTrue(library.isPrivate(listOf(from)))
        start()
        model.open(listOf(from))
        rule.until { s.photo != null }
        idle()
        settle()
        model.setKind(CountKind.COINS)
        ai.answers += boxes(CountPhotos.coins().things)
        model.count()
        rule.until { s.step == CountStep.RESULT }
        rule.until { settle(); index.isFile && index.readText() == """{"kind":"COINS"}""" }
        // As after a restart.
        File(app.cacheDir, "count/count123").mkdirs()
        File(app.cacheDir, "count/count123/piece.jpg").writeText("x")
        val photo = s.photo!!
        val again = CountModel(app)
        rule.until { again.state.value.kind == CountKind.COINS }
        assertNull(again.state.value.photo)
        assertFalse("not even as a file", photo.file.exists())
        assertFalse(File(app.cacheDir, "count").exists())
    }

    @Test
    fun aPageMadeFromAPrivatePictureIsPrivate() {
        val library = Library.of(app)
        val doc = lockedPicture(library)
        start()
        model.open(listOf(library.uriOf(doc)))
        rule.until { s.photo != null }
        idle()
        ai.answers += boxes(CountPhotos.coins().things)
        model.setKind(CountKind.COINS)
        model.count()
        rule.until { s.step == CountStep.RESULT }
        text("Next").performClick()
        text("Save").performClick()
        text("In My files").performClick()
        rule.until { shown.size == 1 }
        assertTrue(library.tree.isPrivate(library.tree[shown.single()]!!))
    }

    @Test
    fun aFullPhoneIsToldInASentence() {
        val dir = File(app.noBackupFilesDir, "full")
        val picture = CountPhotos.coins().file()
        try {
            CountStore(dir) { object : OutputStream() { override fun write(b: Int) = throw IOException("No space left on device") } }.take(picture)
            fail()
        } catch (e: IllegalStateException) {
            assertEquals("The photo couldn't be kept. The phone may be full.", e.message)
        }
        assertEquals("no half photo", 0, dir.listFiles().orEmpty().size)

        start()
        counted()
        rule.until { settle(); index.isFile && "photo" in index.readText() && "count.json.new" !in kept() }
        // Nothing can be written there any more: it goes on without.
        File(app.noBackupFilesDir, "count/count.json.new/x").mkdirs()
        model.add(Offset(50f, 50f))
        settle()
        Thread.sleep(300)
        settle()
        text("24 objects").assertExists()
        // And writes it down again once there is room.
        File(app.noBackupFilesDir, "count/count.json.new").deleteRecursively()
        model.add(Offset(90f, 50f))
        rule.until { settle(); CountStore(index.parentFile!!).load().marks.size == 25 }
    }

    @Test
    fun aTransparentGroundBecomesWhite() {
        val f = File(app.filesDir, "clear.png")
        val b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        Canvas(b).drawCircle(150f, 100f, 50f, Paint().apply { color = android.graphics.Color.BLACK })
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val photo = BitmapFactory.decodeFile(CountStore(File(app.noBackupFilesDir, "clear")).take(f).file.path)
        assertTrue(android.graphics.Color.green(photo.getPixel(10, 10)) > 250)
        assertTrue(android.graphics.Color.green(photo.getPixel(150, 100)) < 5)
    }

    @Test
    fun theKindIsStillThereWhenTheCameraComesBackAfterARestart() {
        start()
        model.setKind(CountKind.COINS)
        rule.until { settle(); index.isFile }
        ai.answers += boxes(CountPhotos.coins().things)
        val again = CountModel(app)
        again.taken(CountPhotos.coins().file())
        rule.until { again.state.value.step == CountStep.RESULT }
        assertEquals(CountKind.COINS to 23, again.state.value.kind to again.state.value.marks.size)
    }

    @Test
    fun anotherPictureAsksBeforeAnUnsavedCountGoes() {
        start()
        counted()
        rule.until { settle(); index.isFile && "photo" in index.readText() }
        val old = s.photo
        val pipes = Uri.fromFile(CountPhotos.pipes().file())
        rule.runOnIdle { model.open(listOf(pipes)) }
        text("Open the new picture?").assertExists()
        rule.shot("count-another")
        text("Cancel").performClick()
        assertEquals("the old one is shown", old to 23, s.photo to s.marks.size)
        // The same right after a restart, before the old count was read.
        val again = CountModel(app)
        again.open(listOf(pipes))
        rule.until { again.question.value == CountQuestion.ANOTHER }
        assertEquals(23, again.state.value.marks.size)

        rule.runOnIdle { model.open(listOf(pipes)) }
        text("Open it").performClick()
        rule.until { s.photo != old && model.busy.value == null }
        assertEquals(CountStep.PHOTO to 1400, s.step to s.photo!!.height)
    }

    @Test
    fun backWhileAPictureOpensLeavesNoFile() {
        start()
        settle()
        for (wait in listOf(0L, 10, 40, 80, 120, 200)) {
            model.choose(Uri.fromFile(CountPhotos.coins().file()))
            Thread.sleep(wait)
            model.back()
            settle()
            // Even before the tool is left.
            if (s.photo == null) rule.until { kept().isEmpty() }
            model.close()
            rule.until { kept().isEmpty() }
        }
        assertEquals(emptyList<File>(), File(app.cacheDir, "count").listFiles().orEmpty().toList())
    }

    @Test
    fun aHundredStepsCanBeUndone() {
        start()
        counted()
        repeat(130) { model.add(Offset(50f + it, 50f)) }
        assertEquals(100, s.before.size)
        repeat(130) { model.undo() }
        assertEquals(23 + 30, s.marks.size)
    }

    @Test
    fun wordsCountAgainAndAFailureLeavesTheResult() {
        start()
        val p = CountPhotos.circles()
        model.choose(Uri.fromFile(p.file()))
        idle()
        rule.until { runCatching { photo().fetchSemanticsNode() }.isSuccess }
        ai.answers += """{"box":[50,50,170,170]}"""
        ai.answers += boxes(p.things)
        ai.answers += boxes(p.things.take(CountPhotos.RED))
        tap(p.things[0].center)
        rule.until { s.step == CountStep.FRAME }
        model.count()
        rule.until { s.step == CountStep.RESULT }
        assertEquals(41, s.marks.size)
        icon("Add marks").performClick()
        tap(Offset(1590f, 1190f))
        assertEquals(42, s.marks.size)

        ai.problem = AiException("The AI is busy. Try again in a minute.")
        icon("Specify details").performClick()
        text("Recount").assertIsNotEnabled()
        text("Only these").performTextInput("  ")
        text("Recount").assertIsNotEnabled()
        text("Only these").performTextInput("red ones")
        rule.shot("count-specify")
        text("Recount").assertIsEnabled().performClick()
        rule.until { model.message.value != null }
        text("The AI is busy. Try again in a minute.").assertExists()
        text("42 objects").assertExists()
        assertTrue("“red ones”" in ai.asked.last().prompt)

        icon("Specify details").performClick()
        text("Recount").assertIsNotEnabled()
        text("Only these").performTextInput("red ones")
        text("Recount").performClick()
        rule.until { s.marks.size == CountPhotos.RED }
        assertNull(model.message.value)
        icon("Undo").performClick()
        assertEquals("what was set by hand isn't lost", 42, s.marks.size)

        ai.answers.clear()
        ai.answers += boxes(emptyList())
        model.count("green")
        rule.until { model.nothing.value }
        text("OK").performClick()
        assertEquals(42, s.marks.size)
    }

    @Test
    fun nothingFoundSaysWhatToCheckAndKeepsThePhoto() {
        start()
        ai.answers += boxes(emptyList())
        openCoins(CountKind.PIPES)
        rule.until { model.nothing.value }
        rule.shot("count-nothing")
        rule.onNodeWithText("no pipes", substring = true).assertExists()
        text("OK").performClick()
        assertEquals("marks can be set by hand", CountStep.RESULT to 0, s.step to s.marks.size)
        text("0 objects").assertExists()
        rule.shot("count-none")
        assertTrue("nothing is lost by leaving", model.arrow())
        icon("Add marks").performClick()
        tap(Offset(800f, 600f))
        text("1 object").assertExists()
        assertFalse(model.arrow())
        model.ask(null)
        icon("Undo").performClick()
        assertTrue("back", model.back())
        rule.waitForIdle()
        assertEquals("the photo stays", CountStep.PHOTO to null, s.step to model.question.value)
        rule.shot("count-kind")
        // The same photo as another kind.
        ai.answers.clear()
        ai.answers += boxes(CountPhotos.coins().things)
        text("Pipes").performClick()
        text("Coins").performClick()
        text("Tap Count to find the coins.").assertExists()
        rule.onAllNodesWithText("Count")[1].performClick()
        rule.until { s.step == CountStep.RESULT }
    }

    @Test
    fun withoutInternetNothingIsSentAndThePhotoStays() {
        val net = shadowOf(app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
        net.setDefaultNetworkActive(false)
        net.setActiveNetworkInfo(null)
        start()
        val coins = openCoins(CountKind.OTHER)
        tap(coins.things[0].center)
        rule.until { model.message.value != null }
        rule.shot("count-offline")
        rule.onNodeWithText("no internet connection", substring = true).assertExists()
        assertEquals(0, ai.asked.size)
        openCoins(CountKind.COINS)
        assertEquals(0, ai.asked.size)
        assertEquals(CountStep.PHOTO, s.step)
        assertTrue(s.photo!!.file.isFile)
    }

    @Test
    fun afterAnErrorItGoesOnWithTheSamePhoto() {
        start()
        val coins = openCoins(CountKind.OTHER)
        ai.answers += """{"box":null}"""
        tap(coins.things[0].center)
        rule.until { model.message.value != null }
        assertEquals("tap again", CountStep.PHOTO, s.step)
        ai.answers.clear()
        ai.answers += """{"box":[100,100,220,220]}"""
        tap(coins.things[0].center)
        rule.until { s.step == CountStep.FRAME }
        ai.problem = AiException("The AI is busy. Try again in a minute.")
        model.count()
        rule.until { model.message.value != null }
        assertEquals(CountStep.FRAME, s.step)
        assertEquals(Rect(100f, 100f, 220f, 220f), s.frame)
    }

    @Test
    fun itCanBeStoppedWhileTheAiThinks() {
        start()
        val go = CountDownLatch(1)
        ai.whileAsking = { go.await(20, TimeUnit.SECONDS) }
        ai.answers += boxes(CountPhotos.coins().things)
        model.setKind(CountKind.COINS)
        model.choose(Uri.fromFile(CountPhotos.coins().file()))
        rule.until { ai.asked.size == 1 }
        text("Counting…").assertExists()
        rule.shot("count-busy")
        text("Cancel").performClick()
        rule.waitForIdle()
        assertFalse(has("Counting…"))
        go.countDown()
        Thread.sleep(300)
        rule.waitForIdle()
        assertEquals("no marks from an answer nobody waits for", CountStep.PHOTO, s.step)
        assertNull(model.message.value)
    }

    @Test
    fun theFrameFollowsTheFingerAndStaysOnThePhoto() {
        start()
        val coins = openCoins(CountKind.OTHER)
        ai.answers += """{"box":[600,400,1000,800]}"""
        tap(coins.things[0].center)
        rule.until { s.step == CountStep.FRAME }
        rule.waitForIdle()
        val before = s.frame!!
        val middle = photo().fetchSemanticsNode().size.let { Offset(it.width / 2f, it.height / 2f) }
        photo().performTouchInput { down(middle); moveBy(Offset(60f, 0f)); moveBy(Offset(0f, 40f)); up() }
        rule.waitForIdle()
        val moved = s.frame!!
        assertEquals("the same size", before.width, moved.width, 0.01f)
        assertTrue(moved.left > before.left && moved.top > before.top)
        photo().performTouchInput { down(middle); up() }
        rule.waitForIdle()
        assertEquals("a tap changes nothing", moved, s.frame)

        val photoSize = Size(1600f, 1200f)
        val f = Rect(100f, 100f, 300f, 300f)
        assertEquals(Grip.TOP_LEFT, f.gripAt(Offset(80f, 90f), 32f))
        assertEquals(Grip.ALL, f.gripAt(Offset(200f, 200f), 32f))
        assertNull(f.gripAt(Offset(40f, 40f), 32f))
        assertEquals("a corner moves two sides", Rect(100f, 150f, 350f, 300f), f.pulled(Grip.TOP_RIGHT, Offset(50f, 50f), photoSize, 48f))
        assertEquals("not smaller than allowed", Rect(252f, 252f, 300f, 300f), f.pulled(Grip.TOP_LEFT, Offset(900f, 900f), photoSize, 48f))
        assertEquals("not off the photo", Rect(1400f, 0f, 1600f, 200f), f.pulled(Grip.ALL, Offset(5000f, -5000f), photoSize, 48f))
        assertEquals(Rect(100f, 100f, 1600f, 1200f), f.pulled(Grip.BOTTOM_RIGHT, Offset(5000f, 5000f), photoSize, 48f))
        assertEquals("a tiny one doesn't jump", Rect(100f, 100f, 120f, 120f), Rect(100f, 100f, 120f, 120f).pulled(Grip.TOP_LEFT, Offset(1f, 1f), photoSize, 48f))
    }

    @Test
    fun leavingAsksOnlyWhileThereIsAResultThatIsNotSaved() {
        start()
        val coins = openCoins(CountKind.OTHER)
        ai.answers += """{"box":[100,100,220,220]}"""
        ai.answers += boxes(coins.things)
        tap(coins.things[0].center)
        rule.until { s.step == CountStep.FRAME }
        model.count()
        rule.until { s.step == CountStep.RESULT }
        icon("Back").performClick()
        text("Leave without saving?").assertExists()
        rule.shot("count-leave")
        text("Cancel").performClick()
        assertEquals(0, left.size)
        text("Next").performClick()
        icon("Back").performClick()
        assertEquals("from the page back to the marks", CountStep.RESULT to 23, s.step to s.marks.size)

        assertTrue("the phone's Back asks too", model.back())
        rule.waitForIdle()
        text("Go back").performClick()
        rule.waitForIdle()
        assertEquals("the frame is still there", CountStep.FRAME, s.step)
        assertEquals(0, s.marks.size)
        assertTrue(model.back())
        assertEquals(CountStep.PHOTO, s.step)
        assertTrue(model.back())
        rule.waitForIdle()
        text("Another photo").performClick()
        rule.waitForIdle()
        assertEquals(CountStep.START, s.step)
        assertFalse("then out of the tool", model.back())
        icon("Back").performClick()
        assertEquals(1, left.size)
        model.open(listOf(Uri.fromFile(coins.file())), null)
        rule.until { s.step == CountStep.PHOTO }
        idle()
        assertFalse("a photo given to the tool: Back leaves it", model.back())
    }

    @Test
    fun thePhonesBackAsksTheToolFirst() {
        lateinit var tools: Tools
        rule.setContent {
            tools = rememberTools()
            // As ToolScreens does.
            BackHandler(enabled = tools.current != null) { tools.close() }
            if (tools.current == Tool.COUNT) CountScreen(viewModel(), ToolHost({ tools.close() }, {}))
        }
        model = ViewModelProvider(rule.activity)[CountModel::class.java]
        rule.runOnIdle { tools.open(Tool.COUNT, listOf(Uri.fromFile(CountPhotos.coins().file()))) }
        rule.until { s.photo != null && model.busy.value == null }
        assertEquals("a photo given to it isn't sent by itself", 0, ai.asked.size)
        ai.answers += boxes(CountPhotos.coins().things)
        rule.runOnIdle { model.setKind(CountKind.COINS); model.count() }
        rule.until { s.step == CountStep.RESULT }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(Tool.COUNT to CountQuestion.BACK, tools.current to model.question.value)
        rule.runOnIdle { model.ask(null); model.leaveResult() }
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertNull(tools.current)
        assertNull("and it forgets the photo", s.photo)
        assertEquals("and the kind", CountKind.OTHER, s.kind)
    }

    @Test
    fun thePageIsKeptInTheCountFolderAsItLooks() {
        start()
        ai.answers += boxes(CountPhotos.coins().things)
        openCoins(CountKind.COINS)
        rule.until { s.step == CountStep.RESULT }
        text("Next").performClick()
        text("Hide marks").performClick()
        text("Show marks").assertExists()
        text("23 objects").assertExists()
        text("Rotate").performClick()
        text("Size").performClick()
        rule.shot("count-size")
        text("Letter").performClick()
        text("Letter, landscape").assertExists()
        rule.waitForIdle()
        Thread.sleep(500)
        rule.shot("count-page-letter")
        text("Save").performClick()
        text("In My files").performClick()
        rule.until { shown.size == 1 }
        val library = Library.of(app)
        val doc = library.docs.value.single { it.id == shown.single() }
        assertEquals(listOf("pdf", "Count"), listOf(doc.extension, library.tree[doc.folder]?.name))
        assertTrue("nothing to lose any more", s.kept)
        icon("Back").performClick()
        icon("Back").performClick()
        assertEquals(1, left.size)
        model.add(Offset(5f, 5f))
        assertFalse("changed since", model.arrow())
        model.ask(null)

        text("Next").performClick()
        text("Delete").performClick()
        text("Delete this page?").assertExists()
        text("Cancel").performClick()
        text("Delete").performClick()
        rule.onAllNodesWithText("Delete")[1].performClick()
        rule.waitForIdle()
        assertEquals(CountStep.START to CountKind.COINS, s.step to s.kind)
        assertEquals("the saved page stays", 1, library.docs.value.count { it.id == doc.id })
    }

    @Test
    fun anOpenCountIsThereAgainAfterAndroidClosedTheApp() {
        start()
        ai.answers += boxes(CountPhotos.coins().things)
        openCoins(CountKind.COINS)
        rule.until { s.step == CountStep.RESULT }
        model.add(Offset(50f, 50f))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        rule.until { index.isFile && "marks" in index.readText() && CountStore(index.parentFile!!).load().marks.size == 24 }
        assertEquals(s, CountStore(index.parentFile!!).load())
        val again = CountModel(app)
        rule.until { again.state.value == s }
        again.viewModelScope.cancel()
        model.close()
        rule.until { settle(); kept().isEmpty() }
        assertEquals("once the tool was left, it starts afresh, with Other", CountState(), s)
    }

    @Test
    fun anotherExampleIsTappedOnTheWholePhoto() {
        start()
        val coins = openCoins(CountKind.OTHER)
        ai.answers += """{"box":[100,100,220,220]}"""
        // The photo is brought nearer for each frame.
        for (one in listOf(coins.things[0], coins.things[9], coins.things[20])) {
            tap(one.center)
            rule.until { s.step == CountStep.FRAME }
            val (x, y) = Regex("tapped it at \\[(\\d+), (\\d+)]").find(ai.asked.last().prompt)!!.destructured
            assertEquals("$one", one.center.x, x.toFloat(), 3f)
            assertEquals("$one", one.center.y, y.toFloat(), 3f)
            text("Another one").performClick()
            rule.waitForIdle()
        }
    }

    @Test
    fun aMessageGoesWithTheStepItIsAbout() {
        start()
        val coins = openCoins(CountKind.OTHER)
        val busy = "The AI is busy. Try again in a minute."
        repeat(2) { ai.answers += """{"box":[100,100,220,220]}""" }
        ai.answers += boxes(coins.things)
        fun frame() {
            tap(coins.things[0].center)
            rule.until { s.step == CountStep.FRAME }
        }
        fun fails() {
            ai.problem = AiException(busy)
            model.count("red")
            rule.until { has(busy) }
        }
        frame()
        fails()
        text("Another one").performClick()
        assertFalse("from the frame back to the photo", has(busy))
        frame()
        model.count()
        rule.until { s.step == CountStep.RESULT }
        fails()
        text("Next").performClick()
        assertFalse("on to the page", has(busy))
        model.say("The phone may be full.")
        text("The phone may be full.").assertExists()
        icon("Back").performClick()
        assertEquals(CountStep.RESULT, s.step)
        assertFalse("back to the marks", has("The phone may be full."))
    }

    private fun throughAll(name: String) {
        start()
        rule.shot("count-$name-start")
        counted()
        rule.shot("count-$name-result")
        text("Next").performClick()
        rule.until { runCatching { rule.onNodeWithContentDescription("Page with", substring = true).fetchSemanticsNode() }.isSuccess }
        rule.shot("count-$name-page")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w932dp-h704dp-xhdpi")
    fun itFitsOnAWideScreen() = throughAll("wide")

    @Test
    @Config(sdk = [34], qualifiers = "w704dp-h932dp-xhdpi")
    fun itFitsOnAnOpenFold() = throughAll("fold")

    @Test
    fun itFitsWithLargeTextInTheDark() {
        start(dark = true, text = 2f)
        rule.shot("count-start-large")
        ai.answers += boxes(CountPhotos.coins().things)
        openCoins(CountKind.OTHER)
        rule.shot("count-tap-large")
        openCoins(CountKind.COINS)
        rule.until { s.step == CountStep.RESULT }
        rule.shot("count-result-large")
        text("Next").performClick()
        rule.waitForIdle()
        Thread.sleep(500)
        rule.shot("count-page-large")
        listOf("23 objects", "Original, portrait").forEach { t ->
            val lines = mutableListOf<TextLayoutResult>()
            text(t).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
            // Not hasVisualOverflow: the footer asks how wide the text would like to be, and the result given
            // here is then laid out in all the width that was offered, wider than what the text takes.
            val r = lines.single()
            val cut = r.didOverflowHeight || r.multiParagraph.didExceedMaxLines || r.isLineEllipsized(r.lineCount - 1)
            assertFalse("$t is whole", cut || (0 until r.lineCount).any { r.getLineRight(it) > r.size.width })
        }
    }
}
