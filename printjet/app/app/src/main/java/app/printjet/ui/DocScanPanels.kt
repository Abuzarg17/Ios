package app.printjet.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.BlurOff
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Rectangle
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Waves
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import app.printjet.Panes
import app.printjet.docscan.DocScanModel
import app.printjet.scan.DocFilter
import app.printjet.scan.Fix
import app.printjet.scan.Look
import app.printjet.scan.PageSize
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanPage
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// What opens over or under the pages of Scan document.

/**
 * A picture to work on with its [tools] and [footer]: under it, or beside it where the window is
 * wide and low, so that the picture stays large. On a phone half open they meet at the fold.
 */
@Composable
internal fun WorkArea(modifier: Modifier, picture: @Composable ColumnScope.() -> Unit, footer: @Composable () -> Unit = {}, tools: @Composable ColumnScope.() -> Unit) {
    val layout = LocalWindowLayout.current
    when (layout.panes) {
        Panes.SINGLE -> Column(modifier) {
            picture()
            tools()
            footer()
        }
        Panes.SIDE_BY_SIDE -> Row(modifier) {
            Column(Modifier.width(layout.firstEnd.dp).fillMaxHeight(), content = picture)
            Spacer(Modifier.width((layout.secondStart - layout.firstEnd).dp))
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), content = tools)
                footer()
            }
        }
        Panes.TOP_AND_BOTTOM -> Column(modifier) {
            Column(Modifier.weight(1f), content = picture)
            Column(Modifier.height((layout.height - layout.firstEnd).dp).padding(top = (layout.secondStart - layout.firstEnd).dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), content = tools)
                footer()
            }
        }
    }
}

/** Things to tap in a row, which scrolls if it is too long; beside or under a picture in its own pane there is room for all. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (LocalWindowLayout.current.panes == Panes.SINGLE) {
        Row(modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) { content() }
    } else {
        FlowRow(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

/** A panel in place of the tools: its name, a way to close it, and its content. */
@Composable
private fun ToolPanel(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars).centredColumn()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Close $title") }
            }
            content()
        }
    }
}

