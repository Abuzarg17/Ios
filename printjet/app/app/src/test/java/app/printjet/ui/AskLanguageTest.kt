package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.printjet.ai.AskModel
import app.printjet.ai.FakeClaude
import app.printjet.screenRule
import app.printjet.until
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Translate asks for the language. In a class of its own, without a graphics mode or a screen size:
 * with those of AskScreenTest a text field in a dialog never comes to rest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AskLanguageTest {

    @get:Rule(order = 0)
    val ai = FakeClaude.Rule()

    @get:Rule(order = 1)
    val rule = screenRule<ComponentActivity>()

    @Test
    fun translatingAsksForTheLanguage() {
        ai.answers += listOf("Hello", "{}", "Hallo", "{}")
        val model = AskModel(ApplicationProvider.getApplicationContext<Application>())
        rule.setContent {
            PrintJetTheme(darkTheme = false) { Surface(color = MaterialTheme.colorScheme.background) { AskScreen(model, ToolHost(back = {}, print = {})) } }
        }
        rule.runOnUiThread {
            model.startWithoutDocument()
            model.ask("Hello")
        }
        rule.until { model.turns.value.size == 2 && model.writing.value == null }
        rule.onNodeWithText("Translate").performClick()
        rule.onNodeWithText("Translate into").assertExists()
        rule.onNodeWithText("German").performScrollTo().performClick()
        rule.until { model.turns.value.size == 4 && model.writing.value == null }
        assertEquals("Translate this into German. Give only the translation.", model.turns.value[2].text)
    }
}
