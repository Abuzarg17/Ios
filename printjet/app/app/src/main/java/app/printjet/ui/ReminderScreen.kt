package app.printjet.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.files.Reminder
import app.printjet.remind.Again
import app.printjet.remind.ReminderForm
import app.printjet.remind.Reminders
import app.printjet.remind.left
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** "3 Jan 2027, 09:00", in the phone's language and with its 12 or 24 hours. */
internal fun moment(context: Context, at: LocalDateTime): String {
    val date = Date.from(at.atZone(ZoneId.systemDefault()).toInstant())
    return "${DateFormat.getMediumDateFormat(context).format(date)}, ${DateFormat.getTimeFormat(context).format(date)}"
}

private val FormSaver = Saver<ReminderForm, List<String>>(
    save = { listOf(it.at?.toString().orEmpty(), it.text, it.again.name, it.other?.toString().orEmpty()) },
    restore = { (at, text, again, other) ->
        fun time(s: String) = s.takeIf { it.isNotEmpty() }?.let(LocalDateTime::parse)
        ReminderForm(time(at), text, Again.valueOf(again), time(other))
    }
)

private enum class ReminderQuestion { DATE, AGAIN, OTHER, DELETE, DISCARD, NOTIFICATIONS, ALARMS }

/** The reminder of [doc], over the screen it is opened from: when, the words, a second time; [onDone] closes it. */
@Composable
fun ReminderScreen(doc: Doc, onDone: () -> Unit) = ReminderScreen(doc, null, onDone)

/**
 * The same, filled in with [suggested] when the document has no reminder yet, for the user to
 * save or change (a date found in the document: ai/DocDates.kt).
 */
@Composable
fun ReminderScreen(doc: Doc, suggested: Reminder?, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val library = remember { Library.of(context) }
    // One that has passed shows as it was, to be set again or deleted; a date found in the document goes before it.
    var saved by rememberSaveable(stateSaver = FormSaver) { mutableStateOf(ReminderForm.of(doc.reminder?.let { it.left() ?: it.takeIf { suggested == null } })) }
    var form by rememberSaveable(stateSaver = FormSaver) { mutableStateOf(if (saved.at == null) ReminderForm.of(suggested) else saved) }
    var ask by rememberSaveable { mutableStateOf<ReminderQuestion?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun change(new: ReminderForm) {
        form = new
        message = null
    }

    fun store(reminder: Reminder?, then: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                checkNotNull(library.update(doc.id) { it.copy(reminder = reminder) }) { "This document is gone, so it can't have a reminder." }
                then()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message?.takeIf { it.endsWith(".") } ?: "The reminder couldn't be saved. The phone may be full."
            } finally {
                busy = false
            }
        }
    }

    // Nothing is saved before both permissions are there: a reminder that can't come is worse than none.
    fun save() {
        message = form.problem(LocalDateTime.now())
        when {
            message != null -> {}
            !Reminders.mayNotify(context) -> ask = ReminderQuestion.NOTIFICATIONS
            !Reminders.mayBeExact(context) -> ask = ReminderQuestion.ALARMS
            else -> store(form.reminder(), onDone)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { save() }

    fun leave() {
        if (form == saved) onDone() else ask = ReminderQuestion.DISCARD
    }

    // The focus is asked for in here: the screen is a window of its own.
    OverScreen("Reminder", ::leave, actions = {
        val focus = LocalFocusManager.current
        if (saved.at != null) IconButton(onClick = { ask = ReminderQuestion.DELETE }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete reminder") }
        TextButton(
            onClick = {
                focus.clearFocus()
                if (Build.VERSION.SDK_INT >= 33 && !Reminders.mayNotify(context)) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else save()
            },
            enabled = form.at != null && form != saved && !busy
        ) { Text("Save") }
    }) {
        val focus = LocalFocusManager.current
        ToolBody {
            Hint(doc.name)
            message?.let { MessageCard(it) { message = null } }
            Panel {
                Row2(
                    "Date and time", form.at?.let { moment(context, it) } ?: "Not set",
                    leading = { Icon(Icons.Outlined.Event, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { focus.clearFocus(); ask = ReminderQuestion.DATE }
                )
                RowDivider()
                OutlinedTextField(
                    form.text, { change(form.copy(text = ReminderForm.typed(form.text, it))) },
                    Modifier.fillMaxWidth().padding(16.dp),
                    label = { Text("Description") },
                    placeholder = { Text("What to do with it") },
                    supportingText = { Text("${form.text.length} of ${ReminderForm.MOST_TEXT} letters") },
                    trailingIcon = {
                        if (form.text.isNotEmpty()) IconButton(onClick = { change(form.copy(text = "")) }) { Icon(Icons.Outlined.Close, contentDescription = "Clear description") }
                    },
                    maxLines = 3
                )
                RowDivider()
                val can = form.at != null
                Row2(
                    "Repeat once",
                    form.second?.let { "${form.again.label}: ${moment(context, it)}" } ?: if (can) form.again.label else "Set a date first",
                    if (can) Modifier else Modifier.alpha(0.5f).semantics { disabled() },
                    leading = { Icon(Icons.Outlined.Repeat, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = if (can) ({ focus.clearFocus(); ask = ReminderQuestion.AGAIN }) else null
                )
            }
        }
    }

    val close = { ask = null }
    when (ask) {
        ReminderQuestion.DATE -> MomentPicker(form.at, close) { change(form.copy(at = it)); close() }
        ReminderQuestion.AGAIN -> PickOneDialog(
            "Repeat once", Again.entries, form.again, { it.label },
            { a -> (if (a == Again.OTHER) form.other else form.at?.let(a::after))?.let { moment(context, it) } }, close
        ) {
            if (it == Again.OTHER) ask = ReminderQuestion.OTHER else { change(form.copy(again = it, other = null)); close() }
        }
        ReminderQuestion.OTHER -> MomentPicker(form.other ?: form.at?.toLocalDate()?.plusDays(1)?.atTime(9, 0), close) { change(form.copy(again = Again.OTHER, other = it)); close() }
        ReminderQuestion.DELETE -> AskFirst("Delete this reminder?", "The document stays.", "Delete", close) {
            close()
            store(null) { saved = ReminderForm(); change(ReminderForm()) }
        }
        ReminderQuestion.DISCARD -> AskFirst("Leave without saving?", "What you changed here is lost.", "Leave", close, onDone)
        ReminderQuestion.NOTIFICATIONS -> AskFirst("PrintJet can't notify you", "Allow notifications in the phone's settings, then save the reminder.", "Open settings", close) {
            close()
            context.open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        ReminderQuestion.ALARMS -> AskFirst("PrintJet can't ring on time", "Allow alarms and reminders in the phone's settings, then save the reminder.", "Open settings", close) {
            close()
            if (Build.VERSION.SDK_INT >= 31) context.open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null)))
        }
        null -> {}
    }
}

private fun Context.open(settings: Intent) {
    runCatching { startActivity(settings) }
}
