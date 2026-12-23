import CoreText
import UIKit

extension SignatureLine {
    /// Draws the lines one after the other; what the eraser goes over becomes see-through again. The pen's lines are [weight] times as thick. [only]: nothing outside of it is needed.
    static func draw(_ lines: [SignatureLine], in c: CGContext, _ colour: UIColor, weight: CGFloat, only: CGRect? = nil) {
        c.saveGState()
        defer { c.restoreGState() }
        c.setLineCap(.round)
        c.setStrokeColor(colour.cgColor)
        for line in lines {
            c.setBlendMode(line.erase ? .clear : .normal)
            let thick = line.erase ? 1 : weight, dots = line.smooth
            // A dot is a line that goes nowhere, but for its round ends.
            for (a, b) in dots.count == 1 ? [(dots[0], dots[0])] : Array(zip(dots, dots.dropFirst())) {
                let width = (a.width + b.width) / 2 * thick
                if let only, !only.intersects(CGRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(a.x - b.x), height: abs(a.y - b.y)).insetBy(dx: -width, dy: -width)) { continue }
                c.setLineWidth(width)
                c.move(to: CGPoint(x: a.x, y: a.y))
                c.addLine(to: CGPoint(x: b.x, y: b.y))
                c.strokePath()
            }
        }
    }
}

extension SignatureGrey {
    /// What is see-through in the picture counts as white.
    init?(_ image: CGImage) {
        let w = image.width, h = image.height, box = CGRect(x: 0, y: 0, width: w, height: h)
        guard let c = Self.canvas(w, h), let data = c.data else { return nil }
        c.setFillColor(UIColor.white.cgColor)
        c.fill(box)
        c.draw(image, in: box)
        let bytes = data.assumingMemoryBound(to: UInt8.self)
        let light = (0..<(w * h)).map { i in
            let p = bytes + i * 4
            return UInt8((Int(p[0]) * 77 + Int(p[1]) * 150 + Int(p[2]) * 29) >> 8)
        }
        self.init(light: light, width: w, height: h)
    }

    /// For red, green, blue and opacity, 8 bits each, see-through at first; the first row in its memory is the upper one.
    fileprivate static func canvas(_ width: Int, _ height: Int) -> CGContext? {
        guard width > 0, height > 0, let colours = CGColorSpace(name: CGColorSpace.sRGB) else { return nil }
        return CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: colours, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    }
}

/// Makes signatures from drawing, typing and photos: black ink on nothing, cut to the ink. Not on the main thread.
enum SignatureDrawing {
    /// What was drawn on the pad, [over] the ink of a photo if there is one; nil if nothing is left of it.
    static func drawn(_ pad: SignaturePad, weight: CGFloat = 1, over photo: CGImage? = nil) throws -> CGImage? {
        guard pad.size.width > 0, pad.size.height > 0, photo != nil || pad.hasInk else { return nil }
        let room = SignatureLine.room(pad.lines, pad.size, weight: weight)
        // On a pad of the screen's points there is more to see than one pixel each.
        let k = photo == nil ? min(4, 2400 / max(room.width, room.height)) : 1
        return try inked(CGSize(width: room.width * k, height: room.height * k), least: photo == nil ? 1 : 3) { c in
            c.scaleBy(x: k, y: k)
            c.translateBy(x: -room.minX, y: -room.minY)
            if let photo { UIImage(cgImage: photo).draw(in: CGRect(origin: .zero, size: pad.size)) }
            SignatureLine.draw(pad.lines, in: c, .black, weight: weight)
        }
    }

    /// A name in a handwriting font; [bold] 0 (as the font is) to 1.
    static func typed(_ name: String, _ font: PageFont, bold: CGFloat) throws -> CGImage? {
        let size: CGFloat = 200, wide = SignatureWords(name, font.font(size)).size.width
        guard wide > 0 else { return nil }
        let words = SignatureWords(name, font.font(min(size, size * 1800 / wide)))
        return try inked(words.room, least: 1) { words.draw(in: $0, .black, bolder: words.fontSize * 0.04 * bold) }
    }

    /// The ink in a photo of a signature on paper, as large as the photo. [strength] 0 to 1 takes in fainter ink.
    static func lifted(_ photo: CGImage, _ strength: Double) throws -> CGImage? {
        guard let ink = try SignatureGrey(photo)?.ink(strength), let c = SignatureGrey.canvas(photo.width, photo.height), let data = c.data else { return nil }
        // Black, so only the opacity is to be set.
        let bytes = data.assumingMemoryBound(to: UInt8.self)
        for (i, a) in ink.enumerated() { bytes[i * 4 + 3] = a }
        return c.makeImage()
    }

