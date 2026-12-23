package app.printjet.ui

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SquareFoot
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.printjet.Panes
import app.printjet.camera.CameraMode
import app.printjet.files.AutoFolder
import app.printjet.files.Kind
import app.printjet.measure.Drawing
import app.printjet.measure.Known
import app.printjet.measure.LengthUnit
import app.printjet.measure.MeasureModel
import app.printjet.measure.Measuring
import app.printjet.measure.Outline
import app.printjet.measure.Outline.Next
import app.printjet.measure.Place
import app.printjet.measure.Plane
import app.printjet.measure.SheetSize
import app.printjet.measure.Step
import app.printjet.measure.fits
import app.printjet.measure.size
import java.text.DecimalFormat
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lengths and areas in a photo: something of known size, then points on what is measured, then the drawing. */
@Composable
fun MeasureScreen(model: MeasureModel, host: ToolHost) {
    val now by model.now.collectAsState()
    val photo by model.photo.collectAsState()
    var leaving by rememberSaveable { mutableStateOf(false) }

    val leave = { if (now.given) host.back() else model.go(Step.PHOTO) }
    // Back goes one step back, and nothing is lost by it until the photo is left.
    val back = {
        when (now.step) {
            Step.PHOTO -> host.back()
            Step.KNOWN -> if (model.unsaved) leaving = true else leave()
            Step.POINTS -> model.go(Step.KNOWN)
            Step.RESULT -> model.go(Step.POINTS)
        }
    }
    BackHandler(enabled = now.step != Step.PHOTO, onBack = back)

    val picture = photo
    when {
        now.step == Step.PHOTO || picture == null -> PhotoStep(model, back)
        now.step == Step.KNOWN -> KnownStep(model, now, picture, back)
        now.step == Step.POINTS -> PointsStep(model, now, picture, back)
        else -> ResultStep(model, now, picture, host, back)
    }

    if (leaving) Ask("Leave this photo?", "The points you have set will be lost.", "Leave", { leaving = false }) { leaving = false; leave() }
}

@Composable
private fun Ask(title: String, text: String, yes: String, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onNo,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onYes) { Text(yes) } },
    dismissButton = { TextButton(onClick = onNo) { Text("Cancel") } }
)

@Composable
private fun PhotoStep(model: MeasureModel, back: () -> Unit) {
    val busy by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val pictures = rememberPictures(model::say, mode = CameraMode.AREA) { model.take(it.first()) }
    val choose = rememberFilePicker(setOf(Kind.PICTURE)) { model.open(it.first(), given = false) }
    ToolScaffold("Measure", back, busy) {
        ToolBody(Modifier.weight(1f)) {
            message?.let { MessageCard(it) { model.say(null) } }
            EmptyState(
                Icons.Outlined.SquareFoot, "Measure in a photo",
                "Put a sheet of A4, a bank card or something else of known size beside what you want to measure. Both must lie on the same flat surface. Then take a photo that shows all of it.",
                Modifier.fillMaxWidth()
            ) {
                Button(onClick = pictures.camera, enabled = !busy) { Text("Take a photo") }
                OutlinedButton(onClick = pictures.gallery, enabled = !busy) { Text("Choose from the gallery") }
                TextButton(onClick = choose, enabled = !busy) { Text("Choose a file") }
            }
        }
    }
}

/**
 * What is worked on, as large as it goes, with its controls below; in a wide window they stand
 * beside it. They never take more than about half of the height, and scroll when they need more.
 */
@Composable
private fun ColumnScope.Stage(picture: @Composable (Modifier) -> Unit, controls: @Composable ColumnScope.() -> Unit, footer: @Composable () -> Unit) {
    val layout = LocalWindowLayout.current
    if (layout.panes == Panes.SIDE_BY_SIDE) {
        Row(Modifier.weight(1f).windowInsetsPadding(WindowInsets.navigationBars)) {
            picture(Modifier.width(layout.firstEnd.dp).fillMaxHeight())
            Column(Modifier.padding(start = (layout.secondStart - layout.firstEnd).dp).weight(1f)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), content = controls)
                footer()
            }
        }
    } else {
        BoxWithConstraints(Modifier.weight(1f)) {
            val most = maxHeight * 0.45f
            Column {
                picture(Modifier.weight(1f))
                Column(Modifier.heightIn(max = most).verticalScroll(rememberScrollState()).centredColumn(), content = controls)
            }
        }
        footer()
    }
}

