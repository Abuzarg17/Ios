import PDFKit
import UIKit
import WebKit

/**
 Office and text files as PDFs. PrintJet reads the newer Word files itself (WordToPdf). The others are
 shown by the iPhone's own web view, out of sight and cut off from the internet, and its pages are kept.
 */
@MainActor
final class ConvertOffice: NSObject, WKNavigationDelegate {
    /// CSS pixels that fit across a sheet of paper with some shrinking: upright, and on its side.
    private static let upright = 1000.0, across = 1500.0
    nonisolated private static let mostPages = 2000

    /// Writes [file] as a PDF to [to]; [work] is for what that needs on the way. Gives back, in sentences, what the PDF lacks.
    static func pdf(_ file: URL, to: URL, in work: URL, progress: @escaping (Double) -> Void = { _ in }) async throws -> [String] {
        let paper = HtmlPdf.paper(), ext = file.pathExtension.lowercased()
        if DocKind.of(ext) == .text {
            let text = try await DocText.read(file).joined(separator: "\n")
            return try await aside {
                try TextPages.pdf(text, fontSize: 11, margins: TextPages.Margins.normal.points, paper: paper).write(to: to)
                return Library.pages(in: to) < mostPages ? [] : ["Only the first \(mostPages) pages are in it."]
            }
        }
        switch try await aside({ WordFile.sniff(file) }) {
        case .encrypted: throw LibraryError("This file has a password. Take it off in the app the file was made with, then convert it.")
        case .docx, .html:
            let maker = WordToPdf(), usual = paper.width == 612 ? PageSetup.letter : .a4
            return try await withTaskCancellationHandler {
                try await maker.convert(file, kind: WordFile.sniff(file), options: WordOptions(fallbackPage: usual), to: to).notes
            } onCancel: { Task { @MainActor in maker.cancel() } }
        case .rtf:
            let text = try await aside { () -> NSAttributedString in
                do { return try NSAttributedString(url: file, options: [.documentType: NSAttributedString.DocumentType.rtf], documentAttributes: nil) } catch { throw damaged }
            }
            guard let data = FormatterPDF.render(UISimpleTextPrintFormatter(attributedText: text), paper: paper, margin: 56, most: mostPages) else { throw damaged }
            try data.write(to: to)
            return []
        default: break
        }
        // The web view shows one sheet of a workbook at a time.
        let isBook = DocKind.of(ext) == .excel && ext != "xls", sheets = try await aside { isBook ? ConvertBook.sheets(file) : [] }, count = max(1, sheets.count)
        let out = PDFDocument()
        for i in 0..<count {
            progress(Double(i) / Double(count))
            try Task.checkCancellation()
            let part = count == 1 ? file : work.appendingPathComponent("sheet\(i + 1).\(ext)")
            if count > 1 { try await aside { try ConvertBook.copy(file, as: sheets[i], to: part) } }
            defer { if count > 1 { try? FileManager.default.removeItem(at: part) } }
            let page = ConvertOffice()
            defer { page.close() }
            try await page.shut()
            try await page.load(part)
            // An empty sheet.
            if count > 1, await page.number("document.body ? document.body.innerText.trim().length + document.querySelectorAll('img,svg,canvas,object').length : 0") == 0 { continue }
            for data in try await page.pages(paper, slides: DocKind.of(ext) == .slides) {
                guard let new = PDFDocument(data: data) else { throw damaged }
                for n in 0..<new.pageCount { if let p = new.page(at: n) { out.insert(p, at: out.pageCount) } }
            }
        }
        guard out.pageCount > 0 else { throw LibraryError("There is nothing in this file.") }
        try await aside { try PdfFile.write(out, to: to) }
        return ext == "xls" ? ["If the file has several sheets, check that all of them are in the PDF."] : []
    }

    nonisolated private static let damaged = LibraryError("This file can't be converted. It may be damaged, or have a password.")

    // MARK: - The web view

    private let web: WKWebView
    private var loaded: CheckedContinuation<Void, any Error>?

