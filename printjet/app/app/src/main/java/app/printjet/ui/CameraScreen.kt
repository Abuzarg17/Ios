package app.printjet.ui

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Grid3x3
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.AppModel
import app.printjet.camera.Ask
import app.printjet.camera.AutoShutter
import app.printjet.camera.CameraMode
import app.printjet.camera.CameraModel
import app.printjet.camera.CameraRules
import app.printjet.camera.Fit
import app.printjet.camera.Flash
import app.printjet.camera.Hint
import app.printjet.camera.OpenCamera
import app.printjet.camera.Outline
import app.printjet.camera.PhotoCamera
import app.printjet.camera.ShutterClick
import app.printjet.count.CountKind
import app.printjet.count.CountModel
import app.printjet.idcard.IdCardModel
import app.printjet.idcard.IdType
import app.printjet.lock.Locks
import app.printjet.qr.Focus
import app.printjet.scan.Corners
import app.printjet.scan.PictureQuality
import app.printjet.scan.ScanImaging
import app.printjet.sign.SignatureModel
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** What the tool behind the camera adds to its screen, so that neither has to know the other. */
@Immutable
internal class CameraExtras(
    /** A choice of the tool, over the picture: how many sides, or what is counted. */
    val choices: List<String> = emptyList(),
    val chosen: Int = 0,
    val onChoose: (Int) -> Unit = {},
    /** "Front" or "Back", for a moment. */
    val side: String? = null,
    /** The card still lies there from the photo before: Auto waits until it was turned over. */
    val waits: Boolean = false,
    /** What was taken before; a tap on it ends with that. */
    val before: ImageBitmap? = null,
    val onBefore: () -> Unit = {},
    /** Auto is the tool's own setting. */
    val auto: Boolean? = null,
    val onAuto: (Boolean) -> Unit = {}
)

/**
 * PrintJet's camera over the tools, while the tool that opened it is on top. In a theme of its
 * own: dark, whatever the app's is.
 */
@Composable
internal fun CameraLayer(model: CameraModel, tools: Tools, app: AppModel, camera: PhotoCamera) {
    if (!model.isOver(tools.current)) return
    val ask = model.ask ?: return
    val appearance by app.appearance.collectAsState()
    PrintJetTheme(darkTheme = true, accent = appearance.accent, wallpaper = appearance.wallpaper) {
        // Another mode or another tool begins afresh.
        key(ask.to, ask.mode) { CameraScreen(model, ask, extras(ask), camera, tools::switchTo) }
    }
}

@Composable
private fun extras(ask: Ask): CameraExtras = when {
    ask.mode == CameraMode.ID_CARD -> cardExtras(viewModel())
    ask.mode == CameraMode.COUNT -> {
        val count: CountModel = viewModel()
        val state by count.state.collectAsState()
        CameraExtras(CountKind.entries.map { it.title }, state.kind.ordinal, { count.setKind(CountKind.entries[it]) })
    }
    ask.mode == CameraMode.SIGNATURE -> {
        val sign: SignatureModel = viewModel()
        CameraExtras(auto = sign.auto, onAuto = sign::findAtOnce)
    }
    else -> CameraExtras()
}

@Composable
private fun cardExtras(card: IdCardModel): CameraExtras {
    val own: CameraModel = viewModel()
    val state by card.state.collectAsState()
    // A side taken again is the one the camera asks for, not the one that would come next.
    val again = card.expected?.takeIf { state.at(it) != null }
    val next = again == null && state.needsBack
    val back = if (again != null) again.side == 1 else next
    val front = state.pages.firstOrNull()?.firstOrNull().takeIf { next }?.file
    var small by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(front) { small = front?.let { f -> withContext(Dispatchers.IO) { ScanImaging.decodeUpright(f, 200)?.asImageBitmap() } } }
    return CameraExtras(
        choices = if (state.pages.isEmpty() && own.shots.isEmpty()) listOf("One side", "Both sides") else emptyList(),
        chosen = if (state.both) 1 else 0,
        onChoose = { card.choose(IdType.CARD, it == 1); own.limit(if (it == 1) 1 else Tools.MANY) },
        side = if (back) "Back" else if (state.both && (again != null || state.pages.isEmpty())) "Front" else null,
        waits = next,
        before = small,
        onBefore = { card.frontOnly(); own.close() }
    )
}

