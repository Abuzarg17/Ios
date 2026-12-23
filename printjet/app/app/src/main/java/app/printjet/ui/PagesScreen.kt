package app.printjet.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.printjet.files.FilePrefs
import app.printjet.files.Kind
import app.printjet.pages.Notice
import app.printjet.pages.PagesEdit
import app.printjet.pages.PagesModel
import app.printjet.pages.Place
import app.printjet.pages.pages

/** What is asked before something happens on the Pages screens. */
private enum class PagesQuestion { LEAVE, DELETE_ALL, SPLIT, SCAN, REPLACE }

/** Pages: their order, new ones, cropping, numbers, footers and backgrounds. */
@Composable
fun PagesScreen(model: PagesModel, host: ToolHost) {
    val context = LocalContext.current
    val files by model.files.collectAsState()
    val locked by model.locked.collectAsState()
    val doing by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val edit by model.edit.collectAsState()
    val saved by model.saved.collectAsState()
    val place by model.place.collectAsState()
    val chosen by model.chosen.collectAsState()
    val adding by model.adding.collectAsState()
    val coming by model.coming.collectAsState()
    val unprotects by model.unprotects.collectAsState()
    // Not kept when Android closes PrintJet: the document isn't either, and the next one would be asked about.
    var asking by remember { mutableStateOf<PagesQuestion?>(null) }
    var sending by remember { mutableStateOf<Boolean?>(null) }

    // Only the first file is what the tool works on; the others are pages added to it.
    val made = rememberOutput(
        host, model::say, model::names, files.mapNotNull { it.from }, place = files.firstOrNull()?.from, pages = { model.edit.value?.let(model::order) }, version = model.version, anew = { model.edit.value?.let(model::anew).orEmpty() },
        secret = files.any { it.hadPassword }, side = model::side, onReplaced = model::replaced, make = model::make
    )
    // Until the file is really there nothing may change: what is done meanwhile wouldn't be in it.
    val busy = doing ?: if (made.working) "Saving" else null
    var lost by remember { mutableStateOf(emptyList<String>()) }
    val output = made.asking {
        lost = model.own()?.let(model::losses).orEmpty()
        if (model.own()?.scanned == true && edit?.let(model::keepsScan) == false) asking = PagesQuestion.SCAN
        else if (lost.isNotEmpty()) asking = PagesQuestion.REPLACE
        else made.replace()
    }
    val choose = rememberFilePicker(setOf(Kind.PDF)) { model.add(it, single = true) }
    val another = rememberFilePicker(setOf(Kind.PDF), several = true) { model.add(it, single = false) }
    val pictures = rememberPictures(model::say, MOST_PICTURES) { model.addPictures(it) }
    // Opened without a file, it asks for one at once, as PdfFrame does.
    var askedForFile by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!askedForFile && files.isEmpty() && busy == null && locked == null) choose()
        askedForFile = true
    }

    val e = edit
    val changed = e != null && e != saved
    val asks = changed || made.working || coming > 0
    val leave = {
        when {
            // The ticks go first, as in My files.
            chosen.isNotEmpty() -> model.chooseAll(false)
            asks -> asking = PagesQuestion.LEAVE
            else -> host.back()
        }
    }
    val share = { ids: Set<Long> -> model.extract(ids) { host.open(Tool.SHARE, listOf(Uri.fromFile(it))) } }
    val delete = { ids: Set<Long> ->
        val all = model.edit.value?.pages.orEmpty()
        when {
            all.any { it.id !in ids } -> model.delete(ids)
            model.own() != null -> asking = PagesQuestion.DELETE_ALL
            else -> model.say("One page has to stay.")
        }
    }

    // The screens of single pages have their own ways back.
    BackHandler(enabled = place == Place.Grid && (chosen.isNotEmpty() || asks)) { leave() }

    when (val at = place.takeIf { e != null }) {
        null -> ToolScaffold(Tool.PAGES.title, { leave() }, busy != null) { NoFile(model, message, busy == null, choose) }
        Place.Grid -> ToolScaffold(Tool.PAGES.title, { leave() }, busy != null, actions = { GridIcons(model, e!!, chosen, busy == null) }) {
            message?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { model.say(null) } } }
            PagesGrid(
                model, e!!, busy == null, Modifier.weight(1f), onShare = share, onDelete = delete,
                onSplit = { asking = PagesQuestion.SPLIT }, onSend = { sending = it }
            )
            ToolFooter(
                title = busy?.let { "$it…" } ?: pages(e.pages.size), // Print and Save take all of them, ticked or not.
                subtitle = if (files.any { it.hadPassword }) "New file has no password" else if (changed) "Not saved yet" else files.firstOrNull()?.name
            ) {
                OutlinedButton(onClick = output::print, enabled = busy == null) { Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp)) }
                SaveButton(output, busy == null)
            }
        }
        is Place.One -> PageView(model, e!!, at.id, busy != null, message, onDelete = delete)
        is Place.Cropping -> PageCrop(model, e!!, at.id, busy != null, message)
        Place.Numbers -> NumbersScreen(model, e!!, busy != null, message)
        Place.Foot -> FooterScreen(model, e!!, busy != null, message)
    }

    locked?.let { UnlockDialog(it, busy == null, "Leave out", model::unlock, model::skipLocked) }
    if (adding && e != null) AddPages(
        onCamera = pictures.scanner, onGallery = pictures.gallery, onFile = another, onBlank = model::addBlank,
        onDismiss = { model.adding.value = false }
    )
    if (e != null) sending?.let { move -> PageTargets(chosen.size, move, model.own(), onChoose = { sending = null; model.send(chosen, it, move, left = host.back) }, onDismiss = { sending = null }) }

    unprotects?.let {
        val protection = it.name?.let { name -> "“$name” has a password or limits set by its owner. With other pages it is written anew, without them." }
        Ask(if (protection != null) "Remove its protection?" else "Change the document?", (listOfNotNull(protection) + it.lost).joinToString("\n\n"), "Go on", model::asked, onYes = it.goOn)
    }

    val done = { asking = null }
    when (asking.takeIf { e != null || it == PagesQuestion.LEAVE }) {
        null -> {}
        PagesQuestion.LEAVE -> {
            val gone = when {
                made.working -> "The document is still being written."
                coming > 0 -> "The new pages are still being added."
                else -> "The changes to these pages are lost."
            }
            if (asks) Ask("Leave without saving?", gone, "Leave", done, dismiss = "Stay") { host.back() }
            // The work was finished while the question stood there.
            else LaunchedEffect(Unit) { done() }
        }
        PagesQuestion.DELETE_ALL -> model.own()?.let {
            val bin = FilePrefs.bin(context)
            Ask("Delete “${it.name}”?", "These are all of its pages. " + if (bin) "The document goes to the bin." else "The document is deleted for good.", "Delete", done) { model.deleteDocument(host.back) }
        }
        PagesQuestion.SCAN -> Ask(
            "Replace the scan?",
            (listOf("With these changes it becomes an ordinary PDF: its pages can't be cropped or filtered as a scan any more. To keep the scan, save as a new file.") + lost).joinToString("\n\n"),
            "Replace", done
        ) { made.replace() }
        PagesQuestion.REPLACE -> Ask("Replace the document?", lost.joinToString("\n\n"), "Replace", done) { made.replace() }
        PagesQuestion.SPLIT -> SplitDialog(chosen.size, e!!.pages.size, model.own() != null, done) { each, remove ->
            val ids = e.pages.map { it.id }.filter { chosen.isEmpty() || it in chosen }
            model.split(if (each) ids.map { setOf(it) } else listOf(ids.toSet()), remove) { n ->
                val text = if (n == 1) "New document in My files" else "$n new documents in My files"
                if (remove) {
                    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                    host.back()
                } else model.note(Notice(text, "") {})
            }
        }
    }
}

