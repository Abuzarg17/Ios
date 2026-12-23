import PDFKit
import UIKit

/// What only an iPhone can run of Sign and Watermark, for ToolChecks. An L is the made-up signature: it shows when something is turned or mirrored.
@MainActor
enum SignatureChecks {
    static let all: [(String, @MainActor () async throws -> Void)] = [
        ("a drawn signature is cut to its ink, upright", drawing),
        ("a signature is lifted from its paper", lifting),
        ("a name is written in each hand", typing),
        ("a photo is turned, and cut in its frame", turning),
        ("a signature is found in a photo", finding),
        ("a signature stands upright on turned pages, in its colour", signing),
        ("a watermark is on its pages, and not in their text", marking),
    ]

    private static func need(_ right: Bool, _ otherwise: @autoclosure () -> String) throws { if !right { throw LibraryError(otherwise()) } }

    private static let letter: SignatureLine = {
        let corners = [CGPoint(x: 60, y: 20), CGPoint(x: 60, y: 160), CGPoint(x: 240, y: 160)]
        // Many points, as from a finger: the corner stays one.
        return SignatureLine(dots: zip(corners, corners.dropFirst()).flatMap { a, b in (0..<30).map { SignatureDot(x: a.x + (b.x - a.x) * CGFloat($0) / 29, y: a.y + (b.y - a.y) * CGFloat($0) / 29, width: 12) } })
    }()

    /// The brightness at a place, both from 0 to 1.
    private static func light(_ image: CGImage?, _ x: Double, _ y: Double) throws -> Int {
        guard let image, let seen = SignatureGrey(image) else { throw LibraryError("no picture") }
        return Int(seen.light[min(seen.height - 1, Int(y * Double(seen.height))) * seen.width + min(seen.width - 1, Int(x * Double(seen.width)))])
    }

    /// Ink in the two arms of the L, and none between them.
    private static func needL(_ image: CGImage?, _ what: String, dark: Int = 110) throws {
        let (up, corner, along, between) = try (light(image, 0.02, 0.2), light(image, 0.02, 0.97), light(image, 0.8, 0.97), light(image, 0.7, 0.3))
        try need(up < dark && corner < dark && along < dark && between > 200, "\(what), \(image.map { "\($0.width) by \($0.height)" } ?? ""): \(up), \(corner), \(along), \(between)")
    }

    private static func ink() throws -> CGImage {
        var pad = SignaturePad()
        pad.fit(CGSize(width: 300, height: 200))
        pad.add(letter)
        guard let ink = try SignatureDrawing.drawn(pad) else { throw LibraryError("nothing drawn") }
        return ink
    }

