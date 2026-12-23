package app.printjet.word

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * Answers everything a WebView asks for while it shows [doc]: the page itself, PrintJet's fonts
 * and the pictures in the document's file. Whatever else a page asks for doesn't exist, so
 * nothing in it reaches the internet. [pkg] is the file when it is open anyway; otherwise it is
 * opened for each picture.
 */
internal class LocalPage(context: Context, private val doc: WordHtml, private val pkg: DocxPackage? = null) {

    private val app = context.applicationContext
    /** Made when it is asked for, on the WebView's thread. */
    private val html by lazy { doc.html.toByteArray(Charsets.UTF_8) }

    /** Called on the WebView's own threads. */
    fun answer(url: Uri?): WebResourceResponse {
        if (url == null || url.scheme != "https" || url.host != HOST) return notFound()
        val path = url.path.orEmpty()
        return when {
            path == "/doc.html" -> WebResourceResponse("text/html", "utf-8", runCatching { ByteArrayInputStream(html) }.getOrElse { return notFound() })
            path.startsWith("/f/") -> {
                val name = path.removePrefix("/f/")
                if (name !in doc.fonts) notFound()
                else runCatching { WebResourceResponse("font/ttf", null, app.assets.open("word-fonts/$name")) }.getOrElse { notFound() }
            }
            path in doc.pictures -> doc.pictures.getValue(path).let { WebResourceResponse(WordToPdf.imageType(it.head(), path), null, it.stream()) }
            path.startsWith("/m/") -> {
                val part = doc.media[path] ?: return notFound()
                // A damaged picture, one too big for memory or a package closed meanwhile is left
                // out: an exception here would crash PrintJet (WebView rethrows it).
                val bytes = runCatching { bytes(part) }.getOrNull() ?: return notFound()
                WebResourceResponse(WordToPdf.imageType(bytes, part), null, ByteArrayInputStream(bytes))
            }
            else -> notFound()
        }
    }

    private fun bytes(part: String): ByteArray? =
        if (pkg != null) synchronized(pkg) { pkg.bytes(part) } else doc.source?.let { f -> DocxPackage(f).use { it.bytes(part) } }

    private fun notFound() = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    companion object {
        const val HOST = "printjet.local"
        const val ADDRESS = "https://$HOST/doc.html"
    }
}
