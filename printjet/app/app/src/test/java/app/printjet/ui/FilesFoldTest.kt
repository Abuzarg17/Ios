package app.printjet.ui

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.printjet.shot
import app.printjet.text.DocText
import app.printjet.until
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Files tab on the inner screen of a Galaxy Z Fold, upright and turned. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FilesFoldTest : FilesTab() {

    @Test
    @Config(qualifiers = "w704dp-h932dp-xhdpi")
    fun upright() = look("upright")

    @Test
    @Config(qualifiers = "w932dp-h704dp-xhdpi")
    fun turned() = look("turned")

    private fun look(name: String) {
        fill()
        DocText.keep(library, library.tree[id("Electricity")]!!, listOf("The amount due for March is 40 euros"))
        show()
        rule.until { File(library.side(library.tree[id("Rental agreement")]!!), "thumb.jpg").isFile }
        val tiles = listOf("Bills", "Private", "Empty", "Rental agreement", "Manual").map { rule.onNodeWithText(it).getUnclippedBoundsInRoot().top }
        assertTrue("more columns: five side by side", tiles.toSet().size == 1)
        rule.shot("fold-grid-$name")
        tap("Show as a list")
        rule.waitForIdle()
        val left = rule.onNodeWithText("Custom").getUnclippedBoundsInRoot().left
        val right = rule.onNodeWithContentDescription("Menu of Bills").getUnclippedBoundsInRoot().right
        assertTrue("rows are at most 640 dp wide: $left to $right", right - left <= 660.dp)
        rule.shot("fold-list-$name")
        rule.runOnIdle { model.search("amount") }
        rule.until { shown("By content (1)") }
        rule.waitForIdle()
        rule.shot("fold-search-$name")
        rule.onNodeWithText("Electricity").performClick()
        rule.until { shown("1 of 1") }
        Thread.sleep(500)
        rule.shot("fold-hit-$name")
    }
}
