package app.printjet.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.printjet.ai.FakeClaude
import app.printjet.ai.SmartNames
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.TextReader
import app.printjet.files.Library
import app.printjet.idcard.MadeUpCards
import app.printjet.scan.PageText
import app.printjet.scan.TextLine
import app.printjet.screenRule
import app.printjet.until
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities

/** ID cards and passports in Scan document: where the scan is kept, and that nothing of it goes to the AI by itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ScannedCardTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @get:Rule
    val ai = FakeClaude.Rule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library = Library.of(app)
    private val shown = mutableListOf<String>()
    private val host = ToolHost({}, {}, show = { shown += it })

    /** What stands on every page, each line as wide as the page. */
    private var lines = listOf("SAMPLE", "SARA")
    private val doc by lazy {
        DocScanModel(app).also {
            it.reader = TextReader { p, _ ->
                PageText(p.width, p.height, lines.mapIndexed { i, l -> TextLine(l, 0f, p.height * (0.7f + i * 0.1f), p.width.toFloat(), p.height * (0.75f + i * 0.1f)) })
            }
        }
    }

    /** The notes about names live as long as the process. */
    @After
    fun noNotesLeft() = SmartNames.setOn(app, false)

    private fun show() = rule.setContent {
        PrintJetTheme(darkTheme = false) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                AdaptiveBox(Modifier.fillMaxSize()) { ProvideWindowLayout(it) { DocScanScreen(doc, host, onScanMore = {}) } }
            }
        }
    }

    private val pages get() = doc.pages.pages.value

    private fun letter() = Bitmap.createBitmap(1000, 1414, Bitmap.Config.ARGB_8888)

    private fun add(vararg pictures: Bitmap) {
        rule.runOnIdle { doc.addPages(pictures.map { Uri.fromFile(MadeUpCards.file(File(app.cacheDir, "pictures"), it)) }) }
        rule.until { doc.busy.value == null && pages.size == pictures.size }
        settle()
    }

    /** Until each page has been looked at. */
    private fun look() {
        rule.until { pages.none(doc.papers::isNew) }
        settle()
    }

    /** The screen shows what has changed. */
    private fun settle() {
        Snapshot.sendApplyNotifications()
        rule.waitForIdle()
    }

    private fun scan(vararg pictures: Bitmap) {
        add(*pictures)
        look()
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()

    /** Saves the scan in My files, with [meanwhile] while its PDF is made; the name of the folder it is in. */
    private fun keep(meanwhile: () -> Unit = {}): String? {
        val before = shown.size
        tap("Save")
        tap("In My files")
        meanwhile()
        rule.until(30) { shown.size > before && doc.busy.value == null && pages.isEmpty() }
        return library.tree[library.tree[shown.last()]!!.folder]?.name
    }

    @Test
    fun aScanOfCardsOrPassportsIsKeptWithTheOthers() {
        show()
        scan(MadeUpCards.card(), MadeUpCards.card(back = true))
        assertEquals("ID cards", keep())
        lines = listOf("P<UTOSAMPLE<<SARA<<<<<<<<<<<<<<<<<<<<<<<<<<<")
        scan(MadeUpCards.passport())
        assertEquals("Passports", keep())
    }

    @Test
    fun withOtherPagesOrAfterNoItIsADocument() {
        show()
        scan(letter(), MadeUpCards.card())
        assertEquals("Documents", keep())
        scan(MadeUpCards.card())
        tap("No")
        assertEquals("Documents", keep())
    }

    @Test
    fun aCardThatIsRecognisedWhileItIsSavedIsKeptThereToo() {
        val reader = doc.reader
        val reads = AtomicInteger()
        val hint = CountDownLatch(1)
        val pdf = CountDownLatch(1)
        // First to see what it is, then for the text in the PDF.
        doc.reader = TextReader { p, s ->
            (if (reads.getAndIncrement() == 0) hint else pdf).await(20, TimeUnit.SECONDS)
            reader.read(p, s)
        }
        show()
        add(MadeUpCards.card())
        rule.until { reads.get() == 1 }
        val folder = keep {
            rule.until { reads.get() == 2 }
            hint.countDown()
            look()
            pdf.countDown()
        }
        assertEquals("ID cards", folder)
    }

    @Test
    fun nothingOfAScanWithACardGoesToTheAiByItself() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        SmartNames.setOn(app, true)
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val online = ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, online)
        show()
        scan(letter(), MadeUpCards.card())
        keep()
        // That only says that its real size isn't wanted.
        scan(MadeUpCards.card())
        tap("No")
        keep()
        scan(letter())
        keep()
        fun begun() = shown.filter { WorkManager.getInstance(app).getWorkInfosForUniqueWork("printjet-insights-$it").get().isNotEmpty() }
        rule.until { begun().isNotEmpty() }
        assertEquals("the letter alone", listOf(shown.last()), begun())
    }
}
