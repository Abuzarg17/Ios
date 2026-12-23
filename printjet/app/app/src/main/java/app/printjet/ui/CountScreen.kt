package app.printjet.ui

import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PhotoSizeSelectLarge
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.printjet.camera.CameraMode
import app.printjet.count.CountKind
import app.printjet.count.CountModel
import app.printjet.count.CountPage
import app.printjet.count.CountQuestion
import app.printjet.count.CountState
import app.printjet.count.CountStep
import app.printjet.count.Editing
import app.printjet.count.Marks
import app.printjet.count.Photo
import app.printjet.count.preview
import app.printjet.files.AutoFolder
import app.printjet.files.DocNames
import app.printjet.files.Kind
import app.printjet.scan.ScanImaging
import kotlin.math.ceil
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Counting things of one kind in a photo, with the AI: the photo, one of them as the example, the marks, the page. */
@Composable
fun CountScreen(model: CountModel, host: ToolHost) {
    val s by model.state.collectAsState()
    val busy by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val question by model.question.collectAsState()
    val nothing by model.nothing.collectAsState()
    var specify by rememberSaveable { mutableStateOf(false) }
    val leave = { if (model.arrow()) host.back() }
    val stepBack = { if (!model.back()) host.back() }
    BackHandler(onBack = stepBack)
    val photo = s.photo

    if (photo == null) StartStep(s, busy, message, model, leave)
    else if (s.step == CountStep.PAGE) PageStep(s, photo, message, model, host, leave, stepBack)
    else ToolScaffold("Count", leave, actions = { if (busy == null) PhotoActions(s, model) { specify = true } }) {
        PhotoStep(s, photo, busy, message, model)
    }

    if (specify) SpecifySheet(onCount = { specify = false; model.count(it) }, onDismiss = { specify = false })
    if (nothing) AlertDialog(
        onDismissRequest = model::nothingSeen,
        title = { Text("Nothing was found") },
        text = {
            Text(
                when {
                    s.marks.isNotEmpty() -> "The AI saw nothing in the photo that fits these details. The marks stay as they were."
                    s.kind == CountKind.OTHER -> "The AI saw nothing like the one in the frame. Set marks by hand, or go back and put the frame closely around one whole thing."
                    else -> "The AI saw no ${s.kind.title.lowercase()} in this photo. Set marks by hand, or go back and choose another kind."
                }
            )
        },
        confirmButton = { TextButton(onClick = model::nothingSeen) { Text("OK") } }
    )
    question?.let { Question(it, s, onYes = { answer(it, model, host) }, onNo = { model.ask(null) }) }
}

private fun answer(question: CountQuestion, model: CountModel, host: ToolHost) {
    model.ask(null)
    when (question) {
        CountQuestion.CLOSE -> host.back()
        CountQuestion.BACK -> model.leaveResult()
        CountQuestion.NEW_PHOTO, CountQuestion.DELETE -> model.startAgain()
        CountQuestion.ANOTHER -> model.openWaiting()
    }
}

@Composable
private fun Question(question: CountQuestion, s: CountState, onYes: () -> Unit, onNo: () -> Unit) {
    val marks = "The marks and the total are lost."
    val (title, text, yes) = when (question) {
        CountQuestion.CLOSE -> Triple("Leave without saving?", marks, "Leave")
        CountQuestion.BACK -> Triple("Go back?", marks + if (s.kind == CountKind.OTHER) " You can move the frame and count again." else " You can count again with the same photo.", "Go back")
        CountQuestion.NEW_PHOTO -> Triple("Take another photo?", if (s.from == null) "PrintJet doesn't keep this one." else "This one stays where it was picked.", "Another photo")
        CountQuestion.ANOTHER -> Triple("Open the new picture?", "This count isn't saved yet. $marks", "Open it")
        CountQuestion.DELETE -> Triple("Delete this page?", "$marks The photo goes from here too.", "Delete")
    }
    AlertDialog(
        onDismissRequest = onNo,
        title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = onYes) { Text(yes) } },
        dismissButton = { TextButton(onClick = onNo) { Text("Cancel") } }
    )
}

