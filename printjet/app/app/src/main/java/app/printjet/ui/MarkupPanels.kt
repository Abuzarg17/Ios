package app.printjet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AlignHorizontalCenter
import androidx.compose.material.icons.outlined.AlignHorizontalLeft
import androidx.compose.material.icons.outlined.AlignHorizontalRight
import androidx.compose.material.icons.outlined.AlignVerticalBottom
import androidx.compose.material.icons.outlined.AlignVerticalCenter
import androidx.compose.material.icons.outlined.AlignVerticalTop
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.FlipToFront
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatPaint
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.HighlightAlt
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextDecrease
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.TextIncrease
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.printjet.markup.Align
import app.printjet.markup.Blur
import app.printjet.markup.DateStyle
import app.printjet.markup.Drawing
import app.printjet.markup.Font
import app.printjet.markup.Item
import app.printjet.markup.Letters
import app.printjet.markup.Look
import app.printjet.markup.Mark
import app.printjet.markup.MarkKind
import app.printjet.markup.MarkTool
import app.printjet.markup.MarkupModel
import app.printjet.markup.Panel as Open
import app.printjet.markup.PathTracer
import app.printjet.markup.Patch
import app.printjet.markup.Photo
import app.printjet.markup.Shape
import app.printjet.markup.ShapeKind
import app.printjet.markup.Side
import app.printjet.markup.Signed
import app.printjet.markup.Tracer
import app.printjet.markup.Words
import app.printjet.markup.changed
import app.printjet.markup.isList
import app.printjet.markup.listed
import app.printjet.markup.looks
import app.printjet.markup.nextInList
import app.printjet.markup.retyped
import app.printjet.markup.with
import java.io.File
import kotlin.math.roundToInt

private val MarkTool.icon: ImageVector
    get() = when (this) {
        MarkTool.TEXT -> Icons.Outlined.TextFields
        MarkTool.IMAGE -> Icons.Outlined.Image
        MarkTool.SELECT -> Icons.Outlined.HighlightAlt
        MarkTool.FORMS -> Icons.Outlined.CheckBox
        MarkTool.HIDE -> Icons.Outlined.FormatPaint
        MarkTool.MARK_UP -> Icons.Outlined.Brush
        MarkTool.BLUR -> Icons.Outlined.BlurOn
        MarkTool.SHAPES -> Icons.Outlined.Category
        MarkTool.PAGE_TEXT -> Icons.Outlined.EditNote
    }

/** The tools have a place of their own, beside the page or below the fold, not just what the page leaves them. */
internal val LocalRoomy = staticCompositionLocalOf { false }

/** A row of buttons, an icon over a word each: it scrolls if it is wider than the screen, or goes on below if there is room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Strip(content: @Composable () -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (LocalRoomy.current) FlowRow(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(4.dp)) { content() }
        else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) { content() }
    }
}

@Composable
internal fun StripButton(icon: ImageVector, label: String, enabled: Boolean, turned: Float = 0f, onClick: () -> Unit) = Column(
    Modifier.widthIn(min = 68.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 10.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)
) {
    val color = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.38f) }
    Icon(icon, contentDescription = null, tint = color, modifier = Modifier.graphicsLayer { rotationZ = turned })
    Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
}

@Composable
internal fun ToolStrip(model: MarkupModel, enabled: Boolean) = Strip {
    for (t in MarkTool.entries) StripButton(t.icon, t.label, enabled) { model.choose(t) }
}

/** What can be done with what is chosen. */
@Composable
internal fun ObjectStrip(model: MarkupModel, pages: Int, enabled: Boolean, onAllPages: () -> Unit, onExport: (Signed) -> Unit) = Strip {
    val item = model.one
    val look = item?.look
    when (look) {
        is Words -> {
            StripButton(Icons.Outlined.Tune, "Properties", enabled) { model.openPanel(Open.OPTIONS) }
            if (look.day == null) StripButton(Icons.Outlined.Edit, "Edit", enabled) { model.openPanel(Open.TYPE) }
        }
        is Drawing -> StripButton(Icons.Outlined.AutoFixNormal, "Erase", enabled) { model.erase() }
        null -> {
            model.alike.firstOrNull()?.look?.let { l ->
                if (l !is Drawing && l !is Patch && l !is Blur) StripButton(Icons.Outlined.Tune, "Properties", enabled) { model.openPanel(Open.OPTIONS) }
            }
            StripButton(Icons.Outlined.AlignHorizontalLeft, "Align", enabled) { model.openPanel(Open.ALIGN) }
        }
        is Patch, Blur -> Unit
        else -> StripButton(Icons.Outlined.Edit, "Edit", enabled) { model.openPanel(Open.OPTIONS) }
    }
    StripButton(Icons.Outlined.Delete, "Delete", enabled) { model.delete() }
    StripButton(Icons.Outlined.ContentCopy, "Duplicate", enabled) { model.duplicate() }
    if (item == null) return@Strip
    if (look is Signed) StripButton(Icons.Outlined.FileDownload, "Export", enabled) { onExport(look) }
    if (pages > 1 && (look is Words || look is Signed)) StripButton(Icons.Outlined.LibraryAdd, "All pages", enabled, onClick = onAllPages)
    if (model.marks.canShift(item, up = true)) StripButton(Icons.Outlined.FlipToFront, "Forward", enabled) { model.shift(up = true) }
    if (model.marks.canShift(item, up = false)) StripButton(Icons.Outlined.FlipToBack, "Back", enabled) { model.shift(up = false) }
}

