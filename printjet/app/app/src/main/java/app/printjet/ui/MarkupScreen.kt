package app.printjet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.printjet.Panes
import app.printjet.files.Kind
import app.printjet.markup.Art
import app.printjet.markup.Mark
import app.printjet.markup.MarkTool
import app.printjet.markup.MarkupModel
import app.printjet.markup.Panel
import app.printjet.markup.Picking
import app.printjet.markup.Shape
import app.printjet.markup.Photo
import app.printjet.markup.Words
import app.printjet.pdftools.PagePicture
import app.printjet.pdftools.Signature
import app.printjet.scan.Corners
import app.printjet.scan.ScanFiles
import app.printjet.scan.ScanImaging
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Edit PDF: writing, drawing and covering up on the pages of a PDF. */
@Composable
fun MarkupScreen(model: MarkupModel, host: ToolHost) {
    val files by model.files.collectAsState()
    val locked by model.locked.collectAsState()
    val busy by model.busy.collectAsState()
    val message by model.message.collectAsState()
    val file = files.singleOrNull()
    val context = LocalContext.current

    var leaving by remember { mutableStateOf(false) }
    /** Closes what is open here, or asks about what isn't saved, or leaves. */
    fun goBack() { if (!model.back()) { if (model.unsaved) leaving = true else host.back() } }
    BackHandler(enabled = model.canGoBack || model.unsaved, onBack = ::goBack)

    var replaceOpen by remember { mutableStateOf(false) }
    var replacing by rememberSaveable { mutableStateOf(false) }
    val pictures = rememberPictures(model::say) { model.picture(it.single(), replacing) }

    // Signatures are the Sign tool's: the saved ones, and making new ones.
    val pen = rememberPen(viewModel())
    var signing by rememberSaveable { mutableStateOf(false) }
    // Not kept: when Android closes PrintJet behind the camera, the picture still comes.
    var listShown by remember { mutableStateOf(false) }
    LaunchedEffect(pen.model.picked, pen.choosing, pen.model.making) {
        val signature = pen.model.picked
        if (pen.choosing) listShown = true
        // Closed without one: a signature made later isn't for this page.
        if (signing && !pen.choosing && pen.model.making == null && (signature != null || listShown)) { signing = false; signature?.let(model::sign) }
    }
    if (pen.makerShown(model::say)) return

    val item = model.one
    if (model.panel == Panel.CROP && item?.look is Photo) return CropPage(model, item.look)

    val output = rememberOutput(
        host, model::say, { listOf(model.name(files.single())) }, files.mapNotNull { it.from },
        side = model::side, mark = model::marked, pages = model::kept, version = files.singleOrNull()?.version, anew = model::anew, secret = files.any { it.hadPassword }, onSaved = model::wasSaved, onReplaced = model::replaced, make = model::make
    )
    val choose = rememberFilePicker(setOf(Kind.PDF), false) { model.add(it, single = true) }
    ChooseAtOnce(file == null && busy == null && locked == null && message == null, choose)
    // Until a finished file is where it should be, nothing more is drawn: the document may open instead.
    val free = busy == null && !output.working
    val can = free && file != null

    ToolScaffold(Tool.EDIT.title, ::goBack, !free, actions = {
        if (file != null) {
            IconButton(onClick = model::undo, enabled = can && model.canUndo) { Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = "Undo") }
            IconButton(onClick = model::redo, enabled = can && model.canRedo) { Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = "Redo") }
            IconButton(onClick = output.share, enabled = can) { Icon(Icons.Outlined.Share, contentDescription = "Share") }
        }
    }) {
        if (file == null) {
            ToolBody(Modifier.weight(1f)) {
                message?.let { MessageCard(it) { model.say(null) } }
                EmptyState(Icons.Outlined.EditNote, Tool.EDIT.title, "Write, draw or put pictures on the pages, fill in a form, or cover up what others shouldn't read.", Modifier.fillMaxWidth()) {
                    Button(onClick = choose, enabled = busy == null) { Text("Choose a file") }
                }
            }
            return@ToolScaffold
        }
        // Here, so that folding the phone doesn't fit the page again.
        val zoom = rememberZoom(6f)
        var dot by remember { mutableStateOf(false) }
        val pipette = remember(model) { { onColor: (Int) -> Unit -> model.picking = Picking(onColor) } }
        CompositionLocalProvider(LocalPipette provides pipette) { PageAndTools(Modifier.weight(1f).imePadding(), page = {
            message?.let { Box(Modifier.padding(horizontal = 16.dp)) { MessageCard(it) { model.say(null) } } }
            val page = model.page
            LaunchedEffect(page) { zoom.reset() }
            val gone = model.marks.gone[page]
            // The old picture stays until the new one is there, but not that of another page.
            val picture by produceState<Pair<Int, PagePicture>?>(null, file, page, gone) { model.shown(page)?.let { value = page to it } }
            MarkupPage(model, picture?.takeIf { it.first == page }?.second, zoom, free, dot, Modifier.weight(1f).padding(top = 4.dp))
            // While drawing, it stands with the pen: there it can be scrolled away.
            if (model.picking != null || model.panel == null && model.sketch == null) noteFor(model)?.let { Note(it) }
        }, tools = {
            if (LocalRoomy.current || model.panel != Panel.TYPE) PageLine(model.page, file.pages, free, model::turnTo)
            Bottom(
                model, file.pages, busy, free, dot = { dot = it }, onReplace = { replaceOpen = true }, onShare = { ScanFiles.share(context, listOf(it), "image/jpeg", paper = false) },
                onKeep = { model.keepPart(host.into()) { Toast.makeText(context, "Saved in My files as “$it”", Toast.LENGTH_LONG).show() } }, onExport = { pen.export(it) },
                onAllPages = {
                    model.onAllPages()
                    Toast.makeText(context, if (file.pages == 2) "Added to the other page" else "Added to the other ${file.pages - 1} pages", Toast.LENGTH_SHORT).show()
                }
            ) {
                ToolFooter(busy?.let { "$it…" } ?: file.name, if (file.hadPassword) "New file has no password" else null) {
                    OutlinedButton(onClick = output::print, enabled = can) { Icon(Icons.Outlined.Print, contentDescription = "Print", modifier = Modifier.size(18.dp)) }
                    SaveButton(output, can, lost = model.lost(output.replaces?.scanned == true))
                }
            }
        }) }
    }

    if (model.placing == null) when (model.tool) {
        MarkTool.SHAPES -> ShapeSheet(model::stop) { model.place(model.prefs.shape(it)) }
        MarkTool.FORMS -> FormSheet(model, model::stop) {
            model.stop()
            signing = true
            pen.model.picked = null
            pen.open()
        }
        MarkTool.IMAGE -> ImageSheet(false, model::stop, { model.stop(); replacing = false; pictures.gallery() }, { model.stop(); replacing = false; pictures.camera() })
        else -> Unit
    }
    if (replaceOpen) {
        fun replace(from: () -> Unit) { replaceOpen = false; replacing = true; from() }
        ImageSheet(true, { replaceOpen = false }, { replace(pictures.gallery) }, { replace(pictures.camera) })
    }
    locked?.let { UnlockDialog(it, busy == null, "Cancel", model::unlock, model::skipLocked) }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("Leave without saving?") },
        text = { Text("Your changes to this document will be lost.") },
        confirmButton = { TextButton(onClick = { leaving = false; host.back() }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Stay") } }
    )
}

