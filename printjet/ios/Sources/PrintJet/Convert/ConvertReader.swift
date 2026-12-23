import ImageIO
import PDFKit
import UIKit
import UniformTypeIdentifiers

/// A page to take a picture of; its size is in points.
struct ConvertPage {
    var width: Double
    var height: Double
    /// It has only its own pixels, where a page of a PDF is sharp at any size.
    var isPicture: Bool
    /// Its picture on white, this many pixels to a point.
    var draw: (Double) throws -> CGImage
}

/// The pages of PDFs and pictures, one file after the other: as pictures, or as words with their places.
enum ConvertReader {
    /// With fewer letters and digits than this a page of a PDF has no text of its own.
    private static let few = 12
    /// On paper the short side of a picture is as wide as A4.
    fileprivate static let paper = 595.0

    static func isPicture(_ file: URL) -> Bool { DocKind.of(file.pathExtension) == .picture }

    /// Which of the pictures in a file are pages: a TIFF from a scanner or a fax can have several.
    static func pictures(_ file: URL) -> [Int] {
        guard ["tif", "tiff"].contains(file.pathExtension.lowercased()), let source = CGImageSourceCreateWithURL(file as CFURL, nil), case let count = CGImageSourceGetCount(source), count > 1 else { return [0] }
        let pages = ConvertPages.among((0..<count).map { i in
            let about = CGImageSourceCopyPropertiesAtIndex(source, i, nil) as? [CFString: Any]
            return [kCGImagePropertyPixelWidth, kCGImagePropertyPixelHeight].compactMap { (about?[$0] as? NSNumber)?.intValue }.max() ?? 0
        })
        return pages.isEmpty ? [0] : pages
    }

    // MARK: - As pictures

    /// Hands on one page after the other, with its place and how many there are; [only] these of each file. Away from the main thread.
    static func pages(_ files: [URL], only: Range<Int>? = nil, _ take: (_ page: ConvertPage, _ index: Int, _ of: Int) throws -> Void) throws {
        let docs = try files.map { try isPicture($0) ? nil : PdfFile.open($0) }, pictures = zip(files, docs).map { $1 == nil ? Self.pictures($0) : [] }
        let count = zip(docs, pictures).reduce(0) { $0 + ($1.0?.pageCount ?? $1.1.count) }
        var n = 0
        for (f, file) in files.enumerated() {
            for i in only ?? 0..<(docs[f]?.pageCount ?? pictures[f].count) {
                try Task.checkCancellation()
                try autoreleasepool { try take(try docs[f].map { try page($0, i) } ?? picture(file, pictures[f][i]), n, count) }
                n += 1
            }
        }
    }

    private static func page(_ doc: PDFDocument, _ i: Int) throws -> ConvertPage {
        guard let page = doc.page(at: i) else { throw LibraryError("Page \(i + 1) can't be read. The file may be damaged.") }
        let size = shown(page)
        return ConvertPage(width: size.width, height: size.height, isPicture: false) { scale in
            let edge = max(size.width, size.height) * scale
            // Half as large where the memory isn't enough.
            guard let image = DocText.image(of: page, edge: edge) ?? DocText.image(of: page, edge: edge / 2), let white = onWhite(image) else { throw LibraryError("Page \(i + 1) can't be drawn. The file may be damaged.") }
            return white
        }
    }

    private static func picture(_ file: URL, _ i: Int) throws -> ConvertPage {
        guard let source = CGImageSourceCreateWithURL(file as CFURL, nil), let about = CGImageSourceCopyPropertiesAtIndex(source, i, nil) as? [CFString: Any],
              let w = (about[kCGImagePropertyPixelWidth] as? NSNumber)?.doubleValue, let h = (about[kCGImagePropertyPixelHeight] as? NSNumber)?.doubleValue, w > 0, h > 0 else { throw unreadable }
        // 5 to 8 stand for a picture that lies on its side.
        let lies = ((about[kCGImagePropertyOrientation] as? NSNumber)?.intValue ?? 1) > 4
        return ConvertPage(width: (lies ? h : w) * ConvertScale.picture, height: (lies ? w : h) * ConvertScale.picture, isPicture: true) { scale in
            try picture(file, edge: min(max(w, h), max(w, h) * ConvertScale.picture * scale), page: i)
        }
    }

    /// Upright, on white, its long side no longer than [edge]. [page]: one of [pictures].
    static func picture(_ file: URL, edge: Double, page: Int = 0) throws -> CGImage {
        guard let image = ScanImaging.load(file, maxPixels: max(1, Int(edge)), page: page), let white = onWhite(image) else { throw unreadable }
        return white
    }

    private static let unreadable = LibraryError("This picture can't be read.")

