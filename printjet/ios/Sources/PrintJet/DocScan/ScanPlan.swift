import Foundation

/// How large a page of a scan is made, for the screen and for the document.
enum ScanPlan {
    /// Most pixels along a page in the document: Legal at 300 dpi. A 12-megapixel photo stays as it is.
    static let pageEdge = 4200
    /// Most pixels along a photo from which a page is cut; more would take too much memory.
    static let photoEdge = 6000
    /// Long edge of a page as its text is read, about 280 dpi on A4, and as what needs cleaning up is looked for.
    static let readEdge = 3200

    /**
     The page's width and height in pixels of its picture, before it is turned: what the crop leaves
     (or that made flat), and with a paper size the longer side as it is and the shorter one as that needs.
     */
    static func shape(_ page: DocScanPage, file: CGSize) -> CGSize {
        let own = page.unrolled.map { CGSize(width: $0.width, height: $0.height) } ?? page.corners?.size ?? file
        guard let paper = page.size?.points else { return own }
        let long = max(own.width, own.height), short = long * paper.width / paper.height
        return own.width > own.height ? CGSize(width: long, height: short) : CGSize(width: short, height: long)
    }

    /// `shape` with the long edge at most [edge], or just that with [enlarge], in whole pixels.
    static func pixels(_ page: DocScanPage, file: CGSize, edge: Int, enlarge: Bool = false) -> (width: Int, height: Int) {
        let s = shape(page, file: file), by = CGFloat(edge) / max(s.width, s.height, 1), k = enlarge ? by : min(1, by)
        return (max(1, Int((s.width * k).rounded())), max(1, Int((s.height * k).rounded())))
    }

    /**
     The edge at which to decode a picture [long] pixels long when [wanted] are wanted: a half (or a
     quarter…) that is nearly as long will do, and more than `photoEdge` is always halved. A photo of
     48 megapixels would take 200 MB otherwise.
     */
    static func decodeEdge(_ long: Int, wanted: Int) -> Int {
        var part = long
        while part > photoEdge || Double(part / 2) >= Double(wanted) * 0.9 { part /= 2 }
        return min(part, wanted)
    }

    /**
     The longest edge a picture may keep when it has to be packed again. A long screenshot is measured
     by its width, or its text couldn't be read any more, as far as memory allows.
     */
    static func importEdge(_ size: CGSize) -> Int {
        let shape = Double(max(size.width, size.height) / max(1, min(size.width, size.height)))
        return shape <= 2.5 ? pageEdge : Int(min(2480 * shape, (24_000_000 * shape).squareRoot()))
    }

    /// What goes into the document for a page.
    struct Making: Equatable {
        /// The picture's own file, as it is.
        var untouched: Bool
        var edge: Int
        var enlarge: Bool
        var jpeg: Int
    }

    /// [fits]: the picture's file can stand in a PDF as it is.
    static func making(_ page: DocScanPage, file: CGSize, quality: ScanQuality, fits: Bool) -> Making {
        let s = shape(page, file: file), dots = page.size?.dots ?? 0
        let enlarge = quality == .hd && Int(max(s.width, s.height)) < dots
        let bare = page.look.isPlain && page.fixes.isEmpty && page.corners == nil && fits
        return Making(untouched: bare && !enlarge && quality.jpeg == 100, edge: enlarge ? dots : pageEdge, enlarge: enlarge, jpeg: quality.jpeg)
    }

    /// The paper of a page that shows upright as [shape], in points. Without a size it is the [usual]
    /// one, as in `ScanPdf.add`; `original` is the picture's own shape, as long as A4.
    static func paper(_ size: ScanPaperSize?, shape: CGSize, usual: CGSize) -> CGSize {
        if size == .original {
            let k = 842 / max(shape.width, shape.height, 1)
            return CGSize(width: shape.width * k, height: shape.height * k)
        }
        let paper = size?.points ?? usual, long = max(paper.width, paper.height), short = min(paper.width, paper.height)
        return shape.width > shape.height ? CGSize(width: long, height: short) : CGSize(width: short, height: long)
    }

