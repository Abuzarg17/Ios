import UIKit
import PDFKit
import CoreImage

/**
 What is being printed: pages from PDFs and photos, in order, so more files can be added to a job.

 Sheets are laid out by [Imposition] and drawn by [Renderer.drawFace], for the preview and for the
 job, so what you see is what the printer gets. Photos stay files ([PhotoSource]) and are decoded
 at the size each sheet needs; previews and the job are drawn off the main thread.
 */
final class PrintDocument {

    enum Page {
        /// With what was put on it afterwards: signatures, filled-in fields, drawings.
        case pdf(CGPDFPage, turn: Int, marks: [PDFAnnotation])
        case image(PhotoSource)
    }

    private(set) var title: String
    /// Whether it is from a private document of My files, whose name isn't told to anybody, and from which.
    var origin = PrintOrigin() { didSet { markCopies() } }
    private(set) var pages: [Page]
    /// Keeps the PDF documents that own the CGPDFPages alive.
    private var owners: [PDFDocument]
    /// The files of these PDFs; those of a private document go with it, the others when PrintJet starts again.
    private var copies: [Copy] = []

    private final class Copy {
        let url: URL
        var goes = false
        init(_ url: URL) { self.url = url }
        deinit { if goes { try? FileManager.default.removeItem(at: url) } }
    }

    private func markCopies() { if origin.isPrivate == true { for one in copies { one.goes = true } } }

    /// True when every page is a photo: photo sizes and layouts apply.
    var isPhotos: Bool { pages.allSatisfy { if case .image = $0 { true } else { false } } }
    var pageCount: Int { pages.count }
    /// Drawn sheet previews, dropped when pages are added or removed.
    private let previews = NSCache<NSString, UIImage>()
    /// Drawn page thumbnails for the page picker, dropped likewise.
    private let thumbnails = NSCache<NSString, UIImage>()
    /// Goes up whenever pages are added or removed.
    private(set) var version = 0

    private init(title: String, pages: [Page], owners: [PDFDocument]) {
        self.title = title
        self.pages = pages
        self.owners = owners
        previews.countLimit = 24
        // About a hundred page thumbnails; a picker of hundreds draws the rest again as they scroll in.
        thumbnails.totalCostLimit = 32 * 1024 * 1024
    }

    static func pdf(_ data: Data, title: String) -> PrintDocument? {
        guard let doc = PDFDocument(data: data) else { return nil }
        return pdf(doc, title: title)
    }

    private static func pdf(_ doc: PDFDocument, title: String) -> PrintDocument? {
        guard doc.pageCount > 0 else { return nil }
        let pages = (0..<doc.pageCount).compactMap { i -> Page? in
            guard let page = doc.page(at: i), let ref = page.pageRef else { return nil }
            let marks = page.annotations.filter(prints), turn = rotation(ref)
            // PDFKit turns a mark by its page's rotation when it draws it, and drawPage turns the page
            // already. [ref] forgets its turn with it, so that was read before; the file doesn't change.
            if !marks.isEmpty { page.rotation = 0 }
            return .pdf(ref, turn: turn, marks: marks)
        }
        return pages.isEmpty ? nil : PrintDocument(title: title, pages: pages, owners: [doc])
    }

    /// Whether a mark on a page belongs on paper: a note's pop-up or the frame of a link doesn't.
    private static func prints(_ mark: PDFAnnotation) -> Bool {
        let flags = (mark.value(forAnnotationKey: .flags) as? NSNumber)?.intValue ?? 0
        let hidden = 2, print = 4
        return mark.type != "Popup" && flags & print != 0 && flags & hidden == 0
    }

    /// Pictures made in the app (the passport sheet, screenshot samples).
    static func images(_ images: [UIImage], title: String? = nil) -> PrintDocument? {
        photos(images.compactMap { PhotoSource($0) }, title: title)
    }

    /// Photos from the picker or Files, kept as files.
    static func photos(_ photos: [PhotoSource], title: String? = nil) -> PrintDocument? {
        guard !photos.isEmpty else { return nil }
        return PrintDocument(title: title ?? (photos.count == 1 ? "Photo" : "\(photos.count) photos"), pages: photos.map(Page.image), owners: [])
    }