/** Options over the bottom bar: at most two fifths of the screen if the page is above them, so that it can still be seen. */
@Composable
private fun Options(content: @Composable ColumnScope.() -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            (if (LocalRoomy.current) Modifier else Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.4f).dp)).verticalScroll(rememberScrollState()).centredColumn().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), content = content
        )
    }
}

@Composable
private fun SwitchLine(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically
) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Switch(on, onCheckedChange = null)
}

/** The pen of Mark up, Hide and Erase, under what there is to know about it. [onDot] hears when a slider is held: its size then shows on the page. */
@Composable
internal fun SketchPanel(model: MarkupModel, note: String?, onDot: (Boolean) -> Unit) {
    val s = model.sketch ?: return
    Options {
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (s.target == null) {
            if (s.covers) SwitchLine("Match the page's colour", model.autoColor, model::autoColor)
            ColourLine("Colour", if (s.covers) Palette.HIDE else Palette.MARK_UP, s.brush.color.takeUnless { s.covers && model.autoColor }, if (s.covers) "hide" else "pen", solid = true) { c -> c?.let(model::color) }
        }
        AmountLine("Size", s.brush.size, 5f..100f, "${s.brush.size.roundToInt()}", { onDot(false) }) { v -> onDot(true); model.brush { it.copy(size = v) } }
        if (s.target == null && !s.covers) AmountLine("Opacity", s.brush.opacity, 0.05f..1f, "${(s.brush.opacity * 100).roundToInt()} %", { onDot(false) }) { v -> onDot(true); model.brush { it.copy(opacity = v) } }
    }
}

