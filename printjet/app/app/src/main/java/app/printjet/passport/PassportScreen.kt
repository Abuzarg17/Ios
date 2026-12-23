package app.printjet.passport

import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Portrait
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.AppModel
import app.printjet.PrintDocument
import app.printjet.ui.LocalStatusColors
import app.printjet.ui.Panel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * SnapForge's Passport Photo Maker in PrintJet, step by step as on the website (and in the iPhone
 * app), plus printing the sheet straight to the printer at its actual size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PassportScreen(model: AppModel, onBack: () -> Unit, vm: PassportViewModel = viewModel()) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val haptics = LocalHapticFeedback.current

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.load(it) }
    }
    val saveJpeg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        val file = vm.pendingFile
        if (uri != null && file != null) vm.save(file, uri) else vm.pendingFile = null
    }
    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val file = vm.pendingFile
        if (uri != null && file != null) vm.save(file, uri) else vm.pendingFile = null
    }
    val choosePhoto = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    val save = { file: PassportFile ->
        vm.pendingFile = file
        val name = vm.suggestedName(file)
        runCatching { if (file == PassportFile.PDF) savePdf.launch(name) else saveJpeg.launch(name) }
            .onFailure { vm.pendingFile = null; vm.say("No app on this phone can save files") }
        Unit
    }
    val print = {
        scope.launch {
            val (sheet, _) = vm.sheetForPrint() ?: return@launch
            model.openMade("Couldn't make the photo sheet.") { context ->
                PrintDocument.actualSizeImage(context, sheet, 300, "Passport photos").also { sheet.recycle() }
            }
        }
        Unit
    }

    LaunchedEffect(vm.toast) {
        val t = vm.toast ?: return@LaunchedEffect
        snackbar.showSnackbar(t.second)
        vm.toastShown(t.first)
    }
    // A tap of the haptic when Auto-fit finds the face; not again when the screen comes back.
    var felt by rememberSaveable { mutableIntStateOf(vm.autoFits) }
    LaunchedEffect(vm.autoFits) {
        if (vm.autoFits > felt) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        felt = vm.autoFits
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                title = { Text("Passport photo", style = MaterialTheme.typography.titleLarge) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Intro()
                if (vm.hasPhoto) Stage(vm)
                Controls(vm, choosePhoto, save, print)
                if (!vm.hasPhoto) EmptyStage()
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        vm.busy?.let { Busy(it) }
    }
}

@Composable
private fun Intro() {
    Text(
        "Auto-fit the face, check the photo, remove the background and print a 300 DPI sheet.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun EmptyStage() {
    Panel {
        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(17.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Outlined.Portrait, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(30.dp)) }
            Spacer(Modifier.height(12.dp))
            Text("Your editor will appear here", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Upload a photo and tap Auto-fit face. Then print a 6×4 in sheet with cut lines, or save a single photo for an online form.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

// ---- Editor

@Composable
private fun Stage(vm: PassportViewModel) {
    Panel {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            PhotoFrame(vm, Modifier.widthIn(max = 340.dp).fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ZoomOut, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                val r = vm.zoomRange
                Slider(
                    value = vm.fit.scale.toFloat().coerceIn(r.start.toFloat(), r.endInclusive.toFloat()),
                    onValueChange = { vm.zoom(it.toDouble()) },
                    valueRange = r.start.toFloat()..r.endInclusive.toFloat(),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "Zoom" }
                )
                Icon(Icons.Outlined.ZoomIn, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "Drag to move · pinch or slider to zoom · keep the eyes near the green line",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Show positioning guides", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = vm.showGuides, onCheckedChange = vm::setGuides)
            }
        }
    }
}

/**
 * The editor frame (#pp-preview with #pp-guides): the background colour, the photo where the fit
 * puts it, and the guides. Drag to move, pinch to zoom about the fingers, within SnapForge's range.
 */
@Composable
private fun PhotoFrame(vm: PassportViewModel, modifier: Modifier = Modifier) {
    val frame = vm.frame
    val preset = vm.preset
    val bg = Color(0xFF000000.toInt() or vm.color.rgb)
    val image = vm.shown
    val fit = vm.fit
    val guides = vm.showGuides
    val photoPaint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
    val textPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    androidx.compose.foundation.Canvas(
        modifier
            .aspectRatio((frame.width / frame.height).toFloat())
            .shadow(6.dp, RoundedCornerShape(2.dp))
            .clipToBounds()
            .pointerInput(preset.id) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val k = size.width / frame.width
                    vm.transform(PointD(centroid.x / k, centroid.y / k), PointD(pan.x / k, pan.y / k), zoom.toDouble())
                }
            }
            .semantics { contentDescription = "Passport photo. Drag to move, pinch to resize." }
    ) {
        val k = size.width / frame.width
        drawRect(bg)
        if (image != null) {
            drawIntoCanvas { c ->
                val bmp = image
                val dst = RectF(
                    (fit.offX * k).toFloat(), (fit.offY * k).toFloat(),
                    ((fit.offX + bmp.width * fit.scale) * k).toFloat(), ((fit.offY + bmp.height * fit.scale) * k).toFloat()
                )
                c.nativeCanvas.drawBitmap(bmp, null, dst, photoPaint)
            }
        }
        if (guides) {
            // drawGuides(): the frame edge, crown and chin lines, the green eye line and the face oval.
            val blue = Color(91, 140, 255)
            val green = Color(58, 214, 160)
            val w = size.width
            val h = size.height
            val px = 1.dp.toPx()
            drawRect(blue.copy(alpha = 0.9f), style = Stroke(px))
            val crown = (h * preset.crownLine).toFloat()
            val chin = (h * preset.chinLine).toFloat()
            val eyes = (h * preset.eyeLine).toFloat()
            val dash = PathEffect.dashPathEffect(floatArrayOf(5 * px, 5 * px))
            drawLine(blue.copy(alpha = 0.55f), Offset(0f, crown), Offset(w, crown), px, pathEffect = dash)
            drawLine(blue.copy(alpha = 0.55f), Offset(0f, chin), Offset(w, chin), px, pathEffect = dash)
            drawLine(green.copy(alpha = 0.85f), Offset(0f, eyes), Offset(w, eyes), px, pathEffect = dash)
            val ovalH = chin - crown
            val ovalW = ovalH * 0.74f
            drawOval(
                Color.White.copy(alpha = 0.7f),
                topLeft = Offset(w / 2 - ovalW / 2, crown),
                size = Size(ovalW, ovalH),
                style = Stroke(px)
            )
            drawIntoCanvas { c ->
                val text = textPaint.apply { textSize = 10.sp.toPx() }
                val x = 6.dp.toPx()
                val up = 3.dp.toPx()
                text.color = green.copy(alpha = 0.95f).toArgb()
                c.nativeCanvas.drawText("eye line", x, eyes - up, text)
                text.color = blue.copy(alpha = 0.85f).toArgb()
                c.nativeCanvas.drawText("crown", x, crown - up, text)
                c.nativeCanvas.drawText("chin", x, chin - up, text)
            }
        }
    }
}