/**
 * The camera: its picture whole and uncovered, everything else under or beside it. What is seen
 * is what is taken. [clock] is for tests; it tells the time in milliseconds.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CameraScreen(
    model: CameraModel, ask: Ask, extras: CameraExtras, camera: PhotoCamera, onMode: (CameraMode) -> Unit, clock: () -> Long = cameraClock
) {
    val mode = ask.mode
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val locks = remember { Locks.of(context) }
    // Under the print screen or the lock the camera is off.
    val front = !LocalCovered.current && !locks.isAppLocked

    var allowed by remember { mutableStateOf(mayUseCamera(context)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    // Also not while something else is partly in front, such as the phone's photo picker.
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(model) {
        allowed = mayUseCamera(context)
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    LaunchedEffect(front) {
        if (front && !allowed && !asked && hasCamera(context)) {
            asked = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    var open by remember { mutableStateOf<OpenCamera?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var live by remember { mutableStateOf<Corners?>(null) }
    var fit by remember { mutableStateOf(Fit.NONE) }
    var step by remember { mutableStateOf(AutoShutter.Step(Hint.LOOKING)) }
    var focus by remember { mutableStateOf<Focus?>(null) }
    var question by rememberSaveable { mutableStateOf<String?>(null) }
    val auto = extras.auto ?: model.auto
    var quality by remember { mutableStateOf(PictureQuality.chosen(context)) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    // A question or a list lies over the picture: no photo is taken behind it.
    val asking = question != null || choosing || model.noRoom
    val looking = mode.looks && auto && front && resumed && open != null && !asking
    // While a photo is taken, and before the first picture came, there is nothing to press for.
    val ready = open != null && front && !model.taking && !model.finishing && !model.isFull

    /** The frame on the screen, in pixels of the picture; for Math the user moves it. */
    val frame = remember(size, density) { CameraRules.frame(mode.outline, size.toSize(), density) }
    var exercise by rememberSaveable(stateSaver = RectSaver) { mutableStateOf(Rect(0.1f, 0.35f, 0.9f, 0.65f)) }
    val shape = camera.shape()
    // At first twice as wide as high, in the middle.
    LaunchedEffect(shape) { exercise = Rect(Offset(0.5f, 0.5f) - Offset(0.4f, 0.2f * shape), Size(0.8f, 0.4f * shape)) }

    val shutter = remember(auto) { AutoShutter(clock(), extras.waits) }
    fun take() {
        val with = open ?: return
        if (!ready || asking) return
        shutter.taken(clock())
        step = shutter.at(clock())
        model.take(with, live.takeIf { mode.looks && auto }, if (mode == CameraMode.MATH) exercise.corners() else frame?.let { f -> Rect(f.left / size.width, f.top / size.height, f.right / size.width, f.bottom / size.height).corners() })
    }
    // Not ::take: two references to a local function are equal, and the first would stay with what it knew.
    val shoot by rememberUpdatedState { take() }
    val seen by rememberUpdatedState { c: Corners? ->
        val px = c?.let { Corners.of(it.all.map { p -> Offset(p.x * size.width, p.y * size.height) }) }
        fit = if (frame != null) CameraRules.fit(px, frame) else CameraRules.fit(px, size.toSize())
        if (c != null) live = c
        // As if the picture were 640 long, however large the screen is.
        val k = 640f / maxOf(size.width, size.height, 1)
        shutter.see(px?.all?.reduce { a, b -> a + b }?.times(k / 4), fit, clock())
    }
    LaunchedEffect(shutter, looking) {
        if (!looking) {
            live = null
            return@LaunchedEffect
        }
        shutter.resumed(clock())
        while (true) {
            val now = clock()
            step = shutter.at(now)
            // A frame without the paper now and then doesn't make its outline blink.
            if (step.hint == Hint.LOOKING || step.hint == Hint.NOT_FOUND) live = null
            if (step.take) shoot()
            delay(50)
        }
    }
    DisposableEffect(front) {
        val keys: () -> Unit = { shoot() }
        if (front) KeyShortcuts.photo = keys
        onDispose { if (KeyShortcuts.photo === keys) KeyShortcuts.photo = null }
    }
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    LightBarIcons()
    val click = remember { ShutterClick(context) }
    DisposableEffect(click) { onDispose { click.close() } }
    val flashed = remember { Animatable(0f) }
    LaunchedEffect(model.flashes) {
        if (model.flashes == 0 || !model.taking) return@LaunchedEffect
        click.play()
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        flashed.snapTo(0.85f)
        flashed.animateTo(0f, tween(300, easing = LinearEasing))
    }

    val pictures = rememberPictures({ model.message = it }, limit = (ask.limit - model.shots.size).coerceIn(1, 50)) { model.choose(it) }
    fun leave() {
        if (model.shots.isEmpty() && !model.taking) model.close() else question = LEAVE
    }
    BackHandler { leave() }

    val hint = problem ?: model.message ?: when {
        !allowed -> ""
        model.finishing -> "Making the pages ready…"
        looking && extras.waits && step.hint == Hint.TAKEN -> "Turn the card over."
        looking -> step.hint.text
        else -> mode.hint
    }
    // It lies over the picture, which stays as large as it is, however long the hint.
    val tip = @Composable { place: Modifier ->
        if (hint.isNotEmpty()) Text(
            hint, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            modifier = place.padding(8.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
    val picture = @Composable { modifier: Modifier ->
        Box(modifier, contentAlignment = Alignment.Center) {
            if (!allowed) {
                NoCamera(hasCamera(context), { permission.launch(Manifest.permission.CAMERA) }, { openAppSettings(context) })
                tip(Modifier.align(Alignment.BottomCenter))
            } else Box(
                Modifier.aspectRatio(shape).onSizeChanged { size = it }.clip(RoundedCornerShape(8.dp))
                    .pointerInput(Unit) { detectTapGestures { focus = Focus(it) } }
                    .then(if (!mode.zooms) Modifier else Modifier.pointerInput(open) {
                        val with = open ?: return@pointerInput
                        detectTransformGestures { _, _, by, _ -> model.zoom = CameraRules.zoom(model.zoom * by, with.leastZoom, with.mostZoom) }
                    })
            ) {
                if (front && size != IntSize.Zero) Anew(tries) {
                    camera.Picture(
                        looking, model.zoom, if (question == null) model.flash else Flash.OFF, focus, { open = it }, { problem = it }, { if (looking) seen(it) }, Modifier.fillMaxSize()
                    )
                }
                Drawings(live.takeIf { looking }, fit, frame, mode, model.grid && mode.zooms, focus)
                if (mode == CameraMode.MATH) ExerciseFrame(exercise, size) { exercise = it }
                frame?.let { f -> extras.side?.let { SideLabel(it, f) } }
                tip(Modifier.align(Alignment.TopCenter))
                if (problem != null) Button(onClick = { problem = null; tries++ }, Modifier.align(Alignment.Center)) { Text("Try again") }
                if (flashed.value > 0f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flashed.value)))
            }
        }
    }
    val controls = @Composable {
        if (extras.choices.isNotEmpty() && model.shots.isEmpty()) Choices(extras)
        if (allowed) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.Center) {
            if (mode.looks) Chip(if (auto) "Auto" else "Manual", if (auto) "Takes the photo by itself" else "You take the photo") {
                if (extras.auto != null) extras.onAuto(!auto) else model.chooseAuto(!auto)
            }
            if (mode.zooms && open != null) Chip(zoomText(model.zoom), "Zoom") {
                open?.let { model.zoom = CameraRules.zoom(CameraRules.nextZoom(model.zoom), it.leastZoom, it.mostZoom) }
            }
            if (mode.quality) Chip(quality.title, "Picture quality") { choosing = true }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (mode.gallery) IconButton(onClick = pictures.gallery, enabled = !model.finishing && !model.taking) { Icon(Icons.Outlined.PhotoLibrary, contentDescription = "From the gallery") }
            }
            Shutter(step.count.takeIf { looking }, ready && !asking, model.taking || model.finishing) { shoot() }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                val count = model.shots.size
                if (count > 0) Done(model.last, count, ready || !model.taking && !model.finishing, model::finish)
                else extras.before?.let { Done(it, 1, true, extras.onBefore, "Finish with the front only") }
            }
        }
        if (ask.strip) CameraModes(mode) { m -> if (model.shots.isEmpty() && !model.taking) onMode(m) else question = m.name }
    }
    val top = @Composable {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { leave() }) { Icon(Icons.Outlined.Close, contentDescription = "Close the camera") }
            Spacer(Modifier.weight(1f))
            if (open?.hasFlash == true) IconButton(onClick = model::nextFlash) { Icon(model.flash.icon, contentDescription = model.flash.title) }
            if (mode.zooms) IconToggleButton(model.grid, { model.toggleGrid() }) {
                Icon(Icons.Outlined.Grid3x3, contentDescription = "Grid", tint = if (model.grid) MaterialTheme.colorScheme.primary else Color.White)
            }
        }
    }

    CompositionLocalProvider(LocalContentColor provides Color.White) {
        // Nothing under it can be tapped through it.
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { } }.safeDrawingPadding().semantics { paneTitle = "Camera" }) {
            if (maxWidth >= 600.dp || maxWidth > maxHeight) Row(Modifier.fillMaxSize()) {
                picture(Modifier.weight(1f).fillMaxHeight().padding(8.dp))
                Column(Modifier.width(264.dp).fillMaxHeight()) {
                    top()
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { controls() }
                }
            } else Column(Modifier.fillMaxSize()) {
                top()
                picture(Modifier.weight(1f).fillMaxWidth())
                controls()
            }
        }
    }

    if (choosing) PickOneDialog("Picture quality", PictureQuality.entries, quality, { it.title }, { it.hint }, { choosing = false }) {
        quality = it
        PictureQuality.choose(context, it)
        choosing = false
    }
    question?.let { q ->
        val n = model.shots.size
        val photos = if (n <= 1) "The photo you took is deleted." else "The $n photos you took are deleted."
        if (q == LEAVE) LeaveQuestion("Close the camera?", photos, "Close", { question = null }) { question = null; model.close() }
        else CameraMode.valueOf(q).let { m -> LeaveQuestion("Change to ${m.label}?", photos, "Change", { question = null }) { question = null; onMode(m) } }
    }
    if (model.noRoom) AlertDialog(
        onDismissRequest = { model.noRoom = false },
        title = { Text("The phone is almost full") },
        text = { Text("There isn't enough space for another photo. Make some room first. The photos taken so far stay.") },
        confirmButton = {
            TextButton(onClick = {
                model.noRoom = false
                runCatching { context.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }
            }) { Text("Clean up") }
        },
        dismissButton = { TextButton(onClick = { model.noRoom = false }) { Text("Cancel") } }
    )
}

