package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.printjet.ai.AskModel
import app.printjet.ai.Attached
import app.printjet.ai.Claude
import app.printjet.ai.TooBig
import java.text.NumberFormat
import kotlin.math.roundToInt

/** The part of a document that is too big: some of its pages, or some of its text. It goes into a new chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AskPart(model: AskModel, big: TooBig) {
    val doc = big.doc
    val busy by model.opening.collectAsState()
    val message by model.message.collectAsState()
    var text by rememberSaveable { mutableStateOf(doc.isText) }
    val cancel = { model.leaveTooBig() }
    BackHandler(onBack = cancel)
    ToolScaffold("Choose a part", cancel, busy) {
        message?.let { Box(Modifier.centredColumn().padding(16.dp)) { MessageCard(it) { model.say(null) } } }
        if (!doc.isText) SingleChoiceSegmentedButtonRow(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 8.dp)) {
            listOf("Pages", "Text").forEachIndexed { i, label ->
                SegmentedButton(selected = text == (i == 1), onClick = { text = i == 1 }, shape = SegmentedButtonDefaults.itemShape(i, 2), enabled = !busy) { Text(label) }
            }
        }
        if (text) TextPart(model, doc, big.share, !busy) else PagePart(doc, big.share, !busy, model::usePages)
    }
}

/** How many pages the choice begins with: about as many as fit. */
internal fun likelyPages(pages: Int, bytes: Long, limit: Int): Int =
    minOf(pages.toLong(), limit.toLong(), if (bytes <= Claude.MAX_BYTES) Long.MAX_VALUE else pages * Claude.MAX_BYTES / bytes).toInt().coerceAtLeast(1)

/** How many pages of [doc] the AI takes at once; [share] of them if it refused the whole. */
internal fun pageLimit(doc: Attached, share: Double?): Int =
    minOf(if (doc.isPdf) Claude.MAX_PAGES else Claude.MAX_PICTURES, if (share == null) Int.MAX_VALUE else (doc.pages * share).toInt()).coerceAtLeast(1)

/** A tap outside the range stretches it to that page; one inside moves the nearer end there. Pages count from 1. */
internal fun moveRange(range: IntRange, page: Int): IntRange =
    if (page < range.first || (page <= range.last && page - range.first < range.last - page)) page..range.last else range.first..page

