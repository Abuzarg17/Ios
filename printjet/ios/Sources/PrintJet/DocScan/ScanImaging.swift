import UIKit
import CoreImage
import ImageIO
import UniformTypeIdentifiers

/**
 Pictures for scanned pages: taking them in, for the screen, for reading, and in the document. Off the
 main thread, one full-size page at a time: a photo of 12 megapixels takes 48 MB while it is open.
 */
enum ScanImaging {

    /// Long edge of a page taken for another tool: about 200 dpi on A4, enough for small print.
    static let storedPixels = 2400

    /// The math runs on the stored sRGB values (no colour management), so the thresholds below
    /// mean the same on every page and every screen.
    static let context = CIContext(options: [
        .workingColorSpace: NSNull(),
        .cacheIntermediates: false,
    ])

    private static let srgb = CGColorSpace(name: CGColorSpace.sRGB)!

    // MARK: - Storing pages

    /// Writes [image] (one page from the camera) to [folder] as a JPEG, its long side [edge] at most. Returns its URL.
    static func store(_ image: UIImage, in folder: URL, edge: Int = storedPixels) -> URL? {
        let size = image.size
        guard size.width > 0, size.height > 0 else { return nil }
        let long = max(size.width * image.scale, size.height * image.scale)
        let scale = min(1, CGFloat(edge) / long)
        let target = CGSize(width: (size.width * image.scale * scale).rounded(),
                            height: (size.height * image.scale * scale).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        let data = UIGraphicsImageRenderer(size: target, format: format).jpegData(withCompressionQuality: 0.92) { _ in
            image.draw(in: CGRect(origin: .zero, size: target))
        }
        let url = folder.appendingPathComponent(UUID().uuidString + ".jpg")
        do {
            try data.write(to: url, options: .atomic)
            return url
        } catch {
            return nil
        }
    }

    /// Decodes a stored page at most [maxPixels] on the long edge, without decoding it at full size first. [page]: of a file with several.
    static func load(_ url: URL, maxPixels: Int, page: Int = 0) -> CGImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixels,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, page, options as CFDictionary)
    }

    // MARK: - A picture of another tool

    /// [image] turned by [turns] quarter turns clockwise; `render` gives it its [filter].
    static func process(_ image: CGImage, filter: ScanFilter, turns: Int) -> CIImage {
        let ci = CIImage(cgImage: image).oriented(orientation(turns))
        return ci.transformed(by: CGAffineTransform(translationX: -ci.extent.minX, y: -ci.extent.minY))
    }

    private static func orientation(_ turns: Int) -> CGImagePropertyOrientation {
        switch ((turns % 4) + 4) % 4 {
        case 1: .right
        case 2: .down
        case 3: .left
        default: .up
        }
    }

    static func render(_ ci: CIImage, filter: ScanFilter) -> CGImage? {
        guard let image = context.createCGImage(ci, from: ci.extent, format: .RGBA8, colorSpace: srgb) else { return nil }
        guard filter != .original, let raster = raster(image, image.width, image.height) else { return image }
        return picture(ScanFilters.apply(raster, decided(ScanLook(filter: filter), raster)))
    }

    /// The look with Auto colour decided for a page that looks like [raster].
    private static func decided(_ look: ScanLook, _ raster: ScanRaster) -> ScanLook {
        guard look.filter == .auto else { return look }
        return ScanLook(filter: ScanSmall(raster).isColourful ? .original : .blackWhite, strength: look.strength, texture: look.texture)
    }

    // MARK: - Pixels

    private static let layout = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue

    private static func canvas(_ r: ScanRaster) -> CGContext? {
        CGContext(data: r.pixels, width: r.width, height: r.height, bitsPerComponent: 8, bytesPerRow: r.width * 4, space: srgb, bitmapInfo: layout)
    }

    /// [image] drawn [width] by [height] pixels large. What is see-through in it is white, as on paper.
    static func raster(_ image: CGImage, _ width: Int, _ height: Int) -> ScanRaster? {
        let r = ScanRaster(width: width, height: height, filled: 0xFFFF_FFFF)
        guard let c = canvas(r) else { return nil }
        c.interpolationQuality = .high
        c.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        return r
    }

    /// A copy of the pixels as a picture, turned clockwise by [turn].
    static func picture(_ r: ScanRaster, turn: Int = 0) -> CGImage? {
        guard let plain = canvas(r)?.makeImage(), turn != 0 else { return canvas(r)?.makeImage() }
        let lies = turn % 180 != 0, w = lies ? r.height : r.width, h = lies ? r.width : r.height
        guard let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: srgb, bitmapInfo: layout) else { return nil }
        // Core Graphics turns the other way round and counts from the lower edge.
        c.translateBy(x: CGFloat(w) / 2, y: CGFloat(h) / 2)
        c.rotate(by: -CGFloat(turn) * .pi / 180)
        c.draw(plain, in: CGRect(x: -CGFloat(r.width) / 2, y: -CGFloat(r.height) / 2, width: CGFloat(r.width), height: CGFloat(r.height)))
        return c.makeImage()
    }

    /// Decoded as it is stored, not turned by its own note, with its long edge at most [edge].
    private static func stored(_ url: URL, edge: Int) -> CGImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: false,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: edge,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }

    /// What a picture's file says about it, without decoding it.
    private struct Facts {
        /// Width and height as stored.
        var size: CGSize
        /// 1 to 8, as in EXIF.
        var orientation: Int
        /// A JPEG whose numbers mean what a PDF takes them for.
        var fits: Bool
        /// The camera's focal length as on film of 35 mm.
        var focal: Int
    }

    private static func facts(_ url: URL) -> Facts? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil), let all = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = all[kCGImagePropertyPixelWidth] as? Int, let h = all[kCGImagePropertyPixelHeight] as? Int, w > 0, h > 0 else { return nil }
        let profile = all[kCGImagePropertyProfileName] as? String, model = all[kCGImagePropertyColorModel] as? String
        let isJpeg = CGImageSourceGetType(source).map { $0 as String } == UTType.jpeg.identifier
        let plain = profile.map { $0.localizedCaseInsensitiveContains("sRGB") } ?? true
        let exif = all[kCGImagePropertyExifDictionary] as? [CFString: Any]
        return Facts(size: CGSize(width: w, height: h), orientation: all[kCGImagePropertyOrientation] as? Int ?? 1,
                     fits: isJpeg && plain && [kCGImagePropertyColorModelRGB as String, kCGImagePropertyColorModelGray as String].contains(model ?? "") && all[kCGImagePropertyDepth] as? Int == 8,
                     focal: exif?[kCGImagePropertyExifFocalLenIn35mmFilm] as? Int ?? 0)
    }

    /// A picture's width and height as stored; nil if it can't be read.
    static func size(_ url: URL) -> CGSize? { facts(url)?.size }

    // MARK: - Taking pictures in

    /**
     Puts a picture into the folder of a scan, and says how it is turned. A JPEG stays as it is; what
     can't go into a PDF so (HEIC, PNG…) is packed anew. [take]: the file itself is moved, not a copy.
     */
    static func bring(_ from: URL, take: Bool, into dir: URL) throws -> DocScanPage {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let to = ScanPageStore.newFile(in: dir)
        guard let facts = facts(from) else { throw LibraryError("This picture can't be read.") }
        // Turned only: a mirrored picture is drawn anew.
        let turns = [1: 0, 3: 180, 6: 90, 8: 270]
        if facts.fits, let turn = turns[facts.orientation] {
            if take { try FileManager.default.moveItem(at: from, to: to) } else { try FileManager.default.copyItem(at: from, to: to) }
            return DocScanPage(url: to, turn: turn)
        }
        try autoreleasepool {
            guard let image = load(from, maxPixels: ScanPlan.importEdge(facts.size)), let r = raster(image, image.width, image.height), let plain = picture(r) else { throw LibraryError("This picture can't be read.") }
            try write(plain, to: to, quality: 0.92)
        }
        if take { try? FileManager.default.removeItem(at: from) }
        return DocScanPage(url: to)
    }

    private static func write(_ image: CGImage, to url: URL, quality: Double) throws {
        guard let to = CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else { throw LibraryError("The page couldn't be written. The iPhone may be full.") }
        CGImageDestinationAddImage(to, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        guard CGImageDestinationFinalize(to) else {
            try? FileManager.default.removeItem(at: url)
            throw LibraryError("The page couldn't be written. The iPhone may be full.")
        }
    }

    /// The corners of the paper in a page's picture; nil if none is seen clearly.
    static func paper(in page: DocScanPage) -> Corners? {
        autoreleasepool {
            guard let size = size(page.url), let small = stored(page.url, edge: 1000) else { return nil }
            return (PaperFinder.find(small) ?? raster(small, small.width, small.height).flatMap { ScanPaperFinder.find($0) })?.scaled(size.width / CGFloat(small.width))
        }
    }

    // MARK: - A page

    /// The page cut out of its picture, in its shape, its long edge at most [edge], or just that with [enlarge].
    private static func cut(_ page: DocScanPage, edge: Int, enlarge: Bool = false) -> ScanRaster? {
        guard let file = size(page.url) else { return nil }
        let (w, h) = ScanPlan.pixels(page, file: file, edge: edge, enlarge: enlarge), shape = ScanPlan.shape(page, file: file)
        let long = max(file.width, file.height), part = min(1, CGFloat(max(w, h)) / max(shape.width, shape.height))
        let wanted = min(ScanPlan.photoEdge, max(1, Int((long * part).rounded())))
        guard let photo = stored(page.url, edge: ScanPlan.decodeEdge(Int(long), wanted: wanted)) else { return nil }
        if page.unrolled == nil, page.corners == nil { return raster(photo, w, h) }
        guard let pixels = raster(photo, photo.width, photo.height) else { return nil }
        if let flat = page.unrolled { return pixels.flattened(flat, w, h) }
        return page.corners.map { pixels.straightened($0.scaled(CGFloat(photo.width) / file.width), w, h) }
    }

    /// Decided once for each page, so that the screen and the document agree.
    private static let colourful = NSCache<NSString, NSNumber>()

    private static func key(_ page: DocScanPage) -> String { "\(page.url.path)|\(page.corners.hashValue)|\(page.unrolled.hashValue)" }

    /// What Auto colour goes by.
    static func isColourful(_ page: DocScanPage) -> Bool {
        let key = key(page) as NSString
        if let known = colourful.object(forKey: key) { return known.boolValue }
        guard let small = autoreleasepool(invoking: { cut(page, edge: 600) }) else { return true }
        let isIt = ScanSmall(small).isColourful
        colourful.setObject(NSNumber(value: isIt), forKey: key)
        return isIt
    }

    private static func decided(_ page: DocScanPage) -> ScanLook {
        guard page.look.filter == .auto else { return page.look }
        return ScanLook(filter: isColourful(page) ? .original : .blackWhite, strength: page.look.strength, texture: page.look.texture)
    }

    /// [cut] with its clean-up and filter. Curves are gone from it already.
    private static func finished(_ page: DocScanPage, _ cut: ScanRaster) -> ScanRaster {
        let look = decided(page), fixes = page.fixes.subtracting([.curves])
        return look.isPlain && fixes.isEmpty ? cut : ScanFilters.apply(cut, look, fixes: fixes)
    }

    /// Only the picture, cut out, flat and turned.
    static func bare(_ page: DocScanPage) -> DocScanPage { page.with { ($0.look, $0.fixes) = (.plain, $0.fixes.intersection([.curves])) } }

    /// The page upright, as it was set, its long edge at most [edge].
    static func draw(_ page: DocScanPage, edge: Int) -> CGImage? {
        autoreleasepool { cut(page, edge: edge).flatMap { picture(finished(page, $0), turn: page.turn) } }
    }

    /**
     How the page is bent, in its crop; nil if it is flat or that can't be told. Looks at a small copy,
     however large the picture is.
     */
    static func bend(_ page: DocScanPage) throws -> ScanFlat? {
        guard let facts = facts(page.url) else { return nil }
        let long = max(facts.size.width, facts.size.height), area = page.corners.map { max($0.size.width, $0.size.height) } ?? long
        guard area >= 1 else { return nil }
        let edge = min(ScanPlan.photoEdge, max(1, Int((long * min(1, CGFloat(ScanFlatten.edge) / area)).rounded())))
        guard let photo = autoreleasepool(invoking: { stored(page.url, edge: edge).flatMap { raster($0, $0.width, $0.height) } }) else { return nil }
        let scale = facts.size.width / CGFloat(photo.width)
        // On film the diagonal is 43.3 mm.
        let lens = (10...200).contains(facts.focal) ? Double(facts.focal) / 43.3 * Double(hypot(facts.size.width, facts.size.height) / long) : ScanFlatten.lens
        return try ScanFlatten.find(photo, corners: page.corners?.scaled(1 / scale), scale: Double(scale), lens: lens) { try Task.checkCancellation() }
    }

    /// Which fixes but the one for curves (see `bend`) would do something for the page.
    static func needed(_ page: DocScanPage) -> Set<ScanFix> { cut(page, edge: ScanPlan.readEdge).map(ScanCleanUp.needed) ?? [] }

    static func hasFingers(_ page: DocScanPage) -> Bool { cut(page, edge: 1000).map(ScanCleanUp.hasFingers) ?? false }

    // MARK: - For the screen

    /// Up to this long edge a picture is a small one: it takes little memory and doesn't wait for the large ones.
    static let smallEdge = 480

    private static func cache(_ megabytes: Int) -> NSCache<NSString, AnyObject> {
        let cache = NSCache<NSString, AnyObject>()
        cache.totalCostLimit = megabytes << 20
        return cache
    }

    private static let shown = cache(64)
    /// Pages cut out but not filtered yet, so that a slider's moves show at once.
    private static let cuts = cache(32)

    private static func previewKey(_ page: DocScanPage, _ edge: Int) -> (cut: String, all: String) {
        let base = "\(key(page))|\(page.size?.rawValue ?? "")|\(edge)"
        return (base, "\(base)|\(page.turn)|\(page.look.hashValue)|\(page.fixes.map(\.rawValue).sorted())")
    }

    /// The page as it is drawn already, if it is.
    static func ready(_ page: DocScanPage, edge: Int) -> UIImage? { shown.object(forKey: previewKey(page, edge).all as NSString) as? UIImage }

    /// The page for the screen, made off the main thread and kept for reuse; nil if it can't be read, or nobody waits any more.
    static func preview(_ page: DocScanPage, edge: Int) async -> UIImage? {
        if let there = ready(page, edge: edge) { return there }
        return await (edge <= smallEdge ? ScanDesk.small : ScanDesk.large).preview(page, edge)
    }

    fileprivate static func make(_ page: DocScanPage, _ edge: Int) -> UIImage? {
        autoreleasepool {
            let key = previewKey(page, edge)
            var made = cuts.object(forKey: key.cut as NSString) as? ScanRaster
            if made == nil, let new = cut(page, edge: edge) {
                cuts.setObject(new, forKey: key.cut as NSString, cost: new.width * new.height * 4)
                made = new
            }
            guard let cut = made, let image = picture(finished(page, cut), turn: page.turn) else { return nil }
            let out = UIImage(cgImage: image)
            shown.setObject(out, forKey: key.all as NSString, cost: image.bytesPerRow * image.height)
            return out
        }
    }

    /// Nothing of these pages stays in memory.
    static func forget() {
        shown.removeAllObjects()
        cuts.removeAllObjects()
    }

    // MARK: - PDF

    /// The pages as a PDF on [paper], each page scaled to fit, turned to landscape paper when the
    /// page is landscape. Built one page at a time: decode, filter, compress, draw, release.
    static func pdf(_ pages: [DocScanPage], filter: ScanFilter, paper: CGSize) -> Data {
        UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: paper)).pdfData { ctx in
            for page in pages { _ = draw(page, filter: filter, paper: paper, in: ctx) }
        }
    }

    /// One page of such a PDF; false, and no page, if its picture can't be read.
    static func draw(_ page: DocScanPage, filter: ScanFilter, paper: CGSize, in ctx: UIGraphicsPDFRendererContext) -> Bool {
        autoreleasepool {
            guard let cg = load(page.url, maxPixels: storedPixels),
                  let out = render(process(cg, filter: filter, turns: page.turn / 90), filter: filter) else { return false }
            // Colour and grey pages go in as JPEG (a few hundred KB each); black & white stays
            // lossless, which compresses well on white paper.
            let image: UIImage
            if filter == .blackWhite {
                image = UIImage(cgImage: out)
            } else if let jpeg = UIImage(cgImage: out).jpegData(compressionQuality: 0.8), let decoded = UIImage(data: jpeg) {
                image = decoded
            } else {
                image = UIImage(cgImage: out)
            }
            let w = CGFloat(out.width), h = CGFloat(out.height)
            let bounds = CGRect(origin: .zero, size: w > h ? CGSize(width: paper.height, height: paper.width) : paper)
            ctx.beginPage(withBounds: bounds, pageInfo: [:])
            let scale = min(bounds.width / w, bounds.height / h)
            let size = CGSize(width: w * scale, height: h * scale)
            image.draw(in: CGRect(x: (bounds.width - size.width) / 2, y: (bounds.height - size.height) / 2,
                                  width: size.width, height: size.height))
            return true
        }
    }

    // MARK: - The document

    /**
     Writes the pages as a PDF, each with its own filter and size. [text] is what stands on a page, which
     goes in unseen; [step] is called before each page, and may throw to stop.
     */
    static func write(_ pages: [DocScanPage], to out: URL, quality: ScanQuality, usual: CGSize, text: [String: TextPage] = [:], step: (Int) throws -> Void) throws {
        let folder = ToolFolder.new(), pdf = ScanPdf()
        defer { try? FileManager.default.removeItem(at: folder) }
        for (n, page) in pages.enumerated() {
            try step(n)
            try autoreleasepool {
                guard let facts = facts(page.url), let made = try paged(page, facts, quality, folder.appendingPathComponent("\(n).jpg")) else { throw LibraryError("Page \(n + 1) can't be read.") }
                let s = ScanPlan.shape(page, file: facts.size), shape = page.turn % 180 == 0 ? s : CGSize(width: s.height, height: s.width)
                pdf.add(made, turn: page.turn, paper: ScanPlan.paper(page.size, shape: shape, usual: usual), stretch: page.size != nil, text: text[page.id])
            }
        }
        do { try pdf.write(to: out) { try Task.checkCancellation() } } catch {
            try? FileManager.default.removeItem(at: out)
            throw error
        }
    }

    /// What goes into the document for a page. A new JPEG lies in [file] and is read from there bit by bit: many pages don't fit into memory.
    private static func paged(_ page: DocScanPage, _ facts: Facts, _ quality: ScanQuality, _ file: URL) throws -> PdfPicture? {
        func jpeg(_ url: URL) throws -> PdfPicture? {
            let data = try Data(contentsOf: url, options: .alwaysMapped)
            var bare = ScanPlan.withoutNotes(data)
            if bare.count != data.count {
                // Back to the disk with it, for the same reason.
                let to = file.deletingLastPathComponent().appendingPathComponent("bare-" + url.lastPathComponent)
                try bare.write(to: to, options: .atomic)
                bare = try Data(contentsOf: to, options: .alwaysMapped)
            }
            return PdfShrinker.jpegSize(data).map { PdfPicture(data: bare, isJpeg: true, width: $0.0, height: $0.1, parts: $0.2) }
        }
        let how = ScanPlan.making(page, file: facts.size, quality: quality, fits: facts.fits)
        if how.untouched, let own = try jpeg(page.url) { return own }
        guard let cut = cut(page, edge: how.edge, enlarge: how.enlarge) else { return nil }
        let done = finished(page, cut)
        // Black and white is smaller without JPEG, and has no grey haze around the letters.
        if decided(page).filter == .blackWhite {
            var grey = Data(count: done.width * done.height)
            grey.withUnsafeMutableBytes { (to: UnsafeMutableRawBufferPointer) in for i in 0..<to.count { to[i] = UInt8(ScanRaster.luma(done.pixels[i])) } }
            return PdfPicture(data: grey, isJpeg: false, width: done.width, height: done.height, parts: 1)
        }
        guard let image = picture(done) else { return nil }
        // At 100 Apple's JPEGs are three times as large as at 95, and look the same.
        try write(image, to: file, quality: Double(min(95, how.jpeg)) / 100)
        let new = try jpeg(file)
        // Packing again what was packed well already can make it bigger.
        if facts.fits, page.look.isPlain, page.fixes.isEmpty, page.corners == nil, !how.enlarge, let own = try jpeg(page.url), let new, own.data.count <= new.data.count { return own }
        return new
    }
}

/// Draws one page after the other: several large ones at once would take too much memory. A page that nobody waits for any more is left out.
private actor ScanDesk {
    static let small = ScanDesk(), large = ScanDesk()

    func preview(_ page: DocScanPage, _ edge: Int) -> UIImage? { Task.isCancelled ? nil : ScanImaging.ready(page, edge: edge) ?? ScanImaging.make(page, edge) }
}
