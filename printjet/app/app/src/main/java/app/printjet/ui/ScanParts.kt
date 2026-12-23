package app.printjet.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.RotateLeft
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.printjet.scan.DocFilter
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

// Pieces shared by the Scan, Scan document and Web page screens.

/** A settings line: icon, label, and the control on the right (like the print screen's). */
@Composable
fun OptionLine(icon: ImageVector, label: String, control: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
            .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        control()
    }
}

/** Two or three choices as a segmented button row; [width] is per option, and [can] says whether it can be chosen now. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Segments(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, width: Dp? = 88.dp, enabled: Boolean = true, can: (T) -> Boolean = { true }, onSelect: (T) -> Unit) {
    val m = if (width != null) modifier.width(width * options.size) else modifier
    SingleChoiceSegmentedButtonRow(m) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                enabled = enabled && can(value),
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                // By itself only the chosen one is grey when it is off.
                colors = SegmentedButtonDefaults.colors(disabledInactiveContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)),
                icon = {},
                // Large text: words go under each other; a single word isn't broken in two.
                label = { Text(label, maxLines = if (isTextLarge() && ' ' in label) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
            )
        }
    }
}

/** A text button that opens a menu of choices. */
@Composable
fun <T> MenuChoice(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text(options.firstOrNull { it.first == selected }?.second ?: "")
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { onSelect(value); open = false })
            }
        }
    }
}

/**
 * The bottom bar: a summary on the left, each text in at most [lines], the actions on the right.
 * Large text takes up to three lines, and goes above the actions if there isn't room for it beside them:
 * else it would be cut to a word that says nothing.
 */
@Composable
fun ToolFooter(title: String, subtitle: String?, lines: Int = 1, actions: @Composable RowScope.() -> Unit) {
    val large = isTextLarge()
    val most = if (large) maxOf(lines, 3) else lines
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Layout(
                listOf(
                    {
                        Column {
                            if (title.isNotEmpty()) Text(title, style = MaterialTheme.typography.titleMedium, maxLines = most, overflow = TextOverflow.Ellipsis)
                            subtitle?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = most, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions) }
                ),
                Modifier
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .centredColumn()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) { (summary, buttons), space ->
                val width = space.maxWidth
                val gap = 8.dp.roundToPx()
                val right = buttons.single().measure(Constraints(maxWidth = width))
                val room = (width - right.width - gap).coerceAtLeast(0)
                val above = large && summary.single().maxIntrinsicWidth(Constraints.Infinity) > room
                val left = summary.single().measure(Constraints(maxWidth = if (above) width else room))
                val height = if (above) left.height + gap + right.height else maxOf(left.height, right.height)
                layout(width, height) {
                    left.placeRelative(0, if (above) 0 else (height - left.height) / 2)
                    right.placeRelative(width - right.width, if (above) height - right.height else (height - right.height) / 2)
                }
            }
        }
    }
}

/** A problem or a note, with a close button. */
@Composable
fun MessageCard(text: String, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
            IconButton(onClick = onDismiss) {
                Icon(Icons.Outlined.Close, contentDescription = "Dismiss", tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

/**
 * A page's picture as it is set (or with [mode]), made off the main thread; the last one stays until the
 * new one is there. While a slider moves, only as many are made as the phone keeps up with.
 */
@Composable
internal fun pageBitmap(page: ScanPage, edge: Int, mode: DocFilter.Mode? = null): ImageBitmap? {
    val latest by rememberUpdatedState(page)
    val bmp by produceState<ImageBitmap?>(null, page.id, edge, mode) {
        snapshotFlow { latest }.conflate().collect { p ->
            val made = withContext(Dispatchers.IO) {
                try { ScanImaging.thumbnail(p, edge, mode)?.asImageBitmap() } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            }
            // Under Compose's test clock this goes on on the loading thread, where the screen can miss it.
            withContext(Dispatchers.Main.immediate) { value = made }
        }
    }
    return bmp
}

/** The page as a sheet of paper, as large as fits in the box, with a shadow. */
@Composable
internal fun PaperImage(bmp: ImageBitmap, description: String?, inset: Dp, elevation: Dp) {
    val ratio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
    Image(
        bmp, contentDescription = description, contentScale = ContentScale.FillBounds,
        modifier = Modifier
            .padding(inset)
            .aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 0.75f)
            .shadow(elevation, RoundedCornerShape(2.dp))
            .background(Color.White)
    )
}

/** A sheet-like thumbnail with the page number under it. */
@Composable
fun PageThumb(page: ScanPage, number: Int, mode: DocFilter.Mode, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bmp = pageBitmap(page, 480, mode)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .clickable(onClick = onClick)
                .semantics { contentDescription = "Page $number" },
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null) {
                PaperImage(bmp, null, 8.dp, 3.dp)
            } else {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        Text("$number", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

/** A placeholder for the page being scanned now. */
@Composable
fun PendingThumb(number: Int, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
        }
        Text("$number", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Pages in rows of [columns], plus an optional extra cell (a pending page or an Add tile). */
@Composable
fun PageGrid(
    pages: List<ScanPage>,
    columns: Int,
    mode: DocFilter.Mode,
    onOpen: (ScanPage) -> Unit,
    extra: (@Composable (Modifier) -> Unit)? = null
) {
    val cells: List<(@Composable (Modifier) -> Unit)> = pages.mapIndexed { i, p ->
        @Composable { m: Modifier -> PageThumb(p, i + 1, mode, m) { onOpen(p) } }
    } + listOfNotNull(extra)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cells.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { cell -> cell(Modifier.weight(1f)) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One page large, with turn, move and delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageSheet(
    page: ScanPage,
    index: Int,
    count: Int,
    mode: DocFilter.Mode,
    onRotate: (Int) -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    PrintJetSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Page ${index + 1} of $count", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            val bmp = pageBitmap(page, 1400, mode)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(380.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer),
                contentAlignment = Alignment.Center
            ) {
                if (bmp != null) {
                    PaperImage(bmp, "Page ${index + 1}", 16.dp, 4.dp)
                } else {
                    CircularProgressIndicator()
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                SheetAction(Icons.AutoMirrored.Outlined.RotateLeft, "Turn left") { onRotate(-90) }
                SheetAction(Icons.AutoMirrored.Outlined.RotateRight, "Turn right") { onRotate(90) }
                SheetAction(Icons.AutoMirrored.Outlined.ArrowBack, "Earlier", enabled = index > 0) { onMove(-1) }
                SheetAction(Icons.AutoMirrored.Outlined.ArrowForward, "Later", enabled = index < count - 1) { onMove(1) }
                SheetAction(Icons.Outlined.Delete, "Delete", tint = MaterialTheme.colorScheme.error) { onDelete() }
            }
        }
    }
}

/** A round icon with its name under it, in a row of actions; with [on] it is a switch. */
@Composable
internal fun SheetAction(
    icon: ImageVector, label: String, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurface, modifier: Modifier = Modifier, on: Boolean? = null, onClick: () -> Unit
) {
    val color = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .then(if (on == null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier.toggleable(on, enabled, Role.Switch) { onClick() })
            .widthIn(min = 60.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (on == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = if (on == true) MaterialTheme.colorScheme.onPrimary else color)
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }
}

/** Padding for a screen body above a footer. */
val ToolBodyPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp)

/** A column body that scrolls, for the tool screens; on a wide window it stays phone-wide, in the middle. */
@Composable
fun ToolBody(modifier: Modifier = Modifier, scroll: ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(scroll)
            .centredColumn()
            .padding(ToolBodyPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}
