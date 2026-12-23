package app.printjet.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.printjet.ai.AskModel
import app.printjet.ai.AskTask
import app.printjet.ai.Attached
import app.printjet.ai.Block
import app.printjet.ai.Dictation
import app.printjet.ai.Fix
import app.printjet.ai.Idea
import app.printjet.ai.Markdown
import app.printjet.ai.Request
import app.printjet.ai.Run
import app.printjet.ai.TooBig
import app.printjet.ai.Turn
import app.printjet.files.Library
import app.printjet.qr.CodeLinks
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Ask AI: choose a task, a document or a saved chat, then ask. */
@Composable
fun AskScreen(model: AskModel, host: ToolHost) {
    val chat by model.chat.collectAsState()
    val locked by model.locked.collectAsState()
    val opening by model.opening.collectAsState()
    val choosing by model.choosing.collectAsState()
    val tooBig by model.tooBig.collectAsState()
    val cutting by model.cutting.collectAsState()
    val replacing by model.replacing.collectAsState()
    // Android may close PrintJet once it can't be seen.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val watch = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) model.keepDraft() }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch); model.keepDraft() }
    }
    // Here, so that they stay while the start screen gives way to the chat.
    val files = rememberFilePicker(Tool.ASK.takes, several = true) { model.attach(it) }
    val pictures = rememberPictures({ model.say(it) }, 100) { model.attachPhotos(it) }
    val part = cutting
    val open = chat
    if (part != null) AskPart(model, part) else if (open == null) AskStart(model, host) else AskChat(model, host, open.name)
    if (choosing) SourceSheet(model, files, pictures)
    tooBig?.let { TooBigDialog(it, model) }
    replacing?.let { ReplaceDialog(it, model) }
    locked?.let { UnlockDialog(it, !opening, "Cancel", model::unlock, model::skipLocked) }
}

@Composable
private fun SourceSheet(model: AskModel, files: () -> Unit, pictures: Pictures) {
    val waiting by model.waiting.collectAsState()
    val turns by model.turns.collectAsState()
    val attached by model.attached.collectAsState()
    val asking by model.asking.collectAsState()
    PrintJetSheet(onDismissRequest = { model.endChoosing(picked = false) }) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                waiting?.let { "${it.title}: which document?" } ?: "Add a document", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge
            )
            val row: @Composable (ImageVector, String, String, () -> Unit) -> Unit = { icon, title, text, act ->
                Row2(title, text, leading = { IconBadge(icon) }, onClick = { model.endChoosing(picked = true); act() })
            }
            row(Icons.Outlined.Folder, "Files", "PDF, Word, PowerPoint, text or pictures", files)
            row(Icons.Outlined.DocumentScanner, "Scan paper", "Edges found, pages straightened", pictures.scanner)
            row(Icons.Outlined.PhotoCamera, "Camera", "One photo as it is", pictures.camera)
            row(Icons.Outlined.PhotoLibrary, "Gallery", "One or more pictures", pictures.gallery)
            if (turns.isEmpty() && attached == null && asking == null) TextButton(onClick = model::startWithoutDocument, Modifier.padding(horizontal = 8.dp)) {
                Text(if (waiting == null) "Continue without a document" else "Type or paste the text instead")
            }
        }
    }
}

@Composable
private fun ReplaceDialog(new: Attached, model: AskModel) {
    val old by model.attached.collectAsState()
    val name = old?.name ?: return
    AlertDialog(
        onDismissRequest = { model.replace(false) },
        title = { Text("One document for each question") },
        text = { Text("Replace “$name” with “${new.name}”? To ask about both, ask about “$name” first, then add “${new.name}”.") },
        confirmButton = { TextButton(onClick = { model.replace(true) }) { Text("Replace") } },
        dismissButton = { TextButton(onClick = { model.replace(false) }) { Text("Keep") } }
    )
}

