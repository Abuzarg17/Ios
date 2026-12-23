package app.printjet.ui

import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.lock.Safe
import app.printjet.office.OfficeFile
import java.io.File
import java.util.Date

/**
 * Asks for the file or [several] files a tool works on: from My files, or from anywhere on the
 * phone. Offers only the kinds the tool [takes], and of those only the files whose ending
 * [fits]: unless told otherwise those PrintJet can read, or all for a tool that takes anything.
 * Keep it with `remember` when it uses anything. [onFiles] isn't called when the user cancels.
 * When My files has nothing that fits, Android's own file picker opens at once. [problem] says in
 * a word or two why a document can't be used, though its kind fits; it stands there greyed out.
 */
@Composable
fun rememberFilePicker(
    takes: Set<Kind>, several: Boolean = false, problem: (Doc) -> String? = { null },
    fits: (String) -> Boolean = usual(takes),
    unlock: Unlock = rememberUnlock(), onFiles: (List<Uri>) -> Unit
): () -> Unit {
    val library = Library.of(LocalContext.current)
    val latest by rememberUpdatedState(onFiles)
    var open by rememberSaveable { mutableStateOf(false) }
    // The ids of the ticked ones, in the order they were ticked.
    // Kept in case Android closes PrintJet while its own picker is open, but for private ones, whose PIN was asked when they were ticked.
    val openOnly = remember(library) { listSaver<List<String>, String>({ ids -> library.tree.let { t -> ids.filter { t[it]?.let(t::isPrivate) == false } } }, { it }) }
    var ticked by rememberSaveable(stateSaver = openOnly) { mutableStateOf(emptyList<String>()) }

    /** What was ticked before comes first; a document that is gone by now stays away. */
    fun take(more: List<Uri>) {
        val all = ticked.mapNotNull { library.tree[it] }.map(library::uriOf) + more
        open = false
        ticked = emptyList()
        if (all.isNotEmpty()) latest(all)
    }

    // Registered all the time: Android may close PrintJet while its picker is open.
    val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { take(listOf(it)) } }
    val many = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { u -> if (u.isNotEmpty()) take(u) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> u?.let { take(listOf(it)) } }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { u -> if (u.isNotEmpty()) take(u) }
    fun phone() {
        // Only now: Home has a picker, too, and asking Android for the types takes a while.
        val types = takes.flatMap { it.mimes(fits) }.distinct().toTypedArray()
        if (several) many.launch(types) else one.launch(types)
    }

    // It waits below a screen that comes over its own, as when another app hands over a document to print.
    if (open && !LocalCovered.current) FileChooser(
        library, takes, several, ticked, problem,
        onTick = { doc -> ticked = if (doc.id in ticked) ticked - doc.id else ticked + doc.id },
        onFile = { doc -> ticked = listOf(doc.id); take(emptyList()) },
        onTicked = { take(emptyList()) },
        onPhone = ::phone,
        onPhotos = if (Kind.PICTURE !in takes) null else {
            {
                val pictures = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                if (several) photos.launch(pictures) else photo.launch(pictures)
            }
        },
        onDismiss = { open = false; ticked = emptyList() },
        unlock = unlock, ending = fits
    )
    return remember(one, many, several, takes, fits) { { if (library.tree.offers(takes, fits)) open = true else phone() } }
}

/** For a tool that opened without a file: asks for one at once, but not again when the user comes back without one. */
@Composable
internal fun ChooseAtOnce(needed: Boolean, choose: () -> Unit) {
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked && needed) choose()
        asked = true
    }
}

private val anyEnding: (String) -> Boolean = { true }

/** OpenDocument texts count as Word files, but nothing in PrintJet reads them yet: they are only kept. */
internal val readable: (String) -> Boolean = { Kind.of(it) != Kind.WORD && Kind.of(it) != Kind.SLIDES || OfficeFile.canRead(it) }

private fun usual(takes: Set<Kind>) = if (Kind.OTHER in takes) anyEnding else readable

/** Whether this build has the tool, and it can open [doc]. */
internal fun Tool.canTake(doc: Doc): Boolean = this in Tool.all && fits(doc, takes, usual(takes))

private fun fits(doc: Doc, takes: Set<Kind>, ending: (String) -> Boolean) = !doc.isFolder && (doc.kind in takes || Kind.OTHER in takes) && ending(doc.extension)

/** Whether My files has something for a tool, in a locked folder too; the Safe isn't given away. */
internal fun DocTree.offers(takes: Set<Kind>, ending: (String) -> Boolean = anyEnding): Boolean = docs.any { fits(it, takes, ending) && !isBinned(it) && !isInSafe(it) }

/**
 * The documents to choose from: at the top those of all folders that are open, elsewhere those of
 * the folder [at] and of the open ones within it; with [search] in their name; the newest first.
 */
internal fun DocTree.choice(takes: Set<Kind>, at: String?, search: String, ending: (String) -> Boolean = anyEnding): List<Doc> {
    fun within(folder: String?): List<Doc> = children(folder).flatMap { if (!it.isFolder) listOf(it) else if (it.lock == null) within(it.id) else emptyList() }
    return within(at).filter { fits(it, takes, ending) && it.name.contains(search, ignoreCase = true) }.sortedByDescending { it.changed }
}

