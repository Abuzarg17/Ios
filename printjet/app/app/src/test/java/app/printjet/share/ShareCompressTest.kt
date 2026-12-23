package app.printjet.share

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.compress.Compressor
import app.printjet.compress.Level
import app.printjet.convert.Converters
import app.printjet.convert.Format
import app.printjet.pdftools.PdfTools
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sharing with the real Compress, not a stand-in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareCompressTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun aPdfThatCannotGetSmallerIsSharedAsItIs() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PdfTools.init(app)
        val large = File(tmp.root, "Large.pdf")
        PDDocument().use { d -> repeat(40) { d.addPage(PDPage()) }; d.save(large) }
        val small = File(tmp.root, "Small.pdf")
        runBlocking { Compressor.compress(app, large, Level.LIGHT, small) }

        val items = listOf(small, large).map { ShareItem(it.nameWithoutExtension, it, it.length(), pages = 40) }
        val maker = ShareMaker(app, ShareRules(items, null, Converters::formats), File(tmp.root, "share"), { item, _ -> item.file }) {}
        val made = runBlocking { maker.make(ShareOptions(Format.PDF, compress = true)) }
        assertEquals(listOf("Small.pdf", "Large.pdf"), made.map { it.name })
        assertEquals(small.length(), made[0].length())
        assertTrue(made[1].length() < large.length())
        assertTrue("the original stays", small.exists())
    }
}
