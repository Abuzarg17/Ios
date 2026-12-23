package app.printjet.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.FindInPage
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import app.printjet.convert.Converters
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.FilePrefs
import app.printjet.files.FilesModel
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.lock.Safe
import app.printjet.text.DocText
import kotlinx.coroutines.Job

/** One entry of the menu of a document or a folder. */
class DocAction(val title: String, val icon: ImageVector, val run: () -> Unit)

/** What can be done with documents and folders of My files, from the list and from an open document. */
@Stable
class DocActions internal constructor(
    /** The menu for [docs] (one or several), in its order; only what fits them. Asks for PINs itself. */
    val menu: (docs: List<Doc>) -> List<DocAction>
)

/** The dialog that is open over the list or the document. */
private enum class Asking { RENAME, LOCK, REMINDER, MOVE, COPY, DELETE, EMPTY_BIN }

/** [DocActions], with the dialogs they need: rename, move, delete, PIN, reminder… */
@Composable
fun rememberDocActions(model: FilesModel, host: ToolHost, unlock: Unlock = rememberUnlock(), safe: Safe = rememberSafe()): DocActions {
    val library = model.library
    val ask by rememberUpdatedState(unlock)
    val latestHost by rememberUpdatedState(host)
    // What is asked, and about which documents. Not kept when Android closes PrintJet: their PINs
    // were entered before the dialog came. Turning or folding the phone doesn't close it.
    var asking by remember { mutableStateOf<Asking?>(null) }
    var about by remember { mutableStateOf(emptyList<String>()) }
    var finding by remember { mutableStateOf<String?>(null) }
    var copying by remember { mutableStateOf<Pair<String, Job>?>(null) }

    fun show(dialog: Asking, docs: List<Doc>) {
        about = docs.map { it.id }
        asking = dialog
    }

    fun close() {
        asking = null
    }

    fun remove(docs: List<Doc>) {
        if (FilePrefs.bin(model.getApplication())) model.work { model.bin(docs) }
        else model.work("Deleted") { model.erase(docs.map { it.id }) }
    }

    val actions = remember(model) {
        DocActions { docs ->
            val tree = library.tree
            if (docs.isEmpty()) emptyList()
            else if (docs.all(tree::isBinned)) binMenu(
                restore = { model.work(if (docs.size == 1) "Restored" else "${items(docs.size)} restored") { library.restore(outermostFirst(docs)) } },
                delete = { ask.ask(tree.allOf(docs)) { model.work("Deleted for good") { model.erase(docs.map { it.id }) } } },
                empty = { show(Asking.EMPTY_BIN, docs) }
            )
            else docMenu(docs, tree, object : DocWork {
                // The PINs of what was chosen, so a locked folder's own too.
                override fun open(tool: Tool, with: List<Doc>) = ask.ask(docs) { latestHost.open(tool, with.map(library::uriOf)) }
                override fun print(doc: Doc) = ask.ask(listOf(doc)) { latestHost.print(library.fileOf(doc)) }
                override fun find(doc: Doc) = ask.enter(doc) { finding = doc.id }
                override fun lock(doc: Doc) = show(Asking.LOCK, docs)
                override fun star(doc: Doc) {
                    model.work { library.update(doc.id) { it.copy(starred = !doc.starred) } }
                }
                override fun remind(doc: Doc) = ask.enter(doc) { show(Asking.REMINDER, docs) }
                override fun rename(doc: Doc) = ask.enter(doc) { show(Asking.RENAME, docs) }
                override fun move() = show(Asking.MOVE, docs)
                override fun copy() = show(Asking.COPY, docs)
                override fun delete() = ask.ask(if (FilePrefs.bin(model.getApplication())) docs else tree.allOf(docs)) {
                    if (FilePrefs.bin(model.getApplication()) && automatic(library, docs).isEmpty()) remove(docs) else show(Asking.DELETE, docs)
                }
            })
        }
    }

    val all by library.docs.collectAsState()
    val tree = remember(all) { DocTree(all) }
    val docs = about.mapNotNull { tree[it] }
    when (asking.takeIf { docs.isNotEmpty() }) {
        Asking.RENAME -> RenameSheet(docs[0], tree, onName = { name ->
            model.work { library.update(docs[0].id) { it.copy(name = name, used = System.currentTimeMillis()) } }
            close()
        }, onDismiss = ::close)
        Asking.LOCK -> LockDialog(docs[0], ::close)
        Asking.REMINDER -> ReminderScreen(docs[0], ::close)
        Asking.MOVE, Asking.COPY -> {
            val copy = asking == Asking.COPY
            // Move starts where they are, Copy in the folder that is open: both have been opened by now.
            val start = remember { (if (copy) model.folder.value else docs[0].folder).takeIf { Library.isSafe(it) || tree[it]?.let { f -> !tree.isBinned(f) } == true } }
            fun follow(what: String, job: Job) {
                copying = what to job
                job.invokeOnCompletion { if (copying?.second == job) copying = null }
            }
            FolderChooser(model, docs, copy, start, unlock, safe, onDismiss = ::close, onDocument = { to ->
                close()
                ask.ask(docs) { follow("Adding the pages…", model.work("Pages added to “${to.name}”") { model.addPages(docs, to, move = !copy) }) }
            }, onFolder = { folder ->
                close()
                // The place first, then the PINs.
                ask.ask(docs) {
                    val ids = docs.map { it.id }
                    val to = "to “${library.tree.title(folder)}”"
                    if (!copy) model.work("${items(docs.size)} moved $to") { library.move(ids, folder) }
                    else follow("Copying…", model.work("${items(docs.size)} copied $to") { library.copy(ids, folder) })
                }
            })
        }
        Asking.DELETE -> DeleteDialog(library, docs, FilePrefs.bin(model.getApplication()), onDelete = { close(); remove(docs) }, onDismiss = ::close)
        Asking.EMPTY_BIN -> EmptyBinDialog(model, tree.root(docs[0]), unlock, ::close)
        null -> Unit
    }
    tree[finding]?.let { d -> FindSheet(library, d, onFound = { page ->
        finding = null
        PageInView.leave(library.uriOf(d), page)
        host.show(d.id)
    }, onDismiss = { finding = null }) }
    copying?.let { (what, job) -> CopyingDialog(what, onCancel = { job.cancel() }) }
    return actions
}

