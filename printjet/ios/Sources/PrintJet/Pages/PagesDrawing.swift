import CoreText
import ImageIO
import PDFKit
import UIKit

extension PagesPress {
    /// With the fonts of the app.
    static let phone = PagesPress(setter: .phone, words: { pages in
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 595, height: 842)).pdfData { out in
            for (lines, page) in pages {
                out.beginPage(withBounds: CGRect(x: 0, y: 0, width: page.width, height: page.height), pageInfo: [:])
                PagesLine.draw(lines, in: out.cgContext)
            }
        }
        return try PdfRaw(data)
    }, mark: { mark, page in
        try PdfCanvas.page(page) { cg in
            let font = mark.letters.face(mark.size), line = PagesLetters.line(mark.text, font, mark.colour.opacity(mark.opacity).ui)
            let width = CTLineGetTypographicBounds(line, nil, nil, nil), height = Double(font.ascender - font.descender)
            for at in mark.places(on: page, PdfSize(width: width, height: height)) {
                cg.saveGState()
                cg.translateBy(x: at.x, y: at.y)
                cg.rotate(by: PagesMark.angle * .pi / 180)
                PagesLetters.draw(line, in: cg, at: CGPoint(x: -width / 2, y: Double(font.ascender) - height / 2))
                cg.restoreGState()
            }
        }
    }, sheet: { sheet in
        let plain = PdfPicture(data: PagesPapers.sheet(sheet), isJpeg: false, width: PagesPapers.width, height: PagesPapers.height, parts: 3)
        return PictureShrinker.pack(plain, plain.width, plain.height, 0.9) ?? plain
    })
}

extension PagesSetter {
    static let phone = PagesSetter { text, letters in
        CTLineGetTypographicBounds(PagesLetters.line(text, letters.face(PagesLetters.measured), .black), nil, nil, nil) / PagesLetters.measured
    }
}

extension PagesLetters {
    /// Letters are measured this high: small ones are rounded.
    fileprivate static let measured = 100.0

    var name: PageFont { PageFont(rawValue: font) ?? .sans }

    func face(_ size: Double) -> UIFont { name.font(size, bold: bold, italic: italic) }

    fileprivate static func line(_ text: String, _ font: UIFont, _ colour: UIColor) -> CTLine {
        CTLineCreateWithAttributedString(NSAttributedString(string: text, attributes: [.font: font, NSAttributedString.Key(kCTForegroundColorAttributeName as String): colour.cgColor]))
    }

    /// In a context whose origin is the left upper corner; [at] is the line's left end, on its baseline.
    fileprivate static func draw(_ line: CTLine, in cg: CGContext, at: CGPoint) {
        cg.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
        cg.textPosition = at
        CTLineDraw(line, cg)
    }
}

extension PagesLine {
    /// The same on the screen and in the PDF, on a page [scale] times as large; its left upper corner is the origin.
    static func draw(_ lines: [PagesLine], in cg: CGContext, scale: Double = 1) {
        for l in lines {
            PagesLetters.draw(PagesLetters.line(l.text, l.letters.face(l.size * scale), l.colour.ui), in: cg, at: CGPoint(x: l.x * scale, y: l.baseline * scale))
        }
    }
}

/// Working copies of PDFs, and new pages. Slow: off the main thread.
enum PagesSources {
    /// The long edge of a page made of a picture: 300 dots an inch on A4.
    private static let edge = 3508.0

    private static func file(in folder: URL) -> URL { folder.appendingPathComponent(UUID().uuidString + ".pdf") }

    /// A copy to work on: without a password, and without what PrintJet put on its pages.
    static func open(_ doc: PDFDocument, unmark: Bool, in folder: URL) throws -> (URL, PagesFile.Found) {
        let raw = try PdfFile.raw(doc), to = file(in: folder)
        do {
            let found = try PagesFile.read(raw, unmark: unmark)
            try PdfFile.write(found.bare ?? raw, to: to)
            return (to, found)
        } catch is OddPdf { throw LibraryError("This PDF can't be changed. It may be damaged.") }
    }

