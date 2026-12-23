package app.printjet.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Pages one under the other, enlarged up to [MAX] times. At [level] 1 each is as wide as the
 * frame, or with [whole] small enough to be seen from top to bottom (a wide, low window).
 * All places on the screen are pixels in the [frame]; places on a page are its points. The list
 * scrolls by itself; this knows where everything stands in it, because it knows every page's size.
 */
@Stable
internal class DocStrip(private val sizes: List<Size>, val list: LazyListState, val frame: Size, private val edge: Float, private val tail: Float, private val whole: Boolean = false) {

    var level by mutableFloatStateOf(1f)
        private set

    /** How far this document can be enlarged: Compose can't lay out what is very wide and very high at once. */
    val most: Float

    /** How far the pages are moved to the left. */
    var x by mutableFloatStateOf(0f)
        private set

    /** Fingers, or a throw, move the pages; the list itself doesn't know of these. */
    var held by mutableStateOf(false)

    val moving: Boolean get() = held || list.isScrollInProgress

    /** How wide a page is at level 1. */
    fun width(page: Int): Float = (frame.width - 2 * edge).let { w -> if (whole) minOf(w, (frame.height - 2 * edge) * sizes[page].width / sizes[page].height) else w }
    private val widest = sizes.indices.maxOf(::width)

    /** Where each page's row begins at level 1, and where the last one ends. */
    private val starts = FloatArray(sizes.size + 1).also { s -> sizes.forEachIndexed { i, size -> s[i + 1] = s[i] + width(i) * size.height / size.width + 2 * edge } }

    init {
        val high = sizes.indices.maxOf { starts[it + 1] - starts[it] }
        // Pairs of width and height that still fit into Constraints together, with a little to spare.
        most = LARGEST.maxOf { (w, h) -> minOf(w / frame.width, h / high) }.coerceIn(1f, MAX)
    }

    fun rowHeight(page: Int) = (starts[page + 1] - starts[page]) * level

    /** Screen pixels for a point of the page. */
    fun scale(page: Int) = width(page) / sizes[page].width * level

    /** How far the list is scrolled. */
    val top: Float get() = starts[list.firstVisibleItemIndex.coerceAtMost(sizes.size)] * level + list.firstVisibleItemScrollOffset
    private fun end(level: Float) = (starts.last() * level + tail - frame.height).coerceAtLeast(0f)

    /** 0 at the beginning, 1 at the end. */
    var fraction: Float
        get() = end(level).let { if (it > 0) (top / it).coerceIn(0f, 1f) else 0f }
        set(value) = scrollTo(value * end(level))

    private fun scrollTo(wanted: Float) {
        val to = wanted.coerceIn(0f, end(level))
        val at = starts.binarySearch(to / level).let { if (it >= 0) it else -it - 2 }.coerceIn(0, sizes.size)
        list.requestScrollToItem(at, (to - starts[at] * level).roundToInt())
    }

    fun toScreen(page: Int, p: Offset) = Offset((frame.width - width(page)) / 2 * level - x, (starts[page] + edge) * level - top) + p * scale(page)

    fun toPage(page: Int, p: Offset) = (p - toScreen(page, Offset.Zero)) / scale(page)

    /** The page at a place on the screen; null beside and between them. */
    fun pageAt(p: Offset): Int? = shown().firstOrNull { toPage(it, p).let { on -> on.x in 0f..sizes[it].width && on.y in 0f..sizes[it].height } }

    /** The pages in the frame. */
    fun shown(): List<Int> {
        val from = top
        val first = list.firstVisibleItemIndex
        return (first until sizes.size).takeWhile { it == first || starts[it] * level < from + frame.height }
    }

    /** The part of a page that is in the frame, in its points. */
    fun seen(page: Int): Rect = Rect(toPage(page, Offset.Zero), toPage(page, Offset(frame.width, frame.height))).intersect(Rect(Offset.Zero, sizes[page]))

    /** The page that takes up most of the frame; the first of them, if several do. */
    val current: Int
        get() = shown().maxByOrNull { (seen(it).height * scale(it)).roundToInt() } ?: sizes.lastIndex

    /** The pages can't be moved off the screen sideways; what isn't as wide as it stays in the middle. */
    private fun kept(x: Float): Float {
        val middle = frame.width * (level - 1) / 2
        val room = (((widest + 2 * edge) * level - frame.width) / 2).coerceAtLeast(0f)
        return x.coerceIn(middle - room, middle + room)
    }

