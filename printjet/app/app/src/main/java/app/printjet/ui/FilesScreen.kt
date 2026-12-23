package app.printjet.ui

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.FilterListOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.printjet.files.Doc
import app.printjet.files.DocFilter
import app.printjet.files.DocSort
import app.printjet.files.FilesList
import app.printjet.files.FilesModel
import app.printjet.files.Library
import app.printjet.files.SearchIn
import app.printjet.files.chips
import app.printjet.files.searched
import app.printjet.lock.Safe

/** The Files tab: the documents kept in PrintJet, and the open one over them. */
@Composable
fun FilesScreen(model: FilesModel, host: ToolHost) {
    val shown by model.shown.collectAsState()
    val list by model.list.collectAsState()
    val folder by model.folder.collectAsState()
    val actions = perFolder(folder) { rememberDocActions(model, host) }
    // The lists keep where they are scrolled to while a document is open over them, or a folder in them.
    val places = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }

    CloseLockedWhenLeft(model)
    val now = list ?: return
    LeaveFolderThatIsGone(model, now)

    val message by model.message.collectAsState()
    LaunchedEffect(message) {
        val m = message ?: return@LaunchedEffect
        val undone = snackbar.showSnackbar(m.text, m.undo?.let { "Undo" }, duration = if (m.undo != null) SnackbarDuration.Long else SnackbarDuration.Short)
        model.said(m)
        if (undone == SnackbarResult.ActionPerformed) m.undo?.invoke()
    }

    val doc = now.tree[shown]?.takeIf { !now.tree.isBinned(it) }
    Box(Modifier.fillMaxSize()) {
        if (doc != null) DocScreen(doc, model, host, onClose = { model.show(null) })
        else Files(model, host, now, actions, places)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (doc == null) 72.dp else 0.dp))
    }
}

/**
 * What is asked goes with the folder it was asked in: a locked one and the Safe close when PrintJet
 * is left, and a dialog would go on naming what is in there. This has to be a function of its own:
 * in Compose 1.7 the effects that stand after a bare key() begin again when it changes, and the old
 * ones never end.
 */
@Composable
private fun <T> perFolder(folder: String?, what: @Composable () -> T): T = key(folder) { what() }