/** The field for the text of an object, and how the letters look that are marked in it, or all; the page shows it as it is typed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TypePanel(model: MarkupModel, item: Item) {
    val look = item.look as? Words ?: return
    var typed by remember(item.id) { mutableStateOf(TextFieldValue(look.text, TextRange(look.text.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(item.id) { runCatching { focus.requestFocus() } }
    // Undo and Redo change it, too.
    LaunchedEffect(look.text) { (model.one?.look as? Words)?.text?.let { if (it != typed.text) typed = TextFieldValue(it, TextRange(it.length)) } }
    fun change(new: TextFieldValue) {
        val v = typed.text.nextInList(new.text, new.selection.end)?.let { (text, at) -> TextFieldValue(text, TextRange(at)) } ?: new
        typed = v
        if (v.text != (model.one?.look as? Words)?.text) model.change { (it as Words).retyped(v.text) }
    }
    val from = typed.selection.min
    val to = typed.selection.max
    val looks = look.looks(from, to)
    // Each choice is a step of its own, and so is what was typed before it.
    fun step(by: () -> Unit) { model.done(); by(); model.done() }
    fun set(by: (Letters) -> Letters) = step { model.change { (it as Words).changed(from, to, by) } }
    Options {
        OutlinedTextField(
            typed, ::change, label = { Text("Text") }, maxLines = 4, modifier = Modifier.fillMaxWidth().focusRequester(focus),
            textStyle = LocalTextStyle.current.asWritten, trailingIcon = { TemplateButton { step { change(typed.with(it)) } } }
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            val bold = looks.all { it.bold }
            val italic = looks.all { it.italic }
            Toggle(Icons.Outlined.FormatBold, "Bold", bold) { on -> set { it.copy(bold = on) } }
            Toggle(Icons.Outlined.FormatItalic, "Italic", italic) { on -> set { it.copy(italic = on) } }
            Toggle(Icons.AutoMirrored.Outlined.FormatListBulleted, "List", look.text.isNotEmpty() && look.isList(from, to)) { on ->
                val (new, moved) = look.listed(on, from, to)
                typed = TextFieldValue(new.text, TextRange(moved(typed.selection.start), moved(typed.selection.end)))
                step { model.change { new } }
            }
            fun size(by: Float) = set { it.copy(size = ((it.size / model.enlarged + by).roundToInt().coerceIn(8, 240)) * model.enlarged) }
            IconButton(onClick = { size(-2f) }) { Icon(Icons.Outlined.TextDecrease, contentDescription = "Smaller letters") }
            IconButton(onClick = { size(2f) }) { Icon(Icons.Outlined.TextIncrease, contentDescription = "Larger letters") }
            FontMenu(looks.map { it.font }.distinct().singleOrNull()) { f -> set { it.copy(font = f) } }
            ColourSwatches("Colour", Palette.TEXT, looks.map { it.color }.distinct().singleOrNull(), "text", mixed = true) { c -> c?.let { set { l -> l.copy(color = c) } } }
        }
    }
}

@Composable
private fun FontMenu(font: Font?, onFont: (Font) -> Unit) = Box {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(font?.label ?: "Fonts", maxLines = 1) }
    DropdownMenu(open, { open = false }) {
        for (f in Font.entries) DropdownMenuItem({ Text(f.label, fontFamily = remember(f) { FontFamily(f.load(context)) }) }, onClick = { open = false; onFont(f) })
    }
}

/** What all of them have in common; null if they differ. */
private fun <T, R> List<T>.common(of: (T) -> R): R? = map(of).distinct().singleOrNull()

private fun <T> List<T>.differ(of: (T) -> Any?): Boolean = map(of).distinct().size > 1

/** Said instead of an amount if they differ. */
private const val SEVERAL = "Different"

