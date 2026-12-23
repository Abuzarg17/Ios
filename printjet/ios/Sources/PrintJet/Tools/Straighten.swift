import CoreImage
import CoreImage.CIFilterBuiltins
import Vision

extension CGImage {
    /**
     What lies between [corners] (in this picture's pixels), seen straight from above, as a new picture
     of [size] pixels, or of its own size: a photo of a sheet becomes the sheet. Off the main thread.
     */
    func straightened(_ corners: Corners, size: CGSize? = nil) -> CGImage? {
        let size = size ?? corners.size
        let to = CGRect(x: 0, y: 0, width: max(1, size.width.rounded()), height: max(1, size.height.rounded()))
        // Core Image counts from the lower edge.
        func up(_ p: CGPoint) -> CGPoint { CGPoint(x: p.x, y: CGFloat(height) - p.y) }
        let filter = CIFilter.perspectiveCorrection()
        filter.inputImage = CIImage(cgImage: self)
        (filter.topLeft, filter.topRight) = (up(corners.topLeft), up(corners.topRight))
        (filter.bottomLeft, filter.bottomRight) = (up(corners.bottomLeft), up(corners.bottomRight))
        guard let out = filter.outputImage, out.extent.width > 0, out.extent.height > 0, !out.extent.isInfinite else { return nil }
        // It chooses a size of its own; the content is the same.
        let fitted = out.transformed(by: CGAffineTransform(translationX: -out.extent.minX, y: -out.extent.minY))
            .transformed(by: CGAffineTransform(scaleX: to.width / out.extent.width, y: to.height / out.extent.height))
        return ScanImaging.context.createCGImage(fitted, from: to, format: .RGBA8, colorSpace: colorSpace.flatMap { $0.model == .rgb ? $0 : nil } ?? CGColorSpaceCreateDeviceRGB())
    }
}

/// Finds a sheet or a card in a photo by itself.
enum PaperFinder {
    /// Its corners in the picture's pixels; nil if none is seen clearly. Off the main thread.
    static func find(_ image: CGImage) -> Corners? { page(image) ?? boxes(image, most: 1).first }

    /// How something of a known shape was found, for ToolChecks.
    enum Way: String { case page = "as a page", box = "as a rectangle", own = "by PrintJet's own search" }

    /**
     Something whose shape is known, such as a card: the first outline that [fits] it. A table or a part of the
     card can be seen more clearly than the card itself, and Vision's page finder doesn't run on every device.
     */
    static func find(_ image: CGImage, where fits: (Corners) -> Bool) -> (corners: Corners, way: Way)? {
        if let seen = page(image), fits(seen) { return (seen, .page) }
        if let seen = boxes(image, most: 6).first(where: fits) { return (seen, .box) }
        return withoutActuallyEscaping(fits) { fits in ScanImaging.raster(image, image.width, image.height).flatMap { ScanPaperFinder.find($0, where: fits) } }.map { ($0, .own) }
    }

    /// It knows paper better than the search for rectangles, but isn't on every device.
    private static func page(_ image: CGImage) -> Corners? {
        let page = VNDetectDocumentSegmentationRequest()
        try? VNImageRequestHandler(cgImage: image).perform([page])
        return page.results?.first.flatMap { $0.confidence >= 0.5 ? corners($0, image) : nil }
    }

    private static func boxes(_ image: CGImage, most: Int) -> [Corners] {
        let box = VNDetectRectanglesRequest()
        box.minimumConfidence = 0.6
        box.minimumSize = 0.25
        box.minimumAspectRatio = 0.3
        box.maximumObservations = most
        try? VNImageRequestHandler(cgImage: image).perform([box])
        return (box.results ?? []).compactMap { corners($0, image) }
    }

    private static func corners(_ seen: VNRectangleObservation, _ image: CGImage) -> Corners? {
        let w = CGFloat(image.width), h = CGFloat(image.height)
        let c = Corners([seen.topLeft, seen.topRight, seen.bottomRight, seen.bottomLeft].map { CGPoint(x: min(1, max(0, $0.x)) * w, y: (1 - min(1, max(0, $0.y))) * h) })
        return c.isSound(apart: min(w, h) / 20) ? c : nil
    }
}
