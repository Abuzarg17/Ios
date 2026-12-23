package app.printjet.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.Texture
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.printjet.pages.Background
import app.printjet.pages.EditPage
import app.printjet.pages.Notice
import app.printjet.pages.PagePapers
import app.printjet.pages.PageSize
import app.printjet.pages.PagesEdit
import app.printjet.pages.PagesModel
import app.printjet.pages.Place
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class PagePanel { SIZE, BACKGROUND }

/** One page at a time: swipe to the next, and below what can be done with this one. */
@Composable
internal fun PageView(model: PagesModel, edit: PagesEdit, id: Long, busy: Boolean, message: String?, onDelete: (Set<Long>) -> Unit) {
    val index = edit.at(id).coerceAtLeast(0)
    val page = edit.pages[index]
    val count = edit.pages.size
    var panel by rememberSaveable { mutableStateOf<PagePanel?>(null) }
    var going by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    // After Go to page: the page left and the one gone to. The way back shows for a while, and not once another page is turned to.
    var gone by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    LaunchedEffect(gone) { if (gone != null) { delay(WAY_BACK_MILLIS); gone = null } }
    LaunchedEffect(page.id) { if (gone?.second != page.id) gone = null }
    val back = { if (panel != null) panel = null else model.go(Place.Grid) }
    BackHandler { back() }

    ToolScaffold("Page ${index + 1}", back, busy, actions = {
        UndoIcons(model, !busy)
        if (panel != null) TextButton(onClick = { panel = null }) { Text("Done") }
    }) {
        message?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { model.say(null) } } }
        PagePanes(
            steps = { PageSteps(index, count, onNumber = { going = true }) { model.see(edit.pages[it].id) } },
            page = { m ->
                Box(m) {
                    PagePager(model, edit, index)
                    NoticeBar(model, !busy, Modifier.align(Alignment.BottomCenter))
                }
            }
        ) { beside ->
            gone?.takeIf { it.second == page.id }?.let { edit.at(it.first) }?.takeIf { it >= 0 && it != index }?.let { from ->
                TextButton(onClick = { model.see(edit.pages[from].id) }, Modifier.align(Alignment.CenterHorizontally)) { Text("Back to page ${from + 1}") }
            }
            when (panel) {
                null -> ActionRow(beside) {
                    ActionButton(Icons.Outlined.Crop, "Crop", !busy) { model.go(Place.Cropping(page.id)) }
                    ActionButton(Icons.AutoMirrored.Outlined.RotateRight, "Turn", !busy) { model.turnOne(page.id) }
                    ActionButton(Icons.Outlined.Texture, "Background", !busy) { panel = PagePanel.BACKGROUND }
                    ActionButton(Icons.Outlined.AspectRatio, "Page size", !busy) { panel = PagePanel.SIZE }
                    ActionButton(Icons.Outlined.FileCopy, "Duplicate", !busy) { model.duplicate(setOf(page.id)) }
                    ActionButton(Icons.Outlined.Delete, "Delete", !busy, red = true) { if (count == 1) onDelete(setOf(page.id)) else deleting = true }
                }
                PagePanel.SIZE -> SizePanel(model, page, count)
                PagePanel.BACKGROUND -> BackgroundPanel(model, page)
            }
        }
    }
    if (going) GoToPage(count, { going = false }) { n ->
        val to = edit.pages[n - 1].id
        gone = page.id to to
        model.see(to)
    }
    if (deleting) Ask("Delete page ${index + 1}?", "Until you save, Undo brings it back.", "Delete", { deleting = false }) { onDelete(setOf(page.id)) }
}