/** What to count, and where the photo comes from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StartStep(s: CountState, busy: String?, message: String?, model: CountModel, onBack: () -> Unit) {
    val pictures = rememberPictures(model::say, mode = CameraMode.COUNT) { model.taken(it.first()) }
    val choose = rememberFilePicker(setOf(Kind.PICTURE)) { model.choose(it.first()) }
    ToolScaffold("Count", onBack, busy != null) {
        ToolBody(Modifier.weight(1f)) {
            message?.let { MessageCard(it) { model.say(null) } }
            SectionHeader("What do you want to count?")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in CountKind.entries) FilterChip(k == s.kind, { model.setKind(k) }, { Text(k.title) })
            }
            Text(
                if (s.kind == CountKind.OTHER) "Photograph the things, then tap one of them. PrintJet finds all that are like it and marks them."
                else "Photograph the ${s.kind.title.lowercase()}. PrintJet finds and marks them at once.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(pictures.camera, Modifier.fillMaxWidth(), enabled = busy == null) { IconAndText(Icons.Outlined.PhotoCamera, "Take a photo") }
                OutlinedButton(choose, Modifier.fillMaxWidth(), enabled = busy == null) { IconAndText(Icons.Outlined.PhotoLibrary, "Choose a picture") }
            }
            Text("The photo is sent to the AI to count.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun IconAndText(icon: ImageVector, text: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(text)
}

@Composable
private fun PhotoActions(s: CountState, model: CountModel, onSpecify: () -> Unit) {
    if (s.step != CountStep.RESULT) {
        IconButton(onClick = { model.ask(CountQuestion.NEW_PHOTO) }) { Icon(Icons.Outlined.Delete, contentDescription = "Take another photo") }
        return
    }
    if (s.kind == CountKind.OTHER) IconButton(onClick = onSpecify) { Icon(Icons.Outlined.Edit, contentDescription = "Specify details") }
    val off = IconButtonDefaults.filledIconToggleButtonColors(containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurfaceVariant, checkedContentColor = MaterialTheme.colorScheme.onPrimary)
    FilledIconToggleButton(s.editing == Editing.REMOVE, { model.edit(Editing.REMOVE) }, colors = off) { Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = "Remove marks") }
    FilledIconToggleButton(s.editing == Editing.ADD, { model.edit(Editing.ADD) }, colors = off) { Icon(Icons.Outlined.AddCircleOutline, contentDescription = "Add marks") }
    IconButton(onClick = model::undo, enabled = s.before.isNotEmpty()) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
}

private fun hint(s: CountState) = when (s.step) {
    CountStep.PHOTO -> if (s.kind == CountKind.OTHER) "Tap one to show what to count." else "Tap Count to find the ${s.kind.title.lowercase()}."
    CountStep.FRAME -> "Fit the frame around it, then tap Count."
    else -> when (s.editing) {
        Editing.NONE -> "Not right yet? Correct it with + and −."
        Editing.ADD -> "Tap where a mark is missing."
        Editing.REMOVE -> "Tap a mark, or swipe over several."
    }
}

private fun things(n: Int) = if (n == 1) "1 object" else "$n objects"

/** The photo with what is on it, from tapping the example to correcting the marks. */
@Composable
private fun ColumnScope.PhotoStep(s: CountState, photo: Photo, busy: String?, message: String?, model: CountModel) {
    val zoom = rememberZoom()
    var swept by remember(s.marks, s.editing) { mutableStateOf(emptySet<Int>()) }
    var sure by remember(s.marks, s.editing) { mutableStateOf(false) }

    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        message?.let { MessageCard(it) { model.say(null) } }
        Text(
            if (busy != null) "This can take a moment." else hint(s), Modifier.fillMaxWidth().heightIn(min = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center
        )
    }
    // With large text only the buttons have room beside each other; what to do stands above the photo.
    val narrow = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 300
    Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Stage(s, photo, zoom, swept, busy == null, model, onSwept = { swept = it }, onAsk = { sure = true })
        if (busy != null) Working(busy, model::cancel)
    }
    when (s.step) {
        CountStep.PHOTO -> ToolFooter(if (narrow) "" else "What to count", null) {
            MenuChoice(CountKind.entries.map { it to it.title }, s.kind) { if (busy == null) model.setKind(it) }
            if (s.kind != CountKind.OTHER) Button(onClick = { model.count() }, enabled = busy == null) { Text("Count") }
        }
        CountStep.FRAME -> ToolFooter(if (narrow) "" else "One example", null) {
            TextButton(onClick = { model.back() }, enabled = busy == null) { Text("Another one") }
            Button(onClick = { model.count() }, enabled = busy == null) { Text("Count") }
        }
        else -> ToolFooter(things(s.marks.size), s.kind.title.takeIf { s.kind != CountKind.OTHER }, lines = 2) {
            Button(onClick = model::toPage, enabled = busy == null) { Text("Next") }
        }
    }

    if (sure) AlertDialog(
        onDismissRequest = { swept = emptySet(); sure = false },
        title = { Text(if (swept.size == 1) "Remove this mark?" else "Remove ${swept.size} marks?") },
        text = { Text("The total goes down to ${s.marks.size - swept.size}.") },
        confirmButton = { TextButton(onClick = { model.remove(swept) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { swept = emptySet(); sure = false }) { Text("Cancel") } }
    )
}

