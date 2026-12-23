package app.printjet.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.ai.Claude
import app.printjet.docscan.OcrScript
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.listen.ListenModel
import app.printjet.listen.Part
import app.printjet.listen.Player
import app.printjet.listen.Playing
import app.printjet.listen.Problem
import app.printjet.listen.Reading
import app.printjet.listen.Script
import app.printjet.listen.Sentence
import app.printjet.listen.Status
import app.printjet.listen.Work
import app.printjet.listen.code
import java.util.Locale
import kotlin.math.roundToInt

/**
 * For the screen of an open document: asks whether to listen to its full text or to a summary
 * by the AI, then opens the reader. Without AI in the build it opens at once.
 */
@Composable
fun rememberListen(host: ToolHost): (Uri) -> Unit {
    val model: ListenModel = viewModel()
    val context = LocalContext.current
    var asked by remember { mutableStateOf<Uri?>(null) }
    fun start(uri: Uri, part: Part) {
        asked = null
        closeHint(context, HINT)
        model.next = part
        host.open(Tool.LISTEN, listOf(uri))
    }
    asked?.let { uri ->
        PrintJetSheet({ asked = null }) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
                Text("Listen to", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
                Row2("Full text", leading = { IconBadge(Icons.AutoMirrored.Outlined.Article) }, onClick = { start(uri, Part.TEXT) })
                Row2("AI summary", "The text is sent to Anthropic", leading = { IconBadge(Icons.Outlined.AutoAwesome) }, onClick = { start(uri, Part.SUMMARY) })
            }
        }
    }
    return { uri -> if (Claude.available) asked = uri else start(uri, Part.TEXT) }
}

private const val HINT = "listen"

/**
 * Above the tools of an open document: that it can be listened to. Until it is closed or
 * [rememberListen] was used, and not on a document made or imported just now, which opens by itself.
 */
@Composable
fun ListenHint(doc: Doc, modifier: Modifier = Modifier) {
    val chosen = remember(doc.id) { System.currentTimeMillis() - doc.changed > 60_000 }
    // Looked up again when a tool over the document has gone: that may have been the reader.
    if (chosen && doc.kind in Tool.LISTEN.takes && !LocalCovered.current) {
        Hint(HINT, "Tap “Listen” in the row below, and the phone reads this document to you, also with the screen off.", modifier)
    }
}