@Composable
private fun ColumnScope.PagePart(doc: Attached, share: Double?, enabled: Boolean, onUse: (Int, Int) -> Unit) {
    val pages = rememberAskPages(doc)
    val limit = pageLimit(doc, share)
    val sizes = remember(doc) { doc.files.map { it.file.length() } }
    // A little less where the AI refused it: some pages have more text than others.
    val fit = remember(doc) { likelyPages(doc.pages, sizes.sum(), if (share == null) limit else (limit * 0.9).toInt()) }
    // They count as in the whole document, of which this may be a part already.
    val all = doc.first until doc.first + doc.pages
    var from by rememberSaveable { mutableStateOf("${all.first}") }
    var to by rememberSaveable { mutableStateOf("${all.first + fit - 1}") }
    val range = from.toIntOrNull()?.let { a -> to.toIntOrNull()?.let { b -> a..b } }?.takeIf { it.first in all && it.last in it.first..all.last }
    Row(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val number: @Composable (String, String, (String) -> Unit) -> Unit = { label, value, set ->
            OutlinedTextField(
                value, { v -> set(v.filter(Char::isDigit).take(5)) }, Modifier.weight(1f), label = { Text(label) }, singleLine = true, enabled = enabled,
                isError = range == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
        }
        number("From page", from) { from = it }
        number("To page", to) { to = it }
    }
    LazyVerticalGrid(
        GridCells.Adaptive(96.dp), Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(all.toList()) { n ->
            val on = range != null && n in range
            val shape = RoundedCornerShape(8.dp)
            Column(
                Modifier.clip(shape).background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                    .clickable(enabled = enabled) { moveRange(range ?: n..n, n).let { from = "${it.first}"; to = "${it.last}" } }
                    .semantics(mergeDescendants = true) { selected = on; contentDescription = "Page $n" }
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                DocPage(pages, n - all.first, 300, null, Modifier.fillMaxWidth().border(0.5.dp, MaterialTheme.colorScheme.outlineVariant))
                Text(
                    "$n", Modifier.padding(top = 4.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge,
                    color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    val count = range?.count() ?: 0
    // Pictures have their own sizes; the pages of a PDF are only alike on the whole, so there it is a warning.
    val bytes = if (range == null) 0 else if (doc.isPdf) sizes.sum() / doc.pages * count else sizes.subList(range.first - all.first, range.last - all.first + 1).sum()
    val heavy = bytes > Claude.MAX_BYTES
    ToolFooter(
        if (range == null) "Pages ${all.first} to ${all.last}" else if (count == 1) "1 page" else "$count pages",
        if (heavy) "About ${bytes / MB} MB: up to ${Claude.MAX_BYTES / MB} at once" else "Up to $limit at once"
    ) {
        Button(onClick = { range?.let { onUse(it.first, it.last) } }, enabled = enabled && count in 1..limit && (doc.isPdf || !heavy)) { Text("Use") }
    }
}

@Composable
private fun ColumnScope.TextPart(model: AskModel, doc: Attached, share: Double?, enabled: Boolean) {
    val read by model.text.collectAsState()
    DisposableEffect(doc) {
        model.readText(doc)
        onDispose(model::stopReading)
    }
    val text = read.text
    if (text == null) {
        Text(read.problem ?: reading(read.done, read.of), Modifier.weight(1f).padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    // A PDF may be refused for its pictures, so only a text knows its share.
    val most = if (share == null || !doc.isText) Claude.MAX_TEXT else minOf(Claude.MAX_TEXT, (text.length * share).toInt().coerceAtLeast(1000))
    val first = remember(text) { TextPieces.firstWords(text) }
    var start by rememberSaveable(text.length) { mutableIntStateOf(first.first) }
    var end by rememberSaveable(text.length) { mutableIntStateOf(first.last + 1) }
    val number = remember { NumberFormat.getIntegerInstance() }
    Row(Modifier.centredColumn().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Drag the two ends, or tap where the part begins and ends.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = { TextPieces.fill(text, start, most).let { start = it.first; end = it.last + 1 } }, enabled = enabled) {
            Text(if (text.length <= most) "Select all" else "As much as fits")
        }
    }
    SelectText(text, start, end, enabled, Modifier.weight(1f).centredColumn()) { a, b -> start = a; end = b }
    val over = end - start > most
    ToolFooter(
        "${number.format(end - start)} characters", (if (over) "Too long: up to " else "Up to ") + number.format(most)
    ) {
        Button(onClick = { model.useText(text.substring(start, end)) }, enabled = enabled && !over && text.substring(start, minOf(end, start + 1000)).isNotBlank()) { Text("Use") }
    }
}

/** A long text cut into pieces for a list: whole lines, or some hundred letters of a longer one. */
internal class TextPieces(private val text: String) {
    /** Where each piece begins. */
    val starts: IntArray

    init {
        val found = ArrayList<Int>()
        var at = 0
        while (at < text.length) {
            found += at
            val line = text.indexOf('\n', at).let { if (it < 0) text.length else it + 1 }
            at = if (line - at <= LONGEST) line else (text.lastIndexOf(' ', at + LONGEST).takeIf { it > at } ?: (at + LONGEST - 1)) + 1
        }
        starts = found.toIntArray()
    }

    fun range(i: Int): IntRange = starts[i] until (starts.getOrNull(i + 1) ?: text.length)

    /** Without the line's end, which would show as an empty line. */
    fun shown(i: Int): String = range(i).let { text.substring(it.first, it.last + 1).trimEnd('\n') }

    fun at(offset: Int): Int = starts.binarySearch(offset).let { if (it >= 0) it else -it - 2 }.coerceIn(starts.indices)

    companion object {
        private const val LONGEST = 600

        /** What is selected to begin with: the first words, at least ten letters. */
        fun firstWords(text: String): IntRange {
            val from = text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            var to = minOf(from + 10, text.length)
            while (to < text.length && !text[to].isWhitespace()) to++
            return from until to
        }

        /** As much as [most] allows from [start], up to the end of a word; from the beginning if all of it fits. */
        fun fill(text: String, start: Int, most: Int): IntRange {
            if (text.length <= most) return text.indices
            if (text.length - start <= most) return start until text.length
            val word = (start + most downTo start + most - 200).firstOrNull { it > start && text[it].isWhitespace() }
            return start until (word ?: (start + most))
        }
    }
}

/** Where the letters are on the screen: only the pieces in view are laid out. */
@Stable
private class PlacedText(val pieces: TextPieces) {
    val layouts = mutableStateMapOf<Int, TextLayoutResult>()
}

/**
 * A text with a part of it selected, for texts too long for a text field: hundreds of pages. The
 * ends are dragged, also past the edge, where the text scrolls; a tap moves the nearer end.
 */
@Composable
private fun SelectText(text: String, start: Int, end: Int, enabled: Boolean, modifier: Modifier, onChange: (Int, Int) -> Unit) {
    val placed = remember(text) { PlacedText(TextPieces(text)) }
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val side = with(density) { SIDE.toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }

    /** The middle of the line at a letter, in this box; null if it isn't in view. */
    fun place(offset: Int): Pair<Offset, Float>? {
        val i = placed.pieces.at(offset)
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i } ?: return null
        val layout = placed.layouts[i] ?: return null
        val r = layout.getCursorRect((offset - placed.pieces.starts[i]).coerceIn(0, layout.layoutInput.text.length))
        val top = (item.offset - list.layoutInfo.viewportStartOffset).toFloat()
        return Offset(side + r.left, top + r.center.y) to r.height
    }

    fun letterAt(p: Offset): Int? {
        val y = p.y + list.layoutInfo.viewportStartOffset
        val items = list.layoutInfo.visibleItemsInfo
        val item = items.firstOrNull { y < it.offset + it.size } ?: items.lastOrNull() ?: return null
        val layout = placed.layouts[item.index] ?: return null
        return placed.pieces.starts[item.index] + layout.getOffsetForPosition(Offset(p.x - side, y - item.offset))
    }

    fun move(isStart: Boolean, to: Int) = if (isStart) onChange(to.coerceIn(0, end - 1), end) else onChange(start, to.coerceIn(start + 1, text.length))

    Box(modifier.onSizeChanged { size = it }) {
        val mark = SpanStyle(background = MaterialTheme.colorScheme.primaryContainer, color = MaterialTheme.colorScheme.onPrimaryContainer)
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
            itemsIndexed(placed.pieces.starts.toList()) { i, begin ->
                DisposableEffect(i) { onDispose { placed.layouts.remove(i) } }
                val shown = remember(i) { placed.pieces.shown(i) }
                val a = (start - begin).coerceIn(0, shown.length)
                val b = (end - begin).coerceIn(0, shown.length)
                val whole = placed.pieces.range(i)
                Text(
                    buildAnnotatedString { append(shown); if (b > a) addStyle(mark, a, b) },
                    Modifier.fillMaxWidth().padding(horizontal = SIDE)
                        .semantics {
                            selected = b > a
                            if (enabled) customActions = listOf(
                                CustomAccessibilityAction("Begin the part here") { onChange(whole.first, maxOf(end, whole.last + 1)); true },
                                CustomAccessibilityAction("End the part here") { onChange(minOf(start, whole.first), whole.last + 1); true }
                            )
                        }
                        .pointerInput(i, start, end, enabled) {
                            if (enabled) detectTapGestures { p ->
                                val layout = placed.layouts[i] ?: return@detectTapGestures
                                val word: TextRange = layout.getWordBoundary(layout.getOffsetForPosition(p))
                                val from = begin + word.start
                                val to = begin + word.end
                                if (from < start || (to <= end && from - start < end - to)) move(true, from) else move(false, to)
                            }
                        },
                    onTextLayout = { placed.layouts[i] = it }, style = MaterialTheme.typography.bodyLarge.asWritten
                )
            }
        }

        // The finger on an end, as the middle of the line it points at.
        var dragged by remember { mutableStateOf<Boolean?>(null) }
        var finger by remember { mutableStateOf(Offset.Zero) }
        val drag by rememberUpdatedState { delta: Offset ->
            finger += delta
            dragged?.let { isStart -> letterAt(finger)?.let { move(isStart, it) } }
        }
        val edge = with(density) { 40.dp.toPx() }
        LaunchedEffect(dragged) {
            while (dragged != null) {
                withFrameNanos {}
                val by = if (finger.y < edge) finger.y - edge else if (finger.y > size.height - edge) finger.y - (size.height - edge) else continue
                list.scrollBy(by.coerceIn(-edge, edge) / 2)
                drag(Offset.Zero)
            }
        }
        for (isStart in listOf(true, false)) {
            val held = dragged == isStart
            val at = place(if (isStart) start else end)
            val p = if (held) finger to (at?.second ?: 0f) else at ?: continue
            if (!held && (p.first.y < 0 || p.first.y > size.height)) continue
            val half = with(density) { HANDLE.toPx() / 2 }
            val now by rememberUpdatedState(p.first)
            Box(
                Modifier
                    .offset { IntOffset((p.first.x - half).roundToInt(), (p.first.y + p.second / 2 - half * 0.4f).roundToInt()) }
                    .size(HANDLE)
                    .clearAndSetSemantics { contentDescription = if (isStart) "Beginning of the part" else "End of the part" }
                    .pointerInput(isStart, enabled) {
                        if (enabled) detectDragGestures(
                            onDragStart = { finger = now; dragged = isStart },
                            onDragEnd = { dragged = null },
                            onDragCancel = { dragged = null }
                        ) { change, delta ->
                            change.consume()
                            drag(delta)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(20.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
            }
        }
    }
}

private const val MB = 1024L * 1024
private val SIDE = 24.dp
private val HANDLE = 48.dp
