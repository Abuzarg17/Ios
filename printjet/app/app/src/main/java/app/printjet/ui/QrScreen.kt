package app.printjet.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toRect
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.printjet.files.Kind
import app.printjet.lock.Locks
import app.printjet.qr.CodeCamera
import app.printjet.qr.CodeLinks
import app.printjet.qr.Focus
import app.printjet.qr.PhoneCamera
import app.printjet.qr.QrModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * QR codes and barcodes, read with the camera or from a picture. The camera reads by itself; what
 * it finds comes up in a card over it, and it reads on when the card is deleted. [below] stands
 * under the picture.
 */
@Composable
fun QrScreen(model: QrModel, host: ToolHost, camera: CodeCamera = PhoneCamera, below: @Composable () -> Unit = {}) {
    val code by model.code.collectAsState()
    val busy by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val torch by model.torch.collectAsState()
    val hits by model.hits.collectAsState()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val choose = rememberFilePicker(setOf(Kind.PICTURE)) { model.open(it) }

    var allowed by remember { mutableStateOf(mayUseCamera(context)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    // Android asks only twice; but its answer also looks like that when the question was tapped away.
    var mayBeFinal by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        allowed = yes
        // "Only this time" ends when PrintJet isn't used for a while: then it asks again.
        if (yes) asked = false
        mayBeFinal = !yes && context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA) } != true
    }
    val watching by model.watching.collectAsState()
    val locks = remember { Locks.of(context) }
    // Under the print screen, behind the lock or on its way out, the tool doesn't look.
    val front = !LocalCovered.current && !locks.isAppLocked
    LaunchedEffect(front, watching) { if (front != watching) model.watch(front) }
    LaunchedEffect(front) { if (!front) model.light(false) }
    var light by remember { mutableStateOf(false) }
    // The camera's tip: once each time the tool is opened, not again after something lay over it.
    var tip by remember { mutableStateOf(true) }

    // Allowed in the settings meanwhile, perhaps. The camera turns its light off when PrintJet isn't in front.
    LifecycleResumeEffect(model) {
        allowed = mayUseCamera(context)
        onPauseOrDispose { model.light(false) }
    }
    // Not over the answer when the tool was opened with a picture.
    val waiting = front && !allowed && !asked && !busy && code == null && message == null
    LaunchedEffect(waiting) {
        if (waiting && hasCamera(context)) {
            asked = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }
    var felt by remember { mutableIntStateOf(hits) }
    LaunchedEffect(hits) {
        if (hits != felt) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        felt = hits
    }

    ToolScaffold(Tool.QR.title, host.back, busy, actions = {
        if (allowed && light) {
            IconToggleButton(checked = torch, onCheckedChange = model::light) {
                Icon(if (torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff, contentDescription = "Light")
            }
        }
        IconButton(onClick = choose, enabled = !busy) { Icon(Icons.Outlined.Image, contentDescription = "Read from a picture") }
    }) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (allowed && !front) {
                Box(Modifier.fillMaxSize().background(Color.Black))
            } else if (allowed) {
                CameraArea(camera, model, reading = watching && code == null && !busy, torch, tip, { tip = false }, IntSize(constraints.maxWidth, constraints.maxHeight)) { light = it }
            } else if (asked || !hasCamera(context)) {
                NoCamera(
                    hasCamera(context),
                    onAllow = { permission.launch(Manifest.permission.CAMERA) },
                    onSettings = if (mayBeFinal) ({ openAppSettings(context) }) else null,
                    onPicture = choose,
                    enabled = !busy
                )
            }
            Result(code, Modifier.align(Alignment.BottomCenter), maxHeight - 48.dp, onDelete = model::again) { url ->
                model.light(false)
                openLink(context, url, model::say)
            }
            message?.let { Box(Modifier.padding(16.dp)) { MessageCard(it) { model.say(null) } } }
        }
        below()
    }
}

/** The camera's picture, dark around the frame in which codes are read. With the [tip], until [onTipOver]. */
@Composable
private fun CameraArea(
    camera: CodeCamera, model: QrModel, reading: Boolean, torch: Boolean, tip: Boolean, onTipOver: () -> Unit, size: IntSize, onLight: (Boolean) -> Unit
) {
    val density = LocalDensity.current
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val frame = remember(size, density, tablet) { codeFrame(size, density, tablet) }
    var problem by remember { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    var focus by remember { mutableStateOf<Focus?>(null) }
    val ring = remember { Animatable(0f) }
    LaunchedEffect(focus) {
        if (focus == null) return@LaunchedEffect
        ring.snapTo(1f)
        ring.animateTo(0f, tween(300, delayMillis = 1000))
    }
    // Only at first: whoever has read one code knows.
    LaunchedEffect(Unit) { delay(3000); onTipOver() }
    LaunchedEffect(model.code) { model.code.first { it != null }; onTipOver() }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures { focus = Focus(it) } }) {
        Anew(tries) { camera.Picture(size, frame, reading, torch, focus, onLight, { problem = it }, model::found, Modifier.fillMaxSize()) }
        Canvas(Modifier.fillMaxSize()) {
            val hole = RoundRect(frame.toRect(), CornerRadius(6.dp.toPx()))
            val around = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(this@Canvas.size.toRect())
                addRoundRect(hole)
            }
            drawPath(around, Color.Black.copy(alpha = 0.6f))
            drawPath(Path().apply { addRoundRect(hole) }, Color.White, style = Stroke(2.dp.toPx()))
            focus?.let { drawCircle(Color.White, 32.dp.toPx(), it.at, alpha = ring.value, style = Stroke(1.dp.toPx())) }
        }
        if (problem != null) Box(
            with(density) { Modifier.offset { frame.topLeft }.size(frame.width.toDp(), frame.height.toDp()) }, contentAlignment = Alignment.Center
        ) { Button(onClick = { problem = null; tries++ }) { Text("Try again") } }
        val words = problem ?: if (tip) "Hold the code inside the square" else null
        var last by remember { mutableStateOf("") }
        words?.let { last = it } // It is still there while it fades.
        AnimatedVisibility(words != null, enter = fadeIn(), exit = fadeOut()) {
            Text(
                last,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .offset { IntOffset(0, frame.bottom) }
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp, vertical = 20.dp)
            )
        }
    }
}

