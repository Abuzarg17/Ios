package app.printjet

import android.app.Application
import android.content.Intent
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ShareExtrasTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    // PrintDocument.text writes with android.graphics.pdf.PdfDocument, which Robolectric doesn't
    // implement (its native handle is 0), so these test the layout and pagination it draws from.

    @Test
    fun longSharedTextFlowsOntoSeveralPagesWithoutSplittingLines() {
        val long = (1..400).joinToString("\n") { "Line $it of a long note that should wrap onto more than one A4 page." }
        val layout = PrintDocument.textLayout(long, "Shopping list")
        val pages = PrintDocument.textPages(layout)
        assertTrue("400 lines need several pages, got ${pages.size}", pages.size >= 5)
        // Every line printed exactly once, in order.
        assertEquals((0 until layout.lineCount).toList(), pages.flatMap { it.toList() })
        // Each page fits the 730 pt text column.
        for (r in pages) assertTrue(layout.getLineBottom(r.last) - layout.getLineTop(r.first) <= 842 - 2 * 56)
        assertEquals("Shopping list", PrintDocument.textTitle(long, "Shopping list"))
    }

    @Test
    fun aSharedLinkIsOnePageTitledWithTheLink() {
        val layout = PrintDocument.textLayout("https://example.com/page", null)
        assertEquals(1, PrintDocument.textPages(layout).size)
        assertEquals("https://example.com/page", PrintDocument.textTitle("https://example.com/page", null))
    }

    @Test
    fun sharedTextIsRecognised() {
        val model = AppModel(app)
        assertTrue(model.openIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "hello")))
    }

    @Test
    fun choosingAPrinterPublishesItsShareShortcut() {
        val model = AppModel(app)
        val printer = DiscoveredPrinter(
            key = "Office@_ipp._tcp",
            endpoints = listOf(Endpoint(Transport.IPP, "Office", "192.168.1.9", 631, mapOf("ty" to "Brother HL-L2350DW")))
        )
        model.choose(printer)
        val shortcuts = ShortcutManagerCompat.getDynamicShortcuts(app)
        assertEquals(1, shortcuts.size)
        assertEquals("printer:Office@_ipp._tcp", shortcuts[0].id)
        assertEquals("Print to Brother HL-L2350DW", shortcuts[0].longLabel.toString())
        assertTrue(shortcuts[0].categories!!.contains(SHARE_CATEGORY))

        // Sharing to that shortcut selects the printer.
        model.openIntent(Intent(Intent.ACTION_SEND).putExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID, "printer:Elsewhere@_ipp._tcp"))
        assertEquals("Elsewhere@_ipp._tcp", PrintStore(app).lastPrinterKey)
    }
}
