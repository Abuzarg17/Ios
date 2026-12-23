package app.printjet.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.TextSnippet
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.printjet.ai.Claude
import app.printjet.camera.CameraMode
import app.printjet.files.AutoFolder
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.text.Reading
import app.printjet.text.TextFormat
import app.printjet.text.TextModel
import app.printjet.text.TextSource
import app.printjet.text.TextWork
import app.printjet.text.joined

/** Get text: the text of a photo or a PDF, and the details in it. */
@Composable
fun TextScreen(model: TextModel, host: ToolHost) {
    val work by model.work.collectAsState()
    val reading by model.reading.collectAsState()
    val busy by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val languages by model.languages.collectAsState()
    val converted by model.converted.collectAsState()
    val locked by model.locked.collectAsState()
    var choosing by rememberSaveable { mutableStateOf(false) }
    // What to do once the user agrees to lose the corrections.
    var losing by remember { mutableStateOf<Losing?>(null) }

    AskNotifications(reading)
    val w = work
    val done = converted
    // Kept while a page of it is read again.
    var page by rememberSaveable(w?.from?.toString(), w?.name) { mutableIntStateOf(w?.first ?: 0) }
    when {
        choosing -> TextLanguages(languages, onBack = { choosing = false }, onChoose = {
            choosing = false
            if (it != languages && model.corrected(model.pictures())) losing = Losing("Read again?", "The text is read in the new language. Your corrections are lost.", "Read again") { model.choose(it) } else model.choose(it)
        })
        w == null -> Start(model, host, busy, message, languages.label()) { choosing = true }
        reading != null -> ReadingPanel(reading!!, host, model)
        done != null -> ConvertedScreen(model, done, host, busy, message)
        else -> Editor(model, w, page, { page = it }, host, busy, message, languages.label(), onLanguages = { choosing = true }, onLose = { losing = it })
    }

    losing?.let { l -> Question(l.title, l.text, l.yes, l.no, onNo = { losing = null }) { losing = null; l.act() } }
    Questions(model)
    locked?.let { UnlockDialog(it, busy == null, "Cancel", model::unlock, model::skipLocked) }
}

private class Losing(val title: String, val text: String, val yes: String, val no: String = "Cancel", val act: () -> Unit)

