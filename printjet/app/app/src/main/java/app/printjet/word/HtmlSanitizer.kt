package app.printjet.word

/**
 * Makes HTML from a document safe to lay out: no scripts, frames, forms, embedded objects,
 * style sheets that would restyle the whole page, event handlers or javascript: links. The page
 * also forbids scripts and outside loads with its Content-Security-Policy; this is the second
 * guard.
 */
internal object HtmlSanitizer {
    private val dropWhole = Regex("(?is)<(script|style|iframe|frame|frameset|object|embed|applet|noscript|template|svg|math|form|textarea|select|button)\\b[^>]*>.*?</\\1\\s*>")
    private val dropTags = Regex("(?is)</?(script|style|iframe|frame|frameset|object|embed|applet|link|meta|base|form|input|button|textarea|select|option|noscript|template|html|head|body|title)\\b[^>]*>")
    private val events = Regex("(?i)\\s+on[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)")
    private val jsUrls = Regex("(?i)(href|src|action|formaction|xlink:href)\\s*=\\s*([\"']?)\\s*(javascript|vbscript|data:text/html)[^\"'>\\s]*\\2")
    private val comments = Regex("(?s)<!--.*?-->")
    private val conditional = Regex("(?is)<!\\[if[^\\]]*\\]>|<!\\[endif\\]>")

    /**
     * Cleans [html] again and again until nothing changes: removing one tag can join the pieces
     * around it into another ("<scr<script>ipt>"), which a single pass would leave behind. A
     * document still changing after [MAX_PASSES] is built to get through, so all of its markup
     * goes and only its text is kept.
     */
    fun clean(html: String): String {
        var s = html
        repeat(MAX_PASSES) {
            val next = pass(s)
            if (next == s) return s
            s = next
        }
        return DocxHtml.esc(s.replace(anyTag, ""))
    }

    private fun pass(html: String): String {
        var s = comments.replace(html, "")
        s = conditional.replace(s, "")
        s = dropWhole.replace(s, "")
        s = dropTags.replace(s, "")
        s = events.replace(s, "")
        s = jsUrls.replace(s, "$1=\"#\"")
        return s
    }

    private const val MAX_PASSES = 8
    private val anyTag = Regex("<[^>]*>")
}