    /** The frame changed (the phone was folded or turned): the same place, as much enlarged as in [old]. */
    fun goOnFrom(old: DocStrip) {
        level = old.level.coerceAtMost(most)
        x = kept((old.x + old.frame.width / 2) / old.frame.width * frame.width - frame.width / 2)
        val page = old.list.firstVisibleItemIndex.coerceAtMost(sizes.lastIndex)
        scrollTo((starts[page] + (old.top / old.level - old.starts[page]) / (old.starts[page + 1] - old.starts[page]) * (starts[page + 1] - starts[page])) * level)
    }

    fun moveBy(d: Offset) {
        x = kept(x - d.x)
        list.dispatchRawDelta(-d.y)
    }

    /** Enlarges around [center], which stays under the fingers, and moves by [pan]. */
    fun zoomBy(factor: Float, center: Offset, pan: Offset = Offset.Zero) {
        val new = (level * factor).coerceIn(1f, most).let { if (it < 1.01f && factor <= 1f) 1f else it }
        val k = new / level
        val down = (top + center.y) * k - center.y - pan.y
        val across = (x + center.x) * k - center.x - pan.x
        level = new
        x = kept(across)
        scrollTo(down)
    }

    companion object {
        const val MAX = 6f
        const val DOUBLE_TAP = 2.5f
        private val LARGEST = listOf(8_000f to 260_000f, 32_000f to 65_000f, 65_000f to 32_000f)
    }
}

/**
 * A PDF's pages under each other: scroll, pinch or double-tap to enlarge, drag the handle at the
 * right through long documents. [onLongPress] tells the page and the place on it, and how
 * far beside a word a finger still means it. [onTap] gets the page that was tapped, if it was one;
 * [tapLabel] is what it does, null if nothing.
 * [onScroll] hears that the user begins to move the pages, [onWay] whether they go back up or on.
 * [onPlace]: a tap on "3 of 12", which only shows if there is one. [tail] stands after the last page.
 * The quick scroll handle keeps [handleTop] and [handleBottom] clear, for buttons that lie over the pages.
 */
