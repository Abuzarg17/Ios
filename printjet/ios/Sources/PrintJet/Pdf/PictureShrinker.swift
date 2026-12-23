import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// Gives the pictures of a PDF fewer pixels and packs them as JPEG. See PdfShrinker.
enum PictureShrinker {
    static func pack(_ p: PdfPicture, _ width: Int, _ height: Int, _ quality: Double) -> PdfPicture? {
        autoreleasepool {
            guard let image = p.isJpeg ? jpeg(p, max(width, height)) : samples(p), let space = image.colorSpace, space.numberOfComponents == p.parts,
                  // The picture's own colours: its numbers stay what they are.
                  let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                          bitmapInfo: p.parts == 1 ? CGImageAlphaInfo.none.rawValue : CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
            context.interpolationQuality = .high
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            guard let small = context.makeImage(), let packed = data(small, quality) else { return nil }
            // Clean grey pages, mostly white paper, can be smaller as they are, and sharper.
            if p.parts == 1, !p.isJpeg, let plain = grey(context, width, height), let zipped = PdfPacking.pack(plain), zipped.count < packed.count {
                return PdfPicture(data: plain, isJpeg: false, width: width, height: height, parts: 1)
            }
            guard let size = PdfShrinker.jpegSize(packed), size == (width, height, p.parts) else { return nil }
            return PdfPicture(data: packed, isJpeg: true, width: width, height: height, parts: p.parts)
        }
    }

    /// Decoded no larger than it is needed.
    private static func jpeg(_ p: PdfPicture, _ edge: Int) -> CGImage? {
        guard let source = CGImageSourceCreateWithData(p.data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: false, kCGImageSourceShouldCacheImmediately: true, kCGImageSourceThumbnailMaxPixelSize: edge]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }

    private static func samples(_ p: PdfPicture) -> CGImage? {
        guard let from = CGDataProvider(data: p.data as CFData) else { return nil }
        return CGImage(width: p.width, height: p.height, bitsPerComponent: 8, bitsPerPixel: 8 * p.parts, bytesPerRow: p.width * p.parts, space: p.parts == 1 ? CGColorSpaceCreateDeviceGray() : CGColorSpaceCreateDeviceRGB(),
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue), provider: from, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    private static func data(_ image: CGImage, _ quality: Double) -> Data? {
        let out = NSMutableData()
        guard let to = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        CGImageDestinationAddImage(to, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        return CGImageDestinationFinalize(to) ? out as Data : nil
    }

    /// The numbers alone, without what pads the rows.
    private static func grey(_ context: CGContext, _ width: Int, _ height: Int) -> Data? {
        guard let from = context.data else { return nil }
        var out = Data(capacity: width * height)
        for y in 0..<height { out.append(from.advanced(by: y * context.bytesPerRow).assumingMemoryBound(to: UInt8.self), count: width) }
        return out
    }
}