/** How the chosen objects look, all of one kind. A slider that is let go, and every other choice, is one step to undo. */
@Composable
internal fun OptionsPanel(model: MarkupModel, items: List<Item>, onReplace: () -> Unit) {
    fun live(by: (Look) -> Look) = model.change(by)
    fun set(by: (Look) -> Look) { model.change(by); model.done() }
    Options {
        when (items.first().look) {
            is Words -> WordsOptions(items.map { it.look as Words }, model.enlarged, { by -> live { by(it as Words) } }, { by -> set { by(it as Words) } }, model::done)
            is Photo -> {
                val looks = items.map { it.look as Photo }
                val opacity = looks.common { it.opacity }
                AmountLine("Opacity", opacity ?: looks[0].opacity, 0f..1f, opacity?.let { "${(it * 100).roundToInt()} %" } ?: SEVERAL, model::done) { v -> live { (it as Photo).copy(opacity = v) } }
                SwitchLine("Transparent background", looks.all { it.clear }) { on -> set { (it as Photo).copy(clear = on) } }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    if (items.size == 1) StripButton(Icons.Outlined.Crop, "Crop", true) { model.openPanel(Open.CROP) }
                    StripButton(Icons.Outlined.Flip, "Flip across", true) { set { (it as Photo).copy(flipX = !it.flipX) } }
                    StripButton(Icons.Outlined.Flip, "Flip down", true, turned = 90f) { set { (it as Photo).copy(flipY = !it.flipY) } }
                    if (items.size == 1) StripButton(Icons.Outlined.PhotoLibrary, "Replace", true, onClick = onReplace)
                }
            }
            is Shape -> {
                val looks = items.map { it.look as Shape }
                val filled = looks.filter { it.kind.filled }
                val line = looks.common { it.line / model.enlarged }
                if (filled.isNotEmpty()) ColourLine("Fill", Palette.SHAPE, filled.common { it.fill }, "fill", none = true, mixed = filled.differ { it.fill }) { c -> set { (it as Shape).copy(fill = c) } }
                AmountLine("Border", line ?: (looks[0].line / model.enlarged), 1f..30f, line?.let { "${it.roundToInt()}" } ?: SEVERAL, model::done) { v -> live { (it as Shape).copy(line = v.roundToInt() * model.enlarged) } }
                ColourLine("Border colour", Palette.SHAPE, looks.common { it.edge }, "border", none = true, mixed = looks.differ { it.edge }) { c -> set { (it as Shape).copy(edge = c) } }
                SwitchLine("Keep proportions", looks.all { it.ratio }) { on -> set { (it as Shape).copy(ratio = on) } }
            }
            is Mark -> ColourLine("Colour", Palette.FORM, items.common { (it.look as Mark).color }, "mark") { c -> c?.let { set { l -> (l as Mark).copy(color = c) } } }
            is Signed -> ColourLine("Colour", Palette.FORM, items.common { (it.look as Signed).color }, "signature", solid = true) { c -> c?.let { set { l -> (l as Signed).copy(color = c) } } }
            is Drawing, is Patch, Blur -> Unit
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WordsOptions(all: List<Words>, enlarged: Float, live: ((Words) -> Words) -> Unit, set: ((Words) -> Words) -> Unit, done: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val look = all.first()
    val looks = all.flatMap { it.looks() }
    fun letters(by: (Letters) -> Letters) = set { it.changed(by = by) }
    look.day?.let { day ->
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { asking = true }) {
                Icon(Icons.Outlined.Event, contentDescription = null)
                Text(look.text, Modifier.padding(start = 8.dp))
            }
            Segments(DateStyle.entries.map { it to it.label }, look.style) { style -> set { it.on(day, style) } }
        }
        if (asking) {
            val state = rememberDatePickerState(initialSelectedDateMillis = day * DAY)
            DatePickerDialog(
                onDismissRequest = { asking = false },
                confirmButton = { TextButton(onClick = { asking = false; state.selectedDateMillis?.let { ms -> set { it.on(Math.floorDiv(ms, DAY), it.style) } } }) { Text("Use") } },
                dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } }
            ) { DatePicker(state) }
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        for (f in Font.entries) {
            val family = remember(f) { FontFamily(f.load(context)) }
            FilterChip(looks.all { it.font == f }, { letters { it.copy(font = f) } }, { Text(f.label, fontFamily = family) }, Modifier.padding(end = 8.dp))
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (looks.any { it.font.styles }) {
            Toggle(Icons.Outlined.FormatBold, "Bold", looks.all { it.bold }) { on -> letters { it.copy(bold = on) } }
            Toggle(Icons.Outlined.FormatItalic, "Italic", looks.all { it.italic }) { on -> letters { it.copy(italic = on) } }
        }
        Toggle(Icons.AutoMirrored.Outlined.FormatAlignLeft, "Align left", all.all { it.align == Align.START }) { set { it.copy(align = Align.START) } }
        Toggle(Icons.Outlined.FormatAlignCenter, "Align centre", all.all { it.align == Align.CENTRE }) { set { it.copy(align = Align.CENTRE) } }
        Toggle(Icons.AutoMirrored.Outlined.FormatAlignRight, "Align right", all.all { it.align == Align.END }) { set { it.copy(align = Align.END) } }
        if (look.day == null) Toggle(Icons.AutoMirrored.Outlined.FormatListBulleted, "List", all.all { it.isList() }) { on -> set { it.listed(on).first } }
    }
    val size = looks.common { it.size / enlarged }
    AmountLine("Size", size ?: (look.size / enlarged), 8f..240f, size?.let { "${it.roundToInt()}" } ?: SEVERAL, done) { v -> live { w -> w.changed { it.copy(size = v.roundToInt() * enlarged) } } }
    ColourLine("Colour", if (look.day == null) Palette.TEXT else Palette.FORM, looks.common { it.color }, if (look.day == null) "text" else "date") { c -> c?.let { letters { l -> l.copy(color = c) } } }
    ColourLine("Background", Palette.TEXT, all.common { it.back }, "background", none = true, mixed = all.differ { it.back }) { c -> set { it.copy(back = c) } }
}

private const val DAY = 86_400_000L

@Composable
private fun Toggle(icon: ImageVector, label: String, on: Boolean, onChange: (Boolean) -> Unit) = IconToggleButton(on, onChange) { Icon(icon, contentDescription = label) }

