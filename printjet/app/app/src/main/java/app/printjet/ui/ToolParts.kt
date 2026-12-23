package app.printjet.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.printjet.ai.ScanInsights
import app.printjet.files.AutoFolder
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.files.NewDoc
import app.printjet.markup.MarkupModel
import app.printjet.pdftools.PdfFile
import app.printjet.pdftools.PdfModel
import app.printjet.pdftools.PdfTraits
import app.printjet.receipt.ReceiptData
import app.printjet.scan.ScanFiles
import app.printjet.text.DocText
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Pieces shared by the tools opened from Home and My files.

/** What the app around a tool's screen does for it. */
@Stable
class ToolHost(
    val back: () -> Unit,
    /** Opens a finished PDF in the print screen, over the tool. */
    val print: (File) -> Unit,
    /** Opens another tool over this one, starting with these files if there are any; Back returns here. */
    val open: (Tool, List<Uri>) -> Unit = { _, _ -> },
    /** The same, straight to one part of a tool. */
    val start: (Shortcut, List<Uri>) -> Unit = { _, _ -> },
    /** Leaves the tools and shows a document or folder of My files, by its id; asks for its PIN. */
    val show: (String) -> Unit = {},
    /** The same for the place where a document is: the top of My files and the Safe have no id to [show]. */
    val showAround: (String) -> Unit = {},
    /** As [print], and says when the print screen has a copy of its own, or gave up: then the file can go. */
    val printCopy: (File, copied: () -> Unit) -> Unit = { f, _ -> print(f) },
    /** Opens Scan document; what comes of it goes into this folder of My files, if there is one ([into]). */
    val scanInto: (folder: String?) -> Unit = { open(Tool.DOC_SCAN, emptyList()) },
    /** The folder that new documents go into because the tools were opened there, with its +; null anywhere else. */
    val into: () -> String? = { null }
) {
    /** The same with another way [back]; [left] runs before My files are shown. */
    fun with(back: () -> Unit = this.back, left: () -> Unit = {}) =
        ToolHost(back, print, open, start, { left(); show(it) }, { left(); showAround(it) }, printCopy, scanInto, into)
}

/**
 * What happens to a tool's result: kept in My files, saved to a place on the phone, shared or
 * printed. The files are made only when one of these is tapped; a problem is told to the user.
 */
@Stable
class Output internal constructor(
    private val run: (suspend (List<File>) -> Unit) -> Unit,
    /** Into My files, inside PrintJet, as a new document, which then opens. */
    val keep: () -> Unit,
    /** The document in My files that the tool started with, if the result can take its place. */
    val replaces: Doc?,
    /** Another tool has changed that document since it was opened: [replace] only says so, and nothing needs to be asked first. */
    val isStale: Boolean,
    val replace: () -> Unit,
    /** To a place chosen in the phone's own file picker. */
    val saveTo: () -> Unit,
    val share: () -> Unit,
    private val printFile: (File) -> Unit,
    private val going: State<Boolean>
) {
    /** The same, but for what happens when it is to take a document's place: to ask something first. */
    fun asking(replace: () -> Unit) = Output(run, keep, replaces, isStale, replace, saveTo, share, printFile, going)

    /** The files are being made, kept or saved; nothing else starts until that is done. */
    val working: Boolean get() = going.value

    /** One PDF only. */
    fun print() = run { printFile(it.single()) }
}

/**
 * [names] are the new files' names with their extensions, all of one type; it may throw a
 * sentence for the user. [make] writes them, normally into ScanImaging.sharedDir. [from] is what
 * the tool works on: a result made from a document in My files is kept in the same folder. It is
 * as private as the documents it was made from (Library.add), so all of them belong here. It can
 * take the [place] of one, the only one if nothing else is said, when one file of its type is made.
 *
 * For My files only: [auto] is the folder for a result that comes from elsewhere, [side] what is
 * kept beside the document (Library.side), and [mark] sets what is known about it, such as signed.
 * If the tools were opened for a folder ([ToolHost.into]), every new document goes there instead.
 * [onKept] runs once the new documents are safely there, before they open.
 *
 * [canReplace] is false if the result is only a part of the document, whose place it can't take, or something else.
 * [pages]: which of that document's pages each of the new ones is, for a tool that can add, leave out or move some (Library.replace).
 * [version]: which state of that document the tool has open (Doc.changed). Once another tool has changed it, Replace only says so.
 * [anew]: for a result with the document's own pages, those that say something else now or stand another way. The text already
 * read of the others goes along. Null: none does.
 * [secret]: a password was typed to open what it was made from, so the print screen keeps nothing of it for later.
 * [identity]: an ID card or a passport is in it, so nothing of a new scan is sent to the AI by itself (ScanInsights).
 * [before] stands before everything but printing: it may ask the user first, and goes on or doesn't; it is told whether
 * the new files are to go into My files.
 */