    /// What shows through becomes white, as on paper; a JPEG would make it black.
    private static func onWhite(_ image: CGImage) -> CGImage? {
        if [.none, .noneSkipFirst, .noneSkipLast].contains(image.alphaInfo) { return image }
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let paper = CGContext(data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: 0, space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        let all = CGRect(x: 0, y: 0, width: image.width, height: image.height)
        paper.setFillColor(red: 1, green: 1, blue: 1, alpha: 1)
        paper.fill(all)
        paper.draw(image, in: all)
        return paper.makeImage()
    }

    static func write(_ image: CGImage, to file: URL, quality: Double = 0.85) throws {
        let data = NSMutableData()
        guard let out = CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil) else { throw unreadable }
        CGImageDestinationAddImage(out, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        guard CGImageDestinationFinalize(out) else { throw unreadable }
        try (data as Data).write(to: file)
    }

    /// A page's size as it is shown, turned and cropped.
    private static func shown(_ page: PDFPage) -> CGSize {
        let box = page.bounds(for: .cropBox)
        return page.rotation % 180 == 0 ? box.size : CGSize(width: box.height, height: box.width)
    }

    /// The paper for a document made from [file]: that of its first page, or the usual one here.
    static func paper(_ file: URL) -> ConvertDocx.Paper {
        let usual = HtmlPdf.paper(), size = isPicture(file) ? usual : (PDFDocument(url: file)?.page(at: 0)).map(shown) ?? usual
        // Odd sizes, such as a till receipt or a poster, aren't paper to write on.
        let fits = [size.width, size.height].allSatisfy { 280...1300 ~= $0 }
        return ConvertDocx.Paper(width: fits ? size.width : usual.width, height: fits ? size.height : usual.height)
    }

    // MARK: - As words

    /**
     The words of every page. A PDF gives its own; pages without any and pictures are read on the iPhone,
     and so are those with only a few, which can be a stamp on a scan: what says more counts. [kept] is
     the text of each file's pages as Get text has it, perhaps corrected: it saves the reading. [missing]
     are the pages that couldn't be read, counted from 0; if that is all of them it throws.
     */
    static func words(_ files: [URL], kept: [[TextPage?]?] = [], progress: @escaping (Double) -> Void) async throws -> (pages: [ConvertWords], missing: [Int]) {
        var docs: [(doc: PDFDocument?, fonts: ConvertFonts?, pictures: [Int])] = []
        for file in files {
            docs.append(try await aside { () -> (doc: PDFDocument?, fonts: ConvertFonts?, pictures: [Int]) in
                if isPicture(file) { return (nil, nil, pictures(file)) }
                let doc = try PdfFile.open(file)
                return (doc, ConvertFonts(try? PdfRaw(file), pages: doc.pageCount, measure: EditLettering.wide), [])
            })
        }
        let count = docs.reduce(0) { $0 + ($1.doc?.pageCount ?? $1.pictures.count) }
        var out: [ConvertWords] = [], missing: [Int] = [], problem: (any Error)?
        for (f, file) in files.enumerated() {
            let (doc, fonts, pictures) = docs[f], pages = doc?.pageCount ?? pictures.count, known = kept.indices.contains(f) && kept[f]?.count == pages ? kept[f] : nil
            for i in 0..<pages {
                progress(Double(out.count) / Double(count))
                do {
                    let (own, image) = try await aside { () -> (ConvertWords?, CGImage?) in
                        try Task.checkCancellation()
                        let page = try doc.map { try Self.page($0, i) } ?? Self.picture(file, pictures[i])
                        var own: ConvertWords?
                        if let shown = doc?.page(at: i) { own = ConvertPdfWords.of(shown, try fonts?.page(i)) }
                        if let own, own.exact, !own.isLittle { return (own, nil) }
                        if let known = known?[i].map({ ConvertWords($0, on: page) }) { return (own.map { $0.exact ? $0.or(known) : known } ?? known, nil) }
                        if let own, !own.isLittle { return (own, nil) }
                        return (own, try page.draw(DocText.edge / max(page.width, page.height, 1)))
                    }
                    if let image {
                        do {
                            let seen = try await read(image)
                            out.append(own?.or(seen) ?? seen)
                        } catch {
                            guard let own, !(error is CancellationError) else { throw error }
                            out.append(own)
                        }
                    } else if let own { out.append(own) }
                } catch let stop as CancellationError { throw stop } catch {
                    problem = problem ?? error
                    missing.append(out.count)
                    out.append(ConvertWords(words: [], exact: false))
                }
            }
        }
        if let problem, missing.count == out.count { throw problem }
        progress(1)
        return (out, missing)
    }

    private static func read(_ image: CGImage) async throws -> ConvertWords {
        let w = Double(image.width), h = Double(image.height), points = paper / max(1, min(w, h))
        return ConvertWords(words: try await lines(image).joined().compactMap { line in
            let text = line.text.trimmingCharacters(in: .whitespacesAndNewlines), box = line.box
            if text.isEmpty { return nil }
            return ConvertWord(text: text, left: box.minX * w * points, right: box.maxX * w * points, middle: box.midY * h * points, size: box.height * h * points * ConvertWords.letters)
        }, exact: false)
    }

    /// In the languages chosen in Get text. iOS can refuse this while another app is in front: then once more when PrintJet is back.
    private static func lines(_ image: CGImage) async throws -> [[OcrLine]] {
        let languages = TextLanguages.now.phone()
        do { return try await Ocr.pieces(in: image, languages: languages) } catch let stop as CancellationError { throw stop } catch {
            while await UIApplication.shared.applicationState == .background { try await Task.sleep(for: .milliseconds(500)) }
            return try await Ocr.pieces(in: image, languages: languages)
        }
    }

    /// Whether it is more than a stamp on a scan.
    static func enough(_ text: String) -> Bool { text.lazy.filter { $0.isLetter || $0.isNumber }.prefix(few).count == few }
}

extension ConvertWords {
    /// In points as on paper, whatever a picture's pixels are.
    fileprivate init(_ text: TextPage, on page: ConvertPage) {
        let points = page.isPicture ? ConvertReader.paper / max(1, min(page.width, page.height)) : 1
        self.init(text, width: page.width * points, height: page.height * points)
    }
}
