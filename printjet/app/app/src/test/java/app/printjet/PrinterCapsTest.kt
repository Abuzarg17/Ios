package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Printer capabilities from Get-Printer-Attributes, and the job attributes sent from them. */
class PrinterCapsTest {

    /** A Get-Printer-Attributes reply like an HP inkjet's, trimmed. */
    private fun reply(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeShort(0x0200); writeShort(0); writeInt(1)
            writeByte(0x04) // printer-attributes
            fun a(tag: Int, name: String, value: ByteArray) {
                writeByte(tag); writeShort(name.length); write(name.toByteArray()); writeShort(value.size); write(value)
            }
            fun k(name: String, vararg values: String) = values.forEachIndexed { i, v -> a(0x44, if (i == 0) name else "", v.toByteArray()) }
            fun e(name: String, vararg values: Int) = values.forEachIndexed { i, v ->
                a(0x23, if (i == 0) name else "", byteArrayOf(0, 0, 0, v.toByte()))
            }
            a(0x42, "printer-name", "HP ENVY".toByteArray())
            a(0x49, "document-format-supported", "application/pdf".toByteArray())
            k("media-supported", "iso_a4_210x297mm", "na_letter_8.5x11in", "na_4x6_4x6in", "na_5x7_5x7in")
            k("media-type-supported", "stationery", "photographic-glossy", "photographic")
            k("media-col-supported", "media-size", "media-type", "media-source")
            e("print-quality-supported", 4, 5)
            k("sides-supported", "one-sided", "two-sided-long-edge", "two-sided-short-edge")
            k("print-color-mode-supported", "auto", "color", "monochrome")
            a(0x33, "copies-supported", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 99))
            k("multiple-document-handling-supported", "separate-documents-uncollated-copies", "separate-documents-collated-copies")
            writeByte(0x03)
        }
        return out.toByteArray()
    }

    @Test
    fun capabilitiesAreReadFromTheReply() {
        val facts = IppQuery.facts("http://p/ipp/print", "ipp://p/ipp/print", reply())!!
        val caps = facts.caps!!
        assertEquals(true, facts.duplex)
        assertEquals(listOf(4, 5), caps.qualities)
        assertEquals(99, caps.copiesMax)
        assertEquals(listOf(Quality.NORMAL, Quality.BEST), caps.qualityChoices())
        assertEquals("photographic-glossy", caps.mediaTypeFor(PaperType.PHOTO))
        assertEquals("stationery", caps.mediaTypeFor(PaperType.PLAIN))
        // 4×6 is listed under another name with the same size.
        assertEquals(listOf(Paper.A4, Paper.LETTER, Paper.PHOTO_4X6, Paper.PHOTO_5X7), caps.papers(Paper.entries))
        assertEquals("na_4x6_4x6in", caps.mediaKeyword(Paper.PHOTO_4X6))
        assertNull(caps.mediaKeyword(Paper.LEGAL))
    }

    @Test
    fun selfDescribingMediaNames() {
        assertEquals(21000 to 29700, PrinterCaps.mediaSize("iso_a4_210x297mm"))
        assertEquals(21590 to 27940, PrinterCaps.mediaSize("na_letter_8.5x11in"))
        assertEquals(8890 to 12700, PrinterCaps.mediaSize("oe_photo-l_3.5x5in"))
        assertNull(PrinterCaps.mediaSize("custom_min"))
        assertEquals(21000 to 29700, Paper.A4.hundredthsMm)
    }

    @Test
    fun unknownPrintersGetEverythingOffered() {
        val none = PrinterCaps()
        assertEquals(Paper.entries, none.papers(Paper.entries))
        assertEquals(Quality.entries, none.qualityChoices())
        assertNull(none.duplex)
        assertTrue(none.printerMakesCopies(3, collate = true, multiSheet = true, jpegJobs = false))
    }

    @Test
    fun whoMakesTheCopies() {
        val caps = PrinterCaps.from(IppQuery.parse(reply()))
        assertTrue(caps.printerMakesCopies(5, collate = true, multiSheet = true, jpegJobs = false))
        assertFalse("more than copies-supported", caps.printerMakesCopies(150, collate = true, multiSheet = true, jpegJobs = false))
        assertFalse("one JPEG job per page can't collate", caps.printerMakesCopies(2, collate = true, multiSheet = true, jpegJobs = true))
        assertTrue("one sheet: nothing to collate", caps.printerMakesCopies(2, collate = true, multiSheet = false, jpegJobs = true))
        val noCollate = caps.copy(documentHandling = listOf("separate-documents-uncollated-copies"))
        assertFalse(noCollate.printerMakesCopies(2, collate = true, multiSheet = true, jpegJobs = false))
        assertTrue(noCollate.printerMakesCopies(2, collate = false, multiSheet = true, jpegJobs = false))
    }

    @Test
    fun jobAttributesFollowThePrinter() {
        val caps = PrinterCaps.from(IppQuery.parse(reply()))
        val settings = PrintSettings(copies = 2, color = false, paper = Paper.PHOTO_4X6, paperType = PaperType.PHOTO, quality = Quality.BEST, sides = TwoSided.PRINTER)
        val faces = List(3) { Face(placements = listOf(Placement(it, Box(0.0, 0.0, 1.0, 1.0)))) }
        val plan = Imposition.plan(faces, settings, printerDuplex = true, printerCopies = true)
        val o = JobAttributes.options(settings, plan, caps, printerDuplex = true)
        assertEquals(2, o.copies)
        assertEquals(Sides.LONG_EDGE, o.sides)
        assertEquals(false, o.color)
        assertEquals(5, o.quality)
        assertEquals("photographic-glossy", o.mediaType)
        assertEquals("media-type goes in media-col with the size", 10160 to 15240, o.mediaSize)
        assertEquals("the printer's own name is kept for a resend without media-col", "na_4x6_4x6in", o.media)
        assertEquals("separate-documents-collated-copies", o.documentHandling)

        // Plain paper and normal quality on a printer that lists neither: the 0.8.0 attributes only.
        val plain = JobAttributes.options(PrintSettings(), Imposition.plan(faces, PrintSettings(), false), null, printerDuplex = false)
        assertEquals(JobOptions(copies = 1, color = true, sides = null, media = "iso_a4_210x297mm"), plain)

        // One-sided on a duplex printer says so, so it doesn't use its own default.
        val one = JobAttributes.options(PrintSettings(), Imposition.plan(faces, PrintSettings(), true), caps, printerDuplex = true)
        assertEquals(Sides.ONE_SIDED, one.sides)
        assertEquals("stationery", one.mediaType)
        assertEquals(4, one.quality)
    }

    @Test
    fun mediaColUsesTheSizeOfThePrintersOwnEntry() {
        // 3.5x5 in is 88.9 x 127 mm; this printer lists the Japanese L size, 89 x 127 mm.
        val caps = PrinterCaps(media = listOf("iso_a4_210x297mm", "jpn_photo-l_89x127mm"), mediaTypes = listOf("photographic-glossy"))
        val settings = PrintSettings(paper = Paper.PHOTO_3_5X5, paperType = PaperType.PHOTO)
        val faces = listOf(Face(placements = listOf(Placement(0, Box(0.0, 0.0, 1.0, 1.0)))))
        val o = JobAttributes.options(settings, Imposition.plan(faces, settings, false), caps, printerDuplex = false)
        assertEquals("jpn_photo-l_89x127mm", o.media)
        assertEquals(8900 to 12700, o.mediaSize)
    }

    @Test
    fun basicOptionsAreWhat080Sent() {
        val full = JobOptions(copies = 2, color = false, sides = Sides.ONE_SIDED, media = "iso_a4_210x297mm", mediaType = "stationery",
            mediaSize = 21000 to 29700, quality = 5, documentHandling = "separate-documents-collated-copies")
        assertTrue(full.hasExtras)
        assertEquals(JobOptions(copies = 2, color = false, sides = Sides.ONE_SIDED, media = "iso_a4_210x297mm"), full.basic())
        assertFalse(full.basic().hasExtras)
    }

    @Test
    fun actualSizeJobsAskForNoScalingEvenWhenSentAgain() {
        // The passport sheet: print-scaling "none", also in the resend without media-col.
        val caps = PrinterCaps.from(IppQuery.parse(reply()))
        val settings = PrintSettings(paper = Paper.PHOTO_4X6, paperType = PaperType.PHOTO)
        val faces = listOf(Face(placements = listOf(Placement(0, Box(0.0, 0.0, 1.0, 1.0)))))
        val plan = Imposition.plan(faces, settings, false)
        assertEquals("other documents leave scaling to the printer", null, JobAttributes.options(settings, plan, caps, printerDuplex = false).scaling)
        val o = JobAttributes.options(settings, plan, caps, printerDuplex = false, actualSize = true)
        assertEquals("none", o.scaling)
        assertTrue(o.hasExtras)
        assertEquals("none", o.basic().scaling)
        assertFalse(o.basic().hasExtras)
    }

    /** (tag, name, value) for each attribute of an IPP request. */
    private fun attributes(req: ByteArray): List<Triple<Int, String, ByteArray>> {
        val out = mutableListOf<Triple<Int, String, ByteArray>>()
        var i = 8
        while (i < req.size) {
            val tag = req[i].toInt() and 0xff
            i++
            if (tag == 0x03) break
            if (tag < 0x10) continue
            val nl = ((req[i].toInt() and 0xff) shl 8) or (req[i + 1].toInt() and 0xff)
            val name = String(req, i + 2, nl)
            i += 2 + nl
            val vl = ((req[i].toInt() and 0xff) shl 8) or (req[i + 1].toInt() and 0xff)
            out += Triple(tag, name, req.copyOfRange(i + 2, i + 2 + vl))
            i += 2 + vl
        }
        return out
    }

    @Test
    fun printJobCarriesMediaColQualityAndCollation() {
        val req = IppPrinter.buildRequest(
            0x0200, "ipp://p/ipp/print", "application/pdf", "Holiday",
            JobOptions(copies = 3, color = true, sides = Sides.SHORT_EDGE, mediaType = "photographic-glossy", mediaSize = 10160 to 15240,
                quality = 5, documentHandling = "separate-documents-uncollated-copies")
        )
        val a = attributes(req)
        val names = a.map { it.second }
        assertTrue("copies" in names && "sides" in names && "print-color-mode" in names)
        assertFalse("media keyword left out for media-col", "media" in names)
        val quality = a.first { it.second == "print-quality" }
        assertEquals(0x23, quality.first)
        assertEquals(5, quality.third[3].toInt())
        assertEquals("separate-documents-uncollated-copies", String(a.first { it.second == "multiple-document-handling" }.third))
        // media-col { media-size { x-dimension 10160, y-dimension 15240 }, media-type photographic-glossy }
        val start = a.indexOfFirst { it.second == "media-col" }
        val col = a.subList(start, start + 11)
        assertEquals(listOf(0x34, 0x4A, 0x34, 0x4A, 0x21, 0x4A, 0x21, 0x37, 0x4A, 0x44, 0x37), col.map { it.first })
        assertEquals(listOf("media-size", "x-dimension", "y-dimension", "media-type"), col.filter { it.first == 0x4A }.map { String(it.third) })
        val x = col[4].third
        assertEquals(10160, ((x[2].toInt() and 0xff) shl 8) or (x[3].toInt() and 0xff))
        assertEquals("photographic-glossy", String(col[9].third))
    }
}
