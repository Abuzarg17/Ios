package app.printjet.ui

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TextSnippet
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import app.printjet.text.BackgroundReading

/** Settings: whether the text of scans is read in the background. */
@Composable
fun TextSettings() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(BackgroundReading.isOn(context)) }
    Panel {
        Row2(
            headline = "Read text in the background",
            supporting = "Finds scans in My files by their text. Nothing leaves the phone.",
            modifier = Modifier.toggleable(on, role = Role.Switch) { on = it; BackgroundReading.set(context, it) },
            leading = { Icon(Icons.Outlined.TextSnippet, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            trailing = { Switch(on, onCheckedChange = null) }
        )
    }
}
