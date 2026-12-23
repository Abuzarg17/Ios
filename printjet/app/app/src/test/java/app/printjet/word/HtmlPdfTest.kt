package app.printjet.word

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfTools
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Pages PrintJet writes itself; the WebView that lays them out on a phone isn't in tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HtmlPdfTest {

    @Test
    fun aPageStandsOnItsPaperAndCanLoadNothing() {
        val html = HtmlPdf.document("<p>One</p>", HtmlPdf.paper(Locale.UK), "p{color:red}")
        assertTrue(html.contains("@page{size:595.3pt 841.9pt;margin:56.7pt 20.7pt 56.7pt 20.7pt}"))
        assertTrue("the text is 2 cm from the edges", html.contains("padding:0 36pt 0 36pt;width:481.9pt"))
        assertTrue(html.contains("default-src 'none'; img-src data:; style-src 'unsafe-inline'"))
        assertTrue(html.endsWith("p{color:red}</style></head><body><p>One</p></body></html>"))
        assertEquals(612.0, HtmlPdf.paper(Locale.US).widthPt, 0.0)
        assertEquals(595.3, HtmlPdf.paper(Locale.GERMANY).widthPt, 0.0)
    }

    @Test
    fun inTestsTheWordsComeOutToo() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val out = File(app.cacheDir, "page.pdf")
        runBlocking(Dispatchers.Main.immediate) { HtmlPdf.write(app, "<h1>Bill</h1><p>Fish &amp; chips<br>12 €</p>", out) }
        PdfTools.init(app)
        val text = com.tom_roush.pdfbox.pdmodel.PDDocument.load(out).use { PDFTextStripper().getText(it) }
        assertEquals("Bill\nFish & chips\n12 ?", text.trim())
    }
}
