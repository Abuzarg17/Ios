package app.printjet.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.InvertColors
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.RoundedCorner
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.printjet.docscan.OcrScript
import app.printjet.docscan.TextReader
import app.printjet.Panes
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.camera.CameraMode
import app.printjet.idcard.ID_DPI
import app.printjet.idcard.IdCardModel
import app.printjet.idcard.IdCrop
import app.printjet.idcard.IdLook
import app.printjet.idcard.IdPaper
import app.printjet.idcard.IdPapers
import app.printjet.idcard.IdPictures
import app.printjet.idcard.IdSide
import app.printjet.idcard.IdState
import app.printjet.idcard.IdType
import app.printjet.idcard.IdUse
import app.printjet.idcard.Place
import app.printjet.idcard.SeenPapers
import app.printjet.idcard.SideAt
import app.printjet.idcard.idLayout
import app.printjet.scan.DocFilter
import app.printjet.scan.ScanImaging
import app.printjet.scan.ScanPage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ways to a photo of one side; [again] takes the one there is again, the way it was taken, and [goOn] the back after the front. */
private class Sources(val scan: () -> Unit, val goOn: () -> Unit, val choose: () -> Unit, val again: (SideAt, IdSide) -> Unit)

/**
 * ID card: photos of a card's one or two sides, or of an open passport, on a page at real size.
 * First what to photograph, side by side; then the frame around each; then the page itself.
 */
@Composable
fun IdCardScreen(model: IdCardModel, host: ToolHost) {
    val state by model.state.collectAsState()
    val busy by model.busy.collectAsState()
    val scanner = rememberPictures(
        model::say, mode = if (state.type == IdType.PASSPORT) CameraMode.PASSPORT else CameraMode.ID_CARD,
        // Several cards or passports, a page for each; but one for each side, and one instead of another.
        most = if (state.both || state.pages.isNotEmpty()) 1 else Tools.MANY,
        onShots = { shots -> shots.forEach { model.add(it.file, chosen = false, seen = it.seen) } }
    ) { model.add(it.first(), chosen = false) }
    val gallery = rememberPictures(model::say) { model.add(it.first(), chosen = true) }
    val sources = remember(scanner, gallery) {
        Sources(
            scan = { model.expect(); scanner.scanner() },
            goOn = { model.expect(); scanner.goOn() },
            choose = { model.expect(); gallery.gallery() },
            again = { at, side -> model.expect(at); if (side.chosen) gallery.gallery() else scanner.scanner() }
        )
    }
    var asking by rememberSaveable { mutableStateOf(false) }
    fun leave() {
        if (if (state.crop != null) model.cropUnsaved else model.unsaved) asking = true
        else if (state.crop != null) model.cropCancel()
        else host.back()
    }
    BackHandler(enabled = state.pages.isNotEmpty(), onBack = ::leave)

    val crop = state.crop
    when {
        crop != null && state.at(crop.at) != null -> CropScreen(model, state, crop, state.at(crop.at)!!, busy, sources, ::leave)
        state.pages.isEmpty() || state.needsBack -> CaptureScreen(model, state, busy, sources, ::leave)
        else -> FinishedScreen(model, state, busy, sources, host, ::leave)
    }

    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(if (crop == null) "Leave without saving?" else if (crop.fresh) "Discard this photo?" else "Discard the new frame?") },
        text = if (crop == null) ({ Text("The photos will be deleted.") }) else null,
        confirmButton = { TextButton(onClick = { asking = false; if (crop == null) host.back() else model.cropCancel() }) { Text(if (crop == null) "Leave" else "Discard") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Stay") } }
    )
}

/** What a side is called: "Front", "Back", or what it is if it is the only one. */
private fun IdState.nameOf(at: SideAt): String = when {
    both || pages.getOrNull(at.page)?.size == 2 -> if (at.side == 0) "Front" else "Back"
    type == IdType.CARD -> "Card"
    else -> type.label
}

@Composable
private fun UndoButton(model: IdCardModel, enabled: Boolean) {
    val steps by model.undoable.collectAsState()
    if (steps.isNotEmpty()) IconButton(onClick = model::undo, enabled = enabled) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
}

