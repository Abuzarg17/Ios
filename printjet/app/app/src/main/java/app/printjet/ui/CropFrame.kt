package app.printjet.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.printjet.scan.Corners
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** What of the frame is held: a corner, a side, or all of it. */
internal enum class Grip { TOP_LEFT, TOP_RIGHT, BOTTOM_RIGHT, BOTTOM_LEFT, TOP, RIGHT, BOTTOM, LEFT, ALL }

/** Where a grip is: the corner, the middle of the side, or the centre. */
internal fun Corners.at(grip: Grip): Offset = when (grip) {
    Grip.TOP_LEFT -> topLeft
    Grip.TOP_RIGHT -> topRight
    Grip.BOTTOM_RIGHT -> bottomRight
    Grip.BOTTOM_LEFT -> bottomLeft
    Grip.TOP -> (topLeft + topRight) / 2f
    Grip.RIGHT -> (topRight + bottomRight) / 2f
    Grip.BOTTOM -> (bottomRight + bottomLeft) / 2f
    Grip.LEFT -> (bottomLeft + topLeft) / 2f
    Grip.ALL -> (topLeft + topRight + bottomRight + bottomLeft) / 4f
}

/**
 * The frame after pulling [grip] by [by]: a corner moves alone, a side straight up and down or
 * left and right with its two corners. Nothing leaves the picture; what wouldn't be a sheet any
 * more (see Corners.isSound) stays as it was.
 */
internal fun Corners.pulled(grip: Grip, by: Offset, picture: Size, apart: Float): Corners {
    fun Offset.inside() = Offset(x.coerceIn(0f, picture.width), y.coerceIn(0f, picture.height))
    val across = Offset(by.x, 0f)
    val down = Offset(0f, by.y)
    val new = when (grip) {
        Grip.TOP_LEFT -> copy(topLeft = (topLeft + by).inside())
        Grip.TOP_RIGHT -> copy(topRight = (topRight + by).inside())
        Grip.BOTTOM_RIGHT -> copy(bottomRight = (bottomRight + by).inside())
        Grip.BOTTOM_LEFT -> copy(bottomLeft = (bottomLeft + by).inside())
        Grip.TOP -> copy(topLeft = (topLeft + down).inside(), topRight = (topRight + down).inside())
        Grip.RIGHT -> copy(topRight = (topRight + across).inside(), bottomRight = (bottomRight + across).inside())
        Grip.BOTTOM -> copy(bottomRight = (bottomRight + down).inside(), bottomLeft = (bottomLeft + down).inside())
        Grip.LEFT -> copy(bottomLeft = (bottomLeft + across).inside(), topLeft = (topLeft + across).inside())
        Grip.ALL -> {
            val x = by.x.coerceIn(-all.minOf { it.x }, picture.width - all.maxOf { it.x })
            val y = by.y.coerceIn(-all.minOf { it.y }, picture.height - all.maxOf { it.y })
            return Corners.of(all.map { it + Offset(x, y) })
        }
    }
    return if (new.isSound(apart)) new else this
}

/**
 * A picture with a frame of four corners over it, to say what of it counts: a page in a photo, a
 * card, an exercise. Corners, sides and the whole frame can be dragged; a magnifier shows what is
 * under a corner while it moves, and two fingers enlarge the picture. [corners] are in the
 * coordinates of [size] (the picture's pixels if left out). [onDone] is called when a drag ends:
 * one step for Undo. What comes out is made with Bitmap.straightened.
 */
