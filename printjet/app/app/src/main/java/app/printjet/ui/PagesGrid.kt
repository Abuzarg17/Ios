package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CallSplit
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ShortText
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import app.printjet.pages.EditPage
import app.printjet.pages.PagesEdit
import app.printjet.pages.PagesModel
import app.printjet.pages.Place
import kotlin.math.ceil
import kotlin.math.sign
import kotlinx.coroutines.flow.collectLatest

/** Pages under a finger: [ids] as one block, the finger at [at] in the grid, held [grab] from the page's corner. */
@Stable
private class Held(val ids: Set<Long>, val page: EditPage, val grab: Offset, val size: IntSize, at: Offset, to: Int) {
    var at by mutableStateOf(at)

    /** They are on their way to another place. A finger that only holds a page isn't quite still either. */
    var dragged by mutableStateOf(false)

    /** How many of the other pages stand before the block. */
    var to by mutableIntStateOf(to)
}

/** Another place for the pages [ids], as the buttons and TalkBack offer it; null where they are already. */
private enum class Step(val label: String) {
    START("To the start"), EARLIER("One place earlier"), LATER("One place later"), END("To the end");

    fun of(edit: PagesEdit, ids: Set<Long>): Int? {
        val others = edit.pages.size - ids.size
        val at = edit.before(ids)
        val to = when (this) {
            START -> 0
            EARLIER -> (at - 1).coerceAtLeast(0)
            LATER -> (at + 1).coerceAtMost(others)
            END -> others
        }
        return to.takeIf { edit.moved(ids, it) != edit }
    }
}

/** All pages, three to a row or more where there is room: tap or hold to choose, hold and drag to move, and below what can be done with them. */
@Composable
internal fun PagesGrid(
    model: PagesModel, edit: PagesEdit, enabled: Boolean, modifier: Modifier,
    onShare: (Set<Long>) -> Unit, onDelete: (Set<Long>) -> Unit, onSplit: () -> Unit, onSend: (move: Boolean) -> Unit
) {
    val chosen by model.chosen.collectAsState()
    val hintSeen by model.hintSeen.collectAsState()
    val look by model.look.collectAsState()
    val grid = rememberLazyGridState()
    var held by remember { mutableStateOf<Held?>(null) }

    LaunchedEffect(look) {
        val at = look?.let(edit::at) ?: return@LaunchedEffect
        if (at >= 0) grid.animateScrollToItem(at)
        model.look.value = null
    }
    // Android closes nothing while a page is held, but Undo's step or a reload may take it away.
    LaunchedEffect(edit) { held = null }

    if (!hintSeen && edit.pages.size > 1) Panel(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Hold a page and drag it to change the order.", Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = model::gotHint) { Text("Got it") }
        }
    }
    Box(modifier.fillMaxWidth()) {
        Pages(model, edit, chosen, enabled, grid, held) { held = it }
        NoticeBar(model, enabled, Modifier.align(Alignment.BottomCenter))
    }
    val can = enabled && held == null
    if (chosen.isEmpty()) ActionRow {
        val all = edit.pages.map { it.id }.toSet()
        ActionButton(Icons.Outlined.Add, "Add page", can) { model.adding.value = true }
        ActionButton(Icons.Outlined.FormatListNumbered, "Numbering", can) { model.openNumbers() }
        ActionButton(Icons.Outlined.ShortText, "Footer", can) { model.go(Place.Foot) }
        ActionButton(Icons.Outlined.Fullscreen, "Page by page", can) { model.go(Place.One(edit.pages[grid.firstVisibleItemIndex.coerceIn(edit.pages.indices)].id)) }
        ActionButton(Icons.Outlined.CallSplit, "Split", can && edit.pages.size > 1, onClick = onSplit)
        ActionButton(Icons.Outlined.Share, "Share", can) { onShare(all) }
    } else {
        Text("${chosen.size} chosen", Modifier.centredColumn().padding(start = 16.dp, end = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
        ActionRow {
            ActionButton(Icons.Outlined.Fullscreen, "Open", can) { model.go(Place.One(edit.pages.first { it.id in chosen }.id)) }
            ActionButton(Icons.AutoMirrored.Outlined.RotateRight, "Turn", can) { model.turn(chosen) }
            OrderButton(edit, chosen, can) { model.move(chosen, it) }
            ActionButton(Icons.Outlined.FileCopy, "Duplicate", can) { model.duplicate(chosen) }
            ActionButton(Icons.Outlined.Share, "Share", can) { onShare(chosen) }
            ActionButton(Icons.AutoMirrored.Outlined.DriveFileMove, "Move to", can) { onSend(true) }
            ActionButton(Icons.Outlined.ContentCopy, "Copy to", can) { onSend(false) }
            ActionButton(Icons.Outlined.CallSplit, "Split off", can && edit.pages.size > 1, onClick = onSplit)
            ActionButton(Icons.Outlined.Delete, "Delete", can, red = true) { onDelete(chosen) }
        }
    }
}

@Composable
private fun OrderButton(edit: PagesEdit, ids: Set<Long>, enabled: Boolean, onMove: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ActionButton(Icons.Outlined.SwapVert, "Order", enabled) { open = true }
        DropdownMenu(open, { open = false }) {
            for (s in Step.entries) {
                val to = s.of(edit, ids)
                // It stays open: One place later is often tapped several times.
                DropdownMenuItem({ Text(s.label) }, enabled = to != null, onClick = { to?.let(onMove); if (s == Step.START || s == Step.END) open = false })
            }
        }
    }
}

