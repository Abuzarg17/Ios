package app.printjet.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.printjet.StartScreen
import app.printjet.ai.Claude
import app.printjet.ai.DocDates
import app.printjet.ai.SmartNames
import app.printjet.camera.CameraChoice
import app.printjet.files.DocNames
import app.printjet.files.FilePrefs
import app.printjet.files.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Settings: which screen PrintJet starts with, which camera takes its photos, how new documents are named, the bin, and dates found by AI. */
@Composable
fun FileSettings() {
    val context = LocalContext.current
    val library = remember { Library.of(context) }
    val unlock = rememberUnlock()
    val scope = rememberCoroutineScope()
    var start by remember { mutableStateOf(StartScreen.chosen(context)) }
    var bin by remember { mutableStateOf(FilePrefs.bin(context)) }
    var dates by remember { mutableStateOf(DocDates.isOn(context)) }
    var camera by remember { mutableStateOf(CameraChoice.chosen(context)) }
    var photographing by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var emptying by rememberSaveable { mutableStateOf(false) }

    fun setBin(on: Boolean) {
        bin = on
        FilePrefs.setBin(context, on)
    }

    Panel {
        Row2("Start with", "PrintJet opens with ${start.label}.", leading = { SettingsIcon(Icons.Outlined.RocketLaunch) }, onClick = { choosing = true })
        RowDivider()
        Row2("Camera for photos", camera.title, leading = { SettingsIcon(Icons.Outlined.PhotoCamera) }, onClick = { photographing = true })
        RowDivider()
        Row2(
            "Document names",
            // Read again when its screen closes.
            remember(naming) { if (SmartNames.isOn(context)) "By AI, from what they say" else "Like “${DocNames.next(context)}”" },
            leading = { SettingsIcon(Icons.Outlined.DriveFileRenameOutline) }, onClick = { naming = true }
        )
        RowDivider()
        SwitchLine(Icons.Outlined.Delete, "Bin", "Deleted documents stay in the bin until you empty it.", bin) { on ->
            if (on || library.tree.bin.isEmpty()) setBin(on) else emptying = true
        }
        if (Claude.available) {
            RowDivider()
            SwitchLine(
                Icons.Outlined.Event, "Date reminders",
                "Looks for due dates in new scans and offers a reminder. The first 1,000 letters of each are sent to Anthropic, without asking.", dates
            ) {
                dates = it
                DocDates.setOn(context, it)
            }
        }
    }

    if (choosing) PickOneDialog("Start with", StartScreen.entries, start, { it.label }, onDismiss = { choosing = false }) {
        start = it
        StartScreen.choose(context, it)
        choosing = false
    }
    if (photographing) CameraDialog({ photographing = false }) { camera = it }
    if (naming) NameFormatScreen { naming = false }
    if (emptying) AskFirst("Turn off the bin?", "What is in it now is deleted for good.", "Turn off", { emptying = false }) {
        emptying = false
        unlock.ask(library.tree.bin) {
            scope.launch(Dispatchers.Main.immediate) {
                if (emptyBin(context, library)) setBin(false)
            }
        }
    }
}

/** Which camera takes the photos: at once, and for every tool. */
@Composable
internal fun CameraDialog(onDismiss: () -> Unit, onChosen: (CameraChoice) -> Unit = {}) {
    val context = LocalContext.current
    PickOneDialog("Camera for photos", CameraChoice.entries, CameraChoice.chosen(context), { it.title }, { it.hint }, onDismiss) {
        CameraChoice.choose(context, it)
        onChosen(it)
        onDismiss()
    }
}

@Composable
private fun SettingsIcon(icon: ImageVector) = Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

/** The whole row is the switch; what it says is never cut off. */
@Composable
private fun SwitchLine(icon: ImageVector, title: String, text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .toggleable(value = on, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 56.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    SettingsIcon(icon)
    Spacer(Modifier.width(14.dp))
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.width(12.dp))
    Switch(checked = on, onCheckedChange = null)
}