/** Android 13+: once, when the first document that takes long is read, for its progress outside PrintJet. The reading doesn't wait. */
@Composable
private fun AskNotifications(reading: Reading?) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val long = reading?.isLong == true
    LaunchedEffect(long) {
        val prefs = context.getSharedPreferences("printjet-text", 0)
        if (!long || Build.VERSION.SDK_INT < 33 || prefs.getBoolean("notify", false)) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return@LaunchedEffect
        prefs.edit().putBoolean("notify", true).apply()
        ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
private fun Start(model: TextModel, host: ToolHost, busy: String?, message: String?, language: String, onLanguages: () -> Unit) {
    val choose = rememberFilePicker(setOf(Kind.PDF, Kind.PICTURE)) { model.open(it) }
    val camera = rememberPictures(model::say, mode = CameraMode.PAPER) { model.openPhotos(it) }
    val pictures = rememberPictures(model::say, limit = 50) { files -> model.open(files.map(Uri::fromFile)) }
    ToolScaffold("Get text", host.back, busy != null) {
        ToolBody(Modifier.weight(1f)) {
            message?.let { MessageCard(it) { model.say(null) } }
            EmptyState(Icons.Outlined.TextSnippet, busy?.let { "$it…" } ?: "Get the text of a photo or PDF", "Correct it next to the page, copy it, or save it.", Modifier.fillMaxWidth()) {
                Column(Modifier.widthIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val m = Modifier.fillMaxWidth()
                    Button(onClick = camera.camera, m, enabled = busy == null) { Text("Take a photo") }
                    OutlinedButton(onClick = choose, m, enabled = busy == null) { Text("Choose a file") }
                    OutlinedButton(onClick = pictures.gallery, m, enabled = busy == null) { Text("From the gallery") }
                    TextButton(onClick = onLanguages, m, enabled = busy == null) { Text("Language: $language") }
                }
            }
        }
    }
}

/** While pages are read. Back stops it, too; what is read stays. */
@Composable
private fun ColumnScope.Progress(title: String, percent: Int?, note: String?, onStop: () -> Unit) = Column(
    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).centredColumn().navigationBarsPadding().padding(32.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally
) {
    Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
        LinearProgressIndicator(progress = { percent / 100f }, Modifier.fillMaxWidth())
        Text("$percent %", style = MaterialTheme.typography.bodyMedium)
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    OutlinedButton(onClick = onStop) { Text("Stop") }
}

@Composable
private fun ReadingPanel(r: Reading, host: ToolHost, model: TextModel) {
    fun stop() {
        model.stop()
        // Nothing to show and nothing to lose: Back leaves.
        if (model.pages.value.all { it == null } && model.loses() == null) host.back()
    }
    BackHandler(onBack = ::stop)
    ToolScaffold("Get text", ::stop) {
        Progress(
            "Reading page ${r.page} of ${r.pages}", if (r.of > 1) r.percent else null,
            if (r.ai) "Claude is reading. This can take a minute for each page." else if (r.of > 1) "You can use other apps in the meantime." else null
        ) { model.stop() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(model: TextModel, work: TextWork, page: Int, onPage: (Int) -> Unit, host: ToolHost, doing: String?, message: String?, language: String, onLanguages: () -> Unit, onLose: (Losing) -> Unit) {
    val context = LocalContext.current
    val pages = model.shown
    val details by model.details.collectAsState()
    val names by model.names.collectAsState()
    val changed by model.changed.collectAsState()
    val canUndo by model.canUndo.collectAsState()
    val canRedo by model.canRedo.collectAsState()
    val showPage by model.showPage.collectAsState()
    var chosen by rememberSaveable { mutableStateOf(TextFormat.PAGES) }
    val format = chosen.takeIf { it in formats(work) } ?: TextFormat.PDF
    var saving by rememberSaveable { mutableStateOf(false) }
    var looking by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf(false) }
    val n = page.coerceAtMost(pages.size - 1)
    val now = pages.getOrNull(n)
    val some = pages.any { !it?.text.isNullOrBlank() }

    val output = rememberOutput(
        host, model::say, names = { listOf(model.fileName(format)) }, from = work.files, auto = AutoFolder.CONVERTED, side = { model.side },
        mark = { if (format == TextFormat.PAGES && model.doc()?.signed == true) it.copy(signed = true) else it }, canReplace = format == TextFormat.PAGES, place = work.from, version = work.version, secret = work.typed, onSaved = model::saved, onReplaced = model::replaced
    ) { model.make(format) }
    val busy = doing ?: if (output.working) "Saving" else null
    val free = busy == null

    /** Back and the arrow: end what is going on, or leave. */
    fun leave() {
        val lost = model.loses()
        if (!free) model.stop() else if (lost != null) onLose(Losing("Leave without saving?", lost, "Leave", "Stay", host.back)) else host.back()
    }
    BackHandler(onBack = ::leave)

    /** Asks before [which] pages are read again, if that loses corrections or takes long. */
    fun again(which: List<Int>, title: String, always: Boolean, act: () -> Unit) {
        val lost = model.corrected(which)
        if (!always && !lost) return act()
        val what = if (which.size > 1) "${which.size} pages are read again." else if (pages.size > 1) "Page ${which[0] + 1} is read again." else "The page is read again."
        onLose(Losing(title, what + if (lost) " Your corrections there are lost." else "", "Read again", act = act))
    }
    fun readWithAi(which: List<Int>) = again(which, "Read with Claude?", always = false) { model.wantAi(which) }

    Column(Modifier.fillMaxSize().imePadding()) {
        ToolScaffold("Get text", ::leave, !free, actions = {
            // To the page that changes: on another one, nobody would see what happened.
            IconButton(onClick = { model.undo()?.let(onPage) }, enabled = canUndo && free) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
            IconButton(onClick = { model.redo()?.let(onPage) }, enabled = canRedo && free) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
            IconButton(onClick = { menu = true }, enabled = free) { Icon(Icons.Outlined.MoreVert, contentDescription = "More") }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                fun act(what: () -> Unit) { menu = false; what() }
                if (pages.size > 1) DropdownMenuItem(text = { Text("Copy this page") }, enabled = !now?.text.isNullOrBlank(), onClick = { act { copyText(context, now!!.text)?.let(model::say) } })
                val pictures = model.pictures()
                // The AI asks a question of its own.
                DropdownMenuItem(text = { Text("Read again") }, enabled = pictures.isNotEmpty(), onClick = {
                    act { again(pictures, "Read again?", always = !model.languages.value.needsAi, model::readAgain) }
                })
                if (Claude.available) {
                    if (pages.size > 1) DropdownMenuItem(text = { Text("Read this page with Claude") }, onClick = { act { readWithAi(listOf(n)) } })
                    DropdownMenuItem(text = { Text(if (pages.size > 1) "Read all pages with Claude" else "Read with Claude") }, onClick = { act { readWithAi(pages.indices.toList()) } })
                }
                if (model.canType()) DropdownMenuItem(text = { Text("Type the handwriting") }, onClick = { act(model::wantTyped) })
            }
        }) {
            if (busy?.startsWith("Converting") == true) {
                Progress(busy, null, "The text stays as it is if you stop.") { model.stop() }
                return@ToolScaffold
            }
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = onLanguages, enabled = free, label = { Text(language) }, leadingIcon = { Icon(Icons.Outlined.Language, contentDescription = "Language") })
                FilledTonalIconToggleButton(showPage, onCheckedChange = model::setShowPage) { Icon(Icons.Outlined.Image, contentDescription = "Show the page") }
                // Names can only be looked for in here, so with the AI it opens for any text.
                IconButton(onClick = { looking = true }, enabled = details.isNotEmpty() || (Claude.available && some)) { Icon(Icons.Outlined.ManageSearch, contentDescription = "Details in the text") }
                if (pages.size > 1) PageSwitch(n, pages.size, onPage)
            }
            // Not in the list: it would be out of sight after scrolling. While Details is open, it says it there.
            message?.takeUnless { looking }?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp)) { MessageCard(it) { model.say(null) } } }
            TextEditor(n, now, showPage, { model.picture(work.file, n) }, Modifier.weight(1f), model::say, { what, by -> model.edit(n, what, by) }) {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (now == null) Hint("This page isn't read yet.", "Read the rest", model::readRest)
                    else if (now.pictureRead == false && !model.corrected(listOf(n))) Hint("The picture on this page isn't read yet.", "Read the rest", model::readRest)
                    else if (now.text.isBlank()) Hint("There is no text on this page.", null) {}
                    else if (Claude.available && now.source == TextSource.PHONE && now.sure < HARD) Hint("This page was hard to read. Claude may read it better, also handwriting.", "Read with Claude") { readWithAi(listOf(n)) }
                }
            }
            // The keyboard needs the room.
            if (WindowInsets.ime.getBottom(LocalDensity.current) == 0) ToolFooter(busy?.let { "$it…" } ?: work.name, if (changed) "Corrected, not saved" else null) {
                OutlinedButton(onClick = { copyText(context, pages.joined())?.let(model::say) }, enabled = some && free) { Text("Copy") }
                Button(onClick = { saving = true }, enabled = some && free) { Text("Save") }
            }
        }
    }

    if (saving) TextSaveSheet(work, format, output, model.fixed(), { chosen = it }, onReplace = { if (!output.isStale && (work.typed || model.lost() != null)) replacing = true else output.replace() }) { saving = false }
    if (replacing) Question("Replace the document?", listOfNotNull(if (work.typed) "$NO_PASSWORD Anyone who gets the file can open it." else null, model.lost()).joinToString(" "), "Replace", "Cancel", { replacing = false }) { replacing = false; output.replace() }
    if (looking) TextDetails(names.orEmpty() + details, busy, message ?: if (names?.isEmpty() == true) "No names were found." else null, if (Claude.available && names == null) model::findNames else null) { looking = false; model.say(null) }
}