@Composable
fun rememberOutput(
    host: ToolHost,
    say: (String?) -> Unit,
    names: () -> List<String>,
    from: List<Uri> = emptyList(),
    auto: AutoFolder? = null,
    side: suspend () -> File? = { null },
    mark: (Doc) -> Doc = { it },
    canReplace: Boolean = true,
    place: Uri? = from.singleOrNull(),
    pages: () -> List<Int?>? = { null },
    version: Long? = null,
    anew: (() -> Set<Int>)? = null,
    secret: Boolean = false,
    identity: Boolean = false,
    before: (mine: Boolean, then: () -> Unit) -> Unit = { _, then -> then() },
    onKept: suspend (List<Doc>) -> Unit = {},
    /** Told once it is really saved, in My files or on the phone; not when it is shared or printed. */
    onSaved: () -> Unit = {},
    /**
     * Told the document as it is once this tool has replaced it, before [onSaved]. The tool may stay open (for a PIN, say): with
     * [version] it has to go on from there, or the next Replace takes its own work for another tool's.
     */
    onReplaced: (Doc) -> Unit = {},
    make: suspend () -> List<File>
): Output {
    val context = LocalContext.current
    val library = remember { Library.of(context) }
    val docs by library.docs.collectAsState()
    val type = runCatching(names).getOrNull()?.map { it.substringAfterLast('.', "") }.orEmpty()
    // What has gone to the bin meanwhile can't be replaced any more.
    val first = remember(docs, from) { library.docAt(from.firstOrNull())?.takeUnless(library.tree::isBinned) }
    val sources = remember(docs, from) { library.sourcesOf(from) }
    val replaced = remember(docs, place) { library.docAt(place)?.takeUnless(library.tree::isBinned) }
    val source = replaced?.takeIf { canReplace && type.singleOrNull()?.equals(it.extension, ignoreCase = true) == true }
    val isStale = source != null && version != null && version != source.changed
    val scope = rememberCoroutineScope()
    val latestNames by rememberUpdatedState(names)
    val latestMake by rememberUpdatedState(make)
    val latestSide by rememberUpdatedState(side)
    val latestMark by rememberUpdatedState(mark)
    val latestPages by rememberUpdatedState(pages)
    val latestAnew by rememberUpdatedState(anew)
    val latestBefore by rememberUpdatedState(before)
    val latestOnKept by rememberUpdatedState(onKept)
    val latestSay by rememberUpdatedState(say)
    val latestSaved by rememberUpdatedState(onSaved)
    val latestReplaced by rememberUpdatedState(onReplaced)
    val latestAuto by rememberUpdatedState(auto)
    val latestIdentity by rememberUpdatedState(identity)
    val latestHost by rememberUpdatedState(host)
    // The phone's file picker needs the type beforehand. No names yet: nothing can be saved either.
    val mime = Kind.mime(type.firstOrNull() ?: "pdf")

    fun problem(e: Throwable) = latestSay(
        when {
            e is OutOfMemoryError -> "This file is too big for this phone."
            // Our own reasons are sentences.
            e.message?.endsWith(".") == true -> e.message
            else -> "That didn't work: ${e.message ?: e.javaClass.simpleName}"
        }
    )

    val going = remember { mutableStateOf(false) }
    // [place] is an empty file that the phone's file picker has made already: it goes if nothing comes of it.
    val start: (Uri?, suspend (List<File>) -> Unit) -> Unit = remember(scope) {
        { place, then ->
            scope.launch(Dispatchers.Main.immediate) {
                var done = false
                val free = !going.value
                try {
                    if (free) {
                        going.value = true
                        then(latestMake())
                        done = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Whoever has left the tool wants to hear nothing more about its work.
                    ensureActive()
                    problem(e)
                } catch (e: OutOfMemoryError) {
                    ensureActive()
                    problem(e)
                } finally {
                    if (!done && place != null) withContext(NonCancellable + Dispatchers.IO) { ScanFiles.discard(context, place) }
                    // Only now: the next save may be given the same place.
                    if (free) going.value = false
                }
            }
        }
    }
    val run: (suspend (List<File>) -> Unit) -> Unit = remember(start) { { then -> start(null, then) } }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun savedText(n: Int) = if (n == 1) "Saved" else "$n files saved"

    val create = remember(mime) { ActivityResultContracts.CreateDocument(mime) }
    val saveOne = rememberLauncherForActivityResult(create) { uri: Uri? ->
        if (uri != null) start(uri) { f -> withContext(Dispatchers.IO) { ScanFiles.copyTo(context, f.single(), uri) }; latestSaved(); toast(savedText(1)) }
    }
    val saveMany = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) run { f ->
            withContext(Dispatchers.IO) {
                val work = currentCoroutineContext()
                ScanFiles.copyToFolder(context, f, uri, Kind.mime(f.first().extension)) { work.ensureActive() }
            }
            latestSaved()
            toast(savedText(f.size))
        }
    }

    return remember(run, saveOne, saveMany, source, isStale, first, sources, secret) {
        Output(
            run = run,
            keep = {
                latestBefore(true) {
                    run { f ->
                        // What a scan shows may have been found out while its PDF was made.
                        val auto = latestAuto
                        val near = first ?: sources.firstOrNull { !library.tree.isBinned(it) }
                        val folder = latestHost.into()?.takeIf(library.tree::hasFolder)
                            ?: if (near != null) near.folder else auto?.let { library.folderFor(it) }
                        val side = latestSide()
                        val order = latestPages()
                        // The document's pages once more, with the data of their receipts, what was read, and its signature. A
                        // result with a folder of its own is something new, unless the tool says which page is which.
                        val old = source?.takeIf { auto == null || order != null }
                        val kept = library.addAll(f.map { NewDoc(it, side = side) }, folder, sources) { new -> latestMark(new).let { if (old?.signed == true) it.copy(signed = true) else it } }
                        // What lies beside a newer version belongs to other pages.
                        val same = old?.takeUnless { isStale }
                        if (same != null) {
                            ReceiptData.follow(library, same, kept.single(), order)
                            latestAnew?.let { DocText.follow(library, same, kept.single(), order, it()) }
                        }
                        latestOnKept(kept)
                        latestSaved()
                        if (auto == AutoFolder.SCANS && !latestIdentity) kept.forEach { ScanInsights.start(context, it) }
                        toast("${savedText(f.size)} in My files")
                        // Several: the place where they are.
                        val there = kept.singleOrNull()?.id ?: kept.firstOrNull()?.folder?.takeUnless(Library::isSafe)
                        if (there != null) latestHost.show(there) else kept.firstOrNull()?.let { latestHost.showAround(it.id) }
                    }
                }
            },
            replaces = source,
            isStale = isStale,
            replace = {
                // Before any work is done for it.
                if (isStale) latestSay(Library.CHANGED) else run { f ->
                    val doc = checkNotNull(source?.let { library.replace(it.id, f.single(), latestSide(), latestPages(), latestAnew?.invoke(), it.changed, latestMark) }) { Library.CHANGED }
                    latestReplaced(doc)
                    latestSaved()
                    toast(savedText(1))
                    latestHost.show(doc.id)
                }
            },
            saveTo = {
                latestBefore(false) {
                    runCatching { latestNames() }.onFailure(::problem).onSuccess { n ->
                        if (n.size > 1) saveMany.launch(null) else saveOne.launch(n.single())
                    }
                }
            },
            share = { latestBefore(false) { run { f -> ScanFiles.share(context, f, Kind.mime(f.first().extension)) } } },
            printFile = { library.madeFrom(it, sources, secret); latestHost.print(it) },
            going = going
        )
    }
}