    private static func part(_ shown: PdfSize, _ picture: PdfPicture? = nil, turn: Int = 0, in folder: URL) throws -> PagesPart {
        let to = file(in: folder)
        try PdfFile.write(PagesFile.page(shown, picture, turn: turn), to: to)
        return PagesPart(file: to, index: 0, width: shown.width, height: shown.height)
    }

    /// An upright white page.
    static func blank(_ size: PagesSize, in folder: URL) throws -> PagesPart { try part(size.upright, in: folder) }

    /// A page of a picture, in the picture's own shape and as large as fits on A4; nil if it can't be read.
    static func picture(_ from: URL, in folder: URL) throws -> PagesPart? {
        // A picture that is small enough goes in as it is.
        if let (jpeg, turn) = asItIs(from) {
            let size = PdfSize(width: Double(jpeg.width), height: Double(jpeg.height))
            return try part(PagesFile.size(for: turn % 180 == 0 ? size : PdfSize(width: size.height, height: size.width)), jpeg, turn: turn, in: folder)
        }
        guard let image = ScanImaging.load(from, maxPixels: Int(edge)), let jpeg = jpeg(image) else { return nil }
        return try part(PagesFile.size(for: PdfSize(width: Double(jpeg.width), height: Double(jpeg.height))), jpeg, in: folder)
    }

    /// What lies between [corners] on a page, straightened, as a picture on a page of the same size as there.
    static func straightened(_ from: PagesPart, _ corners: Corners, in folder: URL) throws -> PagesPart {
        let longest = max(from.width, from.height), dots = min(300 / 72, edge / longest)
        guard let page = PDFDocument(url: from.file)?.page(at: from.index), let image = DocText.image(of: page, edge: longest * dots),
              let flat = image.straightened(corners.scaled(dots), size: nil), let jpeg = jpeg(flat) else { throw LibraryError("This page can't be straightened. Try a frame that is less tilted.") }
        return try part(PdfSize(width: corners.size.width, height: corners.size.height), jpeg, in: folder)
    }

    /// A JPEG with usual colours, and how far it has to be turned; nil if the picture has to be drawn anew.
    private static func asItIs(_ file: URL) -> (PdfPicture, Int)? {
        guard let source = CGImageSourceCreateWithURL(file as CFURL, nil), CGImageSourceGetType(source) as String? == "public.jpeg",
              let said = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any], let turn = [1: 0, 3: 180, 6: 90, 8: 270][said[kCGImagePropertyOrientation] as? Int ?? 1],
              (said[kCGImagePropertyProfileName] as? String)?.contains("sRGB") ?? true,
              let data = (try? Data(contentsOf: file, options: .mappedIfSafe)).flatMap(PagesFile.bare), let (width, height, parts) = PdfShrinker.jpegSize(data),
              parts == 1 || parts == 3, Double(max(width, height)) <= edge * 1.2 else { return nil }
        return (PdfPicture(data: data, isJpeg: true, width: width, height: height, parts: parts), turn)
    }

    /// See-through parts become white, as paper is.
    private static func jpeg(_ image: CGImage) -> PdfPicture? {
        let format = UIGraphicsImageRendererFormat()
        (format.scale, format.opaque, format.preferredRange) = (1, true, .standard)
        let size = CGSize(width: image.width, height: image.height)
        let data = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.85) { out in
            UIColor.white.setFill()
            out.fill(CGRect(origin: .zero, size: size))
            UIImage(cgImage: image).draw(in: CGRect(origin: .zero, size: size))
        }
        guard let (width, height, parts) = PdfShrinker.jpegSize(data), parts == 1 || parts == 3 else { return nil }
        return PdfPicture(data: data, isJpeg: true, width: width, height: height, parts: parts)
    }
}

/**
 Pictures of the pages as they will be: cut, turned, on their paper and with their background, but
 without numbers and footer, which are drawn over them. Drawn one after the other, away from the main thread.
 */
