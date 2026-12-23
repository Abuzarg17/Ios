import UIKit
import Vision
import CoreImage
import ImageIO
import UniformTypeIdentifiers

/// A photo as straight (not premultiplied) RGBA bytes, for SnapForge's pixel maths, and as an
/// image for drawing.
struct PassportImage {
    let pixels: [UInt8]
    let width: Int
    let height: Int
    let image: UIImage
    var size: CGSize { CGSize(width: width, height: height) }

    init?(pixels: [UInt8], width: Int, height: Int) {
        guard width > 0, height > 0, pixels.count == width * height * 4,
              let cg = PassportEngine.cgImage(straight: pixels, width: width, height: height) else { return nil }
        self.pixels = pixels
        self.width = width
        self.height = height
        image = UIImage(cgImage: cg)
    }
}

/// The passport maker's work with Apple's Vision and Core Graphics, all on the phone. The
/// numbers come from SnapForge (PassportModel.swift); only the face and person models differ.
enum PassportEngine {

    // MARK: - Input

    /// The photo upright, shrunk to 1600 px on the long side like SnapForge (handleFile()).
    static func prepare(_ image: UIImage) -> PassportImage? {
        let px = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        let sd = min(1, Passport.maxSource / max(px.width, px.height))
        let w = max(1, jsRound(Double(px.width * sd))), h = max(1, jsRound(Double(px.height * sd)))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        let drawn = UIGraphicsImageRenderer(size: CGSize(width: w, height: h), format: format).image { ctx in
            ctx.cgContext.interpolationQuality = .high
            image.draw(in: CGRect(x: 0, y: 0, width: w, height: h))
        }
        guard let cg = drawn.cgImage, let bytes = straightRGBA(cg) else { return nil }
        return PassportImage(pixels: bytes, width: cg.width, height: cg.height)
    }

    // MARK: - Face

    /// The largest face (SnapForge keeps the biggest BlazeFace box): the eye centres and the
    /// bottom of the face.
    static func findFace(in photo: PassportImage) -> FaceMarks? {
        guard let cg = photo.image.cgImage else { return nil }
        let request = VNDetectFaceLandmarksRequest()
        do {
            try VNImageRequestHandler(cgImage: cg, options: [:]).perform([request])
        } catch {
            NSLog("PrintJet: face detection failed: %@", "\(error)")
            return nil
        }
        let size = CGSize(width: cg.width, height: cg.height)
        guard let face = (request.results ?? []).max(by: { $0.boundingBox.width * $0.boundingBox.height < $1.boundingBox.width * $1.boundingBox.height }),
              let marks = face.landmarks else { return nil }
        // Vision's points have the origin bottom-left; flip to top-left.
        func points(_ region: VNFaceLandmarkRegion2D?) -> [CGPoint] {
            (region?.pointsInImage(imageSize: size) ?? []).map { CGPoint(x: $0.x, y: size.height - $0.y) }
        }
        func centre(_ pts: [CGPoint]) -> CGPoint? {
            guard !pts.isEmpty else { return nil }
            return CGPoint(x: pts.map(\.x).reduce(0, +) / CGFloat(pts.count), y: pts.map(\.y).reduce(0, +) / CGFloat(pts.count))
        }
        guard let left = centre(points(marks.leftPupil)) ?? centre(points(marks.leftEye)),
              let right = centre(points(marks.rightPupil)) ?? centre(points(marks.rightEye)) else { return nil }
        let boxBottom = size.height - face.boundingBox.minY * size.height
        let chinY = points(marks.faceContour).map(\.y).max() ?? boxBottom
        return FaceMarks(eyeX: (left.x + right.x) / 2, eyeY: (left.y + right.y) / 2, rY: right.y, lY: left.y, chinY: chinY)
    }

    // MARK: - Background