/**
 * The main button of a tool: Save, in the document's own place, into My files or to a place on the
 * phone. [lost] says what goes when the document is replaced, and is asked about first.
 */
@Composable
fun SaveButton(output: Output, enabled: Boolean, label: String = "Save", lost: String? = null) {
    var open by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    Box {
        Button(onClick = { open = true }, enabled = enabled) {
            Text(label)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            output.replaces?.let { doc ->
                DropdownMenuItem(
                    text = { Text("Replace “${doc.name}”", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp)) },
                    leadingIcon = { Icon(Icons.Outlined.Sync, contentDescription = null) },
                    onClick = { open = false; if (lost != null && !output.isStale) asking = true else output.replace() }
                )
            }
            DropdownMenuItem(
                text = { Text(if (output.replaces == null) "In My files" else "In My files, as a new file") },
                leadingIcon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                onClick = { open = false; output.keep() }
            )
            DropdownMenuItem(
                text = { Text("On the phone or Drive") },
                leadingIcon = { Icon(Icons.Outlined.PhoneAndroid, contentDescription = null) },
                onClick = { open = false; output.saveTo() }
            )
        }
    }
    if (asking && lost != null) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Replace the document?") },
        text = { Text(lost) },
        confirmButton = { TextButton(onClick = { asking = false; output.replace() }) { Text("Replace") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } }
    )
}

/** What to ask about before a tool writes [doc], open in it as one of [files], anew; null if nothing is lost. [scan]: whether it is one now and won't be then. */
@Composable
private fun lostFor(doc: Doc?, files: List<PdfFile>, scan: Boolean): String? {
    val library = Library.of(LocalContext.current)
    return remember(doc, files, scan) { doc?.let { d -> PdfTraits.lost(signed = files.any { it.traits.signed }, scanned = scan, edited = MarkupModel.isKept(library.side(d))) } }
}

