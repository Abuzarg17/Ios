import UIKit
import CoreImage
import CoreImage.CIFilterBuiltins
import ImageIO

/// How a scanned page is cleaned up for printing.
enum ScanFilter: String, CaseIterable, Identifiable {
    case original, greyscale, blackWhite

    var id: String { rawValue }

    var label: String {
        switch self {
        case .original: "Original"
        case .greyscale: "Greyscale"
        case .blackWhite: "Black & white"
        }
    }

    var detail: String {
        switch self {
        case .original: "Colours as scanned."
        case .greyscale: "Grey tones on a white background."
        case .blackWhite: "Crisp text on white paper. Uses the least ink."
        }
    }
}

/**
 Scanned pages on disk and the Core Image work on them. Pages are kept as JPEGs, at most
 [storedPixels] on the long edge, and only one full-size page is decoded at a time.

 Greyscale and black & white flatten the page first: the paper's own brightness is estimated
 with a wide maximum filter (which wipes out the text) and a blur, and each pixel is compared
 with it. Shadows and uneven light then come out white, and text stays dark wherever it is.
 */
enum ScanImaging {

    /// Long edge of a stored page: about 200 dpi on A4, enough for small print.
    static let storedPixels = 2400

    /// The math runs on the stored sRGB values (no colour management), so the thresholds below
    /// mean the same on every page and every screen.
    static let context = CIContext(options: [
        .workingColorSpace: NSNull(),
        .cacheIntermediates: false,
    ])

    private static let srgb = CGColorSpace(name: CGColorSpace.sRGB)!
    private static let gray = CGColorSpace(name: CGColorSpace.genericGrayGamma2_2)!

    // MARK: - Storing pages

    /// Writes [image] (one page from the camera) to [folder] as a JPEG, downsampled. Returns its URL.
    static func store(_ image: UIImage, in folder: URL) -> URL? {
        let size = image.size
        guard size.width > 0, size.height > 0 else { return nil }
        let long = max(size.width * image.scale, size.height * image.scale)
        let scale = min(1, CGFloat(storedPixels) / long)
        let target = CGSize(width: (size.width * image.scale * scale).rounded(),
                            height: (size.height * image.scale * scale).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let data = UIGraphicsImageRenderer(size: target, format: format).jpegData(withCompressionQuality: 0.9) { _ in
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

    /// Decodes a stored page at most [maxPixels] on the long edge, without decoding it at full size first.
    static func load(_ url: URL, maxPixels: Int) -> CGImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixels,
        ]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }

    // MARK: - Filters

    /// [image] turned by [turns] quarter turns clockwise, with [filter] applied.
    static func process(_ image: CGImage, filter: ScanFilter, turns: Int) -> CIImage {
        var ci = CIImage(cgImage: image).oriented(orientation(turns))
        ci = ci.transformed(by: CGAffineTransform(translationX: -ci.extent.minX, y: -ci.extent.minY))
        switch filter {
        case .original:
            return ci
        case .greyscale:
            // A little darker in the midtones, so pencil and faint print hold up.
            let gamma = CIFilter.gammaAdjust()
            gamma.inputImage = flatten(ci)
            gamma.power = 1.4
            return gamma.outputImage ?? ci
        case .blackWhite:
            // A steep ramp instead of a hard cut: text is solid black and paper pure white, with a
            // pixel or two of grey on the letter edges so they don't print jagged.
            let k: CGFloat = 6, threshold: CGFloat = 0.74
            let ramp = CIFilter.colorMatrix()
            ramp.inputImage = flatten(ci)
            ramp.rVector = CIVector(x: k, y: 0, z: 0, w: 0)
            ramp.gVector = CIVector(x: 0, y: k, z: 0, w: 0)
            ramp.bVector = CIVector(x: 0, y: 0, z: k, w: 0)
            ramp.aVector = CIVector(x: 0, y: 0, z: 0, w: 1)
            let bias = 0.5 - k * threshold
            ramp.biasVector = CIVector(x: bias, y: bias, z: bias, w: 0)
            let clamp = CIFilter.colorClamp()
            clamp.inputImage = ramp.outputImage
            clamp.minComponents = CIVector(x: 0, y: 0, z: 0, w: 0)
            clamp.maxComponents = CIVector(x: 1, y: 1, z: 1, w: 1)
            return clamp.outputImage ?? ci
        }
    }

    /// Grey, divided by the paper's own brightness around it. Paper becomes white even in shadow,
    /// and text keeps its darkness relative to the paper next to it.
    private static func flatten(_ ci: CIImage) -> CIImage {
        let extent = ci.extent
        let luma = CIFilter.colorMatrix()
        luma.inputImage = ci
        let w = CIVector(x: 0.299, y: 0.587, z: 0.114, w: 0)
        luma.rVector = w
        luma.gVector = w
        luma.bVector = w
        luma.aVector = CIVector(x: 0, y: 0, z: 0, w: 1)
        guard let grey = luma.outputImage else { return ci }

        // Wider than the strokes of text up to headline size, so the maximum sees only paper.
        let radius = Float(max(3, min(extent.width, extent.height) / 90))
        let paperMax = CIFilter.morphologyMaximum()
        paperMax.inputImage = grey.clampedToExtent()
        paperMax.radius = radius
        let smooth = CIFilter.gaussianBlur()
        smooth.inputImage = paperMax.outputImage
        smooth.radius = radius
        guard let paper = smooth.outputImage?.cropped(to: extent) else { return grey }

        // pixel ÷ paper: CIDivideBlendMode divides the background image by the input image.
        let divide = CIFilter.divideBlendMode()
        divide.inputImage = paper
        divide.backgroundImage = grey
        return divide.outputImage?.cropped(to: extent) ?? grey
    }

    private static func orientation(_ turns: Int) -> CGImagePropertyOrientation {
        switch ((turns % 4) + 4) % 4 {
        case 1: .right
        case 2: .down
        case 3: .left
        default: .up
        }
    }

    /// Renders a processed page; greys and black & white as one 8-bit grey channel.
    static func render(_ ci: CIImage, filter: ScanFilter) -> CGImage? {
        if filter == .original {
            return context.createCGImage(ci, from: ci.extent, format: .RGBA8, colorSpace: srgb)
        }
        return context.createCGImage(ci, from: ci.extent, format: .L8, colorSpace: gray)
    }

    // MARK: - Previews

    private static let cache: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.totalCostLimit = 64 << 20
        return cache
    }()

    /// A filtered picture of the page for the screen, made off the main thread and kept for reuse.
    static func preview(_ page: DocScanPage, filter: ScanFilter, maxPixels: Int) async -> UIImage? {
        let key = "\(page.id)-\(page.turns)-\(filter.rawValue)-\(maxPixels)" as NSString
        if let hit = cache.object(forKey: key) { return hit }
        let url = page.url, turns = page.turns
        let image: UIImage? = await Task.detached(priority: .userInitiated) { () -> UIImage? in
            autoreleasepool { () -> UIImage? in
                guard let cg = load(url, maxPixels: maxPixels),
                      let out = render(process(cg, filter: filter, turns: turns), filter: filter) else { return nil }
                return UIImage(cgImage: out)
            }
        }.value
        if let image, let cg = image.cgImage {
            cache.setObject(image, forKey: key, cost: cg.bytesPerRow * cg.height)
        }
        return image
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
                  let out = render(process(cg, filter: filter, turns: page.turns), filter: filter) else { return false }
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
}
