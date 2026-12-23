package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.printjet.files.Doc
import app.printjet.files.DocSort
import app.printjet.files.FilesList
import app.printjet.files.Library
import kotlin.math.abs

/** Where something that is dragged would land. */
sealed interface Drop {
    /** On a folder, the Safe or a document. */
    data class On(val id: String) : Drop

    /** Beside a document or folder, in the user's own order. */
    data class Beside(val id: String, val after: Boolean) : Drop
}

/** The Safe or the bin, before everything else in the list; [id] is what it opens. */
class Place(val id: String, val name: String, val detail: String, val icon: ImageVector, val onOpen: () -> Unit, val menu: (@Composable () -> Unit)? = null)

/**
 * Columns of the grid in a window, or the part beside the tabs, that is [width] dp wide: a tile takes 105 dp, or 80 on a very narrow one,
 * and 150 where the text is [large], so that names don't break in the middle of a word.
 */
fun gridColumns(width: Int, large: Boolean = false): Int =
    (if (large) width / 150 else (width / 105).let { if (it < 3) width / 80 else it }).coerceAtLeast(1)

/** Where [doc] goes in [docs] when it is dropped beside another: the ids in their new order. */
fun arranged(docs: List<Doc>, doc: Doc, beside: Drop.Beside): List<String> {
    val others = docs.map { it.id } - doc.id
    val at = others.indexOf(beside.id).takeIf { it >= 0 } ?: return docs.map { it.id }
    return others.toMutableList().apply { add(if (beside.after) at + 1 else at, doc.id) }
}

/**
 * What is marked after a finger went from the first item to another: a run of items, marked or
 * unmarked as the first one was changed. [before] is what was marked when it started.
 */
fun run(ids: List<String>, before: Set<String>, from: String, to: String, on: Boolean): Set<String> {
    val a = ids.indexOf(from)
    val b = ids.indexOf(to)
    if (a < 0 || b < 0) return before
    val between = ids.subList(minOf(a, b), maxOf(a, b) + 1).toSet()
    return if (on) before + between else before - between
}

/**
 * A folder's contents, as tiles or as rows. A long press starts selecting. A drag after it moves
 * or arranges, or marks a run where nothing can be moved; while selecting, a finger moved sideways
 * marks a run.
 */
