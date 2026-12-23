package app.printjet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.printjet.Panes
import app.printjet.pages.EditPage
import app.printjet.pages.Footer
import app.printjet.pages.Numbering
import app.printjet.pages.PageStamps
import app.printjet.pages.PagesModel
import app.printjet.pages.STAMP_BLACK
import app.printjet.pages.StampLine
import app.printjet.pages.StampSetter
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Pieces that the screens of the Pages tool share.

internal val STAMP_INKS = listOf("Black" to STAMP_BLACK, "Blue" to 0xFF10269A.toInt(), "Red" to 0xFFCB160D.toInt())

/** Pixels of a page's long edge: in the grid, and where one page fills the screen. */
internal const val SMALL = 480
internal const val LARGE = 1600

/** [page]'s picture, once it is drawn. */
@Composable
internal fun rememberPicture(model: PagesModel, page: EditPage, edge: Int): ImageBitmap? {
    var picture by remember(page, edge) { mutableStateOf(model.pictures.ready(page, edge)?.asImageBitmap()) }
    LaunchedEffect(page, edge) { if (picture == null) picture = onMain { model.pictures.of(page, edge)?.asImageBitmap() } }
    return picture
}

/** Runs [block], which may work elsewhere, and goes on on the main thread, also where Compose's own coroutines don't (in tests). */
internal suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) { block() }

/** What stands on [page] as the page [index] of [count]. */
@Composable
internal fun rememberStamps(model: PagesModel, page: EditPage, index: Int, count: Int, numbering: Numbering?, footer: Footer?): PageStamps =
    remember(page.shown, index, count, numbering, footer) { page.shown.let { (w, h) -> model.setter.on(index, count, w, h, numbering, footer) } }

/** Numbers and footer over a page that lies at [corner] with [scale] pixels for a point. */
internal fun DrawScope.stamps(setter: StampSetter, lines: List<StampLine>, page: EditPage, corner: Offset, scale: Float) {
    if (lines.isEmpty()) return
    val (w, h) = page.shown
    translate(corner.x, corner.y) { clipRect(right = w * scale, bottom = h * scale) { drawIntoCanvas { setter.draw(it.nativeCanvas, lines, scale) } } }
}

/** A page as it will be, as large as fits into its place. */
@Composable
internal fun PageFace(model: PagesModel, page: EditPage, stamps: PageStamps, edge: Int, modifier: Modifier = Modifier) {
    val picture = rememberPicture(model, page, edge)
    Canvas(modifier) {
        val (w, h) = page.shown
        val scale = minOf(size.width / w, size.height / h)
        val on = Size(w * scale, h * scale)
        val corner = Offset((size.width - on.width) / 2, (size.height - on.height) / 2)
        drawRect(Color.White, corner, on)
        picture?.let {
            drawImage(it, dstOffset = IntOffset(corner.x.roundToInt(), corner.y.roundToInt()), dstSize = IntSize(on.width.roundToInt(), on.height.roundToInt()), filterQuality = FilterQuality.Medium)
        }
        stamps(model.setter, stamps.lines, page, corner, scale)
    }
}

/** Buttons in one row, to scroll sideways where they don't fit; [wrap]: they go on in the next line instead. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActionRow(wrap: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val place = if (LocalWindowLayout.current.rail) Arrangement.Center else Arrangement.Start
    if (wrap) FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), place) { content() }
    else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), place, content = content)
}

/**
 * A page and what is set for it: below each other, or side by side on a wide window, so that the
 * page stays large there. [steps] lead to its neighbours. [half]: below the page, [controls] take
 * half of the height and scroll. The window decides and not the space, which the keyboard changes.
 */
@Composable
internal fun ColumnScope.PagePanes(
    steps: @Composable () -> Unit, page: @Composable (Modifier) -> Unit, half: Boolean = false, controls: @Composable ColumnScope.(beside: Boolean) -> Unit
) {
    val layout = LocalWindowLayout.current
    val low = MaterialTheme.colorScheme.surfaceContainerLow
    if (layout.panes == Panes.SIDE_BY_SIDE) Row(Modifier.weight(1f).fillMaxWidth().imePadding()) {
        page(Modifier.width(layout.firstEnd.dp).fillMaxHeight().navigationBarsPadding())
        Surface(Modifier.padding(start = (layout.secondStart - layout.firstEnd).dp).weight(1f).fillMaxHeight(), color = low) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp).navigationBarsPadding()) {
                steps()
                controls(true)
            }
        }
    } else Column(Modifier.weight(1f).fillMaxWidth().imePadding()) {
        page(Modifier.weight(1f).fillMaxWidth())
        steps()
        if (half) Surface(Modifier.weight(1f).fillMaxWidth(), color = low) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) { controls(false) }
            }
        } else Column(Modifier.navigationBarsPadding()) { controls(false) }
    }
}

@Composable
internal fun ActionButton(icon: ImageVector, label: String, enabled: Boolean, red: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val color = (if (red) cs.error else cs.onSurface).copy(alpha = if (enabled) 1f else 0.38f)
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 56.dp).widthIn(min = 68.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
}

/** What was just done, with its button, for a few seconds or until something else is done. */
@Composable
internal fun NoticeBar(model: PagesModel, enabled: Boolean, modifier: Modifier = Modifier) {
    val notice = model.notice.collectAsState().value ?: return
    val access = LocalAccessibilityManager.current
    if (!notice.stays) LaunchedEffect(notice) {
        delay(access?.calculateRecommendedTimeoutMillis(NOTICE_MILLIS, containsIcons = false, containsText = true, containsControls = notice.action.isNotEmpty()) ?: NOTICE_MILLIS)
        if (model.notice.value === notice) model.note(null)
    }
    Snackbar(
        modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
        action = if (notice.action.isEmpty()) null else ({
            TextButton(onClick = { notice.run() }, enabled = enabled) { Text(notice.action, color = MaterialTheme.colorScheme.inversePrimary.copy(alpha = if (enabled) 1f else 0.38f)) }
        })
    ) { Text(notice.text) }
}

/** One of a few, as chips that go on in the next line where they don't fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Chips(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onSelect: (T) -> Unit) =
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, label) in options) FilterChip(value == selected, { onSelect(value) }, { Text(label) })
    }

/** Page [index] of [count], with the way to its neighbours; [onNumber] lets the user type another one. */
@Composable
internal fun PageSteps(index: Int, count: Int, onNumber: (() -> Unit)? = null, onPage: (Int) -> Unit) {
    if (count > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onPage(index - 1) }, enabled = index > 0) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous page") }
        val text = "Page ${index + 1} of $count"
        if (onNumber == null) Text(text, style = MaterialTheme.typography.labelLarge)
        else TextButton(onClick = onNumber, Modifier.semantics { contentDescription = "$text. Go to another page" }) { Text(text) }
        IconButton(onClick = { onPage(index + 1) }, enabled = index < count - 1) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next page") }
    }
}

private const val NOTICE_MILLIS = 6000L
