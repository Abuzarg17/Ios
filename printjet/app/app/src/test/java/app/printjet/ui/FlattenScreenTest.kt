package app.printjet.ui

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.printjet.BentPages
import app.printjet.MadeUpPhotos
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.ScanPanel
import app.printjet.docscan.TextReader
import app.printjet.scan.Fix
import app.printjet.scan.PageText
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.until
import app.printjet.whileTaken
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Curved pages in the screens of Scan document. PRINTJET_SHOTS=<folder> keeps pictures of them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi")
class FlattenScreenTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val dir = Files.createTempDirectory("curves").toFile()
    private lateinit var doc: DocScanModel
    private var dark by mutableStateOf(false)
    private var letters by mutableFloatStateOf(1f)

    private val list get() = doc.pages.pages.value

    @Before
    fun setUp() {
        app.getSharedPreferences("printjet-docscan", 0).edit().clear().commit()
        File(app.noBackupFilesDir, "scans").deleteRecursively()
        doc = DocScanModel(app)
        doc.reader = TextReader { b, _ -> PageText(b.width, b.height, emptyList()) }
        val pose = BentPages.Pose("book", pitch = 18.0, yaw = 4.0, roll = 2.0, slope = BentPages.BOOK)
        val bent = BentPages.photo(BentPages.page(BentPages.Kind.TEXT), pose)
        doc.addPages(listOf(bent.picture, MadeUpPhotos.page()).mapIndexed { i, b -> Uri.fromFile(MadeUpPhotos.jpeg(b, File(dir, "$i.jpg"))) })
        rule.until { doc.busy.value == null && list.size == 2 }
        doc.pages.change(list[0].id) { it.copy(corners = bent.corners) }
        val host = ToolHost(back = {}, print = {}, open = { _, _ -> }, show = {})
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, letters)) {
                PrintJetTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        AdaptiveBox(Modifier.fillMaxSize()) { ProvideWindowLayout(it) { DocScanScreen(doc, host, onScanMore = {}) } }
                    }
                }
            }
        }
        ready()
    }

    private fun spinning() = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isNotEmpty()

    /** As in DocScanScreenTest: the screen is told of what other threads wrote. */
    private fun ready() {
        rule.until { Snapshot.sendApplyNotifications(); doc.busy.value == null && !spinning() }
        rule.waitForIdle()
    }

    private fun picture(name: String) {
        // The page is drawn anew in the background, while the one before still shows.
        if (System.getenv("PRINTJET_SHOTS") != null) repeat(3) { ready(); Thread.sleep(500) }
        ready()
        rule.shot("curves-$name")
    }

    private val switch get() = rule.onNodeWithText("Flatten curves")

    @Test
    fun cleanUpHasATileForCurves() {
        rule.runOnIdle { doc.panel = ScanPanel.CLEAN_UP }
        picture("a1-before")
        // Next to All: a small phone has no room for the last ones.
        val (curves, shadows) = listOf("Curves", "Shadows").map { rule.onNodeWithText(it).fetchSemanticsNode().positionInRoot.x }
        assertTrue("$curves $shadows", curves < shadows)
        rule.onNodeWithText("Curves").performScrollTo().assertIsOff().performClick()
        rule.until { list[0].unrolled != null }
        ready()
        rule.onNodeWithText("Curves").performScrollTo().assertIsOn()
        picture("a2-after")
        dark = true
        letters = 2f
        picture("a3-dark-large")
        rule.onNodeWithText("Curves").performScrollTo().performClick()
        rule.until { list[0].fixes.isEmpty() }
    }

    @Test
    fun whileItLooksItCanBeCancelled() {
        rule.runOnIdle { doc.panel = ScanPanel.CLEAN_UP }
        ready()
        rule.onNodeWithText("Curves").performScrollTo()
        val was = list
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { doc.cleanUp(list[0], Fix.CURVES) }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(100)
        assertEquals("not for a moment only", 0, rule.onAllNodes(hasText("Cancel")).fetchSemanticsNodes().size)
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("Looking at the page…").fetchSemanticsNode()
        rule.shot("curves-b1-looking")
        rule.onNodeWithText("Cancel").assertHeightIsAtLeast(40.dp).performClick()
        rule.mainClock.autoAdvance = true
        ready()
        assertEquals(was, list)
    }

    @Test
    fun cropHasASwitchAboveItsTools() {
        rule.onNodeWithText("Crop").performScrollTo().performClick()
        rule.until { doc.crop != null }
        ready()
        switch.assertIsOff().assertHeightIsAtLeast(48.dp).performClick()
        rule.until { doc.crop!!.changed }
        ready()
        switch.assertIsOn().assertIsEnabled()
        picture("c1-on")
        rule.onNodeWithContentDescription("Preview").performClick()
        picture("c2-preview")
        switch.assertIsNotEnabled()
        rule.onNodeWithContentDescription("Preview").performClick()
        ready()
        switch.performClick()
        rule.onNodeWithText("The page stays as curved as it is in the picture.").fetchSemanticsNode()
        dark = true
        letters = 2f
        picture("c3-off-dark-large")
        letters = 1f
        ready()
        switch.performClick()
        ready()
        rule.onNodeWithText("Done").performClick()
        rule.until { list[0].unrolled != null }
        assertNull(doc.crop)
        assertNull(list[1].flat)
        assertNotNull(list[0].corners)
    }

    @Test
    fun whileTheCropLooksTheOfferForAllPagesMakesRoom() {
        rule.onNodeWithText("Crop").performScrollTo().performClick()
        rule.until { doc.crop != null }
        ready()
        val crop = doc.crop!!
        switch.performClick()
        rule.until { crop.changed }
        ready()
        rule.onNodeWithText("Expand").performClick()
        rule.onNodeWithText("Apply to all").fetchSemanticsNode()
        Dispatchers.Default.whileTaken {
            rule.mainClock.autoAdvance = false
            // The frame is another one now, so its curves have to be found again.
            rule.runOnUiThread { doc.previewCrop(crop, crop.pages[0], true) }
            Snapshot.sendApplyNotifications()
            rule.mainClock.advanceTimeBy(700)
            rule.onNodeWithText("Looking for curved lines…").fetchSemanticsNode()
            rule.shot("curves-c4-looking")
            assertEquals(0, rule.onAllNodes(hasText("Apply to all")).fetchSemanticsNodes().size)
        }
        rule.mainClock.autoAdvance = true
        rule.until { crop.preview }
    }

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun innerScreenTurned() = onAFold("932x704")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun innerScreen() = onAFold("704x932")

    @Test
    @Config(qualifiers = "w740dp-h360dp-xhdpi")
    fun phoneTurned() = onAFold("740x360")

    private fun onAFold(name: String) {
        rule.runOnIdle { doc.panel = ScanPanel.CLEAN_UP }
        rule.onNodeWithText("Curves").performScrollTo().performClick()
        rule.until { list[0].unrolled != null }
        picture("$name-clean-up")
        rule.runOnIdle { doc.panel = null; doc.openCrop(list[0].id) }
        rule.until { doc.crop != null }
        ready()
        switch.performScrollToIfNeeded().assertIsOn()
        val frame = rule.onNodeWithContentDescription("Page 1 with the crop frame").fetchSemanticsNode().size
        assertTrue("$frame", frame.height > 200)
        picture("$name-crop")
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performScrollToIfNeeded() = also { runCatching { it.performScrollTo() } }
}
