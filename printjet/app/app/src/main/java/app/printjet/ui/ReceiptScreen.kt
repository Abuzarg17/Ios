package app.printjet.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.printjet.camera.CameraMode
import app.printjet.files.AutoFolder
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.receipt.Field
import app.printjet.receipt.Item
import app.printjet.receipt.Opened
import app.printjet.receipt.Receipt
import app.printjet.receipt.ReceiptModel
import app.printjet.receipt.SavedReceipts
import app.printjet.receipt.Section
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Amounts and items of a receipt, with the AI. */
@Composable
fun ReceiptScreen(model: ReceiptModel, host: ToolHost) {
    val opened by model.opened.collectAsState()
    val locked by model.locked.collectAsState()
    val busy by model.busy.collectAsState()
    val o = opened
    var leave by remember { mutableStateOf(false) }
    // One opened from My files goes back there; one chosen here, to where it was chosen.
    val back = when {
        o?.isUnsaved == true -> ({ leave = true })
        o?.fromStart == true -> model::close
        else -> host.back
    }
    BackHandler(enabled = o?.fromStart == true) { back() }
    when {
        o == null -> Start(model, host)
        o.receipts.isEmpty() -> Unread(model, o, back)
        else -> Data(model, o, host, back)
    }
    if (leave) AlertDialog(
        onDismissRequest = { leave = false },
        title = { Text("Leave without these pages?") },
        text = { Text("They aren't in My files yet and would be lost.") },
        confirmButton = { TextButton(onClick = { leave = false; model.close() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { leave = false }) { Text("Stay") } }
    )
    locked?.let { UnlockDialog(it, busy == null, "Cancel", model::unlock, model::skipLocked) }
}

/**
 * What has just happened and what can be done about it. It stands above the part that scrolls: a
 * line in a list is out of sight when the list has moved, and so is one that comes in above it.
 * With large letters it scrolls by itself and leaves the rest of the screen to the receipt.
 */
@Composable
private fun Notes(model: ReceiptModel, content: @Composable ColumnScope.() -> Unit = {}) {
    val message by model.message.collectAsState()
    val reading by model.reading.collectAsState()
    val busy by model.busy.collectAsState()
    val most = LocalConfiguration.current.screenHeightDp.dp * 0.4f
    Column(Modifier.heightIn(max = most).verticalScroll(rememberScrollState()).centredColumn().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        message?.let { MessageCard(it) { model.say(null) } }
        if (reading) Note("${busy ?: "Reading"}…", "Cancel", onClick = model::stop) else content()
        Spacer(Modifier.height(4.dp))
    }
}

/** A sentence, however long, with its button. */
@Composable
private fun Note(text: String, action: String, enabled: Boolean = true, onClick: () -> Unit) = Panel {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
        TextButton(onClick = onClick, enabled = enabled) { Text(action) }
    }
}

/** A document's name as it is now: a new scan gets one from the AI a moment later. */
@Composable
private fun nameOf(o: Opened): String {
    val context = LocalContext.current
    val docs by remember { Library.of(context) }.docs.collectAsState()
    return docs.firstOrNull { it.id == o.doc?.id }?.let { docTitle(it) } ?: o.name
}

@Composable
private fun Start(model: ReceiptModel, host: ToolHost) {
    val busy by model.busy.collectAsState()
    val saved by model.saved.collectAsState()
    val context = LocalContext.current
    val docs by remember { Library.of(context) }.docs.collectAsState()
    LaunchedEffect(docs) { model.findSaved() }
    val pictures = rememberPictures(model::say, limit = 20, mode = CameraMode.RECEIPT, onPictures = model::add)
    val choose = rememberFilePicker(setOf(Kind.PDF, Kind.PICTURE), several = true) { model.open(it, fromStart = true) }
    val table = rememberOutput(host, model::say, { listOf(model.tableName) }) { listOf(model.table()) }

    // What was said about the pictures before isn't about the next ones.
    fun ask(launch: () -> Unit) {
        model.say(null)
        launch()
    }

    ToolScaffold("Receipts", host.back, busy != null || table.working) {
        Notes(model)
        ToolBody(Modifier.weight(1f).navigationBarsPadding()) {
            EmptyState(
                Icons.AutoMirrored.Outlined.ReceiptLong, "Read a receipt", "Get the shop, the items and the amounts from the picture of a receipt.", Modifier.fillMaxWidth()
            ) {
                Button(onClick = { ask(pictures.scanner) }, enabled = busy == null) { Text("Scan a receipt") }
                TextButton(onClick = { ask(pictures.gallery) }, enabled = busy == null) { Text("Choose photos") }
                TextButton(onClick = choose, enabled = busy == null) { Text("Choose a file") }
            }
            Hint("Lay each receipt flat and scan it on a page of its own. New receipts are kept in My files, in the folder “${AutoFolder.RECEIPTS.title}”.")
            if (saved.isNotEmpty()) {
                SectionHeader("Your receipts") {
                    if (saved.any { it.receipts.isNotEmpty() }) TextButton(onClick = table.share, enabled = busy == null && !table.working) { Text("Excel table") }
                }
                Panel {
                    saved.forEachIndexed { i, s ->
                        if (i > 0) RowDivider()
                        Row2(title(s), detail(s), onClick = { model.openSaved(s) })
                    }
                }
            }
        }
    }
}