@Composable
fun CropFrame(
    picture: ImageBitmap,
    corners: Corners,
    onCorners: (Corners) -> Unit,
    modifier: Modifier = Modifier,
    description: String = "Picture with a frame",
    size: Size = Size(picture.width.toFloat(), picture.height.toFloat()),
    onDone: () -> Unit = {}
) {
    val zoom = rememberZoom()
    val now by rememberUpdatedState(corners)
    val change by rememberUpdatedState(onCorners)
    val done by rememberUpdatedState(onDone)
    var held by remember { mutableStateOf<Grip?>(null) }
    val color = MaterialTheme.colorScheme.primary
    val dot = MaterialTheme.colorScheme.onPrimary

    ZoomPicture(
        picture, description,
        modifier.pointerInput(zoom, size) {
            val reach = REACH.toPx()
            val apart = APART.toPx()
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false)
                val frame = now
                val grip = Grip.entries.filter { g -> (zoom.toScreen(frame.at(g)) - first.position).let { abs(it.x) <= reach && abs(it.y) <= reach } }
                    // A corner before a side, a side before the whole; then the nearest.
                    .minWithOrNull(compareBy({ if (it <= Grip.BOTTOM_LEFT) 0 else if (it < Grip.ALL) 1 else 2 }, { (zoom.toScreen(frame.at(it)) - first.position).getDistance() }))
                    ?: return@awaitEachGesture
                var moved = false
                while (true) {
                    val event = awaitPointerEvent()
                    // A second finger is there to enlarge the picture.
                    if (event.changes.count { it.pressed } > 1) break
                    val finger = event.changes.firstOrNull { it.id == first.id } ?: break
                    if (!finger.pressed) break
                    val far = finger.position - first.position
                    if (!moved && far.getDistance() < viewConfiguration.touchSlop) continue
                    moved = true
                    held = grip
                    finger.consume()
                    // From where it was taken, so the finger and the grip never drift apart.
                    change(frame.towards(grip, far / zoom.scale, size, apart / zoom.scale) { now })
                }
                held = null
                if (moved) done()
            }
        },
        zoom, size, canMove = false, margin = MARGIN,
        over = { frame(picture, corners, held, zoom, size, color, dot) }
    )
}

/**
 * [pulled] from here, or as far on the way there as it stays a sheet, so that a corner goes along
 * its limit with the finger. Where it never is one, the frame stays as it is [now].
 */
private inline fun Corners.towards(grip: Grip, by: Offset, picture: Size, apart: Float, now: () -> Corners): Corners {
    pulled(grip, by, picture, apart).let { if (it !== this || by == Offset.Zero) return it }
    var part = 0f
    for (n in 1..10) (part + 1f / (1 shl n)).let { if (pulled(grip, by * it, picture, apart) !== this) part = it }
    return if (part > 0) pulled(grip, by * part, picture, apart) else now()
}

private fun DrawScope.frame(picture: ImageBitmap, corners: Corners, held: Grip?, zoom: Zoom, size: Size, color: Color, dot: Color) {
    fun outline(place: (Offset) -> Offset) = Path().apply {
        corners.all.map(place).forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
        close()
    }
    val path = outline(zoom::toScreen)
    drawPath(path, color.copy(alpha = 0.2f))
    drawPath(path, color, style = Stroke(LINE.toPx()))
    for (g in Grip.entries) {
        val at = zoom.toScreen(corners.at(g))
        val alpha = if (g == held) 0.2f else 1f
        drawCircle(color, DOT.toPx() + LINE.toPx(), at, alpha)
        drawCircle(dot, DOT.toPx() - LINE.toPx(), at, alpha)
    }
    if (held == null || held > Grip.BOTTOM_LEFT) return

    // The magnifier: right at the top, or left when the finger is there.
    val under = corners.at(held)
    val finger = zoom.toScreen(under)
    val radius = LENS.toPx() / 2
    val edge = 12.dp.toPx() + radius
    val right = !(finger.y < this.size.height / 4 && finger.x > this.size.width / 2)
    val centre = Offset(if (right) this.size.width - edge else edge, edge)
    val scale = zoom.scale * 2
    fun inLens(p: Offset) = centre + (p - under) * scale
    val lens = Path().apply { addOval(Rect(centre, radius)) }
    drawPath(lens, Color.Black)
    clipPath(lens) {
        val corner = inLens(Offset.Zero)
        drawImage(
            picture, dstOffset = IntOffset(corner.x.roundToInt(), corner.y.roundToInt()),
            dstSize = IntSize((size.width * scale).roundToInt(), (size.height * scale).roundToInt())
        )
        drawPath(outline(::inLens), color, style = Stroke(LINE.toPx()))
        drawCircle(color, max(LINE.toPx(), 2.dp.toPx()), centre)
    }
    drawPath(lens, color, style = Stroke(LINE.toPx() * 2))
}

private val MARGIN = 16.dp
private val REACH = 32.dp
private val APART = 12.dp
private val DOT = 6.dp
private val LINE = 1.dp
private val LENS = 100.dp
