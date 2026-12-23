package app.printjet.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.printjet.ai.AskModel
import app.printjet.ai.SavedChat
import app.printjet.files.Library
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** The history from inside a chat: all chats but this one, or those about its document. */
@Composable
internal fun AskHistory(model: AskModel, onBack: () -> Unit, onOpened: () -> Unit) {
    val history by model.history.collectAsState()
    val open by model.chat.collectAsState()
    val turns by model.turns.collectAsState()
    val attached by model.attached.collectAsState()
    val message by model.message.collectAsState()
    val hasDocument = attached != null || turns.any { it.attached != null }
    val others = history.filter { it.dir != open }
    var only by rememberSaveable { mutableStateOf(hasDocument && model.aboutThis(others).isNotEmpty()) }
    val shown = if (only && hasDocument) model.aboutThis(others) else others
    ToolScaffold("History", onBack) {
        // Above what scrolls: the chat that can't be opened may be far down.
        message?.let { Box(Modifier.centredColumn().padding(16.dp)) { MessageCard(it) { model.say(null) } } }
        ToolBody(Modifier.weight(1f)) {
            if (hasDocument) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !only, onClick = { only = false }, label = { Text("All chats") })
                FilterChip(selected = only, onClick = { only = true }, label = { Text("This document") })
            }
            if (shown.isEmpty()) EmptyState(Icons.Outlined.History, "No other chats", if (only) "There are no other chats about this document." else "Chats are kept here once they have an answer.")
            ChatList(model, shown, if (only && hasDocument) "Delete all chats about this document?" else "Delete all other chats?", onOpened)
        }
    }
}

/** [chats] under Today and Earlier; the first header deletes them all. */
@Composable
internal fun ColumnScope.ChatList(model: AskModel, chats: List<SavedChat>, deleteAllTitle: String = "Delete all chats?", onOpened: () -> Unit = {}) {
    var delete by remember { mutableStateOf<SavedChat?>(null) }
    var deleteAll by remember { mutableStateOf(false) }
    val unlock = rememberUnlock()
    val context = LocalContext.current
    val docs by remember { Library.of(context) }.docs.collectAsState()
    // What was asked about a document with a PIN is as private as the document.
    val rows = remember(chats, docs) {
        chats.map { c -> ChatRow(c, model.titleOf(c), if (c.pinned.isNotEmpty() || model.pinned(c).isNotEmpty()) "Locked" else c.question.ifEmpty { "Not sent yet" }) }
    }
    val midnight = remember(chats) {
        Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    }
    val (today, earlier) = rows.partition { it.chat.time >= midnight }
    for ((name, some) in listOf("Today" to today, "Earlier" to earlier)) if (some.isNotEmpty()) {
        SectionHeader(name) { if (some.first() == rows.first()) TextButton(onClick = { deleteAll = true }) { Text("Delete all") } }
        Panel {
            some.forEachIndexed { i, (c, title, about) ->
                if (i > 0) RowDivider()
                val at = (if (name == "Today") DateFormat.getTimeInstance(DateFormat.SHORT) else DateFormat.getDateInstance(DateFormat.MEDIUM)).format(Date(c.time))
                // Without a document its question is the title already.
                val text = if (c.documents.isEmpty() && about == c.question) at else "$at · ${about.take(120)}"
                Row2(title, text, onClick = { unlock.ask(model.pinned(c)) { model.openSaved(c); onOpened() } }) {
                    IconButton(onClick = { delete = c }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete $title") }
                }
            }
        }
    }
    delete?.let { c -> DeleteDialog("Delete this chat?", { delete = null }) { model.delete(c) } }
    if (deleteAll) DeleteDialog(deleteAllTitle, { deleteAll = false }) { model.delete(chats) }
}

/** A chat as the list shows it. */
private data class ChatRow(val chat: SavedChat, val title: String, val about: String)

@Composable
private fun DeleteDialog(title: String, onDismiss: () -> Unit, onDelete: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text("The chat's copies of your documents go too. Your own files stay. This can't be undone.") },
    confirmButton = { TextButton(onClick = { onDismiss(); onDelete() }) { Text("Delete") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
)
