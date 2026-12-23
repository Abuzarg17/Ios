package app.printjet.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.printjet.AppModel
import app.printjet.PrintDocument
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.imports.Flaw
import app.printjet.imports.ImportStep
import app.printjet.imports.Imported
import app.printjet.imports.Importer
import app.printjet.pdftools.LockedPdf
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * The questions and the progress of an import (imports/Importer.kt), over whatever PrintJet
 * shows, and what happens when it is done: the first document opens, with the tool that was
 * chosen in the other app. [open] is the tool in use now, whose work must not be lost by that.
 * [onNothing]: PrintJet was opened only for an import that the user has given up.
 */
@Composable
fun ImportScreen(model: AppModel, host: ToolHost, open: Tool?, importer: Importer = Importer.of(LocalContext.current), onNothing: () -> Unit = {}) {
    val context = LocalContext.current
    val step by importer.step.collectAsState()
    val held by importer.held.collectAsState()
    val printing by model.document.collectAsState()
    val inUse by rememberUpdatedState(open != null || printing != null)
    val latest by rememberUpdatedState(host)
    var finished by remember { mutableStateOf<Imported?>(null) }
    var notes by rememberSaveable { mutableStateOf<String?>(null) }
    var word by rememberSaveable { mutableStateOf<String?>(null) }

    fun show(done: Imported) {
        val library = Library.of(context)
        val doc = done.docs.first()
        val tool = done.from.then.tool?.takeIf { doc.kind in it.takes }
        if (tool == null) DocNotes.say(doc.id, if (done.docs.size == 1) "File imported." else "${done.docs.size} documents imported.")
        latest.show(doc.id)
        if (tool != null) latest.open(tool, listOf(library.uriOf(doc)))
        notes = done.notes.joinToString("\n\n").ifEmpty { null }
        if (!done.from.foreign && done.docs.size == 1 && doc.extension in setOf("doc", "docx") && WordQuestion.isNew(context)) word = doc.id
    }

    // Two PrintJets can be open, one of them inside the app that shared the file: the one in front opens the document.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(importer, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            importer.done.filterNotNull().collect {
                if (importer.taken(it)) {
                    model.isOnlyForImport = false
                    if (inUse) finished = it else show(it)
                }
            }
        }
    }

    // Long imports go on when PrintJet is left, with a notification: Android 13+ asks for that once. Either answer goes on.
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (importer.step.value is ImportStep.Question) importer.yes() }
    /** Whether Android asks now. */
    fun askToNotify(): Boolean {
        val denied = Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (!denied || model.notificationsAsked) return false
        model.notificationsAsked = true
        notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        return true
    }
    // Files chosen in PrintJet come without a question; they are at work meanwhile.
    val long = (step as? ImportStep.Working)?.long == true
    LaunchedEffect(long) { if (long) askToNotify() }

    fun giveUp() {
        importer.cancel()
        if (model.isOnlyForImport && !importer.isBusy) onNothing()
    }

    when (val s = step) {
        is ImportStep.Question -> Ask(
            title = if (s.names.size == 1) "Add to My files?" else "Add ${s.names.size} files to My files?",
            confirm = "Add", onConfirm = { if (!s.long || !askToNotify()) importer.yes() }, onCancel = ::giveUp
        ) { Names(s.names) }
        is ImportStep.Working -> if (held) Ask(
            title = "Stop adding?", confirm = "Stop", onConfirm = ::giveUp, dismiss = "Keep adding", onCancel = { importer.hold(false) }
        ) { Text(if (s.of == 1) "The file won't be in My files." else "None of these files will be in My files.") }
        else Working(s, onCancel = { importer.hold(true) })
        is ImportStep.Password -> UnlockDialog(
            LockedPdf(s.name, File(s.name), s.wrong), true, if (s.canSkip) "Leave out" else "Cancel",
            onOpen = importer::yes, onSkip = { if (s.canSkip) importer.skip() else giveUp() }
        )
        is ImportStep.Doubt -> DoubtDialog(s, importer, ::giveUp)
        ImportStep.NoRoom -> NoRoomDialog(importer, ::giveUp)
        is ImportStep.Failed -> AlertDialog(
            onDismissRequest = ::giveUp, title = { Text("Nothing was added") }, text = { Text(s.reason) },
            confirmButton = { TextButton(onClick = ::giveUp) { Text("OK") } }
        )
        null -> {}
    }

    finished?.let { done ->
        Ask(
            title = "Added to My files", confirm = "Open", onConfirm = { finished = null; show(done) }, dismiss = "Later", onCancel = { finished = null }
        ) {
            Text(
                if (printing != null) "A document is still open to print. Opening “${done.docs.first().name}” now closes it, and the pages you chose are lost."
                else "${open?.title ?: "A tool"} is still open. Opening “${done.docs.first().name}” now closes it, and what you haven't saved there is lost."
            )
        }
    }
    notes?.let { text ->
        AlertDialog(onDismissRequest = { notes = null }, text = { Text(text) }, confirmButton = { TextButton(onClick = { notes = null }) { Text("OK") } })
    }
    word?.let { id ->
        val library = remember { Library.of(context) }
        val doc: Doc? = library.tree[id]
        LaunchedEffect(id) { WordQuestion.asked(context) }
        if (doc != null) Ask(
            title = "Convert to PDF?", confirm = "Convert", dismiss = "Not now", onCancel = { word = null },
            onConfirm = { word = null; latest.start(Shortcut.TO_PDF, listOf(library.uriOf(doc))) }
        ) { Text("PrintJet makes a PDF from this Word file and keeps both. You can also do this later with Convert.") }
    }
}

