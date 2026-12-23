package app.printjet.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.BrandingWatermark
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.files.Doc
import app.printjet.files.FilePrefs
import app.printjet.files.Library
import app.printjet.pdftools.LockedPdf
import app.printjet.pdftools.PdfFile
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.PdfTraits
import app.printjet.pdftools.SplitBy
import app.printjet.pdftools.SplitChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

private fun pages(n: Int) = if (n == 1) "1 page" else "$n pages"
private fun files(n: Int) = if (n == 1) "1 file" else "$n files"

/** Merge, Split, Protect, Sign or Watermark: pick PDFs, set it up, then Save, Share or Print the result. */
@Composable
fun PdfToolScreen(task: PdfTask, model: PdfToolsModel, host: ToolHost) {
    val files by model.files.collectAsState()
    val message by model.message.collectAsState()
    val split by model.split.collectAsState()
    val stamps by model.stamps.collectAsState()
    val mark by model.watermark
    val password by model.password
    val again by model.again
    val unprotect by model.unprotect.collectAsState()
    val pen = if (task == PdfTask.SIGN) rememberPen(viewModel()) else null
    val originals = rememberOriginals(files, model)
    val canUndo by model.canUndo.collectAsState()

    val count = files.firstOrNull()?.pages ?: 0
    val made = if (task == PdfTask.SPLIT) split.groups(count).size else 1
    val everyPage = task == PdfTask.SPLIT && split.isEveryPage(count)
    // The others make another document of it.
    val signed = files.singleOrNull()?.takeIf { it.traits.signed && (task == PdfTask.SIGN || task == PdfTask.WATERMARK || task == PdfTask.PROTECT) }?.file?.path
    var told by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(signed) {
        if (signed != null && signed != told) model.say(PdfTraits.SIGNED)
        told = signed
    }
    val problem = if (task == PdfTask.PROTECT && !unprotect) PdfTools.passwordProblem(password, again) else null

    if (pen != null && pen.makerShown(model::say)) return

    // The question before every page becomes a file: whether they go into My files, and what goes on after it.
    var asking by remember { mutableStateOf<Pair<Boolean, () -> Unit>?>(null) }
    var working by remember { mutableStateOf(false) }
    val leaving = when (task) {
        PdfTask.MERGE, PdfTask.SPLIT -> askBeforeLeaving(model, task, working, host.back).let { back -> remember(host, back) { host.with(back) } }
        PdfTask.SIGN -> askingToLeave(model, host)
        else -> host
    }

    PdfFrame(
        model, leaving, title(task), icon(task), intro(task),
        // The choice as it is now: the question before may just have changed it.
        names = { f -> PdfToolsModel.names(task, f, model.split.value, unprotect).map { "$it.pdf" } },
        make = { model.make(task) },
        ready = problem == null && when (task) {
            PdfTask.MERGE -> files.size >= 2
            PdfTask.SPLIT -> count > 1 && (made > 0 || everyPage)
            PdfTask.PROTECT -> true
            PdfTask.SIGN -> stamps.isNotEmpty()
            PdfTask.WATERMARK -> (0 until count).any(mark::on)
        },
        summary = { f ->
            when (task) {
                PdfTask.MERGE -> files(f.size)
                PdfTask.SPLIT -> if (everyPage) "Every page a file" else if (count < 2) pages(count) else if (made == 0) "Not cut yet" else newFiles(made)
                PdfTask.PROTECT -> pages(count)
                PdfTask.SIGN -> if (stamps.isEmpty()) "Not signed yet" else if (stamps.size == 1) "1 signature" else "${stamps.size} signatures"
                PdfTask.WATERMARK -> (0 until count).count(mark::on).let { if (it == 0) "No watermark yet" else "On ${pages(it)}" }
            }
        },
        detail = { f ->
            when (task) {
                PdfTask.MERGE -> pages(f.sumOf { it.pages })
                PdfTask.SPLIT -> if (everyPage) newFiles(count) else if (made == 0 || count < 2) null else pages(split.groups(count).sumOf { it.size })
                PdfTask.PROTECT -> null
                PdfTask.SIGN, PdfTask.WATERMARK -> f[0].name
            }
        },
        several = task == PdfTask.MERGE,
        // The others say it in a line of their own, where there is room for it.
        unlocks = task == PdfTask.SIGN || task == PdfTask.WATERMARK,
        canPrint = task != PdfTask.PROTECT && made == 1,
        mark = { if (task == PdfTask.SIGN || task == PdfTask.MERGE && originals.docs.any { d -> d.signed }) it.copy(signed = true) else it },
        // With a password, the text would lie open beside it.
        anew = if (task == PdfTask.SIGN || task == PdfTask.WATERMARK) ({ emptySet() }) else null,
        // Some of its pages can't take a document's place: the others would be lost.
        canReplace = task != PdfTask.SPLIT,
        // Protect says it of a scan in a line of its own.
        asksForScan = task != PdfTask.PROTECT,
        problem = { d -> "Only one page".takeIf { task == PdfTask.SPLIT && d.pages == 1 } },
        before = { mine, go -> if (everyPage) asking = mine to go else go() },
        onKept = { model.follow(task, it); originals.onKept(it) },
        onSaved = model::saved,
        onWorking = { working = it },
        actions = {
            if (task == PdfTask.SIGN && files.isNotEmpty()) IconButton(onClick = model::undo, enabled = canUndo) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
        }
    ) { f, enabled, choose ->
        when (task) {
            PdfTask.MERGE -> MergeBody(f, message, model, originals, enabled, choose, Modifier.weight(1f))
            PdfTask.SPLIT -> SplitBody(f[0], split, message, model, originals, enabled, choose, Modifier.weight(1f))
            PdfTask.PROTECT -> ProtectBody(f[0], message, model, originals.docs.any { it.scanned }, enabled, choose, Modifier.weight(1f))
            PdfTask.SIGN -> SignBody(model, f[0], stamps, pen?.model?.chosen, message, enabled, { pen?.open() }, Modifier.weight(1f), { pen?.export?.invoke(it) })
            PdfTask.WATERMARK -> WatermarkBody(model, f[0], mark, message, enabled, { model.watermark.value = it }, Modifier.weight(1f))
        }
    }

    asking?.let { (mine, go) ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Make every page a file?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("No pages are chosen, so each of the $count pages becomes a file of its own.")
                    if (mine && originals.docs.isNotEmpty()) OriginalsChoice(originals, true, Modifier.padding(top = 8.dp), inset = 0.dp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = null
                    model.choose { it.copy(by = SplitBy.EACH) }
                    go()
                }) { Text("Make $count files") }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancel") } }
        )
    }
}