// The known thing.

@Composable
private fun KnownStep(model: MeasureModel, now: Measuring, photo: Bitmap, back: () -> Unit) {
    val known by model.known.collectAsState()
    val message by model.message.collectAsState()
    var typing by rememberSaveable { mutableStateOf(false) }
    val corners = now.corners ?: return
    val image = remember(photo) { photo.asImageBitmap() }

    ToolScaffold("Known size", back) {
        Stage(
            picture = { CropFrame(image, corners, model::setCorners, it, "Photo with a frame for ${known.kind.noun}") },
            controls = {
                message?.let { Box(Modifier.padding(horizontal = 16.dp)) { MessageCard(it) { model.say(null) } } }
                val what = "Put the frame's corners on those of ${known.kind.noun}. It must lie on the same flat surface as what you measure."
                val odd = "The frame has another shape than ${known.kind.noun}. Check its corners and the size."
                val wrong = now.set && !known.fits(corners, photo.size, now.lens)
                Tip(if (wrong) odd else what, listOf(what, odd), if (wrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (k in listOf(Known.A4, Known.LETTER, Known.CARD)) {
                        FilterChip(selected = known == k, onClick = { model.choose(k) }, label = { Text(k.kind.title) })
                    }
                    FilterChip(selected = known.kind == Known.Kind.OWN, onClick = { typing = true }, label = { Text(Known.Kind.OWN.title) })
                }
                if (known.long > known.short) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val across = model.liesAcross(now, photo)
                    val sides = listOf(known.long to known.short, known.short to known.long).map { (upper, side) -> "Upper edge ${plain(upper)}, side ${plain(side)}" }
                    Roomy(sides[if (across) 0 else 1], sides, modifier = Modifier.weight(1f))
                    TextButton(onClick = model::swapSides) { Text("Swap") }
                }
            },
            footer = {
                ToolFooter(known.kind.title, null) {
                    Button(onClick = { model.go(Step.POINTS) }, enabled = now.set) { Text("Next") }
                }
            }
        )
    }

    if (typing) OwnSizeDialog(model.ownSize(), { typing = false }) { model.choose(it); typing = false }
}

/** "29.7 cm", or in inches where they are used. */
private fun plain(metres: Double): String {
    val inches = inInches()
    val value = DecimalFormat("0.##").format(metres * if (inches) INCHES else 100.0)
    return if (inches) "$value in" else "$value cm"
}

private fun inInches() = Locale.getDefault().country == "US"

private const val INCHES = 1 / 0.0254

