import PDFKit
import UIKit
import Vision
import WebKit

/// The text of a document, read on this iPhone: page by page where it has pages.
enum DocText {
    /// The long side of a page as text is looked for in it.
    static let edge: CGFloat = 2400

    /// [progress] says how many pages are done, of how many. Throws a sentence for the user.
    static func read(_ file: URL, progress: @escaping @MainActor (Int, Int) -> Void = { _, _ in }) async throws -> [String] {
        switch DocKind.of(file.pathExtension) {
        case .pdf: return try await pdf(file, progress)
        case .picture:
            guard let image = picture(file) else { throw LibraryError("This picture can't be opened.") }
            return [try await inPicture(image)]
        case .text:
            guard let text = await Task.detached(operation: { plain(file) }).value else { throw LibraryError("This text can't be read.") }
            return [text]
        case .word, .slides:
            if OfficeText.extensions.contains(file.pathExtension.lowercased()), let text = await Task.detached(operation: { OfficeText.read(file) }).value { return text }
            return [try await OfficePage.text(of: file)]
        default: throw LibraryError("PrintJet can't read text in this kind of file.")
        }
    }

    private static func pdf(_ file: URL, _ progress: @escaping @MainActor (Int, Int) -> Void) async throws -> [String] {
        guard let doc = PDFDocument(url: file), doc.pageCount > 0 else { throw LibraryError("This PDF can't be opened.") }
        if doc.isLocked { throw LibraryError("This PDF has a password.") }
        var pages: [String] = []
        for i in 0..<doc.pageCount {
            try Task.checkCancellation()
            await progress(i, doc.pageCount)
            guard let page = doc.page(at: i) else { pages.append(""); continue }
            let own = own(page)
            pages.append(own.isPart ? try await seen(page, own.text) : own.text)
        }
        await progress(doc.pageCount, doc.pageCount)
        return pages
    }

    /// What a page says itself, and whether more may be seen on it (TextOwn).
    static func own(_ page: PDFPage) -> (text: String, isPart: Bool) {
        let text = autoreleasepool { (page.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines) }
        return (text, isPart(text, page))
    }

    static func isPart(_ text: String, _ page: PDFPage) -> Bool { TextOwn.isPart(TextOwn.count(text), picture: hasPicture(page)) }

    /// What is seen on a page, if that is clearly more than its [own] text.
    static func seen(_ page: PDFPage, _ own: String) async throws -> String {
        do { return TextOwn.better(own, try await inPicture(autoreleasepool { image(of: page) })) } catch {
            guard TextOwn.count(own) >= TextOwn.few, !(error is CancellationError) else { throw error }
            return own
        }
    }

    /// Whether a page draws a picture large enough to hold text to read.
    private static func hasPicture(_ page: PDFPage) -> Bool {
        func dict(_ from: CGPDFDictionaryRef, _ key: String) -> CGPDFDictionaryRef? {
            var there: CGPDFDictionaryRef?
            return CGPDFDictionaryGetDictionary(from, key, &there) ? there : nil
        }
        func holds(_ resources: CGPDFDictionaryRef, _ depth: Int) -> Bool {
            guard let objects = dict(resources, "XObject") else { return false }
            var streams: [CGPDFStreamRef] = []
            CGPDFDictionaryApplyBlock(objects, { _, object, _ in
                var stream: CGPDFStreamRef?
                if CGPDFObjectGetValue(object, .stream, &stream), let stream { streams.append(stream) }
                return true
            }, nil)
            return streams.contains { stream in
                guard let about = CGPDFStreamGetDictionary(stream) else { return false }
                var kind: UnsafePointer<CChar>?, width: CGPDFInteger = 0, height: CGPDFInteger = 0
                guard CGPDFDictionaryGetName(about, "Subtype", &kind), let kind else { return false }
                switch String(cString: kind) {
                case "Image": return CGPDFDictionaryGetInteger(about, "Width", &width) && CGPDFDictionaryGetInteger(about, "Height", &height) && min(width, height) >= 500
                case "Form": return depth < 4 && dict(about, "Resources").map { holds($0, depth + 1) } == true
                default: return false
                }
            }
        }
        // They may stand with the pages around it.
        var at = page.pageRef?.dictionary
        for _ in 0..<32 {
            guard let now = at else { return false }
            if let resources = dict(now, "Resources") { return holds(resources, 0) }
            at = dict(now, "Parent")
        }
        return false
    }

    /// How many pixels PDFKit draws for each point of a small picture: Apple doesn't say it.
    private static let dots: CGFloat = {
        let small = PDFPage().thumbnail(of: CGSize(width: 60, height: 60), for: .mediaBox)
        guard let image = small.cgImage, small.size.width > 0 else { return 1 }
        return CGFloat(image.width) / small.size.width
    }()

