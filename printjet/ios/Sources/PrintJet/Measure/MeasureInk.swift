import UIKit

/// Draws a MeasureDrawing: on the screen, in a picture and in a PDF, where lines stay lines and words can be searched.
enum MeasureInk {
    /// The photo in [url], for Measure and Count, upright and at most [maxPixels] long. On white where one can be seen through: it would be black in a file. Off the main thread.
    static func photo(_ url: URL, maxPixels: Int) throws -> CGImage {
        guard let image = ScanImaging.load(url, maxPixels: maxPixels) else { throw LibraryError("This picture can't be read.") }
        if [.none, .noneSkipFirst, .noneSkipLast].contains(image.alphaInfo) { return image }
        let all = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let c = CGContext(data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { throw LibraryError("This photo is too big for this iPhone.") }
        c.setFillColor(red: 1, green: 1, blue: 1, alpha: 1)
        c.fill(all)
        c.draw(image, in: all)
        guard let flat = c.makeImage() else { throw LibraryError("This photo is too big for this iPhone.") }
        return flat
    }

    private static let line = UIColor(red: 0x49 / 255, green: 0x57 / 255, blue: 0x95 / 255, alpha: 1)
    private static let point = UIColor(red: 0x19 / 255, green: 0xB4 / 255, blue: 1, alpha: 1)

    /// With [dpi] dots an inch. Off the main thread.
    static func picture(_ d: MeasureDrawing, dpi: Double) -> UIImage {
        let size = CGSize(width: (d.size.width * dpi / 72).rounded(), height: (d.size.height * dpi / 72).rounded()), format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            ctx.cgContext.scaleBy(x: size.width / d.size.width, y: size.height / d.size.height)
            draw(d, ctx.cgContext)
        }
    }

    /// One page, or a picture if [to] ends in jpg.
    static func write(_ d: MeasureDrawing, to: URL) throws {
        if to.pathExtension == "jpg" {
            guard let jpeg = picture(d, dpi: 300).jpegData(compressionQuality: 0.9) else { throw LibraryError("The picture couldn't be made. The iPhone may be full.") }
            try jpeg.write(to: to)
        } else {
            try UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: d.size)).writePDF(to: to) { ctx in
                ctx.beginPage()
                draw(d, ctx.cgContext)
            }
        }
    }

    /// Into UIKit's current context, in points.
    private static func draw(_ d: MeasureDrawing, _ c: CGContext) {
        c.setFillColor(UIColor.white.cgColor)
        c.fill(CGRect(origin: .zero, size: d.size))
        c.setStrokeColor(line.cgColor)
        c.setLineWidth(1.5 * d.k)
        c.setLineCap(.round)
        for (a, b) in d.lines {
            c.move(to: a)
            c.addLine(to: b)
        }
        c.strokePath()
        c.setFillColor(point.cgColor)
        for p in d.points { c.fillEllipse(in: CGRect(x: p.x - 3 * d.k, y: p.y - 3 * d.k, width: 6 * d.k, height: 6 * d.k)) }

        for l in d.labels {
            let size = MeasureDrawing.letters * d.k, wide = words(l.words, .systemFont(ofSize: size)).size().width
            // A short line gets smaller words, down to what can still be read.
            let font = UIFont.systemFont(ofSize: size * min(1, max(0.6, l.room / max(1, wide)))), text = words(l.words, font), beside = MeasureDrawing.beside * d.k
            c.saveGState()
            c.translateBy(x: l.at.x, y: l.at.y)
            c.rotate(by: l.angle * .pi / 180)
            text.draw(at: CGPoint(x: -text.size().width / 2, y: l.above ? -beside - font.ascender : beside))
            c.restoreGState()
        }
        let font = UIFont.systemFont(ofSize: MeasureDrawing.letters * d.k, weight: .medium)
        for (i, line) in [d.total, d.area].compactMap({ $0 }).enumerated() {
            let text = words(line, font)
            text.draw(at: CGPoint(x: (d.size.width - text.size().width) / 2, y: d.totalsTop + Double(i) * d.totalsLine))
        }
    }

    private static func words(_ text: String, _ font: UIFont) -> NSAttributedString { NSAttributedString(string: text, attributes: [.font: font, .foregroundColor: UIColor.black]) }
}
