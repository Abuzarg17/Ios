package app.printjet.text

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.convert.Converters
import app.printjet.convert.Format
import app.printjet.pdftools.PdfTools
import app.printjet.ui.DocWords
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Arabic draws lam and alef as one sign, and marks over their letters: the letters keep their order in every tool. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArabicTextTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val meem = "\u0645"
    private val lamAlef = "\u0644\u0627"
    private val seen = "\u0633"
    private val alef = "\u0627"
    private val shadda = "\u0651"
    private val peace = seen + lamAlef + meem
    private val theName = alef + lamAlef + seen + meem

    @Before
    fun setUp() = PdfTools.init(app)

    /** The letters A to F of its font stand for Arabic signs, as the file says: B for lam and alef, D for the same as one sign of its own. */
    private fun pdf(vararg lines: String): File = File(tmp.root, "arabic.pdf").also { f ->
        fun hex(s: String) = s.map { "%04X".format(it.code) }.joinToString("")
        val signs = listOf(meem, lamAlef, seen, "\uFEFB", shadda, alef).mapIndexed { i, s -> "<%02X> <%s>".format('A'.code + i, hex(s)) } + "<20> <0020>"
        PDDocument().use { d ->
            fun stream(text: String) = d.document.createCOSStream().also { s -> s.createOutputStream().use { it.write(text.toByteArray()) } }
            val font = COSDictionary().also {
                it.setItem(COSName.TYPE, COSName.FONT)
                it.setItem(COSName.SUBTYPE, COSName.TYPE1)
                it.setName(COSName.BASE_FONT, "Helvetica")
                it.setItem(COSName.TO_UNICODE, stream("/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapName /Made def /CMapType 2 def 1 begincodespacerange <00> <FF> endcodespacerange ${signs.size} beginbfchar ${signs.joinToString("\n")} endbfchar endcmap end end"))
            }
            val page = PDPage().also(d::addPage)
            page.cosObject.setItem(COSName.RESOURCES, COSDictionary().also { r -> r.setItem(COSName.FONT, COSDictionary().also { it.setItem(COSName.getPDFName("F1"), font) }) })
            page.cosObject.setItem(COSName.CONTENTS, stream(lines.mapIndexed { i, l -> "BT /F1 20 Tf 100 ${700 - 40 * i} Td $l TJ ET" }.joinToString("\n")))
            d.save(f)
        }
    }

    /** What every tool makes of the page: Get text, tapping and searching, Convert. */
    private fun read(f: File): List<List<String>> = listOf(
        OwnText.of(f).single()!!.text.lines(),
        DocWords.own(app, f, 0).groupBy { it.line }.values.map { l -> l.sortedByDescending { it.box.left }.joinToString(" ") { it.text } },
        runBlocking { Converters.convert(app, f, Format.TEXT, tmp.newFolder()) }.single().readLines().filter { it.isNotBlank() }
    )

    @Test
    fun lamAndAlefInOneSignDoNotSwap() {
        // As they stand on the page, from left to right.
        val lines = pdf("[(ABC)]", "[(ACBF ABC)]", "[(ADC)]")
        for (text in read(lines)) assertEquals(listOf(peace, "$peace $theName", peace), text)
    }

    @Test
    fun marksStayBehindTheirLetters() {
        // The mark is drawn over the last sign, which stands first to the reader.
        val lines = pdf("[(ABC) 500 (E)]", "[(ACBF ABC)]")
        for (text in read(lines)) assertEquals(listOf(seen + shadda + lamAlef + meem, "$peace $theName"), text)
    }
}