/** A tool's screen: the bar with Back and its icons, the line that shows work going on, and the content. [onTitle]: a tap on the title renames what it is about. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolScaffold(
    title: String, onBack: () -> Unit, busy: Boolean = false, actions: @Composable RowScope.() -> Unit = {}, onTitle: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            title = {
                Text(
                    title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = if (onTitle == null) Modifier else Modifier.clickable(onClickLabel = "Rename", onClick = onTitle).heightIn(min = 48.dp).wrapContentHeight()
                )
            },
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        Box(Modifier.fillMaxWidth().height(3.dp)) { if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
        content()
    }
}

/**
 * The frame of every PDF tool: choose the file (or several; asked for at once), type its password if it has one,
 * set the tool up in [body], then save, share or print what [make] makes.
 *
 * [names] and [make]: see rememberOutput. [ready]: what is set up can be made. [summary] and
 * [detail] stand in the bar at the bottom. [body] fills the space between, with a weight of its
 * own, and gets the files, whether it may be used now, and a way to choose another file.
 */
@Composable
fun PdfFrame(
    model: PdfModel,
    host: ToolHost,
    title: String,
    icon: ImageVector,
    intro: String,
    names: (List<PdfFile>) -> List<String>,
    make: suspend () -> List<File>,
    ready: Boolean,
    summary: (List<PdfFile>) -> String,
    detail: (List<PdfFile>) -> String?,
    several: Boolean = false,
    /** The new file opens without a password even if the old one needed it, and the bar is to say so. */
    unlocks: Boolean = true,
    canPrint: Boolean = true,
    /** Why a document of My files can't be chosen, see rememberFilePicker. */
    problem: (Doc) -> String? = { null },
    /** See rememberOutput. */
    mark: (Doc) -> Doc = { it },
    canReplace: Boolean = true,
    anew: (() -> Set<Int>)? = null,
    /** Whether replacing a scan is to ask first, as its pages can't be changed as a scan after that. */
    asksForScan: Boolean = true,
    before: (mine: Boolean, then: () -> Unit) -> Unit = { _, then -> then() },
    onKept: suspend (List<Doc>) -> Unit = {},
    onSaved: () -> Unit = {},
    /** Told whether the new files are being made, kept or saved. */
    onWorking: (Boolean) -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    body: @Composable ColumnScope.(files: List<PdfFile>, enabled: Boolean, choose: () -> Unit) -> Unit
) {
    val files by model.files.collectAsState()
    val locked by model.locked.collectAsState()
    val doing by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val output = rememberOutput(
        host, model::say, { names(files) }, files.mapNotNull { it.from }, mark = mark, canReplace = canReplace, version = files.singleOrNull()?.version, anew = anew,
        secret = files.any { it.hadPassword }, before = before, onKept = onKept, onSaved = onSaved, onReplaced = model::replaced, make = make
    )
    SideEffect { onWorking(output.working) }
    val busy = doing ?: if (output.working) "Saving" else null
    val choose = rememberFilePicker(setOf(Kind.PDF), several, problem) { model.add(it, single = !several) }
    ChooseAtOnce(files.isEmpty() && busy == null && locked == null && message == null, choose)
    val can = ready && busy == null && files.isNotEmpty()

    ToolScaffold(title, host.back, busy != null, actions = {
        actions()
        IconButton(onClick = output.share, enabled = can) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
    }) {
        if (files.isEmpty()) {
            ToolBody(Modifier.weight(1f)) {
                message?.let { MessageCard(it) { model.say(null) } }
                EmptyState(icon, title, intro, Modifier.fillMaxWidth()) {
                    Button(onClick = choose, enabled = busy == null) { Text(if (several) "Choose files" else "Choose a file") }
                }
            }
        } else {
            body(files, busy == null, choose)
            ToolFooter(
                title = busy?.let { "$it…" } ?: summary(files),
                subtitle = if (unlocks && files.any { it.hadPassword }) "New file has no password" else detail(files)
            ) {
                if (canPrint) OutlinedButton(onClick = output::print, enabled = can) {
                    Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp))
                }
                SaveButton(output, can, lost = lostFor(output.replaces, files, asksForScan && output.replaces?.scanned == true))
            }
        }
    }

    locked?.let { UnlockDialog(it, busy == null, "Leave out", model::unlock, model::skipLocked) }
}

/**
 * For text out of a document: each paragraph runs the way it is written, Arabic or Hebrew from the
 * right. PrintJet's own words, and with them the screens, are English and run from the left.
 */
internal val TextStyle.asWritten: TextStyle get() = copy(textDirection = TextDirection.Content)