/** [content] begins from the start with every new [tries]: a camera that didn't open is opened again. */
@Composable
internal fun Anew(tries: Int, content: @Composable () -> Unit) = key(tries) { content() }

/** Replaced in tests, whose screen has a clock of its own. */
internal var cameraClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

private const val LEAVE = "leave"

private fun Rect.corners() = Corners(topLeft, topRight, bottomRight, bottomLeft)

private fun zoomText(zoom: Float) = if (zoom == zoom.roundToInt().toFloat()) "${zoom.roundToInt()}x" else String.format(Locale.US, "%.1fx", zoom)

private val Flash.icon: ImageVector
    get() = when (this) {
        Flash.AUTO -> Icons.Outlined.FlashAuto
        Flash.ON -> Icons.Outlined.FlashOn
        Flash.OFF -> Icons.Outlined.FlashOff
    }

@Composable
private fun LeaveQuestion(title: String, text: String, yes: String, onNo: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onNo,
    title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton(onClick = onYes) { Text(yes) } },
    dismissButton = { TextButton(onClick = onNo) { Text("Stay") } }
)

/** The status bar's icons are white while the camera shows. */
@Composable
private fun LightBarIcons() {
    val view = LocalView.current
    val activity = LocalContext.current.findActivity() as? ComponentActivity ?: return
    DisposableEffect(activity) {
        val bars = WindowCompat.getInsetsController(activity.window, view)
        val (status, navigation) = bars.isAppearanceLightStatusBars to bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
        }
    }
}