@Composable
internal fun OwnSizeDialog(before: Known?, onDismiss: () -> Unit, onSize: (Known) -> Unit) {
    var size by remember { mutableStateOf(before) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Own size") },
        text = { OwnSizeFields(before) { size = it } },
        confirmButton = { TextButton(onClick = { size?.let(onSize) }, enabled = size != null) { Text("Use") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** With a comma or a point, in the digits of any language. */
private fun numberOf(typed: String): Double? =
    typed.trim().map { c -> c.digitToIntOrNull()?.digitToChar() ?: if (c in ",٫") '.' else c }.joinToString("").toDoubleOrNull()

/** Two sides to type; [onSize] gets the size, or null while it isn't one. */
@Composable
internal fun OwnSizeFields(before: Known?, onSize: (Known?) -> Unit) {
    val each = if (inInches()) INCHES else 100.0
    fun shown(metres: Double?) = metres?.let { DecimalFormat("0.##").format(it * each) }.orEmpty()
    fun typed(s: String) = numberOf(s)?.let { it / each }?.takeIf { it in Known.SIDES }
    var sides by rememberSaveable { mutableStateOf(listOf(shown(before?.short), shown(before?.long))) }
    LaunchedEffect(sides) {
        val (a, b) = sides.map(::typed)
        onSize(if (a != null && b != null) Known.own(a, b) else null)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Anything flat with four right angles will do: a book, a tile, a box.")
        listOf("One side", "The other side").forEachIndexed { i, label ->
            OutlinedTextField(
                value = sides[i], onValueChange = { s -> sides = sides.toMutableList().also { it[i] = s } },
                label = { Text(label) }, suffix = { Text(if (inInches()) "in" else "cm") }, singleLine = true,
                isError = sides[i].isNotBlank() && typed(sides[i]) == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun Tip(text: String, others: List<String>, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Roomy(text, others, color, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Modifier.semantics { liveRegion = LiveRegionMode.Polite })

/**
 * [text] with room for the longest of the [others] that can stand here: the photo above gets the
 * rest of the height, and would move under the finger if a sentence took more or less of it.
 */
@Composable
private fun Roomy(text: String, others: List<String>, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, modifier: Modifier = Modifier, itself: Modifier = Modifier) = Box(modifier) {
    val style = MaterialTheme.typography.bodyMedium
    for (other in others) Text(other, style = style, modifier = Modifier.alpha(0f).clearAndSetSemantics {})
    Text(text, style = style, color = color, modifier = itself)
}

// The points.

@Composable
private fun PointsStep(model: MeasureModel, now: Measuring, photo: Bitmap, back: () -> Unit) {
    val known by model.known.collectAsState()
    val unit by model.unit.collectAsState()
    val image = remember(photo) { photo.asImageBitmap() }
    val plane = remember(now.corners, now.across, known, photo) { model.plane(now, known, photo) }
    val outline = now.outline
    val zoom = rememberZoom(8f)
    val haptics = LocalHapticFeedback.current

    // In the photo's pixels, so that it stays on what it shows; in the middle at first.
    var aim by remember(photo) { mutableStateOf(Offset(photo.width / 2f, photo.height / 2f)) }
    var dragging by remember { mutableStateOf(false) }
    /** As a place in the photo, and one that shows: an enlarged photo can be moved away under the pointer. */
    fun seen(onScreen: Offset): Offset = zoom.toPicture(Offset(onScreen.x.coerceIn(0f, zoom.frame.width), onScreen.y.coerceIn(0f, zoom.frame.height)))
        .let { Offset(it.x.coerceIn(0f, photo.width.toFloat()), it.y.coerceIn(0f, photo.height.toFloat())) }
    val density = LocalDensity.current
    val free = if (zoom.frame.isEmpty()) aim else seen(zoom.toScreen(aim))
    val near = outline.near(free, with(density) { SNAP.toPx() } / zoom.scale)
    val pointer = near ?: free
    val next = outline.next(pointer, plane)
    val live = outline.live(pointer, plane)

    // Felt when the pointer jumps onto a point, but not over and over.
    var felt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(near) {
        val t = SystemClock.uptimeMillis()
        // The point just set is where the pointer still is: that was felt already.
        if (near != null && t - felt > 3000) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            felt = t
        }
    }

    ToolScaffold("Measure", back, actions = {
        IconButton(onClick = { model.showLengths(!now.lengths) }, enabled = outline.spots.size > 1) {
            Icon(if (now.lengths) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = if (now.lengths) "Hide lengths" else "Show lengths")
        }
        IconButton(onClick = model::deleteAll, enabled = outline.spots.isNotEmpty()) { Icon(Icons.Outlined.DeleteSweep, contentDescription = "Delete all points") }
        IconButton(onClick = model::undo, enabled = outline.spots.isNotEmpty() || now.deleted != null) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
    }) {
        val color = MaterialTheme.colorScheme.primary
        val on = MaterialTheme.colorScheme.onPrimary
        val measurer = rememberTextMeasurer()
        // Very large words would hide what they are about.
        val style = MaterialTheme.typography.labelLarge.let { it.copy(color = on, fontSize = it.fontSize * (minOf(density.fontScale, 1.3f) / density.fontScale), lineHeight = TextUnit.Unspecified) }
        val latest by rememberUpdatedState(free)
        Stage(
            picture = { modifier ->
                ZoomPicture(
                    image, "Photo with ${count(outline.spots.size)}",
                    modifier.pointerInput(zoom) {
                        // One finger pushes the pointer from anywhere, so it is never under the finger.
                        awaitEachGesture {
                            val first = awaitFirstDown(requireUnconsumed = false)
                            val from = zoom.toScreen(latest)
                            var moved = false
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } > 1) break
                                val finger = event.changes.firstOrNull { it.id == first.id } ?: break
                                if (!finger.pressed) break
                                val far = finger.position - first.position
                                if (!moved && far.getDistance() < viewConfiguration.touchSlop) continue
                                moved = true
                                dragging = true
                                finger.consume()
                                aim = seen(from + far)
                            }
                            dragging = false
                        }
                    },
                    zoom, canMove = false, margin = 8.dp,
                    onTap = { aim = it },
                    over = {
                        val ends = outline.spots.map { it.at } + if (outline.closed) listOf(outline.spots.first().at) else emptyList()
                        val running = live?.let { outline.spots.last().at to plane.toPhoto(it) }
                        fun lines(place: (Offset) -> Offset) {
                            for ((a, b) in ends.zipWithNext() + listOfNotNull(running)) line(place(a), place(b), color, on)
                            for (s in outline.spots) dot(place(s.at), color, on)
                        }
                        lines(zoom::toScreen)
                        if (now.lengths) ends.zipWithNext().zip(outline.lengths(plane)).forEach { (l, metres) ->
                            // None for a line that has an end off the surface.
                            if (metres != null) length(unit.length(metres), zoom.toScreen(l.first), zoom.toScreen(l.second), measurer, style, color)
                        }
                        if (running != null) outline.liveLength(plane, live).takeIf { it > SHORT }
                            ?.let { length(unit.length(it, 1), zoom.toScreen(running.first), zoom.toScreen(running.second), measurer, style, color) }
                        if (!outline.closed) {
                            val at = zoom.toScreen(pointer)
                            pointer(at, color, on, if (next == Next.NOTHING) 0.5f else 1f)
                            if (dragging) lens(image, pointer, at, zoom, color) { place -> lines(place) }
                        }
                    }
                )
            },
            controls = { Tip(tip(outline, next, plane.at(pointer) != null, near != null, lost = outline.places(plane) == null), PointTips.all) },
            footer = {
                PointsBar(
                    what = live?.let { unit.length(outline.liveLength(plane, it)) },
                    canAdd = next != Next.NOTHING,
                    onAdd = {
                        if (next == Next.START || next == Next.ADD) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            felt = SystemClock.uptimeMillis()
                        }
                        model.plus(pointer, plane)
                    },
                    onNext = if (outline.spots.size > 1) ({ model.go(Step.RESULT) }) else null
                )
            }
        )
    }
}

private fun Outline.liveLength(plane: Plane, live: Place): Double = plane.at(spots.last().at)?.to(live) ?: 0.0

private fun count(points: Int) = when (points) { 0 -> "no points"; 1 -> "1 point"; else -> "$points points" }

private object PointTips {
    const val LOST = "A point isn't on the flat surface any more. Go back and check the frame."
    const val CLOSED = "The shape is closed. Tap Next for its area."
    const val BEYOND = "The flat surface doesn't reach this far. Aim lower."
    const val START = "Aim at the first point: tap the photo, or drag to be exact. Then tap +."
    const val CARRY_ON = "Tap + to go on from this point."
    const val STOPPED = "Go to an end of the line to go on from there."
    const val CLOSE = "Tap + to close the shape."
    const val STOP = "Aim at the next point, or tap + here to end the line."
    const val TOO_LONG = "All lines together can be 100 m long at most."
    const val TOO_FEW = "Set one more point before you close the shape."
    const val MORE = "Set the next point with +. The first point closes the shape."
    const val NEXT = "Aim at the next point and tap +."

    val all = listOf(LOST, CLOSED, BEYOND, START, CARRY_ON, STOPPED, CLOSE, STOP, TOO_LONG, TOO_FEW, MORE, NEXT)
}

private fun tip(outline: Outline, next: Next, onSurface: Boolean, near: Boolean, lost: Boolean): String = when {
    lost -> PointTips.LOST
    outline.closed -> PointTips.CLOSED
    !onSurface -> PointTips.BEYOND
    next == Next.START -> PointTips.START
    next == Next.CARRY_ON -> PointTips.CARRY_ON
    !outline.drawing -> PointTips.STOPPED
    next == Next.CLOSE -> PointTips.CLOSE
    next == Next.STOP -> PointTips.STOP
    next == Next.NOTHING && !(near && outline.spots.size == 2) -> PointTips.TOO_LONG
    next == Next.NOTHING -> PointTips.TOO_FEW
    outline.spots.size > 2 -> PointTips.MORE
    else -> PointTips.NEXT
}

/** The live length, +, and Next once there is a line. + stays in the middle, whatever is beside it. */
@Composable
private fun PointsBar(what: String?, canAdd: Boolean, onAdd: () -> Unit, onNext: (() -> Unit)?) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.windowInsetsPadding(WindowInsets.navigationBars).centredColumn().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Never a second line: the bar would grow and move the photo. Large text stops where a long length still fits.
            val style = MaterialTheme.typography.titleMedium
            val scale = LocalDensity.current.fontScale
            Text(what.orEmpty(), style = style, fontSize = style.fontSize * (minOf(scale, 1.4f) / scale), maxLines = 1, softWrap = false, modifier = Modifier.weight(1f))
            FilledIconButton(onClick = onAdd, enabled = canAdd, modifier = Modifier.padding(horizontal = 8.dp).size(56.dp)) {
                Icon(Icons.Filled.Add, contentDescription = "Set a point", modifier = Modifier.size(28.dp))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (onNext != null) Button(onClick = onNext) { Text("Next", maxLines = 1) }
            }
        }
    }
}

private fun DrawScope.line(a: Offset, b: Offset, color: Color, edge: Color) {
    drawLine(edge, a, b, 5.dp.toPx(), StrokeCap.Round)
    drawLine(color, a, b, 2.5.dp.toPx(), StrokeCap.Round)
}

private fun DrawScope.dot(at: Offset, color: Color, edge: Color) {
    drawCircle(edge, 6.dp.toPx(), at)
    drawCircle(color, 4.5.dp.toPx(), at)
}

/** A ring with a cross whose middle is free, so that what is aimed at can be seen. */
private fun DrawScope.pointer(at: Offset, color: Color, edge: Color, alpha: Float) {
    val r = 14.dp.toPx()
    for ((c, w) in listOf(edge to 4.5.dp.toPx(), color to 2.dp.toPx())) {
        drawCircle(c, r, at, alpha, Stroke(w))
        for (d in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) drawLine(c, at + d * (r * 0.4f), at + d * (r * 1.4f), w, alpha = alpha)
    }
}

/** A length on the middle of its line. */
private fun DrawScope.length(words: String, a: Offset, b: Offset, measurer: TextMeasurer, style: TextStyle, color: Color) {
    val text = measurer.measure(words, style, softWrap = false, maxLines = 1)
    val (w, h) = text.size.width + 12.dp.toPx() to text.size.height + 4.dp.toPx()
    val corner = (a + b) / 2f - Offset(w / 2, h / 2)
    drawRoundRect(color, corner, Size(w, h), CornerRadius(h / 2))
    drawText(text, topLeft = corner + Offset(6.dp.toPx(), 2.dp.toPx()))
}

/** What is under the pointer, larger: right at the top, or left when the pointer is there. */
private fun DrawScope.lens(picture: ImageBitmap, under: Offset, pointer: Offset, zoom: Zoom, color: Color, lines: (place: (Offset) -> Offset) -> Unit) {
    val radius = 56.dp.toPx()
    val edge = 12.dp.toPx() + radius
    val right = !(pointer.y < edge * 2.2f && pointer.x > size.width / 2)
    val centre = Offset(if (right) size.width - edge else edge, edge)
    val scale = zoom.scale * 3
    fun inLens(p: Offset) = centre + (p - under) * scale
    val lens = Path().apply { addOval(Rect(centre, radius)) }
    drawPath(lens, Color.Black)
    clipPath(lens) {
        val corner = inLens(Offset.Zero)
        drawImage(
            picture, dstOffset = IntOffset(corner.x.roundToInt(), corner.y.roundToInt()),
            dstSize = IntSize((picture.width * scale).roundToInt(), (picture.height * scale).roundToInt())
        )
        lines(::inLens)
        for (d in listOf(Offset(radius, 0f), Offset(0f, radius))) for ((c, w) in listOf(Color.White to 3.dp.toPx(), color to 1.dp.toPx())) drawLine(c, centre - d, centre + d, w)
    }
    drawPath(lens, color, style = Stroke(2.dp.toPx()))
}

/** How near the pointer jumps onto a point; the live line shows its length when longer than [SHORT] metres. */
private val SNAP = 16.dp
private const val SHORT = 0.2

// The drawing.

@Composable
private fun ResultStep(model: MeasureModel, now: Measuring, photo: Bitmap, host: ToolHost, back: () -> Unit) {
    val known by model.known.collectAsState()
    val unit by model.unit.collectAsState()
    val size by model.size.collectAsState()
    val asPicture by model.asPicture.collectAsState()
    val message by model.message.collectAsState()
    var deleting by rememberSaveable { mutableStateOf(false) }

    val drawing = remember(now, known, photo, unit, size) { model.drawing() }
    val output = rememberOutput(host, model::say, { listOf(model.fileName()) }, listOfNotNull(now.from), AutoFolder.AREA, canReplace = false, onSaved = model::wasSaved) { model.make() }
    val making = output.working
    val can = drawing != null && !making
    // Leaving this step stops what is being made.
    var stopping by remember(making) { mutableStateOf(false) }
    val stepBack = { if (making) stopping = true else back() }
    BackHandler(onBack = stepBack)

    ToolScaffold("Measurement", stepBack, making, actions = {
        IconButton(onClick = output.share, enabled = can) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
    }) {
        Stage(
            picture = { Sheet(drawing, it) },
            controls = {
                message?.let { Box(Modifier.padding(horizontal = 16.dp)) { MessageCard(it) { model.say(null) } } }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    ChoiceButton(Icons.Outlined.Straighten, "Unit", LengthUnit.entries.map { it to it.title }, unit, !making, model::setUnit)
                    DrawingButton(Icons.Outlined.Rotate90DegreesCw, "Turn", enabled = !making, onClick = model::turn)
                    ChoiceButton(Icons.Outlined.AspectRatio, "Size", SheetSize.entries.map { it to it.title }, size, !making, model::setSize)
                    ChoiceButton(Icons.Outlined.Description, "Type", listOf(false to "PDF", true to "Picture (JPG)"), asPicture, !making, model::setAsPicture)
                    DrawingButton(Icons.Outlined.DeleteOutline, "Delete", enabled = !making) { deleting = true }
                }
            },
            footer = {
                ToolFooter(if (making) "Making the file…" else size.title, if (asPicture) "Picture" else "PDF") {
                    OutlinedButton(onClick = output::print, enabled = can) { Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp)) }
                    SaveButton(output, can)
                }
            }
        )
    }

    if (deleting) Ask("Delete this drawing?", "Its points go too. The photo stays, so you can measure again.", "Delete", { deleting = false }) { deleting = false; model.deleteDrawing() }
    if (stopping) Ask("Go back now?", "The file isn't finished yet, and going back stops it.", "Go back", { stopping = false }, back)
}