@Composable
private fun TooBigDialog(t: TooBig, model: AskModel) {
    val kept by model.kept.collectAsState()
    val turns by model.turns.collectAsState()
    val chat = t.where == TooBig.Where.CHAT
    val alone = t.where != TooBig.Where.FIRST && t.fitsAlone
    AlertDialog(
        onDismissRequest = { model.leaveTooBig() },
        title = { Text(if (chat) "This chat is too long" else "Too much at once") },
        text = {
            Text(
                t.reason + when {
                    alone -> " It fits into a new chat."
                    t.where == TooBig.Where.ADDED -> " You can choose a part of it, which stays in this chat if it fits."
                    else -> " You can choose a part of it, which goes into a new chat."
                } + if (!kept && turns.any { !it.fromUser }) " This chat isn't kept: with a new one its answers are gone." else ""
            )
        },
        confirmButton = {
            if (alone) TextButton(onClick = model::startNewChat) { Text("Start a new chat") }
            else TextButton(onClick = model::choosePart) { Text("Choose a part") }
        },
        dismissButton = {
            FlowButtons {
                TextButton(onClick = { model.leaveTooBig() }) { Text("Cancel") }
                if (!chat) {
                    if (alone) TextButton(onClick = model::choosePart) { Text("Choose a part") }
                    else TextButton(onClick = { model.leaveTooBig(another = true) }) { Text("Another document") }
                }
            }
        }
    )
}

/** Buttons side by side, or below each other where the text is large. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowButtons(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.End) { content() }

/** The message with the button that helps, if there is one. */
@Composable
private fun Problem(model: AskModel) {
    val message by model.message.collectAsState()
    val fix by model.fix.collectAsState()
    message?.let { m ->
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            MessageCard(m) { model.say(null) }
            fix?.let { TextButton(onClick = model::fix) { Text(when (it) { Fix.RETRY -> "Try again"; Fix.OTHER_DOCUMENT -> "Choose another document"; Fix.NEW_CHAT -> "Start a new chat" }) } }
        }
    }
}

/** Starting a ready-made task: the dialogs before it. */
@Stable
private class TaskStarter(private val run: (Request) -> Unit) {
    var all by mutableStateOf(false)
    var translate by mutableStateOf(false)

    fun pick(task: AskTask) {
        all = false
        if (task == AskTask.TRANSLATE) translate = true else run(task.request())
    }

    fun translateInto(language: String) {
        translate = false
        run(AskTask.TRANSLATE.request(language))
    }
}

@Composable
private fun rememberTasks(model: AskModel): TaskStarter {
    val tasks = remember(model) { TaskStarter(model::start) }
    if (tasks.all) PrintJetSheet(onDismissRequest = { tasks.all = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text("What should the AI do?", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            AskTask.entries.forEach { t -> Row2(t.title, onClick = { tasks.pick(t) }) }
        }
    }
    if (tasks.translate) TranslateDialog(onPick = tasks::translateInto, onDismiss = { tasks.translate = false })
    return tasks
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AskStart(model: AskModel, host: ToolHost) {
    val history by model.history.collectAsState()
    val tasks = rememberTasks(model)
    val message by model.message.collectAsState()
    ToolScaffold("Ask AI", host.back) {
        // Above what scrolls: the chat that can't be opened may be far down.
        if (message != null) Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp)) { Problem(model) }
        ToolBody(Modifier.weight(1f)) {
            EmptyState(
                Icons.Outlined.AutoAwesome, "Ask about a document",
                "Add it, then ask anything about it. Or choose below what should be done.",
                Modifier.fillMaxWidth()
            ) {
                Button(onClick = model::chooseDocument) { Text("Add a document") }
                TextButton(onClick = model::startWithoutDocument) { Text("Continue without a document", textAlign = TextAlign.Center) }
            }
            SectionHeader("With a document")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AskTask.entries.take(AskTask.FIRST).forEach { t -> AssistChip(onClick = { tasks.pick(t) }, label = { Text(t.title) }) }
                AssistChip(onClick = { tasks.all = true }, label = { Text("More") })
            }
            SectionHeader("Ideas")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Idea.entries.forEach { i -> AssistChip(onClick = { model.start(i) }, label = { Text(i.title) }) }
            }
            Notice()
            ChatList(model, history)
        }
    }
}

/** What covers the chat for a while. */
private enum class Over { HISTORY, DOCUMENT, TEXT }

