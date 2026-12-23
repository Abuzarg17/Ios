package app.printjet.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.printjet.ai.Claude
import app.printjet.docscan.DocScanModel
import app.printjet.docscan.Leaving
import app.printjet.docscan.ScanPanel
import app.printjet.files.AutoFolder
import app.printjet.files.FilePrefs
import app.printjet.files.Library
import app.printjet.scan.Fix
import app.printjet.scan.ScanPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The pages of a scan, one at a time, to be set as they should be: filter, crop, turn, size and
 * clean-up. Then Print, Save or Share. Pages come from the camera or from photos.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocScanScreen(doc: DocScanModel, host: ToolHost, onScanMore: () -> Unit, onAsk: (List<ScanPage>) -> Unit = {}) {
    val store by doc.store.collectAsState()
    val pages by store.pages.collectAsState()
    val editing by doc.editing.collectAsState()
    val finger by doc.finger.collectAsState()
    val making by doc.busy.collectAsState()
    val message by doc.message.collectAsState()
    val typed by doc.password.collectAsState()
    // Only a new scan has one.
    val password = typed.takeIf { editing == null }
    val goTo by doc.goTo.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { pages.size }
    // The pager itself is still past the end when the last page has just been deleted.
    val at = pager.currentPage.coerceAtMost(pages.lastIndex)
    val page = pages.getOrNull(at)
    var askPassword by remember { mutableStateOf(false) }
    var sizes by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ScanPage?>(null) }
    var clearing by remember { mutableStateOf(false) }
    // While Compare is held: the page without its clean-up.
    var bare by remember { mutableStateOf(false) }
    // A slider's place while it is moved, before it counts.
    var trying by remember(page?.id, page?.look) { mutableStateOf<Int?>(null) }

    LaunchedEffect(goTo, pages) {
        val to = pages.indexOfFirst { it.id == goTo }
        if (to >= 0) {
            pager.scrollToPage(to)
            doc.went()
        }
    }

    fun failed(e: Throwable) = doc.say(
        when {
            e is OutOfMemoryError -> "These pages are too big for this phone."
            e.message?.endsWith(".") == true -> e.message
            else -> "Couldn't make the PDF: ${e.message ?: e.javaClass.simpleName}"
        }
    )
    val library = remember { Library.of(context) }
    val sources = remember(pages, editing) { doc.sources }
    val secret = password != null || remember(pages, editing) { doc.isPrivate }
    /** Makes the PDF for another place in PrintJet, where it is as private as the document. */
    fun made(searchable: Boolean, then: (Uri) -> Unit) = scope.launch {
        runCatching { doc.buildPdf(searchable).also { library.madeFrom(it, doc.sources, secret = secret) } }
            .onSuccess { then(Uri.fromFile(it)) }.onFailure { if (it !is kotlinx.coroutines.CancellationException) failed(it) }
    }

    fun asIdCard(of: List<ScanPage>) {
        scope.launch(Dispatchers.Main.immediate) {
            try {
                openAsIdCard(context, of, host, doc.source, doc.isSecret)
                if (password != null) Toast.makeText(context, "This copy has no password. Protect adds one.", Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                doc.say("The pages couldn't be opened as an ID card. The phone may be full.")
            } catch (e: OutOfMemoryError) {
                failed(e)
            }
        }
    }

    val output = rememberOutput(
        host, doc::say,
        names = { listOf("${doc.name}.pdf") },
        from = sources.filterNot { it.isFolder }.map(library::uriOf),
        place = editing?.let { d -> library.tree[d.id] }?.let(library::uriOf),
        secret = secret,
        // A scan of cards or passports alone is kept with those of their own tool.
        auto = doc.papers.typeOf(pages)?.folder ?: AutoFolder.SCANS,
        identity = pages.any(doc.papers::isIdentity),
        side = doc::side,
        pages = doc::order,
        version = editing?.changed,
        mark = doc::asPrivate,
        onSaved = doc::kept,
        make = { listOf(doc.buildPdf(searchable = true)) }
    )
    val pictures = rememberPictures(doc::say, limit = 50) { files -> doc.addPages(files.map(Uri::fromFile), findPaper = true) }
    val camera = { doc.retake(null); onScanMore() }
    var cameras by rememberSaveable { mutableStateOf(false) }
    if (cameras) CameraDialog({ cameras = false })
    SideEffect { doc.saving = output.working }
    DisposableEffect(doc) { onDispose { doc.saving = false } }
    val busy = making ?: "Saving".takeIf { output.working }
    val can = pages.isNotEmpty() && busy == null
    val crop = doc.crop

    when {
        crop != null -> ScanCropScreen(doc, crop)
        doc.panel == ScanPanel.ORDER && pages.isNotEmpty() -> PageOrder(pages, onBack = { doc.back() }, onMove = doc::move) { p ->
            doc.panel = null
            scope.launch { pager.scrollToPage(pages.indexOf(p).coerceAtLeast(0)) }
        }
        else -> Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { if (!doc.back()) host.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                title = { Text(editing?.let { docTitle(library.tree[it.id] ?: it) } ?: if (pages.isEmpty()) "Scan document" else "Scan", style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    if (pages.isEmpty()) Menu(busy == null) { close -> DropdownMenuItem(text = { Text("Camera for photos") }, onClick = { close(); cameras = true }) }
                    if (pages.isNotEmpty()) {
                        if (pages.size > 1) IconButton(onClick = { doc.panel = ScanPanel.ORDER }, enabled = busy == null) { Icon(Icons.Outlined.GridView, contentDescription = "All pages, and their order") }
                        IconButton(onClick = { made(searchable = true) { host.open(Tool.SHARE, listOf(it)) } }, enabled = can) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
                        Menu(busy == null) { close ->
                            @Composable
                            fun item(label: String, onClick: () -> Unit) = DropdownMenuItem(text = { Text(label) }, onClick = { close(); onClick() })
                            item("Get text") { made(searchable = false) { host.open(Tool.TEXT, listOf(it)) } }
                            for ((label, tool) in listOf("Sign" to Tool.SIGN, "Add watermark" to Tool.WATERMARK)) item(label) {
                                made(searchable = password == null) {
                                    host.open(tool, listOf(it))
                                    if (password != null) Toast.makeText(context, "This copy has no password. Protect adds one.", Toast.LENGTH_LONG).show()
                                }
                            }
                            item("Camera for photos") { cameras = true }
                            item("Make an ID card page") { asIdCard(pages) }
                            if (Claude.available) item("Ask AI") { onAsk(pages) }
                            if (editing == null) {
                                item(if (password == null) "Set password" else "Change password") { askPassword = true }
                                item("Remove all pages") { clearing = true }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
            Box(Modifier.fillMaxWidth().height(3.dp)) { if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth()) }
            message?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { doc.say(null) } } }
            Box(Modifier.centredColumn().padding(horizontal = 16.dp)) { IdPaperHint(pages, doc.papers, doc.reader, onOpen = ::asIdCard) }
            pages.firstOrNull { it.id == finger && Fix.FINGERS !in it.fixes }?.let { p ->
                Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    FingerHint(pages.indexOf(p) + 1, busy == null, onNo = doc::fingerAnswered) { doc.fingerAnswered(); doc.cleanUp(p, Fix.FINGERS) }
                }
            }

            if (page == null) {
                ToolBody(Modifier.weight(1f)) {
                    if (busy == null) EmptyState(
                        Icons.Outlined.DocumentScanner, "No pages yet",
                        "Scan paper with the camera. The edges are found and each page is straightened.",
                        Modifier.fillMaxWidth()
                    ) {
                        Button(onClick = camera) { Text("Scan pages") }
                        TextButton(onClick = pictures.gallery) { Text("Use photos") }
                    }
                }
                return@Column
            }

            val shown = page.copy(look = trying?.let { page.look.copy(strength = it) } ?: page.look, fixes = if (bare) emptySet() else page.fixes)
            WorkArea(
                Modifier.weight(1f),
                picture = {
                    Pager(pager, pages, shown, Modifier.weight(1f)) {
                        if (busy == null) ApplyToAll(doc, Modifier.align(Alignment.BottomCenter))
                        Stoppable(doc, Modifier.align(Alignment.BottomCenter))
                    }
                    if (pages.size > 1) Text(
                        "${at + 1} of ${pages.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 4.dp)
                    )
                },
                footer = {
                    if (doc.panel == null) ToolFooter(
                        title = busy?.let { "$it…" } ?: if (pages.size == 1) "1 page" else "${pages.size} pages",
                        subtitle = listOfNotNull(page.look.mode.label, page.size?.label, "Password".takeIf { password != null }).joinToString(" · ")
                    ) {
                        OutlinedButton(onClick = { made(searchable = false) { it.path?.let { p -> host.print(java.io.File(p)) } } }, enabled = can) {
                            Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp))
                        }
                        SaveButton(output, can)
                    }
                }
            ) {
                when (doc.panel) {
                    ScanPanel.COLOUR -> ColourPanel(doc, page, trying ?: page.look.strength, onTry = { trying = it })
                    ScanPanel.CLEAN_UP -> CleanUpPanel(doc, page, pages, busy == null) { bare = it }
                    else -> PageTools(
                        onCamera = camera, onPhotos = pictures.gallery, enabled = busy == null,
                        onColour = { doc.panel = ScanPanel.COLOUR },
                        onCrop = { doc.openCrop(page.id) },
                        onTurn = { doc.rotate(page, 90) },
                        onCleanUp = { doc.panel = ScanPanel.CLEAN_UP },
                        onSize = { sizes = true },
                        onRetake = { doc.retake(page); onScanMore() },
                        onDelete = { deleting = page }
                    )
                }
            }
        }
    }

    if (sizes && page != null) PageSizeSheet(doc, page) { sizes = false }
    if (askPassword) SetPasswordDialog(password != null, onSet = { doc.setPassword(it); askPassword = false }, onDismiss = { askPassword = false })
    deleting?.let { p ->
        val whole = editing?.takeIf { pages.size == 1 }
        if (whole == null) Question("Delete page?", "This page and its picture are removed from the scan.", "Delete", onDismiss = { deleting = null }) { doc.remove(p) }
        else Question(
            "Delete “${(library.tree[whole.id] ?: whole).name}”?", "This is its only page. " + if (FilePrefs.bin(context)) "The document goes to the bin." else "The document is deleted for good.",
            "Delete", onDismiss = { deleting = null }
        ) { doc.deleteDocument(host.back) }
    }
    if (clearing) Question("Remove all pages?", "The pages of this scan are deleted.", "Remove", onDismiss = { clearing = false }) { doc.clear() }
    if (doc.noRoom) Question("The phone is full", "There is no room for more pages. Delete something you no longer need, then scan again.", "Open storage", onDismiss = { doc.noRoom = false }) {
        runCatching { context.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }.onFailure { doc.say("Open the phone's settings and look for Storage.") }
    }
    when (doc.leaving) {
        Leaving.CROP -> Question("Discard changes?", "The new crop isn't saved.", "Discard", onDismiss = { doc.leaving = null }) { doc.dropCrop() }
        Leaving.DOCUMENT -> AlertDialog(
            onDismissRequest = { doc.leaving = null },
            title = { Text("Leave without saving?") },
            text = { Text(if (editing != null) "The changes to these pages will be lost." else "These pages are private, so they aren't kept here.") },
            confirmButton = { TextButton(onClick = { doc.leaving = null; if (editing != null) output.replace() else output.keep() }, enabled = can) { Text("Save") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { doc.leaving = null }) { Text("Cancel") }
                    TextButton(onClick = { doc.leaving = null; doc.discard(); host.back() }) { Text("Leave") }
                }
            }
        )
        Leaving.SAVING -> Question("Stop saving?", "The document isn't in My files yet.", "Stop", onDismiss = { doc.leaving = null }) { host.back() }
        null -> {}
    }
}