private fun newFiles(n: Int) = if (n == 1) "1 new file" else "$n new files"

/** Back, for a tool where something was set up, or is being saved ([working]): it asks before that is lost. */
@Composable
private fun askBeforeLeaving(model: PdfToolsModel, task: PdfTask, working: Boolean, back: () -> Unit): () -> Unit {
    // Whoever calls this reads the files and the choice, too.
    val lost = model.unsaved(task) || working
    // Not kept for after a restart: the files and the choice are gone then.
    var asking by remember { mutableStateOf(false) }
    // It has been saved while the question stood there.
    LaunchedEffect(lost) { if (!lost) asking = false }
    BackHandler(enabled = lost && !asking) { asking = true }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(if (working) "Still working" else "Nothing saved yet") },
        text = { Text((if (working) "If you leave now, nothing new is kept." else "If you leave now, you have to set this up again.") + " Your own files stay as they are.") },
        confirmButton = { TextButton(onClick = { asking = false; back() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Stay") } }
    )
    val latest by rememberUpdatedState(back)
    val latestWorking by rememberUpdatedState(working)
    return remember(model, task) { { if (model.unsaved(task) || latestWorking) asking = true else latest() } }
}

/** The documents of My files that a tool works on, and whether they go once the new file is kept there. */
@Stable
internal class Originals(
    val docs: List<Doc>,
    val leave: Boolean,
    /** Without the bin they are deleted for good. */
    val bin: Boolean,
    val setLeave: (Boolean) -> Unit,
    val onKept: suspend (List<Doc>) -> Unit
)

@Composable
private fun rememberOriginals(files: List<PdfFile>, model: PdfToolsModel): Originals {
    val context = LocalContext.current
    val library = remember { Library.of(context) }
    val all by library.docs.collectAsState()
    val docs = remember(all, files) { files.mapNotNull { library.docAt(it.from) }.distinctBy { it.id }.filterNot(library.tree::isBinned) }
    val locked = docs.filter { it.lock != null }.map { it.id }.toSet()
    val leaving by model.leaving.collectAsState()
    // A locked document added later: its PIN wasn't asked for this yet.
    val leave = docs.isNotEmpty() && leaving?.containsAll(locked) == true
    val bin = FilePrefs.bin(context)
    val unlock = rememberUnlock()
    var asking by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }

    asking?.let { answer ->
        AlertDialog(
            onDismissRequest = { answer.complete(false) },
            title = { Text(if (docs.size == 1) "Delete the original for good?" else "Delete the ${docs.size} originals for good?") },
            text = { Text("The new file is in My files. The bin is off, so this can't be undone.") },
            confirmButton = { TextButton(onClick = { answer.complete(true) }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { answer.complete(false) }) { Text("Keep") } }
        )
    }
    return Originals(
        docs, leave, bin,
        setLeave = { on -> if (on) unlock.ask(docs) { model.leaving.value = locked } else model.leaving.value = null },
        onKept = { kept ->
            val new = kept.map { it.id }.toSet()
            // As they were when their pages were taken.
            val go = docs.filter { it.id !in new }.map { d -> d.copy(changed = files.first { library.docAt(it.from)?.id == d.id }.version ?: d.changed) }
            // Pages that are in no new file would be lost with the original.
            if (leave && model.heldAll && go.isNotEmpty()) {
                val sure = bin || CompletableDeferred<Boolean>().let { answer ->
                    asking = answer
                    try {
                        answer.await()
                    } finally {
                        asking = null
                    }
                }
                val done = runCatching { if (sure) library.removeUnchanged(go, bin) else emptyList() }
                val said = done.exceptionOrNull()
                if (said is CancellationException) throw said
                // The new file is safe, so this is no reason to stop.
                if (said != null) Toast.makeText(context, "The originals couldn't be removed. They are still in My files.", Toast.LENGTH_LONG).show()
                done.getOrNull()?.firstOrNull()?.let { Toast.makeText(context, "“${it.name}” was changed after you opened it here, so it stays in My files.", Toast.LENGTH_LONG).show() }
            }
        }
    )
}

