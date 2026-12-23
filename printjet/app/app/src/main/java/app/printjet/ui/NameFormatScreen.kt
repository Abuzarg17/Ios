package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.printjet.ai.Claude
import app.printjet.ai.SmartNames
import app.printjet.files.DocNames
import app.printjet.files.NameBuilder
import app.printjet.files.NamePart
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale

/** A part with a number of its own, so that a row stays the same one while it moves. */
private data class PartRow(val id: Int, val part: NamePart)

/** Settings → Document names. Every change is kept at once; there is nothing to save. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NameFormatScreen(onBack: () -> Unit) = OverScreen("Document names", onBack) {
    // All of it is in here: only the screen's own window knows which field has the keyboard.
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var rows by remember { mutableStateOf(DocNames.format(context).mapIndexed(::PartRow)) }
    var next by remember { mutableIntStateOf(rows.size) }
    var typing by remember { mutableStateOf<Int?>(null) }
    var smart by remember { mutableStateOf(SmartNames.isOn(context)) }
    val parts = rows.map { it.part }

    fun set(new: List<PartRow>) {
        rows = new
        DocNames.setFormat(context, new.map { it.part })
    }

    fun tap(type: NamePart.Type, pattern: String) {
        focus.clearFocus()
        // Empty words go first: they may be what is in the way of a third part.
        val kept = rows.filter { it.part.value.isNotBlank() }
        val new = NameBuilder.tap(kept.map { it.part }, type, pattern)
        val at = kept.indexOfFirst { it.part.type == type }
        set(
            when {
                new.size > kept.size -> kept + PartRow(next++, new.last())
                new.size < kept.size -> kept - kept[at]
                else -> kept.mapIndexed { i, r -> r.copy(part = new[i]) }
            }
        )
    }

    ToolBody {
        if (Claude.available) Panel {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).selectableGroup()) {
                RadioLine("By AI", "Names each new scan after what it says. The first 1,000 letters of its text are sent to Anthropic each time, without asking.", smart) {
                    smart = true
                    SmartNames.setOn(context, true)
                }
                RadioLine("In your own format", "Nothing is sent.", !smart) {
                    smart = false
                    SmartNames.setOn(context, false)
                }
            }
        }
        if (!Claude.available || !smart) {
            Panel {
                val used = parts.filter { it.value.isNotBlank() }.ifEmpty { DocNames.usual }
                Row2("Your next document", DocNames.name(used, Date(), DocNames.number(context, used)))
            }
            SectionHeader("Parts of the name") {
                TextButton(
                    onClick = { val id = next++; typing = id; set(rows + PartRow(id, NamePart(NamePart.Type.TEXT, ""))) },
                    enabled = rows.size < DocNames.MOST_PARTS && rows.none { it.part.value.isBlank() }
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Add words", Modifier.padding(start = 6.dp))
                }
            }
            if (rows.isNotEmpty()) PartList(
                rows, typing,
                onTyped = { r, text -> set(rows.map { if (it.id == r.id) r.copy(part = r.part.copy(value = NameBuilder.typed(r.part.value, text))) else it }) },
                onLeft = { r -> typing = null; if (rows.any { it.id == r.id && it.part.value.isBlank() }) set(rows.filter { it.id != r.id }) },
                onMove = { r, by -> val at = rows.indexOfFirst { it.id == r.id }; if (at + by in rows.indices) set(rows.toMutableList().apply { add(at + by, removeAt(at)) }) },
                onRemove = { r -> set(rows.filter { it.id != r.id }) }
            )
            Hint("Up to 3 parts, with 20 letters of your own words in each. “Doc N” counts the documents of the day.")
            val full = parts.count { it.value.isNotBlank() } >= DocNames.MOST_PARTS
            for ((type, patterns) in listOf(NamePart.Type.DATE to DocNames.dates, NamePart.Type.TIME to DocNames.times)) {
                val now = parts.firstOrNull { it.type == type }?.value
                SectionHeader(if (type == NamePart.Type.DATE) "Date" else "Time")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    patterns.forEach { p ->
                        FilterChip(selected = p == now, onClick = { tap(type, p) }, enabled = now != null || !full, label = { Text(example(p)) })
                    }
                }
            }
        }
    }
}

/** A day and time that show what is the day and what the month: 22 March of this year, 16:33. */
private fun example(pattern: String): String =
    SimpleDateFormat(pattern, Locale.getDefault()).format(GregorianCalendar(Calendar.getInstance().get(Calendar.YEAR), Calendar.MARCH, 22, 16, 33).time)

/** The parts in their order; dragged by the handle, or moved with a screen reader. */
@Composable
private fun PartList(
    rows: List<PartRow>, typing: Int?, onTyped: (PartRow, String) -> Unit, onLeft: (PartRow) -> Unit, onMove: (PartRow, Int) -> Unit, onRemove: (PartRow) -> Unit
) {
    var dragged by remember { mutableStateOf<Int?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val heights = remember { mutableMapOf<Int, Int>() }
    val now by rememberUpdatedState(rows)
    val move by rememberUpdatedState(onMove)
    Panel {
        rows.forEachIndexed { i, r ->
            key(r.id) {
                val held = dragged == r.id
                val name = if (r.part.type == NamePart.Type.TEXT) r.part.value.ifEmpty { "words" } else example(r.part.value)
                Column(
                    Modifier
                        .zIndex(if (held) 1f else 0f)
                        .graphicsLayer { translationY = if (held) offset else 0f }
                        .background(if (held) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                        .onSizeChanged { heights[r.id] = it.height }
                ) {
                    if (i > 0) RowDivider()
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (r.part.type == NamePart.Type.TEXT) Words(r, typing == r.id, { onTyped(r, it) }, { onLeft(r) }, Modifier.weight(1f))
                        else Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.bodyLarge)
                            Text(if (r.part.type == NamePart.Type.DATE) "Date" else "Time", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { onRemove(r) }) { Icon(Icons.Outlined.Close, contentDescription = "Remove $name") }
                        Box(
                            Modifier
                                .size(48.dp)
                                .semantics {
                                    contentDescription = "Move $name"
                                    customActions = listOfNotNull(
                                        if (i > 0) CustomAccessibilityAction("Move up") { onMove(r, -1); true } else null,
                                        if (i < rows.lastIndex) CustomAccessibilityAction("Move down") { onMove(r, 1); true } else null
                                    )
                                }
                                .pointerInput(r.id) {
                                    detectDragGestures(
                                        onDragStart = { dragged = r.id; offset = 0f },
                                        onDragEnd = { dragged = null },
                                        onDragCancel = { dragged = null }
                                    ) { change, by ->
                                        change.consume()
                                        offset += by.y
                                        // Past half of the next row: change places, and stay under the finger.
                                        val at = now.indexOfFirst { it.id == r.id }
                                        val step = if (offset > 0) 1 else -1
                                        val height = now.getOrNull(at + step)?.let { heights[it.id] }
                                        if (height != null && offset * step > height / 2f) {
                                            move(now[at], step)
                                            offset -= step * height
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Outlined.DragHandle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Words(row: PartRow, new: Boolean, onTyped: (String) -> Unit, onLeft: () -> Unit, modifier: Modifier) {
    val focus = remember { FocusRequester() }
    var had by remember { mutableStateOf(false) }
    OutlinedTextField(
        row.part.value, onTyped,
        modifier.focusRequester(focus).onFocusChanged { if (had && !it.isFocused) onLeft(); had = it.isFocused },
        placeholder = { Text("Your words") },
        singleLine = true
    )
    if (new) LaunchedEffect(Unit) { focus.requestFocus() }
}
