package app.printjet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.printjet.markup.Template
import app.printjet.markup.Templates

/** What is open over the text field: the names to choose from, or the screen to change them. */
private enum class OverTemplates { NAMES, ALL }

/**
 * An icon for any text field: it offers the saved texts (name, address and so on), and gives the
 * one that is tapped to [onText]. For where it goes, see TextFieldValue.with.
 */
@Composable
fun TemplateButton(enabled: Boolean = true, onText: (String) -> Unit) {
    val context = LocalContext.current
    val templates = remember { Templates(context) }
    var over by remember { mutableStateOf<OverTemplates?>(null) }
    var filling by remember { mutableStateOf<Template?>(null) }
    IconButton(onClick = { over = OverTemplates.NAMES }, enabled = enabled) { Icon(Icons.Outlined.Bookmarks, contentDescription = "Saved texts") }
    when (over) {
        OverTemplates.NAMES -> PrintJetSheet({ over = null }) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Saved texts", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = { over = OverTemplates.ALL }) { Icon(Icons.Outlined.Add, contentDescription = "Change saved texts") }
                IconButton(onClick = { over = null }) { Icon(Icons.Outlined.Close, contentDescription = "Close") }
            }
            ToolBody {
                Panel {
                    templates.all.forEachIndexed { i, t ->
                        if (i > 0) RowDivider()
                        // Nothing to put in yet: it is asked for.
                        Row2(t.name, t.value.ifBlank { "Empty. Tap to fill it in." }, onClick = { if (t.value.isBlank()) filling = t else { over = null; onText(t.value) } })
                    }
                }
            }
        }
        OverTemplates.ALL -> Dialog({ over = OverTemplates.NAMES }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(color = MaterialTheme.colorScheme.background) { TemplatesScreen(templates) { over = OverTemplates.NAMES } }
        }
        null -> Unit
    }
    filling?.let { t ->
        FieldDialog(t, { filling = null }) { name, value ->
            templates.save(t, name, value)
            filling = null
            if (value.isNotBlank()) { over = null; onText(value) }
        }
    }
}

/** The saved texts in their two groups: a tap changes one, the pencil lets the user's own be deleted. */
@Composable
fun TemplatesScreen(templates: Templates, onBack: () -> Unit) {
    var editing by remember { mutableStateOf<Template?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val (general, own) = templates.all.partition { it.general }

    @Composable
    fun group(title: String, list: List<Template>) {
        SectionHeader(title)
        Panel {
            list.forEachIndexed { i, t ->
                if (i > 0) RowDivider()
                Row2(t.name, t.value.ifBlank { "Empty" }, onClick = { editing = t }, trailing = if (!deleting || t.general) null else {
                    { IconButton(onClick = { templates.delete(t) }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete ${t.name}") } }
                })
            }
        }
    }

    Column(Modifier.statusBarsPadding()) {
        ToolScaffold("Saved texts", onBack, actions = {
            if (own.isNotEmpty()) IconToggleButton(deleting, { deleting = it }) { Icon(Icons.Outlined.Edit, contentDescription = "Delete saved texts") }
        }) {
            ToolBody(Modifier.weight(1f)) {
                group("General", general)
                if (own.isNotEmpty()) group("Your own", own)
            }
            Button(onClick = { adding = true }, Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) { Text("Add a text") }
        }
    }
    if (adding) FieldDialog(null, { adding = false }) { name, value -> templates.save(null, name, value); adding = false }
    editing?.let { t -> FieldDialog(t, { editing = null }) { name, value -> templates.save(t, name, value); editing = null } }
}

@Composable
private fun FieldDialog(old: Template?, onDismiss: () -> Unit, onSave: (name: String, value: String) -> Unit) {
    var name by remember { mutableStateOf(old?.name.orEmpty()) }
    var value by remember { mutableStateOf(old?.value.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (old == null) "New text" else old.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (old?.general != true) OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value, { value = it }, label = { Text("Text") }, maxLines = 5, textStyle = LocalTextStyle.current.asWritten, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, value) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
