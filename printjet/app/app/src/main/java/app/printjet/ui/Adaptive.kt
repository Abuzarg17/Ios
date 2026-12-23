package app.printjet.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import app.printjet.Fold
import app.printjet.WindowLayout
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

/**
 * A fold of the screen as Android reports it for this window: its bounds in window pixels, its
 * direction, and whether it splits the window in two now (half open).
 */
data class WindowFold(val left: Int, val top: Int, val right: Int, val bottom: Int, val vertical: Boolean, val separating: Boolean)

/** The folds crossing PrintJet's window, from [rememberWindowFolds]; tests provide their own. */
val LocalWindowFolds = staticCompositionLocalOf<List<WindowFold>?> { null }

/** The layout decision for the whole app window (bottom bar or rail); [WindowLayout.PHONE] outside one. */
val LocalWindowLayout = staticCompositionLocalOf { WindowLayout.PHONE }

/** The widest a single column of cards gets on a wide window; it's centred there. */
val MAX_CONTENT_WIDTH = 640.dp

/** Side padding that keeps content at most [max] wide and centred in [width], and never under [min]. */
fun sidePadding(width: Dp, max: Dp = MAX_CONTENT_WIDTH, min: Dp = 16.dp): Dp =
    if (width - max > min * 2) (width - max) / 2 else min

/**
 * For a column of cards or a bar with 16 dp of its own at each side: as wide as there is room,
 * at most [MAX_CONTENT_WIDTH] without those sides, and in the middle of a wide window.
 */
fun Modifier.centredColumn(): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = MAX_CONTENT_WIDTH + 32.dp).fillMaxWidth()

/**
 * The folds Jetpack WindowManager reports for the activity's window, as they change (fold,
 * unfold, half open, split screen). Empty when there is no activity or no fold.
 */
@Composable
fun rememberWindowFolds(): List<WindowFold> {
    LocalWindowFolds.current?.let { return it }
    val activity = LocalContext.current.findActivity()
    val flow = remember(activity) {
        if (activity == null) emptyFlow()
        else runCatching {
            WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).map { info ->
                info.displayFeatures.filterIsInstance<FoldingFeature>().map { f ->
                    WindowFold(
                        f.bounds.left, f.bounds.top, f.bounds.right, f.bounds.bottom,
                        vertical = f.orientation == FoldingFeature.Orientation.VERTICAL,
                        separating = f.isSeparating
                    )
                }
            }.catch { emit(emptyList()) }
        }.getOrElse { emptyFlow() }
    }
    val folds by flow.collectAsState(emptyList())
    return folds
}

/**
 * A box that decides its layout from its own size and the folds crossing it: [content] gets the
 * [WindowLayout] for this area, with the folds in its own coordinates. The app's root is one;
 * full-window screens over it (the print screen, the sheet viewer) use its decision
 * ([LocalWindowLayout]) rather than their own, which would change as they slide in.
 */
@Composable
fun AdaptiveBox(modifier: Modifier = Modifier, content: @Composable BoxScope.(WindowLayout) -> Unit) {
    val folds = rememberWindowFolds()
    var origin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    // Where the box sits only matters with a fold to place: without one, nothing is recomposed
    // as the box moves (a screen sliding in).
    BoxWithConstraints(modifier.onGloballyPositioned { c -> if (folds.isNotEmpty()) c.positionInWindow().let { if (it != origin) origin = it } }) {
        val w = maxWidth.value
        val h = maxHeight.value
        val local = remember(folds, origin, density) {
            folds.map { f ->
                with(density) {
                    Fold(
                        left = (f.left - origin.x).toDp().value,
                        top = (f.top - origin.y).toDp().value,
                        right = (f.right - origin.x).toDp().value,
                        bottom = (f.bottom - origin.y).toDp().value,
                        vertical = f.vertical,
                        separating = f.separating
                    )
                }
            }
        }
        val layout = remember(w, h, local) { WindowLayout.decide(w, h, local) }
        content(layout)
    }
}

/** Provides [layout] as the app window's layout to [content]. */
@Composable
fun ProvideWindowLayout(layout: WindowLayout, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalWindowLayout provides layout, content = content)

/**
 * Keyboard shortcuts MainActivity hears (a Fold in a keyboard case, a Bluetooth keyboard, DeX).
 * [print] is Ctrl+P: set by the print screen only while it is on top (not under the job screen),
 * it prints as the Print button does and returns whether it did anything. Null elsewhere, so
 * MainActivity leaves the key to Android.
 */
object KeyShortcuts {
    var print: (() -> Boolean)? = null

    /** The volume keys, while PrintJet's camera is on top: they take a photo. */
    var photo: (() -> Unit)? = null
}

/**
 * [content] given the side padding that centres a column of cards at most [MAX_CONTENT_WIDTH]
 * wide in the space it has (16 dp on a phone, more on an unfolded Fold).
 */
@Composable
fun WithSidePadding(modifier: Modifier = Modifier, content: @Composable (side: Dp) -> Unit) =
    BoxWithConstraints(modifier) { content(sidePadding(maxWidth)) }
