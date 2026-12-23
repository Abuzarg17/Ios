package app.printjet.ui

import android.app.Activity
import android.content.Context
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** How the user reads full screen; remembered. [brightness] is 0 to 100, or null for the phone's own. */
data class ReadingPrefs(val sideways: Boolean = false, val keepOn: Boolean = true, val brightness: Int? = null) {

    fun save(context: Context) = prefs(context).edit().putBoolean("sideways", sideways).putBoolean("keepOn", keepOn).putInt("brightness", brightness ?: -1).apply()

    companion object {
        internal fun prefs(context: Context) = context.getSharedPreferences("printjet-viewer", Context.MODE_PRIVATE)

        fun of(context: Context) = prefs(context).run { ReadingPrefs(getBoolean("sideways", false), getBoolean("keepOn", true), getInt("brightness", -1).takeIf { it in 0..100 }) }
    }
}

/** What a window is told: never quite dark, or the user couldn't find the way back. */
internal fun windowBrightness(percent: Int?): Float = percent?.let { (it / 100f).coerceIn(0.01f, 1f) } ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

/**
 * The pages and nothing else, under each other or one at a time sideways. A tap hides the
 * buttons or brings them back; under each other they also go when the user reads on, and come
 * back on the way up. The brightness and "Keep screen on" hold only here, and not for another
 * screen that comes over it.
 */
@Composable
internal fun DocReading(model: DocModel, pages: DocPages, onLongPress: (Int, Offset, Float) -> Unit) {
    val context = LocalContext.current
    val activity = context.findActivity()
    var prefs by remember { mutableStateOf(ReadingPrefs.of(context)) }
    // What is being tried out in the settings; Back drops it, any other way out keeps it.
    var trying by rememberSaveable { mutableStateOf(false) }
    var tried by remember { mutableStateOf(prefs) }
    val now = if (trying) tried else prefs
    var buttons by rememberSaveable { mutableStateOf(true) }

    val view = LocalView.current
    if (!LocalCovered.current) {
        WholeScreen(activity)
        Brightness(activity, now.brightness)
        DisposableEffect(view, now.keepOn) {
            view.keepScreenOn = now.keepOn
            onDispose { view.keepScreenOn = false }
        }
    }

    val tap = { if (model.marks != null) model.marks = null else buttons = !buttons }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        if (now.sideways) {
            val pager = rememberPagerState(model.page) { pages.count }
            var zoomed by remember { mutableStateOf(false) }
            LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { model.page = it } }
            HorizontalPager(pager, userScrollEnabled = !zoomed, key = { it }) { p ->
                OnePage(pages, p, model.marks?.takeIf { it.page == p }, tap, { model.marks = it }, onLongPress, "Show or hide the buttons", isShown = pager.currentPage == p) { if (pager.currentPage == p) zoomed = it }
            }
        } else {
            val list = rememberLazyListState(model.page)
            // The quick scroll goes from below Close to above the button at the bottom; also while they are hidden.
            val safe = WindowInsets.safeDrawing.asPaddingValues()
            DocStripView(
                pages, list, model.marks, { model.page = it }, { tap() }, { model.marks = it }, onLongPress, "Show or hide the buttons",
                onWay = { buttons = it }, handleTop = safe.calculateTopPadding() + BESIDE_BUTTONS, handleBottom = safe.calculateBottomPadding() + BESIDE_BUTTONS
            )
        }
        ReadingButtons(
            show = buttons,
            label = "${model.page + 1} of ${pages.count}", sideways = now.sideways, several = pages.count > 1,
            onClose = { model.reading = false },
            onSettings = { tried = prefs; trying = true },
            onTurn = { prefs = prefs.copy(sideways = !prefs.sideways).also { it.save(context) }; buttons = true }
        )
    }
    if (trying) ReadingSettings(tried, { tried = it }, onBack = { trying = false }) {
        prefs = tried.also { it.save(context) }
        trying = false
    }
}

/** What a round button takes of the screen's edge, 12 dp off it and 48 high, and a gap. */
private val BESIDE_BUTTONS = 68.dp

@Composable
private fun BoxScope.ReadingButtons(show: Boolean, label: String, sideways: Boolean, several: Boolean, onClose: () -> Unit, onSettings: () -> Unit, onTurn: () -> Unit) =
    AnimatedVisibility(show, Modifier.matchParentSize(), enter = fadeIn(), exit = fadeOut()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            PagePill(label, Modifier.align(Alignment.TopStart).padding(top = 8.dp))
            Round(Icons.Filled.Close, "Close", Modifier.align(Alignment.TopEnd), onClose)
            Round(Icons.Outlined.Tune, "Brightness and screen", Modifier.align(Alignment.BottomStart), onSettings)
            if (several) Round(
                if (sideways) Icons.Outlined.SwapVert else Icons.Outlined.SwapHoriz,
                if (sideways) "Pages under each other" else "Page by page, sideways", Modifier.align(Alignment.BottomEnd), onTurn
            )
        }
    }

