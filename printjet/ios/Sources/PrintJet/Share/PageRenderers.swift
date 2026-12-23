import UIKit
import WebKit

/// Lays out a print formatter (a web page, plain text) on pages of one paper size, into a PDF
/// that [PrintDocument] can place like any other.
@MainActor
enum FormatterPDF {
    /// More pages than this are left out: a runaway page shouldn't fill the extension's memory.
    nonisolated static let maxPages = 60

    static func render(_ formatter: UIPrintFormatter, paper: CGSize, margin: CGFloat = 36, most: Int = maxPages) -> Data? {
        let renderer = PaperRenderer(paper: CGRect(origin: .zero, size: paper), margin: margin)
        renderer.addPrintFormatter(formatter, startingAtPageAt: 0)
        let count = min(renderer.numberOfPages, most)
        guard count > 0 else { return nil }
        let data = NSMutableData()
        UIGraphicsBeginPDFContextToData(data, renderer.paperRect, nil)
        renderer.prepare(forDrawingPages: NSRange(location: 0, length: count))
        for page in 0..<count {
            UIGraphicsBeginPDFPage()
            renderer.drawPage(at: page, in: UIGraphicsGetPDFContextBounds())
        }
        UIGraphicsEndPDFContext()
        return data as Data
    }
}

/// A page renderer for a fixed paper size: no printer is chosen yet when the pages are made.
private final class PaperRenderer: UIPrintPageRenderer {
    private let paper: CGRect
    private let margin: CGFloat

    init(paper: CGRect, margin: CGFloat) {
        self.paper = paper
        self.margin = margin
        super.init()
    }

    override var paperRect: CGRect { paper }
    override var printableRect: CGRect { paper.insetBy(dx: margin, dy: margin) }
}

/// Shared text, set in the system font on pages.
@MainActor
enum TextPageRenderer {
    static func pdf(_ text: String, paper: CGSize) -> Data? {
        let formatter = UISimpleTextPrintFormatter(text: text)
        formatter.font = .systemFont(ofSize: 12)
        formatter.color = .black
        return FormatterPDF.render(formatter, paper: paper)
    }
}

/**
 A shared link, loaded in a hidden web view and laid out on pages the way Safari prints it.
 The web view uses a private data store, so nothing is kept after the extension closes; pages
 behind a sign-in print as a signed-out visitor sees them.
 */
@MainActor
final class WebPageRenderer: NSObject, WKNavigationDelegate {

    struct Page {
        var data: Data
        var title: String
    }

    /// How long a page may take before what has loaded is printed.
    static let timeout: Duration = .seconds(25)

    private var done: CheckedContinuation<Bool, Never>?
    private var committed = false

    static func pdf(_ url: URL, paper: CGSize, host: UIView?) async -> Page? {
        await WebPageRenderer().render(url, paper: paper, host: host)
    }

    private func render(_ url: URL, paper: CGSize, host: UIView?) async -> Page? {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 800, height: 1100), configuration: config)
        web.navigationDelegate = self
        web.isUserInteractionEnabled = false
        // Light, like paper, also with the iPhone in dark mode: a page that picks dark colours by
        // script as it loads keeps them when printed.
        web.overrideUserInterfaceStyle = .light
        web.alpha = 0
        // In a window, WebKit lays the page out and loads its pictures as it would on screen.
        host?.insertSubview(web, at: 0)
        defer {
            web.stopLoading()
            web.navigationDelegate = nil
            web.removeFromSuperview()
        }

        let watchdog = Task { [weak self] in
            try? await Task.sleep(for: Self.timeout)
            guard !Task.isCancelled, let self else { return }
            self.finish(self.committed)
        }
        let loaded = await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
            done = continuation
            web.load(URLRequest(url: url, timeoutInterval: 20))
        }
        watchdog.cancel()
        guard loaded else { return nil }
        // Pictures and fonts that arrive just after the load event.
        try? await Task.sleep(for: .milliseconds(600))

        guard let data = FormatterPDF.render(web.viewPrintFormatter(), paper: paper) else { return nil }
        let title = web.title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return Page(data: data, title: title.isEmpty ? (url.host ?? "Web page") : title)
    }

    private func finish(_ ok: Bool) {
        done?.resume(returning: ok)
        done = nil
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        committed = true
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        finish(true)
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        // Something that had already shown (a stopped subresource) is still worth printing.
        finish(committed)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        finish(false)
    }
}
