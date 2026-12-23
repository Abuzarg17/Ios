package app.printjet.word

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSanitizerTest {
    @Test fun scriptsStylesAndHandlersGo() {
        val out = HtmlSanitizer.clean("<p onclick=\"x()\">Hi</p><script>alert(1)</script><style>body{display:none}</style><a href=\"javascript:x()\">l</a>")
        assertEquals("<p>Hi</p><a href=\"#\">l</a>", out)
    }

    @Test fun tagsRebuiltByRemovingOthersAreRemovedToo() {
        for (attack in listOf(
            "<scr<script>ipt>alert(1)</script>",
            "<scr<script></script>ipt>alert(1)</scr<script></script>ipt>",
            "<bas<base>e href=\"https://evil.example/\">",
            "<li<link>nk rel=\"preconnect\" href=\"https://evil.example\">",
            "<p o<!-- -->nclick=\"x()\">p</p>",
            "<if<iframe>rame src=\"https://evil.example\"></iframe>"
        )) {
            val out = HtmlSanitizer.clean(attack).lowercase()
            for (bad in listOf("<script", "<base", "<link", "<iframe", "onclick")) assertFalse("$attack -> $out", out.contains(bad))
        }
    }

    @Test fun plainDocumentsComeThroughUnchanged() {
        val html = "<h1>Title</h1><table><tr><td>1</td><td>2</td></tr></table><p>A &amp; B</p>"
        assertEquals(html, HtmlSanitizer.clean(html))
    }

    @Test fun aDocumentThatNeverSettlesKeepsOnlyItsText() {
        // Each pass peels one layer: deeper than the pass limit, everything that looks like markup goes.
        var s = "<script>x</script>"
        repeat(12) { s = "<scr" + s + "ipt>" }
        val out = HtmlSanitizer.clean(s + "<p>kept</p>")
        assertFalse(out, out.lowercase().contains("<script"))
        assertTrue(out, out.contains("kept"))
    }
}
