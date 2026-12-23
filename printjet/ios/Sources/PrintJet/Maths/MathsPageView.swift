import SwiftUI
import WebKit

/// The solution with its formulas set as in a book, in PrintJet's colours and the size of text chosen on the iPhone.
struct MathsPageView: View {
    var page: String
    @Environment(\.colorScheme) private var scheme
    @Environment(\.dynamicTypeSize) private var size
    @State private var isShown = false

    var body: some View {
        // The first page takes a moment, until iOS has started what shows it.
        MathsWeb(html: MathsPage.screen(page, style: MathsModel.style, colours: colours, size: letters)) { isShown = true }
            .overlay { if !isShown { ProgressView() } }
    }

    private var letters: Double {
        Double(UIFontMetrics(forTextStyle: .body).scaledValue(for: 17, compatibleWith: UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(size))))
    }

    private var colours: MathsPage.Colours {
        let traits = UITraitCollection(userInterfaceStyle: scheme == .dark ? .dark : .light)
        func css(_ colour: UIColor) -> String {
            var (r, g, b, a): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
            colour.resolvedColor(with: traits).getRed(&r, green: &g, blue: &b, alpha: &a)
            return "#" + [r, g, b].map { String(format: "%02x", Int((min(1, max(0, $0)) * 255).rounded())) }.joined()
        }
        return MathsPage.Colours(ground: css(.systemGroupedBackground), text: css(.label), quiet: css(.systemGray))
    }
}

/// A page of PrintJet's own: no scripts, nothing loaded, two fingers enlarge it.
private struct MathsWeb: UIViewRepresentable {
    var html: String
    var shown: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(done: shown) }

    func makeUIView(context: Context) -> WKWebView {
        let settings = WKWebViewConfiguration()
        settings.websiteDataStore = .nonPersistent()
        settings.defaultWebpagePreferences.allowsContentJavaScript = false
        settings.dataDetectorTypes = []
        let web = WKWebView(frame: .zero, configuration: settings)
        web.navigationDelegate = context.coordinator
        web.allowsLinkPreview = false
        web.isOpaque = false
        web.backgroundColor = .clear
        web.scrollView.backgroundColor = .clear
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {
        guard context.coordinator.shown != html else { return }
        context.coordinator.shown = html
        web.loadHTMLString(html, baseURL: nil)
    }

    static func dismantleUIView(_ web: WKWebView, coordinator: Coordinator) { web.stopLoading() }

    final class Coordinator: NSObject, WKNavigationDelegate {
        var shown = ""
        private var again = 0
        private let done: () -> Void

        init(done: @escaping () -> Void) { self.done = done }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { done() }

        // Nor shall it turn for ever if the page doesn't come.
        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { done() }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy { action.navigationType == .other ? .allow : .cancel }

        /// iOS may end the page's process to get its memory back.
        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
            guard again < 3 else { return }
            again += 1
            webView.loadHTMLString(shown, baseURL: nil)
        }
    }
}
