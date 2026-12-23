package app.printjet.ui

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.printjet.files.ContentHit
import app.printjet.files.ContentSearch
import app.printjet.files.Doc
import app.printjet.files.FilesModel
import app.printjet.files.Found
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.Reading
import app.printjet.files.SearchIn
import app.printjet.files.WordPlace
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.fit
import app.printjet.scan.ScanImaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The field to search in, with Back that ends the search. [onDone]: the keyboard's search key. */
@Composable
fun SearchField(text: String, hint: String, onText: (String) -> Unit, onDone: () -> Unit, onBack: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    // The cursor stands after what was typed when the search comes back from a document.
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    LaunchedEffect(Unit) { if (text.isEmpty()) focus.requestFocus() }
    TextField(
        field, { field = it; onText(it.text) }, Modifier.fillMaxWidth().statusBarsPadding().focusRequester(focus),
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "End the search") } },
        trailingIcon = {
            if (field.text.isNotEmpty()) IconButton(onClick = { field = TextFieldValue(); onText(""); focus.requestFocus() }) { Icon(Icons.Outlined.Close, contentDescription = "Clear the text") }
        },
        textStyle = LocalTextStyle.current.asWritten, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { keyboard.clearFocus(); onDone() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            unfocusedIndicatorColor = MaterialTheme.colorScheme.outlineVariant
        )
    )
}

@Composable
fun SearchTabs(chosen: SearchIn, onChoose: (SearchIn) -> Unit) {
    @Composable
    fun Tabs() = SearchIn.entries.forEach { s -> Tab(chosen == s, { onChoose(s) }, text = { Text(s.title, maxLines = 1) }) }
    // Thirds of the width are too narrow for large text: then each is as wide as its word.
    if (isTextLarge()) ScrollableTabRow(chosen.ordinal, containerColor = Color.Transparent, edgePadding = 0.dp) { Tabs() }
    else TabRow(chosen.ordinal, containerColor = Color.Transparent) { Tabs() }
}

/**
 * What was found: by content first, then by name; where both show, only the first few of each until
 * somebody asks for the rest. In the bin only by name. Before the first letter: earlier searches,
 * or what there is to choose from. [onFolder] goes on searching in a locked folder.
 */
