package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.files.Doc
import app.printjet.files.DocTree
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.pages.PageSize
import app.printjet.pages.PageTarget
import app.printjet.pages.pages

// What the Pages tool asks before pages are added, split off, or sent to another document.

/** Where new pages come from; they go to the end. */
@Composable
internal fun AddPages(onCamera: () -> Unit, onGallery: () -> Unit, onFile: () -> Unit, onBlank: (PageSize) -> Unit, onDismiss: () -> Unit) {
    var blank by rememberSaveable { mutableStateOf(false) }
    var size by rememberSaveable { mutableStateOf(PageSize.A4) }
    PrintJetSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { SheetTitle(if (blank) "Blank page" else "Add pages at the end") }
            if (!blank) {
                Row2("Camera", "Scan paper", leading = { IconBadge(Icons.Outlined.DocumentScanner) }, onClick = { onDismiss(); onCamera() })
                Row2("Photos", "Each picture becomes a page", leading = { IconBadge(Icons.Outlined.PhotoLibrary) }, onClick = { onDismiss(); onGallery() })
                Row2("Another PDF", "All of its pages", leading = { IconBadge(Icons.Outlined.PictureAsPdf) }, onClick = { onDismiss(); onFile() })
                Row2("Blank page", "White, in a size you choose", leading = { IconBadge(Icons.Outlined.InsertDriveFile) }, onClick = { blank = true })
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        for (s in PageSize.entries) Row(
                            Modifier.fillMaxWidth().selectable(s == size, role = Role.RadioButton) { size = s }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(s == size, onClick = null)
                            Text(s.label, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    // The sizes beside each other's height: a business card is small.
                    Box(Modifier.width(140.dp).height(180.dp).padding(end = 16.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.height((size.height / PageSize.LEGAL.height * 180).dp).aspectRatio(size.width / size.height).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outline))
                    }
                }
                Button(onClick = { onDismiss(); onBlank(size) }, Modifier.fillMaxWidth().padding(16.dp)) { Text("Add page") }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Chooses where [count] pages go: to the end of a PDF in My files, or into a new one in a folder, which can be made here. */
@Composable
internal fun PageTargets(count: Int, move: Boolean, own: Doc?, onChoose: (PageTarget) -> Unit, onDismiss: () -> Unit) {
    val library = Library.of(LocalContext.current)
    val docs by library.docs.collectAsState()
    val tree = remember(docs) { DocTree(docs) }
    val unlock = rememberUnlock()
    // Not kept when Android closes PrintJet: a locked folder would open without its PIN.
    var at by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var making by remember { mutableStateOf(false) }
    var scan by remember { mutableStateOf<Doc?>(null) }
    val go = { folder: String? -> at = folder; search = "" }
    KeepUnlocked { if (tree.isLocked(at)) { go(null); making = false; scan = null } }
    val places = remember(tree, at, search) { tree.pageTargets(at, search.trim()) }
    PrintJetSheet(onDismiss) {
        BackHandler(enabled = at != null || search.isNotEmpty()) { go(if (search.isNotEmpty()) at else tree[at]?.folder) }
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding()) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetTitle((if (move) "Move " else "Copy ") + pages(count) + " to")
                SearchField(search, "Search My files") { search = it }
                FolderPlace(tree, at, onUp = { go(tree[at]?.folder) }) {
                    IconButton(onClick = { making = true }) { Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New folder") }
                }
            }
            LazyColumn(Modifier.weight(1f)) {
                if (search.isBlank()) item(key = "new") {
                    Row2("New document", "In ${tree.title(at)}", leading = { IconBadge(Icons.Outlined.Add) }, onClick = { onChoose(PageTarget.Folder(at, tree.title(at))) })
                }
                items(places, key = { it.id }) { doc ->
                    val here = doc.id == own?.id
                    val can = !(here && move)
                    Row2(
                        doc.name, listOfNotNull(
                            when {
                                doc.isFolder -> null
                                here && move -> "These pages are in it already"
                                here -> "This document"
                                doc.pages == 0 -> null
                                else -> pages(doc.pages)
                            },
                            // Where it was found.
                            if (search.isBlank()) null else (listOf("My files") + tree.around(doc).map { it.name }).joinToString(" / ")
                        ).joinToString(" · ").ifEmpty { null },
                        Modifier.alpha(if (can) 1f else 0.5f),
                        leading = { IconBadge(if (doc.isFolder) folderIcon(doc.icon) else Icons.Outlined.PictureAsPdf) },
                        trailing = if (doc.lock == null) null else { { Icon(Icons.Outlined.Lock, contentDescription = "Locked", tint = MaterialTheme.colorScheme.onSurfaceVariant) } },
                        onClick = if (!can) null else ({
                            if (doc.isFolder) unlock.enter(doc) { go(doc.id) }
                            else unlock.ask(if (here) emptyList() else listOf(doc)) { if (doc.scanned && !here) scan = doc else onChoose(PageTarget.Document(doc)) }
                        })
                    )
                }
                if (places.isEmpty() && search.isNotBlank()) item(key = "none") { None("No PDF or folder with this name.") }
            }
        }
    }
    if (making) NewFolderSheet(viewModel(), at, onMade = { go(it.id) }) { making = false }
    scan?.let { doc ->
        Ask("Add to a scan?", "“${doc.name}” becomes an ordinary PDF: its pages can't be cropped or filtered as a scan any more.", "Add", { scan = null }) { onChoose(PageTarget.Document(doc)) }
    }
}

/** The folders and PDFs in [at], or those everywhere with [search] in their name; not what is behind a PIN. */
internal fun DocTree.pageTargets(at: String?, search: String): List<Doc> {
    val all = if (search.isEmpty()) children(at) else docs.filter { it.name.contains(search, ignoreCase = true) && !isHidden(it) }.sortedBy { it.name.lowercase() }
    return all.filter { it.isFolder || it.kind == Kind.PDF }.sortedByDescending { it.isFolder }
}

/** [chosen] of [count] pages into documents of their own; none chosen is the same as all. [onSplit]: each its own, and whether the original goes. */
@Composable
internal fun SplitDialog(chosen: Int, count: Int, canRemove: Boolean, onDismiss: () -> Unit, onSplit: (each: Boolean, remove: Boolean) -> Unit) {
    val all = chosen == 0 || chosen == count
    var each by rememberSaveable { mutableStateOf(all) }
    var remove by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (all) "Split into $count documents?" else "Split off ${pages(chosen)}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (all) "Each page becomes a document of its own in My files." else "They go into My files. This document stays as it is.")
                if (!all && chosen > 1) for ((value, label) in listOf(false to "One document", true to "A document for each page")) Row(
                    Modifier.fillMaxWidth().selectable(value == each, role = Role.RadioButton) { each = value }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(value == each, onClick = null)
                    Text(label, Modifier.padding(start = 12.dp))
                }
                if (all && canRemove) Row(Modifier.fillMaxWidth().toggleable(remove, role = Role.Checkbox) { remove = it }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(remove, onCheckedChange = null)
                    Text("Remove this document", Modifier.padding(start = 12.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onSplit(each, remove) }) { Text("Split") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
