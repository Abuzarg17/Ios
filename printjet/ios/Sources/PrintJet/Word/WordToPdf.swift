import UIKit
import WebKit
import CoreText
import ImageIO

/// What a conversion made, besides the PDF file.
struct WordResult {
    let page: PageSetup
    let title: String?
    let notes: [String]
    let hasPageNumbers: Bool
    let pages: Int
    /// For the checks screen (DemoMode): what the web view saw (fonts, pictures, widths).
    let diagnostics: String
}

/// The app's copy of Word/Resources: the main bundle in the Xcode build, the package's with xtool.
enum WordBundle {
    static var bundle: Bundle {
        #if SWIFT_PACKAGE
        return Bundle.module
        #else
        return Bundle.main
        #endif
    }

    static func url(_ name: String) -> URL? {
        let base = (name as NSString).deletingPathExtension
        let ext = (name as NSString).pathExtension
        return bundle.url(forResource: base, withExtension: ext)
            ?? bundle.url(forResource: base, withExtension: ext, subdirectory: "Resources")
    }

    /// A bundled font file, only for the names Word to PDF ships.
    static func font(_ name: String) -> Data? {
        guard WordFonts.allFiles.contains(name), let url = url(name) else { return nil }
        return try? Data(contentsOf: url, options: .mappedIfSafe)
    }

    static var layoutScript: String? {
        url("layout.js").flatMap { try? String(contentsOf: $0, encoding: .utf8) }
    }

    /// Lets UIKit draw headers and footers in the bundled fonts (for this run of the app only).
    @MainActor
    static func registerFonts(_ families: Set<String>) {
        for alias in families {
            for file in WordFonts.files(alias) where !registered.contains(file) {
                registered.insert(file)
                if let url = url(file) { CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil) }
            }
        }
    }

    @MainActor private static var registered = Set<String>()
}

/**
 The second half of Word to PDF: the converted HTML (WordSource) laid out by WebKit and written
 as a PDF on the document's own paper.

 The page is loaded in an off-screen WKWebView from PrintJet's own URL scheme (printjet-doc://),
 which answers with the HTML, the bundled fonts it uses and the pictures it names, read from the
 Word file. Nothing else loads: the page's Content-Security-Policy is default-src 'none' (pictures
 and fonts from printjet-doc: only, no scripts), a content rule list blocks web, file and ftp
 addresses as well, and the navigation delegate lets the web view open nothing but the document.
 PrintJet's own layout script (layout.js, Word's tab stops) runs once through evaluateJavaScript,
 which the page's policy doesn't govern; the document's own scripts were removed by the converter
 and could not run anyway.

 Pages come from WebKit's print layout in a UIPrintPageRenderer whose paper and printable area are
 the document's (paper size, top and bottom margins; the left and right edges are part of the
 HTML, see DocxHtml.baseCss). WebKit has no CSS margin boxes, so headers, footers and page numbers
 are drawn here, on each page, after WebKit's content.
 */
@MainActor
final class WordToPdf: NSObject, WKNavigationDelegate {

    static let loadTimeout: Duration = .seconds(30)
    static let layoutTimeout: Duration = .seconds(25)
    /// More pages than this are left out, so a runaway document can't fill the phone's memory.
    static let maxPages = 500

    private var webView: WKWebView?
    private var handler: WordSchemeHandler?
    private var pkg: DocxPackage?
    private var waiting: CheckedContinuation<Void, Error>?
    private var cancelled = false
    /// Borders thinner than one CSS pixel (Word's ½ pt lines) are drawn 1 px (¾ pt) wide; the
    /// checks screen turns this off to compare.
    var thickensThinLines = true