@Composable
private fun PagePager(model: PagesModel, edit: PagesEdit, index: Int) {
    val pager = rememberPagerState(index) { edit.pages.size }
    val now by rememberUpdatedState(edit)
    val zoom = rememberZoom()
    LaunchedEffect(index, edit.pages.size) { if (pager.currentPage != index) pager.scrollToPage(index) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { n ->
            zoom.reset()
            now.pages.getOrNull(n)?.let { model.see(it.id) }
        }
    }
    HorizontalPager(pager, userScrollEnabled = zoom.level == 1f, key = { edit.pages.getOrNull(it)?.id ?: it }, pageSpacing = 16.dp) { n ->
        val page = edit.pages.getOrNull(n) ?: return@HorizontalPager
        val stamps = rememberStamps(model, page, n, edit.pages.size, edit.numbering, edit.footer)
        val picture = rememberPicture(model, page, LARGE) ?: return@HorizontalPager PageFace(model, page, stamps, LARGE, Modifier.fillMaxSize().padding(12.dp))
        val (w, h) = page.shown
        // The zoom is that of the page that shows; its neighbours are never enlarged.
        val own = if (n == index) zoom else rememberZoom()
        ZoomPicture(
            picture, "Page ${n + 1}", zoom = own, size = Size(w, h), canMove = own.level > 1f, margin = 12.dp,
            over = { stamps(model.setter, stamps.lines, page, own.corner, own.scale) }
        )
    }
}

@Composable
private fun GoToPage(count: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val n = typed.toIntOrNull()?.takeIf { it in 1..count }
    val focus = remember { FocusRequester() }
    val go = { if (n != null) { onDismiss(); onGo(n) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to page") },
        text = {
            OutlinedTextField(
                typed, { typed = it.filter(Char::isDigit).take(5) }, Modifier.width(200.dp).focusRequester(focus), label = { Text("1 to $count") }, singleLine = true,
                isError = typed.isNotEmpty() && n == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() })
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = { TextButton(onClick = go, enabled = n != null) { Text("Go") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** The paper of this page, or of all. */
@Composable
private fun SizePanel(model: PagesModel, page: EditPage, count: Int) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (size in listOf(null) + PageSize.entries) {
            FilterChip(size == page.size, { model.change { e -> e.edited(setOf(page.id)) { it.copy(size = size) } } }, { Text(size?.label ?: "Original") })
        }
    }
    if (page.size != null) Row(
        Modifier.fillMaxWidth().toggleable(page.fit, role = Role.Switch) { fit -> model.change { e -> e.edited(setOf(page.id)) { it.copy(fit = fit) } } }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Keep its shape", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (page.fit) "White beside the page where the paper has another shape." else "The page is stretched to fill the paper.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(page.fit, onCheckedChange = null)
    }
    if (count > 1) TextButton(onClick = {
        val changed = model.change { e -> e.edited(e.pages.map { it.id }.toSet()) { it.copy(size = page.size, fit = page.fit) } }
        val text = "All pages: ${page.size?.label ?: "original size"}"
        model.note(if (changed) Notice(text) { model.undo() } else Notice(text, "") {})
    }, Modifier.align(Alignment.End)) { Text("Use for all pages") }
}

/** Paper or a colour behind what is on this page. */
@Composable
private fun BackgroundPanel(model: PagesModel, page: EditPage) = Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
    val choose = { b: Background? -> model.change { e -> e.edited(setOf(page.id)) { it.copy(back = b) } } }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        for (paper in listOf(null) + Background.Paper.entries) {
            val on = page.back == paper
            val sheet by produceState<ImageBitmap?>(null, paper) { if (paper != null) value = onMain { withContext(Dispatchers.Default) { PagePapers.sheet(paper).asImageBitmap() } } }
            val cs = MaterialTheme.colorScheme
            Column(
                Modifier.clip(RoundedCornerShape(12.dp)).selectable(on, role = Role.RadioButton) { choose(paper) }.widthIn(min = 72.dp).padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Canvas(Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(6.dp)).background(Color.White).border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, RoundedCornerShape(6.dp))) {
                    sheet?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())) }
                }
                Text(paper?.label ?: "Original", style = MaterialTheme.typography.labelMedium, color = if (on) cs.primary else cs.onSurface)
            }
        }
    }
    InkRow((page.back as? Background.Plain)?.color ?: 0, Modifier.padding(horizontal = 12.dp), inks = BACK_INKS) { choose(Background.Plain(it)) }
}

private const val WAY_BACK_MILLIS = 10_000L
private val BACK_INKS = STAMP_INKS + ("Green" to 0xFF5E9D33.toInt())
