package app.printjet.ui

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.RequestQuote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import app.printjet.ai.Claude
import app.printjet.ai.SmartNames
import app.printjet.files.Doc
import app.printjet.files.DocNames
import app.printjet.files.DocTree
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.files.FolderName
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.NameRules
import app.printjet.lock.Safe
import app.printjet.pdftools.LockedPdfException
import app.printjet.text.DocText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The dialogs of My files: rename, new folder, move and copy, delete, find in a document.

/** A folder's picture: the one of the name it was made with (Doc.icon), or a plain folder. */
fun folderIcon(icon: String?): ImageVector = when (FolderName.ofIcon(icon)) {
    FolderName.CONTRACTS -> Icons.Outlined.Gavel
    FolderName.INVOICES -> Icons.Outlined.RequestQuote
    FolderName.RECEIPTS -> Icons.AutoMirrored.Outlined.ReceiptLong
    FolderName.TAXES -> Icons.Outlined.AccountBalance
    FolderName.PROJECTS -> Icons.Outlined.WorkOutline
    FolderName.CHEQUES -> Icons.Outlined.Payments
    FolderName.HEALTH -> Icons.Outlined.HealthAndSafety
    FolderName.HOME -> Icons.Outlined.Home
    FolderName.DOCUMENTS -> Icons.Outlined.Description
    FolderName.ASSIGNMENTS -> Icons.Outlined.Edit
    FolderName.PRESENTATIONS -> Icons.Outlined.Slideshow
    FolderName.MATERIALS -> Icons.Outlined.MenuBook
    FolderName.TIMETABLES -> Icons.Outlined.CalendarMonth
    null -> Icons.Outlined.Folder
}

/** “Report”, or 3 items. */
internal fun called(docs: List<Doc>): String = docs.singleOrNull()?.let { "“${it.name}”" } ?: "${docs.size} items"

internal fun items(n: Int) = if (n == 1) "1 item" else "$n items"

/** The name of a folder by its id: the Safe has no entry of its own, and the top is My files. */
internal fun DocTree.title(folder: String?): String = if (Library.isSafe(folder)) "Safe" else this[folder]?.name ?: "My files"

private fun FilesModel.toast(text: String) = Toast.makeText(getApplication<Application>(), text, Toast.LENGTH_SHORT).show()

