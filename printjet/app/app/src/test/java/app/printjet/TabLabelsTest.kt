package app.printjet

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import app.printjet.ui.PrintJetTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The tab bar's names stay whole: with the phone's text at 200 % none breaks over two lines
 * ("Printer" and "s"), on a 411 dp wide phone or a narrow 360 dp one; they shrink together
 * just enough and stay large. At normal size they're Material's 12 sp, as before.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class TabLabelsTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun clean() {
        app.getSharedPreferences("printjet-store", 0).edit().clear().commit()
        AppearanceStore.clear(app)
        PrintJobs.reset()
    }

    @After
    fun forget() = AppearanceStore.clear(app)

    /** Each tab's name as laid out in the bar. */
    private fun labels(): Map<Tab, TextLayoutResult> {
        val model = AppModel(app).also { it.setDemo(true) }
        rule.setContent { PrintJetTheme(darkTheme = false) { PrintJetApp(model, checkUpdates = false) } }
        rule.waitForIdle()
        val inTheBar = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        return Tab.entries.associateWith { tab ->
            val laidOut = mutableListOf<TextLayoutResult>()
            rule.onNode(hasText(tab.label) and inTheBar, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(laidOut) }
            laidOut.single()
        }
    }

    /** How wide the name's first line is drawn; wider than the label means it's cut off. */
    private fun TextLayoutResult.lineWidth() = getLineRight(0) - getLineLeft(0)

    private fun assertWhole(labels: Map<Tab, TextLayoutResult>) {
        val broken = labels.filterValues { it.lineCount != 1 || it.lineWidth() > it.size.width + 0.5f }.map { (tab, layout) ->
            "${tab.label}: ${layout.lineCount} lines, the first ${layout.lineWidth()} px wide, in ${layout.size} " +
                "of ${layout.layoutInput.constraints}"
        }
        assertEquals("names on two lines or cut off", emptyList<String>(), broken)
        // One size for all, give or take the pixel by which the bar's rounding can make one tab wider.
        val sizes = labels.values.map { it.layoutInput.style.fontSize.value }
        assertTrue("one size for all: $sizes", sizes.max() / sizes.min() < 1.01f)
    }

    /**
     * Larger than Material's 12 sp at normal size, and as large as five tabs allow: the widest
     * name fills its tab.
     */
    private fun assertAsLargeAsFits(labels: Map<Tab, TextLayoutResult>) {
        val input = labels.getValue(Tab.PRINTERS).layoutInput
        val scale = with(input.density) { input.style.fontSize.toPx() } / (12 * input.density.density)
        assertTrue("larger than at normal size: $scale", scale > 1.1f)
        val filled = labels.values.maxOf { it.lineWidth() / it.layoutInput.constraints.maxWidth }
        assertTrue("the widest name fills its tab: $filled", scale > 1.9f || filled > 0.9f)
    }

    @Test
    fun normalTextIsMaterialsSize() {
        val labels = labels()
        assertWhole(labels)
        for ((tab, layout) in labels) assertEquals(tab.label, 12.sp, layout.layoutInput.style.fontSize)
    }

    @Test
    @Config(fontScale = 2f)
    fun at200PercentNoNameBreaks() {
        val labels = labels()
        assertWhole(labels)
        assertAsLargeAsFits(labels)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xxhdpi", fontScale = 2f)
    fun at200PercentNoNameBreaksOnANarrowPhone() {
        val labels = labels()
        assertWhole(labels)
        assertAsLargeAsFits(labels)
    }
}
