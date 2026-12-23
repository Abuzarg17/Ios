import Foundation

/**
 The first half of Word to PDF, with no UIKit in it (so the checks run it on any machine): the file
 read and turned into HTML, and the answers the page's URL scheme gives. WordToPdf does the rest.
 */
enum WordSource {
    /// HTML saved with a .doc name is read whole, up to this size.
    static let maxHtml = 16 * 1024 * 1024

    /**
     Reads [url] (of [kind], from WordFile.sniff) and converts it. The package stays open for the
     pictures, which the page asks for later: the caller closes it. Call off the main thread.
     */
    static func prepare(_ url: URL, kind: WordFile.Kind, options: WordOptions) throws -> (WordHtml, DocxPackage?) {
        if let refusal = WordFile.refusal(kind) { throw WordError(refusal) }
        if kind == .html {
            guard let data = try? Data(contentsOf: url, options: .mappedIfSafe) else { throw WordError("PrintJet couldn't read this file.") }
            guard data.count <= maxHtml else { throw WordError("This file is too large for PrintJet to lay out.") }
            let text = String(decoding: data, as: UTF8.self)
            return (htmlDocument(text, page: options.fallbackPage), nil)
        }
        let pkg: DocxPackage
        do {
            pkg = try DocxPackage(url: url)
        } catch {
            throw WordError("This Word file is damaged or incomplete, so PrintJet can't read it.")
        }
        do {
            let doc = try DocxHtml(pkg, options: options).convert()
            return (doc, pkg)
        } catch {
            pkg.close()
            throw error
        }
    }

    private static let head = WordRegex("(?is)<head\\b.*?</head\\s*>")
    private static let titleTag = WordRegex("(?is)<title[^>]*>(.*?)</title>")
    private static let tags = WordRegex("<[^>]*>")
    private static let images = WordRegex("(?i)<img\\b[^>]*>")

    /**
     A web page saved with a .doc name: its text and tables, cleaned of anything that could run
     or load, on [page] with Word's default margins.
     */
    static func htmlDocument(_ raw: String, page: PageSetup) -> WordHtml {
        let noHead = head.replace(raw, with: "")
        var title: String?
        if let t = titleTag.first(raw) {
            let plain = tags.replace(t, with: "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !plain.isEmpty { title = plain }
        }
        let body = images.replace(HtmlSanitizer.clean(noHead), with: "")
        var html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
        html += "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\">"
        html += "<style>html{-webkit-text-size-adjust:none;text-size-adjust:none;background:#fff}"
        html += "body{margin:0;padding:0;width:\(fmt(page.printWidth))pt;font:12pt/1.3 serif;color:#000;overflow-wrap:break-word}"
        html += ".pj{padding:0 \(fmt(page.reachRight))pt 0 \(fmt(page.reachLeft))pt;overflow-x:clip}"
        html += "table{border-collapse:collapse;max-width:100%}td,th{vertical-align:top}@page{margin:0}</style>"
        html += "</head><body><div class=\"pj\">" + body + "</div></body></html>"
        return WordHtml(html: html, page: page, title: title, media: [:], fonts: [], notes: [], hasPageNumbers: false, furniture: PageFurniture())
    }
}

/// What the page's own URL scheme (printjet-doc://doc/…) answers. Anything else gets a 404.
enum WordServe {
    struct Resource {
        let data: Data
        let mime: String
    }

    /**
     The document's HTML, its fonts (only those it uses) and its pictures (only those it names,
     read from the package; a damaged one is a 404, never a crash). [font] reads a bundled file.
     */
    static func resource(for url: URL?, html: Data, doc: WordHtml, pkg: DocxPackage?, font: (String) -> Data?) -> Resource? {
        guard let url, url.scheme?.lowercased() == DocxHtml.scheme, url.host?.lowercased() == "doc" else { return nil }
        let path = url.path
        if path == "/doc.html" { return Resource(data: html, mime: "text/html") }
        if path.hasPrefix("/f/") {
            let name = String(path.dropFirst(3))
            guard doc.fonts.contains(name), let data = font(name) else { return nil }
            return Resource(data: data, mime: "font/ttf")
        }
        if path.hasPrefix("/m/") {
            guard let part = doc.media[path], let pkg, let bytes = pkg.bytes(part), !bytes.isEmpty else { return nil }
            return Resource(data: bytes, mime: imageType(bytes, name: part))
        }
        return nil
    }

    /// A picture's type from its first bytes (Word files don't always name it right), else its name.
    static func imageType(_ d: Data, name: String) -> String {
        let b = [UInt8](d.prefix(12))
        func at(_ i: Int) -> Int { i < b.count ? Int(b[i]) : -1 }
        if at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 { return "image/png" }
        if at(0) == 0xFF && at(1) == 0xD8 { return "image/jpeg" }
        if at(0) == 0x47 && at(1) == 0x49 && at(2) == 0x46 { return "image/gif" }
        if at(0) == 0x42 && at(1) == 0x4D { return "image/bmp" }
        if at(0) == 0x52 && at(1) == 0x49 && at(8) == 0x57 && at(9) == 0x45 { return "image/webp" }
        if name.lowercased().hasSuffix(".svg") { return "image/svg+xml" }
        return "application/octet-stream"
    }
}
