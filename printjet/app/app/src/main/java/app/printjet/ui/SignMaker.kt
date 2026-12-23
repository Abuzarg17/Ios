package app.printjet.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import app.printjet.Panes
import app.printjet.ai.Claude
import app.printjet.pdftools.Face
import app.printjet.pdftools.Signature
import app.printjet.sign.Ink
import app.printjet.sign.InkLine
import app.printjet.sign.InkPoint
import app.printjet.sign.Making
import app.printjet.sign.Pad
import app.printjet.sign.SignatureModel
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How a new signature is made. */
internal enum class Maker(val label: String, val icon: ImageVector) {
    DRAW("Draw", Icons.Outlined.Draw), TYPE("Type", Icons.Outlined.Keyboard),
    CAMERA("Camera", Icons.Outlined.PhotoCamera), GALLERY("Gallery", Icons.Outlined.PhotoLibrary),
    DOCUMENT("From a document", Icons.Outlined.Description)
}

/** The saved signatures and the ways to make a new one; [onUse] null where there is no page to put one on. */
@Composable
internal fun SignatureList(model: SignatureModel, onUse: ((Signature) -> Unit)?, onExport: (Signature) -> Unit, onNew: (Maker) -> Unit, modifier: Modifier = Modifier) {
    val saved = model.saved.orEmpty()
    model.locked?.let { UnlockDialog(it, model.busy == null, "Cancel", model::unlock, model::skipLocked) }
    Column(modifier) {
        // Over the list, so they are seen wherever it is scrolled to.
        if (model.busy != null || model.message != null || model.deleted.isNotEmpty()) Column(
            Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            model.busy?.let { Busy(it, model::cancel) }
            model.message?.let { MessageCard(it) { model.message = null } }
            if (model.deleted.isNotEmpty()) Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Signature deleted", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = model::undoDelete) { Text("Undo") }
                }
            }
        }
        ToolBody(Modifier.weight(1f, fill = false)) {
            if (onUse != null && saved.isNotEmpty()) Text("Choose signature", style = MaterialTheme.typography.titleLarge)
            saved.forEachIndexed { i, s ->
                key(s.file) { Row(verticalAlignment = Alignment.CenterVertically) {
                    val use = if (onUse == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Use this signature") { onUse(s) }
                    SignatureImage(s, Modifier.weight(1f).height(72.dp).then(use), "Signature ${i + 1}")
                    IconButton(onClick = { onExport(s) }) { Icon(Icons.Outlined.FileDownload, contentDescription = "Save signature ${i + 1} as a PNG picture") }
                    IconButton(onClick = { model.delete(s) }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete signature ${i + 1}") }
                } }
            }
            Text("New signature", style = if (onUse == null || saved.isEmpty()) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
            Panel {
                Maker.entries.forEachIndexed { i, m ->
                    if (i > 0) RowDivider()
                    val how = when (m) {
                        Maker.CAMERA -> if (model.auto) "Photograph the whole page" else "Photograph the signature close up"
                        Maker.DOCUMENT -> "A PDF or a picture"
                        else -> null
                    }
                    val free = model.busy == null
                    Row2(
                        m.label, how, if (free) Modifier else Modifier.alpha(0.4f).semantics(mergeDescendants = true) { disabled() },
                        leading = { IconBadge(m.icon) }, onClick = if (free) ({ onNew(m) }) else null
                    )
                    if (m == Maker.CAMERA) Row(
                        Modifier.fillMaxWidth().toggleable(model.auto, role = Role.Switch, onValueChange = model::findAtOnce).heightIn(min = 48.dp).padding(start = 70.dp, end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Find the signature by itself", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(model.auto, onCheckedChange = null)
                    }
                }
            }
            Text("Signatures are kept on this phone only.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The full-screen page of whatever is being made. */
@Composable
internal fun SignatureMaker(model: SignatureModel, making: Making) {
    val color = model.habits.color
    val onColor = { c: Int -> model.habits.color = c }
    when (making) {
        is Making.Draw -> DrawPage(model, making, color, onColor)
        Making.Type -> TypePage(model, color, onColor)
        is Making.Crop -> CropPage(model, making)
        is Making.Found -> FoundPage(model, making)
        is Making.Touch -> TouchPage(model, making, color, onColor)
    }
}

/** The bar and the body of each such page. [lost], if anything is, is what Back asks about first. */
@Composable
private fun MakerPage(model: SignatureModel, title: String, action: String?, ready: Boolean, onAction: () -> Unit, lost: String?, content: @Composable ColumnScope.() -> Unit) {
    var asking by remember { mutableStateOf(false) }
    fun back() {
        if (lost != null) asking = true else model.back()
    }
    BackHandler { back() }
    ToolScaffold(title, ::back, model.busy != null, actions = {
        if (action != null) Button(onClick = onAction, enabled = ready && model.busy == null, modifier = Modifier.padding(end = 12.dp)) { Text(action) }
    }, content = content)
    if (asking && lost != null) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Leave without saving?") },
        text = { Text(lost) },
        confirmButton = { TextButton(onClick = { asking = false; model.back() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Stay") } }
    )
}

@Composable
private fun Problem(model: SignatureModel) = model.message?.let { MessageCard(it) { model.message = null } }

@Composable
private fun DrawPage(model: SignatureModel, draw: Making.Draw, color: Int, onColor: (Int) -> Unit) {
    val pad = draw.pad
    val weight = model.habits.pen
    var erase by rememberSaveable { mutableStateOf(false) }
    var sizing by remember { mutableStateOf(false) }
    val inked = pad.lines.any { !it.erase }
    // Nothing is left to rub out: the next line is meant to be seen.
    LaunchedEffect(inked) { if (!inked) erase = false }
    MakerPage(model, "Draw signature", "Done", inked, {
        val lines = pad.lines.toList()
        model.save(color) { Ink.drawn(lines, pad.size.width.toInt(), pad.size.height.toInt(), weight = weight) }
    }, if (inked) "What you drew will be lost." else null) {
        PadPage({ place ->
            Box(place) {
                InkPad(pad, color, null, "Drawing area", erase, { speed, before -> if (erase) 20f else Ink.width(speed, before) }, Modifier.fillMaxSize(), weight) { drawing ->
                    Canvas(Modifier.fillMaxSize()) { drawLine(Color(0xFFB0B4BC), Offset(size.width * 0.08f, size.height * 0.72f), Offset(size.width * 0.92f, size.height * 0.72f), 1.dp.toPx()) }
                    if (pad.lines.isEmpty() && !drawing) Text("Sign here with your finger", color = Color(0xFF6B7078))
                }
                if (sizing) PenDot(Ink.width(0f, null) * weight, color)
            }
        }) {
            Problem(model)
            PadTools(pad, erase, inked, { erase = it }) { TextButton(onClick = pad::clear, enabled = pad.lines.isNotEmpty()) { Text("Clear") } }
            AmountLine("Thin to bold", weight, 0.5f..2.5f, null, { sizing = false }) { sizing = true; model.habits.pen = it }
            InkRow(color, onColor = onColor)
        }
    }
}

/** The signature cut out of a photo: draw what is missing, rub out what doesn't belong to it. */
@Composable
private fun TouchPage(model: SignatureModel, touch: Making.Touch, color: Int, onColor: (Int) -> Unit) {
    val pad = touch.pad
    val thickness = model.habits.thickness
    var erase by rememberSaveable { mutableStateOf(false) }
    var sizing by remember { mutableStateOf(false) }
    val base by produceState<Bitmap?>(null, touch, touch.strength) {
        if (value != null) delay(120)
        value = withContext(Dispatchers.Default) { Ink.lifted(touch.paper, touch.strength) }
    }
    MakerPage(model, "Edit signature", "Done", base != null, {
        val lines = pad.lines.toList()
        val under = base
        model.save(color) { Ink.drawn(lines, touch.paper.width, touch.paper.height, under) }
    }, if (touch.changed) "What you changed will be lost." else null) {
        PadPage({ place ->
            Box(place) {
                InkPad(pad, color, base, "Signature. Draw on it, or pinch to zoom.", erase, { _, _ -> Ink.touch(thickness, erase) }, Modifier.fillMaxSize())
                if (sizing) PenDot(Ink.touch(thickness, erase), if (erase) null else color)
            }
        }) {
            Problem(model)
            PadTools(pad, erase, true, { erase = it }) { TextButton(onClick = touch::reset, enabled = touch.changed) { Text("Reset") } }
            AmountLine("Thickness", thickness, 0f..100f, "${thickness.roundToInt()}", { sizing = false }) { sizing = true; model.habits.thickness = it }
            SliderLine("Faint ink", touch.strength, 0f..1f, null) { touch.strength = it }
            InkRow(color, onColor = onColor)
            Hint("Draw what is missing and rub out what doesn't belong to the signature. Two fingers enlarge it.")
        }
    }
}

/** [pad] over its [controls], as wide as the window and higher where there is room; beside them on a wide, low window. */
@Composable
private fun ColumnScope.PadPage(pad: @Composable (Modifier) -> Unit, controls: @Composable ColumnScope.() -> Unit) {
    val window = LocalWindowLayout.current
    if (window.panes == Panes.SIDE_BY_SIDE) SideBySide(Modifier.weight(1f).navigationBarsPadding(), { pad(Modifier.fillMaxSize().padding(start = 16.dp, top = 8.dp, bottom = 16.dp)) }) { ToolBody(content = controls) }
    else Column(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())) {
        pad(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp).height((window.height * 0.35f).coerceIn(260f, 480f).dp))
        Column(Modifier.centredColumn().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = controls)
    }
}

/** What is worked on at the left, its controls at the right; they meet at the fold if the phone is half open. */
@Composable
internal fun SideBySide(modifier: Modifier, work: @Composable BoxScope.() -> Unit, controls: @Composable BoxScope.() -> Unit) {
    val window = LocalWindowLayout.current
    Row(modifier.fillMaxWidth()) {
        Box(Modifier.width(window.firstEnd.dp).fillMaxHeight(), content = work)
        Spacer(Modifier.width((window.secondStart - window.firstEnd).dp))
        Box(Modifier.weight(1f).fillMaxHeight(), content = controls)
    }
}

/** How thick the pen is, on its paper while that is being set; without a [color] it is the eraser. */
@Composable
private fun BoxScope.PenDot(width: Float, color: Int?) = Box(
    Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp).size(width.dp).background(if (color == null) Color.White else Color(color), CircleShape)
        .then(if (color == null) Modifier.border(1.dp, Color(0xFF6B7078), CircleShape) else Modifier)
)

/** Pen or eraser, the second only where there is [ink], undo and redo, and one more button. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PadTools(pad: Pad, erase: Boolean, ink: Boolean, onErase: (Boolean) -> Unit, more: @Composable () -> Unit) = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
    Segments(listOf(false to "Pen", true to "Eraser"), erase, width = null, can = { ink || !it }, onSelect = onErase)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = pad::undo, enabled = pad.lines.isNotEmpty()) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
        IconButton(onClick = pad::redo, enabled = pad.undone.isNotEmpty()) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
        more()
    }
}

/**
 * White paper to draw on with one finger, over the ink of a photo ([base]) if there is one; then
 * two fingers enlarge it. [thick] gives the line's width in dp of the screen for the finger's
 * speed and the width before, so an enlarged picture gets finer lines; [weight] is for all lines,
 * see Ink.draw. [under] is behind the ink.
 */
@Composable
private fun InkPad(
    pad: Pad, color: Int, base: Bitmap?, description: String, erase: Boolean, thick: (Float, Float?) -> Float, modifier: Modifier, weight: Float = 1f,
    under: @Composable (drawing: Boolean) -> Unit = {}
) {
    val zoom = rememberZoom(8f)
    var line by remember(pad) { mutableStateOf<InkLine?>(null) }
    val width by rememberUpdatedState(thick)
    val rubber by rememberUpdatedState(erase)
    val zooms by rememberUpdatedState(base != null)
    LaunchedEffect(pad.size) {
        zoom.picture = pad.size
        zoom.keep()
    }
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center
    ) {
        under(line != null)
        Canvas(
            Modifier.fillMaxSize().clipToBounds()
                .onSizeChanged {
                    pad.fit(it.toSize())
                    zoom.frame = it.toSize()
                    zoom.keep()
                }
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .semantics { contentDescription = description }
                .pointerInput(pad) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val dp = 1.dp.toPx()
                        val wipe = rubber
                        fun point(at: Offset, w: Float) = zoom.toPicture(at).let { InkPoint(it.x, it.y, w * dp / zoom.scale) }
                        var last = width(1f, null)
                        var points = listOf(point(down.position, last))
                        line = InkLine(points, wipe)
                        var zooming = false
                        while (true) {
                            val e = awaitPointerEvent()
                            if (zooms && e.changes.count { it.pressed } > 1) {
                                // Two fingers: what the first one drew on the way isn't meant.
                                zooming = true
                                line = null
                                zoom.by(e.calculateZoom(), e.calculateCentroid(useCurrent = false), e.calculatePan())
                            }
                            if (zooming) {
                                e.changes.forEach { it.consume() }
                                if (e.changes.none { it.pressed }) break else continue
                            }
                            val c = e.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            if (c.positionChanged()) {
                                val speed = (c.position - c.previousPosition).getDistance() / dp / (c.uptimeMillis - c.previousUptimeMillis).coerceAtLeast(1)
                                last = width(speed, last)
                                points = points + point(c.position, last)
                                line = InkLine(points, wipe)
                            }
                            c.consume()
                        }
                        line?.let(pad::add)
                        line = null
                    }
                }
        ) {
            val at = zoom.corner
            drawIntoCanvas {
                val canvas = it.nativeCanvas
                canvas.save()
                canvas.translate(at.x, at.y)
                canvas.scale(zoom.scale, zoom.scale)
                base?.let { b -> canvas.drawBitmap(b, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).also { p -> p.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN) }) }
                Ink.draw(canvas, pad.lines + listOfNotNull(line), color, weight)
                canvas.restore()
            }
        }
    }
}