@Composable
fun SearchResults(
    model: FilesModel, found: Found, inBin: Boolean, state: LazyListState,
    look: (Doc) -> DocLook, onHit: (Doc) -> Unit, onFolder: (Doc) -> Unit, onEarlier: (String) -> Unit, modifier: Modifier = Modifier
) {
    val where by model.searchIn.collectAsState()
    val reading by model.reading.collectAsState()
    val earlier by model.earlier.collectAsState()
    var asking by remember { mutableStateOf(false) }
    var allContent by rememberSaveable(found.text) { mutableStateOf(false) }
    var allNames by rememberSaveable(found.text) { mutableStateOf(false) }
    val both = !inBin && where == SearchIn.ALL
    // The question comes by itself the first time somebody looks at the contents.
    var asked by rememberSaveable { mutableStateOf(false) }
    val byContent = !inBin && where != SearchIn.NAME
    LaunchedEffect(where, found.unread.isNotEmpty(), reading != null) {
        if (where == SearchIn.CONTENT && !inBin && !asked && found.unread.isNotEmpty() && reading == null) {
            asked = true
            asking = true
        }
    }
    val nothing = found.text.isNotEmpty() && !found.searching && found.byName.isEmpty() && found.byContent.isEmpty()
    val card = if (!byContent) null else if (reading != null) "reading" else if (found.unread.isNotEmpty()) "unread" else null
    StayAtStart("$card $nothing", { !state.canScrollBackward }) { state.requestScrollToItem(0) }
    // Other words, other results: from the top. Coming back from a document changes nothing.
    var last by rememberSaveable { mutableStateOf(found.text) }
    SideEffect {
        if (last != found.text) state.requestScrollToItem(0)
        last = found.text
    }
    BoxWithConstraints(modifier.imePadding()) { LazyColumn(Modifier.fillMaxSize(), state, sidePadding(maxWidth, min = 12.dp).let { PaddingValues(start = it, end = it, bottom = 96.dp) }) {
        if (byContent) {
            reading?.let { item(key = "reading") { ReadingCard(it, model::stopReading) } }
                ?: found.unread.takeIf { it.isNotEmpty() }?.let { item(key = "unread") { UnreadCard(it.size) { asking = true } } }
        }
        if (nothing) item(key = "nothing") {
            EmptyState(Icons.Outlined.SearchOff, "Nothing found", "Nothing here has “${found.text}” in it.", Modifier.fillMaxWidth())
        }
        if (byContent && found.text.isNotEmpty() && !nothing) {
            item(key = "content") { ResultHeader(if (found.searching) "By content" else "By content (${found.byContent.size})", both && found.byContent.size > FIRST, allContent) { allContent = it } }
            if (found.searching) item(key = "searching") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            items(if (both && !allContent) found.byContent.take(FIRST) else found.byContent, key = { "in ${it.doc.id}" }) { hit ->
                DocRow(hit.doc, found.tree, model.library, DocLook({ onHit(hit.doc) }, look(hit.doc).menu, null)) { Excerpt(hit, 2, locked = hit.doc.lock != null) }
            }
        }
        if (inBin || where != SearchIn.CONTENT && !nothing) {
            if (!inBin && found.text.isNotEmpty()) item(key = "name") { ResultHeader("By name (${found.byName.size})", both && found.byName.size > FIRST, allNames) { allNames = it } }
            items(if (both && !allNames) found.byName.take(FIRST) else found.byName, key = { it.id }) { DocRow(it, found.tree, model.library, look(it)) }
        }
        if (found.text.isNotEmpty() && found.locked.isNotEmpty()) {
            item(key = "locked") { SectionHeader("Not searched: locked folders", Modifier.padding(horizontal = 4.dp)) }
            items(found.locked, key = { "locked ${it.id}" }) { f ->
                DocRow(f, found.tree, model.library, DocLook({ onFolder(f) }, look(f).menu, null)) {
                    Text("Open it to search in it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (found.text.isEmpty() && byContent && earlier.isNotEmpty()) {
            item(key = "earlier") { SectionHeader("Earlier searches", Modifier.padding(horizontal = 4.dp)) { TextButton(onClick = { model.forgetSearch(null) }) { Text("Clear") } } }
            items(earlier, key = { "earlier $it" }) { EarlierRow(it, { onEarlier(it) }) { model.forgetSearch(it) } }
        }
    } }
    if (asking) UnreadDialog(found.unread, { asking = false }) { asking = false; model.read(it) }
}

/** Over the results of one kind, with a button for the rest of them if there are [more]. */
@Composable
private fun ResultHeader(title: String, more: Boolean, all: Boolean, onAll: (Boolean) -> Unit) = SectionHeader(title, Modifier.padding(horizontal = 4.dp)) {
    if (more) TextButton(onClick = { onAll(!all) }) { Text(if (all) "Show fewer" else "Show all") }
}

@Composable
private fun EarlierRow(text: String, onUse: () -> Unit, onForget: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onUse).heightIn(min = 48.dp).padding(start = 12.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Icon(Icons.Outlined.History, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(text, Modifier.weight(1f).padding(horizontal = 14.dp), style = MaterialTheme.typography.bodyLarge.asWritten, maxLines = 2, overflow = TextOverflow.Ellipsis)
    IconButton(onClick = onForget) { Icon(Icons.Outlined.Close, contentDescription = "Forget $text", Modifier.size(20.dp)) }
}

/** The words around what was found, with that in bold; nothing of a document that is [locked]. */
@Composable
private fun Excerpt(hit: ContentHit, lines: Int, locked: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(
        if (locked) buildAnnotatedString { append("Locked") } else buildAnnotatedString {
            append(hit.excerpt)
            addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = colors.onPrimaryContainer, background = colors.primaryContainer), hit.start, hit.end)
        },
        style = MaterialTheme.typography.bodySmall.asWritten, color = colors.onSurfaceVariant, maxLines = lines, overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun UnreadCard(count: Int, onRead: () -> Unit) = Panel(Modifier.padding(vertical = 8.dp)) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 8.dp)) {
        Text(
            if (count == 1) "The text of one document hasn't been read yet, so it isn't searched." else "The text of $count documents hasn't been read yet, so they aren't searched.",
            style = MaterialTheme.typography.bodyMedium
        )
        TextButton(onClick = onRead, Modifier.align(Alignment.End)) { Text("Read text") }
    }
}

@Composable
private fun ReadingCard(reading: Reading, onCancel: () -> Unit) = Panel(Modifier.padding(vertical = 8.dp)) {
    Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp)) {
        Text("Reading ${reading.done + 1} of ${reading.of}", style = MaterialTheme.typography.titleSmall)
        Text(reading.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator({ reading.done.toFloat() / reading.of }, Modifier.fillMaxWidth().padding(top = 8.dp, end = 8.dp))
        TextButton(onClick = onCancel, Modifier.align(Alignment.End)) { Text("Cancel") }
    }
}

/** Documents without known text: search without them, read all, or some. */
@Composable
private fun UnreadDialog(docs: List<Doc>, onDismiss: () -> Unit, onRead: (List<Doc>) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    if (choosing) AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Which documents?") },
        text = {
            LazyColumn {
                items(docs, key = { it.id }) { d ->
                    Row(
                        Modifier.fillMaxWidth().toggleable(d.id in chosen, role = Role.Checkbox) { chosen = if (it) chosen + d.id else chosen - d.id }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(d.id in chosen, onCheckedChange = null, Modifier.padding(end = 12.dp))
                        Text(d.fileName, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onRead(docs.filter { it.id in chosen }) }, enabled = chosen.isNotEmpty()) { Text("Read") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    ) else AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Read more documents?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "PrintJet can only search text that it has read. " + (if (docs.size == 1) "One document is" else "${docs.size} documents are") +
                        " still missing. Reading happens on this phone and can take a while; you can go on working meanwhile."
                )
                Choice("Search without them", onDismiss)
                Choice(if (docs.size == 1) "Read it" else "Read all ${docs.size}") { onRead(docs) }
                if (docs.size > 1) Choice("Choose documents") { choosing = true }
            }
        },
        confirmButton = {}
    )
}

