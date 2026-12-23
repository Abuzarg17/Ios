package app.printjet.eco

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.imports.Entry
import app.printjet.ai.AiException
import app.printjet.ai.FakeClaude
import app.printjet.docscan.TextReader
import app.printjet.files.AutoFolder
import app.printjet.files.Library
import app.printjet.pdftools.PdfTools
import app.printjet.scan.ScanFiles
import app.printjet.scan.ScanImaging
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.ui.PrintJetTheme
import app.printjet.until
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Counting paper saved: levels, what counts, the certificate, and the AI's guess about the original. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class EcoTest {

    @get:Rule(order = 0)
    val ai = FakeClaude.Rule()

    @get:Rule(order = 1)
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** FileProvider remembers the folders of the test before, and each test has its own. */
    @Before
    fun forgetFolders() {
        (FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
    }

    private fun show(dark: Boolean = false, content: @Composable () -> Unit) = rule.setContent {
        PrintJetTheme(darkTheme = dark) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() } }
    }

    private fun pdf(name: String, pages: Int): File {
        PdfTools.init(app)
        return File(ScanImaging.sharedDir(app), "$name.pdf").also { f -> PDDocument().use { d -> repeat(pages) { d.addPage(PDPage()) }; d.save(f) } }
    }

    @Test
    fun levelsStandWhereTheyShould() {
        assertEquals(listOf(1, 25, 100, 200, 500, 1000, 2000, 4000), Level.entries.map { it.from })
        assertNull(Level.of(0))
        assertEquals(Level.SEED, Level.of(24))
        assertEquals(Level.FIRST_LEAVES, Level.of(25))
        assertEquals(Level.ROOTS, Level.of(3999))
        assertEquals(Level.TREE, Level.of(1_000_000))
        assertEquals("20 g", Eco.wood(1))
        assertEquals(
            listOf("0", "999", "1k", "1k", "1.9k", "9.9k", "10k", "999k", "1M", "2.1M", "2147M"),
            listOf(0, 999, 1000, 1099, 1999, 9999, 10_000, 999_999, 1_000_000, 2_199_999, Int.MAX_VALUE).map(::shortNumber)
        )
        assertEquals("2.0 kg", Eco.wood(100))
        assertEquals("one small tree", "1.0", Eco.trees(4000))
    }

    @Test
    fun aLevelIsNewsOnceAndOnlyTheHighest() {
        Eco.count(app, 0)
        assertNull(Eco.state(app).news)
        Eco.count(app, 1)
        assertEquals(Level.SEED, Eco.state(app).news)
        Eco.count(app, 120)
        assertEquals("First leaves was passed on the way", Level.SEEDLING, Eco.state(app).news)
        Eco.told(app, Level.SEEDLING)
        Eco.count(app, 1)
        assertNull(Eco.state(app).news)
        Eco.turn(app, false)
        Eco.count(app, 5000)
        assertEquals("switched off, nothing counts", 122, Eco.state(app).pages)
        assertNull(Eco.state(app).news)
        Eco.turn(app, true)
        Eco.count(app, Int.MAX_VALUE)
        assertEquals(Int.MAX_VALUE, Eco.state(app).pages)
    }

    @Test
    fun aShareCountsItsPagesOnceAnAppIsChosen() {
        val file = pdf("Letter", 3)
        ScanFiles.share(rule.activity, listOf(file), "application/pdf")
        val chooser = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals("nothing is sent yet", 0, Eco.state(app).pages)
        assertTrue(chooser.hasExtra(Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER))
        @Suppress("DEPRECATION")
        val left = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.toList()
        assertEquals("PrintJet would print it, or keep it a second time", Entry.components(app).toList(), left)
        // What Android does once the user has chosen.
        PendingIntent.getBroadcast(app, 0, Intent(app, SharedReceiver::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)!!.send()
        rule.until { Eco.state(app).pages == 3 }

        // The certificate itself saves no paper, and nothing is asked for when counting is off.
        ScanFiles.share(rule.activity, listOf(file), "application/pdf", paper = false)
        assertFalse(shadowOf(rule.activity).nextStartedActivity.hasExtra(Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER))
        Eco.turn(app, false)
        assertNull(Eco.whenShared(app, listOf(file)))
    }

    @Test
    fun aFileSavedOnThePhoneCountsUnlessItIsNoPage() {
        val file = pdf("Saved", 2)
        val place = Uri.fromFile(File(app.filesDir, "there.pdf"))
        ScanFiles.copyTo(app, file, place)
        assertEquals(2, Eco.state(app).pages)
        ScanFiles.copyTo(app, file, place, paper = false)
        assertEquals(2, Eco.state(app).pages)
    }

    @Test
    fun theCertificateLeavesWhatWasSharedBefore() {
        val file = pdf("Letter", 1)
        val picture = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        assertTrue(Certificate.file(app, picture).exists())
        assertTrue("the other app may not have read it yet", file.exists())
        assertThrows(IllegalStateException::class.java) {
            Certificate.write(picture, object : OutputStream() {
                override fun write(b: Int) = throw IOException("No space left")
            })
        }
    }

    @Test
    fun filesCountTheirPages() {
        val dir = ScanImaging.sharedDir(app)
        fun file(name: String) = File(dir, name).apply { writeText("x") }
        assertEquals(1, Eco.pagesIn(file("a.jpg")))
        assertEquals(1, Eco.pagesIn(file("a.docx")))
        assertEquals("one that doesn't open", 1, Eco.pagesIn(file("broken.pdf")))
        assertEquals(0, Eco.pagesIn(file("a.zip")))
        assertEquals(0, Eco.pagesIn(file("a.mp3")))
        assertEquals(4, Eco.pagesIn(pdf("Four", 4)))
    }

    @Test
    fun theScreenShowsPagesLevelsAndTheWayToTheNext() {
        show { EcoScreen({}, onPaper = {}) }
        rule.onNodeWithText("1 more page to Seed").assertExists()
        rule.shot("eco-0")
        rule.runOnIdle { Eco.count(app, 137) }
        rule.onNodeWithText("137").assertExists()
        rule.onNodeWithText("63 more pages to Sapling").assertExists()
        rule.onNodeWithText("About 2.7 kg of wood, or 0.03 of a small tree").assertExists()
        rule.shot("eco-137")
        rule.onNodeWithText("Share certificate").performClick()
        rule.until { rule.onAllNodes(hasText("Share") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.shot("eco-certificate")
        rule.onNodeWithText("Share").performClick()
        rule.until { shadowOf(rule.activity).peekNextStartedActivity() != null }
        assertEquals(137, Eco.state(app).pages)
        val picture = File(File(app.cacheDir, "shared"), "Paper left unused.png")
        assertTrue(picture.length() > 10_000)
    }

    @Test
    fun theScreenInTheDark() {
        Eco.count(app, 2500)
        show(dark = true) { EcoScreen({}, onPaper = null) }
        rule.shot("eco-dark")
        rule.onNodeWithText("Full tree").performScrollTo()
        rule.shot("eco-dark-levels")
        rule.onNodeWithText("Keep the paper?").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun theScreenWithLargeText() {
        RuntimeEnvironment.setFontScale(2f)
        Eco.count(app, 137)
        show { EcoScreen({}, onPaper = {}) }
        rule.shot("eco-200")
        rule.onNodeWithText("Share certificate").assertExists()
    }

    @Test
    fun theCertificateIsDrawnLightAndDarkForEveryLevel() {
        val folder = System.getenv("PRINTJET_SHOTS")
        for (level in Level.entries) for (dark in listOf(false, true)) {
            val b = Certificate.draw(level.from, level, dark)
            assertEquals(1080 to 1350, b.width to b.height)
            if (folder != null) File(File(folder).apply { mkdirs() }, "certificate-${level.ordinal}-${if (dark) "dark" else "light"}.png").outputStream()
                .use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
        }
    }

    // ---- the paper tip ----

    private fun answer(advice: String, years: Int? = null, why: String = "It is an advert.") = """{"advice":"$advice","years":$years,"reason":"$why"}"""

    private fun ask(model: PaperTipModel, uri: Uri) {
        rule.runOnUiThread { model.ask(uri) }
        rule.until { !model.busy.value }
    }

    @Test
    fun theTipIsAGuessFromTheBeginningOfTheText() {
        val library = Library.of(app)
        val doc = runBlocking { library.add(File(app.cacheDir, "Offer.txt").apply { writeText("Half price sofas. " + "Now! ".repeat(2000)) }) }
        val model = PaperTipModel(app)
        show { PaperTipScreen(model) {} }
        rule.shot("paper-start")
        ai.answers += listOf(answer("recycle"), answer("keep_years", 6, "Invoices can be asked for."), answer("keep_years"), answer("keep_forever"), answer("discard"))
        ask(model, library.uriOf(doc))
        assertEquals(PaperTip("Offer", Advice.Recycle, "It is an advert."), model.tip.value)
        val asked = ai.asked.single()
        assertTrue(asked.prompt.contains("Half price sofas"))
        assertTrue("only the beginning goes out", asked.prompt.length < PaperTipModel.MOST + 1500)
        assertTrue("no picture of it", asked.files.isEmpty())
        assertTrue(asked.prompt.contains("Country of their phone: ${Locale.getDefault().country}"))
        rule.onNodeWithText("not legal or tax advice", substring = true).assertExists()

        ask(model, library.uriOf(doc))
        rule.onNodeWithText("Keep the paper for 6 years").assertExists()
        rule.shot("paper-tip")
        ask(model, library.uriOf(doc))
        assertEquals("years without a number: better safe", Advice.Forever, model.tip.value!!.advice)
        ask(model, library.uriOf(doc))
        assertEquals(Advice.Forever, model.tip.value!!.advice)
        ask(model, library.uriOf(doc))
        assertEquals(Advice.Discard, model.tip.value!!.advice)
    }

    @Test
    fun idCardsAndPassportsAreNeverSent() {
        val library = Library.of(app)
        val model = PaperTipModel(app)
        for (kind in listOf(AutoFolder.ID_CARDS, AutoFolder.PASSPORTS)) {
            val doc = runBlocking { library.add(File(app.cacheDir, "${kind.name}.txt").apply { writeText("Name and number") }, folder = library.folderFor(kind)) }
            ask(model, library.uriOf(doc))
            assertNull(model.tip.value)
            assertTrue(model.problem.value!!.startsWith("Always keep"))
        }
        // Nor in a folder inside.
        val inner = runBlocking {
            val family = library.addFolder("Family", library.folderFor(AutoFolder.ID_CARDS))
            library.add(File(app.cacheDir, "Anna.txt").apply { writeText("Name and number") }, folder = family.id)
        }
        ask(model, library.uriOf(inner))
        assertTrue(model.problem.value!!.startsWith("Always keep"))
        assertTrue(ai.asked.isEmpty())
    }

    @Test
    fun leavingThePageEndsTheQuestionAndForgetsTheAnswer() {
        val model = PaperTipModel(app)
        val open = mutableStateOf(true)
        show { if (open.value) PaperTipScreen(model) {} }
        ai.answers += answer("recycle")
        ask(model, Uri.fromFile(File(app.cacheDir, "Note.txt").apply { writeText("Buy milk") }))
        assertEquals("Note", model.tip.value!!.name)
        open.value = false
        rule.waitForIdle()
        assertNull(model.tip.value)
    }

    @Test
    fun aReaderThatIsStillDownloadingIsToldPlainly() {
        val picture = File(app.cacheDir, "Scan.png").apply { outputStream().use { Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val before = DocText.reader
        DocText.reader = TextReader { _, _ -> throw ExecutionException(Exception("Waiting for the text recognition module to be downloaded. Please wait.")) }
        try {
            val model = PaperTipModel(app)
            ask(model, Uri.fromFile(picture))
            assertEquals(DocText.NOT_READ, model.problem.value)
        } finally {
            DocText.reader = before
        }
    }

    @Test
    fun aCopyLeftByAnEarlierRunIsDeleted() {
        val left = File(File(app.cacheDir, "papertip").apply { mkdirs() }, "paper1.pdf").apply { writeText("private") }
        PaperTipModel(app)
        assertFalse(left.exists())
    }

    @Test
    fun problemsAreToldInASentence() {
        val model = PaperTipModel(app)
        show { PaperTipScreen(model) {} }
        val text = Uri.fromFile(File(app.cacheDir, "Note.txt").apply { writeText("Buy milk") })
        ai.problem = AiException("The AI is busy. Try again in a minute.")
        ai.answers += answer("recycle")
        ask(model, text)
        assertEquals("The AI is busy. Try again in a minute.", model.problem.value)
        rule.shot("paper-problem")
        ask(model, text)
        assertNull(model.problem.value)
        assertEquals("Note", model.tip.value!!.name)
        ask(model, Uri.fromFile(File(app.cacheDir, "Empty.txt").apply { writeText(" ") }))
        assertEquals("There is no text in this document to go by.", model.problem.value)
        ask(model, Uri.fromFile(File(app.cacheDir, "Song.mp3").apply { writeText("x") }))
        assertEquals("PrintJet can't read the text of this kind of file.", model.problem.value)
        ask(model, Uri.fromFile(File(app.cacheDir, "gone.pdf")))
        assertEquals("This document can't be read.", model.problem.value)
    }

    @Test
    fun aStoppedQuestionGivesNothing() {
        val model = PaperTipModel(app)
        ai.answers += answer("recycle")
        val stopped = CountDownLatch(1)
        ai.whileAsking = {
            Handler(Looper.getMainLooper()).post { model.stop(); stopped.countDown() }
            stopped.await(10, TimeUnit.SECONDS)
        }
        ask(model, Uri.fromFile(File(app.cacheDir, "Note.txt").apply { writeText("Buy milk") }))
        rule.waitForIdle()
        assertNull(model.tip.value)
        assertNull(model.problem.value)
    }

    @Test
    fun bothCanBeSwitchedOff() {
        var opened = 0
        show { EcoSettings { opened++ } }
        rule.shot("eco-settings")
        assertTrue(PaperTipModel.on(app))
        rule.onNodeWithText("Paper saved").performClick()
        assertEquals("the words open the page", 1, opened)
        assertTrue(Eco.state(app).on)
        rule.onNodeWithContentDescription("Count pages").performClick()
        rule.onNodeWithText("Paper tips").performClick()
        rule.waitForIdle()
        assertFalse(Eco.state(app).on)
        assertFalse(PaperTipModel.on(app))
    }
}