@Composable
private fun TypePage(model: SignatureModel, color: Int, onColor: (Int) -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    val face = model.habits.face
    val weight = model.habits.bold
    MakerPage(model, "Type signature", "Done", text.isNotBlank(), { model.save(color) { Ink.typed(context, text, face, weight) } }, if (text.isNotBlank()) "What you typed will be lost." else null) {
        ToolBody(Modifier.weight(1f).imePadding().navigationBarsPadding()) {
            Problem(model)
            OutlinedTextField(
                text, { text = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true, textStyle = LocalTextStyle.current.asWritten,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, autoCorrectEnabled = false)
            )
            for (f in Face.entries.filter { it.handwriting }) {
                val shown = text.ifBlank { "Your name" }
                val picture by produceState<Bitmap?>(null, shown, f, weight) { value = withContext(Dispatchers.Default) { Ink.typed(context, shown, f, weight) } }
                val on = f == face
                Box(
                    Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(12.dp)).background(Color.White)
                        .border(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .clickable(role = Role.RadioButton) { model.habits.face = f }.semantics { contentDescription = f.label; selected = on }.padding(12.dp),
                    contentAlignment = Alignment.Center
                ) { picture?.let { Image(it.asImageBitmap(), contentDescription = null, colorFilter = ColorFilter.tint(Color(color)), modifier = Modifier.fillMaxSize()) } }
            }
            SliderLine("Thin to bold", weight, 0f..1f, null) { model.habits.bold = it }
            InkRow(color, onColor = onColor)
        }
    }
}

