package app.printjet.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printjet.ai.AskModel
import app.printjet.ai.Attached
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.fit
import app.printjet.scan.ScanImaging
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Pictures of the pages of a chat's document, one at a time. */
internal class AskPages(private val doc: Attached) {
    private val lock = Mutex()
    private var pdf: PdfPages? = null
    private var closed = false

    /** Null if the page can't be drawn. */
    suspend fun picture(page: Int, edge: Int): Bitmap? = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                when {
                    closed -> null
                    doc.isPdf -> (pdf ?: PdfPictures.open(doc.files.single().file).also { pdf = it }).fit(page, edge)
                    else -> ScanImaging.decodeUpright(doc.files[page].file, edge)
                }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }

    /** Waits for a page that is still being drawn. */
    fun close() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            lock.withLock {
                closed = true
                runCatching { pdf?.close() }
                pdf = null
            }
        }
    }
}

@Composable
internal fun rememberAskPages(doc: Attached): AskPages {
    val pages = remember(doc) { AskPages(doc) }
    DisposableEffect(pages) { onDispose(pages::close) }
    return pages
}

@Composable
internal fun DocPage(pages: AskPages, page: Int, edge: Int, description: String?, modifier: Modifier = Modifier) {
    val picture by produceState<ImageBitmap?>(null, pages, page, edge) { value = pages.picture(page, edge)?.asImageBitmap() }
    val shape = picture?.let { it.width.toFloat() / it.height } ?: (595f / 842f)
    // TalkBack knows the page before it is drawn.
    val named = if (description == null) Modifier else Modifier.semantics { contentDescription = description; role = Role.Image }
    Box(modifier.aspectRatio(shape).background(Color.White).then(named)) {
        picture?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
    }
}

internal fun describe(d: Attached): String = d.part?.replaceFirstChar { it.uppercase() } ?: when {
    d.isText -> "Text"
    d.pages == 1 -> "1 page"
    else -> "${d.pages} pages"
}

/** The document of the chat: its pages, which two fingers enlarge, or a Word file as it is laid out. The chat stays as it is behind it. */
@Composable
internal fun AskDocument(model: AskModel, doc: Attached, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val office = remember(doc) { model.original(doc) }
    ToolScaffold(doc.name, onBack) {
        if (office != null) OfficeView(office, Modifier.weight(1f)) else AskStrip(doc, Modifier.weight(1f))
    }
}

@Composable
private fun AskStrip(doc: Attached, modifier: Modifier) {
    val opened by produceState<Result<DocPages>?>(null, doc) {
        val pages = withContext(Dispatchers.IO) { runCatching { DocPages(if (doc.isPdf) PdfPictures.open(doc.files.single().file) else PicturePages(doc.files.map { it.file })) } }
        value = pages
        awaitDispose { pages.getOrNull()?.close() }
    }
    val list = rememberLazyListState()
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        opened?.fold(
            { DocStripView(it, list, null, onPage = {}, onTap = {}, onMarks = {}, onLongPress = { _, _, _ -> }, tapLabel = null) },
            { Text("The pages can't be shown. Its text may help.", Modifier.padding(16.dp)) }
        ) ?: CircularProgressIndicator()
    }
}

/** Several picture files as the pages of one document. */
private class PicturePages(files: List<File>) : PdfPages {
    private val pages = files.map { f -> PicturePage { f } }
    override val count get() = pages.size
    override fun size(page: Int) = pages[page].size(0)
    override fun draw(page: Int, scale: Float) = pages[page].draw(0, scale)
    override fun part(page: Int, scale: Float, left: Int, top: Int, width: Int, height: Int) = pages[page].part(0, scale, left, top, width, height)
    override fun close() = pages.forEach { it.close() }
}

/** The text of the chat's document, read on the phone: to look at and to copy. */
@Composable
internal fun AskText(model: AskModel, doc: Attached, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val read by model.text.collectAsState()
    DisposableEffect(doc) {
        model.readText(doc)
        onDispose(model::stopReading)
    }
    ToolScaffold("Text of ${doc.name}", onBack, busy = read.text == null && read.problem == null, actions = {
        IconButton(onClick = { read.text?.let { copyText(context, it)?.let(model::say) } }, enabled = read.text != null) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy all")
        }
    }) {
        val message by model.message.collectAsState()
        val lines = remember(read.text) { read.text?.lines()?.filter { it.isNotBlank() }.orEmpty() }
        SelectionContainer(Modifier.weight(1f).centredColumn()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                message?.let { m -> item { MessageCard(m) { model.say(null) } } }
                if (read.text == null) item { Text(read.problem ?: reading(read.done, read.of), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(lines) { Text(it, style = MaterialTheme.typography.bodyLarge.asWritten) }
            }
        }
    }
}

internal fun reading(done: Int, of: Int) = if (of > 1) "Reading the text: page ${done + 1} of $of".takeIf { done < of } ?: "Reading the text…" else "Reading the text…"
