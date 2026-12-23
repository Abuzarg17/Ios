package app.printjet.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import app.printjet.files.Doc
import app.printjet.files.Library
import app.printjet.markup.MarkTool
import app.printjet.markup.MarkupModel
import app.printjet.pdftools.PdfTask
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfToolsModel
import app.printjet.pdftools.PdfTraits
import app.printjet.pdftools.Watermark
import app.printjet.receipt.Field
import app.printjet.receipt.ReadPage
import app.printjet.receipt.Receipt
import app.printjet.receipt.ReceiptData
import app.printjet.screenRule
import app.printjet.shot
import app.printjet.sign.SignatureModel
import app.printjet.until
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What is said before a changed PDF takes the place of its document, and what goes with it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ReplaceAsksTest {

    @get:Rule
    val rule = screenRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { Library.of(app) }
    private val shown = mutableListOf<String>()

    /** Two receipts, signed, with a file pinned to the second. */
    private fun receipts(): Doc {
        PdfTools.init(app)
        val f = File(app.cacheDir, "Receipts.pdf")
        PDDocument().use { d ->
            for (shop in listOf("Alpha", "Bravo")) {
                val page = PDPage(PDRectangle.A4).also(d::addPage)
                PDPageContentStream(d, page).use { it.beginText(); it.setFont(PDType1Font.HELVETICA, 20f); it.newLineAtOffset(60f, 700f); it.showText("$shop shop, 12.50"); it.endText() }
            }
            val form = PDAcroForm(d).also { d.documentCatalog.acroForm = it }
            val seal = PDSignatureField(form).also(form.fields::add)
            seal.cosObject.setItem(COSName.V, COSDictionary().also { it.setItem(COSName.TYPE, COSName.SIG); it.setItem(COSName.CONTENTS, COSString("SEAL")) })
            d.getPage(1).let { p ->
                p.annotations = p.annotations + PDAnnotationFileAttachment().also {
                    it.rectangle = PDRectangle(300f, 100f, 20f, 20f)
                    it.file = PDComplexFileSpecification().also { s -> s.file = "data.xml"; s.embeddedFile = PDEmbeddedFile(d, "data".byteInputStream()) }
                }
            }
            d.save(f)
        }
        return runBlocking { library.add(f) }.also { ReceiptData.keep(library, it, listOf("Alpha", "Bravo").mapIndexed { i, s -> ReadPage(i, Receipt(mapOf(Field.MERCHANT to s))) }) }
    }

    private fun show(content: @Composable (ToolHost) -> Unit) {
        // Made here: AndroidX's own factory keeps the application of the first test in the process.
        ViewModelProvider(rule.activity, viewModelFactory { initializer { SignatureModel(app) } })[SignatureModel::class.java]
        val host = ToolHost({}, {}, show = { shown += it })
        rule.setContent {
            PrintJetTheme { AdaptiveBox(Modifier.fillMaxSize()) { ProvideWindowLayout(it) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content(host) } } } }
        }
        rule.waitForIdle()
    }

    private fun tap(text: String) = rule.onNode(hasText(text) and hasClickAction()).performClick()

    private fun isThere(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun replace(doc: Doc, says: String, picture: String) {
        tap("Save")
        tap("Replace “${doc.name}”")
        rule.waitForIdle()
        rule.shot(picture)
        assertTrue("it is asked first", shown.isEmpty())
        rule.onNodeWithText(says).assertExists()
        tap("Replace")
        rule.until(30) { shown.isNotEmpty() }
    }

    @Test
    fun theDataOfACoveredReceiptGoesAndTheOtherStays() {
        val doc = receipts()
        val model = MarkupModel(app)
        model.open(listOf(library.uriOf(doc)))
        rule.until { model.files.value.isNotEmpty() && model.busy.value == null }
        show { MarkupScreen(model, it) }
        rule.until { isThere("so the copy has no digital signature") }
        rule.shot("replace-edit-signed")
        rule.runOnUiThread {
            model.say(null)
            model.choose(MarkTool.BLUR)
        }
        rule.waitForIdle()
        assertTrue(isThere("Files attached to this PDF are left out, too."))
        assertFalse("none on this page", isThere("Its comments go."))
        rule.shot("replace-edit-note")
        rule.runOnUiThread { model.blur(Rect(40f, 120f, 300f, 160f)) }
        rule.waitForIdle()
        assertEquals(setOf(0), model.marks.covered)
        rule.runOnUiThread { model.stop() }
        rule.waitForIdle()
        replace(doc, "Its digital signature is lost. The files attached to it are left out. Save as a new file to keep both.", "replace-edit-asks")
        val left = ReceiptData.known(library, library.tree[doc.id]!!)
        assertEquals("only of the page that wasn't covered", listOf(1 to "Bravo"), left.map { it.page to it.receipt?.get(Field.MERCHANT) })
        assertFalse(library.side(doc).walk().filter { it.isFile }.any { "Alpha" in it.readText(Charsets.ISO_8859_1) })
    }

    @Test
    fun aWatermarkSaysThatTheSignatureGoes() {
        val doc = receipts()
        val model = PdfToolsModel(app)
        model.add(listOf(library.uriOf(doc)), single = true)
        rule.until { model.files.value.isNotEmpty() && model.busy.value == null }
        model.watermark.value = Watermark("COPY")
        show { PdfToolScreen(PdfTask.WATERMARK, model, it) }
        rule.until { isThere("so the copy has no digital signature") }
        rule.shot("replace-watermark-signed")
        replace(doc, "Its digital signature is lost. Save as a new file to keep both.", "replace-watermark-asks")
        PDDocument.load(library.fileOf(library.tree[doc.id]!!)).use { assertFalse(PdfTraits.of(it).signed) }
        assertEquals("the pages are the same", 2, ReceiptData.known(library, library.tree[doc.id]!!).size)
    }
}
