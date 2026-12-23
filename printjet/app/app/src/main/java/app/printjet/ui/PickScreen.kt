package app.printjet.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.Formatter
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.printjet.files.Doc
import app.printjet.files.Kind
import app.printjet.files.Library
import app.printjet.imports.PickActivity
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.fit
import app.printjet.scan.ScanImaging
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Another app asks for a file: everything in My files that [fits], from all folders, the newest
 * first. Locked ones ask for their PIN; what is in a locked folder shows only once that is open.
 * What is in the Safe or the bin never does. [onFiles] gets copies for the other app.
 */
@Composable
fun PickScreen(fits: (Doc) -> Boolean, several: Boolean, onCancel: () -> Unit, onFiles: (List<File>) -> Unit) {
    val context = LocalContext.current
    val library = remember { Library.of(context) }
    val docs by library.docs.collectAsState()
    val unlock = rememberUnlock()
    val scope = rememberCoroutineScope()
    val pictures = remember { DocPictures(library) }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // Not for after a restart: both may be open only because a PIN was entered.
    var opened by remember { mutableStateOf(emptyList<String>()) }
    var large by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    val tree = remember(docs) { library.tree }
    val (free, closed) = remember(tree, opened) {
        val all = tree.docs.filter { !it.isFolder && fits(it) && !tree.isBinned(it) && !tree.isInSafe(it) }.sortedByDescending { it.changed }
        fun lockedAround(d: Doc) = tree.around(d).firstOrNull { it.lock != null && it.id !in opened }
        all.filter { lockedAround(it) == null } to all.mapNotNull(::lockedAround).groupingBy { it }.eachCount().toList()
    }
    val picked = chosen.mapNotNull { id -> free.firstOrNull { it.id == id } }
    KeepUnlocked {
        opened = emptyList()
        if (tree[large]?.let(tree::isPrivate) == true) large = null
    }

    fun give(files: List<Doc>) = unlock.ask(files) {
        if (busy) return@ask
        busy = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                onFiles(withContext(Dispatchers.IO) { PickActivity.copies(context, library, files) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = "This file couldn't be handed over. The phone may be full."
            } finally {
                busy = false
            }
        }
    }
    fun tap(d: Doc) {
        chosen = when {
            d.id in chosen -> chosen - d.id
            several -> chosen + d.id
            else -> listOf(d.id)
        }
    }

    val shown = free.firstOrNull { it.id == large }
    BackHandler(enabled = shown != null) { large = null }
    if (shown != null) {
        ToolScaffold(shown.name, { large = null }, busy) {
            LargeDoc(shown, library, Modifier.weight(1f))
            ToolFooter(shown.kind.label, details(shown)) {
                if (several) Button(onClick = { if (shown.id !in chosen) tap(shown); large = null }, enabled = !busy) { Text("Select") }
                else Button(onClick = { give(listOf(shown)) }, enabled = !busy) { Text("Use this file") }
            }
        }
        return
    }

    ToolScaffold(if (several) "Choose files" else "Choose a file", onCancel, busy) {
        problem?.let { Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { MessageCard(it) { problem = null } } }
        if (free.isEmpty() && closed.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                EmptyState(
                    Icons.Outlined.FolderOpen, "Nothing here yet",
                    if (tree.docs.any { !it.isFolder && !tree.isHidden(it) }) "My files has no file of the kind this app asks for." else "Files you keep in PrintJet can be chosen here.",
                    Modifier.fillMaxWidth()
                )
            }
        } else LazyVerticalGrid(
            GridCells.Adaptive(150.dp), Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(free, key = { it.id }) { d ->
                DocTile(d, pictures, chosen = d.id in chosen, several, onTap = { tap(d) }, onLarge = { unlock.ask(listOf(d)) { large = d.id } })
            }
            items(closed, key = { it.first.id }) { (folder, count) ->
                Panel(onClick = { unlock.ask(listOf(folder)) { opened = opened + folder.id } }) {
                    TilePicture { Icon(Icons.Outlined.Lock, contentDescription = "Locked", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp)) }
                    PickText(folder.name, if (count == 1) "1 file, locked" else "$count files, locked")
                }
            }
        }
        ToolFooter(
            if (picked.isEmpty()) "Nothing chosen" else if (picked.size == 1) picked[0].name else "${picked.size} files",
            if (busy) "Preparing…" else picked.takeIf { it.isNotEmpty() }?.sumOf { it.size }?.let { Formatter.formatShortFileSize(context, it) }
        ) { Button(onClick = { give(picked) }, enabled = picked.isNotEmpty() && !busy) { Text("Use") } }
    }
}

