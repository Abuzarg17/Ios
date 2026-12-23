import UIKit
import ImageIO
import UniformTypeIdentifiers

/// One scanned page: a JPEG on disk (a 600 dpi A4 page is about 35 megapixels, so it is never
/// held decoded), a small thumbnail, and the turn the user gave it.
struct ScanPage: Identifiable, Equatable {
    let id = UUID()
    var file: URL
    var thumbnail: UIImage
    /// Pixel size as scanned, before [rotation].
    var pixels: CGSize
    var dpi: Int
    /// Clockwise quarter turns: 0, 90, 180 or 270.
    var rotation = 0

    static func == (a: ScanPage, b: ScanPage) -> Bool { a.id == b.id && a.rotation == b.rotation && a.file == b.file }

    /// Page size in points (1/72 in) after the turn.
    var points: CGSize {
        let w = pixels.width * 72 / CGFloat(max(dpi, 1)), h = pixels.height * 72 / CGFloat(max(dpi, 1))
        return rotation % 180 == 0 ? CGSize(width: w, height: h) : CGSize(width: h, height: w)
    }
}

/// File work for scanned pages, off the main thread: thumbnails, splitting a scanner's PDF into
/// page images, and building the PDF or JPEG files to save, share or print.
enum ScanFiles {

    /// Where this run's pages live. Emptied when PrintJet starts, so pages never pile up.
    static let folder: URL = {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("Scans", isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    static let exports: URL = {
        let dir = folder.appendingPathComponent("Export", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    /// A page from a JPEG (or PNG/TIFF) file; nil when it isn't a picture.
    static func page(image file: URL, dpi: Int) -> ScanPage? {
        guard let source = CGImageSourceCreateWithURL(file as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int, let h = props[kCGImagePropertyPixelHeight] as? Int,
              let thumb = thumbnail(source) else { return nil }
        // The file's own DPI when it has one that makes sense, else the one asked for.
        let own = (props[kCGImagePropertyDPIWidth] as? Double).map { Int($0.rounded()) } ?? 0
        let resolved = (75...1200).contains(own) && own != 72 ? own : dpi
        return ScanPage(file: file, thumbnail: thumb, pixels: CGSize(width: w, height: h), dpi: resolved)
    }

    private static func thumbnail(_ source: CGImageSource) -> UIImage? {
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            // Small enough that 50 pages stay under 40 MB.
            kCGImageSourceThumbnailMaxPixelSize: 360,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }

    /// A scanner that only sends PDF: each of its pages drawn to a JPEG, at no more than 300 dpi.
    static func pages(pdf file: URL, dpi: Int) -> [ScanPage] {
        guard let doc = CGPDFDocument(file as CFURL) else { return [] }
        let renderDPI = min(dpi, 300)
        var pages: [ScanPage] = []
        for n in 1...max(doc.numberOfPages, 1) {
            guard let pdfPage = doc.page(at: n) else { continue }
            autoreleasepool {
                let box = pdfPage.getBoxRect(.mediaBox)
                let scale = CGFloat(renderDPI) / 72
                let w = Int((box.width * scale).rounded()), h = Int((box.height * scale).rounded())
                guard w > 0, h > 0,
                      let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                                          space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
                else { return }
                ctx.setFillColor(CGColor(gray: 1, alpha: 1))
                ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
                ctx.scaleBy(x: scale, y: scale)
                ctx.translateBy(x: -box.minX, y: -box.minY)
                ctx.drawPDFPage(pdfPage)
                guard let image = ctx.makeImage() else { return }
                let out = folder.appendingPathComponent(UUID().uuidString).appendingPathExtension("jpg")
                guard writeJPEG(image, to: out, dpi: renderDPI), let page = page(image: out, dpi: renderDPI) else { return }
                pages.append(page)
            }
        }
        try? FileManager.default.removeItem(at: file)
        return pages
    }

    private static func writeJPEG(_ image: CGImage, to url: URL, dpi: Int) -> Bool {
        guard let dest = CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else { return false }
        CGImageDestinationAddImage(dest, image, [
            kCGImageDestinationLossyCompressionQuality: 0.85,
            kCGImagePropertyDPIWidth: dpi, kCGImagePropertyDPIHeight: dpi,
        ] as CFDictionary)
        return CGImageDestinationFinalize(dest)
    }

    // MARK: - Output

    static func baseName(_ date: Date = Date()) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd 'at' HH.mm.ss"
        return "Scan \(f.string(from: date))"
    }

    /**
     One PDF with every page at its real size, turned as the user set. The pages are drawn
     straight from their JPEG files, one at a time, so memory stays low however many there are.
     */
    static func makePDF(_ pages: [ScanPage], name: String) -> URL? {
        let url = exports.appendingPathComponent(name).appendingPathExtension("pdf")
        try? FileManager.default.removeItem(at: url)
        var box = CGRect(origin: .zero, size: pages.first?.points ?? CGSize(width: 595, height: 842))
        let info: [CFString: Any] = [kCGPDFContextCreator: "PrintJet", kCGPDFContextTitle: name]
        guard let ctx = CGContext(url as CFURL, mediaBox: &box, info as CFDictionary) else { return nil }
        for page in pages {
            autoreleasepool {
                guard let source = CGImageSourceCreateWithURL(page.file as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
                      let image = CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCache: false] as CFDictionary)
                else { return }
                var media = CGRect(origin: .zero, size: page.points)
                let mediaData = Data(bytes: &media, count: MemoryLayout<CGRect>.size) as CFData
                ctx.beginPDFPage([kCGPDFContextMediaBox: mediaData] as CFDictionary)
                // The image's own size, before the turn; the turn moves it onto the page.
                let w = page.rotation % 180 == 0 ? page.points.width : page.points.height
                let h = page.rotation % 180 == 0 ? page.points.height : page.points.width
                switch page.rotation {
                case 90:
                    ctx.translateBy(x: 0, y: w)
                    ctx.rotate(by: -.pi / 2)
                case 180:
                    ctx.translateBy(x: w, y: h)
                    ctx.rotate(by: .pi)
                case 270:
                    ctx.translateBy(x: h, y: 0)
                    ctx.rotate(by: .pi / 2)
                default:
                    break
                }
                ctx.interpolationQuality = .high
                ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
                ctx.endPDFPage()
            }
        }
        ctx.closePDF()
        return url
    }

    /// One JPEG per page. The scanner's file is copied as it is; a turned page gets the turn as
    /// its EXIF orientation, so nothing is compressed twice.
    static func makeJPEGs(_ pages: [ScanPage], name: String) -> [URL] {
        var urls: [URL] = []
        for (i, page) in pages.enumerated() {
            let url = exports.appendingPathComponent(pages.count == 1 ? name : "\(name) \(i + 1)").appendingPathExtension("jpg")
            try? FileManager.default.removeItem(at: url)
            if page.rotation == 0 {
                guard (try? FileManager.default.copyItem(at: page.file, to: url)) != nil else { continue }
                urls.append(url)
                continue
            }
            guard let source = CGImageSourceCreateWithURL(page.file as CFURL, nil),
                  let type = CGImageSourceGetType(source),
                  let dest = CGImageDestinationCreateWithURL(url as CFURL, type, 1, nil) else { continue }
            // EXIF: 6 shows the picture turned 90° clockwise, 3 180°, 8 270°.
            let orientation = [90: 6, 180: 3, 270: 8][page.rotation] ?? 1
            let options: [CFString: Any] = [kCGImageDestinationOrientation: orientation]
            var error: Unmanaged<CFError>?
            if CGImageDestinationCopyImageSource(dest, source, options as CFDictionary, &error) {
                urls.append(url)
            } else {
                // Not losslessly possible for this file: write it again with the orientation.
                guard let dest2 = CGImageDestinationCreateWithURL(url as CFURL, type, 1, nil) else { continue }
                CGImageDestinationAddImageFromSource(dest2, source, 0, [kCGImagePropertyOrientation: orientation] as CFDictionary)
                if CGImageDestinationFinalize(dest2) { urls.append(url) }
            }
        }
        return urls
    }

    static func clearExports() {
        try? FileManager.default.removeItem(at: exports)
        try? FileManager.default.createDirectory(at: exports, withIntermediateDirectories: true)
    }
}
