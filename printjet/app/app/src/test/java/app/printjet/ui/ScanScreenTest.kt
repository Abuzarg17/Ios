package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.AppModel
import app.printjet.MadeUpPhotos
import app.printjet.PrintJobs
import app.printjet.files.Library
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanModel
import app.printjet.scan.ScannerState
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import app.printjet.whileTaken
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pages of a printer scan: saved, printed and deleted. PRINTJET_SHOTS=<folder> keeps pictures of them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class ScanScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var scan: ScanModel
    private var there by mutableStateOf(true)
    private var shown: String? = null

    private val list get() = scan.pages.pages.value

    @Before
    fun setUp() {
        PrintJobs.reset()
        for (p in listOf("printjet-store", "printjet-scan")) app.getSharedPreferences(p, 0).edit().clear().commit()
        File(app.noBackupFilesDir, "scans").deleteRecursively()
        scan = ViewModelProvider(rule.activity)[ScanModel::class.java]
        scan.setDemo(true)
    }

    private fun start(pages: Int) {
        repeat(pages) { ScanImaging.addPicture(scan.pages, MadeUpPhotos.jpeg(MadeUpPhotos.page(), scan.pages.newFile()), 150) }
        val model = AppModel(app)
        val host = ToolHost(back = {}, print = {}, show = { shown = it })
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                if (there) ScanScreen(model, scan, startInCopy = false, onBack = {}, onPrinters = {}, onPrintFile = {}, host = host)
            }
        }
        rule.until { scan.state.value is ScannerState.Ready }
        rule.waitForIdle()
    }

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun icon(name: String) = rule.onNodeWithContentDescription(name).performClick()
    private fun page(n: Int) = rule.onNodeWithContentDescription("Page $n").performScrollTo().performClick()

    @Test
    fun whileItIsSavedNoPageComesOrGoes() {
        start(2)
        rule.onNodeWithText("Scan more").assertIsEnabled()
        val library = Library.of(app)
        val other = runBlocking { library.add(File(app.cacheDir, "Notes.txt").apply { writeText("Notes") }) }
        // My files are at work on something else.
        val busy = CountDownLatch(1)
        val done = CountDownLatch(1)
        CoroutineScope(Dispatchers.IO).launch { library.update(other.id) { busy.countDown(); done.await(); it } }
        try {
            assertTrue(busy.await(15, TimeUnit.SECONDS))
            icon("More")
            tap("Save in My files")
            rule.waitForIdle()
            for (button in listOf("Print", "Scan more")) rule.onNodeWithText(button).assertIsNotEnabled()
            page(1)
            rule.onNodeWithText("Page 1 of 2").assertDoesNotExist()
            icon("More")
            rule.onNodeWithText("Remove all pages").assertIsNotEnabled()
            rule.shot("scan-saving")
            assertNull(shown)
        } finally {
            done.countDown()
        }
        rule.until { shown != null && list.isEmpty() }
        val kept = library.tree[shown!!]!!
        assertEquals(2, kept.pages)
        assertTrue("with its pages", kept.scanned)
    }

    @Test
    fun whoeverLeavesHearsNoMoreOfTheFile() {
        start(1)
        for (use in listOf({ tap("Print") }, { icon("Share") })) {
            // The file isn't begun before the screen is gone.
            Dispatchers.IO.whileTaken {
                use()
                there = false
                rule.waitForIdle()
            }
            // Now it has been given up.
            Dispatchers.IO.whileTaken {}
            rule.waitForIdle()
            assertNull(scan.message.value)
            there = true
            rule.waitForIdle()
        }
        assertEquals("the page is still there", 1, list.size)
    }

    @Test
    fun deletingAsksFirst() {
        start(3)
        val ids = list.map { it.id }
        page(2)
        tap("Delete")
        rule.onNodeWithText("Delete page?").assertExists()
        rule.shot("scan-delete")
        tap("Cancel")
        rule.onNodeWithText("Page 2 of 3").assertExists()
        tap("Delete")
        rule.onAllNodesWithText("Delete").onLast().performClick()
        rule.until { list.map { it.id } == listOf(ids[0], ids[2]) }
        rule.waitForIdle()
        rule.onNodeWithText("Delete").assertDoesNotExist()

        icon("More")
        tap("Remove all pages")
        rule.shot("scan-remove-all")
        tap("Cancel")
        assertEquals(2, list.size)
        icon("More")
        tap("Remove all pages")
        tap("Remove")
        rule.until { list.isEmpty() }
    }
}