@Composable
private fun Choice(text: String, onClick: () -> Unit) = TextButton(onClick, Modifier.fillMaxWidth().padding(top = 4.dp)) { Text(text, Modifier.fillMaxWidth()) }

/** The places in one document where [text] stands, one after the other, each marked on its page. */
@Composable
fun HitScreen(doc: Doc, text: String, library: Library, onOpen: (page: Int) -> Unit, onBack: () -> Unit) {
    val found by produceState<List<WordPlace>?>(null, doc.id, doc.changed, text) { value = withContext(Dispatchers.IO) { ContentSearch(library).places(doc, text) } }
    var at by rememberSaveable(doc.id, text) { mutableIntStateOf(0) }
    ToolScaffold(docTitle(doc), onBack) {
        val places = found ?: return@ToolScaffold
        val place = places.getOrNull(at)
        val hit = place?.hit
        @Composable
        fun Page(modifier: Modifier) = Box(modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            when {
                hit == null -> EmptyState(Icons.Outlined.SearchOff, "Not here any more", "The document has changed since the search.")
                doc.kind != Kind.PDF && doc.kind != Kind.PICTURE -> Icon(doc.kind.icon(), contentDescription = null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    // The page stays while one goes from place to place on it.
                    val picture by produceState<Bitmap?>(null, doc.id, doc.changed, hit.page) {
                        value = null
                        value = withContext(Dispatchers.IO) { pageOf(doc, hit.page, library) }
                    }
                    picture?.let { MarkedPage(it, hit.page, places, place) }
                }
            }
        }
        @Composable
        fun Words(modifier: Modifier) {
            if (hit != null) Panel(modifier.padding(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    if (doc.pages > 1) Text("Page ${hit.page + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Excerpt(hit, 5)
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            // In a wide, low window the words stand beside the page, so that it stays large.
            if (maxWidth > maxHeight && maxWidth >= 600.dp) Row(verticalAlignment = Alignment.CenterVertically) {
                Page(Modifier.weight(1f).fillMaxHeight())
                Words(Modifier.width(320.dp))
            } else Column {
                Page(Modifier.weight(1f).fillMaxWidth())
                Words(Modifier.centredColumn())
            }
        }
        Row(Modifier.centredColumn().padding(start = 4.dp, end = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (hit != null) {
                // After the last one comes the first.
                IconButton(onClick = { at = (at + places.size - 1) % places.size }, enabled = places.size > 1) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous place") }
                Text("${at + 1} of ${places.size}", style = MaterialTheme.typography.bodyMedium)
                IconButton(onClick = { at = (at + 1) % places.size }, enabled = places.size > 1) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next place") }
            }
            Box(Modifier.weight(1f))
            Button(onClick = { onOpen(hit?.page ?: 0) }) { Text("Open") }
        }
    }
}

/** A page with all [places] on it marked, and [now] with a line around it. */
@Composable
private fun MarkedPage(picture: Bitmap, page: Int, places: List<WordPlace>, now: WordPlace) {
    val zoom = rememberZoom()
    ZoomPicture(remember(picture) { picture.asImageBitmap() }, "Page ${page + 1}", zoom = zoom) {
        for (p in places) if (p.hit.page == page) for (box in p.marks) {
            val from = zoom.toScreen(Offset(box.left * picture.width, box.top * picture.height))
            val to = zoom.toScreen(Offset(box.right * picture.width, box.bottom * picture.height))
            val size = Size(to.x - from.x, to.y - from.y)
            drawRect(MARK, from, size)
            if (p == now) (1.5.dp.toPx()).let { drawRoundRect(MARK_NOW, from - Offset(it, it), Size(size.width + it * 2, size.height + it * 2), CornerRadius(it), Stroke(it)) }
        }
    }
}

/** On paper, which is as light in the dark theme: yellow as from a marker, and a dark line. */
private val MARK = Color(0x66FFC400)
private val MARK_NOW = Color(0xFFB3261E)

private fun pageOf(doc: Doc, page: Int, library: Library) = try {
    val file = library.fileOf(doc)
    if (doc.kind == Kind.PDF) PdfPictures.use(file) { it.fit(page, HIT_EDGE) } else ScanImaging.decodeUpright(file, HIT_EDGE)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
} catch (e: OutOfMemoryError) {
    null
}

/** So many results of each kind show at first where both kinds do. */
private const val FIRST = 3

/** Long edge of the page in [HitScreen]: enough to read it on the screen. */
private const val HIT_EDGE = 1600
