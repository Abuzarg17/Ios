package app.printjet.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.BrandingWatermark
import androidx.compose.material.icons.outlined.CallToAction
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.HideSource
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Interests
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.TextSnippet
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.ai.Claude
import app.printjet.convert.Converters
import app.printjet.files.Doc
import app.printjet.files.FilesModel
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.receipt.ReceiptData
import app.printjet.scan.ScanFiles
import app.printjet.scan.ScanImaging
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is said once when a document opens, such as that it was imported. */
object DocNotes {
    private val waiting = ConcurrentHashMap<String, String>()

    fun say(id: String, text: String) {
        waiting[id] = text
    }

    internal fun take(id: String): String? = waiting.remove(id)
}

/** A document of My files, open to read; its tools and menu. [onClose] goes back to the list. */
@Composable
fun DocScreen(doc: Doc, model: FilesModel, host: ToolHost, viewer: DocModel = viewModel(), onClose: () -> Unit) {
    val shown by viewer.view.collectAsState()
    val busy by viewer.busy.collectAsState()
    val trying by viewer.trying.collectAsState()
    val locked by viewer.locked.collectAsState()
    val note by viewer.note.collectAsState()
    val docs by model.library.docs.collectAsState()
    val context = LocalContext.current
    val covered = LocalCovered.current
    val view = if (viewer.id == doc.id) shown else DocView.Opening
    val pages = (view as? DocView.Pages)?.pages

    // Whatever is opened with the document starts at the page that is being read.
    val uri = model.library.uriOf(doc)
    val tools = remember(host, viewer, uri) {
        fun leave(files: List<Uri>) {
            if (files.singleOrNull() == uri && viewer.view.value is DocView.Pages) PageInView.leave(uri, viewer.page)
        }
        // A place that was found in this document: it is open already, so only its page has to come.
        fun show(id: String) {
            if (id != doc.id) return host.show(id)
            val page = PageInView.take(uri)
            (viewer.view.value as? DocView.Pages)?.let { viewer.go(page.coerceAtMost(it.pages.count - 1)) }
        }
        ToolHost(host.back, host.print, { t, f -> leave(f); host.open(t, f) }, { s, f -> leave(f); host.start(s, f) }, { show(it) }, host.showAround, host.printCopy)
    }

    LaunchedEffect(doc.id, doc.changed, doc.size) { viewer.show(doc) }
    LaunchedEffect(doc.id) { DocNotes.take(doc.id)?.let { viewer.say(it) } }
    LaunchedEffect(view) { if (view is DocView.Office && tellOnce(context)) viewer.say("This kind of file can be read here, but not changed.") }
    // It stays open behind another tab or the app PIN, and while the phone is turned.
    DisposableEffect(viewer) {
        onDispose { if (model.shown.value?.let { model.library.tree[it] } == null) viewer.close() }
    }

    BackHandler {
        when {
            viewer.marks != null -> viewer.marks = null
            viewer.reading -> viewer.reading = false
            viewer.picked != null -> viewer.picked = null
            else -> onClose()
        }
    }

    val press = { page: Int, at: Offset, near: Float -> viewer.mark(doc, page, at, near) }
    Box(Modifier.fillMaxSize()) {
        when {
            pages != null && viewer.reading -> DocReading(viewer, pages, press)
            pages != null && viewer.picked != null -> DocSelect(
                doc, viewer, pages, docs, busy != null, tools,
                onShare = { which -> viewer.file(doc, which) { host.open(Tool.SHARE, listOf(Uri.fromFile(it))) } }, onGone = onClose
            )
            else -> OpenDocument(doc, view, viewer, model, tools, busy != null, covered, press, onClose)
        }
        if (viewer.looking != null) Looking(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 88.dp))
        val messages = remember { SnackbarHostState() }
        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (viewer.reading) 56.dp else 72.dp))
        LaunchedEffect(note) {
            val n = note ?: return@LaunchedEffect
            val answer = messages.showSnackbar(n.text, n.action, duration = if (n.action == null) SnackbarDuration.Short else SnackbarDuration.Long)
            viewer.said(n)
            if (answer == SnackbarResult.ActionPerformed) n.run()
        }
    }
    // Not over a tool that has just given it a password.
    if (viewer.id == doc.id && !covered) locked?.let { UnlockDialog(it, true, "Cancel", trying, { typed -> viewer.unlock(doc, typed) }, onClose) }
}