@Composable
internal fun DocStripView(
    pages: DocPages,
    list: LazyListState,
    marks: PageMarks?,
    onPage: (Int) -> Unit,
    onTap: (page: Int?) -> Unit,
    onMarks: (PageMarks?) -> Unit,
    onLongPress: (page: Int, at: Offset, near: Float) -> Unit,
    tapLabel: String?,
    modifier: Modifier = Modifier,
    onScroll: () -> Unit = {},
    onWay: (up: Boolean) -> Unit = {},
    onPlace: (() -> Unit)? = null,
    tail: (@Composable () -> Unit)? = null,
    handleTop: Dp = 0.dp,
    handleBottom: Dp = 0.dp
) = BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
    val density = LocalDensity.current
    val frame = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
    // A whole page on a wide, low window; but not on a phone on its side, where nobody could read it.
    val whole = maxWidth > maxHeight && maxHeight >= WHOLE_FROM
    val before = remember(pages.sizes, list) { arrayOfNulls<DocStrip>(1) }
    val strip = remember(pages.sizes, frame, list) {
        DocStrip(pages.sizes, list, frame, with(density) { EDGE.toPx() }, if (tail == null) 0f else with(density) { TAIL.toPx() }, whole).also { new ->
            before[0]?.let(new::goOnFrom)
            before[0] = new
        }
    }
    val sharp = remember(pages) { mutableStateMapOf<Int, SharpPart>() }
    val scope = rememberCoroutineScope()
    val latestPage by rememberUpdatedState(onPage)
    val latestScroll by rememberUpdatedState(onScroll)
    val latestWay by rememberUpdatedState(onWay)
    val latestTap by rememberUpdatedState(onTap)
    val latestPress by rememberUpdatedState(onLongPress)
    val latestMarks by rememberUpdatedState(marks)
    val near = with(density) { TOUCH.toPx() }

    LaunchedEffect(strip) { snapshotFlow { strip.current }.collect { latestPage(it) } }
    LaunchedEffect(strip) { snapshotFlow { strip.held }.collect { if (it) latestScroll() } }
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) latestScroll() } }
    LaunchedEffect(strip) {
        val far = with(density) { 12.dp.toPx() }
        var turned = strip.top
        var level = strip.level
        snapshotFlow { strip.top to strip.level }.collect { (top, now) ->
            // Enlarging moves everything, but it is no way up or down.
            if (now != level) {
                level = now
                turned = top
            } else if (abs(top - turned) > far) {
                latestWay(top < turned)
                turned = top
            }
        }
    }
    // Once the pages stand still, what is seen of them is drawn as sharp as the screen.
    LaunchedEffect(strip, pages) {
        snapshotFlow { strip.shown().associateWith { strip.seen(it) to strip.scale(it) } to strip.moving }.collectLatest { (seen, moving) ->
            sharp.keys.retainAll(seen.keys)
            if (moving) return@collectLatest
            delay(120)
            for ((page, part) in seen) {
                val made = pages.sharp(page, part.first, part.second, strip.width(page).toInt())
                if (made != null) sharp[page] = made else sharp.remove(page)
            }
        }
    }

    var throwing by remember(strip) { mutableStateOf<Job?>(null) }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(strip) {
                detectTapGestures(
                    onTap = { latestTap(strip.pageAt(it)) },
                    onLongPress = { at -> strip.pageAt(at)?.let { latestPress(it, strip.toPage(it, at), near / strip.scale(it)) } },
                    onDoubleTap = { at ->
                        scope.launch {
                            animate(strip.level, if (strip.level > 1f) 1f else DocStrip.DOUBLE_TAP) { v, _ -> strip.zoomBy(v / strip.level, at) }
                        }
                    }
                )
            }
            // One finger moves enlarged pages in any direction; the list alone can only scroll.
            .pointerInput(strip) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (strip.level <= 1f) return@awaitEachGesture
                    val speed = VelocityTracker()
                    var moved = Offset.Zero
                    var past = false
                    do {
                        val event = awaitPointerEvent()
                        val one = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (one.isConsumed) continue
                        speed.addPointerInputChange(one)
                        moved += one.positionChange()
                        if (!past && moved.getDistance() > slop) {
                            past = true
                            strip.held = true
                        }
                        if (past && one.positionChanged()) {
                            strip.moveBy(one.positionChange())
                            one.consume()
                        }
                    } while (event.changes.any { it.pressed })
                    strip.held = false
                    if (past) speed.calculateVelocity().let { v ->
                        val way = splineBasedDecay<Float>(this)
                        throwing = scope.launch {
                            strip.held = true
                            try {
                                coroutineScope {
                                    launch { var last = 0f; AnimationState(0f, v.x).animateDecay(way) { strip.moveBy(Offset(value - last, 0f)); last = value } }
                                    launch { var last = 0f; AnimationState(0f, v.y).animateDecay(way) { strip.moveBy(Offset(0f, value - last)); last = value } }
                                }
                            } finally {
                                strip.held = false
                            }
                        }
                    }
                }
            }
            // Two fingers, before the list takes the first one for scrolling.
            .pointerInput(strip) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    throwing?.cancel()
                    var two = false
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } > 1) {
                            two = true
                            strip.held = true
                            strip.zoomBy(event.calculateZoom(), event.calculateCentroid(useCurrent = false), event.calculatePan())
                        }
                        // The finger that is left doesn't scroll on.
                        if (two) event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (two) strip.held = false
                }
            }
    ) {
        LazyColumn(
            state = list,
            userScrollEnabled = strip.level <= 1f,
            modifier = Modifier.testTag("pages").layout { m, c ->
                val wide = (frame.width * strip.level).roundToInt()
                val placed = m.measure(c.copy(minWidth = wide, maxWidth = wide))
                layout(c.maxWidth, placed.height) { placed.place(-strip.x.roundToInt(), 0) }
            }
        ) {
            items(pages.count, key = { it }) { page ->
                Box(Modifier.fillMaxWidth().height(with(density) { strip.rowHeight(page).toDp() }), contentAlignment = Alignment.Center) {
                    val size = pages.sizes[page] * strip.scale(page)
                    PageSheet(
                        pages, page, strip.width(page).toInt(), sharp[page],
                        Modifier.size(with(density) { size.width.toDp() }, with(density) { size.height.toDp() }).semantics { if (tapLabel != null) onClick(tapLabel) { latestTap(page); true } }
                    )
                }
            }
            if (tail != null) item(key = "tail") { Box(Modifier.fillMaxWidth().height(TAIL), contentAlignment = Alignment.Center) { tail() } }
        }
        marks?.takeIf { it.page in pages.sizes.indices }?.let { m ->
            MarksLayer(m, { strip.toScreen(m.page, it) }, { strip.toPage(m.page, it) }, still = !strip.moving, onMarks = onMarks)
        }
        PlaceInDocument(strip, pages.count, onPlace, handleTop, handleBottom) { latestScroll() }
    }
    // Marks on a page that isn't there any more would point at nothing.
    LaunchedEffect(pages) { if (latestMarks?.let { it.page >= pages.count } == true) onMarks(null) }
}