/** Read aloud: a document read by the phone's voice. */
@Composable
fun ListenScreen(model: ListenModel, host: ToolHost) {
    val reading by model.reading.collectAsState()
    val now by model.player.now.collectAsState()
    val work by model.work.collectAsState()
    val message by model.message.collectAsState()
    val locked by model.locked.collectAsState()
    val empty by model.empty.collectAsState()
    var asPages by rememberSaveable { mutableStateOf(false) }
    var languages by remember { mutableStateOf(false) }
    val choose = rememberFilePicker(Tool.LISTEN.takes) { model.open(it) }
    val r = reading
    val hasPages = r?.hasText == true && r.paged

    // Opened without a file, it asks for one at once, as PdfFrame does.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked && reading == null && work == null && locked == null && message == null) choose()
        asked = true
    }

    ToolScaffold(
        if (r?.part == Part.SUMMARY) "AI summary" else r?.name ?: Tool.LISTEN.title, host.back, busy = work == Work.Opening,
        actions = {
            if (hasPages) IconButton(onClick = { asPages = !asPages }) {
                if (asPages) Icon(Icons.AutoMirrored.Outlined.Article, contentDescription = "Show the text")
                else Icon(Icons.Outlined.Description, contentDescription = "Show the pages")
            }
        }
    ) {
        if (r == null) {
            ToolBody(Modifier.weight(1f)) {
                message?.let { MessageCard(it) { model.say(null) } }
                if (work == null && locked == null) EmptyState(
                    Icons.AutoMirrored.Outlined.VolumeUp, "Listen to a document",
                    "The phone reads a PDF, a picture, a Word file or a text file to you, without the internet.", Modifier.fillMaxWidth()
                ) { Button(onClick = choose) { Text("Choose a file") } }
            }
        } else {
            // The bar below always stays whole; what is above the text scrolls where there is little room.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val most = maxHeight * 0.7f
                Column {
                    Column(
                        Modifier.heightIn(max = most).verticalScroll(rememberScrollState()).centredColumn().padding(horizontal = 16.dp).padding(bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        message?.let { MessageCard(it) { model.say(null) } }
                        now?.problem?.let { ProblemCard(it, now?.language, model.player::dismissProblem) }
                        if (Claude.available && r.script != null) {
                            Segments(listOf(Part.TEXT to "Full text", Part.SUMMARY to "AI summary"), r.part, Modifier.fillMaxWidth(), width = null, enabled = work == null || work == Work.Summarising, onSelect = model::choose)
                            if (r.part == Part.TEXT && r.summary == null) Hint("For a summary the text is sent to Anthropic.")
                        }
                        if (r.script != null) MoreLine(r, work, model)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val script = if (r.part == Part.SUMMARY) r.summary else r.script
                        when {
                            // Until there is a text, too: it is the document that was opened.
                            r.paged && (asPages || !r.hasText) -> key(r.file) { Pages(model, r, now) }
                            script != null -> Words(script, r, now) { model.player.seek(it); model.player.play() }
                            work == Work.Summarising -> Text(
                                "Writing a summary…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        }
                    }
                }
            }
            Controls(now, waiting = work != null && now == null, model, onLanguage = { languages = true })
        }
    }

    (work as? Work.Recognising)?.takeIf { r?.script == null }?.let { RecognisingSheet(it.percent, host.back) }
    if (empty) NothingToRead(r?.recognised == true, model::recogniseAs, host.back)
    if (languages && now != null) LanguageSheet(now!!, r?.recognised == true && work == null, { languages = false; model.speakIn(it) }, { languages = false; model.recogniseAs(it) }) { languages = false }
    locked?.let { UnlockDialog(it, work == null, "Cancel", model::unlock, host.back) }
}

/** What is still being got, with Cancel; or that only the beginning is read, and the way to the rest. */
@Composable
private fun MoreLine(r: Reading, work: Work?, model: ListenModel) {
    val busy = when (work) {
        is Work.Recognising -> "Recognising text: ${work.percent} %"
        Work.Opening -> "Getting the text"
        else -> null
    }
    if (busy == null && !r.more) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            busy ?: if (r.kind == Kind.PDF) "Pages 1 to ${r.pages.size} of ${r.pageCount}" else "The beginning of the text",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
        )
        if (busy != null) TextButton(onClick = model::cancelWork) { Text("Cancel") }
        else TextButton(onClick = model::readAll, enabled = work == null) { Text(if (r.kind == Kind.PDF) "Read all pages" else "Read all") }
    }
}

/** Why there is no voice, and the way to the phone's settings where that helps. */
@Composable
private fun ProblemCard(problem: Problem, language: Locale?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    MessageCard(
        when (problem) {
            Problem.NO_SPEECH -> "This phone has no speech service that works. Choose or install one in the phone's settings, then tap Play."
            Problem.NO_VOICE -> "This phone has no voice for ${language?.let(::nameOf) ?: "this language"} that works without the internet. Add one in the phone's settings, or choose another language."
            Problem.FAILED -> "The voice stopped. Tap Play to try again."
            Problem.OUT_OF_SIGHT -> "Android lets PrintJet begin to read only while it is on the screen. Tap Play."
            Problem.SOUND_IN_USE -> "A call or another app is using the sound. Tap Play when it is over."
        }, onDismiss
    )
    if (problem == Problem.NO_SPEECH || problem == Problem.NO_VOICE) TextButton(onClick = { openVoiceSettings(context) }) { Text("Open voice settings") }
}

/** Android has no public name for this page of its settings, but it has been the same for ever. */
private fun openVoiceSettings(context: Context) {
    runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
        .recoverCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
}