// ---- Controls

@Composable
private fun Controls(vm: PassportViewModel, choosePhoto: () -> Unit, save: (PassportFile) -> Unit, print: () -> Unit) {
    val has = vm.hasPhoto
    val idle = vm.busy == null
    Panel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StepLabel("1 · Upload photo")
            if (has) {
                FileChip(vm.fileName, onChange = choosePhoto, onRemove = vm::clear)
                FilledTonalButton(onClick = vm::autoFit, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.AutoFixHigh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Auto-fit face")
                }
            } else {
                UploadBox(choosePhoto)
            }

            StepLabel("2 · Photo size")
            PresetMenu(vm)

            StepLabel("3 · Background colour")
            Swatches(vm)
            FilledTonalButton(onClick = vm::toggleBackground, enabled = has && idle, modifier = Modifier.fillMaxWidth()) {
                Icon(if (vm.removed) Icons.Outlined.Restore else Icons.Outlined.ContentCut, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (vm.removed) "Restore original" else "Remove background")
            }
            if (vm.removed && !vm.aiUsed) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Edge sensitivity", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Slider(
                        value = vm.tolerance,
                        onValueChange = vm::changeTolerance,
                        valueRange = 15f..160f,
                        modifier = Modifier.weight(1f).padding(start = 12.dp).semantics { contentDescription = "Background removal tolerance" }
                    )
                }
            }

            if (has) {
                PhotoCheckPanel(vm)
                LightingPanel(vm)
            }
        }
    }
    Panel {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val sheet = vm.sheetPreview
            if (has && sheet != null) {
                StepLabel("Print sheet preview")
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(
                        sheet, contentDescription = "Print sheet preview",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.heightIn(max = 260.dp).widthIn(max = 300.dp).shadow(3.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "${vm.plan.count} photos · ${vm.plan.sizeText} sheet, ready to cut",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Button(onClick = print, enabled = has && idle, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Icon(Icons.Outlined.Print, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Print sheet")
            }
            Text(
                "Fits ${vm.plan.count} photos · ${vm.plan.sizeText} @ 300 DPI",
                style = MaterialTheme.typography.bodySmall,
                color = LocalStatusColors.current.ok,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 2.dp))
            SaveButton("Save print sheet", Icons.Outlined.Download, has && idle) { save(PassportFile.SHEET) }
            SaveButton("Save single photo", Icons.Outlined.Image, has && idle) { save(PassportFile.SINGLE) }
            SaveButton("Sheet with cut marks (JPG)", Icons.Outlined.GridOn, has && idle) { save(PassportFile.CUT_MARKS) }
            SaveButton("Photo as PDF", Icons.Outlined.PictureAsPdf, has && idle) { save(PassportFile.PDF) }
            TextButton(onClick = vm::clear, enabled = has && idle, modifier = Modifier.fillMaxWidth()) { Text("Start over") }
            Text(
                "Check the official photo rules of your country or embassy before you submit. Retouched or filtered photos get rejected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SaveButton(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Icon(icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(title)
    }
}

/** "1 · UPLOAD PHOTO": SnapForge's section labels. */
@Composable
private fun StepLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun UploadBox(onClick: () -> Unit) {
    val outline = MaterialTheme.colorScheme.outline
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .dashedBorder(outline.copy(alpha = 0.6f))
            .padding(vertical = 24.dp)
            .semantics { contentDescription = "Choose a photo" },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Outlined.AddPhotoAlternate, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(6.dp))
        Text("Tap to upload", style = MaterialTheme.typography.titleSmall)
        Text("Best results: a plain wall behind the subject", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A dashed rounded outline, like SnapForge's drop zone. */
private fun Modifier.dashedBorder(color: Color): Modifier = drawBehind {
    val px = 1.5.dp.toPx()
    drawRoundRect(
        color,
        topLeft = Offset(px / 2, px / 2),
        size = Size(size.width - px, size.height - px),
        cornerRadius = CornerRadius(14.dp.toPx()),
        style = Stroke(px, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
    )
}

@Composable
private fun FileChip(name: String, onChange: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        TextButton(onClick = onChange) { Text("Change") }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = "Remove photo") }
    }
}

@Composable
private fun PresetMenu(vm: PassportViewModel) {
    var open by remember { mutableStateOf(false) }
    Column {
        Box {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .clickable { open = true }
                    .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)
                    .semantics { contentDescription = "Photo size: ${vm.preset.label}" },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(vm.preset.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                PassportPreset.all.forEach { p ->
                    DropdownMenuItem(
                        text = { Text(p.label) },
                        onClick = { open = false; vm.choosePreset(p) },
                        trailingIcon = { if (p == vm.preset) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary) }
                    )
                }
            }
        }
        Text(vm.preset.dims, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp, start = 4.dp))
    }
}