/** A photo or a page with the frame around the signature, and the search for it. */
@Composable
private fun CropPage(model: SignatureModel, crop: Making.Crop) = MakerPage(model, "Crop signature", "Next", true, model::cutOut, if (crop.found) "The signature found here won't be kept." else null) {
    val picture = remember(crop.photo) { crop.photo.asImageBitmap() }
    val frame: @Composable (Modifier) -> Unit = { place ->
        CropFrame(
            picture, crop.corners, { if (model.busy == null) crop.corners = it },
            place.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), "Picture with a frame for the signature", onDone = crop::step
        )
    }
    val controls: @Composable ColumnScope.() -> Unit = {
        crop.document?.let { d -> PageNav(crop.page, d.pages, enabled = model.busy == null, onPage = model::turnTo) }
        val busy = model.busy
        if (busy != null) Busy(busy, model::cancel) else {
            Text("Put the frame around the signature, or let PrintJet find it.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SearchButtons(model, "Find signatures") {
                Row {
                    IconButton(onClick = { crop.put(crop.whole) }, enabled = crop.corners != crop.whole) { Icon(Icons.Outlined.Fullscreen, contentDescription = "Frame the whole picture") }
                    IconButton(onClick = model::turn) { Icon(Icons.Outlined.RotateRight, contentDescription = "Turn the picture") }
                    IconButton(onClick = model::undoCrop, enabled = crop.steps.isNotEmpty()) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
                }
            }
        }
    }
    if (LocalWindowLayout.current.panes == Panes.SIDE_BY_SIDE) SideBySide(Modifier.weight(1f).navigationBarsPadding(), { frame(Modifier.fillMaxSize().padding(start = 16.dp, top = 8.dp, bottom = 16.dp)) }) {
        ToolBody { Problem(model); controls() }
    } else BoxWithConstraints(Modifier.weight(1f).navigationBarsPadding()) {
        val room = constraints.maxHeight
        Layout(
            listOf(
                { frame(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) },
                { Column(Modifier.centredColumn().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Problem(model); controls() } }
            ), Modifier.verticalScroll(rememberScrollState())
        ) { (picture, below), space ->
            val under = below.single().measure(Constraints(minWidth = space.maxWidth, maxWidth = space.maxWidth))
            // What is left over, but always enough to put the frame around something; then the rest scrolls.
            val high = maxOf(room - under.height, minOf(320.dp.roundToPx(), room * 3 / 4))
            val over = picture.single().measure(Constraints.fixed(space.maxWidth, high))
            layout(space.maxWidth, high + under.height) {
                over.place(0, 0)
                under.place(0, high)
            }
        }
    }
}

