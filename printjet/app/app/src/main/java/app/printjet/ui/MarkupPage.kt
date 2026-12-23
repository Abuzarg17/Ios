package app.printjet.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as Line
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import app.printjet.markup.Art
import app.printjet.markup.Blur
import app.printjet.markup.Drawing
import app.printjet.markup.Hold
import app.printjet.markup.Item
import app.printjet.markup.Mark
import app.printjet.markup.MarkTool
import app.printjet.markup.MarkupModel
import app.printjet.markup.Panel
import app.printjet.markup.Patch
import app.printjet.markup.Photo
import app.printjet.markup.Shape
import app.printjet.markup.Signed
import app.printjet.markup.Snap
import app.printjet.markup.Stroke
import app.printjet.markup.Words
import app.printjet.markup.faded
import app.printjet.markup.frame
import app.printjet.markup.snap
import app.printjet.pdftools.PagePicture
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What an object is called when it is read out. */
internal val Item.label: String
    get() = when (val l = look) {
        is Words -> if (l.day != null) "Date: ${l.text}" else "Text: ${l.text}"
        is Photo -> "Picture"
        is Drawing -> if (l.covers) "Cover" else "Drawing"
        is Shape -> l.kind.label
        is Mark -> l.kind.label
        is Signed -> "Signature"
        is Patch -> "Cover"
        Blur -> "Blurred area"
    }

/** A handle of the chosen object: one that pulls a corner or a side, or (null) the one that turns it. */
internal class Handle(val hold: Hold?, val at: Offset)

/** How far the frame stands off the object, so that small ones have room for their handles and these don't stand on letters: in pixels, with [dp] of them in a dp. */
private fun Item.room(scale: Float, dp: Float) = Size(maxOf((if (look is Words) 12 else 4) * dp, (40 * dp - w * scale) / 2), maxOf(4 * dp, (40 * dp - h * scale) / 2))

/** A place on the frame, [x] and [y] from -1 to 1. */
private fun Item.onFrame(zoom: Zoom, dp: Float, x: Float, y: Float, off: Float = 0f): Offset {
    val room = room(zoom.scale, dp)
    val from = Offset(x * (w / 2 + room.width / zoom.scale), y * (h / 2 + (room.height + off) / zoom.scale))
    return zoom.toScreen(outside(from))
}

/** The frame around a part of the page, which is pulled and moved like an object. */
private val MarkupModel.partFrame: Item? get() = part?.let { Item(0, page, it.center.x, it.center.y, it.width, it.height, Patch(0)) }

/** The frame of several objects on the screen. */
private fun List<Item>.around(zoom: Zoom, dp: Float): Rect = frame().let { Rect(zoom.toScreen(it.topLeft), zoom.toScreen(it.bottomRight)).inflate(6 * dp) }

/** The handles of that frame: its corners, and one to turn all of them. */
internal fun List<Item>.grips(zoom: Zoom, dp: Float): List<Handle> {
    val r = around(zoom, dp)
    val above = Offset(r.center.x, r.top - 30 * dp)
    return Hold.entries.filter { it.corner }.map { Handle(it, Offset(if (it.x < 0) r.left else r.right, if (it.y < 0) r.top else r.bottom)) } +
        Handle(null, if (above.y >= 14 * dp) above else Offset(above.x, r.bottom + 30 * dp))
}

internal fun Item.grips(zoom: Zoom, dp: Float): List<Handle> {
    val room = room(zoom.scale, dp)
    val wide = w * zoom.scale + 2 * room.width >= 88 * dp
    val high = h * zoom.scale + 2 * room.height >= 88 * dp
    // The sides of a small frame are too close to its corners; text has no corners to pull.
    val pulls = holds.filter { it.corner || look is Words || if (it.x == 0) wide else high }
        .map { Handle(it, onFrame(zoom, dp, it.x.toFloat(), it.y.toFloat())) }
    if (!turns) return pulls
    // Above it, or below if that is out of sight.
    val above = onFrame(zoom, dp, 0f, -1f, 30 * dp)
    val seen = above.y >= 14 * dp && above.x in 0f..zoom.frame.width && above.y <= zoom.frame.height
    return pulls + Handle(null, if (seen) above else onFrame(zoom, dp, 0f, 1f, 30 * dp))
}

/**
 * The page being edited with its objects. What stays still while a finger moves is in layers of
 * its own, so that a stroke doesn't draw the page again. [dot] shows how thick the pen is.
 */