/** The folders in [at] worth opening: they hold something that fits, or are locked, which says nothing about what they hold. */
internal fun DocTree.choiceFolders(takes: Set<Kind>, at: String?, ending: (String) -> Boolean = anyEnding): List<Doc> =
    children(at).filter { f -> f.isFolder && (f.lock != null || under(f.id).any { fits(it, takes, ending) }) }

@Composable
internal fun FileChooser(
    library: Library, takes: Set<Kind>, several: Boolean, ticked: List<String>, problem: (Doc) -> String?,
    onTick: (Doc) -> Unit, onFile: (Doc) -> Unit, onTicked: () -> Unit, onPhone: (() -> Unit)?, onPhotos: (() -> Unit)?, onDismiss: () -> Unit,
    unlock: Unlock = rememberUnlock(), safe: Safe = rememberSafe(),
    ending: (String) -> Boolean = anyEnding
) {
    val docs by library.docs.collectAsState()
    val tree = remember(docs) { DocTree(docs) }
    // Not kept when Android closes PrintJet: a locked folder or the Safe would open without its PIN.
    var at by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    fun go(folder: String?) {
        at = folder
        search = ""
    }
    KeepUnlocked { if (tree.isLocked(at)) go(null) }
    val files = remember(tree, takes, at, search, ending) { tree.choice(takes, at, search.trim(), ending) }
    val folders = remember(tree, takes, at, ending) { tree.choiceFolders(takes, at, ending) }

    PrintJetSheet(onDismiss) {
        BackHandler(enabled = at != null || search.isNotEmpty()) { go(if (search.isNotEmpty()) at else tree[at]?.folder) }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding()) {
            // All in the list but the button, so that a low screen has room for it.
            LazyColumn(Modifier.weight(1f)) {
                item(key = "head") {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SheetTitle(if (several) "Choose files" else "Choose a file")
                        // Not where only a document of My files will do.
                        if (onPhone != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SourceButton(Icons.Outlined.PhoneAndroid, "On this phone", Modifier.weight(1f), onPhone)
                            onPhotos?.let { SourceButton(Icons.Outlined.PhotoLibrary, "Photos", Modifier.weight(1f), it) }
                        }
                        SearchField(search, "Search ${tree.title(at)}") { search = it }
                        if (at != null) FolderPlace(tree, at, onUp = { go(tree[at]?.folder) })
                    }
                }
                if (search.isBlank() && (folders.isNotEmpty() || at == null && safe.visible)) item(key = "folders") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (at == null && safe.visible) item(key = Library.SAFE) { FolderChip("Safe", Icons.Outlined.Security) { safe.open { go(it) } } }
                        items(folders, key = { it.id }) { f ->
                            FolderChip(f.name, if (f.lock == null) folderIcon(f.icon) else Icons.Outlined.Lock) { unlock.enter(f) { go(f.id) } }
                        }
                    }
                }
                items(files, key = { it.id }) { doc ->
                    val on = doc.id in ticked
                    val why = problem(doc)
                    // A PIN is asked when the document is chosen, so what is ticked is open.
                    fun choose(then: (Doc) -> Unit) = if (on) then(doc) else unlock.ask(listOf(doc)) { then(doc) }
                    Row2(
                        doc.name, why ?: about(doc),
                        when {
                            why != null -> Modifier.alpha(0.5f).semantics { disabled() }
                            several -> Modifier.toggleable(on, role = Role.Checkbox) { choose(onTick) }
                            else -> Modifier
                        },
                        leading = { RowPicture(doc, tree, library) },
                        onClick = if (several || why != null) null else { { choose(onFile) } },
                        trailing = if (several) { { Checkbox(checked = on, onCheckedChange = null, enabled = why == null) } } else null
                    )
                }
                if (files.isEmpty()) item(key = "none") { None(if (search.isBlank()) "Nothing here that fits." else "No file with this name.") }
            }
            if (several) Button(
                onClick = onTicked, enabled = ticked.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
            ) { Text(when (ticked.size) { 0 -> "Choose"; 1 -> "Choose 1 file"; else -> "Choose ${ticked.size} files" }) }
        }
    }
}

@Composable
private fun SourceButton(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) =
    OutlinedButton(onClick, modifier, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
        Text(label)
    }

@Composable
private fun FolderChip(name: String, icon: ImageVector, onClick: () -> Unit) = AssistChip(
    onClick, { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    leadingIcon = { Icon(icon, contentDescription = if (icon == Icons.Outlined.Lock) "Locked folder" else "Folder", modifier = Modifier.size(18.dp)) }
)

@Composable
private fun about(doc: Doc): String {
    val day = DateFormat.getMediumDateFormat(LocalContext.current).format(Date(doc.changed))
    val pages = if (doc.pages == 0) null else if (doc.pages == 1) "1 page" else "${doc.pages} pages"
    return listOfNotNull(if (doc.kind == Kind.OTHER) doc.extension.uppercase().ifEmpty { "File" } else doc.kind.label, pages, day).joinToString(" · ")
}
