package app.printjet.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.printjet.scan.PictureQuality

/** Settings: how good the pictures in saved scans are, and how big the files get. */
@Composable
fun QualitySettings() {
    val context = LocalContext.current
    var quality by remember { mutableStateOf(PictureQuality.chosen(context)) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    Panel {
        Row2(
            "Picture quality", "${quality.title}. ${quality.hint}.",
            leading = { Icon(Icons.Outlined.HighQuality, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = { choosing = true }
        )
    }
    if (choosing) PickOneDialog("Picture quality", PictureQuality.entries, quality, { it.title }, { if (it == PictureQuality.HD) "${it.hint}. Pages kept in their original size stay as they are" else it.hint }, { choosing = false }) {
        quality = it
        PictureQuality.choose(context, it)
        choosing = false
    }
}
