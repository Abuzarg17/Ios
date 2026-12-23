package app.printjet.ui

import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.printjet.pages.EditPage
import app.printjet.pages.Footer
import app.printjet.pages.Letters
import app.printjet.pages.MAX_LINES
import app.printjet.pages.MAX_MARGIN
import app.printjet.pages.MAX_SIZE
import app.printjet.pages.MIN_SIZE
import app.printjet.pages.Notice
import app.printjet.pages.NumberFormat
import app.printjet.pages.Numbering
import app.printjet.pages.PageStamps
import app.printjet.pages.PagesEdit
import app.printjet.pages.PagesModel
import app.printjet.pages.Place
import app.printjet.pages.Side
import kotlin.math.roundToInt

private val SIDES = listOf(Side.LEFT to "Left", Side.CENTRE to "Centre", Side.RIGHT to "Right")

/** The page numbers of all pages: how they look, on a page that shows them. */
@Composable
internal fun NumbersScreen(model: PagesModel, edit: PagesEdit, busy: Boolean, message: String?) {
    // None for the moment between Remove and the grid.
    val n = edit.numbering ?: Numbering()
    val count = edit.pages.size
    var from by remember { mutableStateOf(n) }
    StampFrame("Numbering", model, busy, message, count, startAt = if (n.first) 0 else 1, preview = { index, m ->
        val page = edit.pages[index]
        val stamps = rememberStamps(model, page, index, count, n, edit.footer)
        FramedPage(model, page, stamps, "Page ${index + 1} with its number", m) { w, h ->
            StampBox("Number", stamps.numbers, w, h, n.lines, n.top, { from = n }) {
                // Both sides stay as far from their edge as each other.
                model.number(n.copy(margin = (from.margin + it.left - it.right).coerceIn(0f, MAX_MARGIN), lines = (from.lines + it.lines).coerceIn(1, MAX_LINES)))
            }
        }
    }) {
        Label("Format") { Chips(NumberFormat.entries.map { it to it.text(1, count) }, n.format) { model.number(n.copy(format = it)) } }
        Label("Position") {
            Segments(listOf(true to "Top", false to "Bottom"), n.top, Modifier.fillMaxWidth(), width = null) { model.number(n.copy(top = it)) }
            Segments(SIDES, n.side, Modifier.fillMaxWidth(), width = null) { model.number(n.copy(side = it)) }
        }
        Label("Lines from the edge") { Segments((1..MAX_LINES).map { it to "$it" }, n.lines, Modifier.fillMaxWidth(), width = null) { model.number(n.copy(lines = it)) } }
        SizeLine(n.size) { model.number(n.copy(size = it)) }
        Label("Colour") { InkRow(n.color, inks = STAMP_INKS) { model.number(n.copy(color = it)) } }
        FirstPage(n.first) { model.number(n.copy(first = it)) }
        Remove("Remove numbering") {
            model.number(null)
            model.go(Place.Grid)
            model.note(Notice("Numbering removed") { model.undo() })
        }
    }
}