/** Whether the originals go once the new file is kept. Only for documents of My files, and only if the new files hold [all] their pages. */
@Composable
private fun OriginalsChoice(originals: Originals, enabled: Boolean, modifier: Modifier = Modifier, inset: Dp = 16.dp, all: Boolean = true) {
    val on = originals.leave && all
    val what = if (originals.docs.size == 1) "the original" else "the ${originals.docs.size} originals"
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(on, enabled = enabled && all, role = Role.Checkbox, onValueChange = originals.setLeave)
            .padding(horizontal = inset, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(if (originals.bin) "Move $what to the bin" else "Delete $what", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (!all) "It stays: not every page is in a new file."
                else "Once the result is kept in My files." + if (originals.docs.any { it.scanned }) " It can't be edited as a scan." else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Checkbox(on, onCheckedChange = null, enabled = enabled && all, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Asks for the password of a PDF being opened. */
@Composable
internal fun UnlockDialog(l: LockedPdf, enabled: Boolean, skip: String, onOpen: (String) -> Unit, onSkip: () -> Unit) = UnlockDialog(l, enabled, skip, trying = false, onOpen, onSkip)

/** [trying]: the password is being tried, which takes a while with a big PDF; it can be given up. */
@Composable
internal fun UnlockDialog(l: LockedPdf, enabled: Boolean, skip: String, trying: Boolean, onOpen: (String) -> Unit, onSkip: () -> Unit) {
    var typed by remember(l.file) { mutableStateOf("") }
    /** Something else is typed: what was wrong with the last one doesn't matter any more. */
    var changed by remember(l.file) { mutableStateOf(false) }
    val wrong = l.wrong && !changed
    AlertDialog(
        // Back is the second button. A stray tap beside it is nothing: what was typed stays.
        onDismissRequest = { if (enabled) onSkip() }, properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Enter password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (wrong) "That password doesn't open ${l.name}. Try again." else "${l.name} is locked.")
                PasswordField("Password", typed, wrong && !trying, focus = true) { typed = it; changed = true }
                if (trying) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Trying the password" })
            }
        },
        confirmButton = { TextButton(onClick = { changed = false; onOpen(typed) }, enabled = typed.isNotEmpty() && enabled && !trying) { Text("Open") } },
        dismissButton = { TextButton(onClick = onSkip, enabled = enabled) { Text(skip) } }
    )
}

private fun title(t: PdfTask) = when (t) {
    PdfTask.MERGE -> "Merge PDFs"
    PdfTask.SPLIT -> "Split PDF"
    PdfTask.PROTECT -> "Protect PDF"
    PdfTask.SIGN -> "Sign PDF"
    PdfTask.WATERMARK -> "Watermark"
}

private fun icon(t: PdfTask): ImageVector = when (t) {
    PdfTask.MERGE -> Icons.Outlined.MergeType
    PdfTask.SPLIT -> Icons.Outlined.ContentCut
    PdfTask.PROTECT -> Icons.Outlined.Lock
    PdfTask.SIGN -> Icons.Outlined.Draw
    PdfTask.WATERMARK -> Icons.Outlined.BrandingWatermark
}

private fun intro(t: PdfTask) = when (t) {
    PdfTask.MERGE -> "Join two or more PDFs into one, in the order you like."
    PdfTask.SPLIT -> "Take pages out of a PDF, or cut it into several files."
    PdfTask.PROTECT -> "Make a copy of a PDF that opens only with a password."
    PdfTask.SIGN -> "Draw, type or photograph your signature and put it on a PDF."
    PdfTask.WATERMARK -> "Put a text such as COPY or your name across the pages of a PDF."
}

/** A quiet line under the settings of a tool. */
@Composable
internal fun Hint(text: String) = Text(
    text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp)
)

