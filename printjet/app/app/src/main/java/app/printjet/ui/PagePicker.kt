package app.printjet.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.printjet.PageChoice
import app.printjet.PagePicker
import app.printjet.PageSet
import app.printjet.PageThumbnails
import app.printjet.PrintDocument

// The page picker: every page of the document under the print screen's preview, ticked when it
// prints. The same pages, larger, in the "See all" grid and in the Pages sheet's Choose pages.

/** Height of a page in the strip: five or six pages show at once, as on the iPhone. */
private val StripPage = 64.dp

/** Pictures are drawn at most this many pixels on their long edge: light, whatever the screen. */
private const val STRIP_EDGE = 320
private const val GRID_EDGE = 480

/** A4 portrait, for a page whose size isn't read yet. */
private const val A4_SHAPE = 595f / 842f

/** The shape of page [index] (width over height); null until the sizes are read. */
internal fun pageShape(sizes: List<Pair<Double, Double>>?, index: Int): Float? {
    if (sizes == null) return null
    return sizes.getOrNull(index)?.let { (w, h) -> (w / h).toFloat() }?.takeIf { it.isFinite() && it > 0f } ?: A4_SHAPE
}

/** "Page 3, will print" or "Photo 3, skipped", as TalkBack reads a page of the picker. */
internal fun pageDescription(photos: Boolean, index: Int, on: Boolean) =
    "${if (photos) "Photo" else "Page"} ${index + 1}, ${if (on) "will print" else "skipped"}"

/**
 * The Pages card under the preview: every page (every photo of a photo job) with its number and
 * a tick, All and None, and See all larger. A tap includes or skips a page.
 */