@Composable
private fun Files(model: FilesModel, host: ToolHost, list: FilesList, actions: DocActions, places: SaveableStateHolder) {
    val library = model.library
    val search by model.search.collectAsState()
    val searchIn by model.searchIn.collectAsState()
    val found by model.found.collectAsState()
    val searchFilters by model.searchFilters.collectAsState()
    val hit by model.hit.collectAsState()
    val grid by model.grid.collectAsState()
    val selected by model.selected.collectAsState()
    val unlock = perFolder(list.folder) { rememberUnlock() }
    val safe = rememberSafe()
    var starTip by remember { mutableStateOf(false) }
    var lockedTip by remember { mutableStateOf(false) }
    // Counts up when the words in the field come from somewhere else than the keyboard.
    var typed by remember { mutableIntStateOf(0) }

    fun open(doc: Doc) {
        val go = {
            if (list.inBin && doc.lock != null) model.unveil(doc)
            if (list.inBin && !doc.isFolder) Unit
            else if (doc.isFolder) {
                model.search(null)
                model.openFolder(doc.id)
            } else model.show(doc.id)
        }
        if (doc.lock != null) unlock.open(listOf(doc), go) else go()
    }

    fun drop(docs: List<Doc>, on: Drop) {
        val target = (on as? Drop.On)?.let { list.tree[it.id] }
        when {
            on is Drop.Beside -> model.arrange(arranged(list.items, docs.single(), on))
            on == Drop.On(Library.SAFE) -> unlock.ask(docs) { safe.open { model.move(docs, it) } }
            target == null -> {}
            target.isFolder -> unlock.ask(if (target.lock != null) docs + target else docs) { model.move(docs, target.id) }
            else -> unlock.ask(docs + target) { model.gather(docs, target) }
        }
    }

    /** Once, when a filter is chosen over the list or in the search: nothing out of a locked folder comes up in either. */
    fun tellOfLocked(by: DocFilter?) {
        if (by != null && list.tree.open(list.folder.takeIf { it != FilesModel.RECENT }).any { it.isFolder && it.lock != null } && model.firstTime("filter-locked")) lockedTip = true
    }

    fun look(doc: Doc, marked: Boolean? = null, target: Boolean = false) = DocLook(
        onOpen = { open(doc) }, menu = { actions.menu(listOf(doc)) },
        onStar = if (list.inBin) null else { { model.star(doc); if (!doc.starred && model.firstTime("starred")) starTip = true } },
        marked = marked, onMark = { model.mark(doc.id) }, target = target, tapIsMenu = list.inBin && !doc.isFolder && !list.isVeiled(doc)
    )

    // A search begins at the top of its results, not where the last one was left.
    LaunchedEffect(search == null) { if (search == null) places.removeState("search") }
    LaunchedEffect(hit == null) { if (hit == null) places.removeState("hit") }

    val words = search
    val inHit = list.tree[hit]
    if (words != null && inHit != null) {
        BackHandler { model.openHit(null) }
        // Its PIN was asked on the way here. The place that was looked at stays while the document is open.
        places.SaveableStateProvider("hit") {
            HitScreen(inHit, searched(words), library, onOpen = { page -> PageInView.leave(library.uriOf(inHit), page); model.show(inHit.id) }) { model.openHit(null) }
        }
        return
    }

    // The last one wins: ending the selection comes before ending the search, and that before leaving the folder.
    BackHandler(list.folder != null) { model.up() }
    BackHandler(search != null) { model.search(null) }
    BackHandler(selected != null) { model.select(null) }

    // What was marked and is gone (moved, deleted) isn't marked any more; with the last one, selecting ends.
    // In the order they were marked, in which Merge puts them together.
    val marked = remember(selected, list) { list.items.associateBy { it.id }.let { there -> selected.orEmpty().mapNotNull { there[it] } } }
    LaunchedEffect(marked, selected) {
        val ids = selected ?: return@LaunchedEffect
        if (marked.size < ids.size) model.select(marked.map { it.id }.toSet().ifEmpty { null })
    }

    Column(Modifier.fillMaxSize()) {
        when {
            selected != null -> SelectBar(marked.size, all = marked.size == list.items.size, onAll = { on -> model.select(if (on) list.items.map { it.id }.toSet() else emptySet()) }) { model.select(null) }
            search != null -> {
                key(typed) { SearchField(model.search.value.orEmpty(), if (list.inBin) SearchIn.NAME.hint else searchIn.hint, model::search, model::keepSearch) { model.search(null) } }
                if (!list.inBin) Column(Modifier.centredColumn()) {
                    FilterChips(searchFilters) { model.filterSearch(it); tellOfLocked(it) }
                    SearchTabs(searchIn, model::searchIn)
                }
            }
            else -> TitleBar(list, model, actions)
        }
        // Above rows it is as wide as they are; tiles take the whole window.
        if (search == null) Column(if (grid) Modifier else Modifier.centredColumn()) {
            // It stays while selecting, so that the list doesn't jump.
            ListBar(list, grid, enabled = selected == null, model)
            list.filters?.let { chosen -> FilterChips(chosen) { model.filter(it); tellOfLocked(it) } }
        }

        Box(Modifier.weight(1f)) {
            val padding = PaddingValues(top = 4.dp, bottom = 96.dp)
            if (search != null) places.SaveableStateProvider("search") {
                found?.let {
                    SearchResults(
                        model, it, list.inBin, rememberLazyListState(), ::look,
                        onHit = { doc -> if (doc.lock == null) model.openHit(doc.id) else unlock.open(listOf(doc)) { model.openHit(doc.id) } },
                        // The search goes on in there.
                        onFolder = { folder -> unlock.open(listOf(folder)) { model.openFolder(folder.id) } },
                        onEarlier = { text -> model.search(text); model.keepSearch(); typed++ }, Modifier.fillMaxSize()
                    )
                }
            } else places.SaveableStateProvider("${list.folder} ${list.isMixed}") {
                val special = places(list, safe, onBin = { model.openFolder(FilesModel.binOf(list.folder)) }, onSafe = { safe.open { model.openFolder(it) } })
                FilesGrid(list, special, grid, rememberLazyGridState(), library, selected, model::select, ::drop, padding, Modifier.fillMaxSize(), { Nothing(list, under = special.isNotEmpty()) { model.filter(null) } }, ::look)
            }
            if (selected == null && !list.inBin) AddButton(host, Modifier.align(Alignment.BottomEnd).padding(16.dp), list.into)
        }
        if (selected != null) SelectActions(marked, list.inBin, actions)
    }

    if (starTip) Tip("Find starred documents again", "Tap the filter button above the list and choose “Starred”: the documents with a star are listed, whatever folder they are in.") { starTip = false }
    if (lockedTip) Tip(
        "Locked folders are left out",
        if (search != null) "Documents in locked folders aren't searched. Open such a folder with its PIN to search in it."
        else "While the filters are open, documents in locked folders aren't listed. To see the folders again, close the filters with the same button."
    ) { lockedTip = false }
}

