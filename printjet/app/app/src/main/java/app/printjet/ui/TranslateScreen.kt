package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.printjet.convert.Format
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.translate.Language
import app.printjet.translate.Languages
import app.printjet.translate.Loss
import app.printjet.translate.Piece
import app.printjet.translate.Step
import app.printjet.translate.TranslateModel
import app.printjet.translate.TranslationFiles
import app.printjet.translate.Work
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlinx.coroutines.flow.collectLatest

/** Translate: a document, a language, then the translation and the original to read, correct and keep. */
@Composable
fun TranslateScreen(model: TranslateModel, host: ToolHost) {
    val back = { if (!model.back()) host.back() }
    val choose = rememberFilePicker(Tool.TRANSLATE.takes, several = true) { model.choose(it) }
    val instead = rememberFilePicker(Tool.TRANSLATE.takes, several = true) { model.chooseInstead(it) }
    BackHandler(onBack = back)
    Box(Modifier.imePadding()) {
        val work = model.work
        when {
            work != null -> Working(work, back, model::cancel)
            model.step == Step.START -> Start(model, back, choose)
            model.step == Step.LANGUAGES -> ChooseLanguage(model, back)
            model.step == Step.PART -> ChoosePart(model, back, instead)
            else -> Result(model, host, back)
        }
    }
    model.locked?.let { UnlockDialog(it, !model.opening, "Cancel", model::unlock, model::skipLocked) }
    if (model.noText) {
        val more = model.aiCanRead && !model.aiReads
        val close = { if (model.closeNoText()) host.back() }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("Nothing to translate") },
            text = { Text(if (more) "The phone found no text here. The AI can also read handwriting and other scripts, from the pictures of the pages." else "There are no words in this document.") },
            confirmButton = { TextButton(onClick = close) { Text("Got it") } },
            dismissButton = { if (more) TextButton(onClick = model::readWithAi) { Text("Let the AI read it") } }
        )
    }
    if (model.next != null) when (model.loss) {
        Loss.TRANSLATION -> Choices(
            "Save the last translation?",
            if (model.reopened) "“${model.translation.title}” has changes that aren't saved. Without saving, they are gone when the other document opens."
            else "“${model.translation.title}” isn't saved yet. Without saving, it is gone when the other document opens${if (model.hasPhotos) ", and so are the photos you took" else ""}.",
            onDismiss = model::dropNext
        ) {
            if (model.replaceable) choice("Replace the saved one") { model.saveThenNext(replace = true) }
            choice(if (model.reopened) "Save as another file" else "Save in My files") { model.saveThenNext() }
            choice("Open without saving", model::openNext)
        }
        Loss.PHOTOS -> PhotosDialog("Opening another document", model::dropNext, model::keepPhotos, model::openNext)
        Loss.ATTEMPT -> AttemptDialog(model, "when the other document opens", model::dropNext, model::openNext)
        null -> Unit
    }
    else if (model.leaving) {
        val leave = { model.forget(); host.back() }
        when (model.loss) {
            Loss.PHOTOS -> PhotosDialog("Leaving", model::stay, { model.keepPhotos(leave) }, leave)
            Loss.ATTEMPT -> AttemptDialog(model, "when you leave", model::stay, leave)
            // Result asks: it has the ways to save.
            else -> Unit
        }
    }
}

@Composable
private fun PhotosDialog(what: String, onDismiss: () -> Unit, onKeep: () -> Unit, onDelete: () -> Unit) =
    Choices("Keep the photos?", "The photos you took are nowhere else. $what deletes them.", onDismiss) {
        choice("Keep in My files", onKeep)
        choice("Delete photos", onDelete)
    }

/** A translation into another language broke off, while the one before it is safe. */
@Composable
private fun AttemptDialog(model: TranslateModel, whenGone: String, onDismiss: () -> Unit, onDrop: () -> Unit) {
    val to = model.attemptInto?.name ?: return
    Choices("Finish the translation into $to?", "Part of it is done. That part is gone $whenGone.", onDismiss) {
        choice("Finish it", model::finishAttempt)
        choice("Drop it", onDrop)
    }
}

