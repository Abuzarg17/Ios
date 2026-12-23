import UIKit

/// A picture as the AI gets it: the positions it gives are pixels of this [width] x [height].
struct AIPicture {
    var attachment: Attachment
    var width: Int
    var height: Int
}

enum AIPictures {
    private static let edge = 2576

    /// Writes a picture, upright, as a JPEG into [dir], no larger than the AI looks at: a larger one
    /// would be shrunk on the server, and positions would no longer fit the picture sent.
    static func of(_ file: URL, in dir: URL) throws -> AIPicture {
        guard let image = ScanImaging.load(file, maxPixels: edge) else { throw LibraryError("A picture can't be read.") }
        return try of(image, in: dir)
    }

    static func of(_ image: CGImage, in dir: URL) throws -> AIPicture {
        let (w, h) = size(image.width, image.height)
        let to = dir.appendingPathComponent("ai-\(UUID().uuidString).jpg")
        try jpeg(image, width: w, height: h, quality: 0.9, to: to)
        return AIPicture(attachment: Attachment(file: to, mime: Attachment.jpeg), width: w, height: h)
    }

    static func jpeg(_ image: CGImage, width: Int, height: Int, quality: CGFloat, to file: URL) throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let data = UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format).jpegData(withCompressionQuality: quality) { ctx in
            UIColor.white.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
            UIImage(cgImage: image).draw(in: CGRect(x: 0, y: 0, width: width, height: height))
        }
        do { try data.write(to: file) } catch { throw LibraryError("The picture couldn't be prepared. The iPhone may be full.") }
    }

    /// The largest size of the same shape the model takes as it is: 2576 pixels an edge, 4784 squares of 28 pixels.
    static func size(_ width: Int, _ height: Int) -> (Int, Int) {
        func squares(_ n: Int) -> Int { (n + 27) / 28 }
        func fits(_ w: Int, _ h: Int) -> Bool { squares(w) * 28 <= edge && squares(h) * 28 <= edge && squares(w) * squares(h) <= 4784 }
        if fits(width, height) { return (width, height) }
        let long = max(width, height), short = min(width, height)
        // Halves go to the even number, as on the server.
        func other(_ n: Int) -> Int { max(1, Int((Double(n) / (Double(long) / Double(short))).rounded(.toNearestOrEven))) }
        var low = 1, high = long
        while low + 1 < high {
            let middle = (low + high) / 2
            if fits(middle, other(middle)) { low = middle } else { high = middle }
        }
        return width >= height ? (low, other(low)) : (other(low), low)
    }
}