/** The modes, side by side; the strip scrolls to the one that is on. */
@Composable
internal fun CameraModes(now: CameraMode, onMode: (CameraMode) -> Unit) {
    val scroll = rememberScrollState()
    val modes = CameraMode.strip
    LaunchedEffect(now, scroll.maxValue) { scroll.scrollTo(scroll.maxValue * modes.indexOf(now) / (modes.size - 1).coerceAtLeast(1)) }
    Row(
        Modifier.fillMaxWidth().background(Color.Black).horizontalScroll(scroll).selectableGroup().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (m in modes) Box(
            Modifier.clip(CircleShape).selectable(m == now, role = Role.Tab) { if (m != now) onMode(m) }.heightIn(min = 48.dp).padding(horizontal = if (m == now) 0.dp else 12.dp),
            contentAlignment = Alignment.Center
        ) {
            // White on black in both themes: the strip also stands under the QR screen.
            Text(
                m.label, style = MaterialTheme.typography.labelLarge, color = if (m == now) Color.Black else Color.White, maxLines = 1,
                modifier = if (m == now) Modifier.background(Color.White, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp) else Modifier
            )
        }
    }
}

@Composable
private fun Chip(text: String, description: String, onClick: () -> Unit) = Box(
    Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
    contentAlignment = Alignment.Center
) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, maxLines = 1, color = Color.White,
        modifier = Modifier.background(Color.White.copy(alpha = 0.16f), CircleShape).padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