/** A photo just added has a finger in it. */
@Composable
private fun FingerHint(page: Int, enabled: Boolean, onNo: () -> Unit, onRemove: () -> Unit) = Panel {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
        Text("There seems to be a finger at the edge of page $page.", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.align(Alignment.End)) {
            TextButton(onClick = onNo) { Text("Leave it") }
            TextButton(onClick = onRemove, enabled = enabled) { Text("Remove") }
        }
    }
}

@Composable
private fun Menu(enabled: Boolean, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) { Icon(Icons.Outlined.MoreVert, contentDescription = "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { items { open = false } }
    }
}

/** The pages side by side; two fingers enlarge one. [shown] is the current one as it looks right now. */
@Composable
private fun Pager(pager: PagerState, pages: List<ScanPage>, shown: ScanPage, modifier: Modifier, over: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    Box(modifier.fillMaxWidth()) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { pages.getOrNull(it)?.id ?: it }, beyondViewportPageCount = 1) { n ->
            val p = pages.getOrNull(n) ?: return@HorizontalPager
            val bmp = pageBitmap(if (p.id == shown.id) shown else p, PREVIEW)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (bmp == null) CircularProgressIndicator() else {
                    val zoom = rememberZoom()
                    val line = MaterialTheme.colorScheme.outlineVariant
                    ZoomPicture(bmp, "Page ${n + 1}", zoom = zoom, canMove = zoom.level > 1f, margin = 16.dp) {
                        val at = zoom.corner
                        drawRect(line, Offset(at.x, at.y), Size(bmp.width * zoom.scale, bmp.height * zoom.scale), style = Stroke(1.dp.toPx()))
                    }
                }
            }
        }
        over()
    }
}

