package app.printjet.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.FlipToFront
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.Panes
import app.printjet.pdftools.Face
import app.printjet.pdftools.PagePicture
import app.printjet.pdftools.PdfFile
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.Signature
import app.printjet.pdftools.Stamp
import app.printjet.pdftools.Watermark
import app.printjet.sign.SignatureModel
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val INKS = listOf("Black" to 0xFF111111.toInt(), "Blue" to 0xFF1A46B8.toInt(), "Red" to 0xFFC62828.toInt(), "Green" to 0xFF1B7A3D.toInt(), "Grey" to 0xFF5F6368.toInt())

private const val OWN_COLOR = "own colour"

/** The page to work on, once it is drawn. */
@Composable
private fun pagePicture(model: PdfToolsModel, file: PdfFile, page: Int): PagePicture? =
    produceState<PagePicture?>(null, file.file, page) { value = null; value = model.page(file, page) }.value

/** One page as large as fits, with [over] drawn on it; [over] gets the page's size in points. */
@Composable
private fun PageStage(picture: PagePicture?, modifier: Modifier, over: @Composable (PagePicture) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val p = picture ?: return@BoxWithConstraints
        val k = minOf(maxWidth.value / p.width, maxHeight.value / p.height)
        Box(Modifier.size((p.width * k).dp, (p.height * k).dp).shadow(3.dp).background(Color.White).clipToBounds()) {
            p.bitmap?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
            over(p)
        }
    }
}

@Composable
internal fun PageNav(page: Int, count: Int, enabled: Boolean = true, onPage: (Int) -> Unit) {
    if (count > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onPage(page - 1) }, enabled = enabled && page > 0) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous page") }
        Text("Page ${page + 1} of $count", style = MaterialTheme.typography.labelLarge)
        IconButton(onClick = { onPage(page + 1) }, enabled = enabled && page < count - 1) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next page") }
    }
}

/** Sign: tap the page to place the chosen signature; move, resize and turn it with the fingers. */
@Composable
internal fun SignBody(
    model: PdfToolsModel, file: PdfFile, stamps: List<Stamp>, signature: Signature?, message: String?, enabled: Boolean,
    onChoose: () -> Unit, modifier: Modifier, onExport: (Signature) -> Unit = {}
) {
    val page by model.signPage.collectAsState()
    val picture = pagePicture(model, file, page)
    var selected by remember(file.file) { mutableStateOf<Long?>(null) }
    val here = stamps.filter { it.page == page }
    val current = here.firstOrNull { it.id == selected }
    val stage: @Composable (Modifier) -> Unit = { place ->
        PageStage(picture, place) { p ->
            StampLayer(p, page, here, current, enabled,
                onSelect = { selected = it },
                onPlace = { x, y -> if (signature == null) onChoose() else selected = model.place(signature, page, x, y, p.width, p.height) },
                onStart = model::step, onChange = model::change)
        }
    }
    val controls: @Composable () -> Unit = {
        PageNav(page, file.pages) { model.signPage.value = it; selected = null }
        // Both rows are as high, so the page doesn't move when a signature is selected.
        if (current != null) Row(Modifier.height(60.dp), verticalAlignment = Alignment.CenterVertically) {
            InkRow(current.color, Modifier.weight(1f)) { c ->
                model.step()
                model.change(current.id) { it.copy(color = c) }
            }
            var remove by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { if (model.copies(current) > 1) remove = true else model.delete(current, everywhere = false) }, enabled = enabled) {
                    Icon(Icons.Outlined.Delete, contentDescription = "Remove signature")
                }
                DropdownMenu(remove, { remove = false }) {
                    DropdownMenuItem(text = { Text("Remove from this page") }, onClick = { remove = false; model.delete(current, everywhere = false) })
                    DropdownMenuItem(text = { Text("Remove from all pages") }, onClick = { remove = false; model.delete(current, everywhere = true) })
                }
            }
            if (picture != null) StampMenu(model, current, picture, file.pages, enabled, onSelect = { selected = it }, onExport)
        } else Row(Modifier.height(60.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (signature != null) SignatureImage(signature, Modifier.size(96.dp, 44.dp))
            Text(
                if (signature == null) "Choose a signature first." else "Tap the page where the signature goes.",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(onClick = onChoose, enabled = enabled) { Text(if (signature == null) "Choose" else "Change") }
        }
    }
    val say: @Composable () -> Unit = { message?.let { MessageCard(it) { model.say(null) } } }
    if (LocalWindowLayout.current.panes == Panes.SIDE_BY_SIDE) SideBySide(modifier, { stage(Modifier.fillMaxSize().padding(16.dp)) }) {
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { say(); controls() }
    } else Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        say()
        stage(Modifier.weight(1f))
        Column(Modifier.centredColumn(), verticalArrangement = Arrangement.spacedBy(8.dp)) { controls() }
    }
}

