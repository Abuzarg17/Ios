package app.printjet.convert

import app.printjet.convert.OfficeZip.Companion.OFFICE
import app.printjet.convert.OfficeZip.Companion.esc
import java.io.File

/** A page's picture for a slide: a JPEG, and its natural size in points. [fills]: it becomes as large as the slide lets it. */
internal class SlidePicture(val jpeg: ByteArray, val widthPt: Float, val heightPt: Float, val fills: Boolean)

/** Writes PowerPoint files (.pptx): a slide of 16:9 for each page, with the page's picture on it. */
internal object PptxWriter {

    /** The slide, in the format's units: 12,700 to a point, 13.33 x 7.5 inches. */
    const val WIDTH = 12_192_000L
    const val HEIGHT = 6_858_000L
    private const val POINT = 12_700.0

    private const val P = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"$OFFICE/relationships\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""
    private const val EMPTY = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"

    /** Where a picture stands on the slide: in the middle, smaller if it doesn't fit. Only one that [fills] it becomes larger than it is. */
    fun place(widthPt: Float, heightPt: Float, fills: Boolean = false): LongArray {
        val w = widthPt * POINT
        val h = heightPt * POINT
        val fit = minOf(WIDTH / w, HEIGHT / h)
        val scale = if (fills) fit else minOf(1.0, fit)
        val cx = (w * scale).toLong().coerceIn(1, WIDTH)
        val cy = (h * scale).toLong().coerceIn(1, HEIGHT)
        return longArrayOf((WIDTH - cx) / 2, (HEIGHT - cy) / 2, cx, cy)
    }

    /** [slide] is asked for one picture after the other, so only one is in memory. */
    suspend fun write(out: File, slides: Int, slide: suspend (Int) -> SlidePicture) = OfficeZip(out).use { zip ->
        val type = "application/vnd.openxmlformats-officedocument"
        zip.contents(
            mapOf(
                "ppt/presentation.xml" to "$type.presentationml.presentation.main+xml", "ppt/slideMasters/slideMaster1.xml" to "$type.presentationml.slideMaster+xml",
                "ppt/slideLayouts/slideLayout1.xml" to "$type.presentationml.slideLayout+xml", "ppt/theme/theme1.xml" to "$type.theme+xml"
            ) + (1..slides).associate { "ppt/slides/slide$it.xml" to "$type.presentationml.slide+xml" },
            "ppt/presentation.xml", mapOf("jpg" to "image/jpeg")
        )
        zip.part(
            "ppt/presentation.xml",
            "<p:presentation $P><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst><p:sldIdLst>" +
                (1..slides).joinToString("") { "<p:sldId id=\"${255 + it}\" r:id=\"rId${it + 2}\"/>" } +
                "</p:sldIdLst><p:sldSz cx=\"$WIDTH\" cy=\"$HEIGHT\"/><p:notesSz cx=\"$HEIGHT\" cy=\"9144000\"/></p:presentation>"
        )
        zip.links(
            "ppt/_rels/presentation.xml.rels",
            listOf("slideMaster" to "slideMasters/slideMaster1.xml", "theme" to "theme/theme1.xml") + (1..slides).map { "slide" to "slides/slide$it.xml" }
        )
        zip.part(
            "ppt/slideMasters/slideMaster1.xml",
            "<p:sldMaster $P><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill><a:effectLst/></p:bgPr></p:bg><p:spTree>$EMPTY</p:spTree></p:cSld>" +
                "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>" +
                "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>"
        )
        zip.links("ppt/slideMasters/_rels/slideMaster1.xml.rels", listOf("slideLayout" to "../slideLayouts/slideLayout1.xml", "theme" to "../theme/theme1.xml"))
        zip.part("ppt/slideLayouts/slideLayout1.xml", "<p:sldLayout $P type=\"blank\" preserve=\"1\"><p:cSld name=\"Blank\"><p:spTree>$EMPTY</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>")
        zip.links("ppt/slideLayouts/_rels/slideLayout1.xml.rels", listOf("slideMaster" to "../slideMasters/slideMaster1.xml"))
        zip.part("ppt/theme/theme1.xml", theme())
        for (n in 1..slides) {
            val picture = slide(n - 1)
            zip.packed("ppt/media/page$n.jpg") { it.write(picture.jpeg) }
            val (x, y, cx, cy) = place(picture.widthPt, picture.heightPt, picture.fills)
            zip.part(
                "ppt/slides/slide$n.xml",
                "<p:sld $P><p:cSld><p:spTree>$EMPTY<p:pic><p:nvPicPr><p:cNvPr id=\"2\" name=\"Page $n\" descr=\"${esc("Page $n")}\"/><p:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></p:cNvPicPr><p:nvPr/></p:nvPicPr>" +
                    "<p:blipFill><a:blip r:embed=\"rId2\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x=\"$x\" y=\"$y\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm>" +
                    "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr></p:pic></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"
            )
            zip.links("ppt/slides/_rels/slide$n.xml.rels", listOf("slideLayout" to "../slideLayouts/slideLayout1.xml", "image" to "../media/page$n.jpg"))
        }
    }

    /** PowerPoint doesn't open a file without a whole theme, however plain. */
    private fun theme(): String {
        val colours = listOf(
            "dk1" to "000000", "lt1" to "FFFFFF", "dk2" to "44546A", "lt2" to "E7E6E6", "accent1" to "4472C4", "accent2" to "ED7D31", "accent3" to "A5A5A5",
            "accent4" to "FFC000", "accent5" to "5B9BD5", "accent6" to "70AD47", "hlink" to "0563C1", "folHlink" to "954F72"
        ).joinToString("") { (name, rgb) -> "<a:$name><a:srgbClr val=\"$rgb\"/></a:$name>" }
        val font = "<a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/>"
        val fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
        return "<a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" name=\"Plain\"><a:themeElements><a:clrScheme name=\"Plain\">$colours</a:clrScheme>" +
            "<a:fontScheme name=\"Plain\"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme><a:fmtScheme name=\"Plain\">" +
            "<a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst><a:lnStyleLst>${"<a:ln w=\"6350\">$fill</a:ln>".repeat(3)}</a:lnStyleLst>" +
            "<a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst><a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst>" +
            "</a:fmtScheme></a:themeElements></a:theme>"
    }
}
