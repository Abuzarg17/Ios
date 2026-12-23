package app.printjet

import app.printjet.web.WebLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebLinkTest {

    @Test
    fun typedAddressesGetAScheme() {
        assertEquals("https://example.com", WebLink.normalize("example.com"))
        assertEquals("https://en.wikipedia.org/wiki/Printer_(computing)", WebLink.normalize("  en.wikipedia.org/wiki/Printer_(computing) "))
        assertEquals("https://shop.example.co.uk:8443/a?b=c#d", WebLink.normalize("shop.example.co.uk:8443/a?b=c#d"))
        assertEquals("http://192.168.1.20/status", WebLink.normalize("192.168.1.20/status"))
        assertEquals("http://localhost:8080", WebLink.normalize("localhost:8080"))
        assertEquals("http://example.com/x", WebLink.normalize("http://example.com/x"))
        assertEquals("HTTPS://Example.com", WebLink.normalize("HTTPS://Example.com"))
    }

    @Test
    fun pathsBrowsersAcceptAreKept() {
        // java.net.URI refuses | and { in a path; browsers send them anyway.
        assertEquals("https://example.com/a|b{c}", WebLink.normalize("https://example.com/a|b{c}"))
        assertEquals("https://de.wikipedia.org/wiki/Drucker_(Gerät)", WebLink.normalize("de.wikipedia.org/wiki/Drucker_(Gerät)"))
    }

    @Test
    fun otherSchemesAndTextAreRefused() {
        for (bad in listOf(
            "", "   ", "hello", "two words.com", "mailto:someone@example.com", "someone@example.com",
            "file:///sdcard/a.pdf", "javascript:alert(1)", "intent://scan/#Intent;scheme=zxing;end",
            "ftp://example.com/a", "content://media/external/1", "https://", "http:///path", "example", ".com", "a..b"
        )) {
            assertNull(bad, WebLink.normalize(bad))
        }
    }

    @Test
    fun onlyALoneLinkCountsAsASharedLink() {
        assertEquals("https://example.com/story", WebLink.sharedLink("https://example.com/story"))
        assertEquals("https://example.com/story", WebLink.sharedLink("\n https://example.com/story \n"))
        // A note with a link in it stays a note: it is printed as text.
        assertNull(WebLink.sharedLink("Look at this https://example.com/story"))
        assertNull(WebLink.sharedLink("https://example.com/story\nGreat read"))
        // Bare domains are fine to type but not what apps share as a link.
        assertNull(WebLink.sharedLink("example.com"))
        assertNull(WebLink.sharedLink("Shopping list: milk, eggs"))
    }

    @Test
    fun fileTitlesAreSafeNames() {
        assertEquals("Printer (computing) - Wikipedia", WebLink.fileTitle("Printer (computing) - Wikipedia", "https://en.wikipedia.org/x"))
        assertEquals("a b c d", WebLink.fileTitle("a/b:c\n\td", "https://example.com"))
        assertEquals("bbc.co.uk", WebLink.fileTitle("  ", "https://www.bbc.co.uk/news"))
        assertEquals("bbc.co.uk", WebLink.fileTitle(null, "https://www.bbc.co.uk/news|x"))
        assertEquals("Web page", WebLink.fileTitle("///", "not a url"))
        assertEquals(60, WebLink.fileTitle("x".repeat(200), "https://example.com").length)
        assertEquals("example.com", WebLink.host("https://example.com:8443/a?b#c"))
        assertNull(WebLink.host("nothing"))
    }
}