    /// Opens a file from Files, Mail or the share sheet. The file is copied first, so it stays
    /// readable after access to the original ends; nothing is decoded here.
    static func file(at url: URL) -> PrintDocument? {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let copy = PhotoFiles.copy(url) else { return nil }
        let title = url.deletingPathExtension().lastPathComponent
        if url.pathExtension.lowercased() == "pdf" || Self.startsWithPDF(copy) {
            // The pages of a locked one would come out empty.
            guard let doc = PDFDocument(url: copy), !doc.isLocked else {
                try? FileManager.default.removeItem(at: copy)
                return nil
            }
            let made = pdf(doc, title: title)
            made?.copies = [Copy(copy)]
            return made
        }
        guard let photo = PhotoSource(file: copy, ownsFile: true) else { return nil }
        return PrintDocument(title: title, pages: [.image(photo)], owners: [])
    }

    /// Whether it is a PDF that opens only with a password.
    static func isLocked(_ url: URL) -> Bool {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        return PDFDocument(url: url)?.isLocked == true
    }

    private static func startsWithPDF(_ url: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return false }
        defer { try? handle.close() }
        return (try? handle.read(upToCount: 4)) == Data("%PDF".utf8)
    }

    static func testPage(printerName: String) -> PrintDocument {
        pdf(TestPage.render(printerName: printerName), title: "Test page")!
    }

    /// Adds another file's pages after these ("+" on the print screen).
    func append(_ other: PrintDocument) {
        pages += other.pages
        owners += other.owners
        copies += other.copies
        if other.origin.isPrivate == true { origin = .of([origin, other.origin]) } else { markCopies() }
        if !title.hasSuffix("+ more") { title += " + more" }
        changed()
    }

    func remove(at index: Int) {
        guard pages.indices.contains(index), pages.count > 1 else { return }
        pages.remove(at: index)
        changed()
    }

    private func changed() {
        version += 1
        previews.removeAllObjects()
        thumbnails.removeAllObjects()
    }

    /// Size of page [index] as displayed, with a PDF page's own rotation applied.
    func size(_ index: Int) -> CGSize { renderer.size(index) }

    /// The pages as they are now, for drawing on another thread.
    var renderer: Renderer { Renderer(pages: pages, isPhotos: isPhotos) }

    // MARK: - Layout

    func plan(options: PrintOptions, selected: Set<Int>, printerDuplex: Bool) -> JobPlan {
        let chosen = Imposition.pages(count: pageCount, options: options, selected: selected)
        let faces = Imposition.faces(pages: chosen, size: size, options: options, photos: isPhotos)
        return Imposition.plan(faces: faces, options: options, printerDuplex: printerDuplex)
    }

    /// The faces of the sheets, before copies, for the preview.
    func previewFaces(options: PrintOptions, selected: Set<Int>) -> [Face] {
        let chosen = Imposition.pages(count: pageCount, options: options, selected: selected)
        return Imposition.faces(pages: chosen, size: size, options: options, photos: isPhotos)
    }

    // MARK: - Drawing

    /// A picture of one sheet side, [width] points wide. Drawn off the main thread, a few at a
    /// time, and kept while the pages stay the same. nil if the view went away first.
    @MainActor
    func preview(face: Face, options: PrintOptions, width: CGFloat) async -> UIImage? {
        let key = "\(version)|\(width)|\(face)|\(options)" as NSString
        if let hit = previews.object(forKey: key) { return hit }
        let renderer = self.renderer
        let image = await DecodeGate.previews.run { renderer.preview(face: face, options: options, width: width) }
        if let image { previews.setObject(image, forKey: key) }
        return image
    }

    /**
     One sheet side for the full-screen viewer, [longSide] pixels on its long side, drawn by the
     same code as the preview and the job. Not kept in the preview cache (a 2400 px sheet is about
     16 MB): the viewer holds the one on screen. Drawn off the main thread, two at a time with the
     previews (DecodeGate), so 48 MP photos never decode together. nil if cancelled first.
     */
    @MainActor
    func sheetImage(face: Face, options: PrintOptions, longSide: Int) async -> UIImage? {
        let renderer = self.renderer
        return await DecodeGate.previews.run { renderer.sheet(face: face, options: options, longSide: longSide) }
    }

    /// One source page on its own, [height] points tall, for the page picker. Drawn off the main
    /// thread (two at a time, with the sheet previews, so 48 MP photos never decode together) and
    /// kept while the pages stay the same. nil if the page scrolled away first.
    @MainActor
    func thumbnail(_ index: Int, height: CGFloat) async -> UIImage? {
        let key = thumbnailKey(index, height)
        if let hit = thumbnails.object(forKey: key) { return hit }
        let renderer = self.renderer
        let image = await DecodeGate.previews.run { renderer.thumbnail(index, height: height) }
        if let image {
            let pixels = image.size.width * image.size.height * image.scale * image.scale
            thumbnails.setObject(image, forKey: key, cost: Int(pixels) * 4)
        }
        return image
    }

    /// A thumbnail drawn before, so a page scrolled back into view shows at once.
    func cachedThumbnail(_ index: Int, height: CGFloat) -> UIImage? {
        thumbnails.object(forKey: thumbnailKey(index, height))
    }

    private func thumbnailKey(_ index: Int, _ height: CGFloat) -> NSString {
        "\(version)|\(index)|\(height)" as NSString
    }

    /// The job as a PDF file, one page per face, on the chosen paper. Drawn off the main thread
    /// a page at a time; photos are decoded at 300 dpi one by one and stored as JPEG.
    @MainActor
    func writePDF(faces: [Face], options: PrintOptions, to url: URL) async throws {
        let renderer = self.renderer
        let drawing = Task.detached(priority: .userInitiated) {
            try renderer.writePDF(faces: faces, options: options, to: url)
        }
        // Cancel print: the drawing stops between pages.
        try await withTaskCancellationHandler {
            try await drawing.value
        } onCancel: {
            drawing.cancel()
        }
    }

    /// Writes the job PDF to a new temporary file on this thread (the share sheet's system
    /// print dialog, which needs it at once).
    func pdfFile(faces: [Face], options: PrintOptions) throws -> URL {
        let url = PhotoFiles.newURL(extension: "pdf")
        try renderer.writePDF(faces: faces, options: options, to: url)
        return url
    }

    /// Draws sheets; a copy of the document's pages, safe to use on any thread.
    struct Renderer: @unchecked Sendable {
        let pages: [Page]
        let isPhotos: Bool

        func size(_ index: Int) -> CGSize {
            guard pages.indices.contains(index) else { return CGSize(width: 1, height: 1) }
            switch pages[index] {
            case .pdf(let page, let turn, _):
                let box = PrintDocument.shown(page)
                return turn % 180 == 0 ? box.size : CGSize(width: box.height, height: box.width)
            case .image(let photo):
                return photo.pixelSize
            }
        }

        func preview(face: Face, options: PrintOptions, width: CGFloat) -> UIImage {
            let paper = options.paper.size
            let format = UIGraphicsImageRendererFormat()
            format.scale = 2
            return picture(face: face, options: options, size: CGSize(width: width, height: width * paper.height / paper.width), format: format)
        }

        /// The full-screen viewer's sheet: [longSide] pixels tall (sheets are portrait), 8-bit
        /// colour (a wide-colour bitmap would take twice the memory).
        func sheet(face: Face, options: PrintOptions, longSide: Int) -> UIImage {
            let paper = options.paper.size
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            format.preferredRange = .standard
            let h = CGFloat(longSide)
            return picture(face: face, options: options, size: CGSize(width: (h * paper.width / paper.height).rounded(), height: h), format: format)
        }

        /// A sheet side as a picture of [size] points, white paper, grey when printing in grayscale.
        private func picture(face: Face, options: PrintOptions, size: CGSize, format: UIGraphicsImageRendererFormat) -> UIImage {
            let paper = options.paper.size
            let photos = PhotoDrawing(target: .screen, pixelsPerPoint: size.width / paper.width * format.scale)
            let image = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
                UIColor.white.setFill()
                ctx.fill(CGRect(origin: .zero, size: size))
                ctx.cgContext.scaleBy(x: size.width / paper.width, y: size.height / paper.height)
                drawFace(face, in: ctx.cgContext, options: options, photos: photos)
            }
            return options.color == .grayscale ? image.grayscale() : image
        }

        func thumbnail(_ index: Int, height: CGFloat) -> UIImage {
            let s = size(index)
            let w = max(1, height * s.width / s.height)
            let format = UIGraphicsImageRendererFormat()
            format.scale = 2
            let photos = PhotoDrawing(target: .screen, pixelsPerPoint: format.scale)
            return UIGraphicsImageRenderer(size: CGSize(width: w, height: height), format: format).image { ctx in
                UIColor.white.setFill()
                ctx.fill(CGRect(x: 0, y: 0, width: w, height: height))
                drawPage(index, in: CGRect(x: 0, y: 0, width: w, height: height), rotate: false, cg: ctx.cgContext, photos: photos)
            }
        }

        func writePDF(faces: [Face], options: PrintOptions, to url: URL) throws {
            let photos = PhotoDrawing.print()
            try PDFStream.write(to: url, pageSize: options.paper.size, pages: faces.count) { i, cg in
                drawFace(faces[i], in: cg, options: options, photos: photos)
            }
        }

        /// Draws one sheet side onto portrait paper (UIKit coordinates, origin top-left).
        func drawFace(_ face: Face, in cg: CGContext, options: PrintOptions, photos: PhotoDrawing) {
            let paper = options.paper.size
            cg.saveGState()
            if face.rotated180 {
                cg.translateBy(x: paper.width, y: paper.height)
                cg.rotate(by: .pi)
            }
            if face.landscape {
                // Logical landscape coordinates onto the portrait sheet.
                cg.translateBy(x: paper.width, y: 0)
                cg.rotate(by: .pi / 2)
            }
            for p in face.placements { draw(p, in: cg, options: options, photos: photos) }

            let photoTiles = isPhotos && options.imageSize != .fullPage && options.layout == .single
            cg.setStrokeColor(UIColor(white: 0.55, alpha: 1).cgColor)
            cg.setLineWidth(0.5)
            if photoTiles {
                // Crop marks in the gap, lined up with each photo's edges, so nothing is printed on
                // the photo itself and a cut on the marks gives the exact size.
                for cell in face.cells { PrintDocument.cropMarks(around: cell, in: cg) }
            } else if options.borderLines || options.layout.isPoster {
                for cell in face.cells { cg.stroke(cell) }
            }
            cg.restoreGState()
        }

        private func draw(_ p: Placement, in cg: CGContext, options: PrintOptions, photos: PhotoDrawing) {
            // A poster tile shows part of a page scaled up to cover all the tiles.
            let area = CGRect(
                x: p.cell.minX - p.crop.minX / p.crop.width * p.cell.width,
                y: p.cell.minY - p.crop.minY / p.crop.height * p.cell.height,
                width: p.cell.width / p.crop.width,
                height: p.cell.height / p.crop.height
            )
            let s = size(p.item)
            // Turn a page to fit a cell of the other orientation (n-up, photo cells), unless the
            // orientation was chosen by hand.
            let rotate = options.orientation == .auto && s.width != s.height && area.width != area.height
                && (s.width > s.height) != (area.width > area.height)
            let content = rotate ? CGSize(width: s.height, height: s.width) : s

            let rect: CGRect
            switch options.scaling {
            // An ID card keeps its size to the millimetre, whatever the printer's margins.
            case .fit where options.layout == .single && isRealSize(p.item) && RealSize.prints(content, in: area.size):
                rect = CGRect(x: area.midX - content.width / 2, y: area.midY - content.height / 2, width: content.width, height: content.height)
            case .stretch:
                rect = area
            case .fit, .crop:
                let scale = options.scaling == .fit
                    ? min(area.width / content.width, area.height / content.height)
                    : max(area.width / content.width, area.height / content.height)
                let w = content.width * scale, h = content.height * scale
                let y = options.position == .top ? area.minY : area.midY - h / 2
                rect = CGRect(x: area.midX - w / 2, y: y, width: w, height: h)
            }
            cg.saveGState()
            cg.clip(to: p.cell)
            drawPage(p.item, in: rect, rotate: rotate, cg: cg, photos: photos)
            cg.restoreGState()
        }

        /// Whether page [index] is from a PDF that says it has to be printed at its own size (RealSize.swift).
        private func isRealSize(_ index: Int) -> Bool {
            guard pages.indices.contains(index), case .pdf(let page, _, _) = pages[index] else { return false }
            PrintDocument.pdfLock.lock()
            defer { PrintDocument.pdfLock.unlock() }
            return page.document.map(PrintDocument.isRealSize) ?? false
        }

        /// Draws page [index] filling [rect], turned 90° when [rotate].
        private func drawPage(_ index: Int, in rect: CGRect, rotate: Bool, cg: CGContext, photos: PhotoDrawing) {
            guard pages.indices.contains(index) else { return }
            cg.saveGState()
            cg.translateBy(x: rect.midX, y: rect.midY)
            if rotate { cg.rotate(by: .pi / 2) }
            let w = rotate ? rect.height : rect.width
            let h = rotate ? rect.width : rect.height
            let r = CGRect(x: -w / 2, y: -h / 2, width: w, height: h)
            switch pages[index] {
            case .image(let photo):
                photos.draw(photo, in: r, cg: cg)
            case .pdf(let page, let turn, let marks):
                let box = PrintDocument.shown(page)
                let shown = turn % 180 == 0 ? box.size : CGSize(width: box.height, height: box.width)
                // PDF space is y-up: flip into r, scale the shown page to it, apply the page's
                // own /Rotate (clockwise), then move what shows of it to the origin.
                cg.translateBy(x: r.minX, y: r.maxY)
                cg.scaleBy(x: 1, y: -1)
                cg.scaleBy(x: w / shown.width, y: h / shown.height)
                cg.concatenate(PrintDocument.pageTransform(turn, box.size))
                cg.translateBy(x: -box.minX, y: -box.minY)
                cg.clip(to: box)
                // Previews and the job draw on background threads; one PDF page at a time.
                PrintDocument.pdfLock.lock()
                cg.drawPDFPage(page)
                for mark in marks {
                    cg.saveGState()
                    mark.draw(with: .mediaBox, in: cg)
                    cg.restoreGState()
                }
                PrintDocument.pdfLock.unlock()
            }
            cg.restoreGState()
        }
    }

    fileprivate static let pdfLock = NSLock()

    /// Short marks just outside each corner, along the photo's edges.
    fileprivate static func cropMarks(around r: CGRect, in cg: CGContext) {
        let gap: CGFloat = 1, len: CGFloat = 4
        for (x, sx) in [(r.minX, -1.0), (r.maxX, 1.0)] {
            for (y, sy) in [(r.minY, -1.0), (r.maxY, 1.0)] {
                cg.move(to: CGPoint(x: x + sx * gap, y: y)); cg.addLine(to: CGPoint(x: x + sx * (gap + len), y: y))
                cg.move(to: CGPoint(x: x, y: y + sy * gap)); cg.addLine(to: CGPoint(x: x, y: y + sy * (gap + len)))
            }
        }
        cg.strokePath()
    }

    /// Whether a PDF says that its pages have to be printed at their own size (RealSize.swift).
    static func isRealSize(_ document: CGPDFDocument) -> Bool {
        var on: CGPDFBoolean = 0, count: CGPDFInteger = 0
        guard let catalog = document.catalog, CGPDFDictionaryGetBoolean(catalog, RealSize.mark, &on), on != 0 else { return false }
        // PrintJet for Android doesn't say how many.
        return !CGPDFDictionaryGetInteger(catalog, RealSize.pages, &count) || count == document.numberOfPages
    }

    /// What a PDF page shows: what was cropped away isn't printed either.
    fileprivate static func shown(_ page: CGPDFPage) -> CGRect {
        let paper = page.getBoxRect(.mediaBox), shown = page.getBoxRect(.cropBox).intersection(paper)
        return shown.width >= 1 && shown.height >= 1 ? shown : paper
    }

    fileprivate static func rotation(_ page: CGPDFPage) -> Int {
        ((Int(page.rotationAngle) % 360) + 360) % 360
    }

    /// Maps unrotated page space onto the page as shown, for /Rotate 0, 90, 180 or 270.
    fileprivate static func pageTransform(_ turn: Int, _ s: CGSize) -> CGAffineTransform {
        switch turn {
        case 90: CGAffineTransform(a: 0, b: -1, c: 1, d: 0, tx: 0, ty: s.width)
        case 180: CGAffineTransform(a: -1, b: 0, c: 0, d: -1, tx: s.width, ty: s.height)
        case 270: CGAffineTransform(a: 0, b: 1, c: -1, d: 0, tx: s.height, ty: 0)
        default: .identity
        }
    }
}

