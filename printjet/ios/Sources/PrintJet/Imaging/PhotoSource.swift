import Foundation
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

/**
 A photo to print, kept as its file and decoded only at the size a sheet needs.

 A 48 MP iPhone photo is about 200 MB once decoded, so a job never holds full photos: previews
 decode a screen-sized copy (cached), and printing decodes each photo at the paper's size at
 300 dpi, one at a time. Decoding uses ImageIO thumbnails, which apply the EXIF orientation and
 read HEIC, JPEG, PNG and ProRAW (DNG) without decoding the full image first. Pictures come out
 in sRGB, flattened on white, which is what printers expect.

 No UIKit here, so `Tests/PhotoMemory` runs it on a Mac.
 */
final class PhotoSource: @unchecked Sendable {

    /// Upright size in pixels (EXIF orientation applied).
    let pixelSize: CGSize
    private let file: URL?
    private let memory: CGImage?
    private let ownsFile: Bool
    /// Names this photo's previews in the shared cache.
    private let cacheKey = UUID().uuidString

    /// A photo file. With [ownsFile] the file is deleted when this goes (an imported copy).
    init?(file: URL, ownsFile: Bool) {
        guard let source = CGImageSourceCreateWithURL(file as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary),
              let props = CGImageSourceCopyPropertiesAtIndex(source, CGImageSourceGetPrimaryImageIndex(source), nil) as? [CFString: Any],
              let w = (props[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue,
              let h = (props[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue, w > 0, h > 0
        else {
            if ownsFile { try? FileManager.default.removeItem(at: file) }
            return nil
        }
        // Orientations 5 to 8 turn the picture a quarter.
        let orientation = (props[kCGImagePropertyOrientation] as? NSNumber)?.intValue ?? 1
        pixelSize = (5...8).contains(orientation) ? CGSize(width: h, height: w) : CGSize(width: w, height: h)
        self.file = file
        self.ownsFile = ownsFile
        memory = nil
    }

    /// A picture already in memory and upright (the passport sheet, screenshot samples).
    init(image: CGImage) {
        pixelSize = CGSize(width: image.width, height: image.height)
        memory = image
        file = nil
        ownsFile = false
    }

    deinit {
        if ownsFile, let file { try? FileManager.default.removeItem(at: file) }
    }

    private var longSide: Int { Int(max(pixelSize.width, pixelSize.height)) }

    // MARK: - Decoding

    /// The photo upright, in sRGB on white, with its long side at most [maxPixel] (never larger
    /// than the photo). Not cached; the caller decides how long it lives.
    func decode(maxPixel: Int) -> CGImage? {
        let target = max(1, min(maxPixel, longSide))
        let decoded: CGImage?
        if let memory {
            decoded = memory
        } else if let file {
            guard let source = CGImageSourceCreateWithURL(file as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: target,
                kCGImageSourceShouldCacheImmediately: true,
            ]
            decoded = CGImageSourceCreateThumbnailAtIndex(source, CGImageSourceGetPrimaryImageIndex(source), options as CFDictionary)
        } else {
            decoded = nil
        }
        guard let decoded else { return nil }
        return Self.sRGB(decoded, longSide: target)
    }

    /// Draws [image] into an 8-bit sRGB bitmap on white, [longSide] px on its long side. Colour
    /// matching from Display P3, HDR or 16-bit pictures happens in the draw.
    static func sRGB(_ image: CGImage, longSide: Int) -> CGImage? {
        let scale = min(1, CGFloat(longSide) / CGFloat(max(image.width, image.height)))
        let w = max(1, Int((CGFloat(image.width) * scale).rounded()))
        let h = max(1, Int((CGFloat(image.height) * scale).rounded()))
        let srgb = CGColorSpace(name: CGColorSpace.sRGB)!
        if w == image.width, h == image.height, image.colorSpace?.name == CGColorSpace.sRGB, image.bitsPerComponent == 8,
           [CGImageAlphaInfo.none, .noneSkipLast, .noneSkipFirst].contains(image.alphaInfo) {
            return image
        }
        guard let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: srgb,
                                  bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        ctx.interpolationQuality = .high
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
        return ctx.makeImage()
    }

    // MARK: - Previews

    /// Long side of the cached preview copy: enough for a sheet preview on screen.
    static let previewPixels = 1024
    /// The most a preview decodes (a poster tile zoomed in).
    static let previewMaxPixels = 3072

    private static let previews: NSCache<NSString, CGImageBox> = {
        let cache = NSCache<NSString, CGImageBox>()
        // The share extension has about 120 MB in all; the app has gigabytes.
        let inExtension = Bundle.main.bundleURL.pathExtension == "appex"
        cache.totalCostLimit = (inExtension ? 24 : 96) * 1024 * 1024
        return cache
    }()

    /// A screen-sized copy for previews, decoded once and cached. Call off the main thread.
    func preview(needing pixels: CGFloat) -> CGImage? {
        let bucket = pixels <= CGFloat(Self.previewPixels)
            ? Self.previewPixels
            : min(Self.previewMaxPixels, Int((pixels / 512).rounded(.up)) * 512)
        let size = min(bucket, longSide)
        let key = "\(cacheKey)-\(size)" as NSString
        if let hit = Self.previews.object(forKey: key) { return hit.image }
        guard let image = decode(maxPixel: size) else { return nil }
        Self.previews.setObject(CGImageBox(image), forKey: key, cost: image.bytesPerRow * image.height)
        return image
    }

    // MARK: - Printing

    /// Print resolution: 300 dpi.
    static let printPixelsPerPoint: CGFloat = 300 / 72
    /// The most a printed photo is decoded at (a poster made of 4 sheets still gets ~300 dpi).
    static let printMaxPixels = 6000

    /// The photo for the printed page, decoded at [pixels] on its long side and kept as JPEG,
    /// which a PDF carries as it is: a page holds a few MB instead of the decoded bitmap.
    func printImage(needing pixels: CGFloat) -> CGImage? {
        let size = min(Self.printMaxPixels, Int((pixels / 256).rounded(.up)) * 256)
        return autoreleasepool { () -> CGImage? in
            guard let bitmap = decode(maxPixel: size) else { return nil }
            return Self.jpeg(bitmap) ?? bitmap
        }
    }

    static func jpeg(_ image: CGImage, quality: CGFloat = 0.92) -> CGImage? {
        let data = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(data as CFMutableData, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        guard CGImageDestinationFinalize(dest), let provider = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(jpegDataProviderSource: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }
}

final class CGImageBox {
    let image: CGImage
    init(_ image: CGImage) { self.image = image }
}

/**
 Where a sheet is being drawn, so photos are decoded at the right size: the screen (cached
 previews) or the printed page (300 dpi, JPEG, the last few kept so copies and repeated passport
 photos decode once and share one image in the PDF).
 */
final class PhotoDrawing {
    enum Target { case screen, print }
    let target: Target
    /// Pixels per point of the sheet.
    let pixelsPerPoint: CGFloat
    private var recent: [(PhotoSource, Int, CGImage)] = []

    init(target: Target, pixelsPerPoint: CGFloat) {
        self.target = target
        self.pixelsPerPoint = pixelsPerPoint
    }

    static func print() -> PhotoDrawing { PhotoDrawing(target: .print, pixelsPerPoint: PhotoSource.printPixelsPerPoint) }

    /// The picture of [photo] for a box of [rect] points.
    func image(_ photo: PhotoSource, for rect: CGSize) -> CGImage? {
        let pixels = max(rect.width, rect.height) * pixelsPerPoint
        switch target {
        case .screen:
            return photo.preview(needing: pixels)
        case .print:
            let bucket = Int((pixels / 256).rounded(.up))
            if let hit = recent.first(where: { $0.0 === photo && $0.1 == bucket }) { return hit.2 }
            guard let image = photo.printImage(needing: pixels) else { return nil }
            recent.append((photo, bucket, image))
            if recent.count > 6 { recent.removeFirst() }
            return image
        }
    }

    /// Draws [photo] filling [rect] in a context whose y axis points down (UIKit's).
    func draw(_ photo: PhotoSource, in rect: CGRect, cg: CGContext) {
        guard let image = image(photo, for: rect.size) else { return }
        cg.saveGState()
        cg.translateBy(x: rect.minX, y: rect.maxY)
        cg.scaleBy(x: 1, y: -1)
        cg.interpolationQuality = .high
        cg.draw(image, in: CGRect(origin: .zero, size: rect.size))
        cg.restoreGState()
    }
}

/// Writes a PDF straight to a file, page by page, in UIKit's coordinates (origin top-left).
enum PDFStream {
    static func write(to url: URL, pageSize: CGSize, pages: Int, draw: (Int, CGContext) -> Void) throws {
        // Written next to [url] and moved over it once complete, so a half-written job never
        // replaces a whole one.
        let part = url.appendingPathExtension("part")
        try? FileManager.default.removeItem(at: part)
        var box = CGRect(origin: .zero, size: pageSize)
        guard let ctx = CGContext(part as CFURL, mediaBox: &box, [kCGPDFContextCreator: "PrintJet"] as CFDictionary) else {
            throw CocoaError(.fileWriteUnknown)
        }
        for i in 0..<pages {
            // Cancel print (the task drawing this was cancelled): the half-written file goes.
            if Task.isCancelled {
                ctx.closePDF()
                try? FileManager.default.removeItem(at: part)
                throw CancellationError()
            }
            autoreleasepool {
                ctx.beginPDFPage(nil)
                ctx.saveGState()
                ctx.translateBy(x: 0, y: pageSize.height)
                ctx.scaleBy(x: 1, y: -1)
                draw(i, ctx)
                ctx.restoreGState()
                ctx.endPDFPage()
            }
        }
        ctx.closePDF()
        try? FileManager.default.removeItem(at: url)
        try FileManager.default.moveItem(at: part, to: url)
    }
}

/// Lets only a few previews decode at once, so picking 20 photos doesn't decode 20 together.
actor DecodeGate {
    static let previews = DecodeGate(2)
    private var free: Int
    private var waiting: [CheckedContinuation<Void, Never>] = []

    init(_ count: Int) { free = count }

    func enter() async {
        if free > 0 { free -= 1; return }
        await withCheckedContinuation { waiting.append($0) }
    }

    func leave() {
        if waiting.isEmpty { free += 1 } else { waiting.removeFirst().resume() }
    }

    /// Runs [work] off the main thread once there's room. nil if the caller was cancelled
    /// while waiting (the preview scrolled away).
    func run<T>(_ work: @escaping @Sendable () -> T) async -> T? {
        await enter()
        defer { leave() }
        if Task.isCancelled { return nil }
        return await Self.background(work)
    }

    /// Runs [work] on a background queue and returns its result.
    static func background<T>(_ work: @escaping @Sendable () -> T) async -> T {
        await withCheckedContinuation { done in
            DispatchQueue.global(qos: .userInitiated).async { done.resume(returning: work()) }
        }
    }
}

/// Imported photo files, in a folder emptied once per launch (copies left by an earlier run).
enum PhotoFiles {
    static let folder: URL = {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PrintJetPhotos", isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    static func newURL(extension ext: String) -> URL {
        folder.appendingPathComponent(UUID().uuidString).appendingPathExtension(ext.isEmpty ? "img" : ext)
    }

    /// Copies (or clones, on APFS) a file the app may lose access to.
    static func copy(_ url: URL) -> URL? {
        let dest = newURL(extension: url.pathExtension)
        do { try FileManager.default.copyItem(at: url, to: dest); return dest } catch { return nil }
    }
}
