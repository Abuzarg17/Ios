package app.printjet.ui

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The places of the marked words, joined where they stand beside each other. */
internal fun PageMarks.stripes(): List<Rect> = marked.groupBy { it.line }.values.map { l ->
    Rect(l.minOf { it.box.left }, l.minOf { it.box.top }, l.maxOf { it.box.right }, l.maxOf { it.box.bottom })
}

/** Puts [text] on the clipboard. Android refuses very long texts. */
internal fun copyText(context: Context, clipboard: ClipboardManager, text: String) {
    val done = runCatching { clipboard.setText(AnnotatedString(text)) }.isSuccess
    // From Android 13 on, the phone shows by itself what was copied.
    if (!done) Toast.makeText(context, "That is too much to copy. Mark a shorter part.", Toast.LENGTH_LONG).show()
    else if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Text copied", Toast.LENGTH_SHORT).show()
}

/**
 * The marked words over a page, with a handle at each end, and Android's own little menu: Copy
 * and Select all. [toScreen] and [toPage] lead from places on the page to the frame and back.
 * The menu waits until the page is [still].
 */
@Composable
internal fun MarksLayer(marks: PageMarks, toScreen: (Offset) -> Offset, toPage: (Offset) -> Offset, still: Boolean, onMarks: (PageMarks?) -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    val menu = LocalTextToolbar.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var root by remember { mutableStateOf(Offset.Zero) }
    var frame by remember { mutableStateOf(Rect.Zero) }
    var dragging by remember { mutableStateOf(false) }
    val place by rememberUpdatedState(toScreen)

    LaunchedEffect(marks, still, dragging, frame) {
        if (!still || dragging) return@LaunchedEffect menu.hide()
        val lines = marks.stripes()
        val around = Rect(place(Offset(lines.minOf { it.left }, lines.minOf { it.top })), place(Offset(lines.maxOf { it.right }, lines.maxOf { it.bottom })))
        if (!around.overlaps(frame)) return@LaunchedEffect menu.hide()
        menu.showMenu(
            around.intersect(frame).translate(root),
            onCopyRequested = { copyText(context, clipboard, marks.text); onMarks(null) },
            onSelectAllRequested = { onMarks(marks.all()) }
        )
    }
    DisposableEffect(menu) { onDispose { menu.hide() } }

    Box(
        Modifier.fillMaxSize().clipToBounds().onGloballyPositioned {
            root = it.positionInRoot()
            frame = Rect(0f, 0f, it.size.width.toFloat(), it.size.height.toFloat())
        }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            for (r in marks.stripes()) {
                val from = toScreen(r.topLeft)
                drawRect(color.copy(alpha = 0.3f), from, (toScreen(r.bottomRight) - from).let { androidx.compose.ui.geometry.Size(it.x, it.y) })
            }
        }
        val first = marks.marked.first()
        val last = marks.marked.last()
        Handle("Start of the marked text", first.text, first.box, true, toScreen, toPage, { dragging = it }, { onMarks(marks.start(it)) }) { onMarks(marks.startBy(it)) }
        Handle("End of the marked text", last.text, last.box, false, toScreen, toPage, { dragging = it }, { onMarks(marks.end(it)) }) { onMarks(marks.endBy(it)) }
    }
}

/** A drop under the first or the last marked word, to drag to another one. */
@Composable
private fun Handle(
    name: String, word: String, box: Rect, isStart: Boolean, toScreen: (Offset) -> Offset, toPage: (Offset) -> Offset,
    onDrag: (Boolean) -> Unit, onPlace: (Offset) -> Unit, onStep: (Int) -> Unit
) {
    val under = toScreen(if (isStart) box.bottomLeft else box.bottomRight)
    val half = (toScreen(box.bottomLeft).y - toScreen(box.topLeft).y) / 2
    val latestUnder by rememberUpdatedState(under)
    val latestHalf by rememberUpdatedState(half)
    val latestPlace by rememberUpdatedState(onPlace)
    val latestPage by rememberUpdatedState(toPage)
    val latestDrag by rememberUpdatedState(onDrag)
    Box(
        Modifier
            .absoluteOffset { IntOffset((under.x - (if (isStart) SPACE + DROP else SPACE).toPx()).roundToInt(), under.y.roundToInt()) }
            .size(SPACE * 2 + DROP, SPACE + DROP + 12.dp)
            .semantics {
                contentDescription = name
                stateDescription = word
                customActions = listOf(
                    CustomAccessibilityAction("To the next word") { onStep(1); true },
                    CustomAccessibilityAction("To the word before") { onStep(-1); true }
                )
            }
            .pointerInput(Unit) {
                var at = Offset.Zero
                detectDragGestures(
                    // The finger holds the drop, but the middle of the word's line is meant.
                    onDragStart = { at = latestUnder - Offset(0f, latestHalf); latestDrag(true) },
                    onDragEnd = { latestDrag(false) },
                    onDragCancel = { latestDrag(false) }
                ) { change, by ->
                    change.consume()
                    at += by
                    latestPlace(latestPage(at))
                }
            },
        contentAlignment = Alignment.TopCenter
    ) {
        val round = DROP / 2
        Box(Modifier.size(DROP).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topStart = if (isStart) round else 0.dp, topEnd = if (isStart) 0.dp else round, bottomEnd = round, bottomStart = round)))
    }
}

private val DROP: Dp = 22.dp

/** Around the drop: enough to hit it. */
private val SPACE = 14.dp
