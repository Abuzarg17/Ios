package app.printjet.office

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.printjet.word.HtmlPdf
import app.printjet.word.LocalPage
import app.printjet.word.WordHtml
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Runs [work] on another thread while this one, the app's main thread, goes on: PDFs need both. */
internal fun <T> whileMainRuns(work: suspend () -> T): T {
    val job = CoroutineScope(Dispatchers.IO).async { runCatching { work() } }
    while (!job.isCompleted) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(2)
    }
    return runBlocking { job.await() }.getOrThrow()
}

/**
 * For looking at what the readers make, in a real browser: PRINTJET_OFFICE_IN=<folder of files>
 * PRINTJET_OFFICE_OUT=<folder> writes a folder for each page, for the screen and for paper, which
 * tools/show_office.js turns into pictures and PDFs. Does nothing without them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfficeDump {

    @Test
    fun writesThePagesOfRealFiles() {
        val from = System.getenv("PRINTJET_OFFICE_IN")?.let(::File)
        val to = System.getenv("PRINTJET_OFFICE_OUT")?.let(::File)
        assumeTrue(from != null && to != null)
        val app = ApplicationProvider.getApplicationContext<Application>()
        fun save(name: String, page: WordHtml) {
            val dir = File(to, name).apply { mkdirs() }
            val local = LocalPage(app, page)
            File(dir, "doc.html").writeText(page.html)
            for (path in page.media.keys + page.pictures.keys + page.fonts.map { "/f/$it" }) File(dir, path).apply { parentFile!!.mkdirs() }.writeBytes(local.answer(Uri.parse("https://printjet.local$path")).data.readBytes())
            if (page.notes.isNotEmpty()) println("$name: ${page.notes}")
        }
        for (file in from!!.listFiles()!!.sorted()) {
            val began = System.currentTimeMillis()
            val usual = HtmlPdf.writer
            try {
                runBlocking { OfficeFile.read(app, file) }.forEachIndexed { i, part ->
                    save("${file.name}-screen$i", part.page)
                    if (part.shape == OfficePart.Shape.WORD) save("${file.name}-paperview$i", OfficePages.flowing(part.page, onPaper = true))
                }
                var n = 0
                HtmlPdf.writer = { context, page, out -> save("${file.name}-pdf${n++}", page); usual(context, page, out) }
                whileMainRuns { OfficeFile.toPdf(app, file, File(app.cacheDir, "out.pdf")) }
            } catch (e: Exception) {
                println("${file.name}: $e")
            } finally {
                HtmlPdf.writer = usual
            }
            println("${file.name}: ${System.currentTimeMillis() - began} ms")
        }
    }
}
