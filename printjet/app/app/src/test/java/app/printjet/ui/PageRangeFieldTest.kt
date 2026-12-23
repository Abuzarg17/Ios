package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import app.printjet.screenRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PageRangeFieldTest {
    @get:Rule
    val rule = screenRule<ComponentActivity>()

    /** On a slow phone "COPY" once became "CO": the field showed only what had come back from the model. */
    @Test
    fun nothingTypedIsLostWhileTheModelIsStillBehind() {
        val heard = mutableListOf<String>()
        rule.setContent { PrintJetTheme(darkTheme = false) { PageRangeField(range = "", count = 9) { heard += it } } }
        for (letter in listOf("2", "-", "5")) {
            rule.onNode(hasSetTextAction()).performTextInput(letter)
            rule.waitForIdle()
        }
        rule.onNode(hasSetTextAction()).assertTextContains("2-5")
        assertEquals(listOf("2", "2-", "2-5"), heard)
    }
}
