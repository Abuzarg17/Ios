package app.printjet.ui

import android.content.Context
import android.content.Intent
import android.view.ContextThemeWrapper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.printjet.office.OfficeFile
import app.printjet.office.OfficePages
import app.printjet.office.OfficePart
import app.printjet.word.LocalPage
import app.printjet.word.WordException
import app.printjet.word.WordHtml
import app.printjet.word.WordToPdf
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A file that OfficeFile can read, to look at: a tab for each sheet, zoom, links open in the
 * browser. A Word file starts with its text fitted to the screen; [onPaper] shows it as wide as
 * its page instead. Leave that out and the view has a button of its own for it. [instead] stands
 * under the reason when the file can't be shown.
 */
@Composable
fun OfficeView(file: File, modifier: Modifier = Modifier, onPaper: Boolean? = null, instead: @Composable ColumnScope.() -> Unit = {}) {
    val context = LocalContext.current
    val read by produceState<Result<List<OfficePart>>?>(null, file, file.lastModified()) {
        value = null
        value = try {
            // Back on the main thread before the state changes, whatever the effect runs on.
            Result.success(withContext(Dispatchers.Main.immediate) { OfficeFile.read(context, file) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    // Why its page can't be shown after all.
    var gone by remember(read) { mutableStateOf<String?>(null) }
    val parts = read?.getOrNull()
    when {
        read == null -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        parts == null || gone != null -> Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            EmptyState(
                Icons.Outlined.ErrorOutline, "This file can't be opened",
                gone ?: read?.exceptionOrNull()?.message ?: "This file is damaged and can't be opened.",
                actions = instead
            )
        }
        else -> Parts(parts, onPaper, { gone = it }, modifier)
    }
}

@Composable
private fun Parts(parts: List<OfficePart>, onPaper: Boolean?, onGone: (why: String) -> Unit, modifier: Modifier) {
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    var paper by rememberSaveable { mutableStateOf(false) }
    val at = chosen.coerceIn(parts.indices)
    val part = parts[at]
    val isWord = part.shape == OfficePart.Shape.WORD
    val wide = isWord && (onPaper ?: paper)
    Column(modifier.fillMaxSize()) {
        // One sheet has a name, too.
        if (parts.size > 1 || part.hasTitle) ScrollableTabRow(at, edgePadding = 8.dp, containerColor = MaterialTheme.colorScheme.background) {
            parts.forEachIndexed { i, p ->
                Tab(i == at, { chosen = i }, text = { Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
        }
        if (isWord && onPaper == null) TextButton({ paper = !paper }, Modifier.align(Alignment.End).padding(horizontal = 8.dp)) {
            Icon(if (wide) Icons.Outlined.FitScreen else Icons.Outlined.Description, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
            Text(if (wide) "Fit to screen" else "View pages")
        }
        val room = Modifier.fillMaxWidth().weight(1f)
        key(part, wide) {
            // A long document takes a moment to be made ready, and may be too big for it.
            val page by produceState(part.page.takeIf { !wide }) {
                if (value == null) try {
                    value = withContext(Dispatchers.Main.immediate) { OfficeFile.page(part, onPaper = true) }
                } catch (e: WordException) {
                    onGone(OfficeWeb.TOO_BIG)
                }
            }
            when (val p = page) {
                null -> Box(room, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                else -> OfficeWeb.show(p, wide || part.shape == OfficePart.Shape.SLIDES, part.shape == OfficePart.Shape.TEXT || isWord && !wide, onGone, room)
            }
        }
        if (part.page.notes.isNotEmpty()) Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically
        ) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Text(part.page.notes.joinToString(" "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The WebView with the page. Tests put a stand-in here: there is no WebView in them. */
internal object OfficeWeb {

    const val TOO_BIG = "It is too big to show on this phone."

    /** [whole]: starts with all of the page's width on the screen; [text]: follows the phone's text size. */
    var show: @Composable (page: WordHtml, whole: Boolean, text: Boolean, onGone: (why: String) -> Unit, modifier: Modifier) -> Unit =
        { page, whole, text, onGone, modifier -> Web(page, whole, text, onGone, modifier) }

    private fun layout(context: Context) = context.assets.open("word/layout.js").use { it.readBytes().decodeToString() }

    @Composable
    private fun Web(page: WordHtml, whole: Boolean, text: Boolean, onGone: (why: String) -> Unit, modifier: Modifier) {
        val context = LocalContext.current
        val web = remember { runCatching { make(context, page, whole, text, onGone) }.getOrNull() }
        if (web != null) AndroidView(factory = { web }, onRelease = { it.destroy() }, modifier = modifier)
        else LaunchedEffect(Unit) { onGone(WordToPdf.NO_WEB) }
    }

    /** Throws when there is no WebView just now. */
    private fun make(context: Context, page: WordHtml, whole: Boolean, text: Boolean, onGone: (why: String) -> Unit): WebView {
        val local = LocalPage(context, page)
        // Documents are black on white, also when the phone is dark.
        return WebView(ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)).apply {
            settings.apply {
                // Only for PrintJet's own sizing of tabs (evaluateJavascript); the page's policy lets no script in a document run.
                javaScriptEnabled = page.needsLayout
                allowFileAccess = false
                allowContentAccess = false
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = whole
                if (!text) textZoom = 100
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (page.needsLayout) view?.evaluateJavascript("window.PrintJetScreen=true;window.PrintJetFitted=${!whole};" + layout(context), null)
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse = local.answer(request?.url)

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url ?: return true
                    // Only a tap opens a link, never the page by itself.
                    if (request.hasGesture() && OfficePages.opens(url.toString())) runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure { Toast.makeText(context, "No app on this phone opens this link", Toast.LENGTH_SHORT).show() }
                    return true
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    onGone(TOO_BIG)
                    return true
                }
            }
            loadUrl(LocalPage.ADDRESS)
        }
    }
}
