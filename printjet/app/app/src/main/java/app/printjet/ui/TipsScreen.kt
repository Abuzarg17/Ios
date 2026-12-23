package app.printjet.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Highlight
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** What is good to know about a tool: a line, a drawing of the way there in [steps], and the tool to start. */
enum class Tip(val title: String, val text: String, val section: Section, val action: Action, vararg val steps: ImageVector) {
    ID_CARD(
        "Both sides on one page", "Take the front, then the back. They come out in their real size, ready to print.",
        Section.SCAN, Action.Whole(Tool.ID_CARD), Icons.Outlined.PhotoCamera, Icons.Outlined.Badge, Icons.Outlined.Description
    ),
    COUNT(
        "Count without losing track", "Photograph screws, pills or boxes from above. Each one gets a mark you can correct.",
        Section.SCAN, Action.Whole(Tool.COUNT), Icons.Outlined.PhotoCamera, Icons.Outlined.TouchApp, Icons.Outlined.Numbers
    ),
    MATH(
        "See how it is solved", "Photograph one exercise at a time, close up. You get the result and the way to it.",
        Section.SCAN, Action.Whole(Tool.MATH), Icons.Outlined.PhotoCamera, Icons.Outlined.Calculate, Icons.Outlined.Functions
    ),
    ADD_TEXT(
        "Fill in any paper form", "Scan the form, tap where the answer belongs and type. No pen, no second try.",
        Section.EDIT, Action.Part(Shortcut.ADD_TEXT), Icons.Outlined.Description, Icons.Outlined.TouchApp, Icons.Outlined.Title
    ),
    MARK_UP(
        "Point at what matters", "Draw or highlight on the page with your finger, then share it with your marks.",
        Section.EDIT, Action.Part(Shortcut.MARK_UP), Icons.Outlined.Description, Icons.Outlined.Highlight, Icons.Outlined.Share
    ),
    GET_TEXT(
        "Don't type it again", "PrintJet reads the words on a photo or a scan. Copy them, or correct them first.",
        Section.EDIT, Action.Whole(Tool.TEXT), Icons.Outlined.PhotoCamera, Icons.Outlined.TextFields, Icons.Outlined.ContentCopy
    ),
    SIGN_BY_HAND(
        "Sign with your finger", "Draw your signature once. After that it is one tap away for every document.",
        Section.EDIT, Action.Whole(Tool.SIGN), Icons.Outlined.Gesture, Icons.Outlined.TouchApp, Icons.AutoMirrored.Outlined.Article
    ),
    SIGN_BY_PHOTO(
        "Use your signature on paper", "Sign a white sheet and photograph it. PrintJet takes away the paper and keeps the ink.",
        Section.EDIT, Action.Whole(Tool.SIGN), Icons.Outlined.Edit, Icons.Outlined.PhotoCamera, Icons.Outlined.Draw
    ),
    HIDE(
        "Share without the private part", "Draw over account numbers or addresses. They are covered in the copy you send.",
        Section.EDIT, Action.Part(Shortcut.HIDE), Icons.Outlined.SelectAll, Icons.Outlined.VisibilityOff, Icons.Outlined.Share
    )
}

/** Which tips are shown: all until they are closed one by one, or hidden together; "Show tips" brings all back. */
@Stable
class Tips(context: Context) {
    private val prefs = context.getSharedPreferences("printjet-tips", Context.MODE_PRIVATE)
    private var closed by mutableStateOf(prefs.getStringSet("closed", null).orEmpty().toSet())

    /** Those whose tool this build and this phone have. */
    private val here = Section.here(context).flatMap { it.actions(context) }.let { actions -> Tip.entries.filter { it.action in actions } }

    /** The open tips, those of [section] first. */
    fun of(section: Section): List<Tip> = here.filter { it.name !in closed }.sortedBy { it.section != section }

    val anyOpen: Boolean get() = here.any { it.name !in closed }

    fun close(tip: Tip) = set(closed + tip.name)

    fun show(all: Boolean) = set(if (all) emptySet() else Tip.entries.map { it.name }.toSet())

    private fun set(names: Set<String>) {
        closed = names
        prefs.edit().putStringSet("closed", names).apply()
    }
}

/** One of [tips] at a time, with a way to the next. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TipCard(tips: List<Tip>, onClose: (Tip) -> Unit, onStart: (Action) -> Unit) {
    var at by rememberSaveable { mutableStateOf(0) }
    val tip = tips[at % tips.size]
    Panel {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer).padding(start = 16.dp, top = 10.dp, end = 4.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            tip.steps.forEachIndexed { i, icon ->
                if (i > 0) Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(16.dp))
                IconBadge(icon, size = 44.dp, container = MaterialTheme.colorScheme.surfaceContainerLow, content = MaterialTheme.colorScheme.primary)
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = { onClose(tip) }) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close tip", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)) {
            Text(tip.title, style = MaterialTheme.typography.titleMedium)
            // Room for three lines, so that the list below doesn't jump from tip to tip.
            Text(tip.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, minLines = 3, modifier = Modifier.padding(top = 4.dp))
            FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                FilledTonalButton(onClick = { onStart(tip.action) }) { Text(tip.action.title) }
                if (tips.size > 1) TextButton(onClick = { at = (at + 1) % tips.size }) { Text("Next tip") }
            }
        }
    }
}
