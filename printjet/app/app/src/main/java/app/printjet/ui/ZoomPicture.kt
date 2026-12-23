package app.printjet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.roundToInt

/**
 * Where a picture stands on the screen: fitted into its frame, then enlarged and moved. The
 * picture has its own coordinates (its pixels, or a page's points), so what is drawn on it
 * stays in its place at any zoom.
 */
@Stable
class Zoom(private val max: Float = 5f) {

    /** The picture's own size, and the frame's in pixels. */
    var picture by mutableStateOf(Size.Zero)
        internal set
    var frame by mutableStateOf(Size.Zero)
        internal set

    /** Left free around the fitted picture. */
    internal var margin by mutableFloatStateOf(0f)

    /** 1: fitted. */
    var level by mutableFloatStateOf(1f)
        private set
    private var shift by mutableStateOf(Offset.Zero)

    /** Screen pixels for one unit of the picture. */
    val scale: Float
        get() {
            val (w, h) = frame.width - margin * 2 to frame.height - margin * 2
            return if (picture.isEmpty() || w <= 0 || h <= 0) 1f else minOf(w / picture.width, h / picture.height) * level
        }

    /** Where the picture's left upper corner is, in the frame. */
    val corner: Offset
        get() = Offset((frame.width - picture.width * scale) / 2, (frame.height - picture.height * scale) / 2) + shift

    fun toScreen(p: Offset): Offset = corner + p * scale

    fun toPicture(p: Offset): Offset = (p - corner) / scale

    /** Two fingers: enlarges around [center] and moves by [pan]; the picture can't leave the frame. */
    fun by(factor: Float, center: Offset, pan: Offset = Offset.Zero) {
        val under = toPicture(center)
        level = (level * factor).coerceIn(1f, max)
        shift += center + pan - toScreen(under)
        keep()
    }

    fun reset() {
        level = 1f
        shift = Offset.Zero
    }

    /** The phone was folded or turned: what was in the middle stays there. */
    internal fun resize(to: Size) {
        val middle = toPicture(frame.center)
        val before = !frame.isEmpty()
        frame = to
        if (before) shift += to.center - toScreen(middle)
        keep()
    }

    internal fun keep() {
        val x = ((picture.width * scale - frame.width) / 2 + margin).coerceAtLeast(0f)
        val y = ((picture.height * scale - frame.height) / 2 + margin).coerceAtLeast(0f)
        shift = Offset(shift.x.coerceIn(-x, x), shift.y.coerceIn(-y, y))
    }
}

@Composable
fun rememberZoom(max: Float = 5f): Zoom = remember(max) { Zoom(max) }

/**
 * A picture or a page, fitted into its place; two fingers enlarge it, and one moves it while
 * [canMove]. A double tap enlarges it or fits it again. [size] is its size in its own
 * coordinates (its pixels if left out), in which [onTap] and [onLongPress] tell where it was
 * touched; [onTapBeside] is for the empty place around it. [over] draws
 * on top, in the frame's pixels: Zoom.toScreen gives the places. For dragging things on it, set
 * [canMove] to false and add a pointerInput to [modifier]; [margin] leaves room to hold what is
 * at the picture's edge.
 */
@Composable
fun ZoomPicture(
    picture: ImageBitmap,
    description: String,
    modifier: Modifier = Modifier,
    zoom: Zoom = rememberZoom(),
    size: Size = Size(picture.width.toFloat(), picture.height.toFloat()),
    canMove: Boolean = true,
    margin: Dp = 0.dp,
    onTap: ((Offset) -> Unit)? = null,
    onLongPress: ((Offset) -> Unit)? = null,
    onTapBeside: (() -> Unit)? = null,
    over: DrawScope.() -> Unit = {}
) {
    val tap by rememberUpdatedState(onTap)
    val press by rememberUpdatedState(onLongPress)
    val beside by rememberUpdatedState(onTapBeside)
    val move by rememberUpdatedState(canMove)
    val free = with(LocalDensity.current) { margin.toPx() }
    LaunchedEffect(zoom, size, free) {
        zoom.picture = size
        zoom.margin = free
        zoom.keep()
    }
    Canvas(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged {
                zoom.resize(it.toSize())
            }
            .semantics { contentDescription = description }
            .pointerInput(zoom) {
                fingers({ move }, onEnd = { if (zoom.level < ALMOST) zoom.reset() }) { center, pan, factor -> zoom.by(factor, center, pan) }
            }
            .pointerInput(zoom) {
                fun onPicture(at: Offset) = zoom.toPicture(at).takeIf { it.x in 0f..zoom.picture.width && it.y in 0f..zoom.picture.height }
                detectTapGestures(
                    onLongPress = { at -> onPicture(at)?.let { press?.invoke(it) } },
                    onDoubleTap = { if (zoom.level > 1f) zoom.reset() else zoom.by(DOUBLE_TAP, it) },
                    onTap = { at -> onPicture(at)?.let { tap?.invoke(it) } ?: beside?.invoke() }
                )
            }
    ) {
        val at = zoom.corner
        drawImage(
            picture,
            dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()),
            dstSize = IntSize((size.width * zoom.scale).roundToInt(), (size.height * zoom.scale).roundToInt()),
            filterQuality = FilterQuality.Medium
        )
        over()
    }
}

/** Two fingers only: one is left for whatever is on the picture. */
suspend fun PointerInputScope.twoFingers(onMove: (center: Offset, pan: Offset, factor: Float) -> Unit) = fingers({ false }, onMove = onMove)

/**
 * Two fingers enlarge and move; one moves while [canMove], and is left for whatever is on the
 * picture or around it otherwise. That may change while the fingers are down, as it does when a
 * page can only be moved once it is enlarged: the gesture goes on. [onEnd]: all fingers are up.
 */
suspend fun PointerInputScope.fingers(
    canMove: () -> Boolean, onEnd: () -> Unit = {}, onMove: (center: Offset, pan: Offset, factor: Float) -> Unit
) = awaitEachGesture {
    var way = Offset.Zero
    // One finger has gone far enough to be no tap, or a second one was there.
    var moving = false
    awaitFirstDown(requireUnconsumed = false)
    do {
        val event = awaitPointerEvent()
        val two = event.changes.count { it.pressed } > 1
        if (two || canMove() && event.changes.none { it.isConsumed }) {
            val pan = event.calculatePan()
            way += pan
            if (two || way.getDistance() > viewConfiguration.touchSlop) moving = true
            if (moving && event.changes.any { it.pressed }) {
                onMove(event.calculateCentroid(useCurrent = false), pan, event.calculateZoom())
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
    } while (event.changes.any { it.pressed })
    onEnd()
}

private const val DOUBLE_TAP = 2.5f

/** Two fingers that hardly moved apart: the picture is fitted again, not enlarged by a trace. */
private const val ALMOST = 1.03f