private fun title(s: SavedReceipts) = s.receipts.firstOrNull()?.get(Field.MERCHANT).orEmpty().ifEmpty { s.doc.name }

private fun detail(s: SavedReceipts): String {
    val r = s.receipts
    if (r.isEmpty()) return if (s.isRead) "No receipt found" else "Not read yet"
    return listOf(r[0][Field.DATE], r[0][Field.TOTAL], when (r.size) { 1 -> ""; 2 -> "1 more"; else -> "${r.size - 1} more" }).filter { it.isNotEmpty() }.joinToString(" · ")
}

private fun pages(n: Int) = if (n == 1) "1 page" else "$n pages"

/** The pages of a document of which nothing was read yet. */
@Composable
private fun Unread(model: ReceiptModel, o: Opened, onBack: () -> Unit) {
    val busy by model.busy.collectAsState()
    var large by remember { mutableStateOf<Int?>(null) }
    ToolScaffold("Receipts", onBack, busy != null) {
        Notes(model) { if (o.isUnsaved) Note("Not in My files yet", "Save", busy == null, model::keepNow) }
        // One page is as large as can be seen whole, with the hint above it; several fill the window.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) { LazyVerticalGrid(
            if (o.pages == 1) GridCells.Fixed(1) else GridCells.Adaptive(150.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = if (o.pages == 1) sidePadding(maxWidth, max = ((maxHeight - 96.dp) * 0.75f).coerceAtLeast(240.dp)) else 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Hint(
                    (if (o.pages == 1) "To be read, the picture is sent" else "To be read, the pictures of all ${o.pages} pages are sent") + " to Anthropic, the company behind the AI." +
                        if (o.doc == null) " The receipt is then kept in My files, in the folder “${AutoFolder.RECEIPTS.title}”." else ""
                )
            }
            items(o.pages) { page ->
                val picture = pagePicture(model, o, page, if (o.pages == 1) 1200 else 600)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.75f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable(onClickLabel = "Enlarge") { large = page }
                        .semantics { contentDescription = "Page ${page + 1}" },
                    contentAlignment = Alignment.Center
                ) {
                    if (picture == null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else if (picture.image == null) NotDrawn()
                    else Image(picture.image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(8.dp))
                }
            }
        } }
        ToolFooter(title = pages(o.pages), subtitle = nameOf(o)) {
            Button(onClick = { model.read() }, enabled = busy == null) { Text(if (o.read.isNotEmpty()) "Try again" else if (o.pages == 1) "Read receipt" else "Read receipts") }
        }
    }
    large?.let { PageDialog(model, o, it) { large = null } }
}

/** A page's picture, or that it can't be drawn. */
private class Drawn(val image: ImageBitmap?)

/** Null until it is there. */
@Composable
private fun pagePicture(model: ReceiptModel, o: Opened, page: Int, edge: Int): Drawn? {
    // Not the whole of [o]: it is another one after every page read, with the same pictures.
    val picture by produceState<Drawn?>(null, model, o.dir, page, edge) {
        val drawn = Drawn(model.picture(o, page, edge)?.asImageBitmap())
        withContext(Dispatchers.Main.immediate) { value = drawn }
    }
    return picture
}

@Composable
private fun NotDrawn() = Text(
    "This page can't be shown.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp)
)

/** The receipt itself, large, to compare it with what was read. */
@Composable
private fun PageDialog(model: ReceiptModel, o: Opened, page: Int, onClose: () -> Unit) =
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (o.pages == 1) nameOf(o) else "Page ${page + 1}", style = MaterialTheme.typography.titleMedium, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Close") }
                }
                val picture = pagePicture(model, o, page, 2400)
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (picture == null) CircularProgressIndicator() else if (picture.image == null) NotDrawn() else ZoomPicture(picture.image, "Receipt", Modifier.fillMaxSize())
                }
            }
        }
    }