/** Before a photo: what is wanted, and which side comes now. */
@Composable
private fun CaptureScreen(model: IdCardModel, state: IdState, busy: String?, sources: Sources, onBack: () -> Unit) {
    val message by model.message.collectAsState()
    val can = busy == null
    ToolScaffold("ID card", onBack, busy != null, actions = { UndoButton(model, can) }) {
        PageAndControls(
            above = {
                message?.let { MessageCard(it) { model.say(null) } }
                // The choice is made before the first photo.
                if (state.pages.isEmpty()) Sides(state.type to state.both, can) { (type, both) -> model.choose(type, both) }
                val (title, text) = when {
                    state.needsBack -> "Now the back" to "Turn the card over and scan its other side."
                    state.type == IdType.PASSPORT -> "Open the passport" to "Lay it flat and scan both pages together."
                    state.both -> "First the front" to "The back comes next. Both sides go on one page at their real size."
                    else -> "One side of a card" to "It goes in the middle of a page at its real size."
                }
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            },
            page = { Page(state.pages.firstOrNull().orEmpty(), state.look, if (state.both) listOf("Front", "Back") else listOf(state.nameOf(SideAt(0, 0)))) }
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val side = if (state.needsBack) "the back" else if (state.both) "the front" else if (state.type == IdType.PASSPORT) "the passport" else "the card"
                Button(onClick = sources.scan, enabled = can) {
                    Icon(Icons.Outlined.PhotoCamera, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                    Text("Scan $side")
                }
                OutlinedButton(onClick = sources.choose, enabled = can) {
                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                    Text("Choose a photo")
                }
                if (state.needsBack) TextButton(onClick = model::frontOnly, enabled = can) { Text("Finish with the front only") }
            }
        }
    }
}

/**
 * [above], the [page] and what is [below] it in one column; in a wide window the page has the left
 * half, or the half before the fold, and the rest is beside it.
 */
@Composable
private fun ColumnScope.PageAndControls(above: @Composable ColumnScope.() -> Unit, page: @Composable ColumnScope.() -> Unit, below: @Composable ColumnScope.() -> Unit) {
    val layout = LocalWindowLayout.current
    if (layout.panes != Panes.SIDE_BY_SIDE) ToolBody(Modifier.weight(1f)) {
        above()
        page()
        below()
    } else Row(Modifier.weight(1f)) {
        ToolBody(Modifier.width(layout.firstEnd.dp)) { page() }
        ToolBody(Modifier.padding(start = (layout.secondStart - layout.firstEnd).dp).weight(1f)) {
            above()
            below()
        }
    }
}

