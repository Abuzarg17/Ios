package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.printjet.screenRule
import app.printjet.shot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The tools' screens on a wide window (the inner screen of a Galaxy Z Fold): a phone-wide column in the middle. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class WideToolsTest {
    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun innerScreenTurned() = check(left = 146f, width = 640f, name = "tool-932x704")

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun innerScreen() = check(left = 32f, width = 640f, name = "tool-704x932")

    @Test
    @Config(qualifiers = "w411dp-h659dp-xhdpi")
    fun coverScreen() = check(left = 16f, width = 379f, name = "tool-411x659")

    /** With large text the summary goes above the buttons, but only if it doesn't fit beside them. */
    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun largeWordsGoAboveTheButtons() {
        var title by mutableStateOf("21.4 kB")
        var scale by mutableStateOf(2f)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                PrintJetTheme(darkTheme = false) {
                    Box { ToolFooter(title, "Not saved") { OutlinedButton(onClick = {}) { Icon(Icons.Outlined.Lock, contentDescription = null) }; Button(onClick = {}) { Text("Save") } } }
                }
            }
        }
        fun words() = rule.onNodeWithText(title).getUnclippedBoundsInRoot()
        fun save() = rule.onNodeWithText("Save").getUnclippedBoundsInRoot()
        assertTrue("beside them", words().bottom > save().top && words().right < save().left)
        rule.shot("bar-large-short")
        title = "A document with a long name"
        rule.waitForIdle()
        assertTrue("above them", words().bottom <= save().top)
        assertEquals(16f, words().left.value, 1f)
        rule.shot("bar-large-long")
        scale = 1f
        rule.waitForIdle()
        assertTrue("beside them, cut to one line", words().bottom > save().top && words().right < save().left)
    }

    private fun check(left: Float, width: Float, name: String) {
        rule.setContent {
            PrintJetTheme(darkTheme = false) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    ToolScaffold("Protect", onBack = {}) {
                        ToolBody(Modifier.weight(1f)) {
                            Panel(Modifier.testTag("card")) {
                                Row2("Report", "3 pages", leading = { IconBadge(Icons.Outlined.Lock) })
                                Box(Modifier.fillMaxWidth().height(80.dp))
                            }
                        }
                        ToolFooter("Ready", "New file has no password") { Button(onClick = {}) { Text("Save") } }
                    }
                }
            }
        }
        rule.waitForIdle()
        val card = rule.onNodeWithTag("card").getUnclippedBoundsInRoot()
        assertEquals(left, card.left.value, 1f)
        assertEquals(width, (card.right - card.left).value, 1f)
        // The bar at the bottom lines up with the column.
        val words = rule.onNodeWithText("Ready").getUnclippedBoundsInRoot()
        val save = rule.onNodeWithText("Save").getUnclippedBoundsInRoot()
        assertEquals(left + width, save.right.value, 1f)
        assertEquals(true, words.left.value >= left - 1f)
        rule.shot(name)
    }
}