/**
 * The square codes are read in: 180 dp, on tablets 290 dp, in the middle and 36 dp higher; smaller
 * where there isn't the room.
 */
internal fun codeFrame(size: IntSize, density: Density, tablet: Boolean): IntRect = with(density) {
    val edge = 16.dp.roundToPx()
    val side = (if (tablet) 290.dp else 180.dp).roundToPx().coerceAtMost(minOf(size.width, size.height) - 2 * edge).coerceAtLeast(1)
    val top = ((size.height - side) / 2 - 36.dp.roundToPx()).coerceAtLeast(minOf(edge, (size.height - side) / 2)).coerceAtLeast(0)
    IntRect(IntOffset(((size.width - side) / 2).coerceAtLeast(0), top), IntSize(side, side))
}

/** The card springs in from below, and is gone at once. */
@Composable
private fun Result(code: String?, modifier: Modifier, height: Dp, onDelete: () -> Unit, onOpen: (String) -> Unit) = AnimatedVisibility(
    visible = code != null,
    modifier = modifier.windowInsetsPadding(WindowInsets.navigationBars),
    enter = slideInVertically(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)) { it } + fadeIn(),
    exit = ExitTransition.None
) {
    if (code != null) CodeCard(code, Modifier.padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 32.dp).widthIn(max = 480.dp).heightIn(max = height), onDelete, onOpen)
}

/** What a code says: one line of it, all of it with the arrow. */
@Composable
private fun CodeCard(code: String, modifier: Modifier, onDelete: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    var open by rememberSaveable(code) { mutableStateOf(false) }
    // Whether one line is too little for it. Only the folded text can tell.
    var long by rememberSaveable(code) { mutableStateOf(false) }
    val arrow by animateFloatAsState(if (open) 180f else 0f, label = "arrow")
    val shown = remember(code) { CodeLinks.shown(code) }
    val links = remember(shown) { CodeLinks.find(shown) }
    val look = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    val text = buildAnnotatedString {
        append(shown)
        for (l in links) {
            // An address opens once all of it can be seen: the first tap on a cut one shows the rest.
            addLink(LinkAnnotation.Clickable(l.url, look) { if (long && !open) open = true else onOpen(l.url) }, l.start, l.end)
        }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth().semantics { paneTitle = "Code read" }
    ) {
        Column(Modifier.padding(top = 16.dp, bottom = 8.dp)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge.asWritten,
                maxLines = if (open) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!open) long = it.hasVisualOverflow },
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).fillMaxWidth().padding(horizontal = 16.dp)
            )
            Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (long) {
                    FilledTonalIconButton(onClick = { open = !open }) {
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = if (open) "Show one line" else "Show all", modifier = Modifier.rotate(arrow))
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    copyText(context, code)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy") }
                IconButton(onClick = { shareText(context, code) }) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
                IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = "Delete") }
            }
        }
    }
}

/** Instead of the camera's picture: why there is none, and what can be done. */
@Composable
private fun NoCamera(exists: Boolean, onAllow: () -> Unit, onSettings: (() -> Unit)?, onPicture: () -> Unit, enabled: Boolean) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
        EmptyState(
            Icons.Outlined.PhotoCamera,
            if (exists) "PrintJet may not use the camera" else "This phone has no camera",
            if (exists) "It needs the camera to read a code in front of you. The pictures stay on the phone and aren't kept. A code in a picture can be read without it."
            else "A code can still be read from a picture.",
            Modifier.fillMaxWidth()
        ) {
            if (exists) {
                Button(onClick = onAllow) { Text("Allow the camera") }
                onSettings?.let { OutlinedButton(onClick = it) { Text("Open settings") } }
                OutlinedButton(onClick = onPicture, enabled = enabled) { Text("Choose a picture") }
            } else {
                Button(onClick = onPicture, enabled = enabled) { Text("Choose a picture") }
            }
        }
    }
}

internal fun mayUseCamera(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED && hasCamera(context)

internal fun hasCamera(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

internal fun openAppSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
}

internal fun openLink(context: Context, url: String, say: (String) -> Unit) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (e: ActivityNotFoundException) {
        say("No app on this phone opens this address.")
    } catch (e: SecurityException) {
        say("No app on this phone opens this address.")
    }
}