@Composable
internal fun MarkupPage(model: MarkupModel, picture: PagePicture?, zoom: Zoom, enabled: Boolean, dot: Boolean, modifier: Modifier = Modifier) {
    val page = model.page
    // Apart from the pen's: only the rubber changes what is drawn already.
    var live by remember(page) { mutableStateOf<Stroke?>(null) }
    var rubbing by remember(page) { mutableStateOf<Stroke?>(null) }
    var picked by remember(page) { mutableStateOf<Pair<Offset, Int>?>(null) }
    val paper by rememberUpdatedState(picture?.bitmap)
    var area by remember(page) { mutableStateOf<Rect?>(null) }
    var guides by remember(page) { mutableStateOf<Snap?>(null) }
    LaunchedEffect(picture) { picture?.let { zoom.picture = Size(it.width, it.height); zoom.keep() } }

    // Photos and signatures are read off the main thread; then the objects are drawn again.
    var read by remember { mutableIntStateOf(0) }
    val looks = model.marks.on(page).map { it.look }.filter { it is Photo || it is Signed }
    LaunchedEffect(looks) {
        if (looks.isNotEmpty() && withContext(Dispatchers.IO) { model.art.load(looks) }) read++
    }

    Box(
        modifier.fillMaxSize().clipToBounds()
            .onSizeChanged { zoom.resize(it.toSize()) }
            .semantics {
                contentDescription = if (picture == null) "Page ${page + 1} is opening" else "Page ${page + 1}"
                if (model.placing != null) onClick("Put it in the middle of the page") { model.put(Offset(zoom.picture.width / 2, zoom.picture.height / 2)); true }
            }
            .pointerInput(model, zoom, enabled, page) {
                if (enabled) touches(model, zoom, { paper }, { live = it?.takeIf { s -> !s.erase }; rubbing = it?.takeIf { s -> s.erase } }, { area = it }, { guides = it }, { picked = it })
            },
        contentAlignment = Alignment.Center
    ) {
        if (picture == null) {
            CircularProgressIndicator()
            return@Box
        }
        Canvas(Modifier.fillMaxSize().graphicsLayer()) { paper(zoom, picture.bitmap) }
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            read
            objects(model, zoom, picture.bitmap, rubbing)
        }
        // Paper stays white in the dark.
        val marked = MaterialTheme.colorScheme.let { if (LocalDarkTheme.current) it.inversePrimary else it.primary }
        val turn = rememberVectorPainter(Icons.Outlined.Refresh)
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            live?.let { s -> onPage(zoom) { Art.stroke(it, s) } }
            (area ?: model.part)?.let { r ->
                val on = Rect(zoom.toScreen(r.topLeft), zoom.toScreen(r.bottomRight))
                drawRect(marked.copy(alpha = 0.15f), on.topLeft, on.size)
                if (area != null) drawRect(marked, on.topLeft, on.size, style = Line(1.5.dp.toPx()))
            }
            guides?.let { g ->
                g.across?.let { x -> zoom.toScreen(Offset(x, 0f)).x.let { drawLine(marked, Offset(it, 0f), Offset(it, size.height), 1.dp.toPx()) } }
                g.down?.let { y -> zoom.toScreen(Offset(0f, y)).y.let { drawLine(marked, Offset(0f, it), Offset(size.width, it), 1.dp.toPx()) } }
            }
            if (model.tool == MarkTool.PAGE_TEXT) model.pieces.orEmpty().forEach { p ->
                val shape = Path().also { path -> p.box.corners.map(zoom::toScreen).forEachIndexed { i, c -> if (i == 0) path.moveTo(c.x, c.y) else path.lineTo(c.x, c.y) }; path.close() }
                if (p == model.piece) drawPath(shape, marked.copy(alpha = 0.2f))
                drawPath(shape, marked, style = Line((if (p == model.piece) 2.dp else 1.dp).toPx()))
            }
            val chosen = model.marks.items.filter { it.id in model.selected && it.page == page }
            fun handles(of: List<Handle>) = grips(of, marked) { at ->
                val side = 16.dp.toPx()
                translate(at.x - side / 2, at.y - side / 2) { with(turn) { draw(Size(side, side), colorFilter = ColorFilter.tint(Color.White)) } }
            }
            val single = chosen.singleOrNull() ?: model.partFrame?.takeIf { area == null }
            single?.let { outline(it, zoom, marked, 1.5.dp.toPx()); handles(it.grips(zoom, density)) }
            if (chosen.size > 1) {
                chosen.forEach { outline(it, zoom, marked, 1.dp.toPx()) }
                val on = chosen.around(zoom, density)
                drawRect(marked, on.topLeft, on.size, style = Line(1.5.dp.toPx()))
                handles(chosen.grips(zoom, density))
            }
            // Above the finger, where it can be seen.
            picked?.let { (at, color) ->
                val middle = at.copy(y = if (at.y > 80.dp.toPx()) at.y - 56.dp.toPx() else at.y + 56.dp.toPx())
                drawCircle(Color(color), 22.dp.toPx(), middle)
                drawCircle(Color.White, 22.dp.toPx(), middle, style = Line(3.dp.toPx()))
                drawCircle(Color.Gray, 24.dp.toPx(), middle, style = Line(1.dp.toPx()))
            }
            if (dot) model.sketch?.let { s ->
                val r = s.brush.size * model.unit * zoom.scale / 2
                val color = if (s.target != null) Color.White else Color(s.brush.color.faded(if (s.covers) 1f else s.brush.opacity))
                drawCircle(color, r)
                drawCircle(Color.Gray, r, style = Line(1.dp.toPx()))
            }
        }
        // For TalkBack: every object can be found, chosen, moved, sized and turned without seeing it.
        model.marks.on(page).forEach { item -> key(item.id) { Unseen(item, model, zoom) } }
        if (model.tool == MarkTool.PAGE_TEXT) model.pieces.orEmpty().forEach { piece ->
            Box(Modifier.over(piece.box, zoom).semantics {
                contentDescription = piece.text?.let { "On the page: $it" } ?: "Picture on the page"
                role = Role.Button
                selected = piece == model.piece
                onClick("Choose") { model.piece = piece; true }
            })
        }
    }
}