@Composable
private fun Round(icon: ImageVector, name: String, modifier: Modifier, onClick: () -> Unit) = Surface(
    shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.86f), contentColor = MaterialTheme.colorScheme.inverseOnSurface, modifier = modifier
) { IconButton(onClick) { Icon(icon, contentDescription = name) } }

@Composable
private fun ReadingSettings(prefs: ReadingPrefs, onChange: (ReadingPrefs) -> Unit, onBack: () -> Unit, onSave: () -> Unit) {
    val context = LocalContext.current
    val phone = remember { runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) * 100 / 255 }.getOrDefault(50) }
    PrintJetSheet(onSave) {
        BackHandler(onBack = onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("While reading", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Brightness", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (prefs.brightness == null) Text("As on the phone", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else TextButton(onClick = { onChange(prefs.copy(brightness = null)) }) { Text("Use the phone's") }
            }
            val shown = prefs.brightness ?: phone
            Slider(
                shown.toFloat(), { onChange(prefs.copy(brightness = it.roundToInt())) }, valueRange = 0f..100f,
                modifier = Modifier.semantics { contentDescription = "Brightness"; stateDescription = "$shown %" }
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(prefs.keepOn, role = Role.Switch) { onChange(prefs.copy(keepOn = it)) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Keep screen on", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(prefs.keepOn, onCheckedChange = null)
            }
            Button(onSave, Modifier.align(Alignment.End)) { Text("Done") }
        }
    }
}

/** The status and navigation bars go while this is shown; a swipe from the edge brings them back for a moment. */
@Composable
private fun WholeScreen(activity: Activity?) = DisposableEffect(activity) {
    val bars = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
    bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    bars?.hide(WindowInsetsCompat.Type.systemBars())
    onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
}

@Composable
private fun Brightness(activity: Activity?, percent: Int?) {
    fun set(value: Float) = activity?.window?.run { attributes = attributes.apply { screenBrightness = value } }
    LaunchedEffect(percent) { set(windowBrightness(percent)) }
    DisposableEffect(activity) { onDispose { set(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) } }
}

/**
 * One page (or a picture) fitted into the screen, to enlarge with two fingers or a double tap;
 * sharp at any size. [isShown] is false for the pages beside it. [onZoomed] hears whether one
 * finger now moves the page.
 */
@Composable
internal fun OnePage(
    pages: DocPages, page: Int, marks: PageMarks?, onTap: () -> Unit, onMarks: (PageMarks?) -> Unit, onLongPress: (Int, Offset, Float) -> Unit,
    tapLabel: String, modifier: Modifier = Modifier, isShown: Boolean = true, onZoomed: (Boolean) -> Unit = {}
) = BoxWithConstraints(modifier.fillMaxSize()) {
    val size = pages.sizes[page]
    val width = minOf(constraints.maxWidth.toFloat(), constraints.maxHeight * size.width / size.height).roundToInt().coerceAtLeast(1)
    val zoom = remember(pages, page) { Zoom(DocStrip.MAX) }
    val look by rememberPage(pages, page, width)
    var sharp by remember(pages, page) { mutableStateOf<SharpPart?>(null) }
    val near = with(LocalDensity.current) { TOUCH.toPx() }
    val latestZoomed by rememberUpdatedState(onZoomed)
    var still by remember { mutableStateOf(true) }

    LaunchedEffect(zoom, isShown) {
        if (!isShown) zoom.reset()
        else snapshotFlow { zoom.level > 1f }.collect { latestZoomed(it) }
    }
    LaunchedEffect(zoom, pages) {
        snapshotFlow { Triple(zoom.corner, zoom.scale, zoom.frame) }.collectLatest { (_, scale, frame) ->
            still = false
            delay(120)
            still = true
            val seen = Rect(zoom.toPicture(Offset.Zero), zoom.toPicture(Offset(frame.width, frame.height))).intersect(Rect(Offset.Zero, size))
            sharp = pages.sharp(page, seen, scale, width)
        }
    }
    ZoomPicture(
        look.image ?: Blank, "Page ${page + 1} of ${pages.count}",
        Modifier.semantics { onClick(tapLabel) { onTap(); true } },
        zoom, size, canMove = zoom.level > 1f, onTap = { onTap() }, onLongPress = { onLongPress(page, it, near / zoom.scale) }, onTapBeside = { onTap() }
    ) {
        if (look.image == null) drawRect(Color.White, zoom.corner, Size(size.width * zoom.scale, size.height * zoom.scale))
        sharp?.let { drawPart(it, zoom.scale, zoom.corner) }
    }
    if (look.image == null) Box(Modifier.align(Alignment.Center)) { PageMissing(look.failed) }
    marks?.let { MarksLayer(it, zoom::toScreen, zoom::toPicture, still, onMarks) }
}

private val Blank = ImageBitmap(1, 1)