@Composable
private fun Busy(what: String, onCancel: () -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
    Text("$what…", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = onCancel) { Text("Cancel") }
}

/** [onPhone] is the label of the search without the AI; null where that was done already. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchButtons(model: SignatureModel, onPhone: String?, more: @Composable () -> Unit = {}) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onPhone != null) OutlinedButton(onClick = { model.search() }) { Text(onPhone) }
        if (Claude.available) OutlinedButton(onClick = { model.search(withAi = true) }) { Text("Find with AI") }
        more()
    }
    if (Claude.available) Hint("Find with AI sends this picture to Anthropic.")
}

/** Several were found: one is chosen. */
@Composable
private fun FoundPage(model: SignatureModel, found: Making.Found) = MakerPage(model, "Signatures found", null, false, {}, "The signatures found here won't be kept.") {
    ToolBody(Modifier.weight(1f).navigationBarsPadding()) {
        Problem(model)
        Text("Tap the one you want to use.", style = MaterialTheme.typography.bodyLarge)
        found.cuts.forEachIndexed { i, cut ->
            val picture = remember(cut) { cut.ink.asImageBitmap() }
            Box(
                Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .clickable(enabled = model.busy == null, role = Role.Button) { model.pick(cut) }.semantics { contentDescription = "Signature ${i + 1} of ${found.cuts.size}" }.padding(12.dp),
                contentAlignment = Alignment.Center
            ) { Image(picture, contentDescription = null, modifier = Modifier.fillMaxSize()) }
        }
        val busy = model.busy
        if (busy != null) Busy(busy, model::cancel) else {
            Text("Not the right one?", style = MaterialTheme.typography.titleSmall)
            SearchButtons(model, null) { OutlinedButton(onClick = model::byHand) { Text("Crop it by hand") } }
        }
    }
}