/** The text, the sentence that is read marked and kept in sight; a tap on a sentence goes there. */
@Composable
private fun Words(script: Script, r: Reading, now: Playing?, onPlace: (Int) -> Unit) {
    val list = rememberLazyListState()
    val sentence = now?.takeIf { it.script === script }?.let { script.sentences.getOrNull(script.sentenceAt(it.place)) }
    val layouts = remember(script) { mutableMapOf<Int, TextLayoutResult>() }
    // Whoever scrolls away, in whatever way, wants to look at something else.
    var follow by remember(script) { mutableStateOf(true) }
    var bySelf by remember { mutableStateOf(false) }
    LaunchedEffect(script) { snapshotFlow { list.isScrollInProgress && !bySelf }.collect { if (it) follow = false } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Folding or turning the phone breaks the lines anew: then the sentence is looked for again.
        LaunchedEffect(sentence, follow, maxWidth, maxHeight) {
            if (sentence == null || !follow) return@LaunchedEffect
            withFrameNanos { } // the new lines are laid out by then
            suspend fun self(scroll: suspend () -> Unit) {
                bySelf = true
                try {
                    scroll()
                } finally {
                    bySelf = false
                }
            }
            fun shown() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == sentence.paragraph }
            if (shown() == null) self { list.scrollToItem(sentence.paragraph) }
            val item = shown() ?: return@LaunchedEffect
            // The paragraph is the last thing in its item, under the page's number if it has one.
            val layout = layouts[sentence.paragraph] ?: return@LaunchedEffect
            val from = sentence.start - script.paragraphs[sentence.paragraph].first().start
            val text = item.offset + item.size - layout.size.height
            val top = text + layout.getLineTop(layout.getLineForOffset(from.coerceAtMost(layout.layoutInput.text.length)))
            val height = list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
            val bottom = text + layout.getLineBottom(layout.getLineForOffset((sentence.end - sentence.start + from).coerceAtMost(layout.layoutInput.text.length)))
            if (top < 0 || bottom > height * 0.8f) self { list.animateScrollBy(top - height * 0.2f) }
        }

        val side = sidePadding(maxWidth, min = 20.dp)
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 72.dp)) {
            itemsIndexed(script.paragraphs) { i, sentences ->
                val page = sentences[0].page
                val first = r.part == Part.TEXT && r.pages.size > 1 && (i == 0 || script.paragraphs[i - 1][0].page != page)
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    if (first) Text(
                        "Page ${page + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp)
                    )
                    Paragraph(script, sentences, sentence?.takeIf { it.paragraph == i }, { layouts[i] = it }) { follow = true; onPlace(it) }
                }
            }
        }
        if (!follow && sentence != null) ElevatedButton(onClick = { follow = true }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)) { Text("Back to where it reads") }
    }
}

@Composable
private fun Paragraph(script: Script, sentences: List<Sentence>, read: Sentence?, onLayout: (TextLayoutResult) -> Unit, onPlace: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val start = sentences.first().start
    val text = remember(script, sentences, read, cs) {
        buildAnnotatedString {
            val all = script.text.substring(start, sentences.last().end)
            if (read == null) append(all)
            else {
                append(all.substring(0, read.start - start))
                withStyle(SpanStyle(color = cs.onPrimaryContainer, background = cs.primaryContainer)) { append(all.substring(read.start - start, read.end - start)) }
                append(all.substring(read.end - start))
            }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val place by rememberUpdatedState(onPlace)
    Text(
        text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.5.em).asWritten, onTextLayout = { layout = it; onLayout(it) },
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(script, start, sentences) {
                detectTapGestures { at ->
                    // Beside the last word is still this paragraph.
                    layout?.let { l -> place(script.sentences[script.sentenceAt((start + l.getOffsetForPosition(at)).coerceAtMost(sentences.last().end - 1))].start) }
                }
            }
            // With a screen reader: from the beginning of the paragraph.
            .semantics { onClick("Read from here") { place(start); true } }
    )
}

/** The pages as they look; the one that is read comes into sight by itself. Two fingers or a double tap enlarge them. */
@Composable
private fun Pages(model: ListenModel, r: Reading, now: Playing?) {
    if (r.kind == Kind.PICTURE) {
        val picture by produceState<ImageBitmap?>(null, r.file) { onMain { value = model.picture(0)?.asImageBitmap() } }
        picture?.let { ZoomPicture(it, r.name) }
        return
    }
    val grid = rememberLazyGridState(r.start)
    var level by remember { mutableFloatStateOf(1f) }
    // How far the enlarged pages are moved to the left, in pixels.
    var left by remember { mutableFloatStateOf(0f) }
    val page = now?.takeIf { it.script === r.script }?.let { it.script.sentences.getOrNull(it.script.sentenceAt(it.place)) }?.page
    // Not under the fingers of somebody who looks at something closely.
    LaunchedEffect(page) { if (page != null && level == 1f) grid.animateScrollToItem(page) }
    val large by remember { derivedStateOf { level > 1.3f } }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val width = constraints.maxWidth
        val top = with(LocalDensity.current) { 16.dp.toPx() }
        fun enlarge(factor: Float, at: Offset, pan: Offset = Offset.Zero) {
            val to = (level * factor).coerceIn(1f, 5f)
            val by = to / level
            level = to
            left = ((left + at.x) * by - at.x - pan.x).coerceIn(0f, width * (to - 1))
            // What is under the fingers stays there: the first page in sight grows from its upper edge.
            val down = (grid.firstVisibleItemScrollOffset + at.y - top) * by - (at.y - top) - pan.y
            grid.requestScrollToItem(grid.firstVisibleItemIndex, down.roundToInt().coerceAtLeast(0))
            if (down < 0) grid.dispatchRawDelta(down)
        }
        LaunchedEffect(width) { left = left.coerceIn(0f, width * (level - 1)) }
        // Two beside each other on an unfolded phone lying down, else one as wide as the window.
        val columns = if (maxWidth >= 844.dp) 2 else 1
        LazyVerticalGrid(
            GridCells.Fixed(columns),
            Modifier
                .fillMaxSize()
                .pointerInput(width) { pinch(::enlarge) }
                .pointerInput(width) { detectTapGestures(onDoubleTap = { if (level > 1f) enlarge(1 / level, it) else enlarge(2.5f, it) }) }
                .draggable(rememberDraggableState { left = (left - it).coerceIn(0f, width * (level - 1)) }, Orientation.Horizontal, enabled = level > 1f)
                .wrapContentWidth(Alignment.Start, unbounded = true)
                .offset { IntOffset(-left.roundToInt(), 0) }
                .width(maxWidth * level),
            grid, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(r.pageCount) { n ->
                val picture by produceState<Pair<Boolean, ImageBitmap?>>(false to null, r.file, n, large) {
                    onMain { model.picture(n, large)?.let { value = true to it.asImageBitmap() } ?: run { value = true to value.second } }
                }
                val (done, bitmap) = picture
                Surface(Modifier.fillMaxWidth().aspectRatio(bitmap?.let { it.width.toFloat() / it.height } ?: 0.707f), shadowElevation = 1.dp) {
                    if (bitmap != null) Image(bitmap, contentDescription = "Page ${n + 1}", contentScale = ContentScale.Fit)
                    else Box(contentAlignment = Alignment.Center) { if (done) Text("This page can't be shown.", style = MaterialTheme.typography.bodyMedium) else CircularProgressIndicator() }
                }
            }
        }
    }
}