/** Shown from the long press on until the word is marked. */
@Composable
private fun Looking(modifier: Modifier) = Surface(
    shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 3.dp, modifier = modifier
) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.inverseOnSurface)
        Text("Reading this page…", style = MaterialTheme.typography.labelLarge)
    }
}

/** True the first time only. */
private fun tellOnce(context: Context): Boolean = ReadingPrefs.prefs(context).let { p ->
    !p.getBoolean("toldReadOnly", false).also { if (!it) p.edit().putBoolean("toldReadOnly", true).apply() }
}

/** The bar with the menu, the tools above and below, and the document between them. */
@Composable
private fun OpenDocument(
    doc: Doc, view: DocView, viewer: DocModel, model: FilesModel, host: ToolHost, busy: Boolean, covered: Boolean,
    onLongPress: (Int, Offset, Float) -> Unit, onClose: () -> Unit
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val pages = (view as? DocView.Pages)?.pages
    val wide = maxWidth >= 600.dp
    // Enough for the hint and still something of the document.
    val high = maxHeight >= if (isTextLarge()) 640.dp else 480.dp
    var locking by rememberSaveable { mutableStateOf(false) }
    var going by rememberSaveable { mutableStateOf(false) }
    val actions = rememberDocActions(model, host)
    /** For a button that does the same as an entry of the menu. */
    fun menu(title: String) = actions.menu(listOf(doc)).firstOrNull { it.title == title }?.run?.invoke()
    val listen = rememberListen(host)
    val context = LocalContext.current
    // Looked up again when a tool over it has gone: that may have read the receipt.
    val receipt = remember(doc.id, doc.changed, covered) { Tool.RECEIPT in Tool.all && ReceiptData.has(model.library, doc) }
    val top = topButtons(doc, viewer, model.library, host, pages != null, receipt) { locking = true }
    // A new state for new pages: they open where the old ones were left.
    val list = remember(pages) { LazyListState(viewer.page) }
    LaunchedEffect(list, viewer.target) {
        viewer.target?.let { list.scrollToItem(it) }
        viewer.target = null
    }

    ToolScaffold(docTitle(doc), onClose, busy || view is DocView.Opening, actions = {
        if (wide) for (b in top) IconButton(b.run, enabled = b.enabled && !busy) { Icon(b.icon, contentDescription = b.title) }
        if (pages != null || view is DocView.Office) IconButton({ viewer.print(doc, host.print) }, enabled = !busy) { Icon(Icons.Outlined.Print, contentDescription = "Print") }
        if (doc.kind == Kind.PDF) IconButton({ host.open(Tool.SHARE, listOf(model.library.uriOf(doc))) }, enabled = pages != null && !busy) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
        DocMenu(doc, actions, !busy, { viewer.print(doc, host.print) }, if ((pages?.count ?: 0) > 1) ({ going = true }) else null)
    }, onTitle = { if (!busy) menu(RENAME) }) {
        if (!wide) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            for (b in top) TextButton(b.run, enabled = b.enabled && !busy) {
                Icon(b.icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(b.title, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
            }
        }
        if (doc.kind != Kind.PDF && (view as? DocView.Not)?.gone != true) Text(
            "${doc.extension.uppercase().ifEmpty { "File" }} · ${Formatter.formatShortFileSize(context, doc.size)}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 17.dp, end = 17.dp, bottom = 6.dp)
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val tap = { page: Int? ->
                if (viewer.marks != null) viewer.marks = null
                else {
                    page?.let { viewer.page = it }
                    viewer.reading = true
                }
            }
            when (view) {
                DocView.Opening -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is DocView.Pages -> if (doc.kind == Kind.PICTURE) {
                    OnePage(view.pages, 0, viewer.marks, { tap(0) }, { viewer.marks = it }, onLongPress, "Show full screen")
                } else DocStripView(
                    view.pages, list, viewer.marks, { viewer.page = it }, tap, { viewer.marks = it }, onLongPress, "Show full screen",
                    onScroll = { viewer.before = null }, onPlace = { going = true },
                    tail = { OutlinedButton({ host.start(Shortcut.ADD_PAGE, listOf(model.library.uriOf(doc))) }, enabled = !busy) { ButtonFace(Icons.Outlined.Add, "Add page") } }
                )
                is DocView.Media -> DocPlayerView(view.player, covered) { viewer.say(it) }
                is DocView.Archive -> ArchiveView(view.list)
                DocView.Office -> OfficeView(model.library.fileOf(doc), Modifier.fillMaxSize()) { OtherApp(doc, model.library, viewer) }
                is DocView.Not -> NotShown(doc, view, model.library, viewer, onClose)
            }
            viewer.before?.let { p ->
                FilledTonalButton({ viewer.go(p, back = true) }, Modifier.align(Alignment.BottomCenter).padding(12.dp)) { Text("Back to page ${p + 1}") }
                val slow = LocalAccessibilityManager.current
                LaunchedEffect(p, viewer) {
                    // Longer for who has asked the phone for more time.
                    delay(slow?.calculateRecommendedTimeoutMillis(BACK_FOR, containsText = true, containsControls = true) ?: BACK_FOR)
                    viewer.before = null
                }
            }
        }
        if (high && (view is DocView.Pages || view is DocView.Office)) ListenHint(doc, Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp))
        DocBar(
            if (doc.kind == Kind.PDF) pdfTools(doc, model.library, host, listen, pages != null && !busy)
            else fileTools(doc, view, model.library, host, listen, !busy) { if ((view as? DocView.Not)?.gone == true) viewer.remove(doc, onClose) else menu(DELETE) }
        )
    }

    if (locking) LockDialog(doc) { locking = false }
    if (going && pages != null) GoToPage(pages.count, { going = false }) { p ->
        going = false
        viewer.go(p)
    }
}

