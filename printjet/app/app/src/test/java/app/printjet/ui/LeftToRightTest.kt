package app.printjet.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Dialog
import app.printjet.screenRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** PrintJet speaks English only, so on a phone in Arabic or Hebrew its screens aren't mirrored (supportsRtl in the manifest). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ar-rEG")
class LeftToRightTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    @Test
    fun aPhoneInArabicMirrorsNothing() {
        val seen = mutableMapOf<String, LayoutDirection>()
        rule.setContent {
            seen["screen"] = LocalLayoutDirection.current
            Dialog({}) {
                seen["dialog"] = LocalLayoutDirection.current
                Text("Rename")
            }
        }
        rule.waitForIdle()
        assertEquals(View.LAYOUT_DIRECTION_RTL, rule.activity.resources.configuration.layoutDirection)
        assertEquals(mapOf("screen" to LayoutDirection.Ltr, "dialog" to LayoutDirection.Ltr), seen)
    }
}