/** The filters, each shown on this page, and the strength of the chosen one. */
@Composable
internal fun ColourPanel(doc: DocScanModel, page: ScanPage, strength: Int, onTry: (Int) -> Unit) = ToolPanel("Colour", { doc.panel = null }) {
    ToolRow {
        for (mode in DocFilter.Mode.entries) {
            val chosen = page.look.mode == mode
            val look by produceState(Look(mode), page.id, page.corners, mode, page.look) { value = withContext(Dispatchers.IO) { doc.look(page, mode) } }
            val bmp = pageBitmap(page.copy(look = if (chosen) page.look else look), 256)
            Column(
                Modifier.width(IntrinsicSize.Max).widthIn(min = 80.dp).clip(RoundedCornerShape(8.dp)).selectable(chosen, role = Role.RadioButton) { if (!chosen) doc.setMode(page, mode) }.padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val shape = RoundedCornerShape(6.dp)
                Box(
                    Modifier.size(72.dp, 84.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(if (chosen) 2.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape),
                    contentAlignment = Alignment.Center
                ) {
                    if (bmp == null) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else PaperImage(bmp, null, 6.dp, 1.dp)
                }
                Text(
                    mode.label, style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
    // Kept here as well: a tap ends before the new strength comes back in.
    val last = remember(page.id, page.look) { intArrayOf(strength) }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Strength", style = MaterialTheme.typography.bodyMedium)
        Slider(
            strength.toFloat(), { last[0] = it.roundToInt(); onTry(last[0]) }, Modifier.weight(1f).semantics { contentDescription = "Strength" }, valueRange = 0f..100f,
            onValueChangeFinished = { doc.setStrength(page, last[0]) }
        )
        Text("$strength", style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.widthIn(min = 36.dp))
    }
}

private val Fix.icon: ImageVector
    get() = when (this) {
        Fix.LIGHT -> Icons.Outlined.WbSunny
        Fix.SHARPEN -> Icons.Outlined.BlurOff
        Fix.FINGERS -> Icons.Outlined.TouchApp
        Fix.EDGES -> Icons.Outlined.Rectangle
        Fix.CURVES -> Icons.Outlined.Waves
    }

/** What is being looked for, with a way to end it; only once it takes longer than a moment. */
@Composable
internal fun Stoppable(doc: DocScanModel, modifier: Modifier) {
    val busy by doc.busy.collectAsState()
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(doc.canStop) {
        late = false
        if (doc.canStop) {
            delay(400)
            late = true
        }
    }
    if (doc.canStop && late) Surface(modifier.padding(horizontal = 16.dp, vertical = 8.dp), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.inverseSurface) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${busy ?: "Stopping"}…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
            TextButton(onClick = doc::stop, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary)) { Text("Cancel") }
        }
    }
}

/** What can be put right on the page; each is a switch, so it can be taken back. [onCompare]: Compare is held, or no longer. */
@Composable
internal fun CleanUpPanel(doc: DocScanModel, page: ScanPage, pages: List<ScanPage>, enabled: Boolean, onCompare: (Boolean) -> Unit) = ToolPanel("Clean up", { doc.panel = null }) {
    var reverting by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    val compare by rememberUpdatedState { on: Boolean -> held = on; onCompare(on) }
    Text(
        "Tap what to remove. Tap it again to bring it back.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp)
    )
    ToolRow {
        SheetAction(Icons.Outlined.AutoFixHigh, "All", enabled) { doc.cleanUp(page, null) }
        for (fix in Fix.entries) SheetAction(fix.icon, fix.label, enabled, on = fix in page.fixes) { doc.cleanUp(page, fix) }
        if (page.fixes.isNotEmpty()) {
            // Closed while it is held or switched on: the page shows as it is again.
            DisposableEffect(Unit) { onDispose { compare(false) } }
            Column(
                Modifier.clip(RoundedCornerShape(12.dp))
                    .pointerInput(Unit) { detectTapGestures(onPress = { compare(true); tryAwaitRelease(); compare(false) }) }
                    .semantics(mergeDescendants = true) { role = Role.Button; onClick("Show the page with or without clean-up") { compare(!held); true } }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Compare, contentDescription = null) }
                Spacer(Modifier.height(4.dp))
                Text("Hold to compare", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
        if (pages.any { it.fixes.isNotEmpty() }) SheetAction(Icons.Outlined.RestartAlt, "Revert", enabled) { reverting = true }
    }
    if (reverting) Question("Revert the clean-up?", "It is taken back on all pages of this scan. Filters, crops, turns and sizes stay.", "Revert", onDismiss = { reverting = false }) { doc.revertCleanUp() }
}

/** The page's size in the document, and the quality of all pictures. */
@Composable
internal fun PageSizeSheet(doc: DocScanModel, page: ScanPage, onDismiss: () -> Unit) = PrintJetSheet(onDismiss) {
    val context = LocalContext.current
    var quality by remember { mutableStateOf(PictureQuality.chosen(context)) }
    @Composable
    fun choice(label: String, detail: String, chosen: Boolean, onClick: () -> Unit) = Row2(
        label, detail, Modifier.selectable(chosen, role = Role.RadioButton, onClick = onClick).padding(horizontal = 8.dp),
        leading = { RadioButton(selected = chosen, onClick = null) }
    )
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Text("Page size", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        for (size in PageSize.entries) choice(size.label, size.detail, page.size == size) {
            doc.setSize(page, size)
            onDismiss()
        }
        Text("Picture quality", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp))
        Text(
            "For all documents that PrintJet makes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
        for (q in PictureQuality.entries) choice(
            if (q == PictureQuality.HD) "HD (300 dpi and more)" else q.title, if (q == PictureQuality.HD) "${q.hint}. Not with Original size." else q.hint, quality == q
        ) {
            quality = q
            doc.setQuality(q)
        }
    }
}

/** All pages at once: hold one and drag it to its place, or tap it to go there. */
@Composable
internal fun PageOrder(pages: List<ScanPage>, onBack: () -> Unit, onMove: (ScanPage, Int) -> Unit, onOpen: (ScanPage) -> Unit) = ToolScaffold("Pages", onBack) {
    val grid = rememberLazyGridState()
    var held by remember { mutableStateOf<String?>(null) }
    var by by remember { mutableStateOf(Offset.Zero) }
    // How far down in the grid the finger is.
    var finger by remember { mutableFloatStateOf(0f) }
    // The order while a page is dragged; the store hears of it when it is let go.
    var order by remember { mutableStateOf(pages) }
    LaunchedEffect(pages) { if (held == null) order = pages }
    // As it was when the page was picked up. The moves reach the store one after the other.
    var before by remember { mutableStateOf(pages) }
    val margin = with(LocalDensity.current) { 16.dp.toPx() }

    fun LazyGridItemInfo.area() = Rect(offset.toOffset(), size.toSize())

    /** The held page takes the place it is over; the others make room. */
    fun settle() {
        val items = grid.layoutInfo.visibleItemsInfo
        val me = items.firstOrNull { it.key == held } ?: return
        val over = items.firstOrNull { it.key != held && it.area().contains(me.area().center + by) } ?: return
        // The grid holds on to its first page, and would move along with it.
        if (minOf(me.index, over.index) <= grid.firstVisibleItemIndex) grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
        order = order.toMutableList().apply { add(over.index, removeAt(me.index)) }
        // Under the finger it stays where it was.
        by += me.offset.toOffset() - over.offset.toOffset()
    }

    Text(
        "Hold a page and drag it to its new place.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
    // Near the upper or lower edge the grid moves along, the faster the nearer.
    fun pull(): Float {
        val height = grid.layoutInfo.viewportSize.height.toFloat()
        val near = height / 6
        return when {
            held == null -> 0f
            finger < near && grid.canScrollBackward -> (finger - near).coerceAtLeast(-near)
            finger > height - near && grid.canScrollForward -> (finger - (height - near)).coerceAtMost(near)
            else -> 0f
        }
    }
    val pulls by remember { derivedStateOf { pull() != 0f } }
    LaunchedEffect(pulls) {
        while (pull() != 0f) {
            withFrameNanos {}
            by += Offset(0f, grid.scrollBy(pull() / 8))
            settle()
        }
    }
    LazyVerticalGrid(
        GridCells.Adaptive(104.dp), Modifier.fillMaxSize().pointerInput(Unit) {
            detectDragGesturesAfterLongPress(
                onDragStart = { at ->
                    finger = at.y
                    by = Offset.Zero
                    before = order
                    held = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.area().contains(at - Offset(margin, grid.layoutInfo.beforeContentPadding.toFloat())) }?.key as? String
                },
                onDrag = { change, step ->
                    change.consume()
                    finger = change.position.y
                    by += step
                    settle()
                },
                onDragEnd = {
                    val from = before.indexOfFirst { it.id == held }
                    val to = order.indexOfFirst { it.id == held }
                    if (from >= 0 && to >= 0 && from != to) onMove(before[from], to - from)
                    held = null
                    by = Offset.Zero
                },
                onDragCancel = { held = null; by = Offset.Zero; order = before }
            )
        },
        grid, contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        // The finger that holds a page doesn't scroll.
        userScrollEnabled = held == null
    ) {
        itemsIndexed(order, key = { _, p -> p.id }) { n, p ->
            val mine = p.id == held
            val big by animateFloatAsState(if (mine) 1.06f else 1f, label = "held")
            val bmp = pageBitmap(p, 480)
            Column(
                (if (mine) Modifier.zIndex(1f).graphicsLayer { translationX = by.x; translationY = by.y } else Modifier.animateItem()).scale(big),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { onOpen(p) }
                        .semantics {
                            contentDescription = "Page ${n + 1}"
                            customActions = listOfNotNull(
                                CustomAccessibilityAction("Move earlier") { onMove(p, -1); true }.takeIf { n > 0 },
                                CustomAccessibilityAction("Move later") { onMove(p, 1); true }.takeIf { n < order.lastIndex }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) { if (bmp == null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else PaperImage(bmp, null, 8.dp, 3.dp) }
                Text("${n + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