/** Two fingers, before the list under them scrolls; one is left for the list. */
private suspend fun PointerInputScope.pinch(onMove: (factor: Float, center: Offset, pan: Offset) -> Unit) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.changes.count { it.pressed } > 1) {
            val center = event.calculateCentroid(useCurrent = false)
            if (center.isSpecified) onMove(event.calculateZoom(), center, event.calculatePan())
            event.changes.forEach { it.consume() }
        }
    } while (event.changes.any { it.pressed })
}

/** Minutes and seconds, never hours: 75:00. */
internal fun clock(seconds: Float): String = seconds.toInt().coerceAtLeast(0).let { "%02d:%02d".format(Locale.ROOT, it / 60, it % 60) }

/** "1×", "0.75×" */
private fun nameOf(speed: Float) = "${if (speed % 1f == 0f) "${speed.toInt()}" else "$speed"}×"

private fun nameOf(language: Locale): String {
    // Voices of some phones have their codes in three letters, for which Android has no names.
    val short = Locale.getISOLanguages().firstOrNull { Locale(it).code == language.code } ?: language.language
    val country = Locale.getISOCountries().firstOrNull { it == language.country || Locale("", it).code3 == language.country }.orEmpty()
    return Locale(short, country).getDisplayName(Locale.UK).ifEmpty { language.toLanguageTag() }
}

private val Locale.code3: String get() = runCatching { isO3Country }.getOrDefault("")