@Composable
private fun Working(what: String, onCancel: () -> Unit) = Surface(Modifier.fillMaxSize(), color = Color.Black.copy(alpha = 0.5f)) {
    Box(contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("$what…", Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge)
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun photoPicture(photo: Photo): ImageBitmap? = produceState<ImageBitmap?>(null, photo) {
    value = withContext(Dispatchers.IO) { runCatching { ScanImaging.decodeSampled(photo.file, SCREEN_EDGE)?.asImageBitmap() }.getOrNull() }
}.value

@Composable
private fun Stage(s: CountState, photo: Photo, zoom: Zoom, swept: Set<Int>, enabled: Boolean, model: CountModel, onSwept: (Set<Int>) -> Unit, onAsk: () -> Unit) {
    val picture = photoPicture(photo) ?: return
    val size = Size(photo.width.toFloat(), photo.height.toFloat())
    val mode = if (!enabled) null else when (s.step) {
        CountStep.PHOTO -> if (s.kind == CountKind.OTHER) Mode.TAP else null
        CountStep.FRAME -> Mode.FRAME
        else -> when (s.editing) { Editing.NONE -> null; Editing.ADD -> Mode.ADD; Editing.REMOVE -> Mode.REMOVE }
    }
    // The finger's code goes on while the marks change, and with them what these two do.
    val now by rememberUpdatedState(s)
    val sweep by rememberUpdatedState(onSwept)
    val ask by rememberUpdatedState(onAsk)
    val density = LocalDensity.current.density

    // A small example is brought near enough to take hold of its corners. The result is seen whole
    // again, and so is the photo for another example, if it was before.
    var whole by remember { mutableStateOf(false) }
    LaunchedEffect(s.step, zoom.frame.isEmpty()) {
        val f = now.frame
        if (s.step == CountStep.RESULT || s.step == CountStep.PHOTO && whole) zoom.reset()
        else if (s.step == CountStep.FRAME && f != null && !zoom.frame.isEmpty()) {
            whole = zoom.level == 1f
            zoom.by((NEAR.value * density / (min(f.width, f.height) * zoom.scale)).coerceAtLeast(1f), zoom.toScreen(f.center))
            zoom.by(1f, Offset.Zero, Offset(zoom.frame.width / 2, zoom.frame.height / 2) - zoom.toScreen(f.center))
        }
    }

    ZoomPicture(
        picture,
        when (s.step) {
            CountStep.PHOTO -> "Photo"
            CountStep.FRAME -> "Photo with a frame around the example"
            else -> "Photo with ${if (s.marks.size == 1) "1 mark" else "${s.marks.size} marks"}"
        },
        if (mode == null) Modifier else Modifier.semantics {
            // The photo can't be explored with TalkBack; what is held in the middle can be the example.
            if (mode == Mode.TAP) customActions = listOf(CustomAccessibilityAction("Use the thing in the middle") { model.tap(photo.area.center); true })
        }.pointerInput(mode, zoom, photo) {
            fun onPhoto(at: Offset, then: (Offset) -> Unit) = zoom.toPicture(at).let { if (photo.area.contains(it)) then(it) }
            when (mode) {
                Mode.TAP -> oneFinger({ onPhoto(it, model::tap) }) { zoom.panned(it) }
                Mode.ADD -> oneFinger({ onPhoto(it, model::add) }) { zoom.panned(it) }
                Mode.REMOVE -> oneFinger(
                    { onPhoto(it, model::removeAt) },
                    // Red at once: the mark that a tap takes away.
                    down = { at -> now.marks.indexOfFirst { it.contains(zoom.toPicture(at)) }.let { if (it >= 0) sweep(setOf(it)) } },
                    up = { sweep(emptySet()) }
                ) { first ->
                    var last = first
                    // Kept here: a quick finger moves several times before the screen is drawn again.
                    var gathered = emptySet<Int>()
                    Drag(
                        move = { at ->
                            gathered = gathered + touched(now.marks, zoom.toPicture(last), zoom.toPicture(at), 4.dp.toPx() / zoom.scale)
                            sweep(gathered)
                            last = at
                        },
                        end = {
                            if (gathered.isNotEmpty()) {
                                sweep(gathered)
                                ask()
                            }
                        }
                    )
                }
                Mode.FRAME -> oneFinger({}) { first ->
                    val from = now.frame ?: return@oneFinger null
                    val grip = from.gripAt(zoom.toPicture(first), REACH.toPx() / zoom.scale) ?: return@oneFinger null
                    val least = LEAST.toPx() / zoom.scale
                    Drag(move = { at -> model.setFrame(from.pulled(grip, (at - first) / zoom.scale, size, least)) })
                }
            }
        },
        zoom, size, canMove = mode == null, margin = 16.dp,
        over = {
            if (s.step == CountStep.FRAME) s.frame?.let { example(it, zoom) }
            if (s.step == CountStep.RESULT) {
                val boxes = s.marks.map { m -> zoom.toScreen(m.topLeft).let { a -> zoom.toScreen(m.bottomRight).let { b -> RectF(a.x, a.y, b.x, b.y) } } }
                Marks.draw(drawContext.canvas.nativeCanvas, boxes, 1.dp.toPx(), 20f, line = 1.5f, around = 4f, red = swept)
            }
        }
    )
}

private enum class Mode { TAP, FRAME, ADD, REMOVE }

/** What one finger does while it moves; [end]: it was lifted, and no second one came. */
private class Drag(val move: (Offset) -> Unit, val end: () -> Unit = {})

/**
 * One finger for what is on the photo: a tap at once (without waiting for a second one), or a
 * drag from where the finger came down, if [drag] gives one. Two fingers are left to the photo.
 * [down] and [up] tell when the finger comes and when it is over, before what comes of it.
 */
private suspend fun PointerInputScope.oneFinger(
    tap: (Offset) -> Unit, down: (Offset) -> Unit = {}, up: () -> Unit = {}, drag: (Offset) -> Drag?
) = awaitEachGesture {
    val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    first.consume()
    down(first.position)
    var moving: Drag? = null
    var moved = false
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val finger = event.changes.firstOrNull { it.id == first.id }
        if (finger == null || event.changes.count { it.pressed } > 1) {
            up()
            break
        }
        finger.consume()
        if (!finger.pressed) {
            up()
            if (moved) moving?.end?.invoke() else tap(first.position)
            break
        }
        if (!moved && (finger.position - first.position).getDistance() > viewConfiguration.touchSlop) {
            moved = true
            moving = drag(first.position)
        }
        if (moved) moving?.move?.invoke(finger.position)
    }
}

/** One finger moves an enlarged photo. */
private fun Zoom.panned(first: Offset): Drag {
    var last = first
    return Drag({ at -> by(1f, last, at - last); last = at })
}

/** The marks a finger going [from] - [to] touches, looked for every [step]. */
internal fun touched(marks: List<Rect>, from: Offset, to: Offset, step: Float): Set<Int> {
    val steps = ceil((to - from).getDistance() / step).toInt().coerceIn(1, 1000)
    val way = (0..steps).map { from + (to - from) * (it / steps.toFloat()) }
    return marks.indices.filterTo(HashSet()) { i -> way.any { marks[i].contains(it) } }
}

/** The corner within [reach] of [at], the nearest first; or all of the frame, from inside it. */
internal fun Rect.gripAt(at: Offset, reach: Float): Grip? =
    listOf(Grip.TOP_LEFT to topLeft, Grip.TOP_RIGHT to topRight, Grip.BOTTOM_RIGHT to bottomRight, Grip.BOTTOM_LEFT to bottomLeft)
        .map { (g, p) -> g to (at - p).getDistance() }.filter { it.second <= reach }.minByOrNull { it.second }?.first
        ?: Grip.ALL.takeIf { contains(at) }

/**
 * The frame after pulling [grip] by [by]. It stays on the [photo], and a side doesn't get smaller
 * than [least], unless it was already.
 */
internal fun Rect.pulled(grip: Grip, by: Offset, photo: Size, least: Float): Rect {
    if (grip == Grip.ALL) return translate(by.x.coerceIn(-left, photo.width - right), by.y.coerceIn(-top, photo.height - bottom))
    val w = min(least, width)
    val h = min(least, height)
    val toLeft = grip == Grip.TOP_LEFT || grip == Grip.BOTTOM_LEFT
    val toTop = grip == Grip.TOP_LEFT || grip == Grip.TOP_RIGHT
    return Rect(
        if (toLeft) (left + by.x).coerceIn(0f, right - w) else left,
        if (toTop) (top + by.y).coerceIn(0f, bottom - h) else top,
        if (toLeft) right else (right + by.x).coerceIn(left + w, photo.width),
        if (toTop) bottom else (bottom + by.y).coerceIn(top + h, photo.height)
    )
}

private fun DrawScope.example(frame: Rect, zoom: Zoom) {
    val blue = Color(Marks.BLUE)
    val a = zoom.toScreen(frame.topLeft)
    val b = zoom.toScreen(frame.bottomRight)
    drawRect(blue, a, Size(b.x - a.x, b.y - a.y), style = Stroke(2.dp.toPx()))
    for (p in listOf(a, Offset(b.x, a.y), b, Offset(a.x, b.y))) {
        drawCircle(Color.White, 8.dp.toPx(), p)
        drawCircle(blue, 7.dp.toPx(), p)
    }
}

/** The page as it is saved, how it looks, and where it goes. */
@Composable
private fun PageStep(s: CountState, photo: Photo, message: String?, model: CountModel, host: ToolHost, onBack: () -> Unit, stepBack: () -> Unit) {
    val context = LocalContext.current
    val output = rememberOutput(
        host, model::say,
        names = { listOf("${DocNames.next(context)}.pdf") },
        from = listOfNotNull(s.from),
        auto = AutoFolder.COUNT,
        onSaved = model::saved,
        make = { listOf(model.pdf("${DocNames.next(context)}.pdf")) }
    )
    val page = s.page
    val free = !output.working
    // Nobody can tell how far it has got: it is made to the end, and nothing else starts meanwhile.
    BackHandler { if (!output.working) stepBack() }
    // The old page stays until the new one is drawn.
    val picture by produceState<ImageBitmap?>(null, photo, s.marks, page) {
        value = withContext(Dispatchers.IO) { runCatching { page.preview(photo, s.marks)?.asImageBitmap() }.getOrNull() }
    }
    ToolScaffold("Count", { if (!output.working) onBack() }, output.working, actions = { IconButton(onClick = output.share, enabled = free) { Icon(Icons.Outlined.Share, contentDescription = "Share") } }) {
        message?.let { Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { model.say(null) } } }
        Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            picture?.let { p ->
                // Another shape of page is seen whole at first.
                val zoom = remember(page.paper, page.landscape) { Zoom() }
                ZoomPicture(p, "Page with the photo and “Objects: ${s.marks.size}”" + if (page.showMarks) "" else ", marks hidden", zoom = zoom, margin = 16.dp)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (page.showMarks) SheetAction(Icons.Outlined.VisibilityOff, "Hide marks", free) { model.setPage(page.copy(showMarks = false)) }
            else SheetAction(Icons.Outlined.Visibility, "Show marks", free) { model.setPage(page.copy(showMarks = true)) }
            SheetAction(Icons.Outlined.ScreenRotation, "Rotate", free) { model.setPage(page.copy(landscape = !page.landscape)) }
            var sizes by remember { mutableStateOf(false) }
            Box {
                SheetAction(Icons.Outlined.PhotoSizeSelectLarge, "Size", free) { sizes = true }
                DropdownMenu(sizes, { sizes = false }) {
                    for (paper in CountPage.SIZES) DropdownMenuItem(
                        text = { Text(page.copy(paper = paper).sizeName) },
                        modifier = Modifier.semantics { selected = paper == page.paper },
                        trailingIcon = { if (paper == page.paper) Icon(Icons.Outlined.Check, contentDescription = null) },
                        onClick = { sizes = false; model.setPage(page.copy(paper = paper)) }
                    )
                }
            }
            SheetAction(Icons.Outlined.Delete, "Delete", free, tint = MaterialTheme.colorScheme.error) { model.ask(CountQuestion.DELETE) }
        }
        ToolFooter(things(s.marks.size), page.sizeName + if (page.landscape) ", landscape" else ", portrait", lines = 2) {
            OutlinedButton(onClick = output::print, enabled = free) { Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp)) }
            SaveButton(output, enabled = free)
        }
    }
}