/** Lines up several objects. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AlignPanel(model: MarkupModel) = Options {
    for (row in Side.entries.chunked(3)) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        for (side in row) StripButton(
            when (side) {
                Side.LEFT -> Icons.Outlined.AlignHorizontalLeft
                Side.CENTRE -> Icons.Outlined.AlignHorizontalCenter
                Side.RIGHT -> Icons.Outlined.AlignHorizontalRight
                Side.TOP -> Icons.Outlined.AlignVerticalTop
                Side.MIDDLE -> Icons.Outlined.AlignVerticalCenter
                Side.BOTTOM -> Icons.Outlined.AlignVerticalBottom
            }, side.label, true
        ) { model.align(side) }
    }
}

/** Whether Select is for objects or for a part of the page, and what can be done with that. */
@Composable
internal fun SelectPanel(model: MarkupModel, enabled: Boolean, onShare: (File) -> Unit, onKeep: () -> Unit) = Options {
    Segments(listOf(false to "Objects", true to "Area"), model.framing, Modifier.fillMaxWidth(), width = null, enabled = enabled, onSelect = model::framing)
    if (model.part != null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        StripButton(Icons.Outlined.AddPhotoAlternate, "Put on the page", enabled) { model.placePart() }
        StripButton(Icons.Outlined.PictureAsPdf, "Save as PDF", enabled, onClick = onKeep)
        StripButton(Icons.Outlined.Share, "Share picture", enabled) { model.sharePart(onShare) }
    }
}

/** The shapes, four in a row, six on wide screens. */
@Composable
internal fun ShapeSheet(onDismiss: () -> Unit, onShape: (ShapeKind) -> Unit) = PrintJetSheet(onDismiss) {
    ToolBody {
        Text("Shapes", style = MaterialTheme.typography.titleLarge)
        val each = if (LocalConfiguration.current.screenWidthDp >= 520) 6 else 4
        for (row in ShapeKind.entries.chunked(each)) Row(Modifier.fillMaxWidth()) {
            for (kind in row) Box(Modifier.weight(1f).clickable(role = Role.Button) { onShape(kind) }.semantics { contentDescription = kind.label }.padding(12.dp), contentAlignment = Alignment.Center) {
                Outline(52f, kind.ratio.coerceAtMost(1.6f), MaterialTheme.colorScheme.surfaceContainerHighest.takeIf { kind.filled }) { to, w, h, line -> kind.trace(to, w, h, line / 2) }
            }
            repeat(each - row.size) { Box(Modifier.weight(1f)) }
        }
    }
}

/** An outline of one of our own forms as an icon, [width] dp wide. */
@Composable
private fun Outline(width: Float, ratio: Float, fill: Color?, trace: (Tracer, w: Float, h: Float, line: Float) -> Unit) {
    val color = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.size(width.dp, (width / ratio).dp)) {
        val line = 2.dp.toPx()
        val path = android.graphics.Path().also { trace(PathTracer(it), size.width, size.height, line) }.asComposePath()
        fill?.let { drawPath(path, it) }
        drawPath(path, color, style = Stroke(line))
    }
}

/** What a form needs. */
@Composable
internal fun FormSheet(model: MarkupModel, onDismiss: () -> Unit, onSignature: () -> Unit) = PrintJetSheet(onDismiss) {
    ToolBody {
        Text("Fill in a form", style = MaterialTheme.typography.titleLarge)
        Panel {
            for (kind in MarkKind.entries) {
                Row2(kind.label, leading = { Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Outline(20f, 1f, MaterialTheme.colorScheme.onSurface.takeIf { kind == MarkKind.DOT }) { to, w, h, _ -> kind.trace(to, w, h) } } }, onClick = { model.place(Mark(kind, model.prefs.mark)) })
                RowDivider()
            }
            Row2("Today's date", model.prefs.date.text, leading = { Icon(Icons.Outlined.Event, contentDescription = null) }, onClick = { model.place(model.prefs.date) })
            RowDivider()
            Row2("Text", leading = { Icon(Icons.Outlined.TextFields, contentDescription = null) }, onClick = { model.choose(MarkTool.TEXT) })
            RowDivider()
            Row2("Signature", leading = { Icon(Icons.Outlined.Gesture, contentDescription = null) }, onClick = onSignature)
        }
    }
}

@Composable
internal fun ImageSheet(replace: Boolean, onDismiss: () -> Unit, onGallery: () -> Unit, onCamera: () -> Unit) = PrintJetSheet(onDismiss) {
    ToolBody {
        Text(if (replace) "Replace the picture" else "Add a picture", style = MaterialTheme.typography.titleLarge)
        Panel {
            Row2("Gallery", leading = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) }, onClick = onGallery)
            RowDivider()
            Row2("Camera", leading = { Icon(Icons.Outlined.PhotoCamera, contentDescription = null) }, onClick = onCamera)
        }
    }
}
