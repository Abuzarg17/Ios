package app.printjet.web

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.net.http.SslError
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PdfFromAdapter
import android.print.PrintAttributes
import android.util.Log
import android.view.ContextThemeWrapper
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.printjet.PdfAttributes
import app.printjet.Paper
import app.printjet.ToolModel
import app.printjet.ui.Shortcut
import app.printjet.word.WordToPdf
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Web page options, remembered between runs. */
data class WebOptions(val simplify: Boolean = false, val images: Boolean = true, val paper: Paper = Paper.A4)

/** Where a web page render is. */
sealed class WebState {
    data object Idle : WebState()
    data class Working(val stage: String, val progress: Int) : WebState()
    data class Failed(val message: String) : WebState()
}

/**
 * Web page → PDF: the page is loaded in a WebView kept off screen (the screen holds it in a
 * view pushed outside the window, so WebKit runs scripts and loads pictures as for a visible
 * page), optionally simplified (reader-style) and stripped of pictures, then laid out by
 * WebView's own print adapter on the chosen paper, with 0.5 in margins and the site's print CSS.
 * The PDF opens in the normal preview and print flow.
 */
class WebPageModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app), ToolModel {

    override fun open(files: List<Uri>, shortcut: Shortcut?) {}

    /** Leaving the screen stops its page loading. */
    override fun close() = stop()


    private val prefs = app.getSharedPreferences("printjet-web", Context.MODE_PRIVATE)

    // Compose state, not a StateFlow: a text field's value must change in the same frame as the
    // typing, or the field shows a stale value and the keyboard loses letters and the cursor.
    // Kept in the saved state too, so the address survives Android closing PrintJet.
    private val _address = mutableStateOf(saved.get<String>(KEY_ADDRESS).orEmpty())

    /** What is in the address field. */
    var address: String
        get() = _address.value
        set(value) {
            _address.value = value
            saved[KEY_ADDRESS] = value
        }

    private val _options = MutableStateFlow(
        WebOptions(
            simplify = prefs.getBoolean("simplify", false),
            images = prefs.getBoolean("images", true),
            paper = Paper.entries.firstOrNull { it.name == prefs.getString("paper", null) }
                ?: Paper.defaultFor(java.util.Locale.getDefault().country)
        )
    )
    val options: StateFlow<WebOptions> = _options

    private val _state = MutableStateFlow<WebState>(WebState.Idle)
    val state: StateFlow<WebState> = _state

    /** The WebView while a page is being rendered; the screen attaches it off screen. */
    private val _view = MutableStateFlow<WebView?>(null)
    val view: StateFlow<WebView?> = _view

    private var job: Job? = null
    private var cancel: CancellationSignal? = null

    fun update(o: WebOptions) {
        _options.value = o
        prefs.edit().putBoolean("simplify", o.simplify).putBoolean("images", o.images).putString("paper", o.paper.name).apply()
    }

    fun clearError() {
        if (_state.value is WebState.Failed) _state.value = WebState.Idle
    }

    /** Loads the page at [address] and makes the PDF; [onDone] gets it (on the main thread). */
    fun render(onDone: (File) -> Unit) {
        val url = WebLink.normalize(address) ?: run {
            _state.value = WebState.Failed("That doesn't look like a web address. Try something like example.com/page.")
            return
        }
        address = url
        if (job?.isActive == true) return
        val o = _options.value
        job = viewModelScope.launch {
            try {
                val pdf = make(url, o)
                _state.value = WebState.Idle
                onDone(pdf)
            } catch (e: CancellationException) {
                _state.value = WebState.Idle
                throw e
            } catch (e: Exception) {
                Log.w("PrintJet", "web page failed", e)
                _state.value = WebState.Failed(e.message ?: "The page couldn't be printed.")
            } finally {
                _view.value?.let { release(it) }
                _view.value = null
                cancel = null
            }
        }
    }