/** The Safe and the bin, where they stand: before everything else. */
@Composable
private fun places(list: FilesList, safe: Safe, onBin: () -> Unit, onSafe: () -> Unit): List<Place> = buildList {
    if (safe.visible && list.folder == null && list.filters == null) add(
        Place(Library.SAFE, "Safe", "With PIN", Icons.Outlined.Security, onSafe) {
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Menu of the Safe", Modifier.size(20.dp)) }
                ActionMenu(open, { open = false }) { listOf(DocAction("Hide", Icons.Outlined.VisibilityOff, safe.hide)) }
            }
        }
    )
    list.bin.size.let { n -> if (n > 0) add(Place(FilesModel.binOf(list.folder), "Bin", if (n == 1) "1 item" else "$n items", Icons.Outlined.Delete, onBin)) }
}

private fun FilesList.title(): String = when {
    FilesModel.isBin(folder) -> "Bin"
    folder == FilesModel.RECENT -> "Recent documents"
    Library.isSafe(folder) -> "Safe"
    else -> open?.name ?: "My files"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TitleBar(list: FilesList, model: FilesModel, actions: DocActions) {
    var menu by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Boolean?>(null) }
    val isBin = FilesModel.isBin(list.folder)
    val folder = list.open
    /** As in an open document: a tap on the name changes it. */
    fun rename() {
        folder?.let { f -> actions.menu(listOf(f)).firstOrNull { it.title == "Rename" } }?.run?.invoke()
    }
    TopAppBar(
        navigationIcon = { if (list.folder != null) IconButton(onClick = { model.up() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
        title = {
            Text(
                list.title(), if (folder == null || list.inBin) Modifier else Modifier.clickable(onClickLabel = "Rename", onClick = ::rename).heightIn(min = 48.dp).wrapContentHeight(),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        },
        actions = {
            IconButton(onClick = { model.search("") }) { Icon(Icons.Outlined.Search, contentDescription = "Search") }
            if (folder != null || isBin) Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = if (isBin) "Menu of the bin" else "Menu of this folder") }
                if (folder != null) ActionMenu(menu, { menu = false }) { actions.menu(listOf(folder)) }
                else DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Empty the bin") }, { menu = false; asking = false }, leadingIcon = { Icon(Icons.Outlined.DeleteForever, contentDescription = null) }, enabled = list.items.isNotEmpty())
                    DropdownMenuItem({ Text("Turn the bin off") }, { menu = false; asking = true }, leadingIcon = { Icon(Icons.Outlined.Close, contentDescription = null) })
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
    )
    // Outside the question: the PINs are asked when that has gone.
    val unlock = rememberUnlock()
    asking?.let { EmptyBinDialog(list, turnOff = it, model, unlock) { asking = null } }
}

/** Emptying the bin and turning it off both delete what is in it: ask first, and for the PINs of what is locked. */
@Composable
private fun EmptyBinDialog(list: FilesList, turnOff: Boolean, model: FilesModel, unlock: Unlock, onDone: () -> Unit) {
    val bin = list.folder ?: return
    val count = if (list.items.size == 1) "The item in it is" else "The ${list.items.size} items in it are"
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (turnOff) "Turn the bin off?" else "Empty the bin?") },
        text = {
            Text(
                (if (list.items.isEmpty()) "" else "$count deleted for good. ") +
                    if (turnOff) "From then on, deleted documents are gone at once. You can turn the bin on again in Settings." else "This can't be undone."
            )
        },
        confirmButton = { TextButton(onClick = { unlock.ask(list.items) { model.emptyBin(bin, turnOff) }; onDone() }) { Text(if (turnOff) "Turn off" else "Empty") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } }
    )
}