    private override init() {
        let settings = WKWebViewConfiguration()
        settings.websiteDataStore = .nonPersistent()
        settings.defaultWebpagePreferences.allowsContentJavaScript = false
        settings.preferences.shouldPrintBackgrounds = true
        settings.dataDetectorTypes = []
        web = WKWebView(frame: CGRect(x: -20_000, y: 0, width: 980, height: 1200), configuration: settings)
        super.init()
        web.navigationDelegate = self
        web.isUserInteractionEnabled = false
        web.accessibilityElementsHidden = true
        // Light, like paper, also when the iPhone is dark.
        web.overrideUserInterfaceStyle = .light
        web.alpha = 0.01
        // In a window but out of sight, so that WebKit lays it out at full speed.
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        (scenes.flatMap(\.windows).first(where: \.isKeyWindow) ?? scenes.first?.windows.first)?.insertSubview(web, at: 0)
    }

    private func close() {
        web.stopLoading()
        web.navigationDelegate = nil
        web.removeFromSuperview()
    }

    /// What a document would fetch from the internet, such as a picture, stays out.
    private func shut() async throws {
        let rules = ["https?", "wss?", "ftps?"].map { #"{"trigger":{"url-filter":"^\#($0):"},"action":{"type":"block"}}"# }.joined(separator: ",")
        guard let list = try? await WKContentRuleListStore.default()?.compileContentRuleList(forIdentifier: "PrintJetConvertNoNetwork", encodedContentRuleList: "[\(rules)]") else { throw LibraryError("This file can't be opened now. Try again.") }
        web.configuration.userContentController.add(list)
    }

    private func load(_ file: URL) async throws {
        let limit = Task { @MainActor [weak self] in
            try await Task.sleep(for: .seconds(60))
            self?.end(LibraryError("This file takes too long to open."))
        }
        defer { limit.cancel() }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, any Error>) in
                loaded = c
                web.loadFileURL(file, allowingReadAccessTo: file)
            }
        } onCancel: { Task { @MainActor in self.end(CancellationError()) } }
        try Task.checkCancellation()
    }

    /// What is shown, as PDFs: a page for each slide, or everything on sheets of [paper].
    private func pages(_ paper: CGSize, slides: Bool) async throws -> [Data] {
        if slides, let found = try? await web.evaluateJavaScript(Self.boxes) as? [[Double]], !found.isEmpty {
            var out: [Data] = []
            for box in found where box.count == 4 && box[2] > 1 && box[3] > 1 {
                try Task.checkCancellation()
                let one = WKPDFConfiguration()
                one.rect = CGRect(x: box[0], y: box[1], width: box[2], height: box[3])
                out.append(try await web.pdf(configuration: one))
            }
            if !out.isEmpty { return out }
        }
        let wide = await number("document.documentElement.scrollWidth"), lies = slides || wide > Self.upright
        if wide > Self.across { _ = try? await web.evaluateJavaScript("document.body.style.zoom = \(Self.across / wide); true") }
        guard let data = FormatterPDF.render(web.viewPrintFormatter(), paper: lies ? CGSize(width: paper.height, height: paper.width) : paper, most: Self.mostPages) else { throw Self.damaged }
        return [data]
    }

    /// Where the slides stand on the page the web view makes of a presentation.
    private static let boxes = """
        Array.from(document.querySelectorAll('.slide')).filter(e => !e.parentElement.closest('.slide')).map(e => { const b = e.getBoundingClientRect(); \
        return [b.left + scrollX, b.top + scrollY, b.width, b.height]; })
        """

    private func number(_ script: String) async -> Double { (try? await web.evaluateJavaScript(script) as? Double) ?? 0 }

    private func end(_ problem: (any Error)?) {
        guard let c = loaded else { return }
        loaded = nil
        if let problem { c.resume(throwing: problem) } else { c.resume() }
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { end(nil) }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) { end(Self.damaged) }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) { end(Self.damaged) }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { end(LibraryError("The iPhone stopped the work on this file. Try again, and keep PrintJet open.")) }

    /// Nothing in a document may lead anywhere else.
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy { action.request.url?.isFileURL == true || action.navigationType == .other ? .allow : .cancel }
}
