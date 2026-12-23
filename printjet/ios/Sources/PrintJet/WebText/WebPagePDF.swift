import UIKit
import WebKit

/**
 Loads a web page in an off-screen WKWebView and lays it out on pages of the chosen paper, as a
 PDF for the print screen.

 Pages come from WebKit's own print layout (`viewPrintFormatter` in a `UIPrintPageRenderer`), the
 same as Safari's Print: print style sheets apply and lines are not cut between pages. Optionally
 the page is simplified first (a reader-style script keeps the article and drops menus, ads and the
 site's styles) and pictures are left out (blocked from loading and hidden). A link to a PDF is
 downloaded and used as it is.
 */
@MainActor
final class WebPagePDF: NSObject, WKNavigationDelegate {

    struct Options {
        var simplify: Bool
        var images: Bool
    }

    enum Failure: LocalizedError {
        case load(String)
        case timeout
        case empty
        case notWeb

        var errorDescription: String? {
            switch self {
            case .load(let reason): "The page didn't load: \(reason)"
            case .timeout: "The page took too long to load. Check the address and your connection."
            case .empty: "The page has nothing to print."
            case .notWeb: "PrintJet prints web pages (http and https links)."
            }
        }
    }

    private static let loadTimeout: Duration = .seconds(30)

    private var webView: WKWebView?
    private var waiting: CheckedContinuation<Void, Error>?
    /// Set when the link turned out to be a PDF file rather than a page.
    private var pdfResponse: URL?

