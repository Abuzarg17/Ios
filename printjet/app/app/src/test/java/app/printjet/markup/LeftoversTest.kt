package app.printjet.markup

import android.app.Application
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.printjet.pdftools.PdfPictures
import app.printjet.pdftools.PdfStamp
import app.printjet.pdftools.PdfTools
import app.printjet.pdftools.PdfTraits
import app.printjet.pdftools.Watermark
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDDestinationNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What Edit PDF must take along when it takes something away, and what it must leave where it is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LeftoversTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val writer by lazy { MarkupWriter(app, Art(app)) }

    @Before
    fun setUp() = PdfTools.init(app)

    private fun name(of: String) = COSName.getPDFName(of)

    private fun pdf(pages: Int = 1, make: (PDDocument) -> Unit) = File(tmp.root, "in.pdf").also { f ->
        PDDocument().use { d ->
            repeat(pages) { d.addPage(PDPage(PDRectangle(400f, 500f))) }
            make(d)
            d.save(f)
        }
    }

    private fun write(from: File, marks: Marks): File = File(tmp.root, "out.pdf").also { writer.write(from, marks, it, tmp.newFolder()) }

    private fun text(f: File) = PDDocument.load(f).use { PDFTextStripper().getText(it) }

    private fun <T> look(f: File, by: (PDDocument) -> T): T = PDDocument.load(f).use(by)

    private fun PDDocument.say(page: Int, text: String, y: Float) = PDPageContentStream(this, getPage(page), PDPageContentStream.AppendMode.APPEND, false).use {
        it.beginText(); it.setFont(PDType1Font.HELVETICA, 14f); it.newLineAtOffset(50f, y); it.showText(text); it.endText()
    }

    private fun stream(d: PDDocument, text: String) = PDStream(d).also { s -> s.createOutputStream(COSName.FLATE_DECODE).use { it.write(text.toByteArray()) } }

    private fun file(d: PDDocument, holds: String) = PDComplexFileSpecification().also { it.file = "data.xml"; it.embeddedFile = PDEmbeddedFile(d, holds.byteInputStream()) }

    /** Every string in the file, with all streams unpacked, and those in other writings. */
    private fun everything(f: File): String = f.readBytes().toString(Charsets.ISO_8859_1) + look(f) { d ->
        d.document.objects.joinToString("\n") { o ->
            when (val b = o.`object`) {
                is COSStream -> runCatching { b.createInputStream().use { it.readBytes() }.toString(Charsets.ISO_8859_1) }.getOrDefault("")
                is COSDictionary -> b.keySet().mapNotNull { (b.getDictionaryObject(it) as? COSString)?.string }.joinToString(" ")
                else -> ""
            }
        }
    }

    private fun form(d: PDDocument) = PDAcroForm(d).also {
        d.documentCatalog.acroForm = it
        it.defaultResources = PDResources().also { r -> r.put(name("Helv"), PDType1Font.HELVETICA) }
        it.defaultAppearance = "/Helv 12 Tf 0 g"
    }

    private fun PDDocument.hang(page: Int, a: PDAnnotation, y: Float) = getPage(page).let { p ->
        a.rectangle = PDRectangle(50f, y, 60f, 20f)
        a.page = p
        p.annotations = p.annotations + a
    }

    /** A red box, as something can look. */
    private fun red(d: PDDocument, w: Float = 60f) = PDAppearanceStream(d).also { s ->
        s.bBox = PDRectangle(w, 20f)
        s.resources = PDResources()
        PDPageContentStream(d, s).use { it.setNonStrokingColor(255, 0, 0); it.addRect(0f, 0f, w, 20f); it.fill() }
    }

    private fun PDAnnotation.looks(like: PDAppearanceStream) { appearance = PDAppearanceDictionary().also { it.setNormalAppearance(like) } }

    private fun over(y: Float) = Item(9, 0, 80f, 500 - y - 10, 100f, 40f, Shape(ShapeKind.RECTANGLE, 0xFF00FF00.toInt(), null))

    // Covered.

    @Test
    fun whatWasCoveredIsNotInWhatHangsOnTheFile() {
        val from = pdf(2) { d ->
            d.say(0, "SECRET heading", 400f)
            d.say(1, "Second page", 400f)
            // The only field is on the other page.
            val form = form(d)
            PDTextField(form).also { t ->
                t.partialName = "town"
                form.fields.add(t)
                d.hang(1, t.widgets[0], 200f)
                t.value = "kept value"
            }
            form.cosObject.setItem(name("XFA"), stream(d, "<text>SECRETFORM</text>"))
            d.hang(1, PDAnnotationFileAttachment().also { it.file = file(d, "SECRETPINNED") }, 300f)
            d.getPage(1).cosObject.setItem(name("AF"), COSArray().also { it.add(file(d, "SECRETPAGEFILE").cosObject) })
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).also { n ->
                n.embeddedFiles = PDEmbeddedFilesNameTreeNode().also { it.names = mapOf("data.xml" to file(d, "SECRETFILE")) }
                n.dests = PDDestinationNameTreeNode().also { it.names = mapOf("SECRETPLACE" to PDPageFitDestination().also { p -> p.page = d.getPage(0) }) }
            }
            d.hang(1, PDAnnotationLink().also { it.action = PDActionGoTo().also { a -> a.destination = PDNamedDestination("SECRETPLACE") } }, 100f)
            d.documentCatalog.metadata = PDMetadata(d).also { it.importXMPMetadata("<x>SECRETMETA</x>".toByteArray()) }
            d.documentInformation.title = "SECRET heading"
        }
        for (s in listOf("SECRETFORM", "SECRETPINNED", "SECRETPAGEFILE", "SECRETFILE", "SECRETPLACE", "SECRETMETA")) assertTrue(s, s in everything(from))
        assertEquals(PdfTraits(files = true, fields = setOf(1), comments = setOf(1)), look(from, PdfTraits::of))
        val out = write(from, Marks(listOf(Item(1, 0, 100f, 96f, 200f, 40f, Blur))))
        assertEquals(emptyList<String>(), Regex("SECRET[A-Z]*").findAll(everything(out)).map { it.value }.toList())
        look(out) { d ->
            assertEquals("kept value", d.documentCatalog.acroForm.getField("town").valueAsString)
            val link = d.getPage(1).annotations.filterIsInstance<PDAnnotationLink>().single()
            assertEquals("the link still leads there", 0, ((link.action as PDActionGoTo).destination as PDPageDestination).retrievePageNumber())
        }
        assertEquals("Second page", text(out).trim())
    }

    @Test
    fun drawingsOfACoveredPageLeaveTheListsInsideOtherDrawings() {
        val from = pdf(2) { d ->
            fun drawing(says: String, lists: Map<String, PDFormXObject> = emptyMap(), then: String = "") = PDFormXObject(d).also { f ->
                f.bBox = PDRectangle(400f, 500f)
                f.resources = PDResources().also { r -> lists.forEach { (n, x) -> r.put(name(n), x) } }
                PDPageContentStream(d, f, f.stream.createOutputStream()).use {
                    it.beginText(); it.setFont(PDType1Font.HELVETICA, 14f); it.newLineAtOffset(50f, if (says == "Logo") 300f else 400f); it.showText(says); it.endText()
                }
                if (then.isNotEmpty()) f.stream.toByteArray().let { old -> f.stream.createOutputStream().use { it.write(old); it.write(then.toByteArray()) } }
            }
            val inner = drawing("SECRETINNER")
            val logo = drawing("Logo")
            val first = drawing("SECRETOUTER", mapOf("X1" to inner), "/X1 Do\n")
            val second = drawing("Second page", mapOf("X1" to inner, "X2" to logo), "/X2 Do\n")
            for ((n, own) in listOf(first, second).withIndex()) {
                d.getPage(n).resources = PDResources().also { it.put(name("P"), own); it.put(name("L"), logo) }
                d.getPage(n).setContents(stream(d, if (n == 0) "/P Do /L Do" else "/P Do"))
            }
        }
        assertTrue("SECRETINNER" in everything(from))
        val out = write(from, Marks(listOf(Item(1, 0, 100f, 96f, 200f, 40f, Blur))))
        assertFalse("SECRET" in everything(out))
        assertEquals(listOf("Second page", "Logo"), text(out).lines().map { it.trim() }.filter { it.isNotEmpty() })
    }

    // Under an object.

    @Test
    fun whatCantBeDrawnStaysUnderAnObject() {
        val from = pdf { d ->
            val note = PDAnnotationText().also { it.contents = "A note"; it.looks(red(d, 20f)) }
            d.hang(0, note, 400f)
            d.hang(0, PDAnnotationPopup().also { it.setParent(note) }, 400f)
            d.hang(0, PDAnnotationFileAttachment().also { it.file = file(d, "a file"); it.looks(red(d)) }, 340f)
            d.hang(0, PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT).also { it.contents = "A remark"; it.quadPoints = FloatArray(8); it.looks(red(d)) }, 280f)
            d.hang(0, PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT).also { it.quadPoints = FloatArray(8); it.looks(red(d)) }, 220f)
            val form = form(d)
            for ((i, on) in listOf(true, false).withIndex()) PDCheckBox(form).also { b ->
                b.partialName = "box$i"
                form.fields.add(b)
                d.hang(0, b.widgets[0], 160f - i * 60)
                b.cosObject.setItem(COSName.V, if (on) name("Yes") else COSName.OFF)
                b.cosObject.setItem(COSName.AS, if (on) name("Yes") else COSName.OFF)
            }
        }
        val out = write(from, Marks(listOf(400f, 340f, 280f, 220f, 160f, 100f).mapIndexed { i, y -> over(y).copy(id = i.toLong()) }))
        look(out) { d ->
            assertEquals(listOf("Text", "Popup", "FileAttachment", "Highlight", "Widget"), d.getPage(0).annotations.map { it.subtype })
            assertEquals("the ticked one; the other had nothing to see in it", listOf("box0"), d.documentCatalog.acroForm.fields.map { it.partialName })
            assertEquals(listOf("A note", "A remark"), d.getPage(0).annotations.filter { it.subtype == "Text" || it.subtype == "Highlight" }.map { it.contents })
        }
        val b = PdfPictures.use(out) { it.draw(0, 1f) }
        assertTrue("the object stands over the mark that is drawn", Color.green(b.getPixel(80, 270)) > 200 && Color.red(b.getPixel(80, 270)) < 90)
    }

    @Test
    fun whatWasTypedIsDrawnWhereTheFormLeavesItToTheReader() {
        val from = pdf { d ->
            val form = form(d)
            for ((i, name) in listOf("name", "pin", "far").withIndex()) PDTextField(form).also { t ->
                t.partialName = name
                form.fields.add(t)
                d.hang(0, t.widgets[0], 400f - 100 * i)
                t.widgets[0].rectangle = PDRectangle(50f, 400f - 100 * i, 200f, 20f)
                if (name == "pin") t.isPassword = true
                t.cosObject.setString(COSName.V, "Typed $name")
                // A look that has only its ground.
                t.widgets[0].looks(PDAppearanceStream(d).also { s -> s.bBox = PDRectangle(200f, 20f); s.resources = PDResources(); PDPageContentStream(d, s).use { it.setNonStrokingColor(255, 255, 200); it.addRect(0f, 0f, 200f, 20f); it.fill() } })
            }
            form.needAppearances = true
        }
        val out = write(from, Marks(listOf(over(400f), over(300f).copy(id = 2))))
        assertEquals("Typed name", text(out).trim())
        look(out) { d ->
            assertEquals(listOf("far"), d.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM).let { PDAcroForm(d, it as COSDictionary) }.fields.map { it.partialName })
        }
    }

    // Taken out.

    @Test
    fun whatReadersAreToldGoesWithTheText() {
        fun part(says: String, line: String, y: Int) = "/P $says BDC BT /F1 14 Tf 50 $y Td ($line) Tj ET EMC\n"
        val from = pdf { d ->
            val page = d.getPage(0)
            page.resources = PDResources().also { r ->
                r.put(name("F1"), PDType1Font.HELVETICA)
                r.cosObject.setItem(COSName.PROPERTIES, COSDictionary().also { all ->
                    for ((i, says) in listOf("SECRETLIST", "In the list").withIndex()) all.setItem(name("MC$i"), COSDictionary().also { it.setInt(COSName.MCID, i + 2); it.setString(name("ActualText"), says) })
                })
            }
            val content = part("<</MCID 0 /ActualText (SECRETPART)>>", "First line", 400) + part("<</MCID 1>>", "Second line", 350) + part("/MC0", "Third line", 300) + part("/MC1", "Fourth line", 250)
            page.setContents(stream(d, content))
            fun told(parts: List<Int>, says: String) = COSDictionary().also {
                it.setItem(COSName.S, COSName.P)
                it.setItem(name("Pg"), page)
                it.setItem(COSName.K, COSArray().also { a -> parts.forEach { n -> a.add(COSInteger.get(n.toLong())) } })
                for (key in listOf("Alt", "ActualText", "E", "T")) it.setString(name(key), says)
            }
            d.documentCatalog.cosObject.setItem(COSName.STRUCT_TREE_ROOT, COSDictionary().also { root ->
                root.setItem(COSName.K, COSArray().also { all -> all.add(told(listOf(0), "SECRETALT")); all.add(told(listOf(1), "Second told")); all.add(told(listOf(2, 7), "SECRETBOTH")); all.add(told(listOf(3), "Fourth told")) })
            })
        }
        assertTrue(listOf("SECRETPART", "SECRETLIST", "SECRETALT", "SECRETBOTH").all { it in everything(from) || it in look(from) { d -> d.documentCatalog.cosObject.getDictionaryObject(COSName.STRUCT_TREE_ROOT).toString() } })
        val gone = look(from) { PageContent.find(it, 0) }.filter { it.text == "First line" || it.text == "Third line" }.flatMap { it.places }.toSet()
        assertEquals(2, gone.size)
        val out = write(from, Marks(gone = mapOf(0 to gone)))
        val all = everything(out)
        assertFalse(Regex("SECRET[A-Z]*").findAll(all).joinToString { it.value }, "SECRET" in all)
        for (s in listOf("Second told", "Fourth told", "In the list")) assertTrue(s, s in all)
        assertEquals(listOf("Second line", "Fourth line"), text(out).lines().filter { it.isNotBlank() }.map { it.trim() })
        look(out) { d -> assertEquals("the parts keep their numbers", 4, Regex("MCID|/MC1|/Prop|/MC\\d").findAll(d.getPage(0).contents.use { it.readBytes() }.toString(Charsets.ISO_8859_1)).count()) }
    }

    // Letters that can't be read.

    /** Lines in a font whose ":" (and nothing else) has no name that means something. */
    private fun lines(vararg content: String) = pdf { d ->
        val font = COSDictionary().also { f ->
            f.setItem(COSName.TYPE, COSName.FONT); f.setItem(COSName.SUBTYPE, COSName.TYPE1); f.setItem(COSName.BASE_FONT, name("Helvetica"))
            f.setItem(COSName.ENCODING, COSDictionary().also { e -> e.setItem(COSName.DIFFERENCES, COSArray().also { it.add(COSInteger.get(58)); it.add(name("shape58x")) }) })
        }
        val page = d.getPage(0)
        page.resources = PDResources().also { it.cosObject.setItem(COSName.FONT, COSDictionary().also { l -> l.setItem(name("F1"), font) }) }
        page.setContents(stream(d, content.withIndex().joinToString("") { (i, c) -> "BT /F1 14 Tf 50 ${400 - 50 * i} Td $c ET\n" }))
    }

    private fun texts(f: File) = look(f) { PageContent.find(it, 0) }.map { it.text }

    @Test
    fun aShapeThatTheFileExplainsIsRead() {
        val from = lines(
            // As Chrome writes it.
            "(at 10) Tj /Span <</ActualText <FEFF003A>>> BDC (:) Tj EMC (30 today) Tj",
            // Once for all that the part writes; letters that can be read count.
            "/Span <</ActualText (::)>> BDC (:) Tj (:) Tj EMC ( twice) Tj",
            "/Span <</ActualText (something else)>> BDC (plain) Tj EMC"
        )
        assertEquals(listOf("at 10:30 today", ":: twice", "plain"), texts(from))
        val all = look(from) { PageContent.find(it, 0) }
        assertEquals("plain", text(write(from, Marks(gone = mapOf(0 to all.take(2).flatMap { it.places }.toSet())))).trim())
    }

    @Test
    fun aLineWithAShapeThatNothingExplainsIsLeftAlone() {
        assertEquals(listOf("Another line", "far away"), texts(lines("(at 10:30 today) Tj", "(Another line) Tj", "(10) Tj (:) Tj (30) Tj", "(:) Tj 100 0 Td (far away) Tj")))
        // Unseen letters disturb nobody.
        assertEquals(listOf("seen"), texts(lines("3 Tr (:) Tj 0 Tr 0 0 Td (seen) Tj")))
    }

    // Digital signatures.

    private fun signed() = pdf { d ->
        d.say(0, "Contract", 400f)
        val form = form(d)
        val field = PDSignatureField(form)
        form.fields.add(field)
        d.hang(0, field.widgets[0], 100f)
        field.cosObject.setItem(COSName.V, COSDictionary().also { it.setItem(COSName.TYPE, COSName.SIG); it.setItem(COSName.FILTER, name("Adobe.PPKLite")); it.setItem(COSName.CONTENTS, COSString("SEAL")) })
        form.isSignaturesExist = true
        d.documentCatalog.cosObject.setItem(name("Perms"), COSDictionary())
    }

    @Test
    fun aChangedCopyDoesntClaimToBeSigned() {
        val from = signed()
        assertTrue(look(from, PdfTraits::of).signed)
        assertArrayEquals("nothing changed: as it was signed", from.readBytes(), write(from, Marks()).readBytes())
        val text = look(from) { PageContent.find(it, 0) }.single().places
        val ways = mapOf(
            "an object" to { write(from, Marks(listOf(over(300f)))) },
            "text taken out" to { write(from, Marks(gone = mapOf(0 to text))) },
            "covered" to { write(from, Marks(listOf(Item(1, 0, 80f, 100f, 100f, 40f, Blur)))) },
            "a watermark" to { File(tmp.root, "mark.pdf").also { PdfStamp.watermark(app, from, it, Watermark("COPY")) } },
            "a password" to { File(tmp.root, "open.pdf").also { o -> File(tmp.root, "lock.pdf").let { PdfTools.protect(from, it, "abc"); PdfTools.unlock(it, o, "abc") } } }
        )
        for ((way, make) in ways) look(make()) { d ->
            assertFalse(way, PdfTraits.of(d).signed)
            assertNull(way, d.documentCatalog.cosObject.getDictionaryObject(name("Perms")))
        }
    }

    @Test
    fun whatGoesIsSaidInOneText() {
        assertNull(PdfTraits.lost(signed = false))
        assertEquals("Its digital signature is lost. The files attached to it are left out. Save as a new file to keep both.", PdfTraits.lost(signed = true, files = true))
    }

    /** For PDFs of a real browser: PRINTJET_PDFS=<folder> prints what is found in them, and takes the first line out of each. */
    @Test
    fun filesOfTheMachine() {
        for (f in File(System.getenv("PRINTJET_PDFS") ?: return).listFiles { f -> f.extension == "pdf" }!!.sorted()) {
            val all = look(f) { PageContent.find(it, 0) }.filter { it.text != null }
            println("${f.name}: ${all.map { it.text }}")
            val first = all.first()
            val out = write(f, Marks(gone = mapOf(0 to first.places)))
            println("  without: ${text(out).lines().filter { it.isNotBlank() }} · still told: ${first.text!!.take(8) in everything(out)}")
        }
    }
}
