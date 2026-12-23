package app.printjet.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import app.printjet.ai.DateKind
import app.printjet.ai.DocDates
import app.printjet.ai.ScanInsights
import app.printjet.ai.SmartNames
import app.printjet.files.BinReminder
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.remind.ReminderForm
import app.printjet.remind.Reminders
import app.printjet.remind.left
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A document's name as it is shown: while the AI looks for one, that. */
@Composable
fun docTitle(doc: Doc): String {
    val naming by SmartNames.naming.collectAsState()
    return if (naming[doc.id] == doc.name) "Applying name…" else doc.name
}

/**
 * What happens when a document of My files is opened: its reminders that have passed go, and a
 * date found in it is offered, once. For a new scan that is as soon as the search has ended, and
 * while the document is [inFront].
 */
@Composable
fun DocOpened(id: String, inFront: Boolean = true) {
    val front by rememberUpdatedState(inFront)
    val context = LocalContext.current
    val library = remember { Library.of(context) }
    // Kept when the phone is turned: a date is offered only once.
    var kind by rememberSaveable(id) { mutableStateOf<DateKind?>(null) }
    var day by rememberSaveable(id) { mutableStateOf<LocalDate?>(null) }
    var setting by rememberSaveable(id) { mutableStateOf(false) }

    LaunchedEffect(id) {
        // Named, because in tests this would go on in the thread of the disk work.
        withContext(Dispatchers.Main.immediate) {
            Reminders.clearPassed(context, id)
            if (kind != null || !DocDates.isOn(context)) return@withContext
            ScanInsights.awaitEnd(context, id)
            snapshotFlow { front }.first { it }
            val doc = library.tree[id] ?: return@withContext
            // With a reminder set there is nothing to offer yet.
            if (doc.reminder?.left() != null) return@withContext
            withContext(Dispatchers.IO) { DocDates.take(library, doc) }?.let {
                day = it.date
                kind = it.kind
            }
        }
    }

    val found = kind ?: return
    val date = day ?: return
    val doc = library.tree[id] ?: return
    val close = { kind = null; setting = false }
    if (setting) {
        val at = remember(date) { ReminderForm(ReminderForm.usualTime(date, LocalDateTime.now()), found.words).reminder() }
        ReminderScreen(doc, at, close)
    } else AlertDialog(
        onDismissRequest = close,
        title = { Text(found.title) },
        text = { Text(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) + ". PrintJet can remind you. Check the date: it was found by AI.") },
        confirmButton = { TextButton(onClick = { setting = true }) { Text("Set reminder") } },
        dismissButton = { TextButton(onClick = close) { Text("Not now") } }
    )
}

/** Once in a while, when PrintJet starts: asks whether to empty a bin that has been filling up. */
@Composable
fun BinQuestion() {
    val context = LocalContext.current
    val library = remember { Library.of(context) }
    val unlock = rememberUnlock()
    val scope = rememberCoroutineScope()
    var asking by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (BinReminder.isDue(context, library.tree.bin)) asking = true
    }
    // Counted only now: when something else came in front of it, it is asked again after that.
    val answered = {
        BinReminder.asked(context)
        asking = false
    }
    if (asking) AlertDialog(
        onDismissRequest = answered,
        title = { Text("Empty the bin?") },
        text = { Text("It holds documents you deleted more than 30 days ago. Emptying it frees their space; nothing in it can be brought back then.") },
        confirmButton = {
            TextButton(onClick = {
                answered()
                unlock.ask(library.tree.bin) { scope.launch(Dispatchers.Main.immediate) { emptyBin(context, library) } }
            }) { Text("Empty bin") }
        },
        dismissButton = { TextButton(onClick = answered) { Text("Keep") } }
    )
}

/** Whether all in the bin is gone; if not, the user is told. */
internal suspend fun emptyBin(context: Context, library: Library): Boolean =
    runCatching { library.delete(library.tree.bin.map { it.id }) }
        .onFailure { Toast.makeText(context, "The bin couldn't be emptied. Try again.", Toast.LENGTH_LONG).show() }.isSuccess