    /**
     "Remove background" (removeBgAI()): the person matte from Vision, scaled to the photo, its
     steps rounded with a blur of max(2, long side / 200) px over edge-padded pixels, then
     SnapForge's smoothstep and edge clean-up (Matte.apply). Nil when no person is found.
     */
    static func removeBackgroundAI(_ photo: PassportImage) -> PassportImage? {
        guard let cg = photo.image.cgImage else { return nil }
        let request = VNGeneratePersonSegmentationRequest()
        request.qualityLevel = .accurate
        request.outputPixelFormat = kCVPixelFormatType_OneComponent8
        do {
            try VNImageRequestHandler(cgImage: cg, options: [:]).perform([request])
        } catch {
            NSLog("PrintJet: person segmentation failed: %@", "\(error)")
            return nil
        }
        guard let buffer = request.results?.first?.pixelBuffer else { return nil }
        let W = photo.width, H = photo.height
        let small = CIImage(cvPixelBuffer: buffer)
        let B = CGFloat(Matte.blurRadius(width: W, height: H))
        let mask = small
            .transformed(by: CGAffineTransform(scaleX: CGFloat(W) / small.extent.width, y: CGFloat(H) / small.extent.height))
            .clampedToExtent()
            .applyingGaussianBlur(sigma: B)
            .cropped(to: CGRect(x: 0, y: 0, width: W, height: H))
        // Raw values, no colour management: the matte is coverage, not a colour. A CGImage's rows
        // run top to bottom, like the photo's.
        let context = CIContext(options: [.workingColorSpace: NSNull(), .outputColorSpace: NSNull()])
        guard let maskCG = context.createCGImage(mask, from: CGRect(x: 0, y: 0, width: W, height: H),
                                                 format: .L8, colorSpace: CGColorSpaceCreateDeviceGray()),
              maskCG.bitsPerPixel == 8, maskCG.width == W, maskCG.height == H,
              let data = maskCG.dataProvider?.data, let bytes = CFDataGetBytePtr(data) else { return nil }
        let rowBytes = maskCG.bytesPerRow
        var pa = [UInt8](repeating: 0, count: W * H)
        for y in 0..<H {
            for x in 0..<W { pa[y * W + x] = bytes[y * rowBytes + x] }
        }
        guard (pa.max() ?? 0) > 128 else { return nil }   // nobody in the photo
        var d = photo.pixels
        Matte.apply(&d, mask: pa, width: W, height: H)
        return PassportImage(pixels: d, width: W, height: H)
    }

    /// The fallback when no person is found (removeBgLocal()), with the Edge sensitivity value.
    static func removeBackgroundFlood(_ photo: PassportImage, tolerance: Int) -> PassportImage? {
        var d = photo.pixels
        FloodFill.remove(&d, width: photo.width, height: photo.height, tolerance: tolerance)
        return PassportImage(pixels: d, width: photo.width, height: photo.height)
    }

    // MARK: - Lighting

    static func lit(_ photo: PassportImage, _ lighting: Lighting) -> PassportImage {
        guard lighting.isOn else { return photo }
        var d = photo.pixels
        lighting.apply(&d)
        return PassportImage(pixels: d, width: photo.width, height: photo.height) ?? photo
    }

    // MARK: - Drawing

    /// The frame as SnapForge paints it at any size (renderComposite()): the background colour,
    /// then the photo, everything scaled by width / frame width.
    static func composite(_ image: UIImage, fit: PhotoFit, frame: CGSize, color: PassportColor, size: CGSize) -> UIImage {
        let f = size.width / frame.width
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = color.rgb
            UIColor(red: c.r, green: c.g, blue: c.b, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            ctx.cgContext.interpolationQuality = .high
            image.draw(in: CGRect(x: fit.offX * f, y: fit.offY * f,
                                  width: image.size.width * fit.scale * f, height: image.size.height * fit.scale * f))
        }
    }

    /// The photo check's measurements, taken on the frame as shown, leaving the head out of the
    /// wall's sample once the face has been found.
    static func stats(_ image: UIImage, fit: PhotoFit, frame: CGSize, color: PassportColor, face: FaceMarks?) -> PhotoStats? {
        let size = CGSize(width: frame.width.rounded(), height: frame.height.rounded())
        guard let cg = composite(image, fit: fit, frame: frame, color: color, size: size).cgImage,
              let d = straightRGBA(cg) else { return nil }
        // The composite is drawn at the frame's size, so frame pixels are its pixels.
        let head = face.map { PhotoStats.headArea(face: $0, fit: fit) }
        return PhotoStats.measure(rgba: d, w: cg.width, h: cg.height, head: head)
    }

    /// "Download print sheet" (composeSheet()): the photos on white, each with a dark 2.5 px
    /// border to cut along.
    static func printSheet(photo: UIImage, cell: CGSize) -> (image: UIImage, plan: SheetPlan) {
        let (layout, plan) = SheetLayout.printSheet(cell: cell)
        let image = sheet(layout) { cg, o in
            photo.draw(in: CGRect(origin: o, size: cell))
            cg.setLineWidth(2.5)
            cg.setStrokeColor(UIColor(red: 30 / 255, green: 30 / 255, blue: 30 / 255, alpha: 0.95).cgColor)
            cg.stroke(CGRect(x: o.x + 1, y: o.y + 1, width: cell.width - 2, height: cell.height - 2))
        }
        return (image, plan)
    }

