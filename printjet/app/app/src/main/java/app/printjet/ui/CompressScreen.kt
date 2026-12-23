package app.printjet.ui

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.printjet.compress.CompressModel
import app.printjet.compress.Level
import app.printjet.compress.ToCompress
import app.printjet.compress.sizeText
import app.printjet.files.Kind
import app.printjet.pdftools.PdfFile
import app.printjet.pdftools.PdfTraits
import app.printjet.zip.ZipWork
import java.util.Date
import kotlin.math.roundToInt

/** Compress: a smaller copy of a PDF. The level is chosen, the copy made, and then kept or put in the old one's place. */
@Composable
fun CompressScreen(model: CompressModel, host: ToolHost) {
    val files by model.files.collectAsState()
    val locked by model.locked.collectAsState()
    val busy by model.busy.collectAsState()
    val work by model.work.collectAsState()
    val message by model.message.collectAsState()
    val level by model.level.collectAsState()
    val result by model.result.collectAsState()
    val file = files.firstOrNull()
    val facts by produceState<ToCompress?>(null, file?.file) { value = null; value = file?.let { model.look(it) } }
    val output = rememberOutput(
        host, model::say, { listOf("${file?.name}.pdf") }, listOfNotNull(file?.from), side = { model.side },
        version = file?.version, secret = file?.hadPassword == true, onSaved = model::given, onReplaced = model::replaced, make = model::shared
    )
    SideEffect { model.saving = { output.working } }
    val choose = rememberFilePicker(setOf(Kind.PDF)) { model.add(it, single = true) }

    // Opened without a file, it asks for one at once, as PdfFrame does.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked && file == null && busy == null && locked == null) choose()
        asked = true
    }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val asks = model.unsaved || output.working
    BackHandler(enabled = asks) { leaving = true }
    // Saved while it was asked: nothing is lost any more, and the next file begins without the question.
    LaunchedEffect(asks) { if (!asks) leaving = false }

    ToolScaffold("Compress PDF", { if (asks) leaving = true else host.back() }, busy != null || output.working, actions = {
        if (file != null) IconButton(onClick = { output.share(); model.given() }, enabled = result != null && !output.working) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
    }) {
        if (file == null) {
            ToolBody(Modifier.weight(1f)) {
                message?.let { MessageCard(it) { model.say(null) } }
                EmptyState(Icons.Outlined.Compress, "Compress PDF", "Make a PDF smaller, to send it or to save space.", Modifier.fillMaxWidth()) {
                    Button(onClick = choose, enabled = busy == null) { Text("Choose a file") }
                }
            }
        } else {
            val free = busy == null && work == null && !output.working
            val ready = facts?.tooBig == false && free
            ToolBody(Modifier.weight(1f)) {
                message?.let { MessageCard(it) { model.say(null) } }
                FileToCompress(file, facts, model, free, choose)
                if (facts?.tooBig != true) {
                    Levels(level, facts, model.noSmaller, result?.length(), ready, model::choose)
                    Hint(if (facts?.scan == true) "The more it is compressed, the less sharp its pages are." else "The more it is compressed, the more its pictures lose. Text and drawings stay sharp.")
                }
                if (facts?.signed == true) Hint("This PDF is digitally signed. That can't hold for a smaller copy, so the copy has no digital signature.")
                if (file.hadPassword) Hint("The smaller file opens without the password.")
            }
            val done = result
            val gainless = done == null && level in model.noSmaller
            ToolFooter(
                if (done != null) sizeText(done.length()) else if (gainless) NO_SMALLER else facts?.takeIf { !it.tooBig }?.let { "~${sizeText(it.estimates.getValue(level))}" }.orEmpty(),
                facts?.let { if (done == null) "−${percent(it.size, it.estimates.getValue(level))}%" else "−${percent(it.size, done.length())}%" }?.takeIf { facts?.tooBig == false && !gainless }
            ) {
                if (done == null) Button(onClick = model::compress, enabled = ready) { Text("Compress") }
                else {
                    OutlinedButton(onClick = output::print, enabled = free) { Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp)) }
                    SaveButton(output, enabled = free, lost = PdfTraits.lost(signed = file?.traits?.signed == true))
                }
            }
        }
    }

    work?.let { WorkDialog(it, model::cancel) }
    if (leaving && asks) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("Leave without saving?") },
        text = { Text(if (output.working) "The smaller file is still being saved." else "The smaller file isn't saved yet.") },
        confirmButton = { TextButton(onClick = { leaving = false; host.back() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Stay") } }
    )
    locked?.let { UnlockDialog(it, busy == null, "Leave out", model::unlock, model::skipLocked) }
}

private const val NO_SMALLER = "No smaller"

/** What part of [from] is saved, never below 0. */
private fun percent(from: Long, to: Long): Int = if (from <= 0) 0 else ((1 - to.toDouble() / from) * 100).roundToInt().coerceAtLeast(0)

@Composable
private fun FileToCompress(file: PdfFile, facts: ToCompress?, model: CompressModel, enabled: Boolean, onChange: () -> Unit) = Panel {
    val picture by produceState<ImageBitmap?>(null, file) { value = model.picture(file, 0)?.asImageBitmap() }
    val context = LocalContext.current
    val date = model.docOf(file)?.changed?.let { DateFormat.getMediumDateFormat(context).format(Date(it)).replace(' ', '\u00A0') }
    val pages = if (file.pages == 1) "1 page" else "${file.pages} pages"
    Row2(file.name, listOfNotNull(facts?.let { sizeText(it.size) }, pages, date).joinToString(" · "), leading = {
        val p = picture
        if (p == null) IconBadge(Icons.Outlined.PictureAsPdf)
        else Image(
            p, contentDescription = "First page", contentScale = ContentScale.Fit,
            modifier = Modifier.size(56.dp, 72.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant)
        )
    }) {
        TextButton(onClick = onChange, enabled = enabled) { Text("Change") }
    }
}

@Composable
private fun Levels(chosen: Level, facts: ToCompress?, noSmaller: Set<Level>, done: Long?, enabled: Boolean, onLevel: (Level) -> Unit) = Column {
    SectionHeader("Compression level")
    Panel(Modifier.selectableGroup()) {
        Level.entries.forEachIndexed { i, l ->
            if (i > 0) RowDivider()
            // Once the copy is made, its level says what it came to.
            val real = done?.takeIf { l == chosen }
            val size = real ?: facts?.estimates?.getValue(l)
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(l == chosen, enabled = enabled, role = Role.RadioButton) { onLevel(l) }
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = l == chosen, onClick = null, enabled = enabled)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(l.title, style = MaterialTheme.typography.bodyLarge)
                    Text(if (l in noSmaller) NO_SMALLER else size?.let { if (real != null) sizeText(it) else "About ${sizeText(it)}" }.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (facts != null && size != null && l !in noSmaller) Text("−${percent(facts.size, size)}%", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** Work that takes a while, how far it is, and Cancel, unless it is too late for that; Back is Cancel too. */
@Composable
internal fun WorkDialog(work: ZipWork, onCancel: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    properties = DialogProperties(dismissOnClickOutside = false),
    title = { Text("${work.title}…", maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = {
        Box(Modifier.fillMaxWidth()) {
            if (work.part == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { work.part }, modifier = Modifier.fillMaxWidth())
        }
    },
    confirmButton = { if (work.canStop) TextButton(onClick = onCancel) { Text("Cancel") } }
)