@Composable
private fun AskChat(model: AskModel, host: ToolHost, name: String) {
    val turns by model.turns.collectAsState()
    val attached by model.attached.collectAsState()
    // Under the chat's name: what covered one that didn't come back is nothing to the next.
    var over by rememberSaveable(key = "over $name") { mutableStateOf<Over?>(null) }
    // The question whose document shows; -1 for the one that waits for a question, or the last.
    var of by rememberSaveable(key = "of $name") { mutableIntStateOf(-1) }
    // Leaving a chat that loses something is asked first; this is what happens then.
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    val list = rememberLazyListState()
    fun leave(then: () -> Unit) = if (model.loses()) leaving = then else then()
    val back = {
        val outside = model.direct
        leave {
            model.closeChat()
            if (outside) host.back()
        }
    }
    val doc = attached ?: turns.lastOrNull { it.attached != null }?.attached
    val shown = turns.getOrNull(of)?.attached ?: doc
    val close = { over = null }
    val look = { what: Over, turn: Int -> of = turn; over = what }
    when {
        over == Over.HISTORY -> {
            BackHandler(onBack = close)
            AskHistory(model, onBack = close, onOpened = close)
        }
        over == Over.DOCUMENT && shown != null -> AskDocument(model, shown, close)
        over == Over.TEXT && shown != null -> AskText(model, shown, close)
        else -> {
            BackHandler(onBack = back)
            val title by model.title.collectAsState()
            val writing by model.writing.collectAsState()
            val opening by model.opening.collectAsState()
            ToolScaffold(title ?: "New chat", back, busy = writing != null || opening, actions = {
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        val item: @Composable (String, () -> Unit) -> Unit = { label, act -> DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; act() }) }
                        item("History") { leave { over = Over.HISTORY } }
                        item("New chat") { leave(model::closeChat) }
                        if (doc != null && model.canShow(doc)) item("Show the document") { look(Over.DOCUMENT, -1) }
                        if (doc != null) item("Show its text") { look(Over.TEXT, -1) }
                    }
                }
            }) {
                Messages(model, host, list, Modifier.weight(1f), onDocument = { i, d -> look(if (model.canShow(d)) Over.DOCUMENT else Over.TEXT, i) }) { leave(it) }
                AskInput(model)
            }
        }
    }
    leaving?.let { then ->
        val kept by model.kept.collectAsState()
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text("Leave this chat?") },
            text = {
                Text(
                    if (kept) "What isn't sent yet goes, as the document has a PIN. Send or copy it first if you need it. Answers stay in the history."
                    else "This chat isn't kept, as its document is private: its answers go, and what isn't sent yet. Copy or save what you need first."
                )
            },
            confirmButton = { TextButton(onClick = { leaving = null; then() }) { Text("Leave") } },
            dismissButton = { TextButton(onClick = { leaving = null }) { Text("Stay") } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Messages(model: AskModel, host: ToolHost, list: LazyListState, modifier: Modifier, onDocument: (Int, Attached) -> Unit, leave: (() -> Unit) -> Unit) {
    val turns by model.turns.collectAsState()
    val writing by model.writing.collectAsState()
    val opening by model.opening.collectAsState()
    val message by model.message.collectAsState()
    val asking by model.asking.collectAsState()
    val kept by model.kept.collectAsState()
    val suggestions by model.suggestions.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val library = remember { Library.of(context) }
    val docs by library.docs.collectAsState()
    var saving by remember { mutableStateOf<Int?>(null) }
    val idle = writing == null && !opening
    // The new question comes into view; the answer then grows below it.
    LaunchedEffect(turns.count { it.fromUser }) { turns.indexOfLast { it.fromUser }.let { if (it > 0) list.animateScrollToItem(it) } }
    LaunchedEffect(message) { if (message != null && turns.isNotEmpty()) list.animateScrollToItem(turns.size) }
    BoxWithConstraints(modifier.fillMaxWidth()) { LazyColumn(
        Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(horizontal = sidePadding(maxWidth), vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(turns) { i, turn ->
            if (turn.fromUser) Question(turn) { onDocument(i, it) } else Column {
                MarkdownText(turn.text, model::say)
                val word = remember(docs, turn.word) { turn.word?.takeIf { id -> library.tree.let { t -> t[id]?.let { !t.isBinned(it) } == true } } }
                FlowRow {
                    TextButton(onClick = { copyText(context, Markdown.plain(turn.text))?.let(model::say) }) { Text("Copy") }
                    TextButton(onClick = { shareText(context, Markdown.plain(turn.text)) }) { Text("Share") }
                    if (word != null) TextButton(onClick = { leave { host.show(word) } }) { Text("Open") }
                    else if (model.suitsWord(i)) TextButton(enabled = saving == null, onClick = {
                        saving = i
                        scope.launch(Dispatchers.Main.immediate) {
                            try {
                                if (model.saveWord(i, host.into())) Toast.makeText(context, "Word file saved in My files", Toast.LENGTH_SHORT).show()
                            } finally {
                                saving = null
                            }
                        }
                    }) { Text(if (saving == i) "Saving…" else "Save as Word") }
                    if (turn.cutOff && i == turns.lastIndex) TextButton(onClick = model::goOn, enabled = idle) { Text("Go on") }
                }
            }
        }
        asking?.let { a ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(a.title, style = MaterialTheme.typography.titleMedium)
                    Text(a.question, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        writing?.let { w ->
            item {
                if (w.isNotEmpty()) MarkdownText(w, model::say)
                else Text(
                    turns.lastOrNull()?.attached?.let { "Reading ${it.name}…" } ?: "Thinking…",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (message != null) item { Problem(model) }
        val doc = turns.lastOrNull { it.attached != null }?.attached
        if (idle && turns.isNotEmpty() && doc != null) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (tool in model.tools(doc)) AssistChip(
                    onClick = {
                        scope.launch(Dispatchers.Main.immediate) {
                            val file = model.fileFor(doc, tool) ?: return@launch
                            if (tool == Tool.EDIT) host.start(Shortcut.ADD_TEXT, listOf(file)) else host.open(tool, listOf(file))
                        }
                    },
                    label = {
                        Text(
                            when (tool) {
                                Tool.SIGN -> "Sign"
                                Tool.EDIT -> "Add text"
                                Tool.TEXT -> "Get text"
                                else -> "Convert"
                            }
                        )
                    }
                )
            }
        }
        if (idle && suggestions.isNotEmpty()) item {
            Column {
                SectionHeader(if (turns.isEmpty()) "You could ask" else "Follow-up questions")
                Panel {
                    suggestions.forEachIndexed { i, s ->
                        if (i > 0) RowDivider()
                        // All of it, on as many lines as it takes: a tap sends it.
                        Row(
                            Modifier.fillMaxWidth().clickable { model.ask(s) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(s, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.asWritten)
                            Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (!kept) item { Hint("This chat isn't kept, as its document is private.") }
        if (turns.isEmpty()) item { Notice() }
    } }
}

/** The document for the next question, the ready-made tasks, and the field to type or speak in. */
@Composable
private fun AskInput(model: AskModel) {
    val turns by model.turns.collectAsState()
    val attached by model.attached.collectAsState()
    val writing by model.writing.collectAsState()
    val opening by model.opening.collectAsState()
    val asking by model.asking.collectAsState()
    val suggesting by model.suggesting.collectAsState()
    val suggestions by model.suggestions.collectAsState()
    val input by model.input
    val tasks = rememberTasks(model)
    val speech = rememberSpeech(model)
    val idle = writing == null && !opening
    // The answer needs the room of the keyboard.
    val focus = LocalFocusManager.current
    LaunchedEffect(writing != null) { if (writing != null) focus.clearFocus() }
    // A chat without a document begins with typing.
    val field = remember { FocusRequester() }
    var begun by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!begun && idle && turns.isEmpty() && attached == null) field.requestFocus()
        begun = true
    }
    val covered = LocalCovered.current
    LaunchedEffect(covered) { if (covered) speech.close() }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)).centredColumn().padding(vertical = 8.dp)) {
            attached?.let { d ->
                Row2(d.name, describe(d), leading = { IconBadge(Icons.Outlined.Description) }) {
                    IconButton(onClick = model::removeAttached, enabled = idle) { Icon(Icons.Outlined.Close, contentDescription = "Remove ${d.name}") }
                }
            }
            if (asking == null && (attached != null || turns.isNotEmpty())) Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val chip: @Composable (String, Boolean, () -> Unit) -> Unit = { label, on, act -> AssistChip(onClick = act, enabled = on, label = { Text(label) }) }
                if (attached != null && suggestions.isEmpty()) chip(if (suggesting) "Looking for questions…" else "Suggest questions", idle && !suggesting, model::suggestForDocument)
                AskTask.entries.take(AskTask.FIRST).forEach { t -> chip(t.title, idle) { tasks.pick(t) } }
                chip("More", idle) { tasks.all = true }
            }
            if (speech.listening) Text(
                "Listening. $SPEECH_NOTE", Modifier.padding(horizontal = 16.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = model::chooseDocument, enabled = idle && asking == null) { Icon(Icons.Outlined.AttachFile, contentDescription = "Add a document") }
                OutlinedTextField(
                    input, { model.input.value = it }, Modifier.weight(1f).focusRequester(field), placeholder = { Text(if (asking != null) "Type your answer" else "Ask a question") }, maxLines = 4,
                    readOnly = speech.listening, shape = RoundedCornerShape(24.dp),
                    trailingIcon = if (input.isEmpty() || speech.listening) null else {
                        {
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                                Row {
                                    // What is spoken goes on behind what is there.
                                    if (speech.available && !speech.listening) IconButton(onClick = speech::tap, Modifier.size(40.dp), enabled = idle) { Icon(Icons.Outlined.Mic, contentDescription = "Go on speaking") }
                                    IconButton(onClick = { model.input.value = "" }, Modifier.size(40.dp)) { Icon(Icons.Outlined.Close, contentDescription = "Clear the text") }
                                }
                            }
                        }
                    }
                )
                Spacer(Modifier.width(8.dp))
                when {
                    writing != null -> FilledIconButton(onClick = model::stop) { Icon(Icons.Outlined.Stop, contentDescription = "Stop") }
                    speech.listening -> FilledIconButton(onClick = speech::stop) { Icon(Icons.Outlined.Stop, contentDescription = "Stop listening") }
                    input.isBlank() && speech.available -> FilledIconButton(onClick = speech::tap, enabled = idle) { Icon(Icons.Outlined.Mic, contentDescription = "Speak your question") }
                    else -> FilledIconButton(onClick = { model.send(); focus.clearFocus() }, enabled = input.isNotBlank() && idle) { Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "Send") }
                }
            }
        }
    }
}

private const val SPEECH_NOTE = "What you say is heard by the phone's speech service, usually Google's."

/** Speaking into the question's field. */
@Stable
private class Speech(private val model: AskModel, private val dictation: Dictation?) {
    val available = dictation != null
    var listening by mutableStateOf(false)
        private set
    var explain by mutableStateOf(false)
    var refused by mutableStateOf(false)
    var allowed: () -> Boolean = { false }

    fun tap() {
        if (allowed()) start() else explain = true
    }

    fun start() {
        val d = dictation ?: return
        val before = model.input.value.trim()
        listening = true
        model.say(null)
        d.start({ if (listening) model.input.value = "$before $it".trim() }) { problem ->
            listening = false
            problem?.let { model.say(it) }
        }
    }

    fun stop() {
        dictation?.stop()
    }

    fun close() {
        listening = false
        dictation?.close()
    }
}

@Composable
private fun rememberSpeech(model: AskModel): Speech {
    val context = LocalContext.current
    val speech = remember(model) { Speech(model, Dictation.create(context)) }
    speech.allowed = { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    DisposableEffect(speech) { onDispose(speech::close) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) speech.start() else speech.refused = true }
    if (speech.explain) AlertDialog(
        onDismissRequest = { speech.explain = false },
        title = { Text("Speak your question") },
        text = { Text("PrintJet needs the microphone for this, and only while you speak. $SPEECH_NOTE") },
        confirmButton = { TextButton(onClick = { speech.explain = false; permission.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Continue") } },
        dismissButton = { TextButton(onClick = { speech.explain = false }) { Text("Cancel") } }
    )
    if (speech.refused) AlertDialog(
        onDismissRequest = { speech.refused = false },
        title = { Text("The microphone is off") },
        text = { Text("To speak a question, allow the microphone in the phone's settings for PrintJet. You can always type instead.") },
        confirmButton = {
            TextButton(onClick = {
                speech.refused = false
                runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
            }) { Text("Open settings") }
        },
        dismissButton = { TextButton(onClick = { speech.refused = false }) { Text("Cancel") } }
    )
    return speech
}

@Composable
private fun Notice() = Text(
    "Your questions and documents are sent to Anthropic, the company behind the AI, which may keep them for 30 days. " +
        "Don't use it for papers you wouldn't send to someone else. The AI can make mistakes.",
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp)
)

@Composable
private fun Question(turn: Turn, onDocument: (Attached) -> Unit) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(18.dp), modifier = Modifier.widthIn(max = 300.dp)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            turn.attached?.let { d ->
                Row(
                    Modifier.clickable(onClickLabel = "Show the document", role = Role.Button) { onDocument(d) }.heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Description, contentDescription = null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("${d.name} · ${describe(d)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Text(turn.shown, style = LocalTextStyle.current.asWritten, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

/** [runs] as they look; a web address in them opens with a tap. */
@Composable
private fun styled(runs: List<Run>, say: (String) -> Unit): AnnotatedString {
    val context = LocalContext.current
    val look = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return remember(runs, look) {
        buildAnnotatedString {
            for (r in runs) withStyle(
                SpanStyle(
                    fontWeight = if (r.bold) FontWeight.SemiBold else null, fontStyle = if (r.italic) FontStyle.Italic else null,
                    fontFamily = if (r.code) FontFamily.Monospace else null
                )
            ) { append(r.text) }
            for (l in CodeLinks.find(runs.joinToString("") { it.text })) addLink(LinkAnnotation.Clickable(l.url, look) { openLink(context, l.url, say) }, l.start, l.end)
        }
    }
}

@Composable
internal fun MarkdownText(text: String, say: (String) -> Unit) {
    val blocks = remember(text) { Markdown.parse(text) }
    val type = MaterialTheme.typography
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (b in blocks) {
                // Bullets and columns too begin on the side where the writing does.
                val direction = remember(b) { if (Markdown.rightToLeft(b)) LayoutDirection.Rtl else LayoutDirection.Ltr }
                CompositionLocalProvider(LocalLayoutDirection provides direction) { when (b) {
                    is Block.Line -> Row(Modifier.fillMaxWidth().padding(start = (b.indent * 16).dp)) {
                        b.bullet?.let { Text(it, Modifier.width(26.dp), style = type.bodyLarge) }
                        Text(styled(b.runs, say), style = when (b.level) { 1 -> type.titleLarge; 2, 3 -> type.titleMedium; else -> type.bodyLarge }.asWritten)
                    }
                    is Block.Table -> Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        val columns = b.rows.maxOf { it.size }
                        val widths = (0 until columns).map { c -> (b.rows.maxOf { r -> r.getOrNull(c)?.sumOf { it.text.length } ?: 0 } * 8 + 20).coerceIn(56, 200).dp }
                        b.rows.forEachIndexed { n, r ->
                            Row(Modifier.border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                for (c in 0 until columns) Text(
                                    styled(r.getOrNull(c).orEmpty(), say), Modifier.width(widths[c]).padding(8.dp), style = type.bodyMedium.asWritten,
                                    fontWeight = if (b.head && n == 0) FontWeight.SemiBold else null
                                )
                            }
                        }
                    }
                } }
            }
        }
    }
}

@Composable
private fun TranslateDialog(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var language by remember { mutableStateOf(Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Translate into") },
        text = { LanguageChoice(language, { language = it }, onPick) },
        confirmButton = { TextButton(onClick = { onPick(language.trim()) }, enabled = language.isNotBlank()) { Text("Translate") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** A language to type, or a tap on one of the usual ones. */
@Composable
internal fun LanguageChoice(language: String, onChange: (String) -> Unit, onPick: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedTextField(language, onChange, Modifier.fillMaxWidth(), label = { Text("Language") }, singleLine = true)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("English", "Hindi", "Urdu", "Arabic", "Kannada", "Spanish", "French", "German", "Russian", "Chinese").forEach { l ->
            AssistChip(onClick = { onPick(l) }, label = { Text(l) })
        }
    }
}