/** One side, both or a passport: beside each other, or below each other in large writing. */
@Composable
private fun Sides(selected: Pair<IdType, Boolean>, enabled: Boolean, onSelect: (Pair<IdType, Boolean>) -> Unit) {
    val options = listOf((IdType.CARD to false) to "One side", (IdType.CARD to true) to "Both sides", (IdType.PASSPORT to false) to "Passport")
    if (LocalDensity.current.fontScale <= 1.3f) return Segments(options, selected, Modifier.fillMaxWidth(), width = null, enabled = enabled, onSelect = onSelect)
    Panel(Modifier.selectableGroup()) {
        options.forEachIndexed { i, (option, label) ->
            if (i > 0) RowDivider()
            Row(
                Modifier.fillMaxWidth().selectable(option == selected, enabled = enabled, role = Role.RadioButton) { onSelect(option) }.heightIn(min = 56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(option == selected, onClick = null, enabled = enabled)
                Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
            }
        }
    }
}

/** The frame around one side of the card in its photo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CropScreen(model: IdCardModel, state: IdState, crop: IdCrop, side: IdSide, busy: String?, sources: Sources, onBack: () -> Unit) {
    val message by model.message.collectAsState()
    val can = busy == null
    val picture by produceState<ImageBitmap?>(null, side.file) {
        value = null
        value = withContext(Dispatchers.IO) { picture { ScanImaging.decodeSampled(side.file, CROP_EDGE) } }
        if (value == null) model.say("This photo can't be shown. Take it again.")
    }
    val name = state.nameOf(crop.at)
    ToolScaffold(if (name == "Front") "First side: front" else if (name == "Back") "Second side: back" else name, onBack, busy != null) {
        WorkArea(
            Modifier.weight(1f),
            picture = {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    val told = message
                    if (told != null) MessageCard(told) { model.say(null) }
                    else Text(
                        if (state.type == IdType.PASSPORT) "Move the corners to the edges of the open passport." else "Move the corners to the edges of the card.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    picture?.let {
                        CropFrame(it, crop.corners, model::frame, description = "Photo of the ${name.lowercase()} with a frame", size = Size(side.width.toFloat(), side.height.toFloat()))
                    } ?: if (message == null) CircularProgressIndicator() else Unit
                }
            },
            footer = {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        // Below each other in large writing.
                        FlowRow(Modifier.navigationBarsPadding().centredColumn().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(onClick = { sources.again(crop.at, side) }, enabled = can) { Text(if (side.chosen) "Other photo" else "Retake") }
                            Button(onClick = { model.cropDone(); if (crop.fresh && state.needsBack) sources.goOn() }, enabled = can) { Text(if (!crop.fresh) "Done" else if (state.needsBack) "Next" else "Continue") }
                        }
                    }
                }
            }
        ) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.Center) {
                TextButton(onClick = model::auto, enabled = can) { Text("Auto") }
                TextButton(onClick = model::whole, enabled = can) { Text("Whole picture") }
            }
        }
    }
}

/** The finished pages, and everything that can still be changed about them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FinishedScreen(model: IdCardModel, state: IdState, busy: String?, sources: Sources, host: ToolHost, onBack: () -> Unit) {
    val message by model.message.collectAsState()
    val library = Library.of(LocalContext.current)
    val scope = rememberCoroutineScope()
    var use by remember { mutableStateOf(IdUse.SAVE) }
    val output = rememberOutput(
        host, model::say,
        names = { listOf("${model.name()}.pdf") },
        from = state.from,
        auto = state.type.folder,
        secret = remember(state.from) { library.isPrivate(state.from) },
        onSaved = model::saved,
        make = { listOf(model.makePdf(use.also { use = IdUse.SAVE })) }
    )
    val can = busy == null && !output.working
    val single = state.pages.all { it.size == 1 }
    var split by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }

    fun asDocument() {
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val photos = model.asPhotos()
                // Pages of Scan document are still there, under this tool.
                if (photos.isEmpty()) host.back() else host.open(Tool.DOC_SCAN, photos.map(Uri::fromFile))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                model.say("The photos couldn't be opened as a document. Take them again.")
            } catch (e: OutOfMemoryError) {
                model.say("These photos are too big for this phone.")
            }
        }
    }

    ToolScaffold("ID card", onBack, busy != null, actions = {
        UndoButton(model, can)
        IconButton(onClick = { use = IdUse.SHARE; output.share() }, enabled = can) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
    }) {
        PageAndControls(above = { message?.let { MessageCard(it) { model.say(null) } } }, page = {
            state.pages.forEachIndexed { p, sides ->
                if (state.pages.size > 1) SectionHeader("Page ${p + 1}")
                val names = sides.indices.map { state.nameOf(SideAt(p, it)) }
                Page(sides, state.look, names, onSide = if (can) ({ i -> model.crop(SideAt(p, i)) }) else null)
                Panel {
                    sides.forEachIndexed { i, side ->
                        if (i > 0) RowDivider()
                        val at = SideAt(p, i)
                        val name = names[i].lowercase()
                        NamedRow(names[i]) {
                            Row {
                                IconButton(onClick = { model.crop(at) }, enabled = can) { Icon(Icons.Outlined.Crop, contentDescription = "Crop the $name") }
                                IconButton(onClick = { model.turn(at) }, enabled = can) { Icon(Icons.AutoMirrored.Outlined.RotateRight, contentDescription = "Turn the $name") }
                                IconButton(onClick = { sources.again(at, side) }, enabled = can) {
                                    if (side.chosen) Icon(Icons.Outlined.PhotoLibrary, contentDescription = "Choose another photo of the $name")
                                    else Icon(Icons.Outlined.PhotoCamera, contentDescription = "Take the $name again")
                                }
                                IconButton(onClick = { model.remove(at) }, enabled = can) { Icon(Icons.Outlined.Delete, contentDescription = "Delete the $name") }
                            }
                        }
                    }
                }
            }
        }) {
            if (single) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                if (state.type == IdType.CARD && state.pages.size == 1) TextButton(onClick = model::addBack, enabled = can) { Text("Add the back") }
                TextButton(onClick = sources.scan, enabled = can) { Text("Scan another") }
                TextButton(onClick = sources.choose, enabled = can) { Text("Another photo") }
            }
            SectionHeader("Page")
            Panel {
                OptionLine(Icons.Outlined.Badge, "Type") {
                    MenuChoice(IdType.entries.filter { single || it != IdType.PASSPORT }.map { it to it.label } + (null to "Document"), state.type) { if (it == null) asDocument() else model.setType(it) }
                }
                RowDivider()
                OptionLine(Icons.Outlined.Description, "Page size") {
                    MenuChoice(IdPaper.entries.map { it to it.label }, state.paper) { if (it == IdPaper.ORIGINAL && !single) split = true else model.setPaper(it) }
                }
                RowDivider()
                OptionLine(Icons.Outlined.InvertColors, "Colours") {
                    MenuChoice(DocFilter.Mode.entries.map { it to it.label }, state.filter) { model.setFilter(it) }
                }
                if (state.paper != IdPaper.ORIGINAL) {
                    RowDivider()
                    Box(Modifier.toggleable(state.rounded, enabled = can, role = Role.Switch) { model.setRounded(it) }) {
                        OptionLine(Icons.Outlined.RoundedCorner, "Round corners") { Switch(state.rounded, onCheckedChange = null) }
                    }
                }
                RowDivider()
                Row2(
                    "Name", state.name ?: "Date and time",
                    leading = { Icon(Icons.Outlined.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)) },
                    onClick = { naming = true }
                )
            }
        }
        ToolFooter(
            title = busy?.let { "$it…" } ?: if (state.pages.size == 1) "1 page" else "${state.pages.size} pages",
            subtitle = if (state.paper == IdPaper.ORIGINAL) "The ${if (state.type == IdType.CARD) "card" else "passport"} only" else "${state.paper.label}, real size"
        ) {
            OutlinedButton(onClick = { use = IdUse.PRINT; output.print() }, enabled = can) {
                Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp))
            }
            SaveButton(output, can)
        }
    }

    if (split) AlertDialog(
        onDismissRequest = { split = false },
        title = { Text("Make two pages?") },
        text = { Text("In Original size the picture of a card is the whole page, so the front and the back each get their own.") },
        confirmButton = { TextButton(onClick = { split = false; model.setPaper(IdPaper.ORIGINAL) }) { Text("Two pages") } },
        dismissButton = { TextButton(onClick = { split = false }) { Text("Cancel") } }
    )
    if (naming) NameDialog(state.name ?: model.name(), onDismiss = { naming = false }) { naming = false; model.setName(it) }
}

/** [name] with its buttons beside it, or under it in large writing. */
@Composable
private fun NamedRow(name: String, buttons: @Composable () -> Unit) {
    if (LocalDensity.current.fontScale <= 1.3f) return Row2(name, trailing = buttons)
    Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        buttons()
    }
}