/** Few choices side by side; they scroll when there are more. */
@Composable
private fun Choices(extras: CameraExtras) = Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp, vertical = 2.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
) {
    extras.choices.forEachIndexed { i, text ->
        val on = i == extras.chosen
        Box(Modifier.heightIn(min = 48.dp).clip(CircleShape).selectable(on, role = Role.RadioButton) { extras.onChoose(i) }, contentAlignment = Alignment.Center) {
            Text(
                text, style = MaterialTheme.typography.labelLarge, maxLines = 1, color = if (on) Color.Black else Color.White,
                modifier = Modifier.background(if (on) Color.White else Color.White.copy(alpha = 0.16f), CircleShape).padding(horizontal = 14.dp, vertical = 8.dp)
            )
        }
    }
}

/** The round button; while Auto counts, with the number in it. */
@Composable
private fun Shutter(count: Int?, enabled: Boolean, busy: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(76.dp).clip(CircleShape).border(4.dp, Color.White.copy(alpha = if (enabled || busy) 1f else 0.4f), CircleShape)
        .clickable(enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "Take the photo"; count?.let { stateDescription = "In $it" } },
    contentAlignment = Alignment.Center
) {
    Box(Modifier.size(60.dp).background(Color.White.copy(alpha = if (enabled) 1f else 0.4f), CircleShape), contentAlignment = Alignment.Center) {
        if (busy) CircularProgressIndicator(Modifier.size(32.dp), color = Color.Black)
        else if (count != null) Text("$count", style = MaterialTheme.typography.headlineMedium, color = Color.Black)
    }
}

