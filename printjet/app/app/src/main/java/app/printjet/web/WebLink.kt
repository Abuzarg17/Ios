package app.printjet.web

import java.net.URI

/** Turning what the user typed, pasted or shared into a web address. Pure Kotlin. */
object WebLink {

    private val domain = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+(:\\d+)?([/?#].*)?$", RegexOption.IGNORE_CASE)

    /**
     * "example.com/a" -> "https://example.com/a"; http(s) addresses as they are. Null for other
     * schemes (mailto:, file:, javascript:, intent:) and for text that isn't an address.
     */
    fun normalize(text: String): String? {
        val t = text.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return null
        val withScheme = when {
            t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true) -> t
            t.contains("://") || t.substringBefore('/').contains('@') -> return null
            t.lowercase().startsWith("localhost") || isIp(t.substringBefore('/').substringBefore(':')) -> "http://$t"
            domain.matches(t) -> "https://$t"
            else -> return null
        }
        // URI is strict about characters such as | and { that browsers accept in a path, so
        // only the part up to the path has to parse.
        val uri = runCatching { URI(origin(withScheme)) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return withScheme
    }

    private fun origin(url: String) = url.substringBefore('#').substringBefore('?').let { u ->
        val slash = u.indexOf('/', u.indexOf("://") + 3)
        if (slash < 0) u else u.substring(0, slash)
    }

    /** "https://www.bbc.co.uk/news" -> "bbc.co.uk"; null if [url] is not an address. */
    fun host(url: String): String? =
        runCatching { URI(origin(url)).host?.removePrefix("www.") }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun isIp(h: String) = h.split('.').let { p -> p.size == 4 && p.all { it.toIntOrNull() in 0..255 } }

    /**
     * The link when shared text is just a link (what Chrome and most apps share), so it can
     * be printed as the web page; null when it is a note or message with other words in it.
     */
    fun sharedLink(text: String): String? {
        val t = text.trim()
        if (!(t.startsWith("http://", true) || t.startsWith("https://", true))) return null
        return normalize(t)
    }

    /** A file name for the PDF from the page title: "Some page.pdf". */
    fun fileTitle(title: String?, url: String): String {
        val base = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: host(url)
            ?: "Web page"
        return base.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(60).ifEmpty { "Web page" }
    }
}