    /** Stops loading. */
    fun stop() {
        cancel?.cancel()
        job?.cancel()
    }

    override fun onCleared() {
        stop()
        _view.value?.let { release(it) }
        _view.value = null
    }

    /** WebView wants to be out of the view tree before it is destroyed. */
    private fun release(w: WebView) {
        runCatching {
            w.stopLoading()
            (w.parent as? android.view.ViewGroup)?.removeView(w)
            w.destroy()
        }
    }

    // ---- the render ----

    private class Load {
        var finished = false
        var progress = 0
        var error: String? = null
        var pdfLink: String? = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun make(url: String, o: WebOptions): File {
        val app = getApplication<Application>()
        _state.value = WebState.Working("Loading the page", 0)
        // Lets the fallback below draw the whole page, not just what would be on screen.
        runCatching { WebView.enableSlowWholeDocumentDraw() }
        // Printed in the page's light colours, as on paper, also when PrintJet or the phone is in
        // dark theme: a WebView answers prefers-color-scheme from its context's theme.
        val web = runCatching { WebView(ContextThemeWrapper(app, android.R.style.Theme_Material_Light_NoActionBar)) }.getOrElse { error(WordToPdf.NO_WEB) }
        val load = Load()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = o.images
            blockNetworkImage = !o.images
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                load.progress = newProgress
                if (_state.value is WebState.Working) _state.value = WebState.Working("Loading the page", newProgress)
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase()
                // Links to other apps (intent:, market:, mailto:…) are not followed.
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                load.finished = false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                load.finished = true
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) load.error = "The page didn't load: ${error?.description ?: "no connection"}."
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                val code = errorResponse?.statusCode ?: return
                if (request?.isForMainFrame == true && code >= 400) load.error = "The site answered with an error (HTTP $code)."
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.cancel()
                load.error = "The site's security certificate isn't valid, so PrintJet didn't open it."
            }
        }
        web.setDownloadListener { link, _, _, mime, _ ->
            if (mime?.contains("pdf", ignoreCase = true) == true || link.substringBefore('?').endsWith(".pdf", true)) load.pdfLink = link
            else load.error = "That link is a download, not a web page."
        }
        _view.value = web
        web.loadUrl(url)

        // Wait for the page: finished and quiet for a moment, an error, a PDF, or 30 s.
        var quiet = 0
        val ok = withTimeoutOrNull(30_000) {
            while (true) {
                if (load.error != null || load.pdfLink != null) break
                quiet = if (load.finished && load.progress >= 100) quiet + 1 else 0
                if (quiet >= 4) break
                delay(200)
            }
            true
        }
        load.error?.let { error(it) }
        load.pdfLink?.let { return downloadPdf(it) }
        if (ok == null && load.progress < 50) error("The page took too long to load.")

        _state.value = WebState.Working("Preparing the page", 100)
        if (o.images) {
            web.js(LOAD_IMAGES_JS)
            // Wait for the pictures (up to 5 s).
            withTimeoutOrNull(5_000) {
                while (web.js(IMAGES_DONE_JS) != "true") delay(250)
            }
        }
        if (o.simplify) web.js(SIMPLIFY_JS)
        if (!o.images) web.js(injectStyle(NO_IMAGES_CSS))
        delay(500)

        _state.value = WebState.Working("Laying out pages", 100)
        val title = WebLink.fileTitle(web.title, url)
        val dir = File(app.cacheDir, "web").apply { listFiles()?.forEach { it.delete() }; mkdirs() }
        val out = File(dir, "$title.pdf")
        try {
            writeWithAdapter(web, o.paper, out, title)
        } catch (e: LinkageError) {
            Log.w("PrintJet", "print adapter not reachable, drawing the page instead", e)
            drawPdf(web, o.paper, out)
        }
        if (out.length() < 100) error("The page came out empty.")
        return out
    }

    private suspend fun writeWithAdapter(web: WebView, paper: Paper, out: File, title: String) {
        val media = when (paper) {
            Paper.LETTER -> PrintAttributes.MediaSize.NA_LETTER
            Paper.LEGAL -> PrintAttributes.MediaSize.NA_LEGAL
            Paper.A5 -> PrintAttributes.MediaSize.ISO_A5
            else -> PrintAttributes.MediaSize.ISO_A4
        }
        val attributes = PdfAttributes.web(media)
        val signal = CancellationSignal().also { cancel = it }
        val pfd = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
        try {
            val adapter = web.createPrintDocumentAdapter(title)
            // "" when the PDF was written, else why not; null after a minute.
            val problem = withTimeoutOrNull(60_000) {
                suspendCancellableCoroutine { c ->
                    c.invokeOnCancellation { signal.cancel() }
                    PdfFromAdapter.write(adapter, attributes, pfd, signal) { err -> if (c.isActive) c.resume(err ?: "") }
                }
            } ?: "laying out the pages took too long"
            if (problem.isNotEmpty()) error("The page couldn't be laid out: $problem.")
        } finally {
            pfd.close()
        }
    }

    /** Fallback: draws the laid-out page onto PDF pages of the paper, slice by slice. */
    private fun drawPdf(web: WebView, paper: Paper, out: File) {
        val width = web.width.takeIf { it > 0 } ?: 1080
        val density = web.resources.displayMetrics.density
        val height = (web.contentHeight * density).toInt().coerceIn(1, 40_000)
        web.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY)
        )
        web.layout(0, 0, width, height)
        val margin = 36f
        val scale = (paper.widthPt - 2 * margin) / width
        val slice = ((paper.heightPt - 2 * margin) / scale).toInt()
        val doc = PdfDocument()
        try {
            var top = 0
            var n = 1
            while (top < height && n <= 200) {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(paper.widthPt, paper.heightPt, n).create())
                page.canvas.apply {
                    translate(margin, margin)
                    scale(scale, scale)
                    clipRect(0, 0, width, slice)
                    translate(0f, -top.toFloat())
                    web.draw(this)
                }
                doc.finishPage(page)
                top += slice
                n++
            }
            FileOutputStream(out).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    /** A link that turned out to be a PDF: printed as that PDF. */
    private suspend fun downloadPdf(link: String): File = withContext(Dispatchers.IO) {
        _state.value = WebState.Working("Downloading the PDF", 100)
        val dir = File(getApplication<Application>().cacheDir, "web").apply { listFiles()?.forEach { it.delete() }; mkdirs() }
        val name = WebLink.fileTitle(link.substringBefore('?').substringAfterLast('/').removeSuffix(".pdf").ifBlank { null }, link)
        val out = File(dir, "$name.pdf")
        if (WebLink.sharedLink(link) == null) error("That PDF can't be downloaded from here. Open it in your browser and share it to PrintJet.")
        val c = URL(link).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            if (c.responseCode !in 200..299) error("The PDF couldn't be downloaded (HTTP ${c.responseCode}).")
            c.inputStream.use { i ->
                FileOutputStream(out).use { o ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_PDF) error("That PDF is too big to print from a link (over 200 MB).")
                        o.write(buf, 0, n)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        val head = out.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
        if (String(head, Charsets.US_ASCII) != "%PDF") error("That link didn't give a PDF.")
        out
    }

    private suspend fun WebView.js(script: String): String? = suspendCancellableCoroutine { c ->
        runCatching { evaluateJavascript(script) { if (c.isActive) c.resume(it) } }
            .onFailure { if (c.isActive) c.resume(null) }
    }

    companion object {
        private const val KEY_ADDRESS = "address"
        private const val MAX_PDF = 200L * 1024 * 1024

        /** Lazy pictures load only when scrolled to, which never happens off screen: load them now. */
        private const val LOAD_IMAGES_JS = """
            (function() {
              Array.from(document.images).forEach(function(i) {
                i.loading = 'eager';
                var lazy = i.getAttribute('data-src') || i.getAttribute('data-lazy-src') || i.getAttribute('data-original');
                if (lazy && (!i.getAttribute('src') || i.getAttribute('src').indexOf('data:') === 0)) i.src = lazy;
                var set = i.getAttribute('data-srcset');
                if (set && !i.getAttribute('srcset')) i.srcset = set;
              });
              return true;
            })();
        """

        private const val IMAGES_DONE_JS = "Array.from(document.images).every(function(i) { return i.complete; })"

        private const val NO_IMAGES_CSS =
            "img, picture, video, audio, svg, canvas, iframe, embed, object, figure, [role=img] { display: none !important; } " +
                "* { background-image: none !important; }"

        private fun injectStyle(css: String): String {
            val quoted = css.replace("\\", "\\\\").replace("'", "\\'")
            return "(function(){var s=document.createElement('style');s.textContent='$quoted';(document.head||document.documentElement).appendChild(s);})(); true;"
        }

        /**
         * Reader-style, the same script as the iPhone app's: keeps the page's article (or main
         * part, or the block with the most paragraph text) and its heading, drops everything else
         * and the site's styles. Leaves the page alone when it finds no article.
         */
        private const val SIMPLIFY_JS = """
            (function() {
              function textOf(el) { var n = 0; el.querySelectorAll('p').forEach(function(p) { n += p.textContent.trim().length; }); return n; }
              var pick = null;
              var articles = Array.from(document.querySelectorAll('article'));
              articles.forEach(function(a) { if (!pick || textOf(a) > textOf(pick)) pick = a; });
              if (!pick || textOf(pick) < 300) pick = document.querySelector('main, [role=main], #content, .content, #main') || pick;
              if (!pick || textOf(pick) < 300) {
                var best = null, score = 0;
                document.querySelectorAll('div, section').forEach(function(el) {
                  var s = 0;
                  Array.from(el.children).forEach(function(c) { if (c.tagName === 'P') s += c.textContent.trim().length; });
                  if (s > score) { score = s; best = el; }
                });
                if (best && score >= 300) pick = best;
              }
              if (!pick || pick.textContent.trim().length < 200) return false;
              var clone = pick.cloneNode(true);
              clone.querySelectorAll('nav, aside, footer, form, script, style, noscript, iframe, button, input, select, textarea, dialog, [role=navigation], [role=complementary], [role=banner], [role=tablist], [role=toolbar], .noprint, .mw-editsection, .navbox, [aria-hidden=true], [hidden], .ad, .ads, .advert, .advertisement, .sponsored, .newsletter, .related, .share, .social, .comments').forEach(function(e) { e.remove(); });
              var heading = document.querySelector('h1');
              var title = (!clone.querySelector('h1') && heading) ? heading.cloneNode(true) : null;
              document.querySelectorAll('link[rel=stylesheet], style').forEach(function(e) { e.remove(); });
              document.body.removeAttribute('class');
              document.body.removeAttribute('style');
              document.body.innerHTML = '';
              if (title) document.body.appendChild(title);
              document.body.appendChild(clone);
              var s = document.createElement('style');
              s.textContent = 'body { font: 12pt/1.5 sans-serif; color: #000; background: #fff; margin: 0; padding: 0; } ' +
                '* { position: static !important; float: none !important; max-width: 100% !important; } ' +
                'h1 { font-size: 20pt; line-height: 1.25; } h2 { font-size: 15pt; } h3 { font-size: 13pt; } ' +
                'img, video, figure { max-width: 100% !important; height: auto !important; } ' +
                'a { color: #000; text-decoration: none; } pre, code { white-space: pre-wrap; font-size: 10pt; } ' +
                'table { border-collapse: collapse; } td, th { border: 0.5pt solid #999; padding: 3pt; }';
              document.head.appendChild(s);
              window.scrollTo(0, 0);
              return true;
            })();
        """
    }
}
