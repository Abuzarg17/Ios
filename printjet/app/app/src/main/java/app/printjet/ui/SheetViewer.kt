package app.printjet.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import app.printjet.Panes
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.printjet.AppModel
import app.printjet.Face
import app.printjet.FlipEdge
import app.printjet.PaperType
import app.printjet.Quality
import app.printjet.TwoSided
import app.printjet.PrintDocument
import app.printjet.PrintSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Most the viewer zooms in, and where a double tap takes it. */
internal const val VIEWER_MAX_ZOOM = 5f
internal const val VIEWER_DOUBLE_TAP_ZOOM = 2.5f

/** Long edge of the sheet the viewer shows first (quick), and of the sharp one for zooming. */
internal const val VIEWER_QUICK_EDGE = 900
internal const val VIEWER_SHARP_EDGE = 2400

/**
 * "Sheet 2 of 5 · back": which side of which sheet [index] is among [count] sheet sides, as the
 * preview and the viewer both say it.
 */
internal fun sheetLabel(index: Int, count: Int, twoSided: Boolean): String =
    if (twoSided) "Sheet ${index / 2 + 1} of ${(count + 1) / 2} · ${if (index % 2 == 0) "front" else "back"}"
    else "Sheet ${index + 1} of $count"

/**
 * Only what changes how a sheet is drawn; copies, quality and the like don't redraw it. The
 * preview and the viewer draw with this, through [PrintDocument.renderFace] as the job does.
 */
internal fun drawingLook(settings: PrintSettings): PrintSettings =
    settings.copy(
        copies = 1, collate = true, sides = TwoSided.ONE, flip = FlipEdge.LONG, reverseBacks = true,
        rotateBacks = false, paperType = PaperType.PLAIN, quality = Quality.NORMAL
    )

/**
 * Draws [face] of [doc] on [dispatcher] with its long edge [longEdge] pixels, and lets go of
 * (recycles) the picture when it is no longer shown or a newer one replaces it. Null until drawn,
 * or when it can't be drawn.
 */
@Composable
internal fun rememberSheetBitmap(
    dispatcher: CoroutineDispatcher,
    doc: PrintDocument,
    face: Face,
    look: PrintSettings,
    longEdge: Int,
    enabled: Boolean = true
): Bitmap? {
    var bitmap by remember(doc, face, look, longEdge, enabled) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(doc, face, look, longEdge, enabled) {
        if (!enabled) return@LaunchedEffect
        val paper = look.paper
        // Sheets are drawn portrait; landscape pages are turned on them.
        val h = longEdge
        val w = (longEdge.toLong() * paper.widthPt / paper.heightPt).toInt().coerceAtLeast(1)
        var made: Bitmap? = null
        try {
            withContext(dispatcher) {
                made = runCatching { doc.renderFace(face, look, w, h, grey = !look.color) }.getOrNull()
            }
            bitmap = made
            made = null
        } finally {
            // Drawn after the viewer moved on: never shown, so let it go now.
            made?.recycle()
        }
    }
    // Recycled once the screen no longer holds it: a newer picture took its place, or it left.
    DisposableEffect(bitmap) {
        val shown = bitmap
        onDispose { shown?.recycle() }
    }
    return bitmap?.takeIf { !it.isRecycled }
}

/** The zoom of the sheet on screen: scale 1 fits it, and the offset moves it from the centre. */
@Stable
internal class SheetZoom {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    /** The viewer's area and the fitted sheet's size in it, in pixels, to keep the sheet in view. */
    var area = Size.Zero
    var sheet = Size.Zero

    val zoomed get() = scale > 1.01f

    /** Scales by [factor] about [centroid] (in the viewer's area), then moves by [pan]. */
    fun transform(centroid: Offset, factor: Float, pan: Offset) {
        val next = (scale * factor).coerceIn(1f, VIEWER_MAX_ZOOM)
        val k = next / scale
        val c = centroid - Offset(area.width / 2, area.height / 2)
        // The point under the fingers stays under them.
        offset = clamp(c * (1 - k) + offset * k + pan, next)
        scale = next
    }