/** Below this the phone's reader mostly guessed, as with handwriting. */
private const val HARD = 0.5f

@Composable
private fun Hint(text: String, action: String?, onAction: () -> Unit) = Panel(Modifier.padding(vertical = 8.dp)) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        if (action != null) OutlinedButton(onClick = onAction) { Text(action) }
    }
}

/** What the reading itself has to ask. */
@Composable
private fun Questions(model: TextModel) {
    val ai by model.askAi.collectAsState()
    val typed by model.askTyped.collectAsState()
    val offer by model.offer.collectAsState()
    ai?.let { which ->
        Question(
            if (which.size == 1) "Send this page to Anthropic?" else "Send ${which.size} pages to Anthropic?",
            "Claude also reads handwriting and languages that the phone can't. Pictures of the pages go to Anthropic over the internet and are read there.", "Send", "Cancel", { model.answerAi(false) }
        ) { model.answerAi(true) }
    }
    if (typed) Question(
        "Type the handwriting?", "PrintJet can replace the handwriting on the pages with typed letters. Tables stay as they are. You see the result before anything is saved.",
        "Convert", "Keep as it is", { model.answerTyped(false) }
    ) { model.answerTyped(true) }
    else if (offer) Question(
        "Read new documents by themselves?", "PrintJet can read the text of your documents in the background, on this phone, so that you find them by what is in them. You can change this in Settings.",
        "Turn on", "Not now", { model.answerOffer(false) }
    ) { model.answerOffer(true) }
}

@Composable
private fun Question(title: String, text: String, yes: String, no: String, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onNo,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onYes) { Text(yes) } },
    dismissButton = { TextButton(onClick = onNo) { Text(no) } }
)
