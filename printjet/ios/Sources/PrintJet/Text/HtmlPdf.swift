import UIKit
import WebKit

/**
 Pages that PrintJet writes itself (a translation, a solution, a list of receipts) as a PDF. The iPhone's
 web view lays them out, as for Word files: it has the phone's fonts for every script, writes from right
 to left, and shows MathML.
 */
@MainActor
final class HtmlPdf: NSObject, WKNavigationDelegate {
    /// The usual paper here: Letter in North America, A4 elsewhere.
    nonisolated static func paper(_ locale: Locale = .current) -> CGSize {
        ["US", "CA", "MX"].contains(locale.region?.identifier ?? "") ? CGSize(width: 612, height: 792) : CGSize(width: 595.28, height: 841.89)
    }

    /// 2 cm on every side.
    private static let margin: CGFloat = 56.7
    private static let mostPages = 2000

    /**
     Writes [body], the inside of an HTML page, to [file]. Text in it must be escaped (`Markdown.xml`).
     Scripts don't run and nothing is loaded; pictures go in as data: addresses. [style] is CSS for it;
     `break-before:page` begins a new page. Throws a sentence for the user.
     */
    static func write(_ body: String, to file: URL, paper: CGSize = paper(), style: String = "") async throws {
        let page = HtmlPdf(paper)
        defer { page.close() }
        try await page.load(document(body, style))
        try Task.checkCancellation()
        do {
            let all = try await FormatterPDF.write(page.web.viewPrintFormatter(), paper: paper, margin: margin, most: mostPages, to: file)
            if all == 0 { throw LibraryError("There is nothing to write.") }
            // Nothing may be missing at the end without a word.
            if all > mostPages { throw LibraryError("This is \(all.formatted()) pages long, more than fit into one PDF (\(mostPages.formatted())).") }
        } catch {
            try? FileManager.default.removeItem(at: file)
            if error is LibraryError || error is CancellationError { throw error }
            throw LibraryError("The PDF couldn't be saved. The iPhone may be full.")
        }
    }

    /// A [style] that names a font names "Geeza Pro" after it, for Arabic: the system's own letters for that have their dots apart, and nobody can find or copy such text in a PDF.
    static func document(_ body: String, _ style: String) -> String {
        """
        <!DOCTYPE html><html><head><meta charset="utf-8">\
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; font-src data:">\
        <style>html{-webkit-text-size-adjust:none;background:#fff}body{margin:0;font:12pt/1.3 serif,Geeza Pro;color:#000;overflow-wrap:break-word}\
        table{border-collapse:collapse;max-width:100%}td,th{vertical-align:top}\(style)</style></head><body>\(body)</body></html>
        """
    }

    private let web: WKWebView
    private var loaded: CheckedContinuation<Void, any Error>?

    private init(_ paper: CGSize) {
        let settings = WKWebViewConfiguration()
        settings.websiteDataStore = .nonPersistent()
        settings.defaultWebpagePreferences.allowsContentJavaScript = false
        settings.preferences.shouldPrintBackgrounds = true
        web = WKWebView(frame: CGRect(x: -20_000, y: 0, width: max(980, paper.width * 4 / 3), height: 1200), configuration: settings)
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

    private func load(_ html: String) async throws {
        let limit = Task { @MainActor [weak self] in
            try await waitAwake(60)
            self?.end(LibraryError("The pages take too long to lay out."))
        }
        defer { limit.cancel() }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, any Error>) in
                loaded = c
                web.loadHTMLString(html, baseURL: nil)
            }
        } onCancel: { Task { @MainActor in self.end(CancellationError()) } }
    }

    private func end(_ problem: (any Error)?) {
        guard let c = loaded else { return }
        loaded = nil
        if let problem { c.resume(throwing: problem) } else { c.resume() }
    }

    private static var failure: LibraryError { LibraryError("The pages couldn't be laid out. Try again.") }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { end(nil) }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) { end(Self.failure) }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) { end(Self.failure) }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { end(Self.failure) }

    /// Nothing in it may lead anywhere else.
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy { action.navigationType == .other ? .allow : .cancel }
}