    /// The same, cut to the ink; nil when there is none.
    static func fromPhoto(_ photo: CGImage, _ strength: Double) throws -> CGImage? {
        guard let ink = try lifted(photo, strength) else { return nil }
        return try inked(CGSize(width: ink.width, height: ink.height), least: 3) { _ in UIImage(cgImage: ink).draw(at: .zero) }
    }

    /// Draws as in UIKit, and cuts to what is drawn.
    private static func inked(_ size: CGSize, least: Int, _ draw: (CGContext) -> Void) throws -> CGImage? {
        try Task.checkCancellation()
        let width = Int(size.width.rounded(.up)), height = Int(size.height.rounded(.up))
        guard let c = SignatureGrey.canvas(width, height), let data = c.data else { throw LibraryError("This picture is too big for this iPhone. Choose a smaller one.") }
        c.translateBy(x: 0, y: CGFloat(height))
        c.scaleBy(x: 1, y: -1)
        UIGraphicsPushContext(c)
        draw(c)
        UIGraphicsPopContext()
        let bytes = data.assumingMemoryBound(to: UInt8.self)
        let ink = (0..<(width * height)).map { bytes[$0 * 4 + 3] }
        return SignatureGrey.inked(ink, width: width, least: least).flatMap { c.makeImage()?.cropping(to: $0) }
    }

    // MARK: - Photos

    /// Long edge of the photo worked with: a signature a sixth of a page wide still has some 500 pixels.
    static let photoEdge = 3200
    /// A picture with a side shorter than this has no signature worth using.
    private static let smallest = 50
    static let unreadable = "This picture can't be read. Choose another one."

    /// The picture in [file], upright and on white, made smaller while it is read.
    static func photo(_ file: URL) throws -> CGImage {
        guard let source = PhotoSource(file: file, ownsFile: false), let image = ScanImaging.load(file, maxPixels: photoEdge) else { throw LibraryError(unreadable) }
        if min(source.pixelSize.width, source.pixelSize.height) < CGFloat(smallest) { throw LibraryError("This picture is too small. Choose one of at least \(smallest) by \(smallest) pixels.") }
        if [.none, .noneSkipFirst, .noneSkipLast].contains(image.alphaInfo) { return image }
        guard let c = SignatureGrey.canvas(image.width, image.height) else { throw LibraryError(unreadable) }
        let box = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        c.setFillColor(UIColor.white.cgColor)
        c.fill(box)
        c.draw(image, in: box)
        return c.makeImage() ?? image
    }

    /// What is in the frame, straight, at most [edge] pixels long.
    static func cut(_ photo: CGImage, _ frame: Corners, edge: CGFloat) throws -> CGImage {
        let size = frame.size, k = min(1, edge / max(size.width, size.height))
        guard let out = photo.straightened(frame, size: CGSize(width: size.width * k, height: size.height * k)) else { throw LibraryError("The signature can't be cut out. Try another frame.") }
        return out
    }

    /// Signatures in [picture], in its pixels, in reading order.
    static func find(in picture: CGImage) throws -> [CGRect] {
        let k = min(1, CGFloat(SignatureFinder.edge) / CGFloat(max(picture.width, picture.height)))
        let small = k < 1 ? scaled(picture, k) : picture
        guard let grey = SignatureGrey(small) else { return [] }
        try Task.checkCancellation()
        let paper = PaperFinder.find(small)
        let whole = CGRect(x: 0, y: 0, width: picture.width, height: picture.height)
        return try SignatureFinder.find(grey, paper: paper?.all).map { CGRect(x: $0.minX / k, y: $0.minY / k, width: $0.width / k, height: $0.height / k).integral.intersection(whole) }
    }

    private static func scaled(_ image: CGImage, _ k: CGFloat) -> CGImage {
        let width = max(1, Int((CGFloat(image.width) * k).rounded())), height = max(1, Int((CGFloat(image.height) * k).rounded()))
        guard let c = SignatureGrey.canvas(width, height) else { return image }
        c.interpolationQuality = .high
        c.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        return c.makeImage() ?? image
    }

    /// A quarter turn clockwise, or back.
    static func turned(_ image: CGImage, back: Bool) -> CGImage? {
        let width = CGFloat(image.height), height = CGFloat(image.width)
        guard let c = SignatureGrey.canvas(image.height, image.width) else { return nil }
        // Here the origin is below: clockwise is the negative way round.
        c.translateBy(x: back ? width : 0, y: back ? 0 : height)
        c.rotate(by: back ? .pi / 2 : -.pi / 2)
        c.draw(image, in: CGRect(x: 0, y: 0, width: height, height: width))
        return c.makeImage()
    }
}