private extension UIImage {
    static let mono = CIContext()

    func grayscale() -> UIImage {
        guard let ci = CIImage(image: self), let filter = CIFilter(name: "CIPhotoEffectMono") else { return self }
        filter.setValue(ci, forKey: kCIInputImageKey)
        guard let out = filter.outputImage, let cg = Self.mono.createCGImage(out, from: out.extent) else { return self }
        return UIImage(cgImage: cg, scale: scale, orientation: imageOrientation)
    }
}

/// The built-in test page: colour swatches, a grey ramp and line detail.
enum TestPage {
    static func render(printerName: String) -> Data {
        let page = CGRect(x: 0, y: 0, width: 595, height: 842)
        return UIGraphicsPDFRenderer(bounds: page).pdfData { ctx in
            ctx.beginPage()
            let cg = ctx.cgContext
            let ink = UIColor(red: 0.06, green: 0.1, blue: 0.19, alpha: 1)
            let margin: CGFloat = 48
            func text(_ s: String, _ y: CGFloat, size: CGFloat, bold: Bool = false, color: UIColor = ink) {
                let font = bold ? UIFont.boldSystemFont(ofSize: size) : UIFont.systemFont(ofSize: size)
                (s as NSString).draw(at: CGPoint(x: margin, y: y), withAttributes: [.font: font, .foregroundColor: color])
            }
            cg.setStrokeColor(ink.cgColor)
            cg.stroke(page.insetBy(dx: 24, dy: 24))
            text("PrintJet", margin, size: 34, bold: true)
            UIColor(red: 0.12, green: 0.37, blue: 0.86, alpha: 1).setFill()
            cg.fill(CGRect(x: margin, y: margin + 46, width: 80, height: 4))
            text("Test page", margin + 70, size: 20, bold: true)
            text("Printer: \(printerName)", margin + 100, size: 13)
            text("Sent: " + Date().formatted(date: .abbreviated, time: .shortened), margin + 120, size: 13)
            text("If you can read this, PrintJet reached your printer.", margin + 140, size: 11, color: .darkGray)

            var y = margin + 180
            text("Colour", y, size: 13, bold: true); y += 22
            let swatches: [UIColor] = [.cyan, .magenta, .yellow, .black, .red, .green, .blue]
            let sw = (page.width - 2 * margin) / CGFloat(swatches.count)
            for (i, c) in swatches.enumerated() {
                c.setFill(); cg.fill(CGRect(x: margin + CGFloat(i) * sw, y: y, width: sw - 6, height: 50))
            }
            y += 80
            text("Greyscale", y, size: 13, bold: true); y += 22
            let steps = 11
            let gw = (page.width - 2 * margin) / CGFloat(steps)
            for i in 0..<steps {
                UIColor(white: 1 - CGFloat(i) / CGFloat(steps - 1), alpha: 1).setFill()
                cg.fill(CGRect(x: margin + CGFloat(i) * gw, y: y, width: gw, height: 30))
            }
            cg.stroke(CGRect(x: margin, y: y, width: page.width - 2 * margin, height: 30))
            y += 60
            text("Line detail", y, size: 13, bold: true); y += 24
            for i in 0..<20 {
                cg.setLineWidth(0.25 + CGFloat(i) * 0.1)
                cg.move(to: CGPoint(x: margin + CGFloat(i) * 24, y: y))
                cg.addLine(to: CGPoint(x: margin + CGFloat(i) * 24 + 12, y: y + 60))
                cg.strokePath()
            }
            text("PrintJet for iPhone", page.height - margin - 14, size: 10, color: .darkGray)
        }
    }
}