/** What else can be done with the selected signature. */
@Composable
private fun StampMenu(model: PdfToolsModel, stamp: Stamp, page: PagePicture, pages: Int, enabled: Boolean, onSelect: (Long) -> Unit, onExport: (Signature) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    @Composable
    fun Item(text: String, icon: ImageVector, act: () -> Unit) = DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, contentDescription = null) }, onClick = { open = false; act() })
    IconButton(onClick = { open = true }, enabled = enabled) { Icon(Icons.Outlined.MoreVert, contentDescription = "More for this signature") }
    DropdownMenu(open, { open = false }) {
        Item("Duplicate", Icons.Outlined.ContentCopy) { onSelect(model.duplicate(stamp, page.width, page.height)) }
        if (pages > 1) Item("All pages", Icons.Outlined.DynamicFeed) { model.onAllPages(stamp) }
        model.neighbour(stamp, up = true, page.width, page.height)?.let { Item("Move forward", Icons.Outlined.FlipToFront) { model.swap(stamp, it) } }
        model.neighbour(stamp, up = false, page.width, page.height)?.let { Item("Send back", Icons.Outlined.FlipToBack) { model.swap(stamp, it) } }
        Item("Save as a PNG picture", Icons.Outlined.FileDownload) { onExport(stamp.signature.copy(color = stamp.color)) }
    }
}