actor PagesPictures {
    private final class Key: NSObject {
        let page: PagesPage
        let edge: Int

        init(_ page: PagesPage, _ edge: Int) { (self.page, self.edge) = (page.again(0), edge) }
        override var hash: Int { page.hashValue ^ edge }
        override func isEqual(_ other: Any?) -> Bool { (other as? Key).map { $0.page == page && $0.edge == edge } ?? false }
    }

    private var docs: [URL: PDFDocument] = [:]
    nonisolated(unsafe) private let made = NSCache<Key, UIImage>()

    init() { made.totalCostLimit = 120 << 20 }

    /// The picture if it is there already.
    nonisolated func ready(_ page: PagesPage, _ edge: Int) -> UIImage? { made.object(forKey: Key(page, edge)) }

    /// [edge]: the pixels of its longer side. Nil if the page can't be drawn, or nobody waits any more.
    func of(_ page: PagesPage, _ edge: Int) -> UIImage? {
        if let there = ready(page, edge) { return there }
        guard !Task.isCancelled, let image = autoreleasepool(invoking: { draw(page, edge) }) else { return nil }
        let picture = UIImage(cgImage: image)
        made.setObject(picture, forKey: Key(page, edge), cost: image.bytesPerRow * image.height)
        return picture
    }

    private func draw(_ p: PagesPage, _ edge: Int) -> CGImage? {
        let from = p.source, shown = p.shown, cut = p.cut
        if docs[from.file] == nil { docs[from.file] = PDFDocument(url: from.file) }
        guard let page = docs[from.file]?.page(at: from.index), shown.width > 0, shown.height > 0, cut.width > 0, cut.height > 0 else { return nil }
        let k = Double(edge) / max(shown.width, shown.height)
        var x = shown.width / cut.width, y = shown.height / cut.height
        if p.fit { (x, y) = (min(x, y), min(x, y)) }
        // What is cut away isn't seen, so the rest needs more dots.
        guard let whole = DocText.image(of: page, edge: min(4000, max(from.width, from.height) * k * max(x, y))) else { return nil }
        if p.crop == nil, p.turn == 0, p.size == nil, p.back == nil { return whole }

        let size = CGSize(width: max(1, (shown.width * k).rounded()), height: max(1, (shown.height * k).rounded()))
        guard let cg = CGContext(data: nil, width: Int(size.width), height: Int(size.height), bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
                                 bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        cg.interpolationQuality = .high
        cg.setFillColor(gray: 1, alpha: 1)
        cg.fill(CGRect(origin: .zero, size: size))
        // From here on in points, counted from the left upper corner.
        cg.translateBy(x: 0, y: size.height)
        cg.scaleBy(x: k, y: -k)
        cg.translateBy(x: (shown.width - cut.width * x) / 2, y: (shown.height - cut.height * y) / 2)
        cg.scaleBy(x: x, y: y)
        cg.clip(to: CGRect(x: 0, y: 0, width: cut.width, height: cut.height))
        switch p.turn {
        case 90: cg.translateBy(x: cut.width, y: 0)
        case 180: cg.translateBy(x: cut.width, y: cut.height)
        case 270: cg.translateBy(x: 0, y: cut.height)
        default: break
        }
        cg.rotate(by: Double(p.turn) * .pi / 180)
        if let crop = p.crop, crop.flat == nil { cg.translateBy(x: -crop.box.x0, y: -crop.box.y0) }
        // CGContext draws a picture upwards.
        cg.translateBy(x: 0, y: from.height)
        cg.scaleBy(x: 1, y: -1)
        cg.draw(whole, in: CGRect(x: 0, y: 0, width: from.width, height: from.height))
        if let back = p.back, let dots = cg.data {
            PagesPapers.replaceWhite(UnsafeMutableRawBufferPointer(start: dots, count: cg.bytesPerRow * cg.height), across: cg.width, down: cg.height, row: cg.bytesPerRow, with: back)
        }
        return cg.makeImage()
    }
}