/** The data of the receipts that were read, one at a time. */
@Composable
private fun Data(model: ReceiptModel, o: Opened, host: ToolHost, onBack: () -> Unit) {
    val at by model.at.collectAsState()
    val draft = model.draft
    val busy by model.busy.collectAsState()
    val page = o.receipts[at.coerceIn(o.receipts.indices)]
    val receipt = draft ?: page.receipt ?: return
    val editing = draft != null
    var large by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val library = remember { Library.of(context) }

    val from = remember(o.doc) { listOfNotNull(o.doc).map(library::uriOf) }
    val pdf = rememberOutput(host, model::say, { listOf(model.pdfName) }, from, AutoFolder.RECEIPTS, canReplace = false, secret = o.secret) { listOf(model.pdf()) }
    val table = rememberOutput(host, model::say, { listOf(model.tableName) }, from, AutoFolder.RECEIPTS, canReplace = false, secret = o.secret) { listOf(model.table()) }
    val free = busy == null && !pdf.working && !table.working

    fun endEdit() {
        if (model.draft?.let(model::isChanged) == true) leave = true else model.cancelEdit()
    }
    BackHandler(enabled = editing) { endEdit() }

    ToolScaffold(if (editing) "Edit receipt data" else "Receipt data", if (editing) ::endEdit else onBack, !free, actions = { if (!editing) DataMenu(model, o, host, pdf, table, free) }) {
        Notes(model) {
            if (!editing) {
                if (o.unread.isNotEmpty()) Note(if (o.unread.size == 1) "1 page isn't read yet" else "${o.unread.size} pages aren't read yet", "Read", free) { model.read() }
                if (o.without.isNotEmpty()) Note(
                    if (o.without.size == 1) "No receipt found on page ${o.without[0] + 1}" else "No receipt found on ${o.without.size} pages", "Try again", free
                ) { model.read(o.without) }
            }
        }
        key(page.page) {
            WithSidePadding(Modifier.weight(1f)) { side -> LazyColumn(
                Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "receipt") {
                    Panel {
                        val small = pagePicture(model, o, page.page, 200)
                        Row2(nameOf(o), if (o.pages > 1) "Page ${page.page + 1} · tap to see it" else "Tap to see the receipt", onClick = { large = true }, leading = {
                            Box(Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                if (small?.image != null) Image(small.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                        })
                    }
                }
                for (s in Section.entries) {
                    s.title?.let { item(key = "${s.name}-title") { SectionHeader(it) } }
                    if (s == Section.UNITS) {
                        if (editing) {
                            itemsIndexed(receipt.items) { i, it -> ItemFields(i, it) { new -> model.change { r -> r.with(i, new) } } }
                            item(key = "add") {
                                TextButton(onClick = { model.change { it.copy(items = it.items + Item()) } }) {
                                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Add a unit")
                                }
                            }
                        } else item(key = "units") { Units(receipt) }
                    }
                    // Its subtotal stands in the table of the units.
                    if (editing || s != Section.UNITS) item(key = s.name) {
                        if (editing) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (f in s.fields) ValueField(f.title, receipt[f]) { text -> model.change { it.with(f, text) } }
                        } else Panel { for ((i, f) in s.fields.withIndex()) Value(f, receipt, divided = i > 0) }
                    }
                }
            } }
        }
        TwoButtons(above = { if (o.receipts.size > 1 && !editing) Pager(at, o.receipts.size, model::turn) }) {
            if (editing) {
                OutlinedButton(onClick = ::endEdit, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(onClick = model::save, enabled = free && model.canSave(receipt), modifier = Modifier.weight(1f)) { Text("Save") }
            } else {
                OutlinedButton(onClick = model::edit, enabled = free, modifier = Modifier.weight(1f)) { Text("Edit") }
                Button(
                    onClick = {
                        // The Share tool offers a password and other formats.
                        scope.launch(Dispatchers.Main.immediate) {
                            try {
                                host.open(Tool.SHARE, listOf(Uri.fromFile(model.pdfToShare())))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                model.say("The PDF couldn't be made. Try again.")
                            }
                        }
                    },
                    enabled = free, modifier = Modifier.weight(1f)
                ) { Text("Share as PDF", textAlign = TextAlign.Center) }
            }
        }
    }

    if (large) PageDialog(model, o, page.page) { large = false }
    if (leave) AlertDialog(
        onDismissRequest = { leave = false },
        title = { Text("Discard changes?") },
        text = { Text("The values go back to what they were.") },
        confirmButton = { TextButton(onClick = { leave = false; model.cancelEdit() }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { leave = false }) { Text("Keep editing") } }
    )
}

@Composable
private fun DataMenu(model: ReceiptModel, o: Opened, host: ToolHost, pdf: Output, table: Output, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(text: String, run: () -> Unit) = DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = { open = false; run() })
            entry("Print the data", pdf::print)
            entry("Save as PDF in My files", pdf.keep)
            entry("Save as PDF on the phone", pdf.saveTo)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            entry("Share as Excel table", table.share)
            entry("Save Excel table on the phone", table.saveTo)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            entry("Read this receipt again") { again = true }
            o.doc?.let { doc -> entry("Show in My files") { host.show(doc.id) } }
        }
    }
    if (again) AlertDialog(
        onDismissRequest = { again = false },
        title = { Text("Read this receipt again?") },
        text = { Text("Its picture is sent to the AI once more. The new values replace the ones here, also those you changed.") },
        confirmButton = { TextButton(onClick = { again = false; model.readAgain() }) { Text("Read again") } },
        dismissButton = { TextButton(onClick = { again = false }) { Text("Cancel") } }
    )
}

