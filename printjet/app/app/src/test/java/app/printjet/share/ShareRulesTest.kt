package app.printjet.share

import app.printjet.compress.Level
import app.printjet.convert.Converters
import app.printjet.convert.Format.EXCEL
import app.printjet.convert.Format.JPG
import app.printjet.convert.Format.PDF
import app.printjet.convert.Format.SLIDES
import app.printjet.convert.Format.TEXT
import app.printjet.convert.Format.WORD
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which formats and switches go together, names and numbers: checklist SHA-2 to SHA-17. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareRulesTest {

    private fun item(name: String, size: Long = 1000, pages: Int = 1, scanned: Boolean = false) =
        ShareItem(name.substringBeforeLast('.'), File("/x/$name"), size, pages = pages, scanned = scanned)

    private fun rules(vararg items: ShareItem, folder: String? = null) = ShareRules(items.toList(), folder, FakeShareTools()::formats)

    @Test
    fun documentsHaveSixFormatsInOrderAndStartAsPdf() {
        for (r in listOf(rules(item("a.pdf")), rules(item("a.pdf"), item("b.pdf", scanned = true)))) {
            assertEquals(listOf(PDF, JPG, WORD, EXCEL, TEXT, SLIDES), r.all)
            assertEquals(ShareOptions(PDF, zip = false, compress = false, level = Level.OPTIMAL, password = null), r.first)
        }
    }

    @Test
    fun otherFilesGoAsTheyAreAndOneCanBeConverted() {
        val word = rules(item("a.docx"))
        assertEquals(listOf(null, PDF, JPG), word.all)
        assertNull(word.first.format)
        assertEquals("DOCX", word.label(null))
        assertEquals(listOf(null, PDF), rules(item("a.txt")).all)
        assertEquals(listOf(null), rules(item("a.mp3")).all)
        assertEquals("several are not converted", listOf(null), rules(item("a.docx"), item("b.docx")).all)
        assertEquals("As they are", rules(item("a.docx"), item("b.mp3")).label(null))
        assertEquals("File", rules(item("README")).label(null))
    }

    @Test
    fun onePdfOrPictureAmongOthersIsEnoughForTheFormats() {
        val word = item("a.docx")
        val r = rules(item("a.pdf"), word, item("b.pdf"))
        assertEquals(listOf(PDF, JPG, WORD, EXCEL, TEXT, SLIDES), r.all)
        assertEquals(PDF, r.first.format)
        assertEquals(listOf(null, PDF, JPG, WORD, EXCEL, TEXT, SLIDES), rules(item("a.pdf"), item("b.png"), word).all)
        assertTrue("a DOCX is none of the Word files that are asked for", r.untouched(word, ShareOptions(PDF)))
        assertFalse(r.untouched(r.items[0], ShareOptions(JPG)))
        assertEquals("*/*", r.type(ShareOptions(JPG)))
        assertEquals("application/pdf", rules(item("a.png"), item("b.pdf"), item("c.pdf")).type(ShareOptions(PDF)))
        assertFalse(r.canGoToGallery(ShareOptions(JPG)))
        assertFalse(r.canCopy(ShareOptions(TEXT)))
        assertTrue(rules(item("a.pdf"), item("a.txt")).canCopy(ShareOptions(TEXT)))
        assertFalse(rules(item("a.pdf"), item("a.txt")).canCopy(ShareOptions(PDF)))
        assertEquals("PDF and other files", r.whatAll(ShareOptions(PDF)))
        assertEquals("ZIP with PDF and other files", r.whatAll(ShareOptions(PDF, zip = true)))
        assertEquals("PDF", rules(item("a.pdf")).whatAll(ShareOptions(PDF)))
        assertNull("the Word file would go without it", r.settle(ShareOptions(PDF, password = "x")).password)
        assertEquals("x", r.settle(ShareOptions(PDF, zip = true, password = "x")).password)
        assertFalse(r.settle(ShareOptions(PDF, compress = true)).compress)
    }

    @Test
    fun percentagesAreRounded() {
        val g = SizeGuess(1000, mapOf(Level.LIGHT to 691, Level.OPTIMAL to 367, Level.HIGH to 163))
        assertEquals(listOf(31, 63, 84), Level.entries.map(g::saved))
    }

    @Test
    fun picturesStayWhatTheyAreUnlessAsked() {
        assertEquals(JPG, rules(item("a.jpg"), item("b.JPEG")).first.format)
        val png = rules(item("a.png"))
        assertNull(png.first.format)
        assertEquals(listOf(null, PDF, JPG, WORD, EXCEL, TEXT, SLIDES), png.all)
        assertEquals("a picture that has to get smaller becomes a JPG", JPG, png.settle(ShareOptions(compress = true)).format)
        assertEquals(PDF, png.settle(ShareOptions(password = "x")).format)
        assertEquals(listOf(null, PDF, JPG, WORD, EXCEL, TEXT, SLIDES), rules(item("a.png"), item("b.pdf")).all)
    }

    @Test
    fun smallAndLockedFilesHaveFewerFormats() {
        val r = rules(item("a.pdf"))
        assertEquals(listOf(PDF, JPG), r.allowed(ShareOptions(PDF, compress = true)))
        assertEquals(listOf(PDF), r.allowed(ShareOptions(PDF, password = "x")))
        assertEquals("the ZIP has the password", 6, r.allowed(ShareOptions(PDF, zip = true, password = "x")).size)
        assertEquals("the format follows the switch", PDF, r.settle(ShareOptions(WORD, compress = true)).format)
        assertEquals(PDF, r.settle(ShareOptions(JPG, password = "x")).format)
        assertEquals(WORD, r.settle(ShareOptions(WORD, zip = true, password = "x")).format)
        assertEquals("ZIP off again: a PDF, still with the password", ShareOptions(PDF, password = "x"), r.settle(ShareOptions(WORD, password = "x")))
    }

    @Test
    fun switchesOnlyWhereTheyWork() {
        val word = rules(item("a.docx"))
        assertFalse(word.canCompress(ShareOptions()))
        assertFalse(rules(item("a.pdf"), item("a.docx")).canCompress(ShareOptions()))
        assertFalse(word.canLock(ShareOptions()))
        assertTrue(word.canLock(ShareOptions(zip = true)))
        assertTrue(word.canLock(ShareOptions(PDF)))
        assertNull("a password can't stay on a file that is sent as it is", word.settle(ShareOptions(password = "x")).password)
        val most = 209_715_200L
        assertTrue(rules(item("a.pdf", most)).canCompress(ShareOptions(PDF)))
        assertTrue("scans have no limit", rules(item("a.pdf", most + 1, scanned = true)).canCompress(ShareOptions(PDF)))
        val big = rules(item("a.pdf", most + 1))
        assertFalse(big.settle(ShareOptions(PDF, compress = true)).compress)
        assertFalse(big.canCompress(ShareOptions(WORD)))
        assertTrue("its pictures can be small", big.settle(ShareOptions(JPG, compress = true)).compress)
        assertEquals(listOf(JPG), big.allowed(ShareOptions(JPG, compress = true)))
        assertEquals("a password asks for a PDF, which stays as big", ShareOptions(PDF, password = "x"), big.settle(ShareOptions(JPG, compress = true, password = "x")))
    }

    @Test
    fun aRecentTargetTakesOnlyZipAndFormatAndLosesNothingThatIsSet() {
        val r = rules(item("a.pdf", pages = 2))
        fun again(what: String, o: ShareOptions, target: ShareTarget = ShareTarget.SAVE) = r.again(Recent(what, target), o)
        val now = ShareOptions(PDF, compress = true, level = Level.HIGH, password = "x")
        assertEquals("the password stays", now, again("PDF", now.copy(zip = true)))
        assertEquals(now.copy(zip = true, format = JPG), again("ZIP with JPG", now))
        assertEquals("a JPG can't have the password: the target stays, with the PDF", now, again("JPG", now))
        assertEquals(now.copy(zip = true), again("ZIP with Word", now))
        assertEquals("a file as it was is a PDF as it is", ShareOptions(PDF), again("XLSX", ShareOptions(PDF)))
        assertEquals(ShareOptions(PDF, zip = true), again("ZIP with files", ShareOptions(WORD)))
        assertEquals(ShareOptions(JPG), again("JPG", ShareOptions(PDF), ShareTarget.GALLERY))
        assertNull(again("PDF", ShareOptions(PDF), ShareTarget.GALLERY))
        assertNull(again("PDF", ShareOptions(TEXT), ShareTarget.COPY))
        assertEquals(ShareOptions(TEXT), again("Text", ShareOptions(PDF), ShareTarget.COPY))
        assertNull(rules(item("a.mp3")).again(Recent("MP3", ShareTarget.PRINT), ShareOptions()))
        // Other files get the apps too, in the form they have; but never without their password.
        val sheet = rules(item("a.mp3"))
        assertEquals(ShareOptions(), sheet.again(Recent("PDF", ShareTarget.APP), ShareOptions()))
        assertEquals(ShareOptions(zip = true), sheet.again(Recent("ZIP with JPG", ShareTarget.APP), ShareOptions()))
        assertNull(sheet.again(Recent("PDF", ShareTarget.APP), ShareOptions(zip = true, password = "x")))
        assertNull(sheet.again(Recent("JPG", ShareTarget.GALLERY), ShareOptions()))
        // Paper has no ZIP, and no pictures of pages.
        assertEquals("PDF", r.what(ShareOptions(JPG, zip = true), ShareTarget.PRINT))
        assertEquals("Text", r.what(ShareOptions(TEXT, zip = true), ShareTarget.PRINT))
        assertEquals("ZIP with JPG", r.what(ShareOptions(JPG, zip = true), ShareTarget.SAVE))
    }

    @Test
    fun aJpgOfAnythingButAPictureOrOnePageCanBeSeveral() {
        fun several(name: String, pages: Int = 0) = rules(item(name, pages = pages)).several(ShareOptions(JPG))
        assertEquals(listOf(true, true, true, true), listOf("a.docx", "a.pptx", "a.xlsx", "a.txt").map { several(it) })
        assertTrue("pages not known", several("a.pdf"))
        assertFalse(several("a.pdf", 1))
        assertFalse(several("a.png"))
    }

    @Test
    fun withoutAFormatToGoToTheSwitchesStayOff() {
        val r = ShareRules(listOf(item("a.pdf"), item("b.png"))) { emptyList() }
        assertEquals(listOf(null), r.all)
        assertEquals(ShareOptions(), r.settle(ShareOptions(compress = true, password = "x")))
    }

    @Test
    fun placesThatTakeTheFiles() {
        val r = rules(item("a.pdf", pages = 2))
        assertEquals(listOf(JPG), r.all.filter { r.canGoToGallery(ShareOptions(it)) })
        assertFalse(r.canGoToGallery(ShareOptions(JPG, zip = true)))
        assertEquals(listOf(TEXT), r.all.filter { r.canCopy(ShareOptions(it)) })
        assertFalse(r.canCopy(ShareOptions(TEXT, zip = true)))
        assertTrue(rules(item("a.txt")).canCopy(ShareOptions()))
        assertTrue(rules(item("a.png")).canGoToGallery(ShareOptions()))
        assertFalse(rules(item("a.mp3")).canPrint)
        assertTrue(rules(item("a.xlsx"), item("b.pdf")).canPrint)
        fun prints(name: String) = ShareRules(listOf(item(name)), formats = Converters::formats).canPrint
        assertTrue(prints("a.doc") && prints("a.rtf"))
        assertFalse("PrintJet can't read it", prints("a.odt"))
        assertEquals("image/jpeg", r.type(ShareOptions(JPG)))
        assertEquals("application/zip", r.type(ShareOptions(JPG, zip = true)))
        assertEquals("image/*", rules(item("a.png"), item("b.jpg")).type(ShareOptions()))
        assertEquals("*/*", rules(item("a.docx"), item("b.pdf")).type(ShareOptions()))
        assertTrue("a picture for each page", r.several(ShareOptions(JPG)))
        assertFalse(r.several(ShareOptions(PDF)))
        assertFalse(rules(item("a.pdf")).several(ShareOptions(JPG)))
        assertFalse("a ZIP is one file", rules(item("a.pdf"), item("b.pdf")).several(ShareOptions(PDF, zip = true)))
    }

    @Test
    fun names() {
        fun free(name: String, vararg taken: String) = ShareRules.free(name) { it in taken }
        assertEquals("a.pdf", free("a.pdf"))
        assertEquals("a_1.pdf", free("a.pdf", "a.pdf"))
        assertEquals("a_2.pdf", free("a.pdf", "a.pdf", "a_1.pdf"))
        assertEquals("README_1", free("README", "README"))
        assertEquals("Bill.zip", rules(item("Bill.pdf")).zipName)
        assertEquals("PrintJet Archive.zip", rules(item("Bill.pdf"), item("b.pdf")).zipName)
        assertEquals("Bills.zip", rules(item("Bill.pdf"), item("b.pdf"), folder = "Bills").zipName)
        assertEquals("Attached: a.pdf, b.pdf.", ShareRules.mailText(listOf(File("/x/a.pdf"), File("/x/b.pdf"))))
        assertTrue(ShareRules.mailText(List(12) { File("/x/$it.pdf") }).endsWith("9.pdf and 2 more."))
        assertEquals("PrintJet: Bill, b", rules(item("Bill.pdf"), item("b.pdf")).subject(ShareOptions(PDF)))
        assertEquals(200, rules(*Array(100) { item("Bill.pdf") }).subject(ShareOptions(PDF)).length)
        assertEquals("what is attached", "PrintJet: PrintJet Archive", rules(item("Bill.pdf"), item("b.pdf")).subject(ShareOptions(PDF, zip = true, password = "x")))
        assertEquals("a, b, c", ShareRules.few(listOf("a", "b", "c")))
        assertEquals("a, b, c and 2 more", ShareRules.few(listOf("a", "b", "c", "d", "e")))
        assertEquals("ZIP with PDF", rules(item("a.pdf")).what(ShareOptions(PDF, zip = true)))
        assertEquals("XLSX", rules(item("a.xlsx")).what(ShareOptions()))
        assertEquals("ZIP with files", rules(item("a.xlsx"), item("a.docx")).what(ShareOptions(zip = true)))
    }

    @Test
    fun sizes() {
        assertEquals(listOf("999 bytes", "1 KB", "1.5 KB", "1 MB", "200 MB", "1.2 GB"), listOf(999L, 1000L, 1500L, 999_999L, 200_000_000L, 1_234_000_000L).map(ShareRules::size))
        // size x scale² x JPEG/100 x 0.6 as pictures, x 1.2 as a PDF, never more than before.
        assertEquals(listOf(345_600L, 183_600L, 81_600L), Level.entries.map { ShareRules.pictureSize(1_000_000, it, ShareRules.AS_JPG) })
        assertEquals(listOf(691_200L, 367_200L, 163_200L), Level.entries.map { ShareRules.pictureSize(1_000_000, it, ShareRules.AS_PDF) })
        assertEquals(183_600L, rules(item("a.jpg", 1_000_000)).picturesSize(ShareOptions(JPG, compress = true)))
        assertNull("a page of letters says nothing about its picture", rules(item("a.pdf", 1_000_000)).picturesSize(ShareOptions(JPG, compress = true)))
    }
}