/** The last photo with how many there are, and the arrow: done. */
@Composable
private fun Done(last: ImageBitmap?, count: Int, enabled: Boolean, onClick: () -> Unit, what: String = if (count == 1) "Done, 1 photo" else "Done, $count photos") = Row(
    Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(4.dp).semantics { contentDescription = what },
    verticalAlignment = Alignment.CenterVertically
) {
    Box(Modifier.size(44.dp, 56.dp).clip(RoundedCornerShape(6.dp)).background(Color.DarkGray)) {
        last?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Text(
            "$count", style = MaterialTheme.typography.labelMedium, color = Color.White,
            modifier = Modifier.align(Alignment.BottomEnd).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(topStart = 6.dp)).padding(horizontal = 5.dp)
        )
    }
    Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, Modifier.padding(start = 4.dp).size(24.dp))
}

/** Why there is no picture, and what can be done. */
@Composable
private fun NoCamera(exists: Boolean, onAllow: () -> Unit, onSettings: () -> Unit) = Column(
    Modifier.verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)
) {
    Text(if (exists) "PrintJet may not use the camera" else "This phone has no camera", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    if (exists) {
        Text("It needs the camera for its own photos. They stay on the phone. In Settings you can also choose Google's scanner, which needs no permission.", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Button(onClick = onAllow) { Text("Allow the camera") }
        OutlinedButton(onClick = onSettings) { Text("Open settings") }
    }
}

/** "Front" or "Back" above the frame, or inside it where the hint leaves no room above: two seconds, then it fades. */
@Composable
private fun BoxScope.SideLabel(side: String, frame: Rect) {
    val alpha = remember(side) { Animatable(1f) }
    LaunchedEffect(side) { alpha.animateTo(0f, tween(500, delayMillis = 2000)) }
    if (alpha.value > 0f) Text(
        side, style = MaterialTheme.typography.titleLarge, color = Color.White.copy(alpha = alpha.value), textAlign = TextAlign.Center,
        modifier = Modifier.align(Alignment.TopCenter).offset { IntOffset(0, (if (frame.top >= 96.dp.toPx()) frame.top - 40.dp.toPx() else frame.top + 8.dp.toPx()).roundToInt()) }
    )
}

/** Everything drawn over the picture: the edges, the frame with the dark around it, the grid, and where it was tapped. */
@Composable
private fun Drawings(live: Corners?, fit: Fit, frame: Rect?, mode: CameraMode, grid: Boolean, focus: Focus?) {
    val color = MaterialTheme.colorScheme.primary
    val dark = remember { Animatable(0f) }
    LaunchedEffect(Unit) { dark.animateTo(0.5f, tween(200)) }
    val ring = remember { Animatable(0f) }
    LaunchedEffect(focus) {
        if (focus == null) return@LaunchedEffect
        ring.snapTo(1f)
        ring.animateTo(0f, tween(300, delayMillis = 1000))
    }
    Canvas(Modifier.fillMaxSize()) {
        if (frame != null) {
            val hole = RoundRect(frame, CornerRadius(8.dp.toPx()))
            drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(Offset.Zero, size)); addRoundRect(hole) }, Color.Black.copy(alpha = dark.value))
            drawPath(Path().apply { addRoundRect(hole) }, Color.White, style = Stroke(1.4.dp.toPx()))
            if (mode.outline == Outline.PASSPORT) drawLine(
                Color.White, frame.centerLeft, frame.centerRight, 1.4.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))
            )
        }
        if (grid) grid(frame ?: Rect(Offset.Zero, size))
        if (live != null) {
            val outline = Path().apply {
                live.all.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * size.width, p.y * size.height) else lineTo(p.x * size.width, p.y * size.height) }
                close()
            }
            if (fit == Fit.GOOD) drawPath(outline, color.copy(alpha = 0.2f))
            drawPath(outline, if (fit == Fit.GOOD) color else Color.White, style = Stroke(3.dp.toPx()))
        }
        focus?.let { drawCircle(Color.White, 32.dp.toPx(), it.at, alpha = ring.value, style = Stroke(1.dp.toPx())) }
    }
}