@Composable
fun PagesCard(
    doc: PrintDocument,
    sizes: List<Pair<Double, Double>>?,
    ticked: Set<Int>,
    thumbs: PageThumbnails,
    onToggle: (Int) -> Unit,
    onAll: () -> Unit,
    onNone: () -> Unit,
    onSeeAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val count = doc.pageCount
    val photos = doc.kind == PrintDocument.Kind.IMAGES
    Panel(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // One text, so it wraps rather than squeezes with a large font.
            Text(
                buildAnnotatedString {
                    withStyle(MaterialTheme.typography.titleMedium.toSpanStyle()) { append(if (photos) "Photos" else "Pages") }
                    append("  ")
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append("${ticked.size} of $count will print") }
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    }
            )
            TextButton(onClick = onAll, enabled = ticked.size < count) { Text("All") }
            TextButton(onClick = onNone, enabled = ticked.isNotEmpty()) { Text("None") }
        }
        LazyRow(
            state = rememberLazyListState(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
        ) {
            items(count, key = { it }) { i ->
                val shape = pageShape(sizes, i)
                // Upright pages at full height; sideways ones (most photos) as wide as it, so every
                // page weighs about the same and the strip shows as many as it can.
                PickThumb(
                    doc, i, i in ticked, photos, shape,
                    frame = DpSize(StripPage * (shape ?: A4_SHAPE).coerceIn(0.5f, 1f), StripPage),
                    maxEdge = STRIP_EDGE, thumbs = thumbs, onToggle = onToggle, badge = 18.dp
                )
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        TextButton(
            onClick = onSeeAll,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
        ) {
            Text(if (photos) "See all photos larger" else "See all pages larger")
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * One page of the picker: its picture on white paper inside [frame], dimmed when it doesn't
 * print, a round tick on its corner and its number under it. The whole item is one checkbox for
 * TalkBack ("Page 3, will print"), at least 48 dp each way. [shape] is the page's width over its
 * height; while it is null (the sizes aren't read yet) the page is blank A4 and nothing is drawn,
 * so no picture is made at a size that is about to change.
 */
@Composable
internal fun PickThumb(
    doc: PrintDocument,
    index: Int,
    on: Boolean,
    photos: Boolean,
    shape: Float?,
    frame: DpSize,
    maxEdge: Int,
    thumbs: PageThumbnails,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
    badge: Dp = 22.dp
) {
    // The page as large as fits in the frame, in its own shape.
    val k = shape ?: A4_SHAPE
    val page = if (k >= frame.width / frame.height) DpSize(frame.width, frame.width / k) else DpSize(frame.height * k, frame.height)
    val edge = with(LocalDensity.current) { maxOf(page.width, page.height).roundToPx() }.coerceIn(32, maxEdge)
    val picture = if (shape != null) rememberPagePicture(thumbs, doc, index, edge) else null
    val description = pageDescription(photos, index, on)
    val overhang = badge * 0.3f
    val cs = MaterialTheme.colorScheme
    Column(
        modifier
            .widthIn(min = 48.dp)
            .toggleable(value = on, role = Role.Checkbox, onValueChange = { onToggle(index) })
            .semantics { contentDescription = description }
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(frame.width + overhang, frame.height + overhang), contentAlignment = Alignment.TopStart) {
            // On the frame's floor, so ticks and numbers line up whatever the pages' shapes.
            Box(Modifier.size(frame), contentAlignment = Alignment.BottomCenter) {
                Box {
                    Box(
                        Modifier
                            .size(page)
                            .alpha(if (on) 1f else 0.38f)
                            .shadow(if (on) 1.5.dp else 0.dp, RoundedCornerShape(2.dp))
                            .background(Color.White, RoundedCornerShape(2.dp))
                            .border(0.5.dp, Color.Black.copy(alpha = 0.12f), RoundedCornerShape(2.dp))
                    ) {
                        picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
                    }
                    CheckBadge(on, badge, Modifier.align(Alignment.BottomEnd).offset(overhang, overhang))
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "${index + 1}",
            style = MaterialTheme.typography.labelLarge,
            color = if (on) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.clearAndSetSemantics {}
        )
    }
}

/** The round tick: filled with a check when the page prints, an empty circle when it's skipped. */
@Composable
private fun CheckBadge(on: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier
            .size(size)
            .shadow(if (on) 1.dp else 0.dp, CircleShape)
            .background(if (on) cs.primary else cs.surfaceContainerLowest, CircleShape)
            .border(1.5.dp, if (on) cs.surfaceContainerLowest else cs.outline, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (on) Icon(Icons.Filled.Check, contentDescription = null, tint = cs.onPrimary, modifier = Modifier.size(size * 0.64f))
    }
}

/** The page's picture: from the cache at once, otherwise drawn off the main thread; null until then. */
@Composable
private fun rememberPagePicture(thumbs: PageThumbnails, doc: PrintDocument, page: Int, edge: Int): ImageBitmap? {
    val picture by produceState(remember(thumbs, doc, page, edge) { thumbs.cached(doc, page, edge) }, thumbs, doc, page, edge) {
        // Leaving the screen (scrolled away) cancels this, and the drawing if it hasn't started.
        value = thumbs.load(doc, page, edge) ?: value
    }
    return picture
}

/**
 * "See all pages larger": the pages three to a row, full height, with All, Odd, Even and Picked.
 * Taps work as on the strip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PagePickerSheet(
    doc: PrintDocument,
    sizes: List<Pair<Double, Double>>?,
    choice: PageChoice,
    thumbs: PageThumbnails,
    onToggle: (Int) -> Unit,
    onSet: (PageSet) -> Unit,
    onDismiss: () -> Unit
) {
    val count = doc.pageCount
    val photos = doc.kind == PrintDocument.Kind.IMAGES
    val ticked = remember(choice, count) { PagePicker.ticked(count, choice) }
    PrintJetSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxHeight()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (photos) "Choose photos" else "Choose pages",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                TextButton(onClick = onDismiss) { Text("Done") }
            }
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("${ticked.size} of $count") }
                    append(if (photos) " photos will print" else " pages will print")
                },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            val sets = listOf(PageSet.ALL to "All", PageSet.ODD to "Odd", PageSet.EVEN to "Even", PageSet.SELECTED to "Picked")
            SingleChoiceSegmentedButtonRow(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
            ) {
                sets.forEachIndexed { i, (set, label) ->
                    SegmentedButton(
                        selected = choice.set == set,
                        onClick = { onSet(set) },
                        shape = SegmentedButtonDefaults.itemShape(i, sets.size),
                        icon = {},
                        label = { Text(label, maxLines = 1) }
                    )
                }
            }
            if (choice.set == PageSet.RANGE) {
                Text(
                    "Printing the range ${choice.range.trim()}. Tap a page to pick pages one by one instead.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp)
                )
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val gap = 8.dp
                val badge = 28.dp
                // A column, less the item's padding and the tick standing out of the page's corner.
                val column = (maxWidth - 24.dp - gap * 2) / 3
                val cell = min(column - 8.dp - badge * 0.3f, 220.dp)
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(count, key = { it }) { i ->
                        val shape = pageShape(sizes, i)
                        PickThumb(
                            doc, i, i in ticked, photos, shape,
                            frame = DpSize(cell, cell * 1.3f), maxEdge = GRID_EDGE,
                            thumbs = thumbs, onToggle = onToggle, badge = badge
                        )
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            if (photos) "Tap a photo to include or skip it" else "Tap a page to include or skip it",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                        )
                    }
                }
            }
        }
    }
}