private const val PREVIEW = 1400

/** Shows shortly after a change that the other pages could have too; asks before it changes them. */
@Composable
private fun ApplyToAll(doc: DocScanModel, modifier: Modifier) {
    val offer by doc.offer.collectAsState()
    var ready by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(offer != null) {
        ready = false
        if (offer != null) {
            delay(400)
            ready = true
        }
    }
    if (offer != null && ready) FilledTonalButton(onClick = { asking = true }, modifier.padding(bottom = 8.dp)) { Text("Apply to all") }
    if (asking) Question("Apply to all pages?", "Every page of this scan gets this change.", "Apply", onDismiss = { asking = false }) { doc.applyToAll() }
}

/** A question with one thing to do and Cancel. */
@Composable
internal fun Question(title: String, text: String, action: String, onDismiss: () -> Unit, onAction: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = { onDismiss(); onAction() }) { Text(action) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
)

@Composable
private fun PageTools(
    onCamera: () -> Unit, onPhotos: () -> Unit, enabled: Boolean, onColour: () -> Unit, onCrop: () -> Unit, onTurn: () -> Unit,
    onCleanUp: () -> Unit, onSize: () -> Unit, onRetake: () -> Unit, onDelete: () -> Unit
) {
    ToolRow {
        var adding by remember { mutableStateOf(false) }
        Box {
            SheetAction(Icons.Outlined.AddAPhoto, "Add", enabled) { adding = true }
            DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                DropdownMenuItem(text = { Text("Scan more") }, leadingIcon = { Icon(Icons.Outlined.CameraAlt, null) }, onClick = { adding = false; onCamera() })
                DropdownMenuItem(text = { Text("From photos") }, leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, null) }, onClick = { adding = false; onPhotos() })
            }
        }
        SheetAction(Icons.Outlined.Palette, "Colour", enabled, onClick = onColour)
        SheetAction(Icons.Outlined.Crop, "Crop", enabled, onClick = onCrop)
        SheetAction(Icons.AutoMirrored.Outlined.RotateRight, "Turn", enabled, onClick = onTurn)
        SheetAction(Icons.Outlined.AutoFixHigh, "Clean up", enabled, onClick = onCleanUp)
        SheetAction(Icons.Outlined.AspectRatio, "Size", enabled, onClick = onSize)
        SheetAction(Icons.Outlined.Replay, "Retake", enabled, onClick = onRetake)
        SheetAction(Icons.Outlined.Delete, "Delete", enabled, tint = MaterialTheme.colorScheme.error, onClick = onDelete)
    }
}