@Composable
private fun Pages(model: PagesModel, edit: PagesEdit, chosen: Set<Long>, enabled: Boolean, grid: LazyGridState, held: Held?, onHeld: (Held?) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val now by rememberUpdatedState(edit)
    val pick by rememberUpdatedState(onHeld)
    // While pages are held, one empty place stands for all of them.
    val shown = if (held == null) edit.pages else edit.pages.filter { it.id !in held.ids }.let { it.take(held.to) + null + it.drop(held.to) }

    LaunchedEffect(held) {
        val h = held ?: return@LaunchedEffect
        val edge = with(density) { EDGE.toPx() }
        fun by(): Float {
            val bottom = grid.layoutInfo.viewportSize.height
            return when {
                !h.dragged -> 0f
                h.at.y < edge -> h.at.y - edge
                h.at.y > bottom - edge -> h.at.y - (bottom - edge)
                else -> 0f
            }.coerceIn(-edge, edge) / 5
        }
        // At the upper or lower edge the grid goes on by itself, until it can't.
        snapshotFlow { sign(by()) }.collectLatest { way ->
            while (way != 0f && grid.scrollBy(by()) != 0f) {
                grid.follow(h)
                withFrameNanos {}
            }
        }
    }

    LazyVerticalGrid(
        PageColumns, state = grid, userScrollEnabled = held == null,
        modifier = Modifier.fillMaxSize().padding(horizontal = SIDE).pointerInput(enabled) {
            if (enabled) awaitEachGesture {
                val press = awaitLongPressOrCancellation(awaitFirstDown(requireUnconsumed = false).id) ?: return@awaitEachGesture
                val item = grid.under(press.position) ?: return@awaitEachGesture
                val then = now
                val page = then.pages.getOrNull(item.index) ?: return@awaitEachGesture
                // With others chosen they all go. Otherwise only the page under the finger. With all of them it stays a tap.
                val ids = model.hold(page.id).ifEmpty { return@awaitEachGesture }
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                val h = Held(ids, page, press.position - grid.corner(item), item.size, press.position, then.before(ids))
                pick(h)
                try {
                    val letGo = drag(press.id) {
                        h.at = it.position
                        if ((it.position - press.position).getDistance() > viewConfiguration.touchSlop) h.dragged = true
                        if (h.dragged) grid.follow(h)
                        it.consume()
                    }
                    if (letGo && now === then) {
                        if (h.dragged) {
                            model.move(ids, h.to)
                            model.gotHint()
                        } else if (page.id !in model.chosen.value) model.tap(page.id)
                    }
                } finally {
                    pick(null)
                }
            }
        },
        contentPadding = PaddingValues(top = TOP, bottom = TOP),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(shown, key = { _, p -> p?.id ?: HELD }) { i, page ->
            if (page == null) Slot(held!!, Modifier.animateItem())
            else {
                val at = if (held != null && i > held.to) i + held.ids.size - 1 else i
                PageTile(model, edit, page, at, page.id in chosen, enabled, Modifier.animateItem())
            }
        }
    }
    held?.let { h ->
        val size = with(density) { h.size.toSize().toDpSize() }
        val side = with(density) { SIDE.toPx() }
        Box(Modifier.offset { (h.at - h.grab + Offset(side, 0f)).round() }.size(size)) {
            for (i in minOf(h.ids.size - 1, 2) downTo 1) Box(Modifier.offset((i * 5).dp, (i * 5).dp).fillMaxWidth().aspectRatio(A4).shadow(4.dp, RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)))
            Box(Modifier.fillMaxWidth().aspectRatio(A4).shadow(8.dp, RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(6.dp)) {
                PageFace(model, h.page, rememberStamps(model, h.page, edit.at(h.page.id), edit.pages.size, edit.numbering, edit.footer), SMALL, Modifier.fillMaxSize())
            }
            if (h.ids.size > 1) Box(Modifier.align(Alignment.TopEnd).padding(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).padding(horizontal = 10.dp, vertical = 4.dp)) {
                Text("${h.ids.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}

/** Where the held pages would go. */
@Composable
private fun Slot(held: Held, modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().aspectRatio(A4).clip(RoundedCornerShape(8.dp)).background(cs.primaryContainer.copy(alpha = 0.5f)).border(2.dp, cs.primary, RoundedCornerShape(8.dp)))
    val first = held.to + 1
    Text(if (held.ids.size == 1) "$first" else "$first-${held.to + held.ids.size}", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = cs.primary)
}

@Composable
private fun PageTile(model: PagesModel, edit: PagesEdit, page: EditPage, index: Int, on: Boolean, enabled: Boolean, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val chosen by model.chosen.collectAsState()
    Column(
        modifier.clip(RoundedCornerShape(8.dp)).toggleable(on, enabled, Role.Checkbox) { model.tap(page.id) }.semantics(mergeDescendants = true) {
            contentDescription = "Page ${index + 1}"
            val ids = if (on) chosen else setOf(page.id)
            if (enabled) customActions = Step.entries.mapNotNull { s -> s.of(edit, ids)?.let { to -> CustomAccessibilityAction(s.label) { model.move(ids, to); true } } }
        },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(A4).clip(RoundedCornerShape(8.dp)).background(cs.surfaceContainerHigh)
                .then(if (on) Modifier.border(2.dp, cs.primary, RoundedCornerShape(8.dp)) else Modifier)
        ) {
            PageFace(model, page, rememberStamps(model, page, index, edit.pages.size, edit.numbering, edit.footer), SMALL, Modifier.fillMaxSize().padding(6.dp))
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).clip(CircleShape).background(if (on) cs.primary else Color.White.copy(alpha = 0.4f))
                    .border(1.5.dp, if (on) cs.primary else Color.Gray, CircleShape),
                contentAlignment = Alignment.Center
            ) { if (on) Icon(Icons.Outlined.Check, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(16.dp)) }
        }
        Text("${index + 1}", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = if (on) cs.primary else cs.onSurfaceVariant)
    }
}

/** Where a page's left upper corner is in the grid, padding included. */
private fun LazyGridState.corner(item: LazyGridItemInfo): Offset = item.offset.toOffset() + Offset(0f, layoutInfo.beforeContentPadding.toFloat())

private fun LazyGridState.under(at: Offset): LazyGridItemInfo? = layoutInfo.visibleItemsInfo.firstOrNull { i ->
    (at - corner(i)).let { it.x >= 0 && it.y >= 0 && it.x < i.size.width && it.y < i.size.height }
}

/** The empty place goes to the page nearest to the finger; below all pages, to the end. */
private fun LazyGridState.follow(held: Held) {
    val last = layoutInfo.visibleItemsInfo.lastOrNull()?.takeIf { it.index == layoutInfo.totalItemsCount - 1 && held.at.y > corner(it).y + it.size.height }
    val nearest = last ?: layoutInfo.visibleItemsInfo.minByOrNull { (corner(it) + Offset(it.size.width / 2f, it.size.height / 2f) - held.at).getDistanceSquared() } ?: return
    if (nearest.key == HELD || nearest.index == held.to) return
    held.to = nearest.index
    // Without this the grid would keep its first page at the top, and jump when that one moves.
    requestScrollToItem(firstVisibleItemIndex, firstVisibleItemScrollOffset)
}

/** Three pages to a row on a phone, more where they would get wider than [WIDEST]. */
private object PageColumns : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val n = ceil((availableSize + spacing) / (WIDEST.toPx() + spacing)).toInt().coerceAtLeast(3)
        return with(GridCells.Fixed(n)) { calculateCrossAxisCellSizes(availableSize, spacing) }
    }
}

private val WIDEST = 150.dp
private const val HELD = "held"
private const val A4 = 1 / 1.414f
private val SIDE = 17.dp
private val TOP = 10.dp
private val EDGE = 56.dp