/** Changes My files even if the screen that asked for it is left meanwhile; [done] is told to the user, and a problem too. */
internal fun FilesModel.work(done: String? = null, what: suspend () -> Unit): Job = viewModelScope.launch(Dispatchers.Main.immediate) {
    try {
        what()
        done?.let { toast(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Our own reasons are sentences.
        toast(e.message?.takeIf { it.endsWith(".") } ?: "That didn't work. Try again.")
    } catch (e: OutOfMemoryError) {
        toast("This file is too big for this phone.")
    }
}

/** A new name for [doc]; [onName] gets one that is allowed and free. */
@Composable
internal fun RenameSheet(doc: Doc, tree: DocTree, onName: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Not kept when Android closes PrintJet: it may be the name of something private.
    var name by remember(doc.id) { mutableStateOf(TextFieldValue(doc.name, TextRange(0, doc.name.length))) }
    var smart by remember { mutableStateOf(SmartNames.isOn(context)) }
    val problem = NameRules.problem(name.text, doc.extension, doc.isFolder, doc.folder, tree, except = doc.id)
    val can = problem == null && name.text.trim() != doc.name
    val focus = remember { FocusRequester() }
    fun rename() {
        if (can) onName(name.text.trim())
    }
    PrintJetSheet(onDismiss) {
        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SheetTitle(if (doc.isFolder) "Rename folder" else "Rename file")
            NameField(name, { name = it }, problem, Modifier.focusRequester(focus), doc.extension, ::rename)
            if (!doc.isFolder && Claude.available) SwitchLine("Name new scans by AI", smart, "The first 1,000 letters of each new scan's text are sent to Anthropic, without asking.") {
                smart = it
                SmartNames.setOn(context, it)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(onClick = ::rename, enabled = can, modifier = Modifier.weight(1f)) { Text("Rename") }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

@Composable
private fun SwitchLine(title: String, on: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    Switch(checked = on, onCheckedChange = null)
}

@Composable
private fun NameField(name: TextFieldValue, onChange: (TextFieldValue) -> Unit, problem: String?, modifier: Modifier, extension: String, onDone: () -> Unit) = OutlinedTextField(
    name, onChange, modifier.fillMaxWidth(),
    label = { Text("Name") },
    suffix = if (extension.isEmpty()) null else { { Text(".$extension") } },
    trailingIcon = if (name.text.isEmpty()) null else { { IconButton(onClick = { onChange(TextFieldValue()) }) { Icon(Icons.Outlined.Close, contentDescription = "Clear") } } },
    isError = problem != null,
    supportingText = problem?.let { { Text(it) } },
    singleLine = true,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { onDone() })
)

/**
 * Makes a folder in [folder] (null: at the top): its own name or one of those offered, with a PIN
 * if wanted. [onMade] gets the folder as soon as it is there, [onDone] comes when all is finished
 * or was cancelled.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewFolderSheet(model: FilesModel, folder: String?, onMade: (Doc) -> Unit = {}, onDone: () -> Unit) {
    val docs by model.library.docs.collectAsState()
    val tree = remember(docs) { DocTree(docs) }
    // Not kept when Android closes PrintJet: [folder] may be behind a PIN.
    var name by remember { mutableStateOf(TextFieldValue(DocNames.numbered("Folder") { model.library.tree.isTaken(it, "", true, folder) })) }
    var locked by remember { mutableStateOf(false) }
    var made by remember { mutableStateOf<String?>(null) }
    val problem = NameRules.problem(name.text, "", true, folder, tree)
    var making by remember { mutableStateOf(false) }

    // The PIN belongs to a folder that exists. If it is cancelled, the folder stays, open.
    made?.let { id ->
        val doc = tree[id]
        if (doc != null) LockDialog(doc, onDone) else LaunchedEffect(Unit) { onDone() }
        return
    }

    fun make() {
        if (problem != null || making) return
        making = true
        val title = name.text.trim()
        val icon = FolderName.entries.firstOrNull { it.title == title }?.icon
        model.work {
            try {
                val doc = model.library.addFolder(title, folder) { it.copy(icon = icon) }
                onMade(doc)
                if (locked) made = doc.id else onDone()
            } finally {
                making = false
            }
        }
    }

    PrintJetSheet(onDone) {
        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SheetTitle("New folder")
            NameField(name, { name = it }, problem.takeIf { !making }, Modifier, "", ::make)
            SwitchLine("Lock with a PIN", locked) { locked = it }
            for ((group, names) in FolderName.offered(tree, folder)) {
                Text(group, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    names.forEach { n ->
                        FilterChip(
                            selected = name.text == n.title,
                            onClick = { name = TextFieldValue(n.title, TextRange(n.title.length)) },
                            label = { Text(n.title) },
                            leadingIcon = { Icon(folderIcon(n.icon), contentDescription = null, modifier = Modifier.size(18.dp)) }
                        )
                    }
                }
            }
            Button(onClick = ::make, enabled = !making && problem == null, modifier = Modifier.fillMaxWidth()) { Text("Create folder") }
        }
    }
}

@Composable
internal fun SheetTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })

@Composable
internal fun SearchField(text: String, hint: String, modifier: Modifier = Modifier, onText: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        text, onText, modifier.fillMaxWidth(),
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = if (text.isEmpty()) null else { { IconButton(onClick = { onText("") }) { Icon(Icons.Outlined.Close, contentDescription = "Clear") } } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        // The results come while typing: the key only makes room for them.
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() })
    )
}

/** Where the user is in a sheet with folders, and the way back up. */
@Composable
internal fun FolderPlace(tree: DocTree, at: String?, onUp: () -> Unit, actions: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    if (at != null) IconButton(onClick = onUp) {
        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to ${tree.title(tree[at]?.folder)}")
    }
    Text(tree.title(at), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    actions()
}

/** Asks for a folder's own PIN, if it has one, before the user goes in. */
internal fun Unlock.enter(folder: Doc, then: () -> Unit) = if (folder.lock == null) then() else open(listOf(folder), then)

/**
 * Asks where [docs] go: a folder, the top of My files, the Safe, or a folder made here. It starts
 * in [start]. [onFolder] gets its id. A folder can be moved into neither itself nor one it holds;
 * those aren't offered. If all are PDFs, another PDF can be tapped as well: [onDocument] gets it
 * once the user has said yes to having the pages added at its end.
 */
@Composable
internal fun FolderChooser(
    model: FilesModel, docs: List<Doc>, copy: Boolean, start: String?, unlock: Unlock, safe: Safe,
    onFolder: (String?) -> Unit, onDocument: (Doc) -> Unit, onDismiss: () -> Unit
) {
    val all by model.library.docs.collectAsState()
    val tree = remember(all) { DocTree(all) }
    // Not kept when Android closes PrintJet: a locked folder or the Safe would open without its PIN.
    var at by remember { mutableStateOf(start) }
    var search by remember { mutableStateOf("") }
    var making by remember { mutableStateOf(false) }
    var onto by remember { mutableStateOf<Doc?>(null) }
    fun go(folder: String?) {
        at = folder
        search = ""
    }
    KeepUnlocked { if (tree.isLocked(at)) { go(null); making = false; onto = null } }
    val chosen = docs.map { it.id }.toSet()
    val folders = remember(tree, at, search, chosen) { tree.targets(at, search.trim(), if (copy) emptySet() else chosen) }
    val pdfs = remember(tree, at, search, chosen) { if (docs.all { it.kind == Kind.PDF }) tree.pdfs(at, search.trim(), chosen) else emptyList() }
    fun path(doc: Doc) = (listOf(if (tree.isInSafe(doc)) "Safe" else "My files") + tree.around(doc).map { it.name }).joinToString(" / ")

    PrintJetSheet(onDismiss) {
        BackHandler(enabled = at != null || search.isNotEmpty()) { go(if (search.isNotEmpty()) at else tree[at]?.folder) }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding().padding(bottom = 12.dp)) {
            // All in the list but the buttons, so that a low screen has room for it.
            LazyColumn(Modifier.weight(1f)) {
                item(key = "head") {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SheetTitle((if (copy) "Copy " else "Move ") + called(docs))
                        SearchField(search, "Search folders") { search = it }
                        FolderPlace(tree, at, onUp = { go(tree[at]?.folder) }) {
                            IconButton(onClick = { making = true }) { Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New folder") }
                        }
                    }
                }
                if (at == null && search.isBlank() && safe.visible) item(key = Library.SAFE) {
                    Row2("Safe", leading = { IconBadge(Icons.Outlined.Security) }, onClick = { safe.open { go(it) } }, trailing = { Icon(Icons.Outlined.Lock, contentDescription = "Locked", tint = MaterialTheme.colorScheme.onSurfaceVariant) })
                }
                items(folders, key = { it.id }) { f ->
                    Row2(
                        f.name,
                        if (search.isNotBlank()) path(f) else if (f.lock == null) inside(tree, f) else null,
                        leading = { IconBadge(folderIcon(f.icon)) },
                        onClick = { unlock.enter(f) { go(f.id) } },
                        trailing = {
                            if (f.lock != null) Icon(Icons.Outlined.Lock, contentDescription = "Locked", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            else Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    )
                }
                if (pdfs.isNotEmpty()) item(key = "pdfs") {
                    Text("Or add the pages to a PDF", Modifier.padding(horizontal = 16.dp).padding(top = 16.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(pdfs, key = { it.id }) { d ->
                    Row2(
                        d.name, if (search.isNotBlank()) path(d) else d.detail(tree),
                        leading = { RowPicture(d, tree, model.library) },
                        onClick = { unlock.enter(d) { onto = d } }
                    )
                }
                if (folders.isEmpty() && pdfs.isEmpty()) item(key = "none") { None(if (search.isBlank()) "No folders here." else "No folder with this name.") }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                // Not while searching: the open folder isn't on the screen then. And where they are already, there is nothing to move.
                Button(onClick = { onFolder(at) }, enabled = search.isEmpty() && (copy || docs.any { it.folder != at }), modifier = Modifier.weight(1f)) { Text(if (copy) "Copy here" else "Move here") }
            }
        }
    }
    if (making) NewFolderSheet(model, at, onMade = { go(it.id) }) { making = false }
    onto?.let { d -> AddPagesDialog(docs, d, copy, onAdd = { onto = null; onDocument(d) }, onDismiss = { onto = null }) }
}

/** A document's picture in a list to choose from; a lock says that its PIN is asked. */
@Composable
internal fun RowPicture(doc: Doc, tree: DocTree, library: Library) =
    if (doc.lock == null) DocPicture(doc, tree, library, Modifier.size(44.dp), icon = 24.dp)
    else Box(Modifier.size(44.dp), Alignment.Center) { Icon(Icons.Outlined.Lock, contentDescription = "Locked", tint = MaterialTheme.colorScheme.onSurfaceVariant) }

/** The folders to choose from in [at], or with [search] in their name those everywhere, but not the [moved] ones and what they hold. */
internal fun DocTree.targets(at: String?, search: String, moved: Set<String>): List<Doc> {
    if (search.isEmpty()) return children(at).filter { it.isFolder && it.id !in moved }
    return named(at, search).filter { d -> d.isFolder && (around(d) + d).none { it.id in moved } }
}

/** The PDFs that pages can be added to, in the same places. */
internal fun DocTree.pdfs(at: String?, search: String, chosen: Set<String>): List<Doc> =
    (if (search.isEmpty()) children(at) else named(at, search)).filter { !it.isFolder && it.kind == Kind.PDF && it.id !in chosen }

/** Everything with [search] in its name that shows without a PIN, and what is in [at]: whoever is in there has entered its PIN. */
private fun DocTree.named(at: String?, search: String): List<Doc> =
    (open(null) + open(at)).distinctBy { it.id }.filter { it.name.contains(search, ignoreCase = true) }.sortedBy { it.name.lowercase() }

private fun inside(tree: DocTree, folder: Doc) = tree.children(folder.id).size.let { if (it == 0) "No items" else items(it) }

@Composable
internal fun None(text: String) =
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 24.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Copying goes on; shown only when it takes a moment. */
@Composable
internal fun CopyingDialog(title: String, onCancel: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(400)
        shown = true
    }
    if (shown) AlertDialog(
        onDismissRequest = {},
        title = { Text(title) },
        text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

/** Asks before [docs] are deleted, for good or into the bin ([bin]), when that needs a word. */
@Composable
internal fun DeleteDialog(library: Library, docs: List<Doc>, bin: Boolean, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val tree = library.tree
    val files = docs.filter { it.isFolder }.flatMap { tree.under(it.id) }.count { !it.isFolder }
    val text = listOfNotNull(
        when {
            bin -> "You can bring it back from the bin.".takeIf { docs.size == 1 } ?: "You can bring them back from the bin."
            files == 1 -> "The file inside goes too. This can't be undone."
            files > 1 -> "The $files files inside go too. This can't be undone."
            else -> "This can't be undone."
        },
        automatic(library, docs).takeIf { it.isNotEmpty() }?.let { "New documents for ${it.joinToString(" and ") { f -> "“${f.name}”" }} will be kept at the top of My files from now on." }
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete ${called(docs)}?") },
        text = { Text(text.joinToString(" ")) },
        confirmButton = { TextButton(onClick = onDelete) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** The folders among [docs], and inside them, that PrintJet puts new documents of one kind into. */
internal fun automatic(library: Library, docs: List<Doc>): List<Doc> {
    val tree = library.tree
    return docs.filter { it.isFolder }.flatMap { listOf(it) + tree.under(it.id) }.filter { it.isFolder && library.autoOf(it) != null }
}

/** Asks, then deletes all that is in the bin of My files (null), or in that of the Safe [root]. */
@Composable
internal fun EmptyBinDialog(model: FilesModel, root: String?, unlock: Unlock, onDone: () -> Unit) = AlertDialog(
    onDismissRequest = onDone,
    title = { Text("Empty the bin?") },
    text = { Text("Everything in it is deleted for good. This can't be undone.") },
    confirmButton = {
        TextButton(onClick = {
            val bin = model.library.tree.binOf(root)
            onDone()
            unlock.ask(bin) { model.work("The bin is empty") { model.erase(bin.map { it.id }) } }
        }) { Text("Empty") }
    },
    dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } }
)

/** Asks, then deletes all that is in the bin and switches it off. */
@Composable
private fun BinOffDialog(model: FilesModel, unlock: Unlock, onDone: () -> Unit) = AlertDialog(
    onDismissRequest = onDone,
    title = { Text("Turn off the bin?") },
    text = { Text("Everything in it is deleted for good. From then on, what you delete is gone at once.") },
    confirmButton = {
        TextButton(onClick = {
            val bin = model.library.tree.bin
            onDone()
            unlock.ask(bin) {
                model.work("The bin is off") {
                    model.erase(bin.map { it.id })
                    FilePrefs.setBin(model.getApplication(), false)
                }
            }
        }) { Text("Turn off") }
    },
    dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } }
)

/** Deletes for good, and leaves what was open of it. */
internal suspend fun FilesModel.erase(ids: List<String>) {
    leave(ids)
    library.delete(ids)
}

/** Closes the open document or folder if it is one of these or inside one: it is about to go. */
internal fun FilesModel.leave(ids: Collection<String>) {
    val tree = library.tree
    fun goes(id: String?) = tree[id]?.let { d -> (tree.around(d) + d).firstOrNull { it.id in ids } }
    if (goes(shown.value) != null) show(null)
    goes(folder.value)?.let { openFolder(it.folder) }
}

/** What was put in the bin last, until its message is gone. The screen it was deleted from may be gone sooner. */
internal val binned = MutableStateFlow<List<Doc>>(emptyList())

private fun binPrefs(context: Context) = context.getSharedPreferences("printjet-doc-actions", 0)

internal suspend fun FilesModel.bin(docs: List<Doc>) {
    leave(docs.map { it.id })
    library.bin(docs.map { it.id })
    binned.value = docs
}

/** Out of the bin again, each to its old place in the user's own order. */
private suspend fun FilesModel.undo(docs: List<Doc>) {
    library.restore(docs.map { it.id })
    val places = docs.associate { it.id to it.place }
    for (folder in docs.mapNotNull { library.tree[it.id] }.map { it.folder }.distinct()) {
        library.arrange(library.tree.children(folder).sortedBy { places[it.id] ?: it.place }.map { it.id })
    }
}

/**
 * Says over the whole app that something went to the bin from the menu, with Undo; the first time
 * it explains the bin. MainActivity shows it once, above the tabs.
 */
@Composable
fun BinNotes(model: FilesModel, modifier: Modifier = Modifier, unlock: Unlock = rememberUnlock()) {
    val docs by binned.collectAsState()
    val context = LocalContext.current
    val bar = remember { SnackbarHostState() }
    var explain by rememberSaveable { mutableStateOf(false) }
    var off by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(docs) {
        if (docs.isEmpty()) return@LaunchedEffect
        if (!binPrefs(context).getBoolean("explained", false)) {
            explain = true
            return@LaunchedEffect
        }
        // The bar stays when the Safe or a locked folder is left, so it gives no name from in there.
        val what = if (docs.any(model.library.tree::isHidden)) items(docs.size) else called(docs)
        val answer = bar.showSnackbar("$what moved to the bin", "Undo", duration = SnackbarDuration.Long)
        if (answer == SnackbarResult.ActionPerformed) model.work { model.undo(docs) }
        binned.compareAndSet(docs, emptyList())
    }
    SnackbarHost(bar, modifier)
    fun understood() {
        binPrefs(context).edit().putBoolean("explained", true).apply()
        explain = false
        binned.value = emptyList()
    }
    val gotIt = @Composable { TextButton(onClick = ::understood) { Text("Got it") } }
    val others = @Composable {
        TextButton(onClick = { understood(); off = true }) { Text("Turn off the bin") }
        if (docs.isNotEmpty()) TextButton(onClick = { val back = docs; understood(); model.work { model.undo(back) } }) { Text("Undo") }
    }
    if (explain) AlertDialog(
        onDismissRequest = ::understood,
        title = { Text("Moved to the bin") },
        text = { Text("What you delete goes to the bin in My files. It stays there until you delete it there or bring it back.") },
        // With large text one below the other: the dialog cuts off what is higher than one line in its own row of buttons.
        confirmButton = { if (isTextLarge()) Column(horizontalAlignment = Alignment.End) { gotIt(); others() } else gotIt() },
        dismissButton = if (isTextLarge()) null else { { Row { others() } } }
    )
    if (off) BinOffDialog(model, unlock) { off = false }
}

/** One place where a document has the words looked for: its page, from 1, and the text around it. */
internal class Found(val page: Int, val before: String, val words: String, val after: String)

/** A text for [find]: spaces and line ends count the same. */
internal fun straight(text: String) = text.trim().replace(SPACES, " ")

/** The first [MOST_PLACES] places where [words] stand in [pages], whatever the case. Both have to be [straight]. [goOn] is called now and then and may throw. */
internal fun find(pages: List<String>, words: String, goOn: () -> Unit = {}): List<Found> = buildList {
    if (words.isEmpty()) return@buildList
    pages.forEachIndexed { i, text ->
        goOn()
        var at = text.indexOf(words, ignoreCase = true)
        while (at >= 0) {
            val end = at + words.length
            add(Found(i + 1, text.substring(maxOf(0, at - AROUND), at).let { if (at > AROUND) "…$it" else it }, text.substring(at, end), text.substring(end, minOf(text.length, end + AROUND))))
            if (size == MOST_PLACES) return@buildList
            at = text.indexOf(words, end, ignoreCase = true)
        }
    }
}

private val SPACES = Regex("\\s+")
private const val AROUND = 40
internal const val MOST_PLACES = 300

/** Looks for words in the text of one document, which is read on the phone first if it has none. [onFound] opens it at a page, from 0. */
@Composable
internal fun FindSheet(library: Library, doc: Doc, onFound: (page: Int) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Not kept when Android closes PrintJet, like the sheet itself.
    var words by remember { mutableStateOf("") }
    var pages by remember { mutableStateOf<List<String>?>(null) }
    var state by remember { mutableStateOf("Reading the text…") }
    var failed by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<Pair<String, List<Found>>?>(null) }
    // Main is named below: in tests this would go on in the thread of the reading.
    LaunchedEffect(doc.id, doc.changed) {
        val (text, problem) = try {
            withContext(Dispatchers.Default) { DocText.of(context, library, doc) { done, of -> if (of > 1) state = "Reading the text, page ${minOf(done + 1, of)} of $of…" }.map(::straight) } to null
        } catch (e: CancellationException) {
            throw e
        } catch (e: LockedPdfException) {
            null to "This PDF has a password. Unlock it first to search in it."
        } catch (e: IllegalStateException) {
            // Our own reasons are sentences; those of other parts name a class.
            null to (e.message?.takeIf { it.endsWith(".") } ?: DocText.NOT_READ)
        } catch (e: Exception) {
            null to DocText.NOT_READ
        } catch (e: OutOfMemoryError) {
            null to "This file is too big for this phone."
        }
        withContext(Dispatchers.Main.immediate) {
            pages = text
            problem?.let { failed = true; state = it }
        }
    }
    val wanted = straight(words)
    LaunchedEffect(pages, wanted) {
        val text = pages ?: return@LaunchedEffect
        val places = withContext(Dispatchers.Default) { find(text, wanted) { ensureActive() } }
        withContext(Dispatchers.Main.immediate) { found = wanted to places }
    }
    PrintJetSheet(onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding()) {
            item(key = "head") {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SheetTitle("Search in ${called(listOf(doc))}")
                    SearchField(words, "Words in this document") { words = it }
                    if (pages == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
                    val n = found?.takeIf { it.first == wanted }?.second?.size
                    Text(
                        when {
                            pages == null -> state
                            pages!!.all { it.isBlank() } -> "There is no text in this document."
                            wanted.isEmpty() -> "Type a word."
                            n == null -> "Searching…"
                            n == 0 -> "Not in this document."
                            n == 1 -> "Found once"
                            n == MOST_PLACES -> "The first $MOST_PLACES places. Type more to find fewer."
                            else -> "Found $n times"
                        },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            // The last ones stay until the next are there, so that the list doesn't blink at each letter.
            items(if (wanted.isEmpty()) emptyList() else found?.second.orEmpty()) { f ->
                Column(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onFound(f.page - 1) }.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    if (pages.orEmpty().size > 1) Text("Page ${f.page}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        buildAnnotatedString {
                            append(f.before)
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(f.words) }
                            append(f.after)
                        },
                        style = MaterialTheme.typography.bodyMedium.asWritten
                    )
                }
            }
        }
    }
}