/** Words that narrow down what is counted; the example stays the same. */
@Composable
private fun SpecifySheet(onCount: (String) -> Unit, onDismiss: () -> Unit) = PrintJetSheet(onDismiss) {
    var words by rememberSaveable { mutableStateOf("") }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { field.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Specify details", style = MaterialTheme.typography.titleLarge)
        Text(
            "Say what sets them apart, such as a colour or a type. All marks are then set again.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            words, { words = it }, Modifier.fillMaxWidth().focusRequester(field), singleLine = true,
            label = { Text("Only these") }, placeholder = { Text("Red ones") },
            trailingIcon = { if (words.isNotEmpty()) IconButton(onClick = { words = "" }) { Icon(Icons.Outlined.Close, contentDescription = "Clear") } },
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (words.isNotBlank()) onCount(words) })
        )
        Button(onClick = { onCount(words) }, Modifier.fillMaxWidth(), enabled = words.isNotBlank()) { Text("Recount") }
    }
}

/** Long edge of the photo on the screen, enough for five times enlarged. */
private const val SCREEN_EDGE = 2576

/** How close to a corner a finger takes hold of it. */
private val REACH = 32.dp

/** The smallest side of the example's frame. */
private val LEAST = 48.dp

/** An example smaller than this on the screen is brought nearer. */
private val NEAR = 112.dp