/** As large as [item] on the screen, and in its place. */
private fun Modifier.over(item: Item, zoom: Zoom) = layout { m, _ ->
    val b = item.bounds
    val from = zoom.toScreen(b.topLeft)
    val w = (b.width * zoom.scale).roundToInt().coerceAtLeast(1)
    val h = (b.height * zoom.scale).roundToInt().coerceAtLeast(1)
    val p = m.measure(Constraints.fixed(w, h))
    layout(zoom.frame.width.roundToInt(), zoom.frame.height.roundToInt()) { p.place(from.x.roundToInt(), from.y.roundToInt()) }
}

@Composable
private fun Unseen(item: Item, model: MarkupModel, zoom: Zoom) = Box(
    Modifier.over(item, zoom)
        .semantics {
            contentDescription = item.label
            role = Role.Button
            selected = item.id in model.selected
            onClick("Choose") { if (model.tool == null) model.select(setOf(item.id)); true }
            fun way(label: String, x: Float, y: Float) = CustomAccessibilityAction(label) { model.move(listOf(item), Offset(x, y) * 10f); model.done(); true }
            fun size(label: String, by: Float) = CustomAccessibilityAction(label) { model.size(listOf(item), by, item.middle); model.done(); true }
            val size = listOf(size("Make larger", 1.2f), size("Make smaller", 1 / 1.2f))
            val turn = CustomAccessibilityAction("Turn right") { model.turn(item, item.angle + 15f); model.done(); true }
            customActions = listOf(way("Move left", -1f, 0f), way("Move right", 1f, 0f), way("Move up", 0f, -1f), way("Move down", 0f, 1f)) + size + listOfNotNull(turn.takeIf { item.turns })
        }
)

private fun DrawScope.paper(zoom: Zoom, bitmap: Bitmap?) {
    val at = zoom.corner
    val size = zoom.picture * zoom.scale
    drawRect(Color.White, at, size)
    bitmap?.let {
        drawImage(
            it.asImageBitmap(), dstOffset = IntOffset(at.x.roundToInt(), at.y.roundToInt()), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            filterQuality = FilterQuality.Medium
        )
    }
}

/** Draws in the page's points, and only on the page. */
private fun DrawScope.onPage(zoom: Zoom, draw: (android.graphics.Canvas) -> Unit) = drawIntoCanvas { c ->
    val canvas = c.nativeCanvas
    canvas.save()
    canvas.translate(zoom.corner.x, zoom.corner.y)
    canvas.scale(zoom.scale, zoom.scale)
    canvas.clipRect(0f, 0f, zoom.picture.width, zoom.picture.height)
    draw(canvas)
    canvas.restore()
}

private fun DrawScope.objects(model: MarkupModel, zoom: Zoom, bitmap: Bitmap?, rubbing: Stroke?) = onPage(zoom) { canvas ->
    model.art.draw(canvas, model.marks.on(model.page).map { model.rubbed(it, rubbing) }, zoom.picture, bitmap)
    model.sketch?.takeIf { it.target == null }?.strokes?.forEach { (page, s) -> if (page == model.page) Art.stroke(canvas, s) }
}