    private static func picture(_ size: CGSize, _ draw: (CGContext) -> Void) -> CGImage? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { draw($0.cgContext) }.cgImage
    }

    private static func drawing() throws {
        let ink = try ink()
        try needL(ink, "drawn")
        try need(abs(Double(ink.width) / Double(ink.height) - 192 / 152) < 0.05, "\(ink.width) by \(ink.height)")
        var pad = SignaturePad()
        pad.fit(CGSize(width: 300, height: 200))
        pad.add(letter)
        pad.add(SignatureLine(dots: [SignatureDot(x: 100, y: 160, width: 40), SignatureDot(x: 260, y: 160, width: 40)], erase: true))
        let left = try SignatureDrawing.drawn(pad)
        try need(left.map { $0.width < ink.width / 2 && $0.height > ink.height * 9 / 10 } == true, "after the eraser: \(left?.width ?? 0) by \(left?.height ?? 0)")
    }

    private static func lifting() throws {
        let paper = picture(CGSize(width: 600, height: 400)) { c in
            c.setFillColor(UIColor(red: 0.86, green: 0.84, blue: 0.78, alpha: 1).cgColor)
            c.fill(CGRect(x: 0, y: 0, width: 600, height: 400))
            c.scaleBy(x: 2, y: 2)
            SignatureLine.draw([letter], in: c, UIColor(red: 0.15, green: 0.2, blue: 0.5, alpha: 1), weight: 0.6)
        }
        guard let paper else { throw LibraryError("no paper") }
        try needL(try SignatureDrawing.fromPhoto(paper, SignatureMaking.Touch.usual), "lifted")
    }

    private static func typing() throws {
        for font in PageFont.allCases where font.isHandwriting {
            for bold in [0.0, 1.0] {
                let ink = try SignatureDrawing.typed("Robin Example of Sampletown", font, bold: bold), size = "\(ink?.width ?? 0) by \(ink?.height ?? 0)"
                try need(ink.map { $0.width > $0.height * 2 && $0.width < 2400 && $0.height > 40 } == true, "\(font.title), bold \(bold): \(size)")
            }
        }
        try need(try SignatureDrawing.typed("  ", .caveat, bold: 0) == nil, "a picture of nothing")
    }

    private static func turning() throws {
        let ink = try ink()
        guard let turned = SignatureDrawing.turned(ink, back: false) else { throw LibraryError("not turned") }
        // Clockwise, the long arm of the L is at the left and its corner above.
        let (corner, down, along) = try (light(turned, 0.03, 0.02), light(turned, 0.03, 0.8), light(turned, 0.8, 0.02))
        try need(turned.width == ink.height && corner < 110 && down < 110 && along < 110, "turned: \(corner), \(down), \(along)")
        try needL(SignatureDrawing.turned(turned, back: true), "turned back")
        // The frame around the short arm only.
        let arm = try SignatureDrawing.cut(ink, Corners(CGRect(x: 0, y: 0, width: CGFloat(ink.width) / 2, height: CGFloat(ink.height))), edge: 200)
        try need(max(arm.width, arm.height) == 200 && abs(arm.width - 200 * ink.width / 2 / ink.height) <= 2, "cut to \(arm.width) by \(arm.height)")
    }

    private static func finding() throws {
        let (photo, box) = SignatureDemo.photo(), found = try SignatureDrawing.find(in: photo)
        try need(found.count == 1 && found[0].intersects(box) && found[0].width > 300 && box.insetBy(dx: -60, dy: -60).contains(found[0]), "found \(found), there is one in \(box)")
    }

    /// A PDF of one page, [turn]ed, opened again after [draw] drew on it.
    private static func page(_ turn: Int, _ draw: (PdfRaw) throws -> Void) throws -> PDFDocument {
        let folder = ToolFolder.new(), from = folder.appendingPathComponent("from.pdf"), to = folder.appendingPathComponent("to.pdf")
        try DemoFiles.page([("A page", ["Some words to read."])]).write(to: from)
        let pdf = try PdfBinder.bind([PdfRaw(from)], [PagePlan(page: 0, turn: turn)], .first)
        try draw(pdf)
        try PdfFile.write(pdf, to: to)
        return try PdfFile.open(to)
    }

    private static func signing() throws {
        let own = try SignatureStore.save(try ink(), Argb(0xFFC6_2828))
        defer { try? SignatureStore.delete(own) }
        for turn in [0, 90, 270] {
            let doc = try page(turn) { pdf in
                try pdf.sign([SignatureStamp(id: 1, signature: own, page: 0, x: 0.5, y: 0.6, width: 0.4, color: own.color, origin: 1)]) { try $0.page() }
            }
            guard let page = doc.page(at: 0), let seen = DocText.image(of: page, edge: 1200) else { throw LibraryError("no page") }
            let size = CGSize(width: seen.width, height: seen.height), high = size.width * 0.4 * CGFloat(own.height) / CGFloat(own.width)
            try needL(seen.cropping(to: CGRect(x: size.width * 0.3, y: size.height * 0.6 - high / 2, width: size.width * 0.4, height: high)), "turned \(turn)", dark: 130)
        }
    }

    private static func marking() throws {
        var look = WatermarkLook()
        (look.text, look.opacity, look.color) = ("COPY", 1, .black)
        guard let tile = look.tile() else { throw LibraryError("no tile") }
        let word = try look.word()
        try need(abs(tile.size.width - word.size.width) < 0.1 && tile.size.width > 100 && tile.size.width < 200, "the word is \(tile.size)")
        func dark(_ doc: PDFDocument) throws -> Double {
            guard let page = doc.page(at: 0), let image = DocText.image(of: page, edge: 800), let seen = SignatureGrey(image) else { throw LibraryError("no page") }
            return Double(seen.light.filter { $0 < 100 }.count) / Double(seen.light.count)
        }
        let plain = try dark(try page(0) { _ in }), doc = try page(0) { try $0.mark(look, word: word.page, size: word.size) }, marked = try dark(doc), text = doc.string ?? ""
        try need(marked > plain + 0.05 && marked < 0.5, "\(plain) of the page is dark without it, \(marked) with it")
        try need(text.contains("words") && !text.contains("COPY"), "the text is “\(text)”")
    }
}