    /**
     Converts [source] (of [kind], from WordFile.sniff) and writes the PDF to [pdf]. Throws
     WordError with words for the person, or CancellationError after [cancel].
     */
    func convert(_ source: URL, kind: WordFile.Kind, options: WordOptions, to pdf: URL) async throws -> WordResult {
        let (doc, pkg, images) = try await Self.prepare(source, kind: kind, options: options)
        self.pkg = pkg
        defer { finish() }
        if cancelled { throw CancellationError() }

        guard let layoutJs = WordBundle.layoutScript else { throw WordError("PrintJet is missing a part it needs for Word files. Install it again.") }
        let handler = WordSchemeHandler(html: Data(doc.html.utf8), doc: doc, pkg: pkg)
        self.handler = handler

        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.setURLSchemeHandler(handler, forURLScheme: DocxHtml.scheme)
        config.mediaTypesRequiringUserActionForPlayback = .all
        config.allowsInlineMediaPlayback = false
        config.dataDetectorTypes = []
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        // Table shading, highlights and coloured paragraphs print (the CSS asks for exact colours too).
        config.preferences.shouldPrintBackgrounds = true
        if let rules = await Self.blockRules() { config.userContentController.add(rules) }
        if cancelled { throw CancellationError() }

        // As wide as the page's text column at 1 CSS px per point, and no narrower than Safari's
        // usual 980 px layout width, so iOS never zooms out (or enlarges text) to fit it.
        let width = max(980, (doc.page.printWidth * 4 / 3).rounded(.up) + 40)
        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: width, height: 1200), configuration: config)
        web.navigationDelegate = self
        web.isUserInteractionEnabled = false
        // Light, like paper, also when PrintJet or the iPhone is dark.
        web.overrideUserInterfaceStyle = .light
        if let window = Self.window() {
            // In a window but out of sight: WebKit lays out and loads pictures at full speed.
            web.frame.origin = CGPoint(x: -20_000, y: 0)
            web.alpha = 0.01
            window.insertSubview(web, at: 0)
        }
        webView = web

        let timer = Task { @MainActor [weak self] in
            try? await Task.sleep(for: Self.loadTimeout)
            guard !Task.isCancelled, let self, self.webView === web else { return }
            self.resume(.failure(WordError("The document took too long to lay out.")))
        }
        defer { timer.cancel() }
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            waiting = c
            web.load(URLRequest(url: URL(string: DocxHtml.origin + "/doc.html")!))
        }
        timer.cancel()
        if cancelled { throw CancellationError() }

        var thickened = 0
        if thickensThinLines {
            thickened = (try? await web.evaluateJavaScript(Self.thinLinesJs)) as? Int ?? 0
        }
        // Tab stops, once the fonts and pictures are in. (The script's last value is true: an
        // undefined result trips up the async evaluateJavaScript on some iOS versions.)
        _ = try? await web.evaluateJavaScript(layoutJs + "\n;true;")
        let clock = ContinuousClock()
        let until = clock.now.advanced(by: Self.layoutTimeout)
        var state = ""
        while clock.now < until {
            if cancelled { throw CancellationError() }
            state = (try? await web.evaluateJavaScript("typeof window.__pjLayout === 'string' ? window.__pjLayout : ''")) as? String ?? ""
            if !state.isEmpty && state != "running" { break }
            try await Task.sleep(for: .milliseconds(100))
        }
        if cancelled { throw CancellationError() }
        let measured = (try? await web.evaluateJavaScript(Self.diagnosticsJs)) as? String ?? ""
        let diagnostics = "layout \(state.isEmpty ? "none" : state); \(measured); thickened \(thickened)"

        if cancelled { throw CancellationError() }
        let (pages, laidOut) = try write(web, doc: doc, images: images, to: pdf)
        var notes = doc.notes
        if laidOut > pages { notes.append("Only the first \(pages) of \(laidOut) pages were converted.") }
        return WordResult(page: doc.page, title: doc.title, notes: notes, hasPageNumbers: doc.hasPageNumbers,
                          pages: pages, diagnostics: diagnostics)
    }

    /// Stops the conversion: the web view goes, the Word file is closed, [convert] throws CancellationError.
    func cancel() {
        cancelled = true
        resume(.failure(CancellationError()))
        finish()
    }

    private func finish() {
        resume(.failure(CancellationError()))
        if let web = webView {
            web.stopLoading()
            web.navigationDelegate = nil
            web.removeFromSuperview()
        }
        webView = nil
        handler?.close()
        handler = nil
        pkg?.close()
        pkg = nil
    }

    private func resume(_ result: Result<Void, Error>) {
        guard let c = waiting else { return }
        waiting = nil
        c.resume(with: result)
    }

    // MARK: - Reading the file (off the main thread)

    /**
     Reads and converts the file on a thread of its own, with a big stack: Word files nest
     (tables in tables, text boxes), and the converter follows them. Also decodes the header and
     footer pictures, which the PDF renderer draws.
     */
    private nonisolated static func prepare(_ url: URL, kind: WordFile.Kind, options: WordOptions) async throws
        -> (WordHtml, DocxPackage?, [String: UIImage]) {
        try await withCheckedThrowingContinuation { c in
            let thread = Thread {
                do {
                    let (doc, pkg) = try WordSource.prepare(url, kind: kind, options: options)
                    var images: [String: UIImage] = [:]
                    if let pkg {
                        let f = doc.furniture
                        for band in [f.header, f.footer, f.firstHeader, f.firstFooter, f.evenHeader, f.evenFooter] {
                            for slot in band.values {
                                guard let pic = slot.image, images[pic.url] == nil, let part = doc.media[pic.url],
                                      let bytes = pkg.bytes(part), let image = furnitureImage(bytes) else { continue }
                                images[pic.url] = image
                            }
                        }
                    }
                    c.resume(returning: (doc, pkg, images))
                } catch {
                    c.resume(throwing: error)
                }
            }
            thread.stackSize = 16 << 20
            thread.qualityOfService = .userInitiated
            thread.start()
        }
    }

    /// A header or footer picture, decoded no bigger than it can print, so a huge picture in a Word
    /// file can't use up the phone's memory. Pictures over 150 megapixels are left out.
    private nonisolated static func furnitureImage(_ bytes: Data) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(bytes as CFData, nil) else { return nil }
        let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any] ?? [:]
        let w = (props[kCGImagePropertyPixelWidth] as? NSNumber)?.doubleValue ?? 0
        let h = (props[kCGImagePropertyPixelHeight] as? NSNumber)?.doubleValue ?? 0
        guard w > 0, h > 0, w * h <= 150_000_000 else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            // A header is at most a page wide: 2400 px is over 300 dpi there.
            kCGImageSourceThumbnailMaxPixelSize: 2400,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }

    // MARK: - Pages

    /// WebKit's print layout on the document's paper, with headers and footers, written to [url].
    /// Returns the pages written and the pages WebKit laid out (more than [maxPages] are left out).
    private func write(_ web: WKWebView, doc: WordHtml, images: [String: UIImage], to url: URL) throws -> (Int, Int) {
        let renderer = WordPageRenderer(page: doc.page, furniture: doc.furniture, images: images)
        let formatter = web.viewPrintFormatter()
        formatter.perPageContentInsets = .zero
        renderer.addPrintFormatter(formatter, startingAtPageAt: 0)
        let laidOut = renderer.numberOfPages
        let count = min(laidOut, Self.maxPages)
        guard count > 0 else { throw WordError("The PDF came out empty.") }
        // "Page 3 of N" footers count the whole document, even when the end is left out.
        renderer.total = laidOut
        WordBundle.registerFonts(renderer.fontAliases)

        let format = UIGraphicsPDFRendererFormat()
        var info: [String: Any] = [kCGPDFContextCreator as String: "PrintJet"]
        if let title = doc.title { info[kCGPDFContextTitle as String] = title }
        format.documentInfo = info
        try? FileManager.default.removeItem(at: url)
        do {
            try UIGraphicsPDFRenderer(bounds: renderer.paperRect, format: format).writePDF(to: url) { ctx in
                renderer.prepare(forDrawingPages: NSRange(location: 0, length: count))
                for i in 0..<count {
                    ctx.beginPage()
                    renderer.drawPage(at: i, in: ctx.pdfContextBounds)
                }
            }
        } catch {
            throw WordError("The document couldn't be turned into a PDF: \(error.localizedDescription)")
        }
        let head = (try? FileHandle(forReadingFrom: url)).flatMap { h in defer { try? h.close() }; return try? h.read(upToCount: 4) }
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        guard size >= 100, head == Data("%PDF".utf8) else { throw WordError("The PDF came out empty.") }
        return (count, laidOut)
    }

    private static func window() -> UIWindow? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.flatMap(\.windows).first(where: \.isKeyWindow) ?? scenes.first?.windows.first
    }

    // MARK: - Navigation: the document and nothing else

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard webView === self.webView, navigationAction.targetFrame?.isMainFrame == true,
              navigationAction.request.url?.absoluteString == DocxHtml.origin + "/doc.html" else { return .cancel }
        return .allow
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView === self.webView else { return }
        resume(.success(()))
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        failed(webView, error)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        failed(webView, error)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        guard webView === self.webView else { return }
        // Out of memory, or iOS stopped it while PrintJet was in the background.
        resume(.failure(WordError("The document couldn't be laid out: the iPhone stopped the page engine. Try again.")))
    }

    private func failed(_ webView: WKWebView, _ error: Error) {
        guard webView === self.webView else { return }
        let ns = error as NSError
        if ns.domain == NSURLErrorDomain && ns.code == NSURLErrorCancelled { return }
        resume(.failure(WordError("The document couldn't be laid out (\(error.localizedDescription)).")))
    }

    // MARK: - Scripts and rules

    /// Belt and braces with the page's policy: no web, file or ftp address loads at all. (Content
    /// rules have no "or", hence one rule per scheme.)
    private static func blockRules() async -> WKContentRuleList? {
        let json = #"""
        [{"trigger":{"url-filter":"^https?:"},"action":{"type":"block"}},
         {"trigger":{"url-filter":"^wss?:"},"action":{"type":"block"}},
         {"trigger":{"url-filter":"^ftps?:"},"action":{"type":"block"}},
         {"trigger":{"url-filter":"^file:"},"action":{"type":"block"}}]
        """#
        guard let store = WKContentRuleListStore.default() else { return nil }
        return await withCheckedContinuation { c in
            store.compileContentRuleList(forIdentifier: "PrintJetWordNoNetwork", encodedContentRuleList: json) { list, _ in
                c.resume(returning: list)
            }
        }
    }

    /**
     Word's thinnest lines are ½ pt, two thirds of a CSS pixel. Lines that thin can come out of
     WebKit's print layout faint or not at all (table borders on the simulator), so before the
     layout pass every border under 1 px is set to 1 px, which prints ¾ pt wide.
     */
    private static let thinLinesJs = """
    (function () {
      var n = 0, sides = ['Top', 'Right', 'Bottom', 'Left'];
      var all = document.body ? document.body.getElementsByTagName('*') : [];
      for (var i = 0; i < all.length; i++) {
        var e = all[i], cs = getComputedStyle(e);
        for (var j = 0; j < 4; j++) {
          var st = cs['border' + sides[j] + 'Style'];
          if (st === 'none' || st === 'hidden') continue;
          var w = parseFloat(cs['border' + sides[j] + 'Width']);
          if (w > 0 && w < 1) { e.style['border' + sides[j] + 'Width'] = '1px'; n++; }
        }
      }
      return n;
    })();
    """

    /// Fonts and pictures as the page has them, and the page's width (the checks screen shows it).
    private static let diagnosticsJs = """
    (function () {
      var td = document.querySelector('td'), cs = td ? getComputedStyle(td) : null;
      var cell = cs ? ('; first cell border ' + cs.borderTopWidth + ' ' + cs.borderTopStyle + ', dpr ' + window.devicePixelRatio) : '';
      var fonts = [];
      if (document.fonts) document.fonts.forEach(function (f) { fonts.push(f.family.replace(/"/g, '') + ' ' + f.weight + ' ' + f.style + ' ' + f.status); });
      var imgs = Array.from(document.images);
      var ok = imgs.filter(function (i) { return i.complete && i.naturalWidth > 0; }).length;
      return 'width ' + document.documentElement.scrollWidth + ' px, body ' + document.body.getBoundingClientRect().width.toFixed(1) +
        ' px; pictures ' + ok + '/' + imgs.length + '; fonts ' + (fonts.join(', ') || 'none') + cell;
    })();
    """
}

// MARK: - URL scheme

/**
 Answers printjet-doc://doc/… for the web view (WordServe decides what; anything else is a 404).
 Pictures are read from the Word file off the main thread; a request WebKit has stopped meanwhile
 gets no answer (answering one raises an exception).
 */
@MainActor
final class WordSchemeHandler: NSObject, WKURLSchemeHandler {
    private let html: Data
    private let doc: WordHtml
    private var pkg: DocxPackage?
    private var active: [ObjectIdentifier: WKURLSchemeTask] = [:]
    private let queue = DispatchQueue(label: "app.printjet.word.serve", qos: .userInitiated)

    init(html: Data, doc: WordHtml, pkg: DocxPackage?) {
        self.html = html
        self.doc = doc
        self.pkg = pkg
    }

    /// No more answers: later requests get a 404.
    func close() {
        pkg = nil
        active.removeAll()
    }

    func webView(_ webView: WKWebView, start urlSchemeTask: WKURLSchemeTask) {
        let id = ObjectIdentifier(urlSchemeTask)
        active[id] = urlSchemeTask
        let url = urlSchemeTask.request.url
        let html = html, doc = doc, pkg = pkg
        queue.async {
            let resource = WordServe.resource(for: url, html: html, doc: doc, pkg: pkg, font: WordBundle.font)
            Task { @MainActor [weak self] in self?.answer(id, url: url, resource: resource) }
        }
    }

    func webView(_ webView: WKWebView, stop urlSchemeTask: WKURLSchemeTask) {
        active[ObjectIdentifier(urlSchemeTask)] = nil
    }

    private func answer(_ id: ObjectIdentifier, url: URL?, resource: WordServe.Resource?) {
        guard let task = active.removeValue(forKey: id) else { return }
        let address = url ?? URL(string: DocxHtml.origin)!
        var headers = ["Cache-Control": "no-store", "Access-Control-Allow-Origin": "*"]
        guard let resource else {
            headers["Content-Type"] = "text/plain"
            let response = HTTPURLResponse(url: address, statusCode: 404, httpVersion: "HTTP/1.1", headerFields: headers)!
            task.didReceive(response)
            task.didFinish()
            return
        }
        headers["Content-Type"] = resource.mime == "text/html" ? "text/html; charset=utf-8" : resource.mime
        headers["Content-Length"] = String(resource.data.count)
        if resource.mime == "text/html" { headers["Content-Security-Policy"] = DocxHtml.csp }
        let response = HTTPURLResponse(url: address, statusCode: 200, httpVersion: "HTTP/1.1", headerFields: headers)!
        task.didReceive(response)
        task.didReceive(resource.data)
        task.didFinish()
    }
}

// MARK: - Page renderer

/**
 Pages of the document's paper. The printable area is the text column's height (top and bottom
 margins) and the HTML body's width (the text column plus up to half an inch either side, for
 things Word lets run into the margins). Headers and footers are drawn in the margins after
 WebKit's content: left, centre and right slots, at Word's header and footer distances.
 */
@MainActor
final class WordPageRenderer: UIPrintPageRenderer {
    private let page: PageSetup
    private let furniture: PageFurniture
    private let images: [String: UIImage]
    /// The number of pages, for NUMPAGES.
    var total = 1

    init(page: PageSetup, furniture: PageFurniture, images: [String: UIImage]) {
        self.page = page
        self.furniture = furniture
        self.images = images
        super.init()
    }

    override var paperRect: CGRect { CGRect(x: 0, y: 0, width: page.widthPt, height: page.heightPt) }

    override var printableRect: CGRect {
        CGRect(x: page.printLeft, y: page.top, width: page.printWidth, height: max(36, page.heightPt - page.top - page.bottom))
    }

    /// Bundled fonts the headers and footers use.
    var fontAliases: Set<String> {
        var used = Set<String>()
        for band in [furniture.header, furniture.footer, furniture.firstHeader, furniture.firstFooter, furniture.evenHeader, furniture.evenFooter] {
            for slot in band.values {
                if let family = slot.font?.family, let alias = WordFonts.alias(family) { used.insert(alias) }
            }
        }
        return used
    }

    override func drawPage(at pageIndex: Int, in printableRect: CGRect) {
        super.drawPage(at: pageIndex, in: printableRect)
        let (header, footer) = furniture.bands(page: pageIndex)
        draw(header, top: true, index: pageIndex)
        draw(footer, top: false, index: pageIndex)
    }

    private struct Item {
        let key: String
        let text: NSAttributedString?
        let image: UIImage?
        let imageSize: CGSize
        var width: CGFloat
    }

    private func draw(_ band: FurnitureBand, top: Bool, index: Int) {
        let column = CGFloat(page.textWidth)
        guard column > 10 else { return }
        let left = CGFloat(page.left)
        // Room between the paper's edge and the text, for pictures.
        let room = max(18, top ? CGFloat(page.top - page.header) - 4 : CGFloat(page.bottom - page.footer) - 4)
        var items: [Item] = []
        for key in ["left", "center", "right"] {
            guard let slot = band[key] else { continue }
            var text: NSAttributedString?
            if slot.hasText {
                var s = slot.text(page: index + 1, pages: total)
                while s.hasSuffix("\n") { s.removeLast() }
                if !s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { text = attributed(s, font: slot.font, key: key) }
            }
            let image = slot.image.flatMap { images[$0.url] }
            var size = CGSize.zero
            if let pic = slot.image, image != nil {
                size = CGSize(width: max(1, pic.widthPt), height: max(1, pic.heightPt))
            }
            guard text != nil || image != nil else { continue }
            items.append(Item(key: key, text: text, image: image, imageSize: size, width: 0))
        }
        guard !items.isEmpty else { return }

        // Natural widths when they fit side by side, else shares of the column in proportion.
        let gap: CGFloat = 6
        func natural(_ item: Item) -> CGFloat {
            var w: CGFloat = 0
            if item.image != nil { w += min(item.imageSize.width, item.imageSize.width * room / item.imageSize.height) }
            if let t = item.text {
                if w > 0 { w += gap }
                w += ceil(t.boundingRect(with: CGSize(width: column, height: .greatestFiniteMagnitude),
                                         options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil).width) + 1
            }
            return min(w, column)
        }
        let widths = items.map(natural)
        let sum = widths.reduce(0, +)
        for i in items.indices {
            items[i].width = sum <= column ? widths[i] : max(1, column * widths[i] / max(sum, 1))
        }

        for item in items {
            let x: CGFloat
            switch item.key {
            case "left": x = left
            case "right": x = left + column - item.width
            default: x = left + (column - item.width) / 2
            }
            var imageRect = CGRect.zero
            if let image = item.image {
                let k = min(1, room / item.imageSize.height, item.width / item.imageSize.width)
                let w = item.imageSize.width * k, h = item.imageSize.height * k
                let ix = item.key == "right" && item.text == nil ? x + item.width - w : x
                let iy = top ? CGFloat(page.header) : CGFloat(page.heightPt - page.footer) - h
                imageRect = CGRect(x: ix, y: iy, width: w, height: h)
                image.draw(in: imageRect)
            }
            if let text = item.text {
                let offset = imageRect.width > 0 ? imageRect.width + gap : 0
                let w = max(1, item.width - offset)
                let h = ceil(text.boundingRect(with: CGSize(width: w, height: .greatestFiniteMagnitude),
                                               options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil).height)
                let y = top ? CGFloat(page.header) : CGFloat(page.heightPt - page.footer) - h
                text.draw(with: CGRect(x: x + offset, y: y, width: w, height: h),
                          options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
            }
        }
    }

    private func attributed(_ s: String, font: FurnitureSlot.Font?, key: String) -> NSAttributedString {
        let f = font ?? FurnitureSlot.Font()
        let style = NSMutableParagraphStyle()
        style.alignment = key == "left" ? .left : key == "right" ? .right : .center
        style.lineBreakMode = .byWordWrapping
        return NSAttributedString(string: s, attributes: [
            .font: Self.uiFont(f),
            .foregroundColor: Self.color(f.color),
            .paragraphStyle: style,
        ])
    }

    /// The bundled stand-in for Word's font, the iPhone's font of that name, or its own sans-serif,
    /// serif or monospace.
    static func uiFont(_ f: FurnitureSlot.Font) -> UIFont {
        let size = CGFloat(min(max(f.sizePt, 4), 72))
        var traits: UIFontDescriptor.SymbolicTraits = []
        if f.bold { traits.insert(.traitBold) }
        if f.italic { traits.insert(.traitItalic) }
        func styled(_ d: UIFontDescriptor) -> UIFont {
            UIFont(descriptor: d.withSymbolicTraits(traits) ?? d, size: size)
        }
        if let name = f.family?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty {
            for family in [WordFonts.bundledFamily(name), name].compactMap({ $0 }) {
                if !UIFont.fontNames(forFamilyName: family).isEmpty {
                    return styled(UIFontDescriptor(fontAttributes: [.family: family]))
                }
            }
            switch WordFonts.generic(name) {
            case "serif":
                if let d = UIFont.systemFont(ofSize: size).fontDescriptor.withDesign(.serif) { return styled(d) }
            case "monospace":
                if let d = UIFont.systemFont(ofSize: size).fontDescriptor.withDesign(.monospaced) { return styled(d) }
            default:
                break
            }
        }
        return styled(UIFont.systemFont(ofSize: size).fontDescriptor)
    }

    static func color(_ hex: String?) -> UIColor {
        guard var h = hex else { return .black }
        if h.hasPrefix("#") { h.removeFirst() }
        guard h.count == 6, let v = UInt32(h, radix: 16) else { return .black }
        return UIColor(red: CGFloat((v >> 16) & 0xFF) / 255, green: CGFloat((v >> 8) & 0xFF) / 255, blue: CGFloat(v & 0xFF) / 255, alpha: 1)
    }
}