@Composable
private fun details(d: Doc): String = listOfNotNull(
    if (d.pages == 1) "1 page" else if (d.pages > 1) "${d.pages} pages" else null, Formatter.formatShortFileSize(LocalContext.current, d.size)
).joinToString(" · ")

@Composable
private fun DocTile(d: Doc, pictures: DocPictures, chosen: Boolean, several: Boolean, onTap: () -> Unit, onLarge: () -> Unit) {
    val picture by produceState<Bitmap?>(null, d.id, d.changed) { value = if (d.lock == null) pictures.of(d) else null }
    val shape = RoundedCornerShape(16.dp)
    Surface(
        shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .border(if (chosen) 2.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .clip(shape)
            .then(if (several) Modifier.toggleable(chosen, role = Role.Checkbox) { onTap() } else Modifier.selectable(chosen, role = Role.RadioButton, onClick = onTap))
    ) {
        Column {
            Box {
                TilePicture {
                    val p = picture
                    if (p != null) Image(p.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(8.dp))
                    else Icon(if (d.lock != null) Icons.Outlined.Lock else d.kind.icon(), contentDescription = if (d.lock != null) "Locked" else null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
                }
                if (chosen) Icon(
                    Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(MaterialTheme.colorScheme.surface, CircleShape)
                )
                IconButton(onClick = onLarge, modifier = Modifier.align(Alignment.TopEnd)) {
                    Box(Modifier.size(32.dp).background(MaterialTheme.colorScheme.surface, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.ZoomOutMap, contentDescription = "Look at ${d.name}", modifier = Modifier.size(18.dp))
                    }
                }
            }
            PickText(d.name, listOf(d.kind.label, details(d)).joinToString(" · "))
        }
    }
}

@Composable
private fun TilePicture(content: @Composable () -> Unit) =
    Box(Modifier.fillMaxWidth().height(140.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) { content() }

@Composable
private fun PickText(name: String, about: String) = Column(Modifier.padding(12.dp)) {
    Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** A document to look at before it is chosen: its pages or the picture; other files only by name. */
@Composable
private fun LargeDoc(d: Doc, library: Library, modifier: Modifier) {
    if (d.kind != Kind.PDF && d.kind != Kind.PICTURE) {
        Box(modifier.fillMaxWidth()) { EmptyState(d.kind.icon(), d.fileName, "This kind of file can't be shown here.", Modifier.fillMaxWidth()) }
        return
    }
    val pager = rememberPagerState { d.pages.coerceAtLeast(1) }
    HorizontalPager(pager, modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) { page ->
        // Null while it is drawn; a failure says so.
        val drawn by produceState<Result<Bitmap>?>(null, d.id, page) { value = drawing.withLock { withContext(Dispatchers.IO) { runCatching { draw(d, library, page, WHOLE) } } } }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val p = drawn
            when {
                p == null -> CircularProgressIndicator()
                p.isFailure -> Text("This page can't be shown.")
                else -> {
                    val zoom = rememberZoom()
                    // Fitted, a finger turns the page; enlarged, it moves the page.
                    ZoomPicture(p.getOrThrow().asImageBitmap(), "Page ${page + 1} of ${d.pages.coerceAtLeast(1)}", Modifier.padding(8.dp), zoom, canMove = zoom.level > 1f)
                }
            }
            if (d.pages > 1) Text(
                "${page + 1} of ${d.pages}", color = Color.White, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}

private const val WHOLE = 1600
private const val TILE = 360

/** One picture at a time: hundreds of tiles must not open hundreds of PDFs. */
private val drawing = Mutex()

/** Blocking. OutOfMemoryError is only a picture that isn't there. */
private fun draw(d: Doc, library: Library, page: Int, edge: Int): Bitmap = try {
    val file = library.fileOf(d)
    if (d.kind == Kind.PDF) PdfPictures.use(file) { it.fit(page, edge) } else checkNotNull(ScanImaging.decodeUpright(file, edge))
} catch (e: OutOfMemoryError) {
    error("too big")
}

/** Small pictures of documents, made when they are first seen. */
private class DocPictures(private val library: Library) {

    private val made = object : LruCache<String, Bitmap>(16 shl 20) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    suspend fun of(d: Doc): Bitmap? {
        if (d.kind != Kind.PDF && d.kind != Kind.PICTURE) return null
        val key = "${d.id} ${d.changed}"
        return made.get(key) ?: drawing.withLock {
            withContext(Dispatchers.IO) {
                // My files keeps one beside the document once it has been shown there.
                val kept = File(library.side(d), "thumb.jpg").takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
                runCatching { kept ?: draw(d, library, 0, TILE) }.getOrNull()
            }
        }?.also { made.put(key, it) }
    }
}