/** Where it is, and the buttons. */
@Composable
private fun Controls(now: Playing?, waiting: Boolean, model: ListenModel, onLanguage: () -> Unit) {
    val player = model.player
    var dragged by remember { mutableStateOf<Float?>(null) }
    val total = now?.total ?: 0f
    val at = dragged ?: now?.elapsed ?: 0f
    // A phone lying down: the times beside the slider leave room for a line more of the text.
    val low = LocalConfiguration.current.screenHeightDp < 480
    @Composable
    fun Time(seconds: Float?) = Text(seconds?.let(::clock).orEmpty(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars), horizontalAlignment = Alignment.CenterHorizontally) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.centredColumn().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (low) Time(at)
                    Slider(
                        value = at.coerceIn(0f, maxOf(total, 0.1f)), onValueChange = { dragged = it }, valueRange = 0f..maxOf(total, 0.1f), enabled = now != null,
                        onValueChangeFinished = { dragged?.let(player::seekTo); dragged = null },
                        modifier = Modifier.weight(1f).semantics { contentDescription = "Position"; stateDescription = "${clock(at)} of about ${clock(total)}" }
                    )
                    if (low) Time(now?.total)
                }
                if (!low) Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Time(at)
                    Time(now?.total)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Speed(now?.speed, player)
                    IconButton(onClick = { player.skip(-10) }, enabled = now != null) { Icon(Icons.Outlined.Replay10, contentDescription = "Back 10 seconds", Modifier.size(28.dp)) }
                    val prepares = waiting || now?.status == Status.PREPARING
                    FilledIconButton(onClick = model::playOrPause, modifier = Modifier.size(if (low) 56.dp else 70.dp)) {
                        when {
                            prepares -> CircularProgressIndicator(Modifier.size(32.dp).semantics { contentDescription = "Getting ready" }, color = MaterialTheme.colorScheme.onPrimary)
                            now?.status == Status.PLAYING -> Icon(Icons.Filled.Pause, contentDescription = "Pause", Modifier.size(36.dp))
                            else -> Icon(Icons.Filled.PlayArrow, contentDescription = "Play", Modifier.size(36.dp))
                        }
                    }
                    IconButton(onClick = { player.skip(10) }, enabled = now != null) { Icon(Icons.Outlined.Forward10, contentDescription = "Forward 10 seconds", Modifier.size(28.dp)) }
                    Box(Modifier.widthIn(min = 64.dp), contentAlignment = Alignment.Center) {
                        IconButton(onClick = onLanguage, enabled = now != null) {
                            Icon(Icons.Outlined.Language, contentDescription = "Language" + now?.let { ": ${nameOf(it.language)}" }.orEmpty())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Speed(speed: Float?, player: Player) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.widthIn(min = 64.dp), contentAlignment = Alignment.Center) {
        TextButton(onClick = { open = true }, enabled = speed != null, contentPadding = PaddingValues(horizontal = 4.dp), modifier = Modifier.semantics { contentDescription = "Speed"; stateDescription = nameOf(speed ?: 1f) }) {
            Text(nameOf(speed ?: 1f), maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (s in Player.SPEEDS) DropdownMenuItem(
                text = { Text(nameOf(s)) }, onClick = { open = false; player.speed(s) },
                trailingIcon = { if (s == speed) Icon(Icons.Outlined.Check, contentDescription = "Chosen") }
            )
        }
    }
}

/** Shown before there is any text; leaving it leaves the reader. */
@Composable
private fun RecognisingSheet(percent: Int, onDismiss: () -> Unit) = PrintJetSheet(onDismiss) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Recognising text: $percent %", style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth())
        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
    }
}

@Composable
private fun NothingToRead(recognised: Boolean, onScript: (OcrScript) -> Unit, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text("No text found") },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("There is nothing in this document that can be read aloud." + if (recognised) " If it is in another writing, choose it here:" else "")
            if (recognised) Writings(onScript)
        }
    },
    confirmButton = { TextButton(onClick = onClose) { Text("Close") } }
)

@Composable
private fun Writings(onScript: (OcrScript) -> Unit) {
    val context = LocalContext.current
    // None while the writing is found out page by page. The chosen one can be tapped as well: it may have failed.
    val chosen = remember { OcrScript.wanted(context) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OcrScript.entries.forEach { FilterChip(selected = it == chosen, onClick = { onScript(it) }, label = { Text(it.label) }) }
    }
}

/** Another language for the voice; for a scan also another writing to look for. */
@Composable
private fun LanguageSheet(now: Playing, recognised: Boolean, onLanguage: (Locale) -> Unit, onScript: (OcrScript) -> Unit, onDismiss: () -> Unit) = PrintJetSheet(onDismiss) {
    val context = LocalContext.current
    val all = remember(now.languages) { now.languages.map { it to nameOf(it) }.sortedBy { it.second } }
    val exact = all.any { it.first == now.language }
    LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
        item {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                Text("Language", style = MaterialTheme.typography.titleLarge)
                Text("Now: ${nameOf(now.language)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (recognised) {
                    SectionHeader("Writing in the scan")
                    Writings(onScript)
                }
                SectionHeader("Voices on this phone")
                if (all.isEmpty()) Text("They show once the voice has started.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        items(all.size) { i ->
            val (language, name) = all[i]
            val on = if (exact) language == now.language else language.code == now.language.code && all.indexOfFirst { it.first.code == now.language.code } == i
            Row(
                Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton) { onLanguage(language) }.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (on) Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        item { TextButton(onClick = { openVoiceSettings(context) }, modifier = Modifier.padding(horizontal = 4.dp)) { Text("More voices, in the phone's settings") } }
    }
}