    /// A page as it is shown, turned and cropped, on white.
    static func image(of page: PDFPage, edge: CGFloat = edge) -> CGImage? {
        let box = page.bounds(for: .cropBox)
        let turned = page.rotation % 180 != 0
        let shown = turned ? CGSize(width: box.height, height: box.width) : box.size
        guard shown.width > 0, shown.height > 0 else { return nil }
        func drawn(_ edge: CGFloat) -> CGImage? {
            let k = edge / max(shown.width, shown.height)
            return page.thumbnail(of: CGSize(width: (shown.width * k).rounded(), height: (shown.height * k).rounded()), for: .cropBox).cgImage
        }
        // [edge] is meant in pixels. Should PDFKit draw several for each point, a large page would take many times the memory.
        if dots > 1, let image = drawn(edge / dots), CGFloat(max(image.width, image.height)) >= edge * 0.9 { return image }
        return drawn(edge)
    }

    static func picture(_ file: URL, edge: CGFloat = edge) -> CGImage? { ScanImaging.load(file, maxPixels: Int(edge)) }

    /// The words in a picture, line by line, with a gap where the lines are far apart.
    static func inPicture(_ image: CGImage?) async throws -> String {
        guard let image else { return "" }
        return OcrLine.text(try await Ocr.lines(in: image))
    }

    private static func plain(_ file: URL) -> String? {
        let ext = file.pathExtension.lowercased()
        guard let data = try? Data(contentsOf: file) else { return nil }
        if ["html", "htm"].contains(ext) {
            let html = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1252) ?? ""
            return HtmlText.plain(html)
        }
        var known: NSString?
        let guess = NSString.stringEncoding(for: data, encodingOptions: [.suggestedEncodingsKey: [String.Encoding.utf8, .utf16, .windowsCP1252].map(\.rawValue)], convertedString: &known, usedLossyConversion: nil)
        return String(data: data, encoding: .utf8) ?? (guess != 0 ? known as String? : nil) ?? String(data: data, encoding: .windowsCP1252)
    }
}

/// Text in pictures, found by the iPhone itself; nothing leaves it.
enum Ocr {
    static func lines(in image: CGImage) async throws -> [OcrLine] {
        try await Task.detached(priority: .userInitiated) {
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .accurate
            request.usesLanguageCorrection = true
            request.automaticallyDetectsLanguage = true
            do { try VNImageRequestHandler(cgImage: image).perform([request]) } catch { throw LibraryError("The text couldn't be read. Try again.") }
            return (request.results ?? []).compactMap { seen in
                guard let best = seen.topCandidates(1).first else { return nil }
                let b = seen.boundingBox
                return OcrLine(text: best.string, box: CGRect(x: b.minX, y: 1 - b.maxY, width: b.width, height: b.height), sure: best.confidence)
            }
        }.value
    }
}

/**
 An Office file as the iPhone's web view shows it, out of sight: how PrintJet reads what it has no
 reader of its own for, such as the old .doc and .ppt.
 */
@MainActor
final class OfficePage: NSObject, WKNavigationDelegate {
    private let web: WKWebView
    private var loaded: CheckedContinuation<Void, any Error>?

    private override init() {
        let settings = WKWebViewConfiguration()
        settings.websiteDataStore = .nonPersistent()
        settings.defaultWebpagePreferences.allowsContentJavaScript = false
        web = WKWebView(frame: CGRect(x: 0, y: 0, width: 800, height: 1100), configuration: settings)
        super.init()
        web.navigationDelegate = self
    }

    static func text(of file: URL) async throws -> String {
        let page = OfficePage()
        try await page.load(file)
        let text = try? await page.web.evaluateJavaScript("document.body ? document.body.innerText : ''") as? String
        guard let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw LibraryError("There is no text in this document.") }
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func load(_ file: URL) async throws {
        let limit = Task { @MainActor [weak self] in
            try await Task.sleep(for: .seconds(60))
            self?.end(LibraryError("This document takes too long to open."))
        }
        defer { limit.cancel() }
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, any Error>) in
            loaded = c
            web.loadFileURL(file, allowingReadAccessTo: file.deletingLastPathComponent())
        }
    }

    private func end(_ problem: (any Error)?) {
        guard let c = loaded else { return }
        loaded = nil
        if let problem { c.resume(throwing: problem) } else { c.resume() }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { end(nil) }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) { end(LibraryError("This document can't be opened.")) }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) { end(LibraryError("This document can't be opened.")) }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { end(LibraryError("This document can't be opened.")) }

    /// Nothing in a document may lead anywhere else.
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy { action.request.url?.isFileURL == true || action.navigationType == .other ? .allow : .cancel }
}