/** The signature in its colour on white paper. */
@Composable
internal fun SignatureImage(s: Signature, modifier: Modifier, description: String = "Signature") {
    val ink = signatureInk(s)
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(6.dp), contentAlignment = Alignment.Center) {
        ink?.let { Image(it.asImageBitmap(), contentDescription = description, colorFilter = ColorFilter.tint(Color(s.color)), modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun signatureInk(s: Signature): Bitmap? = key(s.file) {
    // By key, so another signature never shows the picture of the one before.
    produceState<Bitmap?>(null) { value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(s.file.path) } }.value
}

/** The size of a stamp on a page shown at [on] pixels. */
private fun sizeOf(s: Stamp, on: Size) = Size(s.width * on.width, s.width * on.width * s.signature.height / s.signature.width)

/** [at] as seen from the middle of the stamp, with the stamp's turn undone. */
private fun inside(s: Stamp, at: Offset, on: Size): Offset {
    val a = Math.toRadians(-s.angle.toDouble())
    val d = at - Offset(s.x * on.width, s.y * on.height)
    return Offset((d.x * cos(a) - d.y * sin(a)).toFloat(), (d.x * sin(a) + d.y * cos(a)).toFloat())
}

@Composable
private fun StampLayer(
    p: PagePicture, page: Int, stamps: List<Stamp>, selected: Stamp?, enabled: Boolean,
    onSelect: (Long?) -> Unit, onPlace: (Float, Float) -> Unit, onStart: () -> Unit, onChange: (Long, (Stamp) -> Stamp) -> Unit
) {
    val inks = stamps.map { it.signature }.distinctBy { it.file }.associate { it.file to signatureInk(it) }
    val now by rememberUpdatedState(stamps)
    val held by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    val place by rememberUpdatedState(onPlace)
    val start by rememberUpdatedState(onStart)
    val change by rememberUpdatedState(onChange)
    val accent = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxSize()
            .semantics {
                contentDescription = "Page ${page + 1}, " + if (stamps.size == 1) "1 signature" else "${stamps.size} signatures"
                if (enabled) customActions = listOf(CustomAccessibilityAction("Place the signature in the middle") { onPlace(0.5f, 0.5f); true }) +
                    stamps.mapIndexed { i, s -> CustomAccessibilityAction("Select signature ${i + 1}") { onSelect(s.id); true } }
            }
            .pointerInput(p, page, enabled) {
                if (enabled) awaitEachGesture {
                    val on = Size(size.width.toFloat(), size.height.toFloat())
                    val near = 14.dp.toPx()
                    val down = awaitFirstDown()
                    val before = held
                    val handle = before != null && (inside(before, down.position, on) - sizeOf(before, on).let { Offset(it.width / 2, it.height / 2) }).getDistance() < 28.dp.toPx()
                    val hit = if (handle) before else now.lastOrNull { s ->
                        val d = inside(s, down.position, on)
                        val z = sizeOf(s, on)
                        abs(d.x) < z.width / 2 + near && abs(d.y) < z.height / 2 + near
                    }
                    var moved = false
                    var way = Offset.Zero
                    var target: Long? = null
                    while (true) {
                        val e = awaitPointerEvent()
                        val fingers = e.changes.count { it.pressed }
                        if (fingers == 0) break
                        way += e.calculatePan()
                        // The first movement counts from where the finger came down.
                        val first = !moved
                        if (!moved && (fingers > 1 || way.getDistance() > viewConfiguration.touchSlop)) {
                            moved = true
                            hit?.let { select(it.id) }
                        }
                        if (moved) {
                            // Two fingers also work beside a small signature.
                            val id = hit?.id ?: if (fingers > 1) held?.id else null
                            if (id != null) {
                                if (target == null) start()
                                target = id
                                val finger = e.changes.first { it.pressed }
                                val pan = if (first) way else e.calculatePan()
                                val from = if (first) down.position else finger.previousPosition
                                val zoom = e.calculateZoom()
                                val turn = e.calculateRotation()
                                change(id) { s ->
                                    if (handle && fingers == 1) {
                                        val middle = Offset(s.x * on.width, s.y * on.height)
                                        val a = from - middle
                                        val b = finger.position - middle
                                        val k = if (a.getDistance() > 1f) b.getDistance() / a.getDistance() else 1f
                                        s.resized(k, Math.toDegrees((atan2(b.y, b.x) - atan2(a.y, a.x)).toDouble()).toFloat())
                                    } else s.resized(zoom, turn).copy(x = (s.x + pan.x / on.width).coerceIn(0f, 1f), y = (s.y + pan.y / on.height).coerceIn(0f, 1f))
                                }
                            }
                            e.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                    target?.let { id -> change(id) { it.straightened() } }
                    if (!moved) when {
                        hit != null -> select(hit.id)
                        before != null -> select(null)
                        else -> place(down.position.x / on.width, down.position.y / on.height)
                    }
                }
            }
    ) {
        for (s in stamps) {
            val z = sizeOf(s, size)
            val middle = Offset(s.x * size.width, s.y * size.height)
            val corner = middle - Offset(z.width / 2, z.height / 2)
            rotate(s.angle, middle) {
                inks[s.signature.file]?.let { ink ->
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG).also { it.colorFilter = PorterDuffColorFilter(s.color, PorterDuff.Mode.SRC_IN) }
                    drawIntoCanvas { it.nativeCanvas.drawBitmap(ink, null, RectF(corner.x, corner.y, corner.x + z.width, corner.y + z.height), paint) }
                }
                if (s.id == selected?.id) {
                    drawRect(accent, corner, z, style = Stroke(1.5.dp.toPx()))
                    drawCircle(accent, 8.dp.toPx(), corner + Offset(z.width, z.height))
                    drawCircle(Color.White, 3.dp.toPx(), corner + Offset(z.width, z.height))
                }
            }
        }
    }
}

private fun Stamp.resized(k: Float, turn: Float) = copy(width = (width * k).coerceIn(0.04f, 1.5f), angle = angle + turn)

/** Nearly level or upright becomes exactly so. */
internal fun Stamp.straightened(): Stamp {
    val nearest = (angle / 90).roundToInt() * 90f
    return if (abs(angle - nearest) < 3f) copy(angle = nearest % 360) else copy(angle = angle % 360)
}

/** Colours in a row, and one of the user's own, which is remembered; [color] 0: none of them is chosen. */
@Composable
internal fun InkRow(color: Int, modifier: Modifier = Modifier, inks: List<Pair<String, Int>> = INKS, onColor: (Int) -> Unit) {
    var own by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(SignatureModel.PREFS, Context.MODE_PRIVATE) }
    var mine by remember { mutableStateOf(if (prefs.contains(OWN_COLOR)) prefs.getInt(OWN_COLOR, 0) else null) }
    Row(modifier.horizontalScroll(rememberScrollState())) {
        for ((name, c) in inks + listOfNotNull((color.takeIf { c -> c != 0 && inks.none { it.second == c } } ?: mine)?.let { "Your colour" to it })) Box(
            Modifier.size(44.dp, 48.dp).clip(CircleShape).clickable(role = Role.RadioButton) { onColor(c) }.semantics { contentDescription = name; selected = c == color },
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(c)).border(1.dp, cs.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
                if (c == color) Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
        IconButton(onClick = { own = true }) {
            Icon(Icons.Outlined.Palette, contentDescription = "Another colour", tint = cs.onSurfaceVariant)
        }
    }
    if (own) {
        val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(mine ?: color, it) } }
        var hue by remember { mutableFloatStateOf(hsv[0]) }
        var bright by remember { mutableFloatStateOf(hsv[2].coerceAtLeast(0.6f)) }
        var strong by remember { mutableFloatStateOf(if (hsv[1] > 0f) hsv[1] else 0.9f) }
        val made = android.graphics.Color.HSVToColor(floatArrayOf(hue, strong, bright))
        AlertDialog(
            onDismissRequest = { own = false },
            title = { Text("Colour") },
            text = {
                Column {
                    Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(12.dp)).background(Color(made)))
                    SliderLine("Colour", hue, 0f..360f, null) { hue = it }
                    SliderLine("Strength", strong, 0f..1f, null) { strong = it }
                    SliderLine("Brightness", bright, 0.2f..1f, null) { bright = it }
                }
            },
            confirmButton = { TextButton(onClick = {
                own = false
                mine = made
                prefs.edit().putInt(OWN_COLOR, made).apply()
                onColor(made)
            }) { Text("Use") } },
            dismissButton = { TextButton(onClick = { own = false }) { Text("Cancel") } }
        )
    }
}