/** Over the list: its order, the filters, a new folder, grid or rows, select. */
@Composable
private fun ListBar(list: FilesList, grid: Boolean, enabled: Boolean, model: FilesModel) {
    var sorting by remember { mutableStateOf(false) }
    var newFolder by remember(list.folder) { mutableStateOf(false) }
    @Composable
    fun Label(label: Modifier) {
        if (list.inBin || list.folder == FilesModel.RECENT) Text(
            if (list.inBin) list.items.size.let { if (it == 1) "1 item" else "$it items" } else "Last used first",
            label.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        ) else Row(
            label.clip(RoundedCornerShape(8.dp)).clickable(enabled, onClickLabel = "Change the order", role = Role.Button) { sorting = true }.heightIn(min = 48.dp).padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val color = LocalContentColor.current.copy(alpha = if (enabled) 1f else 0.38f)
            Text(list.sort.title, Modifier.weight(1f, fill = false), color, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = color)
        }
    }
    val large = isTextLarge()
    if (large) Label(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp))
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp), Arrangement.End, Alignment.CenterVertically) {
        if (!large) Label(Modifier.weight(1f))
        if (!list.inBin) {
            val filtering = list.filters != null
            BarButton(Icons.Filled.FilterList, if (filtering) "Close the filters" else "Show the filters", enabled, lit = filtering) { model.showFilters(!filtering) }
            if (!list.isMixed) BarButton(Icons.Outlined.CreateNewFolder, "New folder", enabled) { newFolder = true }
        }
        BarButton(if (grid) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView, if (grid) "Show as a list" else "Show as tiles", enabled) { model.setGrid(!grid) }
        BarButton(Icons.Outlined.Checklist, "Select", enabled && list.items.isNotEmpty()) { model.select(emptySet()) }
    }
    if (sorting) SortSheet(list, { sorting = false }) { model.sortBy(it); sorting = false }
    if (newFolder) NewFolderSheet(model, list.into) { newFolder = false }
}

@Composable
private fun BarButton(icon: ImageVector, what: String, enabled: Boolean, lit: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) =
    IconButton(onClick, modifier, enabled) {
        Icon(icon, contentDescription = what, tint = if (lit && enabled) MaterialTheme.colorScheme.primary else LocalContentColor.current)
    }

@Composable
private fun SortSheet(list: FilesList, onDismiss: () -> Unit, onChoose: (DocSort) -> Unit) = PrintJetSheet(onDismiss) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Text("Sort by", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        // Recent mixes the documents of all folders: only at the top.
        for (s in DocSort.entries) if (s != DocSort.RECENT || list.folder == null) Row(
            Modifier.fillMaxWidth().selectable(list.sort == s, role = Role.RadioButton) { onChoose(s) }.heightIn(min = 52.dp).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(s.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            if (list.sort == s) Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun FilterChips(chosen: List<DocFilter>, onTap: (DocFilter?) -> Unit) {
    val scroll = rememberScrollState()
    // A chosen chip goes to the front: so does the row.
    LaunchedEffect(chosen) { scroll.animateScrollTo(0) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        FilterChip(chosen.isEmpty(), { onTap(null) }, { Text("All") })
        for (f in chosen.chips()) FilterChip(f in chosen, { onTap(f) }, { Text(f.title) })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectBar(count: Int, all: Boolean, onAll: (Boolean) -> Unit, onClose: () -> Unit) = TopAppBar(
    navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "End selecting") } },
    title = { Text("Selected: $count", maxLines = 1, overflow = TextOverflow.Ellipsis) },
    actions = {
        val what = if (all) "Deselect all" else "Select all"
        if (isTextLarge()) IconButton(onClick = { onAll(!all) }) { Icon(if (all) Icons.Outlined.Deselect else Icons.Outlined.SelectAll, contentDescription = what) }
        else TextButton(onClick = { onAll(!all) }) { Text(what) }
    },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
)

/** While selecting: delete, more, share; in the bin: restore, more, delete. More holds all there is for them. */
@Composable
private fun SelectActions(docs: List<Doc>, inBin: Boolean, actions: DocActions) {
    var more by remember { mutableStateOf(false) }
    val menu = if (docs.isEmpty()) emptyList() else actions.menu(docs)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth()) {
                @Composable
                fun Do(title: String, icon: ImageVector) = menu.firstOrNull { it.title == title }.let { a -> BarAction(title, icon, a != null, Modifier.weight(1f)) { a?.run?.invoke() } }
                if (inBin) Do("Restore", Icons.Outlined.RestoreFromTrash) else Do("Delete", Icons.Outlined.Delete)
                Box(Modifier.weight(1f)) {
                    BarAction("More", Icons.Filled.MoreVert, menu.isNotEmpty(), Modifier.fillMaxWidth()) { more = true }
                    ActionMenu(more, { more = false }) { menu }
                }
                if (inBin) Do("Delete", Icons.Outlined.Delete) else Do("Share", Icons.Outlined.Share)
            }
        }
    }
}

