package app.printjet.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.printjet.measure.Known
import app.printjet.screenRule
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The dialog for a size of one's own. In a class of its own, without a graphics mode or a screen
 * size: with those of MeasureScreenTest a text field in a dialog never comes to rest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeasureSizeTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val usual = Locale.getDefault()

    @After
    fun back() = Locale.setDefault(usual)

    private fun show(language: String, before: Known?): List<Known> {
        Locale.setDefault(Locale.forLanguageTag(language))
        val used = mutableListOf<Known>()
        rule.setContent { PrintJetTheme(darkTheme = false) { OwnSizeDialog(before, {}) { used += it } } }
        rule.waitForIdle()
        return used
    }

    @Test
    fun twoSidesAreTyped() {
        val used = show("de-DE", null)
        val use = rule.onNodeWithText("Use")
        val fields = rule.onAllNodes(hasSetTextAction())
        use.assertIsNotEnabled()
        fields[0].performTextReplacement("12,5")
        use.assertIsNotEnabled()
        fields[1].performTextReplacement("0")
        use.assertIsNotEnabled()
        fields[1].performTextReplacement("8")
        use.assertIsEnabled().performClick()
        assertEquals(listOf(Known.own(0.08, 0.125)), used)
    }

    @Test
    fun theSizeFromBeforeCanBeUsedInALanguageWithItsOwnDigits() {
        val used = show("ar-EG-u-nu-arab", Known.own(0.08, 0.215))
        rule.onNodeWithText("\u0662\u0661\u066B\u0665").assertExists()
        rule.onNodeWithText("Use").assertIsEnabled().performClick()
        assertEquals(listOf(Known.own(0.08, 0.215)), used)
    }
}