/**
 A line of text as outlines: sharp at any size, bolder if asked, and no text that would turn up between
 the words of the page. What has no outlines, such as an emoji, is drawn as the iPhone does it.
 */
struct SignatureWords {
    private let text: NSAttributedString
    private let outline: CGMutablePath?
    private let ascent: CGFloat
    let fontSize: CGFloat
    /// Of the letters' own boxes.
    let size: CGSize

    /// Handwriting fonts swing far outside their letters' boxes.
    private var space: CGFloat { fontSize }
    /// With the space around, the same on all sides.
    var room: CGSize { CGSize(width: size.width + 2 * space, height: size.height + 2 * space) }

    init(_ words: String, _ font: UIFont) {
        text = NSAttributedString(string: words.trimmingCharacters(in: .whitespacesAndNewlines), attributes: [.font: font])
        fontSize = font.pointSize
        let line = CTLineCreateWithAttributedString(text)
        var (up, down) = (CGFloat(0), CGFloat(0))
        let width = CTLineGetTypographicBounds(line, &up, &down, nil)
        (ascent, size) = (up, CGSize(width: width, height: up + down))
        outline = Self.outline(line)
    }

    /// Into UIKit's present context, the left upper corner of [room] at 0.
    func draw(in c: CGContext, _ colour: UIColor, bolder: CGFloat = 0) {
        guard let outline else {
            let all = NSMutableAttributedString(attributedString: text)
            all.addAttribute(.foregroundColor, value: colour, range: NSRange(location: 0, length: all.length))
            return all.draw(at: CGPoint(x: space, y: space))
        }
        c.saveGState()
        c.translateBy(x: space, y: space + ascent)
        c.scaleBy(x: 1, y: -1)
        c.addPath(outline)
        c.setFillColor(colour.cgColor)
        c.setStrokeColor(colour.cgColor)
        c.setLineWidth(bolder)
        c.setLineJoin(.round)
        c.drawPath(using: bolder > 0 ? .fillStroke : .fill)
        c.restoreGState()
    }

    /// Nil if a letter is a picture.
    private static func outline(_ line: CTLine) -> CGMutablePath? {
        let path = CGMutablePath()
        for run in CTLineGetGlyphRuns(line) as? [CTRun] ?? [] {
            guard let font = (CTRunGetAttributes(run) as NSDictionary)[kCTFontAttributeName as String] else { return nil }
            let look = font as! CTFont, count = CTRunGetGlyphCount(run)
            if CTFontGetSymbolicTraits(look).contains(.traitColorGlyphs) { return nil }
            var glyphs = [CGGlyph](repeating: 0, count: count), places = [CGPoint](repeating: .zero, count: count)
            CTRunGetGlyphs(run, CFRange(location: 0, length: 0), &glyphs)
            CTRunGetPositions(run, CFRange(location: 0, length: 0), &places)
            for (glyph, at) in zip(glyphs, places) {
                // A space has none.
                if let letter = CTFontCreatePathForGlyph(look, glyph, nil) { path.addPath(letter, transform: CGAffineTransform(translationX: at.x, y: at.y)) }
            }
        }
        return path
    }
}

extension Signature {
    /// As a one-page PDF with nothing beside it, to be drawn on pages.
    func page() throws -> PdfRaw {
        guard let ink = picture() else { throw LibraryError("A signature can't be read. Remove it from the page and place another one.") }
        return try PdfCanvas.page(PdfSize(width: Double(width), height: Double(height))) { _ in ink.draw(in: CGRect(x: 0, y: 0, width: width, height: height)) }
    }
}

/// The text of a watermark once, as a picture for the screen, with space around; [size] is that of the text alone, in points.
struct WatermarkTile {
    var picture: UIImage
    var size: CGSize
}

extension WatermarkLook {
    /// The plain fonts are bold, as on Android.
    private var written: SignatureWords { SignatureWords(words, (PageFont(rawValue: face) ?? .sans).font(size, bold: true)) }

    /// The text once, for `PdfRaw.mark`, and how large it is.
    func word() throws -> (page: PdfRaw, size: PdfSize) {
        let letters = written
        return (try PdfCanvas.page(PdfSize(width: letters.room.width, height: letters.room.height)) { letters.draw(in: $0, color.ui) }, PdfSize(width: letters.size.width, height: letters.size.height))
    }

    /// Nil without a text.
    func tile() -> WatermarkTile? {
        let letters = written, format = UIGraphicsImageRendererFormat()
        guard letters.size.width > 0 else { return nil }
        format.scale = min(3, 2400 / letters.room.width)
        return WatermarkTile(picture: UIGraphicsImageRenderer(size: letters.room, format: format).image { letters.draw(in: $0.cgContext, color.ui) }, size: letters.size)
    }
}