/**
 * The page with its tools below it, or beside it on a wide window; on a half-open phone they
 * meet at the fold. Both stay the same when that changes: what is typed or enlarged is kept.
 */
@Composable
private fun PageAndTools(modifier: Modifier, page: @Composable ColumnScope.() -> Unit, tools: @Composable ColumnScope.() -> Unit) {
    val window = LocalWindowLayout.current
    val beside = window.panes == Panes.SIDE_BY_SIDE
    val halves = window.panes == Panes.TOP_AND_BOTTOM && window.atFold
    val edges = WindowInsets.navigationBars
    Layout({
        Column(if (beside) Modifier.windowInsetsPadding(edges.only(WindowInsetsSides.Start)) else Modifier, content = page)
        CompositionLocalProvider(LocalRoomy provides (beside || halves)) {
            Column(if (beside) Modifier.windowInsetsPadding(edges.only(WindowInsetsSides.End)) else Modifier, content = tools)
        }
    }, modifier) { (top, bottom), c ->
        val w = c.maxWidth
        val h = c.maxHeight
        fun Float.px() = dp.roundToPx()
        if (beside) {
            val side = (window.width - window.secondStart).px().coerceAtMost(w)
            val second = bottom.measure(Constraints.fixed(side, h))
            val first = top.measure(Constraints.fixed((w - side - (window.secondStart - window.firstEnd).px()).coerceAtLeast(0), h))
            layout(w, h) { first.placeRelative(0, 0); second.placeRelative(w - side, 0) }
        } else {
            // From the bottom up: that is where the window ends.
            val low = (window.height - window.secondStart).px().coerceAtMost(h)
            val second = bottom.measure(if (halves) Constraints.fixed(w, low) else Constraints(w, w, 0, h))
            val gap = if (halves) (window.secondStart - window.firstEnd).px() else 0
            val first = top.measure(Constraints.fixed(w, (h - second.height - gap).coerceAtLeast(0)))
            layout(w, h) { first.placeRelative(0, 0); second.placeRelative(0, h - second.height) }
        }
    }
}