@Composable
private fun NameDialog(name: String, onDismiss: () -> Unit, onName: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Name") },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Name" }) },
        confirmButton = { TextButton(onClick = { onName(text) }, enabled = text.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * The page as it will be: [sides] in their places, and outlines with their [names] where one is
 * still missing. A tap on a side is [onSide].
 */
@Composable
private fun Page(sides: List<IdSide>, look: IdLook, names: List<String>, onSide: ((Int) -> Unit)? = null) {
    val layout = idLayout(look.type, look.paper, names.indices.map { sides.getOrNull(it)?.isWide ?: (look.type.width > look.type.height) }, sides.firstOrNull()?.shape)
    // As high as leaves room for the rest of the column, or as the window beside the controls.
    val window = LocalWindowLayout.current
    val height = (if (window.panes == Panes.SIDE_BY_SIDE) window.height - 230 else window.height * 0.4f).coerceAtLeast(200f)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        BoxWithConstraints(
            Modifier
                .padding(4.dp)
                .widthIn(max = (height * layout.width / layout.height).dp)
                .fillMaxWidth()
                .aspectRatio(layout.width / layout.height)
                .shadow(3.dp, RoundedCornerShape(2.dp))
                .background(Color.White)
        ) {
            val scale = maxWidth / layout.width
            layout.places.forEachIndexed { i, place ->
                val spot = Modifier.offset(scale * place.left, scale * place.top).size(scale * place.width, scale * place.height)
                val side = sides.getOrNull(i)
                if (side == null) Missing(names[i], look.type, spot)
                else Card(side, place, look, names[i], spot.then(if (onSide != null) Modifier.clickable(onClickLabel = "Crop", role = Role.Button) { onSide(i) } else Modifier))
            }
        }
    }
}

@Composable
private fun Card(side: IdSide, place: Place, look: IdLook, name: String, modifier: Modifier) {
    val picture by produceState<ImageBitmap?>(null, side, place, look) {
        value = withContext(Dispatchers.IO) { picture { IdPictures.onPage(side, place, look, if (look.paper == IdPaper.ORIGINAL) ID_DPI else PREVIEW_DPI) } }
    }
    // "Back" alone would sound like the arrow at the top.
    val spoken = if (name == "Front" || name == "Back") "$name of the card" else name
    Box(modifier.semantics { contentDescription = if (picture == null) "$spoken, loading" else spoken }, contentAlignment = Alignment.Center) {
        picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
            ?: CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
    }
}

/** A dashed outline; a passport has its fold across the middle. It is on white paper in the dark too. */
@Composable
private fun Missing(name: String, type: IdType, modifier: Modifier) = Box(
    modifier.drawBehind {
        val dashes = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
        drawRoundRect(OUTLINE, cornerRadius = CornerRadius(4.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = dashes))
        if (type == IdType.PASSPORT) drawLine(OUTLINE, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx(), pathEffect = dashes)
    },
    contentAlignment = if (type == IdType.PASSPORT) Alignment.TopCenter else Alignment.Center
) {
    Text(name, color = OUTLINE, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = if (type == IdType.PASSPORT) Modifier.padding(top = 12.dp) else Modifier)
}

private inline fun picture(make: () -> android.graphics.Bitmap?): ImageBitmap? = try {
    make()?.asImageBitmap()
} catch (e: Exception) {
    null
} catch (e: OutOfMemoryError) {
    null
}

private val OUTLINE = Color(0xFF5F6368)
private const val CROP_EDGE = 1600
private const val HANDED_EDGE = 3500
private const val PREVIEW_DPI = 150

/**
 * In Scan document: says when a page is an ID card or a passport, and lets [onOpen] take those
 * pages here, where they get their real size; cards and passports each for themselves. Each page
 * is looked at once, on the phone, and noted in [seen].
 */
@Composable
fun IdPaperHint(pages: List<ScanPage>, seen: SeenPapers, reader: TextReader, onOpen: (List<ScanPage>) -> Unit) {
    LaunchedEffect(pages) {
        for (page in pages) if (seen.isNew(page)) seen.found(page, withContext(Dispatchers.IO) {
            try {
                // Not stretched to a paper size: its own shape counts.
                ScanImaging.render(page.copy(size = null), CROP_EDGE, DocFilter.Mode.ORIGINAL)?.let { b ->
                    try { IdPapers.typeOf(reader.read(b, OcrScript.LATIN)) } finally { b.recycle() }
                }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        })
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (type in IdType.entries) {
            val found = pages.filter { seen.offered(it) == type }
            if (found.isEmpty()) continue
            Panel {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
                    Text(
                        if (found.size > 1) "${found.size} pages look like ${if (type == IdType.PASSPORT) "passports" else "ID cards"}. They can be put on the page at their real size."
                        else "Page ${pages.indexOf(found[0]) + 1} looks like ${if (type == IdType.PASSPORT) "a passport" else "an ID card"}. It can be put on the page at its real size.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(Modifier.align(Alignment.End)) {
                        TextButton(onClick = { seen.leave(found) }) { Text("No") }
                        TextButton(onClick = { onOpen(found) }) { Text("Real size") }
                    }
                }
            }
        }
    }
}

/** Opens copies of scanned pages, of the document [from], in ID card, cut out as they are there; it deletes them. [secret]: see Library.madeFrom. */
internal suspend fun openAsIdCard(context: Context, pages: List<ScanPage>, host: ToolHost, from: Doc? = null, secret: Boolean = false) {
    val library = Library.of(context)
    val files = IdCardModel.handOver(context) { folder ->
        pages.flatMapIndexed { i, page ->
            if (page.corners == null && page.unrolled == null) ScanImaging.writeJpegs(listOf(page), folder, "page-$i")
            else {
                val picture = checkNotNull(ScanImaging.render(page.copy(size = null), HANDED_EDGE, DocFilter.Mode.ORIGINAL)) { "unreadable" }
                try {
                    listOf(File(folder, "page-$i.jpg").also { f -> f.outputStream().use { check(picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it)) } })
                } finally {
                    picture.recycle()
                }
            }
        }.onEach { library.madeFrom(it, listOfNotNull(from), secret) }
    }
    host.open(Tool.ID_CARD, files.map(Uri::fromFile))
}