/** The file a tool works on, with a way to choose another. */
@Composable
internal fun ChosenFile(file: PdfFile, enabled: Boolean, onChange: () -> Unit) = Panel { ChosenRow(file, enabled, onChange) }

@Composable
private fun ChosenRow(file: PdfFile, enabled: Boolean, onChange: () -> Unit) =
    Row2(file.name, pages(file.pages), leading = { IconBadge(Icons.Outlined.PictureAsPdf) }) {
        TextButton(onClick = onChange, enabled = enabled) { Text("Change") }
    }

@Composable
private fun MergeBody(files: List<PdfFile>, message: String?, model: PdfToolsModel, originals: Originals, enabled: Boolean, choose: () -> Unit, modifier: Modifier) {
    val scroll = rememberScrollState()
    Column(modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).centredColumn().padding(ToolBodyPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MergeList(files, enabled, onMove = model::move, onRemove = model::remove, scroll, model::cover)
            OutlinedButton(onClick = choose, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Add files") }
            Hint(
                if (files.size < 2) "Add another file: there is nothing to join yet."
                else "The files are joined from top to bottom. Drag one by its handle to change the order."
            )
            if (files.any { it.hadPassword }) Hint(OPENS_FREELY)
            if (originals.docs.isNotEmpty() && files.size > 1) Panel { OriginalsChoice(originals, enabled) }
        }
        Problem(message, model)
    }
}