/** What to do next, and what saving does to this page; null if there is nothing to say. */
private fun noteFor(model: MarkupModel): String? {
    if (model.picking != null) return "Touch the page where it has the colour."
    val hint = when {
        model.sketch != null -> when {
            !model.prefs.drawn -> "Draw with one finger. Two fingers move and enlarge the page."
            model.sketch?.target != null -> "Rub out parts of the drawing."
            else -> null
        }
        model.placing != null -> if (model.tool == MarkTool.FORMS && model.placing is Mark) "Tap every place that needs one." else "Tap the page where it should go."
        model.tool == MarkTool.BLUR -> "Drag over the part to blur."
        model.tool == MarkTool.SELECT -> if (!model.framing) "Drag a frame around the objects." else if (model.part == null) "Drag over the part of the page you want." else null
        model.tool == MarkTool.PAGE_TEXT -> when {
            model.pieces == null -> "Looking for text and pictures…"
            model.pieces.orEmpty().isEmpty() -> "No text or pictures were found on this page."
            else -> "Tap a text or a picture of the page to change it."
        }
        else -> null
    }
    val covers = model.page in model.marks.covered || model.tool == MarkTool.BLUR || model.sketch?.covers == true
    val also = model.files.value.singleOrNull()?.traits?.let { t ->
        listOfNotNull(
            " Its form can't be filled in any more.".takeIf { model.page in t.fields }, " Its comments go.".takeIf { model.page in t.comments },
            " Files attached to this PDF are left out, too.".takeIf { t.files }
        ).joinToString("")
    }.orEmpty()
    return listOfNotNull(hint, "What you cover is removed for good. This page is saved as a picture, without text to search or copy.$also".takeIf { covers }).joinToString("\n").ifEmpty { null }
}

@Composable
private fun Note(text: String) = Text(
    text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
)

@Composable
private fun PageLine(page: Int, count: Int, enabled: Boolean, onPage: (Int) -> Unit) {
    if (count > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onPage(page - 1) }, enabled = enabled && page > 0) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous page") }
        Text("Page ${page + 1} of $count", style = MaterialTheme.typography.labelLarge)
        IconButton(onClick = { onPage(page + 1) }, enabled = enabled && page < count - 1) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next page") }
    }
}

