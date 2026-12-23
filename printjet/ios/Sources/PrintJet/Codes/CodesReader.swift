import CoreGraphics
import CoreImage
import Vision

/// Codes in a picture that is there already, read on the phone. Off the main thread.
enum CodesReader {
    /// The longest side a picture is read at: a small code in a big photo needs it large, and a blurred one small.
    private static let sizes = [3000, 1000]
    private static let square: Set<VNBarcodeSymbology> = [.qr, .microQR, .dataMatrix, .aztec, .pdf417, .microPDF417]

    /// The first code in the picture; nil if there is none. Throws if it is no picture.
    static func read(_ file: URL) throws -> String? {
        for size in sizes {
            try Task.checkCancellation()
            let found = try autoreleasepool { () -> String? in
                guard let picture = ScanImaging.load(file, maxPixels: size) else { throw LibraryError("This picture can't be read.") }
                let first = look(picture)
                if let first, first.sure { return first.text }
                // Cut out closely it has no white edge, which it needs; and some are light on dark.
                let second = framed(picture, invert: false).flatMap(look)
                // A bar code can be misread: it counts when two looks say the same.
                if let second, second.sure || second.text == first?.text { return second.text }
                guard let third = framed(picture, invert: true).flatMap(look) else { return nil }
                if third.sure || [first?.text, second?.text].contains(third.text) { return third.text }
                // Light bars on dark are seen only this way round, so the second look is at a smaller picture.
                let less = ScanImaging.load(file, maxPixels: max(picture.width, picture.height) * 7 / 10)
                return less.flatMap { framed($0, invert: true) }.flatMap(look)?.text == third.text ? third.text : nil
            }
            if let found { return found }
        }
        return nil
    }

    /// How a picture is looked at, the best way first. The newest one needs a part that not every device has, the
    /// simulator for one: it fails there or sees nothing. The oldest does without, and Core Image reads QR codes by itself.
    enum Way: String, CaseIterable { case newest = "Vision, newest", oldest = "Vision, oldest", coreImage = "Core Image" }

    private static func look(_ picture: CGImage) -> CodeSeen? { Way.allCases.lazy.compactMap { try? look(picture, $0) }.first }

    /// What each way sees in a picture, for ToolChecks.
    static func report(_ file: URL) -> String {
        guard let picture = ScanImaging.load(file, maxPixels: sizes[0]) else { return "no picture" }
        return Way.allCases.map { way in
            do { return "\(way.rawValue): \(try look(picture, way) == nil ? "nothing" : "read")" } catch { return "\(way.rawValue): \(error.localizedDescription)" }
        }.joined(separator: ", ")
    }

    private static func look(_ picture: CGImage, _ way: Way) throws -> CodeSeen? {
        if way == .coreImage {
            let finder = CIDetector(ofType: CIDetectorTypeQRCode, context: ScanImaging.context, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])
            let codes = (finder?.features(in: CIImage(cgImage: picture)) ?? []).compactMap { $0 as? CIQRCodeFeature }.filter { $0.messageString?.isEmpty == false }
            return codes.max { $0.bounds.width * $0.bounds.height < $1.bounds.width * $1.bounds.height }?.messageString.map { CodeSeen(text: $0, sure: true) }
        }
        let request = VNDetectBarcodesRequest()
        if way == .oldest {
            guard let old = VNDetectBarcodesRequest.supportedRevisions.first, old != request.revision else { return nil }
            request.revision = old
        }
        try VNImageRequestHandler(cgImage: picture).perform([request])
        let seen = (request.results ?? []).filter { $0.payloadStringValue?.isEmpty == false }
        // Of several, a square one first, then the largest.
        func rank(_ o: VNBarcodeObservation) -> (Int, CGFloat) { (square.contains(o.symbology) ? 1 : 0, o.boundingBox.width * o.boundingBox.height) }
        guard let best = seen.max(by: { rank($0) < rank($1) }), let text = best.payloadStringValue else { return nil }
        return CodeSeen(text: best.symbology == .ean13 ? upc(text) : text, sure: square.contains(best.symbology))
    }

    /// The number as it stands under the bars: with 12 digits, the iPhone puts a 0 before it.
    static func upc(_ text: String) -> String { text.count == 13 && text.first == "0" ? String(text.dropFirst()) : text }

    /// On white with an edge, or with light and dark the other way round.
    private static func framed(_ picture: CGImage, invert: Bool) -> CGImage? {
        let edge = max(picture.width, picture.height) / 20 + 10, w = picture.width + 2 * edge, h = picture.height + 2 * edge
        guard let c = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
        let all = CGRect(x: 0, y: 0, width: w, height: h)
        c.setFillColor(gray: invert ? 0 : 1, alpha: 1)
        c.fill(all)
        c.draw(picture, in: CGRect(x: edge, y: edge, width: picture.width, height: picture.height))
        if invert {
            c.setBlendMode(.difference)
            c.setFillColor(gray: 1, alpha: 1)
            c.fill(all)
        }
        return c.makeImage()
    }
}