@Composable
private fun BarAction(title: String, icon: ImageVector, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) = TextButton(onClick, modifier, enabled) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null)
        Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** What stands where nothing is listed; [under] the Safe or the bin it can't say that nothing is here. */
@Composable
private fun Nothing(list: FilesList, under: Boolean, onAll: () -> Unit) {
    val wide = Modifier.fillMaxWidth()
    when {
        FilesModel.isBin(list.folder) -> EmptyState(Icons.Outlined.Delete, "The bin is empty", "What you delete stays here until you empty the bin.", wide)
        list.inBin -> EmptyState(Icons.Outlined.FolderOpen, "Nothing in here", "This folder is empty.", wide)
        !list.filters.isNullOrEmpty() -> EmptyState(Icons.Outlined.FilterListOff, "No document fits", "Nothing here fits the chosen filters.", wide) { Button(onClick = onAll) { Text("Show all") } }
        list.isMixed -> EmptyState(Icons.Outlined.FolderOpen, "No documents yet", "Documents you add or open are listed here.", wide)
        else -> EmptyState(Icons.Outlined.FolderOpen, if (under) "No documents here yet" else "Nothing in here yet", "Scan a page, or bring in a picture or a file with the + button.", wide)
    }
}

@Composable
private fun Tip(title: String, text: String, onDone: () -> Unit) = PrintJetSheet(onDone) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onDone, Modifier.align(Alignment.End)) { Text("Got it") }
    }
}

/** The open folder was deleted, from its own menu for example: on to the one around it. */
@Composable
private fun LeaveFolderThatIsGone(model: FilesModel, list: FilesList) {
    val before = remember { arrayOfNulls<FilesList>(1) }
    LaunchedEffect(list) {
        val last = before[0]
        before[0] = list
        val id = list.folder ?: return@LaunchedEffect
        if (last?.folder != id || last.open == null) return@LaunchedEffect
        if (list.open == null || list.inBin && !last.inBin) model.openFolder(last.open?.folder?.takeIf { f -> list.tree[f]?.let(list.tree::isBinned) != true && (list.tree[f] != null || Library.isSafe(f)) })
    }
}

/**
 * The Safe and locked folders close when the Files tab or the app is left. A camera or file
 * picker that PrintJet has opened itself doesn't count for a while, nor does turning the phone.
 */
@Composable
private fun CloseLockedWhenLeft(model: FilesModel) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, model) {
        fun turning() = context.findActivity()?.isChangingConfigurations == true
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !turning()) model.leftApp(SystemClock.elapsedRealtime(), forOwn = opensItsOwn(context))
            if (event == Lifecycle.Event.ON_START) model.cameBack(SystemClock.elapsedRealtime())
        }
        owner.lifecycle.addObserver(watch)
        onDispose {
            owner.lifecycle.removeObserver(watch)
            if (!turning()) model.closeLocked(leftApp = false)
        }
    }
}

/** Something that PrintJet started stands over its own screen: they are in one task. */
private fun opensItsOwn(context: Context): Boolean = runCatching {
    context.getSystemService(ActivityManager::class.java).appTasks.any { it.taskInfo.numActivities > 1 }
}.getOrDefault(false)
