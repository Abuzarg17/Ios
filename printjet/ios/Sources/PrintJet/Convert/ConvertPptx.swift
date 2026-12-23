import Foundation

/// A page's picture for a slide: a JPEG, and its natural size in points. [fills]: it becomes as large as the slide lets it.
struct ConvertSlide {
    var jpeg: Data
    var width: Double
    var height: Double
    var fills: Bool
}

/// Writes PowerPoint files (.pptx): a slide of 16:9 for each page, with the page's picture on it.
enum ConvertPptx {
    /// The slide, in the format's units: 12,700 to a point, 13.33 x 7.5 inches.
    static let width = 12_192_000, height = 6_858_000

    private static let names = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"\(ConvertPackage.office)/relationships\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""
    private static let empty = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"

    struct Place: Equatable { var x: Int, y: Int, cx: Int, cy: Int }

    /// Where a picture stands on the slide: in the middle, smaller if it doesn't fit. Only one that [fills] it becomes larger than it is.
    static func place(_ widthPt: Double, _ heightPt: Double, fills: Bool = false) -> Place {
        let w = max(widthPt, 0.01) * 12_700, h = max(heightPt, 0.01) * 12_700
        let fit = min(Double(width) / w, Double(height) / h), scale = fills ? fit : min(1, fit)
        // A hair is added so that a side that fits exactly isn't one unit short.
        let cx = min(max(Int(w * scale + 0.001), 1), width), cy = min(max(Int(h * scale + 0.001), 1), height)
        return Place(x: (width - cx) / 2, y: (height - cy) / 2, cx: cx, cy: cy)
    }

    /// [slide] is asked for one picture after the other, so only one is in memory.
    static func write(to url: URL, slides: Int, _ slide: (Int) async throws -> ConvertSlide) async throws {
        try await ConvertPackage.write(url) { file in
            let type = "application/vnd.openxmlformats-officedocument", all = slides > 0 ? Array(1...slides) : []
            try file.contents([("ppt/presentation.xml", "\(type).presentationml.presentation.main+xml"), ("ppt/slideMasters/slideMaster1.xml", "\(type).presentationml.slideMaster+xml"),
                               ("ppt/slideLayouts/slideLayout1.xml", "\(type).presentationml.slideLayout+xml"), ("ppt/theme/theme1.xml", "\(type).theme+xml")]
                + all.map { ("ppt/slides/slide\($0).xml", "\(type).presentationml.slide+xml") }, document: "ppt/presentation.xml", defaults: [("jpg", "image/jpeg")])
            try file.part("ppt/presentation.xml", "<p:presentation \(names)><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst><p:sldIdLst>"
                + all.map { "<p:sldId id=\"\(255 + $0)\" r:id=\"rId\($0 + 2)\"/>" }.joined()
                + "</p:sldIdLst><p:sldSz cx=\"\(width)\" cy=\"\(height)\"/><p:notesSz cx=\"\(height)\" cy=\"9144000\"/></p:presentation>")
            try file.links("ppt/_rels/presentation.xml.rels", [("slideMaster", "slideMasters/slideMaster1.xml"), ("theme", "theme/theme1.xml")] + all.map { ("slide", "slides/slide\($0).xml") })
            try file.part("ppt/slideMasters/slideMaster1.xml", "<p:sldMaster \(names)><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill><a:effectLst/></p:bgPr></p:bg><p:spTree>\(empty)</p:spTree></p:cSld>"
                + "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>"
                + "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>")
            try file.links("ppt/slideMasters/_rels/slideMaster1.xml.rels", [("slideLayout", "../slideLayouts/slideLayout1.xml"), ("theme", "../theme/theme1.xml")])
            try file.part("ppt/slideLayouts/slideLayout1.xml", "<p:sldLayout \(names) type=\"blank\" preserve=\"1\"><p:cSld name=\"Blank\"><p:spTree>\(empty)</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>")
            try file.links("ppt/slideLayouts/_rels/slideLayout1.xml.rels", [("slideMaster", "../slideMasters/slideMaster1.xml")])
            try file.part("ppt/theme/theme1.xml", theme())
            for n in all {
                try Task.checkCancellation()
                let picture = try await slide(n - 1), p = place(picture.width, picture.height, fills: picture.fills)
                try file.packed("ppt/media/page\(n).jpg", picture.jpeg)
                try file.part("ppt/slides/slide\(n).xml", "<p:sld \(names)><p:cSld><p:spTree>\(empty)<p:pic><p:nvPicPr><p:cNvPr id=\"2\" name=\"Page \(n)\" descr=\"Page \(n)\"/><p:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></p:cNvPicPr><p:nvPr/></p:nvPicPr>"
                    + "<p:blipFill><a:blip r:embed=\"rId2\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x=\"\(p.x)\" y=\"\(p.y)\"/><a:ext cx=\"\(p.cx)\" cy=\"\(p.cy)\"/></a:xfrm>"
                    + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr></p:pic></p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>")
                try file.links("ppt/slides/_rels/slide\(n).xml.rels", [("slideLayout", "../slideLayouts/slideLayout1.xml"), ("image", "../media/page\(n).jpg")])
            }
        }
    }

    /// PowerPoint doesn't open a file without a whole theme, however plain.
    private static func theme() -> String {
        let colours = [
            ("dk1", "000000"), ("lt1", "FFFFFF"), ("dk2", "44546A"), ("lt2", "E7E6E6"), ("accent1", "4472C4"), ("accent2", "ED7D31"), ("accent3", "A5A5A5"),
            ("accent4", "FFC000"), ("accent5", "5B9BD5"), ("accent6", "70AD47"), ("hlink", "0563C1"), ("folHlink", "954F72"),
        ].map { "<a:\($0.0)><a:srgbClr val=\"\($0.1)\"/></a:\($0.0)>" }.joined()
        func three(_ s: String) -> String { String(repeating: s, count: 3) }
        let font = "<a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/>", fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
        return "<a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" name=\"Plain\"><a:themeElements><a:clrScheme name=\"Plain\">\(colours)</a:clrScheme>"
            + "<a:fontScheme name=\"Plain\"><a:majorFont>\(font)</a:majorFont><a:minorFont>\(font)</a:minorFont></a:fontScheme><a:fmtScheme name=\"Plain\">"
            + "<a:fillStyleLst>\(three(fill))</a:fillStyleLst><a:lnStyleLst>\(three("<a:ln w=\"6350\">\(fill)</a:ln>"))</a:lnStyleLst>"
            + "<a:effectStyleLst>\(three("<a:effectStyle><a:effectLst/></a:effectStyle>"))</a:effectStyleLst><a:bgFillStyleLst>\(three(fill))</a:bgFillStyleLst>"
            + "</a:fmtScheme></a:themeElements></a:theme>"
    }
}