/** The footer of all pages: its text, how it looks, and its frame on the page. */
@Composable
internal fun FooterScreen(model: PagesModel, edit: PagesEdit, busy: Boolean, message: String?) {
    var f by remember { mutableStateOf(model.footer()) }
    val count = edit.pages.size
    val focus = remember { FocusRequester() }
    fun set(new: Footer) {
        f = new
        model.foot(new)
    }
    var from by remember { mutableStateOf(f) }
    var cut by remember { mutableStateOf(false) }
    StampFrame("Footer", model, busy, message, count, startAt = if (f.first) 0 else 1, preview = { index, m ->
        val page = edit.pages[index]
        val stamps = rememberStamps(model, page, index, count, edit.numbering, f)
        cut = stamps.cut
        FramedPage(model, page, stamps, "Page ${index + 1} with its footer", m) { w, h ->
            StampBox("Footer", stamps.frame, w, h, f.lines, top = false, { from = f }) {
                set(f.framed(from.left + it.left, from.left + from.width + it.right).copy(lines = (from.lines + it.lines).coerceIn(1, MAX_LINES)))
            }
        }
    }) {
        OutlinedTextField(
            f.text, { typed ->
                // The frame grows with the text, on the narrowest page; it can be pulled lower again.
                val new = f.copy(text = typed.take(Footer.LONGEST))
                val (w, h) = edit.pages.map { it.shown }.minBy { (w, h) -> w / h }
                set(new.copy(lines = maxOf(new.lines, model.setter.linesOf(new, w, h))))
            }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Text on every page") }, textStyle = LocalTextStyle.current.asWritten, maxLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
        )
        LaunchedEffect(Unit) { if (f.text.isEmpty()) focus.requestFocus() }
        if (cut) Text("The text doesn't fit. Make it smaller, or its frame wider or higher.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Font", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            MenuChoice(Letters.entries.map { it to it.label }, f.letters) { set(f.copy(letters = it)) }
        }
        if (f.letters.styles) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(f.bold, { set(f.copy(bold = !f.bold)) }, { Text("Bold") })
            FilterChip(f.italic, { set(f.copy(italic = !f.italic)) }, { Text("Italic") })
        }
        SizeLine(f.size) { set(f.copy(size = it)) }
        Label("Position") { Segments(SIDES, f.side, Modifier.fillMaxWidth(), width = null) { set(f.copy(side = it)) } }
        Label("Lines") { Segments((1..MAX_LINES).map { it to "$it" }, f.lines, Modifier.fillMaxWidth(), width = null) { set(f.copy(lines = it)) } }
        Label("Colour") { InkRow(f.color, inks = STAMP_INKS) { set(f.copy(color = it)) } }
        FirstPage(f.first) { set(f.copy(first = it)) }
        if (f.text.isNotBlank()) Remove("Remove footer") {
            model.removeFooter()
            model.go(Place.Grid)
            model.note(Notice("Footer removed") { model.undo() })
        }
    }
}

/** A page above and its settings below, or side by side ([PagePanes]). What is set counts at once; Done and Back leave it so. */
@Composable
private fun StampFrame(
    title: String, model: PagesModel, busy: Boolean, message: String?, count: Int, startAt: Int,
    preview: @Composable (index: Int, Modifier) -> Unit, settings: @Composable ColumnScope.() -> Unit
) {
    var page by rememberSaveable { mutableIntStateOf(maxOf(startAt, model.first).coerceAtMost(count - 1)) }
    val back = { model.go(Place.Grid) }
    BackHandler { back() }
    ToolScaffold(title, back, busy, actions = { TextButton(onClick = back) { Text("Done") } }) {
        message?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { model.say(null) } } }
        val index = page.coerceAtMost(count - 1)
        PagePanes(
            steps = { PageSteps(index, count) { page = it } },
            page = { m -> preview(index, m.padding(horizontal = 24.dp, vertical = 8.dp)) },
            half = true
        ) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = settings) }
    }
}

/** How a frame was pulled: its sides by a part of the page's width, its inner edge by lines. */
private class Pulled(val left: Float = 0f, val right: Float = 0f, val lines: Int = 0)

/**
 * The frame [r] of what stands on every page, [lines] high: its sides can be dragged, and its
 * inner edge, the upper one or with [top] the lower one. [onPull] gets how far since [onStart].
 */