    /// A JPEG without what its camera wrote into it: a document that is sent to somebody shouldn't tell
    /// where the photo was taken. Only what is needed to draw it stays.
    static func withoutNotes(_ jpeg: Data) -> Data {
        let d = jpeg.startIndex
        guard jpeg.count > 4, jpeg[d] == 0xFF, jpeg[d + 1] == 0xD8 else { return jpeg }
        var out = Data([0xFF, 0xD8]), at = 2, cut = false
        while at + 4 <= jpeg.count, jpeg[d + at] == 0xFF {
            let mark = jpeg[d + at + 1]
            if mark == 0xFF { at += 1; continue }
            // The picture itself begins.
            if mark == 0xDA {
                out.append(jpeg[(d + at)...])
                return cut ? out : jpeg
            }
            let end = at + 2 + (Int(jpeg[d + at + 2]) << 8 | Int(jpeg[d + at + 3]))
            guard mark >= 0xC0, mark != 0xD9, end > at + 3, end <= jpeg.count else { return jpeg }
            // Kept: JFIF, and Adobe's, which says how the colours are written.
            if (0xE1...0xEF).contains(mark) && mark != 0xEE || mark == 0xFE { cut = true } else { out.append(jpeg[(d + at)..<(d + end)]) }
            at = end
        }
        return jpeg
    }
}

/// Writes scanned pages as a PDF: a picture on each, and what stands on it unseen, to be searched.
final class ScanPdf {
    private let pdf = PdfRaw()
    private let tree: Int
    private var kids: [PdfObject] = []
    private var texts: [Int: TextPage] = [:]

    init() { tree = pdf.add(PdfEntry(object: .null)) }

    /**
     A page of [paper] points with [picture] turned clockwise by [turn]. [stretch]: it fills the page;
     otherwise it is as large as fits, in the middle.
     */
    func add(_ picture: PdfPicture, turn: Int, paper: CGSize, stretch: Bool, text: TextPage? = nil) {
        let (w, h) = (Double(paper.width), Double(paper.height)), lies = turn % 180 != 0
        let (pw, ph) = lies ? (Double(picture.height), Double(picture.width)) : (Double(picture.width), Double(picture.height))
        let k = min(w / max(1, pw), h / max(1, ph)), (sw, sh) = stretch ? (w, h) : (pw * k, ph * k)
        let (x, y) = ((w - sw) / 2, (h - sh) / 2)
        // From the picture's square of 1 by 1, counted from its left lower corner.
        let at = switch turn {
        case 90: PdfMatrix(a: 0, b: -sh, c: sw, d: 0, x: x, y: y + sh)
        case 180: PdfMatrix(a: -sw, b: 0, c: 0, d: -sh, x: x + sw, y: y + sh)
        case 270: PdfMatrix(a: 0, b: sh, c: -sw, d: 0, x: x + sw, y: y)
        default: PdfMatrix(a: sw, b: 0, c: 0, d: sh, x: x, y: y)
        }
        if let text, !text.isEmpty { texts[kids.count] = stretch ? text : text.placed(x / w, (h - y - sh) / h, sw / w, sh / h) }
        let image = pdf.add(picture), content = pdf.add(PdfEntry(object: .dict([:]), stream: Data("q \(at.words) /Page Do Q".utf8)))
        kids.append(.ref(pdf.add(PdfEntry(object: .dict([
            "Type": .name("Page"), "Parent": .ref(tree), "MediaBox": PdfBox(x0: 0, y0: 0, x1: w, y1: h).object,
            "Resources": .dict(["XObject": .dict(["Page": .ref(image)])]), "Contents": .ref(content),
        ])))))
    }

    func write(to file: URL, step: () throws -> Void = {}) throws {
        pdf[tree] = PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array(kids), "Count": .int(kids.count)]))
        pdf.trailer["Root"] = .ref(pdf.add(PdfEntry(object: .dict(["Type": .name("Catalog"), "Pages": .ref(tree)]))))
        if !texts.isEmpty { try TextUnseen.write(texts, in: pdf, step: step) }
        try pdf.write(to: file, step: step)
    }
}

private extension TextPage {
    /// The same text on a larger page, of which it takes the part from [x], [y] with this width and height.
    func placed(_ x: Double, _ y: Double, _ w: Double, _ h: Double) -> TextPage {
        let lines = placed.enumerated().map { i, l in
            TextPart.piece(TextPiece(id: i, box: TextBox(x + l.box.left * w, y + l.box.top * h, x + l.box.right * w, y + l.box.bottom * h), text: l.text))
        }
        return TextPage(parts: lines, source: source, sure: sure)
    }
}