/** The drawing on its sheet, as large as there is room. */
@Composable
private fun Sheet(drawing: Drawing?, modifier: Modifier) = Box(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
    if (drawing == null) {
        Text("These points can't be measured. Go back and check the frame.", textAlign = TextAlign.Center)
        return@Box
    }
    // A new sheet comes when it is drawn; until then the old one stays.
    val shown by produceState<ImageBitmap?>(null, drawing) { value = withContext(Dispatchers.Default) { runCatching { drawing.picture(150f) }.getOrNull()?.asImageBitmap() } }
    shown?.let { b ->
        Surface(shape = RoundedCornerShape(2.dp), color = Color.White, shadowElevation = 3.dp, modifier = Modifier.aspectRatio(b.width / b.height.toFloat())) {
            Image(b, contentDescription = drawing.description, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun DrawingButton(icon: ImageVector, label: String, description: String? = null, enabled: Boolean = true, onClick: () -> Unit) = TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 56.dp).widthIn(min = 64.dp)) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = if (description == null) Modifier else Modifier.semantics { contentDescription = description })
    }
}

/** An [ActionButton] with a menu; the one that is chosen has a tick. */
@Composable
private fun <T> ChoiceButton(icon: ImageVector, label: String, options: List<Pair<T, String>>, selected: T, enabled: Boolean, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        DrawingButton(icon, label, "$label: ${options.first { it.first == selected }.second}", enabled) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((value, title) in options) DropdownMenuItem(
                text = { Text(title) },
                trailingIcon = { if (value == selected) Icon(Icons.Filled.Check, contentDescription = "Chosen") },
                onClick = { open = false; onSelect(value) }
            )
        }
    }
}