/** How long the way back from "Go to page" is offered; it goes earlier when the user scrolls. */
private const val BACK_FOR = 3_000L

/** Entries of the menu: a tap on the name renames, the lower row deletes, and Print is this screen's own. */
private const val RENAME = "Rename"
private const val DELETE = "Delete"
private const val PRINT = "Print"

@Composable
private fun ButtonFace(icon: ImageVector, text: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Text(text, Modifier.padding(start = 8.dp))
}

private fun topButtons(doc: Doc, viewer: DocModel, library: Library, host: ToolHost, ready: Boolean, receipt: Boolean, onLock: () -> Unit): List<BarButton> {
    val it = listOf(library.uriOf(doc))
    val isPdf = doc.kind == Kind.PDF
    return listOfNotNull(
        BarButton("Select pages", Icons.Outlined.Checklist, ready) { viewer.marks = null; viewer.picked = emptySet() }.takeIf { isPdf },
        BarButton("Add page", Icons.Outlined.NoteAdd, ready) { host.start(Shortcut.ADD_PAGE, it) }.takeIf { isPdf },
        if (doc.lock == null) BarButton("Lock", Icons.Outlined.Lock, run = onLock) else BarButton("Unlock", Icons.Outlined.LockOpen, run = onLock),
        BarButton("Get text", Icons.Outlined.TextSnippet, ready) { host.open(Tool.TEXT, it) }.takeIf { doc.kind in Tool.TEXT.takes },
        BarButton("Ask AI", Icons.Outlined.AutoAwesome, ready) { host.open(Tool.ASK, it) }.takeIf { isPdf && Claude.available },
        BarButton("Receipt data", Icons.AutoMirrored.Outlined.ReceiptLong, ready) { host.open(Tool.RECEIPT, it) }.takeIf { receipt }
    )
}

/** The row under a PDF. */
private fun pdfTools(doc: Doc, library: Library, host: ToolHost, listen: (Uri) -> Unit, ready: Boolean): List<BarButton> {
    val it = listOf(library.uriOf(doc))
    fun tool(title: String, icon: ImageVector, t: Tool) = BarButton(title, icon, ready) { host.open(t, it) }
    fun part(title: String, icon: ImageVector, s: Shortcut) = BarButton(title, icon, ready) { host.start(s, it) }
    return listOfNotNull(
        tool("Sign", Icons.Outlined.Draw, Tool.SIGN),
        part("Text", Icons.Outlined.TextFields, Shortcut.ADD_TEXT),
        tool("Adjust", Icons.Outlined.DocumentScanner, Tool.DOC_SCAN).takeIf { doc.scanned },
        part("Image", Icons.Outlined.Image, Shortcut.ADD_IMAGE),
        tool("Select", Icons.Outlined.SelectAll, Tool.EDIT),
        part("Forms", Icons.Outlined.EditNote, Shortcut.FORMS),
        BarButton("Listen", Icons.AutoMirrored.Outlined.VolumeUp, ready) { listen(it[0]) },
        tool("Translate", Icons.Outlined.Translate, Tool.TRANSLATE).takeIf { Claude.available },
        part("Hide", Icons.Outlined.HideSource, Shortcut.HIDE),
        part("Mark up", Icons.Outlined.BorderColor, Shortcut.MARK_UP),
        part("Blur", Icons.Outlined.BlurOn, Shortcut.BLUR),
        part("Shapes", Icons.Outlined.Interests, Shortcut.SHAPES),
        tool("Watermark", Icons.Outlined.BrandingWatermark, Tool.WATERMARK),
        part("Footer", Icons.Outlined.CallToAction, Shortcut.FOOTER),
        part("Numbering", Icons.Outlined.Pin, Shortcut.NUMBERING)
    )
}

