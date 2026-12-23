package app.printjet.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.FilePrefs
import app.printjet.files.Kind
import app.printjet.files.Library
import kotlinx.coroutines.launch

/** A button of a bar under a document. */
internal class BarButton(val title: String, val icon: ImageVector, val enabled: Boolean = true, val isDanger: Boolean = false, val run: () -> Unit)

/** The bar under a document: small buttons in one row that scrolls when there are more than fit. */
@Composable
internal fun DocBar(buttons: List<BarButton>) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        BoxWithConstraints(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) {
            val least = maxOf(64.dp, (maxWidth - 8.dp) / buttons.size.coerceAtLeast(1))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                for (b in buttons) {
                    val color = if (b.isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(b.enabled, role = Role.Button, onClick = b.run)
                            .alpha(if (b.enabled) 1f else 0.38f)
                            .widthIn(min = least)
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(b.icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
                        Text(b.title, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** What is asked before something is done with pages. */
private sealed interface Ask {
    data class Split(val which: List<Int>, val all: Boolean) : Ask
    data class Target(val which: List<Int>, val move: Boolean) : Ask

    /** [text] is what is lost by it. */
    data class Sure(val title: String, val text: String, val yes: String, val run: () -> Unit) : Ask
}

/** All pages as a grid, to tick some and share, move, copy, split off or delete them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DocSelect(doc: Doc, model: DocModel, pages: DocPages, docs: List<Doc>, busy: Boolean, host: ToolHost, onShare: (List<Int>) -> Unit, onGone: () -> Unit) {
    val context = LocalContext.current
    val picked = model.picked.orEmpty()
    val which = picked.sorted()
    var ask by remember { mutableStateOf<Ask?>(null) }
    val unlock = rememberUnlock()
    val scope = rememberCoroutineScope()
    val all = picked.size == pages.count
    fun count(n: Int) = if (n == 1) "1 page" else "$n pages"

    /** Asks only when the document loses something that Undo or the user may not expect. */
    fun changing(verb: String, run: () -> Unit) {
        scope.launch {
            val lost = listOfNotNull(
                "It will have no password any more.".takeIf { model.hadPassword },
                "It becomes a plain PDF: Adjust won't be possible any more.".takeIf { doc.scanned && !model.keepsScan(doc) }
            ) + model.losses(doc)
            if (lost.isEmpty()) run() else ask = Ask.Sure("$verb and change “${doc.name}”?", lost.joinToString(" "), verb, run)
        }
    }

    Column(Modifier.fillMaxSize()) {
        ToolScaffold(if (picked.isEmpty()) "Select pages" else "Pages selected: ${picked.size}", { model.picked = null }, busy) {
            FlowRow(Modifier.fillMaxWidth().padding(start = 17.dp, end = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "PDF, ${count(pages.count)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
                Row {
                    if (pages.count > 1) TextButton(onClick = { host.open(Tool.PAGES, listOf(Library.of(context).uriOf(doc))) }, enabled = !busy) { Text("Reorder") }
                    TextButton(onClick = { model.picked = if (all) emptySet() else pages.sizes.indices.toSet() }, enabled = !busy) { Text(if (all) "Deselect all" else "Select all") }
                }
            }
            LazyVerticalGrid(
                if (LocalConfiguration.current.screenWidthDp >= 600) GridCells.Adaptive(130.dp) else GridCells.Fixed(3),
                Modifier.weight(1f).fillMaxWidth(), rememberLazyGridState(model.page),
                contentPadding = PaddingValues(17.dp, 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(pages.count, key = { it }) { p ->
                    Tile(pages, p, p in picked, !busy) { model.picked = if (p in picked) picked - p else picked + p }
                }
            }
            val can = picked.isNotEmpty() && !busy
            DocBar(
                listOf(
                    BarButton("Share", Icons.Outlined.Share, can) {
                        // All of them are the document itself, with its name, its password and what is beside its pages.
                        if (all) host.open(Tool.SHARE, listOf(Library.of(context).uriOf(doc)))
                        else if (model.hadPassword) ask = Ask.Sure("Share without a password?", "“${doc.name}” has one, but the new file opens without it.", "Share") { onShare(which) }
                        else onShare(which)
                    },
                    BarButton("Move to", Icons.AutoMirrored.Outlined.DriveFileMove, can) { changing("Move") { ask = Ask.Target(which, move = true) } },
                    BarButton("Copy", Icons.Outlined.ContentCopy, can) { ask = Ask.Target(which, move = false) },
                    BarButton("Split", Icons.Outlined.ContentCut, pages.count > 1 && !busy) {
                        if (which.size == 1) model.splitOff(doc, which, false) { host.show(it.id) }
                        else ask = Ask.Split(which.ifEmpty { pages.sizes.indices.toList() }, which.isEmpty() || all)
                    },
                    BarButton("Delete", Icons.Outlined.Delete, can, isDanger = true) {
                        if (all) ask = Ask.Sure("Delete “${doc.name}”?", "These are all its pages, so the document is deleted.", "Delete") { model.remove(doc, onGone) }
                        else changing("Delete") { model.delete(doc, picked) }
                    }
                )
            )
        }
    }

    when (val a = ask) {
        is Ask.Split -> {
            var away by remember(a) { mutableStateOf(false) }
            val bin = remember { FilePrefs.bin(context) }
            DocQuestion(
                if (a.all) "Split all pages?" else "Split off ${count(a.which.size)}?",
                if (a.all) "Each of the ${a.which.size} pages becomes a document of its own." else "As one new document, or one for each page. This document stays as it is.",
                listOfNotNull(
                    ("One document" to { model.splitOff(doc, a.which, false) { host.show(it.id) } }).takeIf { !a.all },
                    (if (a.all) "Split" else "One for each page") to {
                        if (away) unlock.ask(listOf(doc)) { model.splitOff(doc, a.which, true, away = true, onGone = onGone) {} }
                        else model.splitOff(doc, a.which, true) { host.show(it.id) }
                    }
                ),
                more = {
                    if (a.all) Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(away, role = Role.Checkbox) { away = it },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Checkbox(away, onCheckedChange = null)
                        Text(if (bin) "Move this document to the bin afterwards" else "Delete this document for good afterwards")
                    }
                }
            ) { ask = null }
        }
        is Ask.Sure -> DocQuestion(a.title, a.text, listOf(a.yes to a.run), isDanger = a.yes == "Delete") { if (ask === a) ask = null }
        is Ask.Target -> PageTargetSheet(
            "${if (a.move) "Move" else "Copy"} ${count(a.which.size)} to", DocTree(docs), doc, a.move, onDismiss = { ask = null }
        ) { to ->
            ask = null
            val go = { model.send(doc, a.which, to, a.move, onGone) }
            if (to is PageTarget.Into) scope.launch {
                val lost = listOfNotNull(
                    "It will have no password any more.".takeIf { to.doc.id == doc.id && model.hadPassword },
                    "It becomes a plain PDF: Adjust won't be possible any more.".takeIf { to.doc.scanned }
                ) + model.losses(to.doc)
                if (lost.isEmpty()) go() else ask = Ask.Sure("Add pages to “${to.doc.name}”?", lost.joinToString(" "), "Add", go)
            } else go()
        }
        null -> {}
    }
}

@Composable
private fun Tile(pages: DocPages, page: Int, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    // Not the picture of the page that stood here before some were deleted: it could be ticked by mistake.
    val drawn by produceState<Pair<DocPages, PageLook>?>(null, pages, page) { value = pages to pages.small(page).let { PageLook(it, it == null) } }
    val look = drawn?.takeIf { it.first === pages }?.second ?: PageLook(null)
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.toggleable(on, enabled, Role.Checkbox) { onClick() }.semantics { contentDescription = "Page ${page + 1}" },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(595f / 842f), contentAlignment = Alignment.Center) {
            val s = pages.sizes[page]
            Box(
                Modifier.aspectRatio(s.width / s.height, matchHeightConstraintsFirst = s.width / s.height < 595f / 842f)
                    .border(if (on) 2.dp else 1.dp, if (on) scheme.primary else scheme.outlineVariant)
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(Color.White)
                    look.image?.let { drawImage(it, dstSize = IntSize(size.width.toInt(), size.height.toInt())) }
                }
                if (look.image == null) Box(Modifier.align(Alignment.Center)) { PageMissing(look.failed) }
                Surface(
                    shape = CircleShape, color = if (on) scheme.primary else scheme.surface.copy(alpha = 0.8f),
                    border = if (on) null else BorderStroke(2.dp, scheme.outline), modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp)
                ) { if (on) Icon(Icons.Filled.Check, contentDescription = null, tint = scheme.onPrimary, modifier = Modifier.padding(4.dp)) }
            }
        }
        Text("${page + 1}", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** A question with one or two answers, one under the other when they are long, and Cancel. [more] stands under the text. */
@Composable
internal fun DocQuestion(title: String, text: String, answers: List<Pair<String, () -> Unit>>, isDanger: Boolean = false, more: @Composable () -> Unit = {}, onDone: () -> Unit) = AlertDialog(
    onDismissRequest = onDone,
    title = { Text(title) },
    text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(text); more() } },
    confirmButton = {
        for ((label, run) in answers) TextButton(onClick = { run(); onDone() }) { Text(label, color = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
    },
    dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } }
)

/** Where pages go: folders to go into, the PDFs in them, and a new document. */
@Composable
internal fun PageTargetSheet(title: String, tree: DocTree, from: Doc, move: Boolean, onDismiss: () -> Unit, onTarget: (PageTarget) -> Unit) = PrintJetSheet(onDismiss) {
    // Not kept when Android closes PrintJet: a locked folder or the Safe would open without its PIN.
    var at by remember { mutableStateOf(from.folder?.takeIf { Library.isSafe(it) || tree[it] != null }) }
    KeepUnlocked { if (tree.isLocked(at)) at = null }
    val unlock = rememberUnlock()
    val safe = rememberSafe()
    val inside = tree.children(at).filter { it.isFolder || it.kind == Kind.PDF && !(move && it.id == from.id) }.sortedBy { !it.isFolder }
    // The Safe has no entry of its own, and nothing above it but My files.
    SheetTitle(title, tree.title(at), onUp = if (at != null) ({ at = tree[at]?.folder }) else null)
    LazyColumn(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) {
        item {
            Row2("A new document here", leading = { IconBadge(Icons.Outlined.NoteAdd) }, onClick = { onTarget(PageTarget.New(at)) })
            RowDivider()
        }
        if (at == null && safe.visible) item(key = Library.SAFE) {
            Row2("Safe", leading = { IconBadge(Icons.Outlined.Security) }, trailing = { Icon(Icons.Outlined.Lock, contentDescription = "Locked") }, onClick = { safe.open { at = it } })
            RowDivider()
        }
        items(inside, key = { it.id }) { d ->
            Row2(
                d.name, if (d.isFolder) null else if (d.id == from.id) "This document" else if (d.pages == 1) "1 page" else if (d.pages > 1) "${d.pages} pages" else null,
                leading = { IconBadge(if (d.isFolder) Icons.Outlined.Folder else d.kind.look) },
                trailing = if (d.lock != null) ({ Icon(Icons.Outlined.Lock, contentDescription = "Locked") }) else null,
                onClick = { unlock.open(listOf(d)) { if (d.isFolder) at = d.id else onTarget(PageTarget.Into(d)) } }
            )
            RowDivider()
        }
    }
}

@Composable
private fun ColumnScope.SheetTitle(title: String, place: String, onUp: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().padding(start = if (onUp == null) 24.dp else 8.dp, end = 24.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically
) {
    if (onUp != null) IconButton(onUp) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Folder above") }
    Column {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(place, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