@Composable
fun FilesGrid(
    list: FilesList, places: List<Place>, grid: Boolean, state: LazyGridState, library: Library,
    selected: Set<String>?, onSelect: (Set<String>?) -> Unit, onDrop: (List<Doc>, Drop) -> Unit,
    padding: PaddingValues, modifier: Modifier = Modifier,
    /** Below [places] when nothing is listed. */
    nothing: @Composable () -> Unit = {},
    look: (Doc, marked: Boolean?, target: Boolean) -> DocLook
) {
    val items = list.items
    val canDrag = !list.isMixed && !list.inBin
    val canArrange = canDrag && list.sort == DocSort.CUSTOM
    var finger by remember { mutableStateOf<Offset?>(null) }
    var lifted by remember { mutableStateOf<List<Doc>>(emptyList()) }
    val latest by rememberUpdatedState(Triple(list, selected, canDrag))
    val latestGrid by rememberUpdatedState(grid)
    val latestArrange by rememberUpdatedState(canArrange)
    val latestSelect by rememberUpdatedState(onSelect)
    val latestDrop by rememberUpdatedState(onDrop)
    val haptic = LocalHapticFeedback.current

    val gap = with(LocalDensity.current) { GAP.toPx() }

    // The finger's place against the items: they start below the grid's own padding.
    fun at(p: Offset): LazyGridItemInfo? = state.layoutInfo.run {
        val y = p.y + viewportStartOffset
        visibleItemsInfo.firstOrNull { p.x.toInt() in it.offset.x until it.offset.x + it.size.width && y.toInt() in it.offset.y until it.offset.y + it.size.height }
    }

    /** The item at [p], or the one beside the gap that [p] is in. */
    fun near(p: Offset): LazyGridItemInfo? = at(p) ?: state.layoutInfo.run {
        fun away(i: LazyGridItemInfo): Float {
            val x = p.x.coerceIn(i.offset.x.toFloat(), (i.offset.x + i.size.width).toFloat())
            val y = (p.y + viewportStartOffset).coerceIn(i.offset.y.toFloat(), (i.offset.y + i.size.height).toFloat())
            return (Offset(x, y) - Offset(p.x, p.y + viewportStartOffset)).getDistance()
        }
        visibleItemsInfo.minByOrNull(::away)?.takeIf { away(it) <= gap }
    }

    /** The last item, if [p] is right of it or below it. */
    fun past(p: Offset): LazyGridItemInfo? = state.layoutInfo.run {
        val y = p.y + viewportStartOffset
        visibleItemsInfo.lastOrNull()?.takeIf { it.index == totalItemsCount - 1 && (y > it.offset.y + it.size.height || y > it.offset.y && p.x > it.offset.x + it.size.width) }
    }

    /**
     * Up to which document or folder a finger at [p] marks: the one under it, the last one when it
     * is past that, and the first one when it is above the list or over the Safe or the bin. Where
     * the list goes on beyond its edge, a finger outside counts as at the edge: it marks as the list moves.
     */
    fun upTo(p: Offset): String? = state.layoutInfo.run {
        val docs = latest.first.items
        val edge = Offset(p.x.coerceAtMost(viewportSize.width - 1f).coerceAtLeast(0f), p.y.coerceAtMost(viewportSize.height - 1f).coerceAtLeast(0f))
        val under = at(edge)
        val top = visibleItemsInfo.firstOrNull()?.takeIf { it.index == 0 }?.offset?.y
        when {
            docs.isEmpty() -> null
            top != null && p.y + viewportStartOffset < top -> docs.first().id
            under != null -> if (under.index >= totalItemsCount - docs.size) under.key as String else docs.first().id
            past(edge) != null -> docs.last().id
            else -> null
        }
    }

    fun drop(p: Offset): Drop? {
        val (now) = latest
        val arrange = latestArrange && lifted.size == 1
        val ids = lifted.map { it.id }
        // Past the last one: to the end.
        val info = near(p) ?: return past(p)?.takeIf { arrange && now.items.isNotEmpty() && it.key != ids.single() }?.let { Drop.Beside(it.key as String, after = true) }
        val id = info.key as String
        if (id in ids) return null
        val doc = now.items.firstOrNull { it.id == id } ?: return if (id == Library.SAFE) Drop.On(id) else null
        // Tiles stand side by side, rows one below the other.
        val along = if (latestGrid) (p.x - info.offset.x) / info.size.width else (p.y + state.layoutInfo.viewportStartOffset - info.offset.y) / info.size.height
        val edge = if (latestGrid) EDGE else ROW_EDGE
        val takes = doc.isFolder || lifted.none { it.isFolder }
        return when {
            arrange && (along < edge || along > 1 - edge || !takes) -> Drop.Beside(id, along > 0.5f)
            takes -> Drop.On(id)
            else -> null
        }
    }

    val target by remember { derivedStateOf { finger?.takeIf { lifted.isNotEmpty() }?.let(::drop) } }
    var marking by remember { mutableStateOf<((String) -> Unit)?>(null) }

    // Near the top or bottom edge the list moves on under the finger.
    val rim = with(LocalDensity.current) { 64.dp.toPx() }
    val speed by remember(rim) {
        derivedStateOf {
            val y = finger?.y ?: return@derivedStateOf 0f
            val height = state.layoutInfo.viewportSize.height
            if (y < rim) -(rim - y) / 6 else if (y > height - rim) (y - height + rim) / 6 else 0f
        }
    }
    LaunchedEffect(speed != 0f) {
        while (speed != 0f) {
            withFrameNanos {}
            if (state.scrollBy(speed) == 0f) break
            finger?.let { p -> marking?.let { mark -> upTo(p)?.let(mark) } }
        }
    }

    StayAtStart(places.firstOrNull()?.id ?: items.firstOrNull()?.id, { !state.canScrollBackward }) { state.requestScrollToItem(0) }

    BoxWithConstraints(modifier) {
        val columns = if (grid) gridColumns(maxWidth.value.toInt(), isTextLarge()) else 1
        val line = MaterialTheme.colorScheme.primary
        LazyVerticalGrid(
            GridCells.Fixed(columns),
            Modifier
                .fillMaxSize()
                .padding(horizontal = if (grid) 12.dp else sidePadding(maxWidth, min = 12.dp))
                .drawWithContent {
                    drawContent()
                    (target as? Drop.Beside)?.let { t ->
                        val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == t.id } ?: return@let
                        val top = (info.offset.y - state.layoutInfo.viewportStartOffset).toFloat()
                        val thick = 3.dp.toPx()
                        if (grid) drawRoundRect(line, Offset(if (t.after) info.offset.x + info.size.width + 1.dp.toPx() else info.offset.x - 4.dp.toPx(), top), Size(thick, info.size.height.toFloat()), CornerRadius(thick))
                        else drawRoundRect(line, Offset(info.offset.x.toFloat(), (if (t.after) top + info.size.height else top) - thick / 2), Size(info.size.width.toFloat(), thick), CornerRadius(thick))
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // A finger that stops a list on the move means nothing under it.
                        if (state.isScrollInProgress) return@awaitEachGesture
                        val start = (at(down.position)?.key as? String)?.takeIf { id -> latest.first.items.any { it.id == id } } ?: return@awaitEachGesture
                        val before = latest.second

                        // Before anything below hears of it: a long press, a finger going sideways, or neither.
                        var sideways = false
                        val other = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                                if (c == null || !c.pressed) return@withTimeoutOrNull true
                                val d = c.position - down.position
                                if (d.getDistance() > viewConfiguration.touchSlop) {
                                    sideways = before != null && abs(d.x) > abs(d.y)
                                    if (sideways) c.consume()
                                    return@withTimeoutOrNull true
                                }
                            }
                            @Suppress("UNREACHABLE_CODE") true
                        }
                        if (other != null && !sideways) return@awaitEachGesture

                        val on = start !in before.orEmpty()
                        if (!sideways) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            latestSelect(before.orEmpty() + start)
                        }
                        fun mark(id: String) = latestSelect(run(latest.first.items.map { it.id }, before.orEmpty(), start, id, on))
                        var moving = sideways
                        if (sideways) marking = ::mark
                        try {
                            while (true) {
                                val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                                val c = changes.firstOrNull { it.id == down.id } ?: break
                                changes.forEach { it.consume() }
                                if (!c.pressed) {
                                    if (lifted.isNotEmpty()) target?.let { latestDrop(lifted, it) }
                                    break
                                }
                                if (!moving && (c.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    moving = true
                                    if (latest.third) {
                                        // What was marked goes along; if nothing was, this isn't selecting after all.
                                        lifted = latest.first.items.filter { it.id == start || it.id in before.orEmpty() }
                                        if (before == null) latestSelect(null)
                                    } else marking = ::mark
                                }
                                if (moving) {
                                    finger = c.position
                                    marking?.let { mark -> upTo(c.position)?.let(mark) }
                                }
                            }
                        } finally {
                            finger = null
                            lifted = emptyList()
                            marking = null
                        }
                    }
                },
            state, padding,
            verticalArrangement = Arrangement.spacedBy(if (grid) GAP else 0.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(places, key = { it.id }, contentType = { "place" }) { p ->
                // They can't be marked, so they step back while others are.
                val faded = Modifier.alpha(if (selected != null) 0.4f else 1f)
                val open = { if (selected == null) p.onOpen() }
                if (grid) PlaceTile(p.name, p.detail, p.icon, open, faded, target == Drop.On(p.id), p.menu)
                else PlaceRow(p.name, p.detail, faded.clickable(onClick = open), marked = target == Drop.On(p.id), picture = { IconBadge(p.icon, size = 48.dp, container = MaterialTheme.colorScheme.surfaceContainerHigh, content = MaterialTheme.colorScheme.onSurfaceVariant) }) { p.menu?.invoke() }
            }
            if (items.isEmpty()) item(NOTHING, span = { GridItemSpan(maxLineSpan) }) { nothing() }
            items(items, key = { it.id }, contentType = { "doc" }) { doc ->
                val actions = Modifier
                    .alpha(if (lifted.any { it.id == doc.id }) 0.35f else 1f)
                    .semantics {
                        onLongClick("Select") { onSelect(selected.orEmpty() + doc.id); true }
                        if (canArrange && selected == null) customActions = listOfNotNull(
                            neighbour(items, doc, -1)?.let { n -> CustomAccessibilityAction("Move one place back") { onDrop(listOf(doc), Drop.Beside(n.id, after = false)); true } },
                            neighbour(items, doc, 1)?.let { n -> CustomAccessibilityAction("Move one place on") { onDrop(listOf(doc), Drop.Beside(n.id, after = true)); true } }
                        )
                    }
                val l = look(doc, selected?.contains(doc.id), target == Drop.On(doc.id))
                if (grid) DocTile(doc, list.tree, library, l, actions) else DocRow(doc, list.tree, library, l, actions)
            }
        }

        // What is lifted, under the finger.
        lifted.firstOrNull()?.let { doc ->
            Box(Modifier.offset { finger?.let { IntOffset((it.x - 32.dp.toPx()).toInt(), (it.y - 72.dp.toPx()).toInt()) } ?: IntOffset.Zero }) {
                DocPicture(doc, list.tree, library, Modifier.shadow(8.dp).size(80.dp, 88.dp))
                if (lifted.size > 1) Box(
                    Modifier.align(Alignment.TopEnd).padding(4.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp)
                ) { Text("${lifted.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimary) }
            }
        }
    }
}

private fun neighbour(docs: List<Doc>, doc: Doc, step: Int): Doc? = docs.getOrNull(docs.indexOf(doc) + step)

private const val NOTHING = "nothing"

/** How much of a tile's width at each side means "beside it", not "on it". */
private const val EDGE = 0.22f

/** The same for the height of a row, above and below. */
private const val ROW_EDGE = 0.2f

/** The room between tiles, and between their rows. */
private val GAP = 8.dp
