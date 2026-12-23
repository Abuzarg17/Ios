package app.printjet.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.printjet.convert.Conversion
import app.printjet.convert.Conversions
import app.printjet.convert.ConvertModel
import app.printjet.convert.ConvertSource
import app.printjet.convert.Converters
import app.printjet.convert.Format
import app.printjet.files.Kind
import app.printjet.files.Library

/** Converting files: choose a file, tap what it should become; the rest happens by itself. */
@Composable
fun ConvertScreen(model: ConvertModel, host: ToolHost) {
    val context = LocalContext.current
    val conversion by Conversions.state.collectAsState()
    val running = conversion?.takeIf { it.stage is Conversion.Stage.Running }
    val target = model.target
    val unlock = rememberUnlock()
    val library = remember { Library.of(context) }
    val fits = remember(target) { { ending: String -> Converters.formats(ending).let { if (target == null) it.isNotEmpty() else target in it } } }
    val choose = rememberFilePicker(target?.let(Converters::sources) ?: Tool.CONVERT.takes, fits = fits) { uris ->
        unlock.ask(uris.mapNotNull(library::docAt)) { model.load(uris) }
    }

    // A "To Word" tile: the file chooser comes first.
    LaunchedEffect(model.asking) {
        if (model.asking) {
            model.asked()
            choose()
        }
    }
    ChooseAtOnce(target == null && model.sources.isEmpty() && !model.opening && model.locked == null && model.message == null && running == null, choose)

    // The first time: may it tell when it is done? It starts whatever the answer is.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.start(host.into()) }
    val go = {
        val prefs = context.getSharedPreferences("printjet-convert", 0)
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked", false) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("asked", true).apply()
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else model.start(host.into())
    }
    // Another one still runs: the user decides which. If it ends meanwhile, its outcome is shown first.
    var question by remember { mutableStateOf(false) }
    LaunchedEffect(model.wanted) {
        if (model.wanted == null) question = false else if (Conversions.running) question = true else go()
    }
    LaunchedEffect(running == null) { if (question && running == null) model.leaveIt() }
    // How far it is, and Cancel, stand at the top; the format that was tapped can be far below.
    val scroll = rememberScrollState()
    LaunchedEffect(running?.id) { if (running != null) scroll.animateScrollTo(0) }

    ToolScaffold(if (target != null) "Convert to ${target.label}" else "Convert", host.back, model.opening) {
        ToolBody(Modifier.weight(1f).navigationBarsPadding(), scroll) {
            model.message?.let { MessageCard(it) { model.say(null) } }
            running?.let { RunningPanel(it) }
            if (model.sources.isEmpty()) {
                EmptyState(
                    Tool.CONVERT.icon, if (target != null) "Choose a file" else "Convert a file",
                    if (target != null) "It becomes ${article(target)}. Your file stays as it is." else "PDF, pictures, Word, Excel, PowerPoint and text into another type. Your file stays as it is.",
                    Modifier.fillMaxWidth()
                ) {
                    Button(onClick = choose, enabled = !model.opening) { Text("Choose a file") }
                }
            } else {
                Panel {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(icon(Kind.of(model.sources[0].extension)))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(title(model.sources), style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(detail(model.sources), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (model.sources.any { it.hadPassword }) Text("New file has no password", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = choose) { Text("Change") }
                    }
                }
                SectionHeader("Convert to")
                Panel {
                    model.formats.forEachIndexed { i, f ->
                        if (i > 0) RowDivider()
                        Row2(f.label, hint(f, model.sources), leading = { IconBadge(f.icon) }, onClick = { model.choose(f) })
                    }
                }
                if (model.canUseAi) AiChoice(model.ai, corrected = model.sources.any { it.known != null }) { model.ai = it }
            }
        }
    }

    model.locked?.let { UnlockDialog(it, !model.opening, "Cancel", model::unlock, model::skipLocked) }

    if (question && running != null) AlertDialog(
        onDismissRequest = model::leaveIt,
        title = { Text("Still converting") },
        text = { Text("${running.name} isn't finished yet. Only one file is converted at a time.") },
        confirmButton = { TextButton(onClick = go) { Text("Stop it, convert new") } },
        dismissButton = { TextButton(onClick = model::leaveIt) { Text("Continue current") } }
    )
}

/** The conversion at work, with Cancel. */
@Composable
private fun RunningPanel(c: Conversion) = Panel {
    val progress = (c.stage as? Conversion.Stage.Running)?.progress ?: 0f
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
        Column(Modifier.padding(end = 8.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text("Converting ${c.name}", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(c.change, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.size(12.dp))
        val bar = Modifier.fillMaxWidth().padding(end = 8.dp)
        // Until the first page is done nobody knows how long it takes.
        if (progress > 0f) LinearProgressIndicator({ progress }, bar) else LinearProgressIndicator(bar)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                // The pages of Office and text files are laid out by a part of Android that works only in an app on the screen.
                if (Kind.of(c.from) in setOf(Kind.PDF, Kind.PICTURE)) "It goes on if you leave." else "It goes on while PrintJet is open.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(vertical = 8.dp)
            )
            TextButton(onClick = Conversions::cancel) { Text("Cancel") }
        }
    }
}

@Composable
private fun AiChoice(on: Boolean, corrected: Boolean, onChange: (Boolean) -> Unit) = Panel {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Better layout with AI", style = MaterialTheme.typography.bodyLarge)
            Text(
                "For Word and Excel. The pages are sent to Anthropic, on the internet." + if (corrected) " What you corrected in Get text isn't used." else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(on, onCheckedChange = null)
    }
}

/** How a conversion ended, over whatever is on the screen: the new file with Open, or what went wrong. */
@Composable
fun ConvertNotice(host: ToolHost) {
    val context = LocalContext.current
    val conversion by Conversions.state.collectAsState()
    LaunchedEffect(Unit) { Conversions.tidy(context) }
    val c = conversion ?: return
    val seen = { Conversions.seen(context) }
    when (val s = c.stage) {
        is Conversion.Stage.Running -> Unit
        is Conversion.Stage.Done -> AlertDialog(
            onDismissRequest = seen,
            title = { Text("File converted") },
            text = {
                Column {
                    Text(c.change, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(8.dp))
                    Text("${s.doc.fileName} is in My files" + (s.folder?.let { ", in “$it”." } ?: "."))
                    if (s.notes.isNotEmpty()) Text(s.notes.joinToString(" "), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { seen(); host.show(s.doc.id) }) { Text("Open file") } },
            dismissButton = { TextButton(onClick = seen) { Text("Skip") } }
        )
        is Conversion.Stage.Failed -> AlertDialog(
            onDismissRequest = seen,
            title = { Text("${c.name} wasn't converted") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = seen) { Text("OK") } }
        )
    }
}

private fun title(s: List<ConvertSource>) = if (s.size == 1) s[0].name else "${s[0].name} and ${s.size - 1} more"

private fun detail(s: List<ConvertSource>): String {
    if (s.size > 1) return "${s.size} files, together one new file"
    val pages = s[0].pages
    return s[0].extension.uppercase() + if (pages > 0) " · $pages ${if (pages == 1) "page" else "pages"}" else ""
}

private fun article(f: Format) = when (f) {
    Format.PDF -> "a PDF"
    Format.JPG -> "a JPG picture"
    Format.WORD -> "a Word file"
    Format.EXCEL -> "an Excel file"
    Format.TEXT -> "a text file"
    Format.SLIDES -> "a PowerPoint file"
}

/** What comes out, where it isn't clear from the name. */
private fun hint(f: Format, from: List<ConvertSource>) = when (f) {
    Format.PDF -> if (from.size > 1) "One PDF with all pages" else "Looks the same everywhere"
    Format.JPG -> when (from[0].pages) {
        0 -> "A picture of each page; several come in a ZIP"
        1 -> "A picture of the page"
        else -> "A picture of each page, together in a ZIP"
    }
    Format.WORD -> "The text, to edit (DOCX)"
    Format.EXCEL -> "Tables, a sheet for each page (XLSX)"
    Format.TEXT -> "Only the words (TXT)"
    Format.SLIDES -> "A slide for each page (PPTX)"
}

private val Format.icon: ImageVector get() = icon(Kind.of(extension))

private fun icon(k: Kind): ImageVector = when (k) {
    Kind.PDF -> Icons.Outlined.PictureAsPdf
    Kind.PICTURE -> Icons.Outlined.Image
    Kind.WORD -> Icons.AutoMirrored.Outlined.Article
    Kind.EXCEL -> Icons.Outlined.TableChart
    Kind.SLIDES -> Icons.Outlined.Slideshow
    Kind.TEXT -> Icons.AutoMirrored.Outlined.Notes
    else -> Icons.AutoMirrored.Outlined.InsertDriveFile
}
