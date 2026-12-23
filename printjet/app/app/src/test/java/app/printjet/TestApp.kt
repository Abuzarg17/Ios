package app.printjet

import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.util.SizeF
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.core.content.FileProvider
import androidx.core.text.HtmlCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfPages
import app.printjet.pdftools.PdfPictures
import app.printjet.ui.binned
import app.printjet.word.HtmlPdf
import app.printjet.word.WordHtml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.File
import java.lang.reflect.Method
import java.nio.ByteBuffer
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.TestLifecycleApplication
import org.robolectric.annotation.Config

/**
 * The application of every test (see robolectric.properties). Compose announces changed state
 * through one message on the main looper, for the whole process. A test that changes state and
 * ends without running the looper loses that message when Robolectric resets it, and every
 * screen test after it in the same process then waits forever. So: run it after each test.
 */
class TestApp : Application(), TestLifecycleApplication {
    /** As in [PrintJetApp]. */
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(this)
    }

    /** Android draws pages of PDFs and lays out web pages with parts that aren't there in tests: PdfBox does it. */
    override fun beforeTest(method: Method?) {
        newViewModels()
        newSharedFolders()
        PdfPictures.opener = ::PdfBoxPages
        HtmlPdf.writer = { _, page, out -> plainPdf(page, out) }
        // Like every phone; without one, Scan document isn't offered (ui/ToolGrid.kt).
        shadowOf(packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
    }

    /**
     * AndroidX keeps the application that it makes view models for, for the whole process: the
     * screens of every later test would work with the files of the first one.
     */
    private fun newViewModels() = ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").run {
        isAccessible = true
        set(null, null)
    }

    /** The same with the folders of FileProvider: files of a later test couldn't be shared. */
    private fun newSharedFolders() = FileProvider::class.java.getDeclaredField("sCache").run {
        isAccessible = true
        (get(null) as MutableMap<*, *>).clear()
    }

    override fun prepareTest(test: Any?) = Unit

    /** A print job and what was just moved to the bin outlive their test too, and would lie over the screens of the next one. */
    override fun afterTest(method: Method?) {
        PrintJobs.reset()
        binned.value = emptyList()
        shadowOf(Looper.getMainLooper()).idle()
    }
}

/** The words of a web page as a PDF on its paper, a line for each block: enough to see that the right ones came. */
private fun plainPdf(web: WordHtml, out: File) {
    val text = web.html.substringAfter("<body>").replace(Regex("(?i)</(p|div|h[1-6]|tr|li)>|<br\\s*/?>"), "\n").replace(Regex("<[^>]*>"), " ")
    val lines = HtmlCompat.fromHtml(text.replace("\n", "<br>"), HtmlCompat.FROM_HTML_MODE_LEGACY).lines().map { it.trim() }.filter { it.isNotEmpty() }
    PDDocument().use { doc ->
        val each = ((web.page.heightPt - web.page.top - web.page.bottom) / LINE).toInt()
        for (some in lines.chunked(each).ifEmpty { listOf(emptyList()) }) {
            val page = PDPage(PDRectangle(web.page.widthPt.toFloat(), web.page.heightPt.toFloat())).also(doc::addPage)
            PDPageContentStream(doc, page).use { c ->
                some.forEachIndexed { i, line ->
                    c.beginText()
                    c.setFont(PDType1Font.HELVETICA, 11f)
                    c.newLineAtOffset(web.page.left.toFloat(), (web.page.heightPt - web.page.top - (i + 1) * LINE).toFloat())
                    // Helvetica in a PDF knows Western letters only.
                    c.showText(line.map { if (it in ' '..'~' || it in '\u00A1'..'\u00FF') it else '?' }.joinToString(""))
                    c.endText()
                }
            }
        }
        doc.save(out)
    }
}

private const val LINE = 14.0

private class PdfBoxPages(file: File) : PdfPages {
    private val doc = try {
        PDDocument.load(file)
    } catch (e: InvalidPasswordException) {
        throw SecurityException(e)
    }
    private val renderer = PDFRenderer(doc)

    override val count: Int get() = doc.numberOfPages

    override fun size(page: Int): SizeF = doc.getPage(page).run {
        if (rotation % 180 == 0) SizeF(cropBox.width, cropBox.height) else SizeF(cropBox.height, cropBox.width)
    }

    /** PdfBox's renderer mixes up red and blue here. */
    override fun draw(page: Int, scale: Float): Bitmap {
        val drawn = renderer.renderImage(page, scale)
        val pixels = IntArray(drawn.width * drawn.height)
        drawn.getPixels(pixels, 0, drawn.width, 0, 0, drawn.width, drawn.height)
        for (i in pixels.indices) pixels[i] = pixels[i].let { (it and 0xFF00FF00.toInt()) or (it and 0xFF shl 16) or (it shr 16 and 0xFF) }
        return Bitmap.createBitmap(pixels, drawn.width, drawn.height, Bitmap.Config.ARGB_8888)
    }

    override fun close() = doc.close()

    private companion object {
        /**
         * Robolectric's Linux library ends the whole test run when two threads make its very first
         * call with a buffer at once: they share one variable for "the thread that sets it up". Two
         * pages drawn side by side do that. A class is set up by one thread, so the first call is here.
         */
        init {
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).copyPixelsFromBuffer(ByteBuffer.allocate(4))
        }
    }
}

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
@Config(sdk = [34])
class TestAppTest {

    private fun showsAScreen() = runComposeUiTest {
        setContent { Text("Hello") }
        onNodeWithText("Hello").assertExists()
    }

    @Test
    fun test1ShowsAScreen() = showsAScreen()

    @Test
    fun test2ChangesStateAndEnds() {
        mutableIntStateOf(0).intValue = 1
    }

    @Test
    fun test3StillShowsAScreen() = showsAScreen()

    @Test
    fun test4LeavesAPrintJob() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val picture = File(app.cacheDir, "one.png").apply { outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        PrintJobs.start(app, DemoPrinters.list[0], PrintDocument.open(app, listOf(Uri.fromFile(picture)), "image/png"), listOf(0), PrintSettings())
        assertNotNull(PrintJobs.state.value)
    }

    @Test
    fun test5StartsWithoutIt() = assertNull(PrintJobs.state.value)
}
