import CoreImage
import UIKit

/// Photos of cards, and what is cut out of them. Off the main thread, one photo at a time.
enum IdPictures {
    /// The long edge a photo is kept at: at 300 dpi a passport needs 2070 pixels, and it may fill only a part of the photo.
    private static let keptEdge = 3500
    /// Edges are looked for in a picture of about this size, and text is read from one of this.
    private static let findEdge = 1000, readEdge = 2000
    /// Whether it is a passport is read from less, and nobody waits longer for that.
    private static let kindEdge = 1400, kindTime = Duration.seconds(3)
    static let previewDpi = 150.0

    /// [seen]: where PrintJet's camera saw it, from 0 to 1. Keeps [photo] in [folder], upright and without what the camera wrote into it, such as the place, and finds the card in it.
    static func take(_ photo: URL, into folder: URL, _ type: IdType, chosen: Bool, seen: Corners? = nil) throws -> IdSide {
        guard let read = ScanImaging.load(photo, maxPixels: keptEdge) else { throw LibraryError("This picture can't be read.") }
        let size = CGSize(width: read.width, height: read.height), to = folder.appendingPathComponent(UUID().uuidString + ".jpg")
        try drawn(size) { UIImage(cgImage: read).draw(in: CGRect(origin: .zero, size: size)) }.write(to: to, options: .atomic)
        return IdSide(file: to, size: size, corners: IdSide.corners(in: size, type) { seen?.on(size) ?? find(to, size, type) }, chosen: chosen)
    }

    /// A JPEG of [size] pixels in ordinary colours, on white.
    private static func drawn(_ size: CGSize, _ draw: () -> Void) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.95) { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            draw()
        }
    }

    /// The card in a photo of [size], or else what looks most like a sheet; nil if it isn't clear where it is.
    static func find(_ file: URL, _ size: CGSize, _ type: IdType) -> Corners? {
        guard let small = ScanImaging.load(file, maxPixels: findEdge) else { return nil }
        return (PaperFinder.find(small) { IdSide.fits($0, type) }?.corners ?? PaperFinder.find(small))?.scaled(size.width / CGFloat(small.width))
    }

    /// The card cut out of its photo, [width] by [height] pixels, turned and filtered; corners with a [radius] are white outside.
    static func card(_ side: IdSide, _ width: Int, _ height: Int, filter: ScanFilter = .original, radius: Double = 0) throws -> CGImage {
        let cut = side.cut, w = Double(max(1, width)), h = Double(max(1, height))
        // Twice the size and then halved, where the photo has enough: small print stays readable.
        let twice = min(cut.width / w, cut.height / h) >= 1.5 ? 2.0 : 1
        let need = min(1, max(w * twice / cut.width, h * twice / cut.height))
        guard let photo = ScanImaging.load(side.file, maxPixels: max(1, Int((max(side.size.width, side.size.height) * need).rounded(.up)))) else { throw LibraryError("A photo is gone. Take it again.") }
        let lies = side.turns % 2 == 0 ? CGSize(width: w * twice, height: h * twice) : CGSize(width: h * twice, height: w * twice)
        let corners = side.corners.scaled(CGFloat(photo.width) / side.size.width)
        guard let straight = photo.straightened(corners, size: lies),
              // As it is, it needn't be drawn a second time.
              let turned = filter == .original && side.turns % 4 == 0 ? straight : ScanImaging.render(ScanImaging.process(straight, filter: filter, turns: side.turns), filter: filter) else { throw LibraryError("The page couldn't be made. Try again.") }
        if twice == 1, radius <= 0 { return turned }
        let format = UIGraphicsImageRendererFormat(), box = CGRect(x: 0, y: 0, width: w, height: h)
        format.scale = 1
        format.opaque = true
        format.preferredRange = .standard
        let out = UIGraphicsImageRenderer(size: box.size, format: format).image { ctx in
            UIColor.white.setFill()
            ctx.fill(box)
            if radius > 0 { UIBezierPath(roundedRect: box, cornerRadius: radius).addClip() }
            ctx.cgContext.interpolationQuality = .high
            UIImage(cgImage: turned).draw(in: box)
        }
        guard let cg = out.cgImage else { throw LibraryError("The page couldn't be made. Try again.") }
        return cg
    }

    /// One side as it looks on the page of [state], at [dpi]. As a page of its own (Original) it keeps its corners and, for the PDF, all its pixels.
    static func onPage(_ side: IdSide, _ place: CGRect, _ state: IdState, dpi: Double = IdLayout.dpi) throws -> CGImage {
        let filter = ScanFilter(rawValue: state.filter) ?? .original
        if state.paper == .original, dpi == IdLayout.dpi { return try card(side, Int(side.cut.width), Int(side.cut.height), filter: filter) }
        return try card(side, Int((place.width * dpi).rounded()), Int((place.height * dpi).rounded()), filter: filter,
                        radius: state.rounded && state.paper != .original ? state.type.radius * dpi : 0)
    }

    /// The text on a side; from its colours, whatever the filter.
    static func read(_ side: IdSide) async throws -> [OcrLine] {
        let picture = try await aside { () -> CGImage in
            let scale = min(1, Double(readEdge) / max(side.cut.width, side.cut.height))
            return try card(side, Int((side.cut.width * scale).rounded()), Int((side.cut.height * scale).rounded()))
        }
        return try await Ocr.lines(in: picture)
    }

    /// Whether a picture shows a card or a passport; nil if that isn't clear, or takes too long.
    @MainActor
    static func recognised(_ photo: URL) async -> IdType? {
        guard let picture = try? await aside({ ScanImaging.load(photo, maxPixels: kindEdge) }) else { return nil }
        var read: [OcrLine]?
        let reading = Task { read = (try? await Ocr.lines(in: picture)) ?? [] }
        defer { reading.cancel() }
        let end = ContinuousClock.now + kindTime
        while read == nil, ContinuousClock.now < end, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(30)) }
        guard let lines = read else { return nil }
        return IdPapers.type(of: lines, size: CGSize(width: picture.width, height: picture.height)) ?? IdPapers.type(in: lines)
    }
}