@Composable
private fun StampBox(name: String, r: RectF?, w: Float, h: Float, lines: Int, top: Boolean, onStart: () -> Unit, onPull: (Pulled) -> Unit) {
    val box by rememberUpdatedState(r)
    val high by rememberUpdatedState(lines)
    val start by rememberUpdatedState(onStart)
    val pull by rememberUpdatedState(onPull)
    val color = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxSize().semantics {
            if (r != null) {
                contentDescription = "$name's frame, ${(r.width() / w * 100).roundToInt()} per cent of the page wide, $lines ${if (lines == 1) "line" else "lines"} high"
                customActions = listOf(
                    "Wider on the left" to Pulled(left = -STEP), "Narrower on the left" to Pulled(left = STEP), "Wider on the right" to Pulled(right = STEP),
                    "Narrower on the right" to Pulled(right = -STEP), "Further from the edge" to Pulled(lines = 1), "Nearer to the edge" to Pulled(lines = -1)
                ).map { (label, by) -> CustomAccessibilityAction(label) { onStart(); onPull(by); true } }
            }
        }.pointerInput(w, h, top) {
            val k = size.width / w
            val reach = 28.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown()
                val from = box ?: return@awaitEachGesture
                val (grip, at) = grips(from, top).map { (grip, at) -> grip to at * k }.minBy { (down.position - it.second).getDistance() }
                if ((down.position - at).getDistance() > reach) return@awaitEachGesture
                start()
                val line = from.height() / high * if (top) 1 else -1
                drag(down.id) { change ->
                    change.consume()
                    // From where it was taken, so the finger and the frame never drift apart.
                    val way = (change.position - down.position) / k
                    pull(if (grip == Grip.LEFT) Pulled(left = way.x / w) else if (grip == Grip.RIGHT) Pulled(right = way.x / w) else Pulled(lines = (way.y / line).roundToInt()))
                }
            }
        }
    ) {
        if (r == null) return@Canvas
        val k = size.width / w
        drawRect(color, Offset(r.left, r.top) * k, Size(r.width(), r.height()) * k, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
        // Just outside the frame, so that they don't cover what stands in it.
        val out = 6.dp.toPx()
        for ((grip, at) in grips(r, top)) {
            val middle = at * k + when (grip) { Grip.LEFT -> Offset(-out, 0f); Grip.RIGHT -> Offset(out, 0f); Grip.TOP -> Offset(0f, -out); else -> Offset(0f, out) }
            drawCircle(color, 6.dp.toPx(), middle)
            drawCircle(Color.White, 3.dp.toPx(), middle)
        }
    }
}

private fun grips(r: RectF, top: Boolean) = listOf(
    Grip.LEFT to Offset(r.left, r.centerY()), Grip.RIGHT to Offset(r.right, r.centerY()), (if (top) Grip.BOTTOM else Grip.TOP) to Offset(r.centerX(), if (top) r.bottom else r.top)
)

/** Page [index] as it will be, as large as fits, with [frame] over it in the page's own shape. */
@Composable
private fun FramedPage(model: PagesModel, page: EditPage, stamps: PageStamps, description: String, modifier: Modifier, frame: @Composable (w: Float, h: Float) -> Unit) {
    val (w, h) = page.shown
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val k = minOf(maxWidth.value / w, maxHeight.value / h)
        Box(Modifier.size((w * k).dp, (h * k).dp)) {
            PageFace(model, page, stamps, LARGE, Modifier.fillMaxSize().semantics { contentDescription = description })
            frame(w, h)
        }
    }
}

@Composable
private fun Label(text: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(text, style = MaterialTheme.typography.bodyLarge)
    content()
}

@Composable
private fun SizeLine(size: Int, onSize: (Int) -> Unit) = SliderLine("Size", size.toFloat(), MIN_SIZE.toFloat()..MAX_SIZE.toFloat(), "$size") { onSize(it.roundToInt()) }

@Composable
private fun FirstPage(on: Boolean, onChange: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
    Text("Also on the first page", Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
    Switch(on, onCheckedChange = null)
}

@Composable
private fun ColumnScope.Remove(label: String, onClick: () -> Unit) =
    TextButton(onClick, Modifier.align(Alignment.CenterHorizontally)) { Text(label, color = MaterialTheme.colorScheme.error) }

/** How far TalkBack's actions move a side of the frame, as a part of the page. */
private const val STEP = 0.05f
