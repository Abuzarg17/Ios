package app.printjet.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.printjet.AppModel
import app.printjet.word.WordFile

/** What was dropped on PrintJet from another app. */
sealed class Dropped {
    /** Files (content URIs from My Files, Gallery, WhatsApp…); [mimeHint] when they share one type. */
    data class Files(val uris: List<Uri>, val mimeHint: String?) : Dropped()

    /** Text or a link, printed as a shared text or link is. */
    data class Text(val text: String) : Dropped()

    data object Empty : Dropped()
}

/** Which drags PrintJet takes, and what a drop holds. Kept apart from the UI to be unit-tested. */
object FileDrop {
    /** Whether a drag of [mimeTypes] holds something PrintJet can open: a picture, a PDF, a Word file or text. */
    fun accepts(mimeTypes: Collection<String>): Boolean = mimeTypes.any { accepted(it) }

    private fun accepted(mime: String): Boolean {
        val m = mime.lowercase().substringBefore(';').trim()
        return m.startsWith("image/") || m == "application/pdf" || m.startsWith("text/") ||
            m in WordFile.mimeTypes || m == "application/octet-stream"
    }

    /**
     * The drop's [items] (each one's URI and text) under the clip's [mimeTypes]: its files when
     * it has any, else its text and links.
     *
     * Only another app's `content://` files are taken. A `file://` URI would be read with
     * PrintJet's own access (its private scans and photos, or `/dev/zero`), and PrintJet's own
     * providers ([ours], by authority) hand out only what PrintJet shared: both are left out,
     * as are other schemes. A web address (`http`, `https`) opens as a link does.
     */
    fun read(mimeTypes: List<String>, items: List<Pair<Uri?, CharSequence?>>, ours: (String) -> Boolean): Dropped {
        val uris = items.mapNotNull { it.first }.filter { it.scheme.equals("content", ignoreCase = true) && it.authority?.let(ours) == false }
        if (uris.isNotEmpty()) {
            val hint = mimeTypes.distinct().singleOrNull()?.takeIf { accepted(it) && !it.startsWith("text/") }
            return Dropped.Files(uris, hint)
        }
        val links = items.mapNotNull { (uri, _) -> uri?.takeIf { it.scheme?.lowercase() in WEB }?.toString() }
        val text = (items.mapNotNull { it.second?.toString() } + links).filter { it.isNotBlank() }.distinct().joinToString("\n").trim()
        return if (text.isNotEmpty()) Dropped.Text(text) else Dropped.Empty
    }

    private val WEB = setOf("http", "https")

    /**
     * Whether [authority] is one of [packageName]'s own content providers (they all start with
     * it). Android drops a user id in front (`0@app.printjet.updates`) when it opens the file.
     */
    fun isOwn(authority: String, packageName: String): Boolean =
        provider(authority).split(';').any { it == packageName || it.startsWith("$packageName.") }

    /** [authority] without a user id in front, as Android looks the provider up. */
    fun provider(authority: String): String = authority.substringAfterLast('@')
}

/**
 * [content] taking files dragged from another app (split screen, pop-up window, DeX): while a
 * drag PrintJet can open is under way it shows "Drop to print", and a drop opens it as a new
 * document, as Share → PrintJet does ([AppModel.open]; a new document's settings apply). Read
 * access to a dropped content URI lasts until the file is copied into the cache. Only other
 * apps' content URIs are opened as files; a dropped web address opens as a link
 * ([FileDrop.read]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileDropArea(model: AppModel, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val activity = context.findActivity()
    var active by remember { mutableStateOf(false) }
    var over by remember { mutableStateOf(false) }
    val on by rememberUpdatedState(enabled)
    val target = remember(model, context) {
        object : DragAndDropTarget {
            override fun onStarted(event: DragAndDropEvent) { active = true }
            override fun onEntered(event: DragAndDropEvent) { over = true }
            override fun onExited(event: DragAndDropEvent) { over = false }
            override fun onEnded(event: DragAndDropEvent) {
                active = false
                over = false
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                active = false
                over = false
                val drag = event.toAndroidDragEvent()
                val clip = drag.clipData ?: return false
                val desc = clip.description
                val mimes = (0 until desc.mimeTypeCount).map { desc.getMimeType(it) }
                val items = (0 until clip.itemCount).map { i -> clip.getItemAt(i).let { it.uri to it.text } }
                val pm = context.packageManager
                val ours = { authority: String ->
                    FileDrop.isOwn(authority, context.packageName) ||
                        runCatching { pm.resolveContentProvider(FileDrop.provider(authority), 0)?.packageName == context.packageName }.getOrDefault(false)
                }
                return when (val dropped = FileDrop.read(mimes, items, ours)) {
                    is Dropped.Files -> {
                        // Another app's files: read access for as long as the drop lasts, asked for now.
                        val permissions = runCatching { activity?.requestDragAndDropPermissions(drag) }.getOrNull()
                        model.open(dropped.uris, dropped.mimeHint, afterCopy = { runCatching { permissions?.release() } })
                        true
                    }
                    is Dropped.Text -> model.openIntent(
                        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, dropped.text)
                    )
                    Dropped.Empty -> false
                }
            }
        }
    }
    // Only while enabled: a drop goes to the first target under the finger, taking it or not,
    // so Home must not catch drops meant for the print screen over it.
    val drop = if (enabled) Modifier.dragAndDropTarget(shouldStartDragAndDrop = { on && FileDrop.accepts(it.mimeTypes()) }, target = target) else Modifier
    Box(modifier.then(drop)) {
        content()
        if (active && enabled) DropHighlight(over, Modifier.matchParentSize())
    }
}

/** "Drop to print" over the area taking a drop; stronger while the file is over it. */
@Composable
fun DropHighlight(over: Boolean, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(24.dp)
    val c = MaterialTheme.colorScheme
    Box(
        modifier
            .padding(12.dp)
            .background(c.primaryContainer.copy(alpha = if (over) 0.95f else 0.8f), shape)
            .border(if (over) 3.dp else 2.dp, c.primary, shape)
            .semantics { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Outlined.Print, contentDescription = null, tint = c.onPrimaryContainer, modifier = Modifier.size(48.dp))
            Spacer(Modifier.height(12.dp))
            Text("Drop to print", style = MaterialTheme.typography.headlineSmall, color = c.onPrimaryContainer, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Text(
                "PDF, photos, Word files or text",
                style = MaterialTheme.typography.bodyMedium,
                color = c.onPrimaryContainer,
                textAlign = TextAlign.Center
            )
        }
    }
}
