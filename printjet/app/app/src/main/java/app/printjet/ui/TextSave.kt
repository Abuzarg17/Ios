package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.convert.Format
import app.printjet.files.AutoFolder
import app.printjet.text.Converted
import app.printjet.text.TextFormat
import app.printjet.text.TextModel
import app.printjet.text.TextWork

/** What to save, and where to. [fixed]: numbers of pages whose visible text can't be corrected in the document itself. */
@Composable
fun TextSaveSheet(work: TextWork, format: TextFormat, output: Output, fixed: List<Int>, onFormat: (TextFormat) -> Unit, onReplace: () -> Unit, onDismiss: () -> Unit) {
    PrintJetSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 8.dp)) {
            Text("Save or share", Modifier.padding(horizontal = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Column(Modifier.selectableGroup().padding(vertical = 8.dp)) {
                for (f in formats(work)) Row2(
                    f.label, f.hint, Modifier.selectable(f == format, role = Role.RadioButton) { onFormat(f) },
                    leading = { RadioButton(f == format, onClick = null) }
                )
            }
            val pages = if (fixed.size == 1) "Page ${fixed[0] + 1} keeps" else "Pages ${fixed.joinToString { "${it + 1}" }} keep"
            for (note in listOfNotNull(
                if (work.mayChange) null else "The owner of this PDF doesn't allow changing its pages.",
                if (format != TextFormat.PAGES || fixed.isEmpty()) null else "$pages the words that are printed there. Corrections and handwriting go into the other formats.",
                if (work.typed) NO_PASSWORD else null
            )) Text(note, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            RowDivider()
            fun act(what: () -> Unit) { onDismiss(); what() }
            output.replaces?.let { doc -> Way(Icons.Outlined.Sync, "Replace “${doc.name}”") { act(onReplace) } }
            Way(Icons.Outlined.FolderOpen, if (output.replaces == null) "Save in My files" else "Save in My files as a new file") { act(output.keep) }
            Way(Icons.Outlined.PhoneAndroid, "Save on the phone or Drive") { act(output.saveTo) }
            Way(Icons.Outlined.Share, "Share") { act(output.share) }
            if (format.format == Format.PDF) Way(Icons.Outlined.Print, "Print") { act(output::print) }
        }
    }
}

/** What can be made of the open document. */
fun formats(work: TextWork): List<TextFormat> = TextFormat.entries.filter { work.mayChange || it != TextFormat.PAGES }

internal const val NO_PASSWORD = "New file has no password."

@Composable
private fun Way(icon: ImageVector, label: String, onClick: () -> Unit) =
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }

/** The pages with their handwriting typed: look at them, then save or share them, or go back to the text. */
@Composable
fun ConvertedScreen(model: TextModel, converted: Converted, host: ToolHost, busy: String?, message: String?) {
    val work = model.work.value ?: return
    var page by rememberSaveable { mutableIntStateOf(0) }
    var leaving by remember { mutableStateOf(false) }
    // Saved outside PrintJet: Back loses nothing any more.
    var saved by rememberSaveable { mutableStateOf(false) }
    // The pages open in the tool are still the ones from before: only this screen goes on from what it has written.
    var mine by rememberSaveable { mutableStateOf<Long?>(null) }
    val output = rememberOutput(
        host, model::say, { listOf(model.fileName(TextFormat.PAGES)) }, work.files, AutoFolder.CONVERTED, side = { model.side },
        place = work.from, version = mine ?: work.version, secret = work.typed, onSaved = { saved = true }, onReplaced = { mine = it.changed }
    ) { model.makeConverted() }
    val doing = busy ?: if (output.working) "Saving" else null
    val lost = listOfNotNull(if (work.typed) NO_PASSWORD else null, model.lost(converted = true)).joinToString(" ").ifEmpty { null }
    var replacing by remember { mutableStateOf(false) }
    fun back() { if (doing != null) model.stop() else if (saved) model.dropConverted() else leaving = true }
    BackHandler { back() }

    ToolScaffold("Get text", ::back, doing != null, actions = {
        IconButton(onClick = output.share, enabled = doing == null) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
    }) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
            Text("Handwriting converted", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.titleSmall)
        }
        message?.let { Box(Modifier.padding(16.dp)) { MessageCard(it) { model.say(null) } } }
        // The page and its picture, or null for one that can't be drawn; no pair yet while it is drawn.
        val drawn by produceState<Pair<Int, ImageBitmap?>?>(null, page) { value = page to model.picture(converted.file, page)?.asImageBitmap() }
        val now = drawn?.takeIf { it.first == page }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val picture = now?.second
            when {
                now == null -> CircularProgressIndicator()
                picture == null -> Text("This page can't be shown.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> ZoomPicture(picture, "Page ${page + 1}", margin = 16.dp)
            }
        }
        if (work.pages > 1) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { PageSwitch(page, work.pages) { page = it } }
        ToolFooter(doing?.let { "$it…" } ?: "Typed text", if (work.typed) NO_PASSWORD else "The handwriting is replaced") {
            SaveButton(output, doing == null, lost = lost)
        }
    }

    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("Save the converted pages?") },
        text = {
            Column {
                Text("They are lost otherwise. The text itself stays." + if (work.typed) " $NO_PASSWORD" else "")
                output.replaces?.let { TextButton(onClick = { leaving = false; if (lost != null && !output.isStale) replacing = true else output.replace() }) { Text("Replace “${it.name}”") } }
                TextButton(onClick = { leaving = false; output.keep() }) { Text("Save as a new file") }
                TextButton(onClick = { leaving = false; model.dropConverted() }) { Text("Discard") }
            }
        },
        confirmButton = { TextButton(onClick = { leaving = false }) { Text("Cancel") } }
    )
    if (replacing && lost != null) Question("Replace the document?", lost, "Replace", { replacing = false }) { replacing = false; output.replace() }
}

/** "2 of 5" between two arrows. */
@Composable
fun PageSwitch(page: Int, pages: Int, onPage: (Int) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
    IconButton(onClick = { onPage(page - 1) }, enabled = page > 0) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Page before") }
    Text("${page + 1} of $pages", Modifier.semantics { contentDescription = "Page ${page + 1} of $pages" }, style = MaterialTheme.typography.bodyMedium)
    IconButton(onClick = { onPage(page + 1) }, enabled = page < pages - 1) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next page") }
}