    fun clamp(o: Offset, s: Float = scale): Offset {
        val maxX = ((sheet.width * s - area.width) / 2).coerceAtLeast(0f)
        val maxY = ((sheet.height * s - area.height) / 2).coerceAtLeast(0f)
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    /** Double tap: back to fit when zoomed, else [VIEWER_DOUBLE_TAP_ZOOM] at [at]. */
    suspend fun toggle(at: Offset) {
        val fromScale = scale
        val fromOffset = offset
        val toScale = if (zoomed) 1f else VIEWER_DOUBLE_TAP_ZOOM
        val c = at - Offset(area.width / 2, area.height / 2)
        val toOffset = if (toScale == 1f) Offset.Zero else clamp(c * (1 - toScale / fromScale) + fromOffset * (toScale / fromScale), toScale)
        animate(0f, 1f) { v, _ ->
            scale = fromScale + (toScale - fromScale) * v
            offset = fromOffset + (toOffset - fromOffset) * v
        }
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }
}

/**
 * Every sheet of the preview full screen, as it will print: swipe between sheets, pinch (up to
 * [VIEWER_MAX_ZOOM]×) or double-tap to zoom, drag to look around while zoomed. Opens on sheet
 * [start]; [onClose] gets the sheet shown last. System Back closes it too.
 */
@Composable
fun SheetViewer(
    model: AppModel,
    doc: PrintDocument,
    faces: List<Face>,
    look: PrintSettings,
    start: Int,
    photos: Boolean,
    onClose: (Int) -> Unit
) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (faces.size - 1).coerceAtLeast(0))) { faces.size }
    val zoom = remember { SheetZoom() }
    val scope = rememberCoroutineScope()
    // A new sheet starts fitted; it only changes while not zoomed (swiping is off then).
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { zoom.reset() } }
    val drawLook = remember(look) { drawingLook(look) }
    Dialog(
        onDismissRequest = { onClose(pager.currentPage) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        // Half open on a table (tabletop): the sheet on the top half, the close button and its
        // label on the bottom half, so nothing sits on the fold.
        // The window's layout, as the app's root decided it (the viewer fills the window).
        Box(Modifier.fillMaxSize()) {
            val layout = LocalWindowLayout.current
            val tabletop = layout.panes == Panes.TOP_AND_BOTTOM && layout.atFold
            Column(
                Modifier
                    .fillMaxSize()
                    .background(VIEWER_BACKDROP)
                    .testTag("sheet-viewer")
            ) {
                val header: @Composable () -> Unit = {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(if (tabletop) WindowInsetsSides.Horizontal else WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                            .heightIn(min = 56.dp)
                            .padding(start = 4.dp, end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { onClose(pager.currentPage) },
                            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White)
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Close full screen")
                        }
                        Spacer(Modifier.width(4.dp))
                        val index = pager.currentPage
                        Column(Modifier.weight(1f)) {
                            Text(
                                sheetLabel(index, faces.size, look.twoSided),
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            faces.getOrNull(index)?.let { pagesOn(it, photos) }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.72f), maxLines = 1)
                            }
                        }
                    }
                }
                if (!tabletop) header()
                HorizontalPager(
                    state = pager,
                    userScrollEnabled = !zoom.zoomed,
                    pageSpacing = 16.dp,
                    key = { it },
                    modifier = (if (tabletop) Modifier.height(layout.firstEnd.dp) else Modifier.weight(1f))
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only((if (tabletop) WindowInsetsSides.Top else WindowInsetsSides.Bottom) + WindowInsetsSides.Horizontal))
                        // A zoomed sheet stays under the bar with the close button (the pager clips
                        // only side to side).
                        .clipToBounds()
                ) { index ->
                    val face = faces[index]
                    // Sharp only for the sheet that has settled on screen: one big picture at a time.
                    val shown = index == pager.settledPage
                    ZoomableSheet(
                        model, doc, face, drawLook,
                        zoom = if (shown) zoom else null,
                        sharp = shown,
                        label = sheetLabel(index, faces.size, look.twoSided),
                        onDoubleTap = { at -> if (shown) scope.launch { zoom.toggle(at) } }
                    )
                }
                if (tabletop) {
                    Spacer(Modifier.height((layout.secondStart - layout.firstEnd).coerceAtLeast(0f).dp))
                    header()
                }
            }
        }
    }
}

/** Dark behind the white sheets, in the light and the dark theme alike. */
private val VIEWER_BACKDROP = Color(0xFF101114)

@Composable
private fun ZoomableSheet(
    model: AppModel,
    doc: PrintDocument,
    face: Face,
    look: PrintSettings,
    zoom: SheetZoom?,
    sharp: Boolean,
    label: String,
    onDoubleTap: (Offset) -> Unit
) {
    val paper = look.paper
    val quick = rememberSheetBitmap(model.renderDispatcher, doc, face, look, VIEWER_QUICK_EDGE)
    val fine = rememberSheetBitmap(model.renderDispatcher, doc, face, look, VIEWER_SHARP_EDGE, enabled = sharp)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .pointerInput(zoom != null) {
                detectTapGestures(onDoubleTap = onDoubleTap)
            }
            .pointerInput(zoom) {
                val z = zoom ?: return@pointerInput
                // Pinch at any time; one finger drags the sheet only while zoomed, and otherwise
                // is left to the pager, which swipes to the next sheet.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers > 1 || z.zoomed) {
                            val factor = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            if (centroid != Offset.Unspecified && (factor != 1f || pan != Offset.Zero)) {
                                z.transform(centroid, factor, pan)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val aspect = paper.widthPt.toFloat() / paper.heightPt
        val areaW = constraints.maxWidth.toFloat()
        val areaH = constraints.maxHeight.toFloat()
        // The sheet fitted in the area, with a little room around it.
        val density = LocalDensity.current
        val margin = with(density) { 12.dp.toPx() }
        val fitW = minOf(areaW - 2 * margin, (areaH - 2 * margin) * aspect).coerceAtLeast(1f)
        val fitH = fitW / aspect
        if (zoom != null) {
            zoom.area = Size(areaW, areaH)
            zoom.sheet = Size(fitW, fitH)
        }
        val scale = zoom?.scale ?: 1f
        val offset = zoom?.offset ?: Offset.Zero
        Box(
            Modifier
                .size(with(density) { fitW.toDp() }, with(density) { fitH.toDp() })
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
                .background(Color.White)
                .semantics {
                    contentDescription = label
                    stateDescription = if (scale > 1.01f) "Zoomed ${"%.1f".format(scale)} times" else "Fitted to the screen"
                }
        ) {
            (fine ?: quick)?.let {
                Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            } ?: CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 2.dp, color = Color.Gray)
        }
    }
}