/** What was deleted by itself before what is inside a deleted folder: one whose folder comes back with it stays in there. */
private fun outermostFirst(docs: List<Doc>): List<String> = docs.sortedBy { it.binned == null }.map { it.id }

/** What the entries of [docMenu] do. */
internal interface DocWork {
    /** Opens the tool with these files; a folder goes along only for packing. */
    fun open(tool: Tool, with: List<Doc>)
    fun print(doc: Doc)
    fun find(doc: Doc)
    fun lock(doc: Doc)
    fun star(doc: Doc)
    fun remind(doc: Doc)
    fun rename(doc: Doc)
    fun move()
    fun copy()
    fun delete()
}

/**
 * The menu for [docs] in the usual order, with what PrintJet has besides (Print for every file
 * that prints, Edit PDF, Sign, Star) next to what is like it. Share and packing get a folder as it
 * is, the other tools the documents in it.
 */
internal fun docMenu(docs: List<Doc>, tree: DocTree, work: DocWork): List<DocAction> = buildList {
    val one = docs.singleOrNull()
    val doc = one?.takeIf { !it.isFolder }
    val files = docs.flatMap { if (it.isFolder) tree.under(it.id) else listOf(it) }.filter { !it.isFolder }.distinctBy { it.id }
    fun fits(tool: Tool, some: List<Doc> = files) = some.isNotEmpty() && some.all { tool.canTake(it) }
    fun add(tool: Tool, title: String = tool.title, icon: ImageVector = tool.icon, some: List<Doc> = files) = add(DocAction(title, icon) { work.open(tool, some) })

    if (files.isNotEmpty()) add(Tool.SHARE, some = docs)
    if (doc != null) {
        if (doc.kind in PRINTS && readable(doc.extension)) add(DocAction("Print", Icons.Outlined.Print) { work.print(doc) })
        for (t in listOf(Tool.EDIT, Tool.SIGN, Tool.LISTEN)) if (fits(t)) add(t)
        if (DocText.has(doc)) add(DocAction("Search in document", Icons.Outlined.FindInPage) { work.find(doc) })
    }
    if (one != null) add(DocAction(if (one.lock == null) "Lock" else "Unlock", if (one.lock == null) Icons.Outlined.Lock else Icons.Outlined.LockOpen) { work.lock(one) })
    if (doc != null) for (t in listOf(Tool.ASK, Tool.TRANSLATE)) if (fits(t)) add(t)

    // From a folder, what can be converted; of files that were marked, all have to.
    val convertible = files.filter { one?.isFolder != true || Converters.formats(it.extension).isNotEmpty() }
    if (Converters.formats(convertible).isNotEmpty()) add(Tool.CONVERT, some = convertible)
    if (doc != null && fits(Tool.COMPRESS)) add(Tool.COMPRESS)
    val archives = docs.all { it.kind == Kind.ARCHIVE && !it.isFolder }
    if (files.isNotEmpty() && !archives) add(Tool.ZIP, "Pack", Icons.Outlined.FolderZip, docs)
    if (archives) add(Tool.ZIP, "Unpack", Icons.Outlined.Unarchive, docs)
    if (one?.isFolder != true) {
        if (fits(Tool.MERGE)) add(Tool.MERGE)
        if (doc != null && fits(Tool.SPLIT) && doc.pages > 1) add(Tool.SPLIT)
    }

    if (doc != null) add(DocAction(if (doc.starred) "Remove star" else "Star", if (doc.starred) Icons.Outlined.Star else Icons.Outlined.StarOutline) { work.star(doc) })
    if (one != null) {
        add(DocAction(if (one.reminder == null) "Set reminder" else "Edit reminder", Icons.Outlined.Notifications) { work.remind(one) })
        add(DocAction("Rename", Icons.Outlined.DriveFileRenameOutline) { work.rename(one) })
    }
    val move = DocAction("Move", Icons.AutoMirrored.Outlined.DriveFileMove, work::move)
    val copy = DocAction("Copy", Icons.Outlined.ContentCopy, work::copy)
    addAll(if (doc != null) listOf(copy, move) else listOf(move, copy))
    add(DocAction("Delete", Icons.Outlined.Delete, work::delete))
}

/** What can be chosen to print, in the menu and from Home. */
internal val PRINTS = setOf(Kind.PDF, Kind.PICTURE, Kind.WORD)

private fun binMenu(restore: () -> Unit, delete: () -> Unit, empty: () -> Unit) = listOf(
    DocAction("Restore", Icons.Outlined.RestoreFromTrash, restore),
    DocAction("Delete", Icons.Outlined.DeleteForever, delete),
    DocAction("Empty bin", Icons.Outlined.DeleteSweep, empty)
)
