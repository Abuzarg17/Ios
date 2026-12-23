package app.printjet.word

import android.annotation.SuppressLint
import android.content.Context
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.print.PdfFromAdapter
import android.util.Log
import android.view.ContextThemeWrapper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import app.printjet.PdfAttributes
import app.printjet.finishing
import app.printjet.office.DocReader
import app.printjet.office.OleFile
import app.printjet.office.RtfReader
import app.printjet.office.TextPages
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What a conversion made, besides the PDF. */
data class WordResult(
    val page: PageSetup,
    /** Things the person should know (pictures left out and the like). */
    val notes: List<String>,
    /** The document numbers its own pages, so PrintJet doesn't offer to. */
    val hasPageNumbers: Boolean
)

/**
 * Word to PDF on the phone, with nothing sent anywhere. [DocxHtml] turns the document into HTML
 * that describes its pages; Android's WebView (Chromium) lays that out on the document's own
 * paper and margins and writes the PDF through its print adapter, the same engine Chrome prints
 * with. Fonts come from the app (metric-compatible stand-ins for Word's), pictures from the file;
 * the page can load nothing else, and its scripts can't run.
 */
object WordToPdf {

    /** A web page saved as .doc bigger than this isn't read (it is held whole as text). */
    private const val MAX_HTML = 16L * 1024 * 1024

    /**
     * Converts [source] (of [kind], from [WordFile.sniff]) to [out]. [host] gets the WebView to
     * attach off screen while it works (a WebView lays out and loads pictures only when attached),
     * then null. [onStep] is told what it is doing, in words for the screen. Runs on the main thread where it must; call from the main thread.
     */
    suspend fun convert(context: Context, source: File, kind: WordFile.Kind, out: File, options: WordOptions, onStep: (String) -> Unit = {}, host: (WebView?) -> Unit): WordResult {
        WordFile.refusal(kind)?.let { throw WordException(it) }
        val steps = Steps(onStep)
        steps.start("Reading the Word file")
        // Opened to the end even if the job is cancelled meanwhile, so it is always closed below.
        val pkg = if (kind == WordFile.Kind.DOCX) finishing(Dispatchers.IO, { p: DocxPackage -> p.close() }) {
            runCatching { DocxPackage(source) }.getOrElse { throw WordException(DAMAGED) }
        } else null
        try {
            val job = currentCoroutineContext()[Job]
            val going = { job?.ensureActive() ?: Unit }
            val doc = withContext(Dispatchers.Default) {
                try {
                    when {
                        pkg != null -> DocxHtml(pkg, options, going).convert()
                        kind == WordFile.Kind.DOC -> DocReader(OleFile(source), options.fallbackPage, options.pageNumbers, going).read()
                        kind == WordFile.Kind.RTF -> RtfReader(source, options.fallbackPage, options.pageNumbers, going).read()
                        source.length() > MAX_HTML -> throw WordException(TOO_BIG)
                        else -> htmlDocument(TextPages.web(source), options.fallbackPage)
                    }
                } catch (e: WordException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    throw WordException(TOO_BIG)
                } catch (e: StackOverflowError) {
                    throw WordException(DAMAGED)
                } catch (e: RuntimeException) {
                    android.util.Log.w("PrintJet", "Word file", e)
                    throw WordException(DAMAGED)
                }
            }
            steps.done("read ${source.length() / 1024} KB into ${doc.html.length / 1024} KB of HTML, ${doc.media.size} pictures")
            render(context, doc, out, pkg, onStep, host)
            return WordResult(doc.page, doc.notes, doc.hasPageNumbers)
        } finally {
            // Under the package's lock: the WebView may still be reading a picture from it.
            pkg?.let { p -> withContext(Dispatchers.IO + NonCancellable) { runCatching { synchronized(p) { p.close() } } } }
        }
    }

    private const val DAMAGED = "This Word file is damaged or incomplete, so PrintJet can't read it."

    private const val TOO_BIG = "This Word file is too big to convert on this phone."

