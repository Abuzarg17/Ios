package app.printjet.qr

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CodeLinksTest {

    private fun urls(text: String) = CodeLinks.find(text).map { it.url }

    @Test
    fun findsAddresses() {
        assertEquals(listOf("https://example.com/a?b=c#d"), urls("https://example.com/a?b=c#d"))
        assertEquals("small letters, or no browser takes it", listOf("https://EXAMPLE.COM/A"), urls("HTTPS://EXAMPLE.COM/A"))
        assertEquals("https:// is added", listOf("https://www.example.com/menu"), urls("www.example.com/menu"))
        assertEquals(listOf("https://example.com"), urls("example.com"))
        assertEquals(listOf("https://example.com/report.pdf"), urls("example.com/report.pdf"))
        assertEquals(listOf("ftp://example.com/x", "rtsp://example.com/live"), urls("ftp://example.com/x\nRTSP://example.com/live"))
        assertEquals(listOf("http://192.168.1.10:8080/"), urls("http://192.168.1.10:8080/"))
    }

    @Test
    fun severalInAText() {
        val text = "Menu: https://example.com/menu, book at\nexample.org (or http://example.net/b)."
        val links = CodeLinks.find(text)
        assertEquals(listOf("https://example.com/menu", "example.org", "http://example.net/b"), links.map { text.substring(it.start, it.end) })
        assertEquals(listOf("https://example.com/menu", "https://example.org", "http://example.net/b"), links.map { it.url })
    }

    @Test
    fun anAddressInBrackets() {
        assertEquals(listOf("https://example.com/form"), urls("the form (https://example.com/form), page 2"))
        assertEquals(listOf("https://example.com/Mercury_(planet)"), urls("Mercury (https://example.com/Mercury_(planet))."))
        assertEquals(listOf("https://example.com", "https://example.org"), urls("<https://example.com> \"example.org\""))
    }

    @Test
    fun anAddressKeepsItsOwnEnding() {
        assertEquals(listOf("https://example.com/Mercury_(planet)"), urls("https://example.com/Mercury_(planet)"))
        assertEquals(listOf("https://example.com/Mercury_(planet)"), urls("See https://example.com/Mercury_(planet)."))
        assertEquals(listOf("https://example.com/really?!"), urls("https://example.com/really?!"))
    }

    @Test
    fun nothingElseCanBeOpened() {
        for (text in listOf(
            "intent://scan/#Intent;scheme=zxing;end", "file:///sdcard/a.pdf", "javascript:alert(1)", "javascript://example.com/%0Aalert(1)",
            "tel:+4930123456", "sms:+4930123456", "mailto:anna@example.com", "anna@example.com", "content://media/1", "market://details?id=x",
            "WIFI:T:WPA;S:Home;P:secret;;", "BEGIN:VCARD\nN:Example;Anna\nTEL:+4930123456\nEND:VCARD", "geo:52.5,13.4",
            "https://", "http:///path", "http", "report.pdf", "1.5", "5901234123457", "e.g."
        )) assertEquals(text, emptyList<String>(), urls(text))
    }

    @Test
    fun lettersOutsideAToZInTheNameOfASite() {
        assertEquals(listOf("https://www.xn--mller-kva.de/karte"), urls("https://www.müller.de/karte"))
        assertEquals(listOf("https://xn--bcher-kva.example/a"), urls("bücher.example/a"))
        assertEquals("its own name, not strasse.de", listOf("https://xn--strae-oqa.de"), urls("https://straße.de"))
        assertEquals(listOf("https://xn--r8jz45g.jp:8080/メニュー"), urls("https://例え.jp:8080/メニュー"))
        assertEquals(listOf("http://xn--e1afmkfd.xn--p1ai"), urls("http://пример.рф"))
        assertEquals(listOf("ftp://xn--mller-kva.de/x"), urls("ftp://müller.de/x"))
        for (text in listOf("https://www.müller.de/karte", "bücher.example/a", "https://例え.jp/メニュー", "http://пример.рф", "Käse und Brötchen, 5 €")) {
            assertEquals("shown as it was written", text, CodeLinks.shown(text))
        }
    }

    @Test
    fun aNameOfSeveralScriptsIsShownTheWayItIsSent() {
        // The second letter of the first is Cyrillic, and all of the second's name.
        assertEquals("Pay: https://xn--bnk-6cd.example/a", CodeLinks.shown("Pay: https://b\u0430nk.example/a"))
        assertEquals("https://xn--80ak6aa92e.com", CodeLinks.shown("https://\u0430\u0440\u0440\u04CF\u0435.com"))
        assertEquals(listOf("https://xn--80ak6aa92e.com"), urls(CodeLinks.shown("https://\u0430\u0440\u0440\u04CF\u0435.com")))
        assertEquals("a sign that looks like a slash", emptyList<String>(), urls("https://bank.com\u2044a.example"))
        assertEquals(emptyList<String>(), urls("https://bank.com\uFF0Fa.example"))
    }

    @Test
    fun anAddressCantPassForAnotherOne() {
        assertEquals("the signs that turn the writing round are left out", "a moc.knab//:sptth", CodeLinks.shown("a \u202Emoc.knab//:sptth\u202C"))
        assertEquals("a sign that can't be seen", emptyList<String>(), urls("https://bank\u200B.example.com"))
        assertEquals("the real host is there to see", listOf("https://bank.com@evil.example/"), urls("https://bank.com@evil.example/"))
    }
}