/** A message above a list, so it is seen wherever the list stands. */
@Composable
private fun Note(model: TranslateModel) {
    model.message?.let { m -> Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(m) { model.say(null) } } }
}

@Composable
private fun Start(model: TranslateModel, back: () -> Unit, choose: () -> Unit) {
    val context = LocalContext.current
    val photos = rememberPictures(model::say, limit = 20) { model.openPhotos(it) }
    val docs by remember { Library.of(context) }.docs.collectAsState()
    val saved by produceState(emptyList<Doc>(), docs) { value = model.savedOnes(docs) }
    val unlock = rememberUnlock()
    ToolScaffold("Translate", back, model.opening) {
        ToolBody(Modifier.weight(1f)) {
            model.message?.let { MessageCard(it) { model.say(null) } }
            EmptyState(Icons.Outlined.Translate, "Translate a document", "A PDF, Word, PowerPoint or text file, or photos of paper.", Modifier.fillMaxWidth()) {
                Button(onClick = choose, enabled = !model.opening) { Text("Choose a file") }
                TextButton(onClick = photos.scanner, enabled = !model.opening) { Text("Take photos of paper") }
            }
            if (saved.isNotEmpty()) {
                SectionHeader("Saved translations")
                Panel {
                    saved.forEachIndexed { i, d ->
                        if (i > 0) RowDivider()
                        Row2(
                            d.name, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(d.changed)), leading = { IconBadge(Icons.Outlined.Description) },
                            onClick = { if (!model.opening) unlock.ask(listOf(d)) { model.openSaved(d) } }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Working(work: Work, back: () -> Unit, onCancel: () -> Unit) {
    // It can take minutes, and a sleeping phone soon loses its connection.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    ToolScaffold("Translate", back) {
        Column(
            Modifier.weight(1f).centredColumn().padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
        ) {
            Text("${work.title}…", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            LinearProgressIndicator(progress = { work.done }, modifier = Modifier.fillMaxWidth())
            Text(
                listOf("${(work.done * 100).toInt()} %", work.detail).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

@Composable
private fun ChooseLanguage(model: TranslateModel, back: () -> Unit) {
    val chosen = model.chosen
    var sure by remember { mutableStateOf(false) }
    val recent = model.recent.toSet()
    val go = { l: Language -> if (model.replacesEdits(l)) sure = true else model.translate(l) }
    ToolScaffold("Translate into", back, model.opening) {
        OutlinedTextField(
            model.search, { model.search = it }, Modifier.centredColumn().padding(horizontal = 16.dp), placeholder = { Text("Search languages") }, singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = { if (model.search.isNotEmpty()) IconButton(onClick = { model.search = "" }) { Icon(Icons.Outlined.Close, contentDescription = "Clear") } }
        )
        val found = remember(model.search) { if (model.search.isBlank()) null else Languages.find(model.search) }
        val row: @Composable (Language) -> Unit = { l -> LanguageRow(l, l == chosen) { model.chosen = l } }
        Note(model)
        // What is found starts at the top, however far down the whole list was.
        val list = rememberSaveable(model.search, saver = LazyListState.Saver) { LazyListState() }
        CentredList(list) {
            if (found == null) {
                item {
                    Text(
                        "The text is sent to Anthropic, the company behind the AI, which may keep it for 30 days. The AI can make mistakes.",
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (model.aiCanRead) item { AiReads(model.aiReads) { model.aiReads = it } }
                // Each language stands in one place only.
                for ((title, some) in listOf("Used last" to model.recent, "Popular" to Languages.popular - recent, "Other languages" to Languages.others - recent)) if (some.isNotEmpty()) {
                    item { SectionHeader(title, Modifier.padding(horizontal = 16.dp).semantics { heading() }) }
                    items(some) { row(it) }
                }
            } else {
                items(found, key = { it.code }) { row(it) }
                if (found.isEmpty()) item { Text("No language with this name.", Modifier.fillMaxWidth().padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
            }
        }
        ToolFooter(chosen?.name ?: "Choose a language", model.name) {
            Button(onClick = { chosen?.let(go) }, enabled = !model.opening && model.canTranslate(chosen)) { Text("Translate") }
        }
    }
    if (sure && chosen != null) ReplaceDialog({ sure = false }) { model.translate(chosen) }
}

@Composable
private fun LanguageRow(l: Language, selected: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Column(Modifier.weight(1f)) {
        Text(l.own, style = MaterialTheme.typography.bodyLarge)
        if (l.own != l.name) Text(l.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    RadioButton(selected, onClick = null)
}

/** A list whose rows, with 16 dp of their own at each side, stay in the middle of a wide window; it scrolls from the edges too. */
@Composable
private fun ColumnScope.CentredList(state: LazyListState = rememberLazyListState(), gap: Dp = 0.dp, modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) =
    WithSidePadding(modifier.weight(1f)) { side ->
        LazyColumn(
            Modifier.fillMaxSize(), state, contentPadding = PaddingValues(horizontal = side - 16.dp, vertical = 8.dp + gap),
            verticalArrangement = Arrangement.spacedBy(gap), content = content
        )
    }

/** For pictures of pages: the phone reads them, or the AI does. */
@Composable
private fun AiReads(on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    Column(Modifier.weight(1f)) {
        Text("Handwriting or another script", style = MaterialTheme.typography.bodyLarge)
        Text("The AI reads the pages itself. Pictures of them are sent to it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, onCheckedChange = null)
}

@Composable
private fun ReplaceDialog(onDismiss: () -> Unit, onReplace: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Replace your changes?") },
    text = { Text("What you changed by hand is replaced by the new translation.") },
    confirmButton = { TextButton(onClick = { onDismiss(); onReplace() }) { Text("Translate") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
)

/** The document is too long for once: choose what is translated. */
@Composable
private fun ChoosePart(model: TranslateModel, back: () -> Unit, choose: () -> Unit) {
    val number = NumberFormat.getIntegerInstance()
    fun unit(n: Int) = (if (model.aiReads) "page" else "character") + if (n == 1) "" else "s"
    val pages = remember(model.parts) { model.parts.distinctBy { it.page }.size > 1 }
    ToolScaffold("Choose a part", back, model.opening, actions = { TextButton(onClick = model::clearPart, enabled = model.part.isNotEmpty()) { Text("Clear") } }) {
        Note(model)
        CentredList {
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("This document is too long to translate at once. Choose up to ${number.format(model.partLimit)} ${unit(model.partLimit)}, or another file.")
                    TextButton(onClick = choose, contentPadding = PaddingValues(0.dp)) { Text("Choose another file") }
                }
            }
            itemsIndexed(model.parts) { i, p ->
                val on = i in model.part
                Row(
                    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { model.choosePart(i, it) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        val words = remember(p) { p.text.trim().take(120).replace('\n', ' ') }
                        if (pages) Text("Page ${p.page + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!p.picture) Text(words.ifEmpty { "No text" }, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.size(12.dp))
                    Checkbox(on, onCheckedChange = null)
                }
            }
        }
        val size = model.partSize
        ToolFooter("${number.format(size)} ${unit(size)}", if (size > model.partLimit) "Too much: choose less" else "Of up to ${number.format(model.partLimit)}") {
            Button(onClick = model::translatePart, enabled = model.part.isNotEmpty() && size in 1..model.partLimit) { Text("Translate") }
        }
    }
}

@Composable
private fun Result(model: TranslateModel, host: ToolHost, back: () -> Unit) {
    val context = LocalContext.current
    val tab = model.tab
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    val typing by remember(keyboard, density) { derivedStateOf { keyboard.getBottom(density) > 0 } }
    var sure by remember { mutableStateOf(false) }
    val original = tab == 1
    val language = model.language ?: return
    val title = remember(model.name, language, model.pieces) { model.translation.title }
    val ready = !model.opening
    val name = { f: Format -> listOf("$title.${f.extension}") }
    // A new translation goes beside its document and never in its place; one opened again can be replaced.
    val from = if (model.reopened) model.from else model.origin
    val output = rememberOutput(host, model::say, { name(model.format) }, from, side = { model.side }, canReplace = model.replaceable, onKept = { model.keepRest(it.single()) }, onSaved = model::saved) { listOf(model.write(model.format)) }
    // The saved file keeps its type, whatever a new one would be.
    val own = model.savedAs ?: model.format
    val current = rememberOutput(host, model::say, { name(own) }, from, side = { model.side }, canReplace = model.replaceable, onSaved = model::replaced) { listOf(model.write(own, unread = true)) }
    val printer = rememberOutput(host, model::say, { name(Format.PDF) }, from, canReplace = false, secret = model.secret) { listOf(model.write(Format.PDF)) }

    ToolScaffold("Translate", back, model.opening, actions = {
        IconButton(onClick = { copyText(context, model.translation.text(original))?.let(model::say) }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy") }
        IconButton(onClick = output.share, enabled = ready) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
    }) {
        TabRow(tab, Modifier.centredColumn(), containerColor = MaterialTheme.colorScheme.background) {
            listOf("Translation", "Original").forEachIndexed { i, t -> Tab(tab == i, onClick = { model.tab = i }, text = { Text(t) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        LaunchedEffect(model.message) { if (model.message != null) model.list.scrollToItem(0) }
        Texts(model, original, language, typing) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = model::chooseLanguage, enabled = ready, label = { Text(language.name) },
                    leadingIcon = { Icon(Icons.Outlined.Translate, contentDescription = "Change the language", Modifier.size(18.dp)) }
                )
                FormatChip(model.format, ready) { model.format = it }
                AssistChip(
                    onClick = { model.listen(original) { host.open(Tool.LISTEN, listOf(it)) } }, enabled = ready, label = { Text("Read aloud") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = null, Modifier.size(18.dp)) }
                )
            }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                model.message?.let { MessageCard(it) { model.say(null) } }
                Unfinished(model.missing, model.outdated, ready) { if (model.replacesEdits(language)) sure = true else model.translate(language) }
            }
        }
        // While typing, the room is for the text.
        if (!typing) ToolFooter(title, if (model.unsaved) "Not saved" else "Saved") {
            OutlinedButton(onClick = printer::print, enabled = ready) { Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp)) }
            SaveButton(output.asking(current.replace), ready)
        }
    }

    if (sure) ReplaceDialog({ sure = false }) { model.translate(language) }
    if (model.leaving && model.loss == Loss.TRANSLATION && model.next == null) Choices(
        "Save changes?",
        if (model.reopened) "“${current.replaces?.name ?: title}” has changes that aren't saved." else "This translation isn't saved yet.${if (model.hasPhotos) " Without saving, the photos you took are deleted too." else ""}",
        model::stay
    ) {
        if (current.replaces != null) choice("Replace the saved one") { model.stay(); current.replace() }
        choice(if (model.reopened) "Save as another file" else "Save in My files") { model.stay(); output.keep() }
        choice("Leave without saving") { model.forget(); host.back() }
    }
}

/** The type of the file that Save and Share make. */
@Composable
private fun FormatChip(format: Format, enabled: Boolean, onChoose: (Format) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true }, enabled = enabled, label = { Text("As ${if (format == Format.TEXT) "text" else format.label}") },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = "Change the file type", Modifier.size(18.dp)) }
        )
        DropdownMenu(open, onDismissRequest = { open = false }) {
            TranslationFiles.formats.forEach { f -> DropdownMenuItem(text = { Text(f.label) }, onClick = { open = false; onChoose(f) }) }
        }
    }
}

/** Says when the translation doesn't fit the original, or not all of it, with a way to mend that. */
@Composable
private fun Unfinished(missing: Int, outdated: Int, enabled: Boolean, onGo: () -> Unit) {
    if (missing + outdated == 0) return
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp)) {
            Text(if (missing > 0) "Not all of it is translated yet." else "The original was changed.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onGo, Modifier.align(Alignment.End), enabled = enabled) { Text(if (missing > 0) "Translate the rest" else "Translate again") }
        }
    }
}

/** One side, to read and correct, with [head] above it. Both sides scroll together, so a tap on the other tab shows the same place. */
@Composable
private fun ColumnScope.Texts(model: TranslateModel, original: Boolean, language: Language, typing: Boolean, head: @Composable ColumnScope.() -> Unit) {
    val pieces = model.pieces
    val paged = remember(pieces) { pieces.distinctBy { it.page }.size > 1 }
    val focus = LocalFocusManager.current
    // A tap beside the text puts the keyboard away.
    CentredList(model.list, gap = 8.dp, Modifier.pointerInput(focus) { detectTapGestures { focus.clearFocus() } }) {
        item { Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = head) }
        itemsIndexed(pieces) { i, p ->
            Column(Modifier.padding(horizontal = 16.dp)) {
                if (paged && (i == 0 || pieces[i - 1].page != p.page)) {
                    Text("Page ${p.page + 1}", Modifier.padding(top = if (i == 0) 0.dp else 12.dp, bottom = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Each side has fields of its own: what is typed for one never goes on in the other.
                key(original) {
                    PieceField(p, original, language, if (paged) ", page ${p.page + 1}" else "", !model.opening, model.list, typing) { if (original) model.editText(i, it) else model.editTranslation(i, it) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PieceField(p: Piece, original: Boolean, language: Language, where: String, enabled: Boolean, list: LazyListState, typing: Boolean, onEdit: (String) -> Unit) {
    val direction = when {
        original -> TextDirection.Content
        language.rightToLeft -> TextDirection.Rtl
        else -> TextDirection.Ltr
    }
    val text = if (original) p.text else p.translation.orEmpty()
    // The text is the model's; only where the cursor stands in it is kept here.
    val cursor = remember { PieceCursor(TextFieldValue(text)) }
    val value = cursor.value.copy(text = text)
    SideEffect { cursor.value = value }
    var writing by remember { mutableStateOf(false) }
    // The line being written stays in sight when the keyboard comes up and when the text gets longer.
    LaunchedEffect(writing && typing) {
        if (writing && typing) snapshotFlow { Triple(list.layoutInfo.viewportSize, cursor.value.selection.end, cursor.lines) }.collectLatest { cursor.requester.bringIntoView() }
    }
    BasicTextField(
        value,
        onValueChange = { new ->
            // Compose also calls this when only the cursor was moved.
            val changed = new.text != cursor.value.text
            cursor.value = new
            if (changed) onEdit(new.text)
        },
        Modifier.bringIntoViewResponder(cursor).bringIntoViewRequester(cursor.requester).onFocusChanged { writing = it.isFocused }
            .fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = (if (original) "Original" else "Translation") + where },
        // A page that the AI has still to read has no text to correct.
        readOnly = !enabled || p.picture,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onBackground, textDirection = direction),
        onTextLayout = { cursor.lines = it },
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { field ->
            if (text.isEmpty()) Text(
                if (if (original) p.picture else p.open) "Not ${if (original) "read" else "translated"} yet" else "No text",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            field()
        }
    )
}

/**
 * The cursor of a [PieceField], which can be far higher than the screen: when the list is to show
 * the field, it shows the line with the cursor, with room for one more line above and below.
 */
@OptIn(ExperimentalFoundationApi::class)
private class PieceCursor(value: TextFieldValue) : BringIntoViewResponder {
    var value by mutableStateOf(value)
    var lines by mutableStateOf<TextLayoutResult?>(null)
    val requester = BringIntoViewRequester()

    override fun calculateRectForParent(localRect: Rect): Rect {
        val l = lines ?: return localRect
        val line = l.getCursorRect(value.selection.end.coerceAtMost(l.layoutInput.text.length))
        return line.inflate(line.height)
    }

    override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
}

/** A question with its answers under each other, and Cancel. */
@Composable
private fun Choices(title: String, text: String, onDismiss: () -> Unit, answers: @Composable ChoiceScope.() -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = {
        Column(horizontalAlignment = Alignment.End) {
            ChoiceScope.answers()
            ChoiceScope.choice("Cancel", onDismiss)
        }
    }
)

private object ChoiceScope {
    @Composable
    fun choice(label: String, act: () -> Unit) = TextButton(onClick = act) { Text(label, textAlign = TextAlign.End) }
}