    /** While Android updates its WebView there is none; on some phones it is switched off. */
    internal const val NO_WEB = "This needs Android System WebView, which is switched off or just being updated on this phone. Try again in a minute."

    /** Stops [work] with a sentence when the web engine's own process has [gone]. */
    internal suspend fun <T> whileItLives(gone: CompletableDeferred<Unit>, work: suspend () -> T): T = coroutineScope {
        val watch = async {
            gone.await()
            throw WordException("This phone ran out of memory while making the PDF. Close other apps and try again.")
        }
        work().also { watch.cancel() }
    }

    /** How long each step may take before PrintJet stops waiting and says so. */
    private const val LOAD_LIMIT = 15_000L
    private const val LAYOUT_LIMIT = 20_000L
    private const val WRITE_LIMIT = 45_000L

    /** Logs how long each step took (never anything from the document), to find a slow one. */
    private class Steps(private val show: (String) -> Unit) {
        private var last = SystemClock.elapsedRealtime()

        fun start(step: String) = show(step)

        fun done(step: String) {
            val now = SystemClock.elapsedRealtime()
            Log.i("PrintJet", "word: $step, ${now - last} ms")
            last = now
        }
    }

    private class Load {
        @Volatile var finished = false
        @Volatile var error: String? = null
        /** Android ended the web engine's process, most likely for want of memory. */
        val gone = CompletableDeferred<Unit>()
    }

