package app.printjet.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.printjet.compress.sizeText
import app.printjet.convert.Format
import app.printjet.files.Kind
import app.printjet.zip.ZipItem
import app.printjet.zip.ZipModel
import app.printjet.zip.ZipTask

/** Packing files into a ZIP, and unpacking one. */
@Composable
fun ZipScreen(model: ZipModel, host: ToolHost) {
    val task by model.task.collectAsState()
    val items by model.items.collectAsState()
    val formats by model.formats.collectAsState()
    val format by model.format.collectAsState()
    val work by model.work.collectAsState()
    val leaving by model.leaving.collectAsState()
    val locked by model.locked.collectAsState()
    val message by model.message.collectAsState()
    val done by model.done.collectAsState()
    val context = LocalContext.current
    val pack = rememberFilePicker(Kind.entries.toSet(), several = true, onFiles = model::pack)
    val unpack = rememberFilePicker(setOf(Kind.ARCHIVE), several = true, onFiles = model::unpack)

    fun finish() {
        val d = model.takeDone() ?: return
        Toast.makeText(context, d.text, Toast.LENGTH_SHORT).show()
        host.show(d.show)
    }
    LaunchedEffect(done) { if (done?.note == null) finish() }
    done?.note?.let {
        AlertDialog(
            onDismissRequest = ::finish,
            title = { Text(if (task == ZipTask.PACK) "Packed, but not all as ${format.label}" else "Unpacked, but not all is open") },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = ::finish) { Text(if (task == ZipTask.PACK) "Show ZIP" else "Show files") } }
        )
    }

    ToolScaffold(if (task == ZipTask.UNPACK) "Unpack" else if (task == ZipTask.PACK) "Pack" else "ZIP", host.back) {
        ToolBody(Modifier.weight(1f)) {
            message?.let { MessageCard(it) { model.say(null) } }
            if (task == null) {
                EmptyState(Icons.Outlined.FolderZip, "ZIP", "Pack several files into one, or take the files out of an archive.", Modifier.fillMaxWidth()) {
                    Button(onClick = pack) { Text("Pack files") }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = unpack) { Text("Unpack an archive") }
                }
            } else {
                Panel {
                    items.forEachIndexed { i, item ->
                        if (i > 0) RowDivider()
                        Row2(item.name, detail(item), leading = { IconBadge(icon(item)) })
                    }
                }
                if (formats.isNotEmpty()) Formats(formats, format, enabled = work == null) { model.format.value = it }
                if (task == ZipTask.UNPACK) Hint("The files go into a new folder ${if (items.any { it.doc != null }) "beside the archive" else "in My files"}.")
            }
        }
        if (task != null) ToolFooter(files(items.sumOf { it.files }), sizeText(items.sumOf { it.size })) {
            Button(onClick = model::start, enabled = work == null) { Text(if (task == ZipTask.PACK) "Create ZIP" else "Unpack") }
        }
    }

    val l = locked
    val w = work
    when {
        l != null -> UnlockDialog(l, enabled = true, if (l.name.endsWith(".pdf")) "Keep locked" else "Cancel", model::unlock) { model.unlock(null) }
        leaving -> AlertDialog(
            onDismissRequest = { model.leave(false) },
            title = { Text("Stop packing?") },
            text = { Text("No ZIP is made. Your files stay as they are.") },
            confirmButton = { TextButton(onClick = { model.leave(true) }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { model.leave(false) }) { Text("Go on") } }
        )
        w != null -> WorkDialog(w, model::cancel)
    }
}

private fun files(n: Int) = if (n == 1) "1 file" else "$n files"

private fun detail(item: ZipItem) = if (item.isFolder) "${files(item.files)} · ${sizeText(item.size)}" else sizeText(item.size)

private fun icon(item: ZipItem) = when {
    item.isFolder -> Icons.Outlined.Folder
    item.kind == Kind.ARCHIVE -> Icons.Outlined.FolderZip
    item.kind == Kind.PDF -> Icons.Outlined.PictureAsPdf
    item.kind == Kind.PICTURE -> Icons.Outlined.Image
    else -> Icons.Outlined.Description
}

/** What the scans and PDFs go into the ZIP as. */
@Composable
private fun Formats(formats: List<Format>, chosen: Format, enabled: Boolean, onFormat: (Format) -> Unit) = Column {
    SectionHeader("Scans and PDFs go in as")
    Panel(Modifier.selectableGroup()) {
        formats.forEachIndexed { i, f ->
            if (i > 0) RowDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(f == chosen, enabled = enabled, role = Role.RadioButton) { onFormat(f) }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = f == chosen, onClick = null, enabled = enabled)
                Spacer(Modifier.width(16.dp))
                Text(f.label, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
