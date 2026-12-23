import CoreText
import UIKit

/// Draws a count: the marks on the photo, and the page that is saved.
enum CountInk {
    static let blue = UIColor(red: 0x1A / 255, green: 0x73 / 255, blue: 0xE8 / 255, alpha: 1)
    /// Of the words on the page, and free around a number in its mark.
    private static let letters = 15.0, free = 3.0

    /// A small copy of [image] as numbers, for CountFinder. Off the main thread.
    static func pixels(_ image: CGImage, _ k: Double) throws -> CountPixels {
        let w = max(1, Int((Double(image.width) * k).rounded())), h = max(1, Int((Double(image.height) * k).rounded()))
        var bytes = [UInt8](repeating: 255, count: w * h * 4)
        let done = bytes.withUnsafeMutableBytes { raw -> Bool in
            guard let space = CGColorSpace(name: CGColorSpace.sRGB),
                  let c = CGContext(data: raw.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return false }
            c.interpolationQuality = .high
            c.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard done else { throw LibraryError("This photo is too big for this iPhone.") }
        return CountPixels(width: w, height: h, rgba: bytes)
    }

    /// The page as a picture, [edge] pixels long. Off the main thread.
    static func picture(_ page: CountPage, _ photo: CGImage, _ marks: [CountMark], edge: Double) -> UIImage {
        let l = page.layout(photo: CGSize(width: photo.width, height: photo.height), total: marks.count), k = edge / max(l.size.width, l.size.height), format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: CGSize(width: (l.size.width * k).rounded(), height: (l.size.height * k).rounded()), format: format).image { ctx in
            ctx.cgContext.scaleBy(x: k, y: k)
            paper(l, ctx.cgContext)
            UIImage(cgImage: photo).draw(in: l.photo)
            if page.showsMarks { draw(marks, on: l.photo, photo, l.k, ctx.cgContext) }
            words(l, marks.count)
        }
    }

    /// One page, on which the total can be searched. The marks are in its picture: their numbers aren't text.
    static func write(_ page: CountPage, _ photo: CGImage, _ marks: [CountMark], to: URL) throws {
        let size = CGSize(width: photo.width, height: photo.height), l = page.layout(photo: size, total: marks.count), format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        let jpeg = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.85) { ctx in
            let all = CGRect(origin: .zero, size: size)
            UIImage(cgImage: photo).draw(in: all)
            if page.showsMarks { draw(marks, on: all, photo, l.k * size.width / l.photo.width, ctx.cgContext) }
        }
        guard let picture = UIImage(data: jpeg) else { throw LibraryError("The page couldn't be made. The iPhone may be full.") }
        try UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: l.size)).writePDF(to: to) { ctx in
            ctx.beginPage()
            paper(l, ctx.cgContext)
            picture.draw(in: l.photo)
            words(l, marks.count)
        }
    }

    private static func paper(_ l: CountPage.Layout, _ c: CGContext) {
        c.setFillColor(UIColor.white.cgColor)
        c.fill(CGRect(origin: .zero, size: l.size))
    }

    private static func words(_ l: CountPage.Layout, _ total: Int) {
        func put(_ text: String, _ size: Double, _ at: CGPoint) {
            let s = NSAttributedString(string: text, attributes: [.font: UIFont.systemFont(ofSize: size), .foregroundColor: UIColor.black])
            s.draw(at: CGPoint(x: at.x - s.size().width / 2, y: at.y))
        }
        put("Objects:", CountPage.label * l.k, l.words)
        put("\(total)", CountPage.number * l.k, l.total)
    }

    /// In white around [middle], with a dark edge, so that it can be read on anything. The edge is drawn along the
    /// digits' own outlines: text with a stroke has pointed corners, which stick out of a 1 or a 2 like thorns.
    static func number(_ words: String, _ font: UIFont, _ middle: CGPoint, _ c: CGContext) {
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: words, attributes: [.font: font])), wide = CTLineGetTypographicBounds(line, nil, nil, nil)
        // Text counts upwards from its base line, UIKit downwards.
        let from = CGPoint(x: middle.x - wide / 2, y: middle.y - font.lineHeight / 2 + font.ascender), outlines = CGMutablePath()
        for run in CTLineGetGlyphRuns(line) as? [CTRun] ?? [] {
            let count = CTRunGetGlyphCount(run), all = CFRange(location: 0, length: 0)
            var glyphs = [CGGlyph](repeating: 0, count: count), places = [CGPoint](repeating: .zero, count: count)
            CTRunGetGlyphs(run, all, &glyphs)
            CTRunGetPositions(run, all, &places)
            for (glyph, place) in zip(glyphs, places) {
                guard let outline = CTFontCreatePathForGlyph(font as CTFont, glyph, nil) else { continue }
                outlines.addPath(outline, transform: CGAffineTransform(a: 1, b: 0, c: 0, d: -1, tx: from.x + place.x, ty: from.y - place.y))
            }
        }
        c.saveGState()
        c.setLineJoin(.round)
        c.setLineCap(.round)
        c.setLineWidth(font.pointSize * 0.2)
        c.setStrokeColor(UIColor.black.withAlphaComponent(0.7).cgColor)
        c.addPath(outlines)
        c.strokePath()
        c.setFillColor(UIColor.white.cgColor)
        c.addPath(outlines)
        c.fillPath()
        c.restoreGState()
    }

    /// [k]: how large a point of a page 400 wide is here.
    private static func draw(_ marks: [CountMark], on place: CGRect, _ photo: CGImage, _ k: Double, _ c: CGContext) {
        let scale = place.width / Double(photo.width), numbers = CountPage.numbersFit(marks, scale: scale / k, letters: letters, free: free)
        c.saveGState()
        // One near the photo's edge would reach over the paper and the total.
        c.clip(to: place)
        c.setStrokeColor(blue.cgColor)
        c.setLineWidth(k)
        for m in marks {
            c.addLines(between: m.corners.map { CGPoint(x: place.minX + $0.x * scale, y: place.minY + $0.y * scale) })
            c.closePath()
        }
        c.strokePath()
        for (i, m) in marks.enumerated() {
            let at = CGPoint(x: place.minX + m.x * scale, y: place.minY + m.y * scale)
            if numbers {
                let font = UIFont.systemFont(ofSize: letters * k, weight: .bold)
                number("\(i + 1)", font, at, c)
            } else {
                for (r, color) in [(4.0, UIColor.white), (3.0, blue)] {
                    c.setFillColor(color.cgColor)
                    c.fillEllipse(in: CGRect(x: at.x - r * k, y: at.y - r * k, width: 2 * r * k, height: 2 * r * k))
                }
            }
        }
        c.restoreGState()
    }
}