/** While the pages move: which one it is, and in long documents a handle to get far quickly. */
@Composable
private fun BoxScope.PlaceInDocument(strip: DocStrip, count: Int, onPlace: (() -> Unit)?, from: Dp, to: Dp, onDrag: () -> Unit) {
    var dragging by remember(strip) { mutableStateOf(false) }
    var shown by remember(strip) { mutableStateOf(false) }
    LaunchedEffect(strip) {
        snapshotFlow { strip.moving || dragging }.collectLatest {
            if (it) shown = true
            else {
                delay(2000)
                shown = false
            }
        }
    }
    if (count < 2) return
    val label = "${strip.current + 1} of $count"
    if (onPlace != null) AnimatedVisibility(shown && !dragging, Modifier.align(Alignment.TopStart), enter = fadeIn(), exit = fadeOut()) { PagePill(label, Modifier.padding(start = 12.dp, top = 4.dp), "Go to page", onPlace) }
    if (count <= SHORT) return
    AnimatedVisibility(shown, Modifier.align(Alignment.TopEnd), enter = fadeIn(), exit = fadeOut()) {
        val density = LocalDensity.current
        val top = with(density) { from.toPx() }
        val room = (strip.frame.height - top - with(density) { (to + HANDLE).toPx() }).coerceAtLeast(1f)
        val y = top + strip.fraction * room
        val latestRoom by rememberUpdatedState(room)
        Box(Modifier.fillMaxWidth()) {
            if (dragging) PagePill(label, Modifier.clearAndSetSemantics { }.align(Alignment.TopEnd).offset { IntOffset(-64.dp.roundToPx(), (y + 8.dp.toPx()).roundToInt()) })
            Surface(
                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, shadowElevation = 3.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(12.dp.roundToPx(), y.roundToInt()) }
                    .size(HANDLE)
                    .testTag("quick scroll")
                    .pointerInput(strip) {
                        var at = 0f
                        detectVerticalDragGestures(
                            onDragStart = { onDrag(); dragging = true; at = strip.fraction * latestRoom },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false }
                        ) { change, by ->
                            change.consume()
                            at += by
                            strip.fraction = (at / latestRoom).coerceIn(0f, 1f)
                        }
                    }
            ) { Icon(Icons.Filled.UnfoldMore, contentDescription = null, modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 12.dp, end = 16.dp)) }
        }
    }
}

/** "3 of 12", readable over any page; a tap on it does [onClick], if that is there. */
@Composable
internal fun PagePill(text: String, modifier: Modifier = Modifier, action: String? = null, onClick: (() -> Unit)? = null) {
    val color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.86f)
    val on = MaterialTheme.colorScheme.inverseOnSurface
    val words = @Composable { Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }
    if (onClick == null) Surface(shape = CircleShape, color = color, contentColor = on, modifier = modifier, content = words)
    else Surface(onClick, modifier.semantics { onClick(action, null) }, shape = CircleShape, color = color, contentColor = on, content = words)
}

/** One page: its picture, and over it the sharp part of what is seen. */
@Composable
internal fun PageSheet(pages: DocPages, page: Int, width: Int, sharp: SharpPart?, modifier: Modifier = Modifier) {
    val picture by rememberPage(pages, page, width)
    Box(modifier.semantics { contentDescription = "Page ${page + 1} of ${pages.count}" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color.White)
            picture.image?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Medium) }
            sharp?.let { drawPart(it, size.width / pages.sizes[page].width) }
        }
        if (picture.image == null) PageMissing(picture.failed)
    }
}

/** What there is of a page's picture so far. */
internal class PageLook(val image: ImageBitmap?, val failed: Boolean = false)

@Composable
internal fun rememberPage(pages: DocPages, page: Int, width: Int) = produceState(PageLook(pages.kept(page)), pages, page, width) {
    value = PageLook(pages.kept(page))
    value = pages.picture(page, width).let { PageLook(it, failed = it == null) }
}

@Composable
internal fun PageMissing(failed: Boolean) =
    if (failed) Text("This page can't be shown.", color = Color.DarkGray, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
    else CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp, color = Color.Gray)

internal fun DrawScope.drawPart(part: SharpPart, scale: Float, corner: Offset = Offset.Zero) {
    val from = corner + part.place.topLeft * scale
    val to = corner + part.place.bottomRight * scale
    drawImage(
        part.picture,
        dstOffset = IntOffset(from.x.roundToInt(), from.y.roundToInt()),
        dstSize = IntSize(abs(to.x.roundToInt() - from.x.roundToInt()), abs(to.y.roundToInt() - from.y.roundToInt())),
        filterQuality = FilterQuality.Medium
    )
}

private val EDGE = 6.dp
private val TAIL = 88.dp

/** The least height in which a whole page can still be read. */
private val WHOLE_FROM = 400.dp
private val HANDLE = 48.dp

/** How far beside a word a finger still means it. */
internal val TOUCH = 5.dp

/** Documents up to this many pages are scrolled through quickly enough without a handle. */
private const val SHORT = 5