private fun DrawScope.grid(over: Rect) = (1..2).forEach { i ->
    val x = over.left + over.width * i / 3
    val y = over.top + over.height * i / 3
    drawLine(Color.White.copy(alpha = 0.6f), Offset(x, over.top), Offset(x, over.bottom), 1.dp.toPx())
    drawLine(Color.White.copy(alpha = 0.6f), Offset(over.left, y), Offset(over.right, y), 1.dp.toPx())
}

/** The frame around an exercise: a corner resizes it, inside it moves. [frame] is from 0 to 1 of the picture. */
@Composable
private fun ExerciseFrame(frame: Rect, size: IntSize, onChange: (Rect) -> Unit) {
    val now by rememberUpdatedState(frame)
    val change by rememberUpdatedState(onChange)
    Canvas(
        Modifier.fillMaxSize().semantics { contentDescription = "Frame around the exercise" }.pointerInput(size) {
            var grip: Grip? = null
            // Several movements can come between two drawings, so the pulled frame is kept here and not read back.
            var pulled = now
            detectDragGestures(onDragStart = { at ->
                pulled = now
                val px = Corners.of(now.corners().all.map { Offset(it.x * size.width, it.y * size.height) })
                grip = listOf(Grip.TOP_LEFT, Grip.TOP_RIGHT, Grip.BOTTOM_RIGHT, Grip.BOTTOM_LEFT).map { it to (px.at(it) - at).getDistance() }.filter { it.second < 40.dp.toPx() }.minByOrNull { it.second }?.first
                    ?: Grip.ALL.takeIf { Rect(px.topLeft, px.bottomRight).contains(at) }
            }) { touch, by ->
                val g = grip ?: return@detectDragGestures
                touch.consume()
                pulled = pulled.pulled(g, Offset(by.x / size.width, by.y / size.height), Size(64.dp.toPx() / size.width, 40.dp.toPx() / size.height))
                change(pulled)
            }
        }
    ) {
        val r = Rect(frame.left * this.size.width, frame.top * this.size.height, frame.right * this.size.width, frame.bottom * this.size.height)
        drawPath(Path().apply { fillType = PathFillType.EvenOdd; addRect(Rect(Offset.Zero, this@Canvas.size)); addRect(r) }, Color.Black.copy(alpha = 0.5f))
        drawRect(Color.White, r.topLeft, r.size, style = Stroke(1.4.dp.toPx()))
        for (p in r.corners().all) drawCircle(Color.White, 8.dp.toPx(), p)
    }
}

/** The frame after a pull; it stays in the picture, and at least [least] in size. */
internal fun Rect.pulled(grip: Grip, by: Offset, least: Size): Rect = when (grip) {
    Grip.ALL -> translate(by.x.coerceIn(-left, 1 - right), by.y.coerceIn(-top, 1 - bottom))
    else -> {
        val leftSide = grip == Grip.TOP_LEFT || grip == Grip.BOTTOM_LEFT
        val upperSide = grip == Grip.TOP_LEFT || grip == Grip.TOP_RIGHT
        Rect(
            if (leftSide) (left + by.x).coerceIn(0f, right - least.width) else left,
            if (upperSide) (top + by.y).coerceIn(0f, bottom - least.height) else top,
            if (leftSide) right else (right + by.x).coerceIn(left + least.width, 1f),
            if (upperSide) bottom else (bottom + by.y).coerceIn(top + least.height, 1f)
        )
    }
}

private val RectSaver = androidx.compose.runtime.saveable.listSaver<Rect, Float>({ listOf(it.left, it.top, it.right, it.bottom) }, { Rect(it[0], it[1], it[2], it[3]) })
