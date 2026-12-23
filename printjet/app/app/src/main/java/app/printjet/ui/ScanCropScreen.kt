package app.printjet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.printjet.docscan.CropBy
import app.printjet.docscan.CropPage
import app.printjet.docscan.CropSession
import app.printjet.docscan.DocScanModel
import app.printjet.scan.DocFilter
import app.printjet.scan.PageSize
import app.printjet.scan.ScanImaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Says what of each picture is the page: a frame with four corners, on one page after the other, saved together. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScanCropScreen(doc: DocScanModel, session: CropSession) {
    val busy by doc.busy.collectAsState()
    val message by doc.message.collectAsState()
    val pager = rememberPagerState(session.at) { session.pages.size }
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(pager.currentPage) { session.at = pager.currentPage }
    val page = session.pages.getOrNull(pager.currentPage) ?: return
    val idle = busy == null

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TopAppBar(
            navigationIcon = { IconButton(onClick = { session.preview = false; doc.back() }) { Icon(Icons.Outlined.Close, contentDescription = "Close crop") } },
            title = { Text("Crop", style = MaterialTheme.typography.titleLarge) },
            actions = {
                IconToggleButton(session.preview, { doc.previewCrop(session, page, it) }, enabled = idle) {
                    Icon(if (session.preview) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = "Preview")
                }
                TextButton(onClick = doc::saveCrop, enabled = idle) { Text("Done") }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        Box(Modifier.fillMaxWidth().height(3.dp)) { if (!idle) LinearProgressIndicator(Modifier.fillMaxWidth()) }
        message?.let { Box(Modifier.centredColumn().padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { doc.say(null) } } }
        if (page.page.id in session.notFound && session.last(page) == CropBy.START) Text(
            "The edges of the paper weren't found. Drag the corners to them.",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        WorkArea(Modifier.weight(1f), picture = {
            Box(Modifier.weight(1f)) {
                HorizontalPager(pager, Modifier.fillMaxSize(), key = { session.pages[it].page.id }, userScrollEnabled = !session.preview) { n -> CropPicture(session, session.pages[n], n) }
                if (idle && session.offer != null && !session.preview) FilledTonalButton(onClick = { asking = true }, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { Text("Apply to all") }
                Stoppable(doc, Modifier.align(Alignment.BottomCenter))
            }
            if (session.pages.size > 1) Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                fun go(by: Int) = scope.launch { pager.animateScrollToPage(pager.currentPage + by) }
                IconButton(onClick = { go(-1) }, enabled = pager.currentPage > 0 && !session.preview) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Page before") }
                Text("${pager.currentPage + 1} of ${session.pages.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(onClick = { go(1) }, enabled = pager.currentPage < session.pages.lastIndex && !session.preview) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page") }
            }
        }) {
            val flat = session.flattens(page)
            Row(
                Modifier.centredColumn().toggleable(flat, enabled = idle && !session.preview, role = Role.Switch) { doc.flatten(session, page, it) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Flatten curves", style = MaterialTheme.typography.bodyLarge)
                    Text("For books, and folded or rolled paper", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(flat, onCheckedChange = null, enabled = idle && !session.preview)
            }
            Row(Modifier.windowInsetsPadding(WindowInsets.navigationBars).centredColumn().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                val on = idle && !session.preview
                SheetAction(Icons.Outlined.CropFree, "Expand", on && session.last(page) != CropBy.EXPAND) { doc.expandCrop(session, page) }
                SheetAction(Icons.Outlined.DocumentScanner, "Auto", on && session.last(page) != CropBy.AUTO) { doc.autoCrop(session, page) }
                SheetAction(Icons.AutoMirrored.Outlined.Undo, "Undo", on && session.canUndo(page)) { session.undo(page) }
            }
        }
    }
    if (asking) Question(
        "Apply to all pages?", if (session.offer == CropBy.EXPAND) "Every page shows its whole picture." else "The edges of the paper are looked for on every page.",
        "Apply", onDismiss = { asking = false }
    ) { doc.cropAll(session) }
}

@Composable
private fun CropPicture(session: CropSession, p: CropPage, n: Int) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    if (session.preview) {
        val bmp = pageBitmap(session.cropped(p), 1400)
        if (bmp == null) CircularProgressIndicator() else PaperImage(bmp, "Page ${n + 1} after the crop", 16.dp, 3.dp)
        return@Box
    }
    // The whole picture, without what was cropped, made flat or stretched.
    val picture by produceState<ImageBitmap?>(null, p) {
        value = withContext(Dispatchers.IO) {
            try {
                ScanImaging.render(p.page.copy(corners = null, size = PageSize.ORIGINAL).flattened(null), 1600, DocFilter.Mode.ORIGINAL)?.asImageBitmap()
            } catch (e: OutOfMemoryError) { null }
        }
    }
    picture?.let { CropFrame(it, session.corners(p), { c -> session.drag(p, c) }, description = "Page ${n + 1} with the crop frame", size = Size(p.width, p.height), onDone = { session.dragged(p) }) }
        ?: CircularProgressIndicator()
}
