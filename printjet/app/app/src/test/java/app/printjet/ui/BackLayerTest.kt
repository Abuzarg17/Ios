package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printjet.screenRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackLayerTest {
    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val heard = mutableListOf<String>()

    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** As after a restart: all screens there at once, the folder's Back added last (its size is measured first). */
    @Test
    fun backGoesToTheScreenOnTopAndThenToWhatWasUnderIt() {
        var tool by mutableStateOf(true)
        var step by mutableStateOf(2)
        rule.setContent {
            BackHandler { heard += "app" }
            BackLayer(covered = tool) {
                BoxWithConstraints { BackHandler { heard += "folder" } }
            }
            if (tool) BackLayer(covered = false) {
                BackHandler { heard += "tool"; tool = false }
                BoxWithConstraints { BackHandler(enabled = step == 2) { heard += "step"; step = 1 } }
            }
        }
        rule.waitForIdle()
        repeat(3) { back() }
        assertEquals(listOf("step", "tool", "folder"), heard)
    }

    @Test
    fun aScreenHearsBackAgainInTheSameOrderOnceItIsUncovered() {
        var covered by mutableStateOf(false)
        var inner by mutableStateOf(true)
        rule.setContent {
            BackHandler { heard += "app" }
            BackLayer(covered) {
                BackHandler { heard += "outer" }
                BoxWithConstraints { BackHandler(enabled = inner) { heard += "inner"; inner = false } }
            }
        }
        rule.runOnIdle { covered = true }
        rule.waitForIdle()
        back()
        rule.runOnIdle { covered = false }
        rule.waitForIdle()
        repeat(2) { back() }
        assertEquals(listOf("app", "inner", "outer"), heard)
    }
}