/** After the first Word file brought in from inside PrintJet: once, never again. */
private object WordQuestion {
    private fun prefs(context: Context) = context.getSharedPreferences("printjet-import", 0)
    fun isNew(context: Context) = !prefs(context).getBoolean("word_asked", false)
    fun asked(context: Context) = prefs(context).edit().putBoolean("word_asked", true).apply()
}

/** A question that a stray tap beside it doesn't answer. */
@Composable
private fun Ask(title: String, confirm: String, onConfirm: () -> Unit, onCancel: () -> Unit, dismiss: String = "Cancel", text: @Composable () -> Unit) = AlertDialog(
    onDismissRequest = onCancel, properties = DialogProperties(dismissOnClickOutside = false),
    title = { Text(title) }, text = text,
    confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
    dismissButton = { TextButton(onClick = onCancel) { Text(dismiss) } }
)

@Composable
private fun Names(names: List<String>) = Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val shown = if (names.size <= MOST_NAMES + 1) names else names.take(MOST_NAMES)
    shown.forEach { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) }
    if (shown.size < names.size) Text("and ${names.size - shown.size} more")
}

private const val MOST_NAMES = 5

@Composable
private fun Working(step: ImportStep.Working, onCancel: () -> Unit) {
    // Most files are there in a moment: no window that only flashes up.
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(300); late = true }
    if (late) AlertDialog(
        onDismissRequest = onCancel, properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (step.of == 1) "Adding the file" else "Adding file ${step.file} of ${step.of}") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(progress = { step.percent / 100f }, modifier = Modifier.weight(1f))
                Text("${step.percent}%")
            }
        },
        confirmButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}

@Composable
private fun DoubtDialog(s: ImportStep.Doubt, importer: Importer, giveUp: () -> Unit) = AlertDialog(
    onDismissRequest = giveUp, properties = DialogProperties(dismissOnClickOutside = false),
    title = { Text(if (s.problems.size == 1) "This file can't be opened" else "${s.problems.size} files can't be opened") },
    text = {
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((name, flaw) in s.problems) Text(
                "“$name” " + when (flaw) {
                    Flaw.GONE -> "couldn't be read from the app it comes from. Try sharing it again."
                    Flaw.UNREADABLE -> "may be damaged, not be what its name says, or need a newer PrintJet."
                    Flaw.LOCKED -> "has a password. PrintJet can keep it, but only Office can open it."
                }
            )
            Text(
                when {
                    !s.canAdd -> "Nothing has been added yet."
                    s.problems.size == 1 -> "Nothing has been added yet. PrintJet can keep it as it is, but may not be able to show it."
                    else -> "Nothing has been added yet. PrintJet can keep them as they are, but may not be able to show them."
                }
            )
        }
    },
    confirmButton = {
        Column(horizontalAlignment = Alignment.End) {
            if (s.canAdd) TextButton(onClick = { importer.yes() }) { Text("Add anyway") }
            if (s.canSkip) TextButton(onClick = importer::skip) { Text("Add the others only") }
            TextButton(onClick = giveUp) { Text(if (s.canAdd || s.canSkip) "Cancel" else "OK") }
        }
    }
)

/** Tries again by itself when the user comes back from Android's storage settings. */
@Composable
private fun NoRoomDialog(importer: Importer, giveUp: () -> Unit) {
    val context = LocalContext.current
    var away by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        if (away) {
            away = false
            importer.yes()
        }
        onPauseOrDispose {}
    }
    Ask(
        title = "Not enough space", confirm = "Free up space", onCancel = giveUp,
        onConfirm = {
            away = true
            runCatching { context.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }.onFailure { away = false; importer.yes() }
        }
    ) { Text("The phone is too full for these files. Delete something you don't need; PrintJet then goes on by itself.") }
}

/** On the print screen: the open document into My files, once. */
@Composable
internal fun KeepButton(model: AppModel, doc: PrintDocument) {
    val busy by model.keeping.collectAsState()
    val kept by model.kept.collectAsState()
    when (doc.id) {
        in busy -> IconButton(onClick = {}, enabled = false) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
        in kept -> IconButton(onClick = {}, enabled = false) { Icon(Icons.Outlined.CheckCircle, contentDescription = "Saved in My files") }
        else -> IconButton(onClick = { model.keep(doc) }) { Icon(Icons.Outlined.CreateNewFolder, contentDescription = "Save in My files") }
    }
}
