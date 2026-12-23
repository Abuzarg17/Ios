package app.printjet.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.printjet.imports.PdfApp
import app.printjet.pdftools.PdfTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings: PrintJet as the app that opens PDFs. */
@Composable
fun PdfAppSetting() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var now by remember { mutableStateOf(PdfApp.now(context)) }
    var asking by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        now = PdfApp.now(context)
        onPauseOrDispose {}
    }
    Panel {
        Row2(
            "Open PDFs with PrintJet",
            when (val n = now) {
                PdfApp.Ours -> "On. A PDF you tap in another app opens here."
                PdfApp.NotChosen -> "Android asks each time which app to use."
                is PdfApp.Other -> "${n.name} opens them now."
            },
            leading = { Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            onClick = if (now == PdfApp.Ours) null else ({ asking = true })
        )
    }
    if (asking) {
        val other = now as? PdfApp.Other
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Open PDFs with PrintJet") },
            text = {
                Text(
                    if (other == null) "Android now asks which app to use. Choose “Print with PrintJet”, then “Always”."
                    else "First take this away from ${other.name}: on the next screen tap “Open by default”, then “Clear defaults”. Come back here and tap this row again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    scope.launch(Dispatchers.Main.immediate) {
                        runCatching {
                            context.startActivity(if (other != null) PdfApp.settingsOf(other) else withContext(Dispatchers.IO) { PdfTools.init(context); PdfApp.question(context) })
                        }
                    }
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } }
        )
    }
}