/** The row under any other file. */
private fun fileTools(doc: Doc, view: DocView, library: Library, host: ToolHost, listen: (Uri) -> Unit, ready: Boolean, onDelete: () -> Unit): List<BarButton> {
    val it = listOf(library.uriOf(doc))
    val there = ready && (view as? DocView.Not)?.gone != true
    fun tool(title: String, icon: ImageVector, t: Tool, run: () -> Unit = { host.open(t, it) }) =
        BarButton(title, icon, there, run = run).takeIf { t.canTake(doc) }
    return listOfNotNull(
        tool("Share", Icons.Outlined.Share, Tool.SHARE),
        tool("Unpack", Icons.Outlined.Unarchive, Tool.ZIP).takeIf { !Archives.isForeign(doc.extension) },
        tool("Ask AI", Icons.Outlined.AutoAwesome, Tool.ASK),
        tool("Listen", Icons.AutoMirrored.Outlined.VolumeUp, Tool.LISTEN) { listen(it[0]) },
        tool("Convert", Icons.Outlined.SwapHoriz, Tool.CONVERT).takeIf { Converters.formats(doc.kind, doc.extension).isNotEmpty() },
        BarButton("Delete", Icons.Outlined.Delete, ready, isDanger = true, run = onDelete)
    )
}

/** The menu of the list, and "Go to page" beside "Rename". Its Print is the one of the bar: a PDF that was opened with its password doesn't ask for it again. */
@Composable
private fun DocMenu(doc: Doc, actions: DocActions, enabled: Boolean, onPrint: () -> Unit, onGoTo: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }, enabled = enabled) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
        DropdownMenu(open, { open = false }) {
            val all = actions.menu(listOf(doc)).map { if (it.title == PRINT) DocAction(it.title, it.icon, onPrint) else it }.toMutableList()
            if (onGoTo != null) all.add(all.indexOfFirst { it.title == RENAME }.takeIf { it >= 0 }?.plus(1) ?: all.size, DocAction("Go to page", Icons.Outlined.FormatListNumbered, onGoTo))
            for (a in all) DropdownMenuItem(text = { Text(a.title) }, leadingIcon = { Icon(a.icon, contentDescription = null) }, onClick = { open = false; a.run() })
        }
    }
}

@Composable
private fun GoToPage(count: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    val page = pageOf(typed, count)
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to page") },
        text = {
            OutlinedTextField(
                typed, { typed = it.filter(Char::isDigit).take(6) }, singleLine = true, label = { Text("1 to $count") }, isError = typed.isNotEmpty() && page == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { page?.let(onGo) }),
                modifier = Modifier.focusRequester(focus)
            )
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        },
        confirmButton = { TextButton({ page?.let(onGo) }, enabled = page != null) { Text("Go") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun NotShown(doc: Doc, view: DocView.Not, library: Library, viewer: DocModel, onClose: () -> Unit) =
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        EmptyState(if (view.gone) Icons.AutoMirrored.Outlined.InsertDriveFile else doc.kind.look, doc.fileName, view.why) {
            if (view.gone) Button({ viewer.remove(doc, onClose) }) { Text("Remove from My files") } else OtherApp(doc, library, viewer)
        }
    }

/** For a file that can't be shown here. */
@Composable
private fun OtherApp(doc: Doc, library: Library, viewer: DocModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Button({
        scope.launch(Dispatchers.Main.immediate) {
            try {
                openElsewhere(context, library.fileOf(doc), Kind.mime(doc.extension))
            } catch (e: IOException) {
                viewer.say("The file couldn't be handed over. Is the phone's storage full?")
            } catch (e: ActivityNotFoundException) {
                viewer.say("No app on this phone can open this file.")
            }
        }
    }) { Text("Open in another app") }
}

/** Another app gets a copy, never the file itself. */
private suspend fun openElsewhere(context: Context, file: File, mime: String) {
    val copy = withContext(Dispatchers.IO) { file.copyTo(File(ScanImaging.sharedDir(context), file.name), overwrite = true) }
    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(ScanFiles.uriFor(context, copy), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}