@Composable
internal fun SliderLine(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String?, onChange: (Float) -> Unit) = Column(Modifier.fillMaxWidth()) {
    Row {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        shown?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    Slider(value, onChange, valueRange = range, modifier = Modifier.semantics { contentDescription = label })
}

/** Watermark: the text, how it looks, and which pages get it. */
@Composable
internal fun WatermarkBody(model: PdfToolsModel, file: PdfFile, mark: Watermark, message: String?, enabled: Boolean, onChange: (Watermark) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val page by model.signPage.collectAsState()
    val tile by produceState<Watermark.Tile?>(null, mark.text, mark.face, mark.color, mark.size) { value = withContext(Dispatchers.Default) { mark.tile(context) } }
    ToolBody(modifier.imePadding()) {
        message?.let { MessageCard(it) { model.say(null) } }
        PageStage(pagePicture(model, file, page), Modifier.height(320.dp)) { p ->
            val t = tile
            if (t != null && mark.on(page)) Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Watermark on page ${page + 1}" }) {
                val k = size.width / p.width
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).also { it.alpha = (mark.opacity * 255).roundToInt() }
                for ((x, y) in mark.places(p.width, p.height, t)) rotate(Watermark.ANGLE, Offset(x * k, y * k)) {
                    drawIntoCanvas { it.nativeCanvas.drawBitmap(t.bitmap, null, RectF((x - t.width / 2) * k, (y - t.height / 2) * k, (x + t.width / 2) * k, (y + t.height / 2) * k), paint) }
                }
            }
        }
        PageNav(page, file.pages) { model.signPage.value = it }
        OutlinedTextField(mark.text, { onChange(mark.copy(text = it.take(80))) }, Modifier.fillMaxWidth(), label = { Text("Watermark text") }, placeholder = { Text("COPY") }, singleLine = true, enabled = enabled)
        if (file.pages > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val on = mark.pages == null || page in mark.pages
            FilterChip(on, {
                val now = mark.pages ?: (0 until file.pages).toSet()
                val next = if (on) now - page else now + page
                onChange(mark.copy(pages = next.takeIf { it.size < file.pages }))
            }, { Text("On page ${page + 1}") }, enabled = enabled)
            TextButton(onClick = { onChange(mark.copy(pages = null)) }, enabled = enabled && mark.pages != null) { Text("All pages") }
            TextButton(onClick = { onChange(mark.copy(pages = emptySet())) }, enabled = enabled && mark.pages?.isEmpty() != true) { Text("No pages") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Font", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            MenuChoice(Face.entries.sortedBy { it.handwriting }.map { it to it.label }, mark.face) { onChange(mark.copy(face = it)) }
        }
        InkRow(mark.color) { onChange(mark.copy(color = it)) }
        SliderLine("Size", mark.size, Watermark.SIZES, "${mark.size.roundToInt()} pt") { onChange(mark.copy(size = it)) }
        SliderLine("Opacity", mark.opacity, Watermark.OPACITIES, "${(mark.opacity * 100).roundToInt()}%") { onChange(mark.copy(opacity = it)) }
        SliderLine("Spacing", mark.spacing, Watermark.SPACINGS, "${mark.spacing.roundToInt()} pt") { onChange(mark.copy(spacing = it)) }
    }
}
