package app.printjet.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.printjet.imports.Importer
import app.printjet.imports.Incoming

/** The round + of Home and My files: camera, pictures, or files from elsewhere. New documents go into [folder]. */
@Composable
fun AddButton(host: ToolHost, modifier: Modifier = Modifier, folder: String? = null) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    val into by rememberUpdatedState(folder)
    fun bring(files: List<android.net.Uri>) {
        if (files.isNotEmpty()) Importer.of(context).start(Incoming(files, folder = into))
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { bring(it) }
    // Android's own picker, not rememberFilePicker: that one offers what is in My files already.
    val files = rememberLauncherForActivityResult(RealFiles) { bring(it) }

    FloatingActionButton(onClick = { open = true }, modifier = modifier) { Icon(Icons.Filled.Add, contentDescription = "Add to My files") }

    if (open) PrintJetSheet(onDismissRequest = { open = false }) {
        AddSources(
            onCamera = { open = false; host.scanInto(into) },
            onPhotos = { open = false; photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onFiles = { open = false; files.launch(arrayOf("*/*")) }
        )
    }
}

/** Android's file picker without what exists only online and has no file, such as Google's own documents in Drive. */
private object RealFiles : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>) = super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
}

/** What the + offers; "From other apps" opens out in its place. */
@Composable
internal fun AddSources(onCamera: () -> Unit, onPhotos: () -> Unit, onFiles: () -> Unit) {
    var help by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
        Text("Add to My files", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
        Row2("Camera", "Scan paper with the phone", leading = { IconBadge(Icons.Outlined.PhotoCamera) }, onClick = onCamera)
        Row2("Photos", "Several become one document", leading = { IconBadge(Icons.Outlined.Image) }, onClick = onPhotos)
        Row2("Files", "From this phone or a cloud drive", leading = { IconBadge(Icons.Outlined.FolderOpen) }, onClick = onFiles)
        Row2(
            "From other apps", "With their Share button",
            modifier = Modifier.semantics { stateDescription = if (help) "Expanded" else "Collapsed" },
            leading = { IconBadge(Icons.Outlined.Apps) }, onClick = { help = !help }
        ) { Icon(if (help) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        AnimatedVisibility(help) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                HelpStep("1", "Tap Share", "In the other app, open the photo, message or document and tap Share.")
                HelpStep("2", "Choose Save in PrintJet", "It is in the list of apps. If you don't see it, scroll down or tap More.")
            }
        }
    }
}