    /// "Sheet with cut marks" (composeEnhancedSheet()): corner marks and a faint cut line.
    static func cutMarksSheet(photo: UIImage, cell: CGSize) -> UIImage {
        let layout = SheetLayout.cutMarksSheet(cell: cell)
        let t = layout.markLength, pw = cell.width, ph = cell.height
        return sheet(layout) { cg, o in
            let x = o.x, y = o.y
            photo.draw(in: CGRect(origin: o, size: cell))
            cg.setStrokeColor(UIColor(white: 0, alpha: 0.65).cgColor)
            cg.setLineWidth(1.5)
            for corner in [[(x, y + t), (x, y), (x + t, y)],
                           [(x + pw - t, y), (x + pw, y), (x + pw, y + t)],
                           [(x, y + ph - t), (x, y + ph), (x + t, y + ph)],
                           [(x + pw - t, y + ph), (x + pw, y + ph), (x + pw, y + ph - t)]] {
                cg.beginPath()
                cg.move(to: CGPoint(x: corner[0].0, y: corner[0].1))
                cg.addLine(to: CGPoint(x: corner[1].0, y: corner[1].1))
                cg.addLine(to: CGPoint(x: corner[2].0, y: corner[2].1))
                cg.strokePath()
            }
            cg.setLineWidth(0.5)
            cg.setStrokeColor(UIColor(white: 180 / 255, alpha: 0.5).cgColor)
            cg.stroke(CGRect(x: x + 0.5, y: y + 0.5, width: pw - 1, height: ph - 1))
        }
    }

    private static func sheet(_ layout: SheetLayout, cell draw: (CGContext, CGPoint) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: layout.size, format: format).image { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(origin: .zero, size: layout.size))
            ctx.cgContext.interpolationQuality = .high
            for o in layout.origins { draw(ctx.cgContext, o) }
        }
    }

    // MARK: - Files

    /// A JPEG the way exportJpeg() makes it: quality 0.92, lowered by 0.08 while over [maxKb],
    /// the DPI in the header, padded to [minKb].
    static func jpeg(_ image: UIImage, dpi: Int, minKb: Int? = nil, maxKb: Int? = nil) -> Data {
        JPEGFile.export(dpi: dpi, minKb: minKb, maxKb: maxKb) { q in encodeJPEG(image, quality: q, dpi: dpi) }
    }

    private static func encodeJPEG(_ image: UIImage, quality: Double, dpi: Int) -> Data {
        let out = NSMutableData()
        guard let cg = image.cgImage,
              let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return Data() }
        let props: [CFString: Any] = [
            kCGImageDestinationLossyCompressionQuality: quality,
            kCGImagePropertyDPIWidth: dpi,
            kCGImagePropertyDPIHeight: dpi,
        ]
        CGImageDestinationAddImage(dest, cg, props as CFDictionary)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    /// "Photo as PDF": one page the photo's print size (pixels / DPI), the photo as a 0.95 JPEG.
    static func pdf(_ photo: UIImage, preset: PassportPreset) -> Data {
        let page = CGRect(x: 0, y: 0, width: Double(preset.w) / Double(preset.dpi) * 72, height: Double(preset.h) / Double(preset.dpi) * 72)
        let jpeg = encodeJPEG(photo, quality: 0.95, dpi: preset.dpi)
        let picture = UIImage(data: jpeg) ?? photo
        return UIGraphicsPDFRenderer(bounds: page).pdfData { ctx in
            ctx.beginPage()
            picture.draw(in: page)
        }
    }

    // MARK: - Pixels

    /// Straight RGBA8, rows top to bottom.
    static func straightRGBA(_ cg: CGImage) -> [UInt8]? {
        let w = cg.width, h = cg.height
        var bytes = [UInt8](repeating: 0, count: w * h * 4)
        let ok = bytes.withUnsafeMutableBytes { buf -> Bool in
            guard let ctx = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard ok else { return nil }
        bytes.withUnsafeMutableBufferPointer { p in
            var i = 0
            while i < p.count {
                let a = Int(p[i + 3])
                if a > 0 && a < 255 {
                    p[i] = UInt8(min(255, (Int(p[i]) * 255 + a / 2) / a))
                    p[i + 1] = UInt8(min(255, (Int(p[i + 1]) * 255 + a / 2) / a))
                    p[i + 2] = UInt8(min(255, (Int(p[i + 2]) * 255 + a / 2) / a))
                }
                i += 4
            }
        }
        return bytes
    }

    /// An image from straight RGBA8 (premultiplied for Core Graphics).
    static func cgImage(straight px: [UInt8], width: Int, height: Int) -> CGImage? {
        var copy = px
        copy.withUnsafeMutableBufferPointer { p in
            var i = 0
            while i < p.count {
                let a = Int(p[i + 3])
                if a < 255 {
                    p[i] = UInt8((Int(p[i]) * a + 127) / 255)
                    p[i + 1] = UInt8((Int(p[i + 1]) * a + 127) / 255)
                    p[i + 2] = UInt8((Int(p[i + 2]) * a + 127) / 255)
                }
                i += 4
            }
        }
        return copy.withUnsafeMutableBytes { buf -> CGImage? in
            CGContext(data: buf.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                      space: CGColorSpaceCreateDeviceRGB(),
                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)?.makeImage()
        }
    }
}