private const val OPENS_FREELY = "The new file has no password: anyone can open it."

/** What went wrong, between what scrolls and the bar: it is seen wherever the user has scrolled to. */
@Composable
private fun Problem(message: String?, model: PdfToolsModel) {
    if (message != null) Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp)) { MessageCard(message) { model.say(null) } }
}

/**
 * The files in the order they are joined, with a picture of each one's first page. They are
 * dragged by the handle ([scroll], the list around them, follows at its edges) or moved with
 * the menu of each.
 */
@Composable
internal fun MergeList(
    files: List<PdfFile>,
    enabled: Boolean,
    onMove: (PdfFile, Int) -> Unit,
    onRemove: (PdfFile) -> Unit,
    scroll: ScrollState? = null,
    cover: suspend (PdfFile) -> Bitmap? = { null }
) {
    var dragged by remember { mutableStateOf<PdfFile?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    var rowHeight by remember { mutableIntStateOf(1) }
    var top by remember { mutableFloatStateOf(0f) }
    val now by rememberUpdatedState(files)

    /** Past half of the next row: change places, and stay under the finger. */
    fun settle(f: PdfFile) {
        val at = now.indexOf(f)
        val step = if (offset > rowHeight / 2f) 1 else if (offset < -rowHeight / 2f) -1 else 0
        if (step != 0 && at + step in now.indices) {
            onMove(f, step)
            offset -= step * rowHeight
        }
    }

    val pace = with(LocalDensity.current) { 6.dp.toPx() }
    LaunchedEffect(dragged, scroll) {
        val f = dragged ?: return@LaunchedEffect
        if (scroll == null) return@LaunchedEffect
        while (true) {
            withFrameNanos {}
            val at = top + now.indexOf(f) * rowHeight + offset
            val by = if (at < scroll.value) -pace else if (at + rowHeight > scroll.value + scroll.viewportSize) pace else 0f
            if (by != 0f) {
                offset += scroll.scrollBy(by)
                settle(f)
            }
        }
    }

    Panel(Modifier.onPlaced { top = it.positionInParent().y }) {
        files.forEachIndexed { i, f ->
            key(f.file) {
                val held = dragged == f
                Column(
                    Modifier
                        .zIndex(if (held) 1f else 0f)
                        .graphicsLayer { translationY = if (held) offset else 0f }
                        .background(if (held) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                        .onSizeChanged { rowHeight = it.height }
                ) {
                    if (i > 0) RowDivider()
                    Row2(f.name, pages(f.pages), leading = { Cover(f, cover) }, lines = 2) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MergeMenu(f, i, files.lastIndex, enabled, onMove, onRemove)
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .semantics {
                                        contentDescription = "Move ${f.name}"
                                        if (enabled) customActions = listOfNotNull(
                                            if (i > 0) CustomAccessibilityAction("Move up") { onMove(f, -1); true } else null,
                                            if (i < files.lastIndex) CustomAccessibilityAction("Move down") { onMove(f, 1); true } else null
                                        )
                                    }
                                    .pointerInput(f.file, enabled) {
                                        if (enabled) detectDragGestures(
                                            onDragStart = { dragged = f; offset = 0f },
                                            onDragEnd = { dragged = null },
                                            onDragCancel = { dragged = null }
                                        ) { change, by ->
                                            change.consume()
                                            offset += by.y
                                            settle(f)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) { Icon(Icons.Outlined.DragHandle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }
}

/** A file's first page, small. */
@Composable
private fun Cover(file: PdfFile, cover: suspend (PdfFile) -> Bitmap?) {
    val picture by produceState<ImageBitmap?>(null, file.file) { value = cover(file)?.asImageBitmap() }
    Box(
        Modifier.size(width = 40.dp, height = 46.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) { picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(3.dp)) } }
}

@Composable
private fun MergeMenu(file: PdfFile, at: Int, last: Int, enabled: Boolean, onMove: (PdfFile, Int) -> Unit, onRemove: (PdfFile) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) { Icon(Icons.Outlined.MoreVert, contentDescription = "Options for ${file.name}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (at > 0) DropdownMenuItem(
                text = { Text("Move up") }, leadingIcon = { Icon(Icons.Outlined.ArrowUpward, contentDescription = null) }, onClick = { open = false; onMove(file, -1) }
            )
            if (at < last) DropdownMenuItem(
                text = { Text("Move down") }, leadingIcon = { Icon(Icons.Outlined.ArrowDownward, contentDescription = null) }, onClick = { open = false; onMove(file, 1) }
            )
            DropdownMenuItem(
                text = { Text("Leave out") }, leadingIcon = { Icon(Icons.Outlined.Close, contentDescription = null) }, onClick = { open = false; onRemove(file) }
            )
        }
    }
}

/** Space right of a page for the line where the file can be cut. */
private val CutSpace = 24.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SplitBody(
    file: PdfFile, choice: SplitChoice, message: String?, model: PdfToolsModel, originals: Originals, enabled: Boolean, onChange: () -> Unit, modifier: Modifier
) {
    val ranges = choice.by == SplitBy.RANGES
    val count = file.pages
    val picked = choice.picking(count).picked
    val separate = choice.separate || choice.by == SplitBy.EACH
    // From the viewer: at the page that was being read. The file and the row over the pages come first.
    val start = remember(file.file) { model.signPage.value.takeIf { it in 6 until count }?.let { it + 2 } ?: 0 }
    val grid = key(file.file) { rememberLazyGridState(start) }

    @Composable
    fun Tabs() = PrimaryTabRow(selectedTabIndex = if (ranges) 1 else 0, containerColor = MaterialTheme.colorScheme.background) {
        for ((by, title) in listOf(SplitBy.PAGES to "Take out pages", SplitBy.RANGES to "By ranges")) {
            val on = ranges == (by == SplitBy.RANGES)
            Tab(
                on, enabled = enabled, onClick = { if (!on) model.choose { it.picking(count).copy(by = by) } },
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant, text = { Text(title, textAlign = TextAlign.Center) }
            )
        }
    }

    @Composable
    fun OneOrMany(modifier: Modifier) {
        if (!ranges && count > 1) Segments(listOf(false to "One file", true to "Separately"), separate, modifier, width = null, enabled = enabled) { on ->
            model.choose { it.picking(count).copy(separate = on) }
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        // On a phone turned sideways the pages need all the room there is: what stands around them scrolls with them.
        val low = maxHeight < 340.dp
        Column(Modifier.fillMaxSize()) {
            if (!low) Tabs()
            LazyVerticalGrid(
                GridCells.Adaptive(100.dp), Modifier.weight(1f).fillMaxWidth(), grid, contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(if (ranges) 0.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "file", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.centredColumn(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (low) Tabs()
                        Panel {
                            ChosenRow(file, enabled, onChange)
                            if (count > 1 && originals.docs.isNotEmpty()) {
                                RowDivider()
                                // None picked: every page becomes a file.
                                OriginalsChoice(originals, enabled, all = choice.holdsAll(count) || choice.isEveryPage(count))
                            }
                        }
                        Hint(
                            when {
                                count < 2 -> "This PDF has only one page, so there is nothing to split."
                                ranges -> "Tap the line between two pages to cut there. Tap it again to join them."
                                else -> "Tap the pages to take out. If you choose none, every page becomes a file."
                            }
                        )
                        if (file.hadPassword && count > 1) Hint("The new files have no password: anyone can open them.")
                        if (low) OneOrMany(Modifier.fillMaxWidth())
                    }
                }
                if (count < 2) return@LazyVerticalGrid
                if (ranges) {
                    PdfTools.ranges(count, choice.cuts).forEachIndexed { i, part ->
                        item(key = "part ${part.first()}", span = { GridItemSpan(maxLineSpan) }) { PartHeader(i, part) }
                        items(part, key = { it }) { n ->
                            CutPage(
                                model, file, n, cut = n + 1 in choice.cuts,
                                onCut = if (n < count - 1) ({ model.choose { it.tap(n + 1) } }) else null, enabled = enabled
                            )
                        }
                    }
                } else {
                    item(key = "picked", span = { GridItemSpan(maxLineSpan) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (picked.isEmpty()) "No pages chosen" else "${picked.size} of $count chosen",
                                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            fun all(pages: Set<Int>) = model.choose { it.picking(count).copy(picked = pages) }
                            TextButton(onClick = { all((0 until count).toSet()) }, enabled = enabled && picked.size < count) { Text("All") }
                            TextButton(onClick = { all(emptySet()) }, enabled = enabled && picked.isNotEmpty()) { Text("None") }
                        }
                    }
                    items(count, key = { it }) { n ->
                        PickPage(model, file, n, on = n in picked, enabled = enabled) { model.choose { it.picking(count).tap(n) } }
                    }
                }
            }
            Problem(message, model)
            if (!low) OneOrMany(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

/** Above the pages of one of the new files. */
@Composable
private fun PartHeader(index: Int, pages: List<Int>) = Text(
    buildAnnotatedString {
        withStyle(MaterialTheme.typography.titleSmall.toSpanStyle()) { append("File ${index + 1}") }
        append("  ")
        val which = if (pages.size == 1) "Page ${pages[0] + 1}" else "Pages ${pages.first() + 1}–${pages.last() + 1}"
        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(which) }
    },
    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 4.dp, top = 4.dp).semantics { heading() }
)

/** A page that is taken out or not. */
@Composable
private fun PickPage(model: PdfToolsModel, file: PdfFile, page: Int, on: Boolean, enabled: Boolean, onTap: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    SmallPage(
        model, file, page,
        Modifier
            .then(if (on) Modifier.border(2.dp, cs.primary, RoundedCornerShape(8.dp)) else Modifier)
            .toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = { onTap() })
            .semantics { contentDescription = "Page ${page + 1}" }
    ) {
        if (on) Box(
            Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(cs.primary), contentAlignment = Alignment.Center
        ) { Icon(Icons.Outlined.Check, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(16.dp)) }
    }
}

/** A page with the line after it, where a tap ([onCut]) cuts the file or joins it again; none after the last page. */
@Composable
private fun CutPage(model: PdfToolsModel, file: PdfFile, page: Int, cut: Boolean, onCut: (() -> Unit)?, enabled: Boolean) {
    val cs = MaterialTheme.colorScheme
    Box {
        SmallPage(model, file, page, Modifier.semantics { contentDescription = "Page ${page + 1}" }, Modifier.padding(end = CutSpace))
        // Wider than the space it stands in, for the finger; over the page, which does nothing.
        if (onCut != null) Box(
            Modifier
                .matchParentSize()
                .wrapContentWidth(Alignment.End)
                .width(48.dp)
                .toggleable(cut, enabled = enabled, role = Role.Checkbox, interactionSource = null, indication = null, onValueChange = { onCut() })
                .semantics { contentDescription = "Cut after page ${page + 1}" }
                .drawBehind {
                    val x = size.width - CutSpace.toPx() / 2
                    drawLine(
                        if (cut) cs.primary else cs.outline, Offset(x, 0f), Offset(x, size.height), if (cut) 3.dp.toPx() else 1.5.dp.toPx(),
                        pathEffect = if (cut) null else PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                    )
                }
        ) {
            if (cut) Box(
                Modifier.align(Alignment.CenterEnd).size(CutSpace).clip(CircleShape).background(cs.primary), contentAlignment = Alignment.Center
            ) { Icon(Icons.Outlined.ContentCut, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(14.dp)) }
        }
    }
}

/** A small picture of a page, its number below; [sheet] is for the picture, [over] is drawn on it. */
@Composable
private fun SmallPage(
    model: PdfToolsModel, file: PdfFile, page: Int, sheet: Modifier, modifier: Modifier = Modifier, over: @Composable BoxScope.() -> Unit = {}
) {
    val picture by produceState<ImageBitmap?>(null, file, page) { value = model.picture(file, page)?.asImageBitmap() }
    val cs = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(8.dp)).background(cs.surfaceContainerHigh).then(sheet),
            contentAlignment = Alignment.Center
        ) {
            picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(8.dp)) }
            over()
        }
        Text("${page + 1}", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp).clearAndSetSemantics {})
    }
}

/** A password for a file without one; for a file that has one, another or none. */
@Composable
private fun ProtectBody(file: PdfFile, message: String?, model: PdfToolsModel, scanned: Boolean, enabled: Boolean, choose: () -> Unit, modifier: Modifier) {
    val password by model.password
    val again by model.again
    val unprotect by model.unprotect.collectAsState()
    ToolBody(modifier) {
        message?.let { MessageCard(it) { model.say(null) } }
        ChosenFile(file, enabled, choose)
        if (file.hadPassword) {
            Hint("This file has a password. Change it, or remove it.")
            Segments(listOf(false to "Change", true to "Remove"), unprotect, Modifier.fillMaxWidth(), width = null, enabled = enabled) { model.unprotect.value = it }
        }
        if (unprotect) Hint(OPENS_FREELY)
        else PasswordFields(password, again, { model.password.value = it }, { model.again.value = it }, "Write the password down: without it nobody can open the file, PrintJet included.")
        if (scanned) Hint("If the new file takes the place of this scan, its pages can't be edited as a scan any more. Save it as a new file to keep both.")
    }
}

@Composable
private fun PasswordField(label: String, value: String, wrong: Boolean = false, focus: Boolean = false, onChange: (String) -> Unit) {
    var shown by remember { mutableStateOf(false) }
    val here = remember { FocusRequester() }
    if (focus) LaunchedEffect(Unit) { runCatching { here.requestFocus() } }
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().focusRequester(here), label = { Text(label) }, singleLine = true, isError = wrong,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton(onClick = { shown = !shown }) {
                Icon(if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = if (shown) "Hide password" else "Show password")
            }
        }
    )
}