/** From one receipt to the next. It doesn't scroll away with the data. */
@Composable
private fun Pager(at: Int, count: Int, onTurn: (Int) -> Unit) = Row(Modifier.fillMaxWidth().centredColumn().padding(start = 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(onClick = { onTurn(-1) }, enabled = at > 0) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous receipt") }
    Text(
        "${at + 1} / $count", style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
        modifier = Modifier.weight(1f).semantics { contentDescription = "Receipt ${at + 1} of $count" }
    )
    IconButton(onClick = { onTurn(1) }, enabled = at < count - 1) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next receipt") }
}

private const val NONE = "—"

/** Letters so large that columns side by side are too narrow for a word. */
@Composable
private fun largeText() = LocalDensity.current.fontScale > 1.3f

/** A value's name and the value, at the [end] in a column of numbers, and under it what doesn't add up. */
@Composable
private fun Value(field: Field, receipt: Receipt, divided: Boolean, end: Boolean = false) {
    if (divided) RowDivider()
    val weight = if (field == Field.TOTAL) FontWeight.Bold else null

    @Composable
    fun name(modifier: Modifier) = Text(field.title, style = MaterialTheme.typography.bodyMedium, fontWeight = weight, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)

    // The container doesn't pass a weight on.
    @Composable
    fun value(modifier: Modifier) = Box(modifier, contentAlignment = if (end) Alignment.TopEnd else Alignment.TopStart) {
        SelectionContainer { Text(receipt[field].ifEmpty { NONE }, style = MaterialTheme.typography.bodyLarge.asWritten, fontWeight = weight, textAlign = if (end) TextAlign.End else null) }
    }

    val all = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 12.dp)
    if (largeText()) Column(all) {
        name(Modifier)
        value(Modifier.fillMaxWidth())
    } else Row(all) {
        name(Modifier.weight(2f))
        Spacer(Modifier.width(12.dp))
        value(Modifier.weight(3f))
    }
    receipt.doubt(field)?.let { doubt ->
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(doubt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The items as a table, with the subtotal below their prices. */
@Composable
private fun Units(receipt: Receipt) = Panel {
    // The name gets a line of its own.
    val stacked = largeText()

    @Composable
    fun cell(text: String, head: Boolean, end: Boolean, modifier: Modifier) = Text(
        text, style = if (head) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium.asWritten,
        color = if (head) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        textAlign = if (end) TextAlign.End else TextAlign.Start, modifier = modifier
    )

    @Composable
    fun line(cells: List<String>, head: Boolean = false) = Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (stacked) cell(cells[0], head, end = false, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!stacked) cell(cells[0], head, end = false, Modifier.weight(5f))
            cell(cells[1], head, end = !stacked, Modifier.weight(2f))
            cell(cells[2], head, end = true, Modifier.weight(if (stacked) 5f else 3f))
        }
    }
    line(listOf("Unit name", "N°", "Unit price"), head = true)
    for (item in receipt.items.ifEmpty { listOf(Item()) }) {
        RowDivider()
        line(listOf(item.name, item.quantity, item.price).map { it.ifEmpty { NONE } })
    }
    Value(Field.SUBTOTAL, receipt, divided = true, end = true)
}

@Composable
private fun ItemFields(index: Int, item: Item, onChange: (Item) -> Unit) = Panel {
    Column(Modifier.padding(12.dp).semantics { contentDescription = "Unit ${index + 1}" }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ValueField("Unit name", item.name) { onChange(item.copy(name = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ValueField("N°", item.quantity, Modifier.weight(2f)) { onChange(item.copy(quantity = it)) }
            ValueField("Unit price", item.price, Modifier.weight(3f)) { onChange(item.copy(price = it)) }
        }
    }
}

@Composable
private fun ValueField(label: String, text: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) =
    OutlinedTextField(text, onChange, modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.asWritten, label = { Text(label) })

/** The bar at the bottom, for two buttons of one width and what is [above] them; it stays above the keyboard. */
@Composable
private fun TwoButtons(above: @Composable () -> Unit, content: @Composable RowScope.() -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        above()
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().imePadding().centredColumn().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, content = content
        )
    }
}
