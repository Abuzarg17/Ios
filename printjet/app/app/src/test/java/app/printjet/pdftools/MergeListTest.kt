package app.printjet.pdftools

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import app.printjet.screenRule
import app.printjet.ui.MergeList
import app.printjet.ui.PrintJetTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Changing the order of the files to merge. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class MergeListTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private var files by mutableStateOf(listOf("a", "b", "c").map { PdfFile(it, File(it), 1) })
    private val order get() = files.joinToString("") { it.name }

    @Before
    fun show() = rule.setContent {
        PrintJetTheme(darkTheme = false) {
            Column {
                MergeList(files, true, { f, by ->
                    val list = files.toMutableList()
                    val at = list.indexOf(f)
                    list.add(at + by, list.removeAt(at))
                    files = list
                }, { files = files - it })
            }
        }
    }

    private fun drag(name: String, rows: Float) {
        // Rows are 68 dp high, at 2 px per dp; in small steps, like a finger.
        rule.onNodeWithContentDescription("Move $name").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, rows * 68 * 2 / 20)) }
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun aFileIsDraggedPastTheOthersAndBack() {
        drag("a", 2.2f)
        assertEquals("bca", order)
        drag("a", -1.2f)
        assertEquals("bac", order)
        drag("b", -3f) // already first
        assertEquals("bac", order)
        drag("c", -0.2f) // not far enough
        assertEquals("bac", order)
    }

    @Test
    fun aScreenReaderMovesFilesWithoutDragging() {
        fun actions(name: String) = rule.onNodeWithContentDescription("Move $name").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Move down"), actions("a").map { it.label })
        assertEquals(listOf("Move up", "Move down"), actions("b").map { it.label })
        rule.runOnUiThread { actions("c").single().action() }
        rule.waitForIdle()
        assertEquals("acb", order)
    }
}