    /** Lays [doc] out and writes it to [out]; its pictures are in [pkg]. Call from the main thread. */
    @SuppressLint("SetJavaScriptEnabled")
    internal suspend fun render(context: Context, doc: WordHtml, out: File, pkg: DocxPackage? = null, onStep: (String) -> Unit = {}, host: (WebView?) -> Unit) {
        val layoutJs = withContext(Dispatchers.IO) { context.assets.open("word/layout.js").use { String(it.readBytes(), Charsets.UTF_8) } }
        val steps = Steps(onStep)
        // Light colours whatever PrintJet's or the phone's theme: a WebView answers
        // prefers-color-scheme from its context's theme.
        val web = runCatching { WebView(ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)) }.getOrElse { throw WordException(NO_WEB) }
        val load = Load()
        val page = LocalPage(context, doc, pkg)
        web.settings.apply {
            // Only for PrintJet's own layout pass (evaluateJavascript); the page's
            // Content-Security-Policy stops any script in the document from running.
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            loadsImagesAutomatically = true
            blockNetworkImage = false
            textZoom = 100
            layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
            setSupportZoom(false)
        }
        web.webViewClient = object : WebViewClient() {
            // Every request is answered here, so the page reaches nothing outside the document.
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse = page.answer(request?.url)

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

            override fun onPageFinished(view: WebView?, url: String?) {
                load.finished = true
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                if (request?.isForMainFrame == true) load.error = "The document couldn't be laid out (${error?.description ?: "no page"})."
            }

            // Without this, Android would end PrintJet with it.
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                load.gone.complete(Unit)
                return true
            }
        }
        val signal = CancellationSignal()
        // For the messages below: which web engine this phone has.
        val engine = "WebView ${WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"}"
        try {
            whileItLives(load.gone) {
                steps.start("Opening the pages")
                host(web)
                web.loadUrl(LocalPage.ADDRESS)
                withTimeoutOrNull(LOAD_LIMIT) {
                    while (!load.finished && load.error == null) delay(50)
                } ?: throw WordException("Android's web engine didn't open the pages ($engine).")
                load.error?.let { throw WordException(it) }
                steps.done("page loaded ($engine, attached ${web.isAttachedToWindow}, ${web.width}x${web.height})")

                // Tab stops and stretched letters, once the fonts and pictures are in.
                steps.start("Laying out the pages")
                var state: String? = null
                // The script gives up on fonts and pictures by itself after 15 s.
                withTimeoutOrNull(LAYOUT_LIMIT) {
                    web.js(layoutJs)
                    while (true) {
                        state = web.js("typeof window.__pjLayout === 'string' ? window.__pjLayout : ''")?.trim('"')
                        if (state != null && state != "running" && state != "") break
                        delay(100)
                    }
                }
                if (state?.startsWith("error") == true) Log.w("PrintJet", "word layout: $state")

                steps.done("laid out ($state)")
                // Null: not one answer came back from the page, so it couldn't print either.
                if (state == null) throw WordException("Android's web engine stopped answering while laying out the pages ($engine).")
                steps.start("Writing the PDF")
                write(web, doc.page, out, signal)
                steps.done("PDF written, ${out.length() / 1024} KB")
                val head = out.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
                if (out.length() < 100 || String(head, Charsets.US_ASCII) != "%PDF") throw WordException("The PDF came out empty.")
            }
        } finally {
            signal.cancel()
            host(null)
            runCatching {
                web.stopLoading()
                (web.parent as? android.view.ViewGroup)?.removeView(web)
                web.destroy()
            }
        }
    }

    /** Prints the laid-out document on its own paper; its margins are in the HTML (see [PdfAttributes]). */
    private suspend fun write(web: WebView, page: PageSetup, out: File, signal: CancellationSignal) {
        val attributes = PdfAttributes.word(page)
        val pfd = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
        // Chromium writes the PDF from a thread of its own, so the file stays open until it says it
        // has finished, failed or stopped, even after a timeout here: closed earlier, a late write
        // could land in whatever file is given the same number next.
        val closed = AtomicBoolean(false)
        fun release() {
            if (closed.compareAndSet(false, true)) runCatching { pfd.close() }
        }
        var started = false
        try {
            val adapter = web.createPrintDocumentAdapter("Document")
            val problem = try {
                withTimeoutOrNull(WRITE_LIMIT) {
                    suspendCancellableCoroutine { c ->
                        c.invokeOnCancellation { signal.cancel() }
                        PdfFromAdapter.write(adapter, attributes, pfd, signal) { err ->
                            release()
                            if (c.isActive) c.resume(err ?: "")
                        }
                        started = true
                    }
                } ?: "Android's web engine didn't answer (WebView ${WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"})"
            } catch (e: LinkageError) {
                Log.w("PrintJet", "print adapter not reachable", e)
                "this phone's web engine doesn't let apps make PDFs"
            }
            if (problem.isNotEmpty()) throw WordException("The document couldn't be turned into a PDF: $problem.")
        } finally {
            if (!started) release()
        }
    }

    private suspend fun WebView.js(script: String): String? = suspendCancellableCoroutine { c ->
        runCatching { evaluateJavascript(script) { if (c.isActive) c.resume(it) } }
            .onFailure { if (c.isActive) c.resume(null) }
    }

    /** A picture's type from its first bytes (Word files don't always name it right), else its name. */
    internal fun imageType(b: ByteArray, name: String): String {
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> "image/png"
            at(0) == 0xFF && at(1) == 0xD8 -> "image/jpeg"
            at(0) == 'G'.code && at(1) == 'I'.code && at(2) == 'F'.code -> "image/gif"
            at(0) == 'B'.code && at(1) == 'M'.code -> "image/bmp"
            at(0) == 'R'.code && at(1) == 'I'.code && at(8) == 'W'.code && at(9) == 'E'.code -> "image/webp"
            name.endsWith(".svg", ignoreCase = true) -> "image/svg+xml"
            else -> "application/octet-stream"
        }
    }

    /**
     * A web page saved with a .doc name: its text and tables, cleaned of anything that could run
     * or load, on [page] with Word's default margins.
     */
    internal fun htmlDocument(raw: String, page: PageSetup): WordHtml {
        val noHead = raw.replace(Regex("(?is)<head\\b.*?</head\\s*>"), "")
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(raw)?.groupValues?.get(1)?.replace(Regex("<[^>]*>"), "")?.trim()?.takeIf { it.isNotEmpty() }
        val body = HtmlSanitizer.clean(noHead).replace(Regex("(?i)<img\\b[^>]*>"), "")
        return WordHtml(HtmlPdf.document(body, page), page, title, emptyMap(), emptySet(), emptyList(), false)
    }
}