@Composable
private fun Swatches(vm: PassportViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PassportColor.all.forEach { c ->
            val selected = c == vm.color
            Box(
                Modifier
                    .size(46.dp)
                    .border(if (selected) BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary) else BorderStroke(0.dp, Color.Transparent), RoundedCornerShape(13.dp))
                    .padding(4.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color(0xFF000000.toInt() or c.rgb))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(9.dp))
                    .clickable { vm.chooseColor(c) }
                    .semantics { contentDescription = c.name + if (selected) ", selected" else "" }
            )
        }
    }
}

@Composable
private fun PhotoCheckPanel(vm: PassportViewModel) {
    val s = LocalStatusColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        StepLabel("Photo check")
        if (vm.face == null) {
            Text(
                buildAnnotatedString {
                    append("Tap ")
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)) { append("Auto-fit face") }
                    append(" to check head size, tilt & centring.")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        vm.checks.forEach { row ->
            Row(verticalAlignment = Alignment.Top) {
                val (icon, tint) = when (row.state) {
                    CheckRow.State.OK -> Icons.Filled.CheckCircle to s.ok
                    CheckRow.State.WARN -> Icons.Filled.Error to s.warn
                    CheckRow.State.BAD -> Icons.Filled.Cancel to MaterialTheme.colorScheme.error
                }
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    buildAnnotatedString {
                        append(row.label)
                        row.tip?.let { withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(" — $it") } }
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Composable
private fun LightingPanel(vm: PassportViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("ADJUST LIGHTING", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = if (open) "Hide lighting" else "Show lighting", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                Text(
                    "Brightness and contrast only. Official photos must not be retouched or filtered, so there is nothing else here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
                val l = vm.lighting
                LightSlider("Brightness", l.bright, Lighting.BRIGHT_RANGE) { vm.changeLighting(vm.lighting.copy(bright = it)) }
                LightSlider("Contrast", l.contrast, Lighting.CONTRAST_RANGE) { vm.changeLighting(vm.lighting.copy(contrast = it)) }
                LightSlider("Shadows", l.shadows, Lighting.SHADOWS_RANGE) { vm.changeLighting(vm.lighting.copy(shadows = it)) }
                LightSlider("Highlights", l.highlights, Lighting.HIGHLIGHTS_RANGE) { vm.changeLighting(vm.lighting.copy(highlights = it)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    OutlinedButton(onClick = { vm.changeLighting(Lighting.AUTO) }) { Text("Auto") }
                    OutlinedButton(onClick = { vm.changeLighting(Lighting()) }) { Text("Reset") }
                }
            }
        }
    }
}

@Composable
private fun LightSlider(title: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(76.dp))
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.weight(1f).semantics { contentDescription = title }
        )
        Text("$value", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, modifier = Modifier.width(32.dp))
    }
}

/** Over everything while the photo is being worked on; taps don't go through. */
@Composable
private fun Busy(text: String) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.25f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.Center
    ) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 6.dp) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
