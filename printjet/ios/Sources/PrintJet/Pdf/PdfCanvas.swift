import UIKit

/// What PrintJet puts on pages, drawn as in UIKit and handed on as a PDF: text stays text, and lines stay sharp.
enum PdfCanvas {
    /**
     A page of [size] points with what [draw] draws on it, for PdfRaw's `drawing(of:)`. The origin is the
     left upper corner; UIKit's own drawing (NSAttributedString.draw, UIBezierPath, UIImage.draw) works too.
     The page itself is empty, not white. Off the main thread.
     */
    static func page(_ size: PdfSize, _ draw: (CGContext) throws -> Void) throws -> PdfRaw {
        var problem: (any Error)?
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: size.width, height: size.height)).pdfData { page in
            page.beginPage()
            do { try draw(page.cgContext) } catch { problem = error }
        }
        if let problem { throw problem }
        return try PdfRaw(data)
    }
}
