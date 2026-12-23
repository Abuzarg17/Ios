package app.printjet.translate

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.printjet.convert.Format
import app.printjet.pdftools.PdfTools
import app.printjet.word.HtmlPdf
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import app.printjet.onMain
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The languages, how a text is cut and put together again, and the files of a translation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranslationTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun thereAre109LanguagesThePopularOnesFirst() {
        assertEquals(23, Languages.popular.size)
        assertEquals(109, Languages.all.size)
        assertEquals(109, Languages.all.map { it.code }.toSet().size)
        assertEquals(109, Languages.all.map { it.name }.toSet().size)
        assertEquals(listOf("English", "German", "French", "Hindi"), Languages.all.take(4).map { it.name })
        assertEquals("Japanese", Languages.popular.last().name)
        assertEquals("by name", Languages.others.map { it.name }.sorted(), Languages.others.map { it.name })
        assertEquals(setOf("Arabic", "Hebrew", "Pashto", "Persian", "Sindhi", "Urdu", "Uyghur", "Yiddish"), Languages.all.filter { it.rightToLeft }.map { it.name }.toSet())
    }

    @Test
    fun aLanguageIsFoundByAnyPartOfEitherName() {
        assertEquals(listOf("Chinese (Simplified)", "Chinese (Traditional)"), Languages.find("CHIN").map { it.name })
        assertEquals(listOf("German"), Languages.find("deut").map { it.name })
        assertEquals("without its accents", listOf("Spanish"), Languages.find("espanol").map { it.name })
        assertEquals(listOf("Urdu"), Languages.find("اردو").map { it.name })
        assertEquals(listOf("Kannada"), Languages.find(" ಕನ್ನಡ ").map { it.name })
        assertEquals(emptyList<Language>(), Languages.find("klingon"))
    }

    @Test
    fun aTextIsCutAtParagraphsAndComesTogetherAsItWas() {
        val text = List(9) { n -> "Paragraph $n. " + "word ".repeat(15).trim() + "\n  • item one\n  • item two" }.joinToString("\n\n")
        val cut = Translation.cut(text, 250)
        assertTrue(cut.size > 3)
        assertTrue(cut.all { it.first.length <= 250 })
        assertTrue("each begins with a paragraph", cut.all { it.first.startsWith("Paragraph") })
        assertEquals(text, cut.joinToString("") { it.first + it.second })
    }

    @Test
    fun withoutParagraphsItIsCutAtLinesSentencesAndWords() {
        assertEquals(listOf("one two\nthree" to "\n", "four five" to ""), Translation.cut("one two\nthree\nfour five", 16))
        assertEquals(listOf("One is here." to " ", "Two is there." to ""), Translation.cut("One is here. Two is there.", 18))
        assertEquals(listOf("aaa bbb" to " ", "ccc ddd" to ""), Translation.cut("aaa bbb ccc ddd", 9))
        assertEquals(listOf("これは一。" to "", "それは二です。" to ""), Translation.cut("これは一。それは二です。", 8))
        assertEquals("never inside a character", listOf("a😀" to "", "😀" to ""), Translation.cut("a😀😀", 4))
    }

    @Test
    fun emptyPagesStayAndNeedNoTranslation() {
        val p = Translation.pieces(listOf("One", "", "Three"))
        assertEquals(listOf(0, 1, 2), p.map { it.page })
        assertEquals(listOf(true, false, true), p.map { it.open })
    }

    @Test
    fun theNameIsTheDocumentAndTheLanguage() {
        val german = Languages.of("de")
        assertEquals("Lease German", Translation("Lease", german, Translation.pieces(listOf("x"))).title)
        assertEquals("the first 15 characters", "Dear Ms Exampl German", Translation(null, german, Translation.pieces(listOf("Dear Ms\nExample, thank you"))).title.replace("Example", "Exampl"))
        assertEquals("Chinese (Simplified)", Translation(null, Languages.of("zh-Hans"), emptyList()).title)
    }

    @Test
    fun itIsReadAsItWasKept() {
        val t = Translation(null, Languages.of("ur"), listOf(Piece(0, "a", "\n\n", "b", "a", edited = true), Piece(1, "", picture = true, typed = true)))
        assertEquals(t, Translation.of(JSONObject(t.toJson().toString())))
    }

    private val lease = Translation(
        "Lease", Languages.of("ar"),
        listOf(
            Piece(0, "Lease & terms\n• rent\t€ 700", "\n\n", "عقد <إيجار>\n• الإيجار\t700 €", "Lease & terms\n• rent\t€ 700"),
            Piece(0, "Second paragraph", "", "الفقرة الثانية", "Second paragraph"),
            Piece(1, "Page two")
        )
    )

    /** With PRINTJET_FILES set the files stay there, to be opened with other programs. */
    private fun write(to: Format): File {
        val out = File(System.getenv("PRINTJET_FILES")?.let(::File)?.apply { mkdirs() } ?: app.cacheDir, "Lease Arabic.${to.extension}")
        onMain { TranslationFiles.write(app, lease, to, out) }
        return out
    }

    @Test
    fun theTextFileHasTheTranslationThenTheOriginal() = assertEquals(
        "Translation\n\nعقد <إيجار>\n• الإيجار\t700 €\n\nالفقرة الثانية\n\n[Not translated yet]\n\n\nOriginal\n\nLease & terms\n• rent\t€ 700\n\nSecond paragraph\n\nPage two\n",
        write(Format.TEXT).readText()
    )

    @Test
    fun thePageForThePdfGoesFromRightToLeftAndKeepsItsPages() {
        val html = TranslationFiles.html(lease)
        assertTrue(html.startsWith("<h1>Translation</h1><div lang=\"ar\"><p dir=\"rtl\">عقد &lt;إيجار&gt;</p><p dir=\"rtl\">• الإيجار\t700 €</p><p dir=\"rtl\"></p>"))
        assertTrue(html.contains("<h1 class=\"new\">Original</h1><div><p dir=\"ltr\">Lease &amp; terms</p>"))
        assertEquals("the second page on each side", 2, Regex("<div class=\"new\"").findAll(html).count())
        assertTrue("an Arabic original too", TranslationFiles.html(Translation("x", Languages.of("en"), Translation.pieces(listOf("مرحبا")))).endsWith("<p dir=\"rtl\">مرحبا</p></div>"))
    }

    @Test
    fun thePdfHasBoth() {
        PdfTools.init(app)
        // What Android's WebView gets, to look at in a browser.
        System.getenv("PRINTJET_FILES")?.let { File(it).mkdirs(); File(it, "Lease Arabic.html").writeText(HtmlPdf.document(TranslationFiles.html(lease), HtmlPdf.paper(Locale.UK), TranslationFiles.STYLE)) }
        val text = PDDocument.load(write(Format.PDF)).use { PDFTextStripper().getText(it) }
        assertTrue(text, text.indexOf("Translation") in 0 until text.indexOf("Original"))
        assertTrue(text, text.contains("Lease & terms"))
    }

    @Test
    fun theWordFileGoesFromRightToLeftAndKeepsItsPages() {
        val xml = ZipFile(write(Format.WORD)).use { it.getInputStream(it.getEntry("word/document.xml")).readBytes() }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.inputStream())
        val lines = doc.getElementsByTagName("w:p").let { l -> (0 until l.length).map { l.item(it) as org.w3c.dom.Element } }
        val arabic = lines.first { it.textContent.startsWith("عقد") }
        assertEquals(1, arabic.getElementsByTagName("w:bidi").length)
        assertEquals(1, arabic.getElementsByTagName("w:rtl").length)
        val english = lines.first { it.textContent == "Lease & terms" }
        assertEquals(0, english.getElementsByTagName("w:bidi").length)
        assertEquals("the original, and page 2 on both sides", 3, doc.getElementsByTagName("w:pageBreakBefore").length)
        assertEquals(2, doc.getElementsByTagName("w:tab").length)
        assertFalse(lines.any { '\t' in it.textContent })
    }
}
