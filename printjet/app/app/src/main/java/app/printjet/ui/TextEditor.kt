package app.printjet.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import app.printjet.Panes
import app.printjet.text.Box as Place
import app.printjet.text.TextPage
import app.printjet.text.TextPiece
import app.printjet.text.TextTable

/**
 * A page and its text, one over the other, or side by side where there is room: tapping a line
 * on the page goes to its text, and writing in a line shows it on the page. [picture] draws the
 * page; [showPage] false leaves the text alone. [notes] stand over the text.
 */
@Composable
fun TextEditor(
    number: Int, page: TextPage?, showPage: Boolean, picture: suspend () -> Bitmap?, modifier: Modifier = Modifier,
    onSay: (String) -> Unit, onEdit: (what: Any?, by: (TextPage) -> TextPage) -> Unit, notes: @Composable () -> Unit
) {
    var chosen by remember(number) { mutableStateOf<Int?>(null) }
    // The line that was tapped on the page last, until the keyboard is there for it.
    var going by remember(number) { mutableStateOf<Going?>(null) }
    val parts = page?.parts.orEmpty()
    val list = rememberLazyListState()
    LaunchedEffect(number) { list.scrollToItem(0) }
    val target = going
    LaunchedEffect(target) {
        val i = parts.indexOfFirst { it.id == target?.id }
        if (i >= 0) list.scrollToItem(i + 1)
    }

    val text: @Composable (Modifier) -> Unit = { m ->
        LazyColumn(m, state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "notes") { Box(Modifier.centredColumn()) { notes() } }
            items(parts, key = { "$number-${it.id}" }) { p ->
                when (p) {
                    is TextPiece -> Line(p, chosen == p.id, going?.takeIf { it.id == p.id }, onChosen = { chosen = p.id; going = null }) { t ->
                        onEdit("line ${p.id}") { it.with(p.copy(text = t)) }
                    }
                    is TextTable -> TextTableEditor(p, Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 12.dp), onMark = { chosen = p.id }, onSay = onSay) { new, what ->
                        onEdit(what) { if (new == null) it.without(p.id) else it.with(new) }
                    }
                }
            }
        }
    }
    val paper: @Composable (Modifier) -> Unit = { m ->
        PagePicture(number, page, chosen, picture, m) { chosen = it; going = Going(it) }
    }

    // The window decides and not the space, which the keyboard makes low: a line whose place changed would lose the cursor.
    val place = modifier.fillMaxWidth()
    when {
        !showPage -> text(place)
        LocalWindowLayout.current.panes == Panes.SIDE_BY_SIDE -> Row(place) {
            paper(Modifier.weight(1f).fillMaxHeight())
            VerticalDivider()
            text(Modifier.weight(1f).fillMaxHeight())
        }
        else -> Column(place) {
            paper(Modifier.fillMaxWidth().weight(0.42f))
            HorizontalDivider()
            text(Modifier.fillMaxWidth().weight(0.58f))
        }
    }
}

/** A line that was tapped on the page: a new one for each tap, as the same line can be tapped again after scrolling away. */
private class Going(val id: Int)

/** The page with a frame around each line of text; the chosen one comes near. */
@Composable
private fun PagePicture(number: Int, page: TextPage?, chosen: Int?, picture: suspend () -> Bitmap?, modifier: Modifier, onChoose: (Int) -> Unit) {
    // The bitmap, or null for one that can't be drawn; no pair yet while it is drawn.
    val drawn by produceState<Pair<Int, Bitmap?>?>(null, number) { value = number to picture() }
    val now = drawn?.takeIf { it.first == number }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        val b = now?.second
        when {
            now == null -> CircularProgressIndicator()
            b == null -> Text("This page can't be shown.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                val zoom = rememberZoom(6f)
                val size = Size(b.width.toFloat(), b.height.toFloat())
                val box = page?.parts?.firstOrNull { it.id == chosen }?.box
                LaunchedEffect(box, zoom.frame, zoom.picture) { if (box != null) zoom.show(box) else zoom.reset() }
                val color = MaterialTheme.colorScheme.primary
                ZoomPicture(
                    b.asImageBitmap(), "Page ${number + 1}. Tap a line to correct it.", zoom = zoom, margin = 8.dp,
                    onTap = { at -> page?.parts?.lastOrNull { it.box.holds(at.x / size.width, at.y / size.height, 0.005f) }?.let { onChoose(it.id) } }
                ) {
                    for (p in page?.parts.orEmpty()) {
                        val from = zoom.toScreen(Offset(p.box.left * size.width, p.box.top * size.height))
                        val to = Size(p.box.width * size.width, p.box.height * size.height) * zoom.scale
                        if (p.id == chosen) drawRect(color, from, to, alpha = 0.18f)
                        drawRect(color, from, to, alpha = if (p.id == chosen) 1f else 0.35f, style = Stroke((if (p.id == chosen) 2.dp else 1.dp).toPx()))
                    }
                }
            }
        }
    }
}

/** Brings a place on the page into the middle, as large as fits, but not larger than is pleasant to read. */
private fun Zoom.show(box: Place) {
    reset()
    if (frame.isEmpty() || picture.isEmpty()) return
    val wide = box.width * picture.width * scale
    val high = box.height * picture.height * scale
    if (wide <= 0f || high <= 0f) return
    val factor = minOf(frame.width * 0.94f / wide, frame.height * 0.4f / high).coerceAtLeast(1f)
    val at = toScreen(Offset((box.left + box.right) / 2 * picture.width, (box.top + box.bottom) / 2 * picture.height))
    by(factor, at, Offset(frame.width / 2, frame.height / 2) - at)
}

private operator fun Size.times(by: Float) = Size(width * by, height * by)

@Composable
private fun Line(piece: TextPiece, chosen: Boolean, going: Going?, onChosen: () -> Unit, onText: (String) -> Unit) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(going) {
        if (going == null) return@LaunchedEffect
        requester.requestFocus()
        // The cursor may have been there, without the keyboard.
        keyboard?.show()
        onChosen()
    }
    Column(Modifier.centredColumn()) {
        BasicTextField(
            piece.text, onText,
            Modifier.fillMaxWidth().focusRequester(requester).onFocusChanged { if (it.isFocused) onChosen() },
            textStyle = MaterialTheme.typography.bodyLarge.asWritten.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary)
        ) { field ->
            Box(
                Modifier.fillMaxWidth().background(if (chosen) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.background)
                    .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) { field() }
        }
        HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
    }
}