/** A new password, twice. The line under it says at once when a letter can't be used, and [hint] until there is more to say. */
@Composable
private fun PasswordFields(password: String, again: String, onPassword: (String) -> Unit, onAgain: (String) -> Unit, hint: String) {
    val bad = if (password.isEmpty()) null else PdfTools.passwordProblem(password, password)
    PasswordField("Password", password, wrong = bad != null, onChange = onPassword)
    PasswordField("Password again", again, wrong = again.isNotEmpty() && again != password, onChange = onAgain)
    Hint(bad ?: if (password.isEmpty() || again.isEmpty()) hint else PdfTools.passwordProblem(password, again) ?: "The passwords match.")
}

/** Sets or removes the password a document gets when it is saved or shared. */
@Composable
fun SetPasswordDialog(isSet: Boolean, onSet: (String?) -> Unit, onDismiss: () -> Unit, hint: String = "Saved and shared PDFs open only with it. Printing isn't affected.") {
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val problem = PdfTools.passwordProblem(password, again)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PasswordFields(password, again, { password = it }, { again = it }, hint)
            }
        },
        confirmButton = { TextButton(onClick = { onSet(password) }, enabled = problem == null) { Text("Set") } },
        dismissButton = { TextButton(onClick = { if (isSet) onSet(null) else onDismiss() }) { Text(if (isSet) "Remove password" else "Cancel") } }
    )
}