    /// What the user typed, as a web address: "example.com/a" becomes https://example.com/a.
    /// Nil for anything that isn't an http(s) address.
    nonisolated static func address(_ input: String) -> URL? {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !text.contains(where: \.isWhitespace) else { return nil }
        if !text.lowercased().hasPrefix("http://") && !text.lowercased().hasPrefix("https://") {
            // Some other scheme (mailto:, file:, javascript:) is not a web page.
            if let colon = text.firstIndex(of: ":"), let slash = text.firstIndex(of: "/"), colon < slash,
               text[text.index(after: colon)...].hasPrefix("//") { return nil }
            if text.contains(":"), !text.contains(".") { return nil }
            text = "https://" + text
        }
        guard let url = URL(string: text), let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme),
              let host = url.host, host.contains(".") || host == "localhost" else { return nil }
        return url
    }

    /// The page at [url] as PDF pages of [paper] points, and its title.
    func render(_ url: URL, options: Options, paper: CGSize) async throws -> (pdf: Data, title: String) {
        guard ["http", "https"].contains(url.scheme?.lowercased() ?? "") else { throw Failure.notWeb }
        cancel()
        pdfResponse = nil

        let config = WKWebViewConfiguration()
        // Nothing the page stores stays behind.
        config.websiteDataStore = .nonPersistent()
        config.mediaTypesRequiringUserActionForPlayback = .all
        // Sites serve their usual mobile page instead of an "unsupported browser" one.
        config.applicationNameForUserAgent = "Version/18.0 Mobile/15E148 Safari/604.1"
        if !options.images {
            // Don't download pictures at all, then hide what is left of them.
            if let rules = await Self.noImageRules() { config.userContentController.add(rules) }
            config.userContentController.addUserScript(WKUserScript(
                source: Self.injectStyle(Self.noImagesCSS), injectionTime: .atDocumentEnd, forMainFrameOnly: true))
        }

        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 844), configuration: config)
        web.navigationDelegate = self
        web.isUserInteractionEnabled = false
        // Light, like paper. In the window it would take PrintJet's Dark (or the iPhone's), and a
        // page that picks dark colours by script as it loads keeps them when printed.
        web.overrideUserInterfaceStyle = .light
        // In a window but out of sight, so WebKit keeps laying the page out and loading it at full speed.
        if let window = Self.window() {
            web.frame.origin = CGPoint(x: -10_000, y: 0)
            web.alpha = 0.01
            window.insertSubview(web, at: 0)
        }
        webView = web
        // A newer render may have replaced this one's web view; leave that alone.
        defer { if webView === web { tearDown() } }

        let timer = Task { @MainActor [weak self] in
            try? await Task.sleep(for: Self.loadTimeout)
            guard !Task.isCancelled, let self, self.webView === web else { return }
            // Pages that never finish (trackers, endless requests) are printed if most of them came in.
            self.resume(web.estimatedProgress >= 0.5 ? .success(()) : .failure(Failure.timeout))
        }
        defer { timer.cancel() }
        do {
            try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
                waiting = c
                web.load(URLRequest(url: url, timeoutInterval: 30))
            }
        } catch let error as Failure {
            throw error
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw Failure.load(error.localizedDescription)
        }
        try Task.checkCancellation()

        if let pdf = pdfResponse {
            let (data, response) = try await URLSession.shared.data(from: pdf)
            guard (response as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? true,
                  data.starts(with: Array("%PDF".utf8)) else { throw Failure.load("the PDF couldn't be downloaded.") }
            return (data, Self.fileTitle(pdf))
        }

        if options.images {
            _ = try? await web.callAsyncJavaScript(Self.loadImagesJS, arguments: [:], in: nil, contentWorld: .page)
        }
        if options.simplify {
            _ = try? await web.evaluateJavaScript(Self.simplifyJS)
            if !options.images { _ = try? await web.evaluateJavaScript(Self.injectStyle(Self.noImagesCSS)) }
        }
        // Let the page settle after the scripts.
        try await Task.sleep(for: .milliseconds(400))

        let title = web.title?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
            ?? url.host?.replacingOccurrences(of: "www.", with: "") ?? "Web page"
        let data = try Self.paginate(web, paper: paper)
        return (data, title)
    }

    /// Stops loading; a pending [render] throws CancellationError.
    func cancel() {
        resume(.failure(CancellationError()))
        tearDown()
    }

    private func tearDown() {
        webView?.stopLoading()
        webView?.navigationDelegate = nil
        webView?.removeFromSuperview()
        webView = nil
    }

    private func resume(_ result: Result<Void, Error>) {
        guard let c = waiting else { return }
        waiting = nil
        c.resume(with: result)
    }

    // MARK: - Pages

    /// Safari's print layout on [paper], with the share extension's renderer (Share/PageRenderers.swift).
    private static func paginate(_ web: WKWebView, paper: CGSize) throws -> Data {
        guard let data = FormatterPDF.render(web.viewPrintFormatter(), paper: paper, margin: min(36, paper.width / 8))
        else { throw Failure.empty }
        return data
    }

    private static func window() -> UIWindow? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.flatMap(\.windows).first(where: \.isKeyWindow) ?? scenes.first?.windows.first
    }

    private static func fileTitle(_ url: URL) -> String {
        let name = url.deletingPathExtension().lastPathComponent.removingPercentEncoding ?? ""
        return name.isEmpty || name == "/" ? (url.host ?? "Web page") : name
    }

    // MARK: - Navigation

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
        // Pages that try to open another app (App Store, maps, mail) stay put.
        let scheme = navigationAction.request.url?.scheme?.lowercased() ?? ""
        return ["http", "https", "about", "data", "blob"].contains(scheme) ? .allow : .cancel
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        guard navigationResponse.isForMainFrame, webView === self.webView else { return .allow }
        if navigationResponse.response.mimeType == "application/pdf", let url = navigationResponse.response.url {
            // A link to a PDF: downloaded and printed as it is.
            pdfResponse = url
            resume(.success(()))
            return .cancel
        }
        if let http = navigationResponse.response as? HTTPURLResponse, http.statusCode >= 400 {
            let reason = HTTPURLResponse.localizedString(forStatusCode: http.statusCode)
            resume(.failure(Failure.load("\(reason) (\(http.statusCode)).")))
            return .cancel
        }
        return .allow
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        resume(.success(()))
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        failed(error)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        failed(error)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        resume(.failure(Failure.load("the page used too much memory.")))
    }

    private func failed(_ error: Error) {
        let ns = error as NSError
        // A redirect or a new navigation replacing this one; the next one reports.
        if ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled { return }
        // "Frame load interrupted": the PDF case, already handled.
        if ns.domain == "WebKitErrorDomain" && ns.code == 102 { return }
        resume(.failure(Failure.load(error.localizedDescription)))
    }

    // MARK: - Scripts

    private static func noImageRules() async -> WKContentRuleList? {
        let json = #"[{"trigger":{"url-filter":".*","resource-type":["image","media"]},"action":{"type":"block"}}]"#
        let store: WKContentRuleListStore? = WKContentRuleListStore.default()
        guard let store else { return nil }
        return await withCheckedContinuation { c in
            store.compileContentRuleList(forIdentifier: "PrintJetNoImages", encodedContentRuleList: json) { list, _ in
                c.resume(returning: list)
            }
        }
    }

    private static let noImagesCSS = """
    img, picture, video, audio, svg, canvas, iframe, embed, object, figure, [role=img] { display: none !important; }
    * { background-image: none !important; }
    """

    private static func injectStyle(_ css: String) -> String {
        let quoted = css.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "`", with: "\\`")
        return "(function(){var s=document.createElement('style');s.textContent=`\(quoted)`;(document.head||document.documentElement).appendChild(s);})(); true;"
    }

    /// Lazy pictures load only when scrolled to, which never happens off screen: load them now and
    /// wait for them (up to 5 seconds).
    private static let loadImagesJS = """
    var imgs = Array.from(document.images);
    imgs.forEach(function(i) {
      i.loading = 'eager';
      var lazy = i.getAttribute('data-src') || i.getAttribute('data-lazy-src') || i.getAttribute('data-original');
      if (lazy && (!i.getAttribute('src') || i.getAttribute('src').indexOf('data:') === 0)) i.src = lazy;
      var set = i.getAttribute('data-srcset');
      if (set && !i.getAttribute('srcset')) i.srcset = set;
    });
    await Promise.race([
      Promise.all(imgs.map(function(i) {
        return i.complete ? null : new Promise(function(r) { i.addEventListener('load', r); i.addEventListener('error', r); });
      })),
      new Promise(function(r) { setTimeout(r, 5000); })
    ]);
    return true;
    """

    /// Reader-style: keeps the page's article (or main part, or the block with the most paragraph
    /// text) and its heading, drops everything else and the site's styles. Leaves the page alone
    /// when it finds no article.
    private static let simplifyJS = """
    (function() {
      function textOf(el) { var n = 0; el.querySelectorAll('p').forEach(function(p) { n += p.textContent.trim().length; }); return n; }
      var pick = null;
      var articles = Array.from(document.querySelectorAll('article'));
      articles.forEach(function(a) { if (!pick || textOf(a) > textOf(pick)) pick = a; });
      if (!pick || textOf(pick) < 300) pick = document.querySelector('main, [role=main], #content, .content, #main') || pick;
      if (!pick || textOf(pick) < 300) {
        var best = null, score = 0;
        document.querySelectorAll('div, section').forEach(function(el) {
          var s = 0;
          Array.from(el.children).forEach(function(c) { if (c.tagName === 'P') s += c.textContent.trim().length; });
          if (s > score) { score = s; best = el; }
        });
        if (best && score >= 300) pick = best;
      }
      if (!pick || pick.textContent.trim().length < 200) return false;
      var clone = pick.cloneNode(true);
      // Sections a page folds away but keeps findable (Wikipedia's mobile skin) are part of the text.
      clone.querySelectorAll('[hidden=until-found]').forEach(function(e) { e.removeAttribute('hidden'); });
      clone.querySelectorAll('nav, aside, footer, form, script, style, noscript, iframe, button, input, select, textarea, dialog, [role=navigation], [role=complementary], [role=banner], [role=tablist], [role=toolbar], .noprint, .mw-editsection, .navbox, [aria-hidden=true], [hidden], .ad, .ads, .advert, .advertisement, .sponsored, .newsletter, .related, .share, .social, .comments, ' +
        // Wikipedia's page tabs, tools, maintenance notices and site banners such as the fundraising
        // appeal (mobile and desktop skins).
        '#p-associated-pages, .minerva__tab-container, .page-actions-menu, #mw-content-subtitle, .mw-portlet, .vector-page-toolbar, .vector-page-titlebar, .ambox, .mbox-small, ' +
        '#siteNotice, #centralNotice, .cn-fundraising').forEach(function(e) { e.remove(); });
      // Other sites' tab or link rows before the text: a list of nothing but short links ahead of the first paragraph.
      var firstP = clone.querySelector('p');
      clone.querySelectorAll('ul, ol').forEach(function(list) {
        if (!firstP || !(list.compareDocumentPosition(firstP) & Node.DOCUMENT_POSITION_FOLLOWING)) return;
        var items = Array.from(list.children);
        if (items.length && items.every(function(li) { var a = li.querySelectorAll('a'); return li.tagName === 'LI' && a.length === 1 && li.textContent.trim() === a[0].textContent.trim() && li.textContent.trim().length <= 30; })) list.remove();
      });
      var heading = document.querySelector('h1');
      var title = (!clone.querySelector('h1') && heading) ? heading.cloneNode(true) : null;
      document.querySelectorAll('link[rel=stylesheet], style').forEach(function(e) { e.remove(); });
      document.body.removeAttribute('class');
      document.body.removeAttribute('style');
      document.body.innerHTML = '';
      if (title) document.body.appendChild(title);
      document.body.appendChild(clone);
      var s = document.createElement('style');
      s.textContent = 'body { font: 12pt/1.5 -apple-system, Helvetica, sans-serif; color: #000; background: #fff; margin: 0; padding: 0; } ' +
        '* { position: static !important; float: none !important; max-width: 100% !important; } ' +
        'h1 { font-size: 20pt; line-height: 1.25; } h2 { font-size: 15pt; } h3 { font-size: 13pt; } ' +
        'img, video, figure { max-width: 100% !important; height: auto !important; } ' +
        'a { color: #000; text-decoration: none; } pre, code { white-space: pre-wrap; font-size: 10pt; } ' +
        'table { border-collapse: collapse; } td, th { border: 0.5pt solid #999; padding: 3pt; }';
      document.head.appendChild(s);
      window.scrollTo(0, 0);
      return true;
    })();
    """
}

