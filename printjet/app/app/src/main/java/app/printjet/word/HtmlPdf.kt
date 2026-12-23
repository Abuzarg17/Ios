package app.printjet.word

import android.content.Context
import android.webkit.WebView
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pages that PrintJet writes itself (a translation, a solution, a spreadsheet) as a PDF. Android's
 * WebView lays them out, as for Word files: it has the phone's fonts for every script, writes
 * from right to left, and shows MathML.
 */
object HtmlPdf {

    /** The WebView at work, for the activity to hold off screen: it lays out only when attached. */
    val view = MutableStateFlow<WebView?>(null)

    /** Tests put a stand-in here: there is no WebView in them. */
    internal var writer: suspend (Context, WordHtml, File) -> Unit = { context, page, out -> WordToPdf.render(context, page, out) { view.value = it } }

    private val one = Mutex()

    /** The usual paper here: Letter in North America, A4 elsewhere; with margins of 2 cm. */
    fun paper(locale: Locale = Locale.getDefault()): PageSetup =
        (if (locale.country in setOf("US", "CA", "MX")) PageSetup.LETTER else PageSetup.A4).copy(top = 56.7, right = 56.7, bottom = 56.7, left = 56.7)

    /**
     * Writes [body], the inside of an HTML page, to [out]. Text in it must be escaped
     * (DocxHtml.esc). Scripts don't run and nothing is loaded; pictures and fonts go in as data: addresses.
     * [style] is CSS for it. From any thread, one at a time, while PrintJet is open. Throws a
     * sentence for the user.
     */
    suspend fun write(context: Context, body: String, out: File, page: PageSetup = paper(), style: String = "") = one.withLock {
        withContext(Dispatchers.Main.immediate) { writer(context, WordHtml(document(body, page, style), page, null, emptyMap(), emptySet(), emptyList(), false), out) }
    }

    /** The same for a whole document, with the pictures and fonts it names. */
    internal suspend fun write(context: Context, document: WordHtml, out: File) = one.withLock {
        withContext(Dispatchers.Main.immediate) { writer(context, document, out) }
    }

    /** [body] as a whole page on its paper, which can't run or load anything. */
    internal fun document(body: String, page: PageSetup, style: String = ""): String {
        fun pt(v: Double) = String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.') + "pt"
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:\">" +
            "<style>html{-webkit-text-size-adjust:none;text-size-adjust:none;background:#fff}" +
            "body{margin:0;padding:0 ${pt(page.reachRight)} 0 ${pt(page.reachLeft)};width:${pt(page.textWidth)};font:12pt/1.3 serif;color:#000;overflow-wrap:break-word}" +
            "@media print{body{width:auto}}table{border-collapse:collapse;max-width:100%}td,th{vertical-align:top}" +
            "@page{size:${pt(page.widthPt)} ${pt(page.heightPt)};margin:${pt(page.top)} ${pt(page.printRight)} ${pt(page.bottom)} ${pt(page.printLeft)}}$style</style>" +
            "</head><body>$body</body></html>"
    }
}