/** The tools, or what belongs to the tool or object in use; [save] is the bar for the finished document. */
@Composable
private fun ColumnScope.Bottom(
    model: MarkupModel, pages: Int, busy: String?, enabled: Boolean, dot: (Boolean) -> Unit, onReplace: () -> Unit, onShare: (File) -> Unit, onKeep: () -> Unit, onExport: (Signature) -> Unit, onAllPages: () -> Unit, save: @Composable () -> Unit
) {
    val context = LocalContext.current
    val alike = model.alike
    val item = alike.firstOrNull()

    @Composable
    fun finish(title: String, cancel: Boolean = false, act: () -> Unit) = ToolFooter(busy?.let { "$it…" } ?: title, null) {
        if (cancel) OutlinedButton(onClick = act, enabled = enabled) { Text("Cancel") } else Button(onClick = act, enabled = enabled) { Text("Done") }
    }

    // With room for it, the bar stays at the bottom and what belongs to the tool gets the rest.
    @Composable
    fun over(content: @Composable () -> Unit = {}) = Box(if (LocalRoomy.current) Modifier.weight(1f) else Modifier) { content() }

    when {
        model.sketch != null -> {
            over { SketchPanel(model, noteFor(model), dot) }
            finish(model.tool?.label ?: "Erase", act = model::stop)
        }
        model.panel == Panel.ALIGN -> { over { AlignPanel(model) }; finish("Align", act = model::finish) }
        model.panel != null && item != null -> {
            over { if (model.panel == Panel.TYPE) TypePanel(model, item) else OptionsPanel(model, alike, onReplace) }
            finish(item.look.let { if (it is Words) if (it.day == null) "Text" else "Date" else if (alike.size > 1 && it is Shape) "Shapes" else item.label }, act = model::finish)
        }
        model.piece != null -> {
            over {
                Strip {
                    val piece = model.piece ?: return@Strip
                    StripButton(Icons.Outlined.Edit, "Edit", enabled) { model.editPiece() }
                    piece.text?.let { t ->
                        StripButton(Icons.Outlined.ContentCopy, "Copy", enabled) {
                            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", t))
                            // Newer versions of Android say so themselves.
                            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        }
                    }
                    StripButton(Icons.Outlined.Delete, "Delete", enabled) { model.deletePiece() }
                }
            }
            finish(MarkTool.PAGE_TEXT.label, act = model::stop)
        }
        model.tool == MarkTool.SELECT -> { over { SelectPanel(model, enabled, onShare, onKeep) }; finish(MarkTool.SELECT.label, cancel = true, model::stop) }
        model.tool != null -> { over(); finish(model.tool?.label.orEmpty(), cancel = model.placing !is Mark && model.tool != MarkTool.PAGE_TEXT, model::stop) }
        model.selected.isNotEmpty() -> { over { ObjectStrip(model, pages, enabled, onAllPages) { onExport(it.signature.copy(color = it.color)) } }; save() }
        else -> { over { ToolStrip(model, enabled) }; save() }
    }
}

/** The whole screen for the frame around a picture. */
@Composable
private fun CropPage(model: MarkupModel, look: Photo) {
    val picture by produceState<ImageBitmap?>(null, look.source) {
        value = withContext(Dispatchers.IO) { runCatching { ScanImaging.decodeUpright(look.source, Art.SCREEN, clear = true)?.asImageBitmap() }.getOrNull() }
        if (value == null) { model.openPanel(Panel.OPTIONS); model.say("This picture can't be read.") }
    }
    var frame by remember { mutableStateOf<Corners?>(null) }
    ToolScaffold("Crop", { model.openPanel(Panel.OPTIONS) }) {
        val p = picture ?: return@ToolScaffold
        val w = p.width.toFloat()
        val h = p.height.toFloat()
        val now = frame ?: look.crop?.let { c -> Corners.of(c.map { Offset(it.x * w, it.y * h) }) } ?: Corners.all(w, h)
        CropFrame(p, now, { frame = it }, Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { frame = Corners.all(w, h) }) { Text("Whole picture") }
            Box(Modifier.weight(1f))
            Button(onClick = {
                model.crop(now.all.map { Offset(it.x / w, it.y / h) })
                model.done()
                model.openPanel(Panel.OPTIONS)
            }) { Text("Done") }
        }
    }
}
