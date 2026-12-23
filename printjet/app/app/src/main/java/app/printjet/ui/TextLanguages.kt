package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.ai.Claude
import app.printjet.text.Language
import app.printjet.text.Languages
import kotlinx.coroutines.delay

/** The languages to look for: the tick at the top takes the choice, Back forgets it. */
@Composable
fun TextLanguages(before: Languages, onChoose: (Languages) -> Unit, onBack: () -> Unit) {
    var names by rememberSaveable { mutableStateOf(before.chosen.map { it.name }) }
    val chosen = Languages(names.map(Language::valueOf).toSet())
    var note by rememberSaveable { mutableStateOf<String?>(null) }
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(note, names) {
        // A moment later, so that the ticks are seen to change first.
        if (note != null) delay(200)
        shown = note
    }
    BackHandler(onBack = onBack)
    ToolScaffold("Languages to detect", onBack, actions = {
        IconButton(onClick = { onChoose(chosen) }) { Icon(Icons.Outlined.Check, contentDescription = "Use these languages") }
    }) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            items(Language.entries, key = { it.name }) { l ->
                val can = !l.needsAi || Claude.available
                Row(
                    Modifier.centredColumn()
                        .toggleable(l in chosen.chosen, enabled = can, role = Role.Checkbox) {
                            val (now, why) = chosen.tick(l)
                            names = now.chosen.map { it.name }
                            note = why
                        }
                        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp).alpha(if (can) 1f else 0.5f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(l.label, style = MaterialTheme.typography.bodyLarge)
                        val more = listOfNotNull(l.english.ifEmpty { null }, if (!l.needsAi) null else if (can) "read by Claude, pages are sent" else "not available in this version")
                        if (more.isNotEmpty()) Text(more.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Checkbox(l in chosen.chosen, onCheckedChange = null, enabled = can)
                }
            }
        }
        shown?.let { Note(it) }
    }
}

@Composable
private fun ColumnScope.Note(text: String) = Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
    Text(text, Modifier.centredColumn().navigationBarsPadding().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
}