private fun DrawScope.outline(item: Item, zoom: Zoom, color: Color, width: Float) {
    val dp = density
    val path = Path()
    listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f).map { (x, y) -> item.onFrame(zoom, dp, x, y) }.forEachIndexed { i, c -> if (i == 0) path.moveTo(c.x, c.y) else path.lineTo(c.x, c.y) }
    path.close()
    drawPath(path, color, style = Line(width))
}

private fun DrawScope.grips(all: List<Handle>, color: Color, turn: DrawScope.(Offset) -> Unit) {
    for (g in all) if (g.hold == null) {
        drawCircle(color, 12.dp.toPx(), g.at)
        turn(g.at)
    } else {
        drawCircle(Color.White, 7.dp.toPx(), g.at)
        drawCircle(color, 7.dp.toPx(), g.at, style = Line(2.dp.toPx()))
    }
}

/**
 * All that fingers do on the page. One finger draws, drags a frame, pulls a handle or moves an
 * object, and moves the enlarged page if there is none of these; two always enlarge and move it.
 */
@OptIn(ExperimentalComposeUiApi::class)
private suspend fun PointerInputScope.touches(
    model: MarkupModel, zoom: Zoom, paper: () -> Bitmap?, onLive: (Stroke?) -> Unit, onArea: (Rect?) -> Unit, onGuides: (Snap?) -> Unit,
    onPicked: (Pair<Offset, Int>?) -> Unit
) {
    val dp = density
    var lastTap = 0L
    var lastAt = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val from = down.position
        val start = zoom.toPicture(from)
        val page = Rect(Offset.Zero, zoom.picture)
        val inside = page.contains(start)
        fun kept(p: Offset) = Offset(p.x.coerceIn(0f, page.right), p.y.coerceIn(0f, page.bottom))

        model.picking?.let { wanted ->
            // The colour under the finger, wherever it goes, until it is lifted.
            fun at(p: Offset): Int? = paper()?.let { model.art.colorAt(kept(zoom.toPicture(p)), model.marks.on(model.page), zoom.picture, it) }
            var last = from
            onPicked(at(last)?.let { last to it })
            do {
                val event = awaitPointerEvent()
                event.changes.firstOrNull { it.id == down.id }?.let { last = it.position }
                onPicked(at(last)?.let { last to it })
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            onPicked(null)
            at(last)?.let { model.picking = null; wanted.onColor(it) }
            return@awaitEachGesture
        }

        val drawing = model.sketch != null
        val framing = model.tool == MarkTool.BLUR || model.tool == MarkTool.SELECT
        val free = model.tool == null && !drawing
        val one = model.one?.takeIf { free && it.page == model.page }
        val group = model.marks.on(model.page).filter { free && it.id in model.selected }.takeIf { it.size > 1 }
        val part = model.partFrame
        val grip = ((one ?: part)?.grips(zoom, dp) ?: group?.grips(zoom, dp))?.let { grips ->
            val near = grips.minBy { (it.at - from).getDistance() }
            val off = (near.at - from).getDistance()
            // The middle of a small object moves it.
            near.takeIf { off <= 24 * dp && off < (zoom.toScreen((one ?: part)?.middle ?: group!!.frame().center) - from).getDistance() }
        }
        val near = 8 * dp / zoom.scale
        val hit = if (!free) null else one?.takeIf { it.isAt(start, near) || it.inside(start).let { p -> abs(p.x) <= it.w / 2 && abs(p.y) <= it.h / 2 } }
            ?: model.marks.on(model.page).lastOrNull { it.isAt(start, near) }

        var stroke = if (drawing && inside) model.stroke(start, paper()) else null
        var frame: Rect? = null
        // What is moved, as it was at first.
        var held: List<Item>? = null
        var dragging = false
        var two = false
        // A finger that rests on an object opens it; one that then moves on moves it.
        var rests = hit != null && grip == null && !(group != null && hit in group)
        var opened = false
        var time = down.uptimeMillis
        stroke?.let(onLive)

        do {
            var next = if (rests) withTimeoutOrNull((viewConfiguration.longPressTimeoutMillis - (time - down.uptimeMillis)).coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
            if (next == null) {
                rests = false
                opened = true
                hit?.let(model::open)
                next = awaitPointerEvent()
            }
            val event = next
            time = event.changes.first().uptimeMillis
            if (event.changes.count { it.pressed } > 1) {
                rests = false
                if (!two) {
                    two = true
                    // Two fingers never come down at once: a stroke that has just begun wasn't meant.
                    stroke?.let { s -> if (s.points.zipWithNext { a, b -> (b - a).getDistance() }.sum() * zoom.scale > 24 * dp) model.add(s) }
                    stroke = null; frame = null
                    onLive(null); onArea(null); onGuides(null)
                    model.done()
                }
                zoom.by(event.calculateZoom(), event.calculateCentroid(useCurrent = false), event.calculatePan())
                event.changes.forEach { if (it.positionChanged()) it.consume() }
                continue
            }
            val c = event.changes.firstOrNull { it.id == down.id } ?: continue
            if (two || !c.pressed) continue
            val s = stroke
            if (s != null) {
                val more = (c.historical.map { it.position } + c.position).map { kept(zoom.toPicture(it)) }.filter { it != s.points.last() }
                if (more.isNotEmpty()) { stroke = s.copy(points = s.points + more); onLive(stroke) }
                c.consume()
                continue
            }
            if (!dragging) {
                if ((c.position - from).getDistance() < viewConfiguration.touchSlop) continue
                dragging = true
                rests = false
                if (grip == null && hit != null) {
                    if (hit.id !in model.selected) model.select(setOf(hit.id))
                    // Nothing, if it was only the paper under a text that was open.
                    held = model.marks.items.filter { it.id in model.selected && it.page == model.page }.ifEmpty { null }
                }
            }
            val by = (c.position - from) / zoom.scale
            when {
                part != null && (grip != null || part.bounds.contains(start)) -> {
                    val to = kept(zoom.toPicture(c.position)) - kept(start)
                    model.frame((grip?.hold?.let { part.pulled(it, to, page.size) } ?: part.copy(x = part.x + to.x, y = part.y + to.y).movedIn(page.size)).bounds)
                }
                framing -> if (inside) {
                    val to = kept(zoom.toPicture(c.position))
                    frame = Rect(minOf(start.x, to.x), minOf(start.y, to.y), maxOf(start.x, to.x), maxOf(start.y, to.y)).also(onArea)
                }
                grip != null && one != null -> if (grip.hold != null) model.pull(one, grip.hold, by) else {
                    val middle = zoom.toScreen(one.middle)
                    fun way(p: Offset) = Math.toDegrees(atan2((p - middle).y, (p - middle).x).toDouble()).toFloat()
                    model.turn(one, one.angle + way(c.position) - way(grip.at))
                }
                grip != null && group != null -> {
                    val box = group.frame()
                    if (grip.hold != null) {
                        // The corner across from it stays.
                        val about = Offset(if (grip.hold.x < 0) box.right else box.left, if (grip.hold.y < 0) box.bottom else box.top)
                        val was = Offset(box.width * grip.hold.x, box.height * grip.hold.y)
                        model.size(group, ((was.x + by.x) * was.x + (was.y + by.y) * was.y) / was.getDistanceSquared().coerceAtLeast(1f), about)
                    } else {
                        val middle = zoom.toScreen(box.center)
                        fun way(p: Offset) = Math.toDegrees(atan2((p - middle).y, (p - middle).x).toDouble()).toFloat()
                        model.turn(group, way(c.position) - way(grip.at))
                    }
                }
                held != null -> {
                    val ids = held.map { it.id }.toSet()
                    val others = model.marks.on(model.page).filter { it.id !in ids }.map { it.bounds }
                    val guide = snap(held.frame().translate(by), page.size, others, 5 * dp / zoom.scale)
                    model.move(held, by + guide.by)
                    onGuides(guide)
                }
                else -> zoom.by(1f, c.position, c.position - c.previousPosition)
            }
            c.consume()
        } while (event.changes.any { it.pressed })

        stroke?.let(model::add)
        onLive(null); onArea(null); onGuides(null)
        frame?.let { if (model.tool == MarkTool.BLUR) model.blur(it) else if (model.framing) model.frame(it) else if (!model.selectIn(it)) model.say("There is nothing to select there. Drag a frame around the objects.") }
        if (dragging) model.done()
        if (dragging || two || drawing || framing || opened) return@awaitEachGesture

        when {
            model.placing != null -> if (inside) model.put(start)
            model.tool == MarkTool.PAGE_TEXT -> model.piece = model.pieces.orEmpty().filter { it.box.isAt(start, near) }.minByOrNull { it.w * it.h }
            hit != null -> if (one?.id == hit.id && hit.look is Words && hit.look.day == null) model.openPanel(Panel.TYPE) else model.select(setOf(hit.id))
            grip != null -> Unit
            down.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis && (from - lastAt).getDistance() < 48 * dp -> {
                if (zoom.level > 1f) zoom.reset() else zoom.by(2.5f, from)
                lastTap = 0L
            }
            else -> {
                model.select(emptySet())
                lastTap = down.uptimeMillis
                lastAt = from
            }
        }
    }
}