@Composable
private fun NoFile(model: PagesModel, message: String?, enabled: Boolean, onChoose: () -> Unit) {
    val asked by model.asked.collectAsState()
    ToolBody {
        message?.let { MessageCard(it) { model.say(null) } }
        EmptyState(
            Tool.PAGES.icon, asked?.title ?: Tool.PAGES.title,
            when (asked) {
                Shortcut.ADD_PAGE -> "Add pages from the camera, your photos or another PDF, or blank ones."
                Shortcut.NUMBERING -> "Put page numbers on every page of a PDF."
                Shortcut.FOOTER -> "Put a line of text at the bottom of every page of a PDF."
                else -> "Put the pages of a PDF in order, add and remove some, crop, turn and number them."
            },
            Modifier.fillMaxWidth()
        ) { Button(onClick = onChoose, enabled = enabled) { Text("Choose a file") } }
    }
}

/** Undo and Redo, for every screen that changes pages. */
@Composable
internal fun UndoIcons(model: PagesModel, enabled: Boolean) {
    val (undo, redo) = model.history.collectAsState().value
    IconButton(onClick = model::undo, enabled = enabled && undo) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
    IconButton(onClick = model::redo, enabled = enabled && redo) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
}

@Composable
private fun GridIcons(model: PagesModel, edit: PagesEdit, chosen: Set<Long>, enabled: Boolean) {
    UndoIcons(model, enabled)
    val all = chosen.size == edit.pages.size
    IconButton(onClick = { model.chooseAll(!all) }, enabled = enabled) {
        Icon(if (all) Icons.Outlined.Deselect else Icons.Outlined.SelectAll, contentDescription = if (all) "Deselect all" else "Select all")
    }
}

/** A question with one way on and one way back. */
@Composable
internal fun Ask(title: String, text: String, yes: String, onDismiss: () -> Unit, dismiss: String = "Cancel", onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = { onDismiss(); onYes() }) { Text(yes) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } }
)

/** How many pictures come from the gallery or the scanner at a time. */
private const val MOST_PICTURES = 50
