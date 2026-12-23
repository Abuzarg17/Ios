import Foundation

/// Page size and margins in points.
struct PageSetup: Equatable {
    var widthPt: Double
    var heightPt: Double
    var top: Double
    var right: Double
    var bottom: Double
    var left: Double
    var header: Double = 36
    var footer: Double = 36

    var textWidth: Double { widthPt - left - right }

    /**
     How far the printed area reaches into each side margin. Word lets tables (by a cell margin)
     and negative indents hang into the margin, so the area WebKit prints is this much wider than
     the text column and the text is inset by as much.
     */
    var reachLeft: Double { min(left, 36) }
    var reachRight: Double { min(right, 36) }

    /// Side margins to print with: the document's, less the reach.
    var printLeft: Double { left - reachLeft }
    var printRight: Double { right - reachRight }

    /// The width WebKit lays the page out at: the text column and both reaches.
    var printWidth: Double { widthPt - printLeft - printRight }

    static let a4 = PageSetup(widthPt: 595.3, heightPt: 841.9, top: 72, right: 72, bottom: 72, left: 72)
    static let letter = PageSetup(widthPt: 612, heightPt: 792, top: 72, right: 72, bottom: 72, left: 72)
}

/**
 What the converter adds to tidy up a document that wasn't laid out for paper.

 [fallbackPage] is used when the file names no page size (common in files made by phone apps
 and web tools). [pageNumbers] adds "Page 1 of 3" at the foot of each page when the document
 has no page number of its own. [tidy] drops blank paragraphs and page breaks at the very end
 (no empty last sheet), scales tables and pictures wider than the page down to fit, keeps
 table rows whole, and repeats a long table's heading row on every page.
 */
struct WordOptions {
    var fallbackPage: PageSetup = .a4
    var pageNumbers = false
    var tidy = true
}

/// A problem worth showing to the person as it is.
struct WordError: LocalizedError, Equatable {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// A converted document: HTML for WebKit, and what it needs to serve and draw.
struct WordHtml {
    let html: String
    let page: PageSetup
    let title: String?
    /// URL path ("/m/3.png") to the zip part holding that picture.
    let media: [String: String]
    /// Bundled font files the HTML uses.
    let fonts: Set<String>
    /// Plain-words notes about what couldn't be printed, for the print screen.
    let notes: [String]
    /// Whether the document has its own page numbers (so adding ours would repeat them).
    let hasPageNumbers: Bool
    /// Headers and footers, drawn on each page by the PDF renderer.
    let furniture: PageFurniture
}

/**
 Word (.docx) to HTML laid out for printing by WebKit (WKWebView), ported from the Android app's
 converter so both phones print a file the same way.

 The page model comes from the file: page size and margins from the first section, styles with
 their inheritance, numbered lists counted as Word counts them, tables on their own column grid,
 pictures at their stored size. WebKit then flows the text onto pages, honouring the keep rules
 (keep with next, keep lines together, widow control). WebKit has no CSS page-margin boxes, so
 headers and footers are returned as [PageFurniture] and drawn on each page by the renderer, with
 PAGE and NUMPAGES filled in there.

 Fonts: Calibri, Cambria, Arial, Times New Roman and Courier New are mapped to the bundled
 metric-compatible fonts ([WordFonts]), so lines break where they do in Word.
 */
final class DocxHtml {
    /// The page's own origin. Pictures and fonts are served under it by the scheme handler.
    static let scheme = "printjet-doc"
    static let origin = "printjet-doc://doc"
    static let csp = "default-src 'none'; img-src printjet-doc: data:; font-src printjet-doc:; style-src 'unsafe-inline'"

    /// Marks a page or column break inside a paragraph's HTML, split out when it's written.
    static let breakMark = "\u{1}"

    let pkg: DocxPackage
    let options: WordOptions

    let docPath: String
    let docRels: WordRels
    let styles: StyleSheet
    let numbering: Numbering
    let settings: XmlElement?
    let defaultTab: Double
    /// Word 2013 and later lay tables out a little differently (15); older files have no setting.
    let compatMode: Int
    let defaultParaStyle: String?
    let defaultCharStyle: String?

    var media: [String: String] = [:]
    var mediaByPart: [String: String] = [:]
    var fontsUsed = Set<String>()
    var notes: [String] = []
    var unsupportedPictures = 0
    var charts = 0
    var hasOwnPageNumbers = false

    // Footnotes and endnotes, numbered in the order they are referenced.
    var footnoteParts: [String: XmlElement] = [:]
    var endnoteParts: [String: XmlElement] = [:]
    var noteOrder: [(kind: String, id: String, n: Int)] = []
    var footnoteCount = 0
    var endnoteCount = 0

    /// Complex fields (w:fldChar) can span runs and paragraphs.
    final class Field {
        var instr = ""
        var result = false
        var link: String?
        var linkOpen = false
    }
    var fields: [Field] = []

    var page = PageSetup.a4
    var currentNote: String?
    /// Relationships of the part being converted when it isn't the main document (headers, notes).
    var currentRels: WordRels?

    init(_ pkg: DocxPackage, options: WordOptions) {
        self.pkg = pkg
        self.options = options
        docPath = pkg.documentPath
        let rels = pkg.rels(pkg.documentPath)
        docRels = rels
        let theme = WordTheme(rels.first(kind: "theme").flatMap { pkg.xml($0.target) })
        let sheet = StyleSheet(rels.first(kind: "styles").flatMap { pkg.xml($0.target) }, theme: theme)
        styles = sheet
        numbering = Numbering(rels.first(kind: "numbering").flatMap { pkg.xml($0.target) }, styles: { sheet })
        let set = rels.first(kind: "settings").flatMap { pkg.xml($0.target) }
        settings = set
        if let t = WordMeasure.twips(set?.kid("defaultTabStop")?.num("val")), t > 1 { defaultTab = t } else { defaultTab = 36 }
        compatMode = set?.kid("compat")?.kids("compatSetting")
            .first { $0.attr("name") == "compatibilityMode" }?.attr("val").flatMap { Int($0) } ?? 12
        defaultParaStyle = sheet.defaultStyle("paragraph")
        defaultCharStyle = sheet.defaultStyle("character")
        footnoteParts = notesOf("footnotes", "footnote")
        endnoteParts = notesOf("endnotes", "endnote")
    }

    func rels() -> WordRels { currentRels ?? docRels }

    func addNote(_ s: String) {
        if !notes.contains(s) { notes.append(s) }
    }

    /// Converts the whole document.
    func convert() throws -> WordHtml {
        guard let root = pkg.xml(docPath) else { throw WordError("This file isn't a Word document PrintJet can read.") }
        guard let body = root.kid("body") else { throw WordError("This Word document is empty.") }
        let sections = splitSections(body)
        page = pageOf(sections.first?.sectPr)
        let firstSect = sections.first?.sectPr

        var out = ""
        out.reserveCapacity(64 * 1024)
        for (i, sec) in sections.enumerated() {
            var blocks = self.blocks(sec.content, Ctx(availPt: page.textWidth))
            if i == sections.count - 1 && options.tidy { trimEnd(&blocks) }
            let cols = sec.sectPr?.kid("cols")
            let count = cols?.attr("num").flatMap { Int($0) } ?? 1
            var css = ""
            let type = sec.sectPr?.kv("type")
            if i > 0 && type != "continuous" && type != "nextColumn" { css += "break-before:page;" }
            if count > 1 {
                let gap = WordMeasure.twips(cols?.num("space")) ?? 36
                css += "column-count:\(min(count, 45));column-gap:\(fmt(gap))pt;column-fill:auto;"
                if let sep = cols?.attr("sep"), sep == "1" || sep == "true" || sep == "on" { css += "column-rule:0.5pt solid #000;" }
            }
            out += "<div class=\"sec\""
            if !css.isEmpty { out += " style=\"\(css)\"" }
            out += ">"
            let trailing = serialize(blocks, &out)
            // A break at a section's end: the next section starts a page anyway unless it's continuous.
            let next = i + 1 < sections.count ? sections[i + 1].sectPr?.kv("type") : nil
            if let trailing, next == "continuous" || (i < sections.count - 1 && !options.tidy) {
                out += "<div style=\"break-before:\(trailing)\"></div>"
            }
            out += "</div>"
        }
        // Notes at the end, numbered as referenced (CSS can't put them at the foot of their page).
        if !noteOrder.isEmpty {
            out += "<div class=\"notes\"><hr>"
            var i = 0
            while i < noteOrder.count {
                let (kind, id, n) = noteOrder[i]
                if let el = (kind == "f" ? footnoteParts : endnoteParts)[id] {
                    currentNote = kind == "f" ? String(n) : Numbering.roman(n).lowercased()
                    currentRels = docRels.first(kind: kind == "f" ? "footnotes" : "endnotes").map { pkg.rels($0.target) }
                    out += "<div class=\"note\" id=\"\(kind)n\(n)\">"
                    _ = serialize(blocks(el, Ctx(availPt: page.textWidth)), &out)
                    out += "</div>"
                    currentRels = nil
                }
                i += 1
            }
            out += "</div>"
        }

        let furniture = pageFurniture(firstSect)
        if unsupportedPictures > 0 {
            addNote(unsupportedPictures == 1
                ? "1 picture is in an old Windows format (EMF/WMF) PrintJet can't draw, so it was left blank."
                : "\(unsupportedPictures) pictures are in an old Windows format (EMF/WMF) PrintJet can't draw, so they were left blank.")
        }
        if charts > 0 { addNote(charts == 1 ? "1 chart was left out." : "\(charts) charts were left out.") }

        let title = coreTitle()
        var html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
        html.reserveCapacity(out.utf8.count + 8192)
        html += "<meta http-equiv=\"Content-Security-Policy\" content=\"\(DocxHtml.csp)\">"
        if let title { html += "<title>" + DocxHtml.esc(title) + "</title>" }
        html += "<style>" + baseCss() + WordFonts.faces(fontsUsed, origin: DocxHtml.origin) + "@page{margin:0}</style></head>"
        html += "<body data-deftab=\"" + fmt(defaultTab) + "\"><div class=\"pj\">"
        html += out
        html += "</div></body></html>"
        return WordHtml(html: html, page: page, title: title, media: media,
                        fonts: Set(fontsUsed.flatMap { WordFonts.files($0) }), notes: notes,
                        hasPageNumbers: hasOwnPageNumbers, furniture: furniture)
    }

    // MARK: - sections and page

    struct Section {
        let content: XmlElement
        let sectPr: XmlElement?
    }

    /**
     Splits the body at section breaks (a w:sectPr in a paragraph's properties ends a section;
     the body's own w:sectPr is the last one).
     */
    func splitSections(_ body: XmlElement) -> [Section] {
        var out: [Section] = []
        var cur = XmlElement(name: "body")
        for k in body.kids {
            if k.name == "sectPr" { continue }
            cur.append(k)
            if k.name == "p", let sect = k.kid("pPr")?.kid("sectPr") {
                out.append(Section(content: cur, sectPr: sect))
                cur = XmlElement(name: "body")
            }
        }
        out.append(Section(content: cur, sectPr: body.kid("sectPr")))
        // A last section with nothing in it (the body's sectPr after the final break) adds no page.
        if out.count > 1 && out[out.count - 1].content.kids.isEmpty { out.removeLast() }
        return out
    }

    func pageOf(_ sect: XmlElement?) -> PageSetup {
        let fb = options.fallbackPage
        let sz = sect?.kid("pgSz")
        let mar = sect?.kid("pgMar")
        var w = WordMeasure.twips(sz?.num("w")) ?? fb.widthPt
        var h = WordMeasure.twips(sz?.num("h")) ?? fb.heightPt
        if sz?.attr("orient") == "landscape" && w < h { swap(&w, &h) }
        w = min(max(w, 144), 3456)
        h = min(max(h, 144), 3456)
        func m(_ name: String, _ d: Double) -> Double {
            if let v = WordMeasure.twips(mar?.num(name)) { return abs(v) }
            return mar == nil ? d : 0
        }
        var left = m("left", fb.left) + (WordMeasure.twips(mar?.num("gutter")) ?? 0)
        var right = m("right", fb.right)
        let top = min(m("top", fb.top), h / 3)
        let bottom = min(m("bottom", fb.bottom), h / 3)
        // At least an inch of text column, whatever the margins say.
        if w - left - right < 72 {
            let k = (w - 72) / max(left + right, 1)
            left *= k
            right *= k
        }
        let header = WordMeasure.twips(mar?.num("header")).map { min(max($0, 0), top) } ?? min(36, top / 2)
        let footer = WordMeasure.twips(mar?.num("footer")).map { min(max($0, 0), bottom) } ?? min(36, bottom / 2)
        return PageSetup(widthPt: w, heightPt: h, top: top, right: right, bottom: bottom, left: left, header: header, footer: footer)
    }

    // MARK: - blocks

    /// Where block content goes: its width, and the table style layers in force there.
    struct Ctx {
        let availPt: Double
        var tablePara: ParaProps?
        var tableRun: RunProps?
    }

    final class Para {
        let tag: String
        let css: Ordered<String>
        let attrs: String
        /// HTML of each piece, split at page and column breaks inside the paragraph.
        let pieces: [(String, String?)]
        var before: Double
        var after: Double
        let useMargins: Bool
        let contextual: Bool
        let styleId: String?
        let empty: Bool
        var breakBefore: String?

        init(tag: String, css: Ordered<String>, attrs: String, pieces: [(String, String?)], before: Double, after: Double,
             useMargins: Bool, contextual: Bool, styleId: String?, empty: Bool, breakBefore: String? = nil) {
            self.tag = tag
            self.css = css
            self.attrs = attrs
            self.pieces = pieces
            self.before = before
            self.after = after
            self.useMargins = useMargins
            self.contextual = contextual
            self.styleId = styleId
            self.empty = empty
            self.breakBefore = breakBefore
        }
    }

    final class Raw {
        let html: String
        var breakBefore: String?
        init(_ html: String) { self.html = html }
    }

    enum Block {
        case para(Para)
        case raw(Raw)
    }

    func blocks(_ container: XmlElement, _ ctx: Ctx) -> [Block] {
        var out: [Block] = []
        for k in container.kids { block(k, ctx, &out) }
        return out
    }

    func block(_ k: XmlElement, _ ctx: Ctx, _ out: inout [Block]) {
        switch k.name {
        case "p": paragraph(k, ctx, &out)
        case "tbl": out.append(.raw(Raw(table(k, ctx))))
        case "sdt": if let c = k.kid("sdtContent") { for x in c.kids { block(x, ctx, &out) } }
        case "customXml", "ins", "moveTo", "smartTag": for c in k.kids { block(c, ctx, &out) }
        case "altChunk": if let h = altChunk(k) { out.append(.raw(Raw(h))) }
        case "bookmarkStart": if let a = anchor(k) { out.append(.raw(Raw(a))) }
        default: break
        }
    }

    func anchor(_ k: XmlElement) -> String? {
        guard let name = k.attr("name"), name != "_GoBack" else { return nil }
        return "<a id=\"\(DocxHtml.escAttr(name))\"></a>"
    }

    private static let bodyPattern = WordRegex("(?is)<body[^>]*>(.*?)</body>")

    /// Embedded HTML (w:altChunk), as web tools that make .docx files often use: printed as HTML.
    func altChunk(_ k: XmlElement) -> String? {
        guard let id = k.attr("id"), let rel = docRels[id], let data = pkg.bytes(rel.target, limit: 8 * 1024 * 1024) else { return nil }
        let text = String(decoding: data, as: UTF8.self)
        let lower = text.lowercased()
        if !lower.contains("<html") && !lower.contains("<body") { return nil }
        let bodyHtml = DocxHtml.bodyPattern.first(text) ?? text
        return "<div class=\"chunk\">" + HtmlSanitizer.clean(bodyHtml) + "</div>"
    }

    // MARK: - paragraphs

    /**
     A paragraph's formatting. [styleRun] is what its runs inherit; [cssBase] is the run the
     paragraph's own CSS describes, which runs only write their differences from.
     */
    struct Resolved {
        let p: ParaProps
        let styleRun: RunProps
        let styleId: String?
        var cssBase: RunProps
        init(_ p: ParaProps, _ styleRun: RunProps, _ styleId: String?, cssBase: RunProps? = nil) {
            self.p = p
            self.styleRun = styleRun
            self.styleId = styleId
            self.cssBase = cssBase ?? styleRun
        }
    }

    func resolve(_ pPr: XmlElement?, _ ctx: Ctx) -> Resolved {
        let direct = ParaProps.of(pPr)
        let styleId = direct?.styleId ?? defaultParaStyle
        let (sp, sr) = styles.paragraph(styleId)
        let isDefaultStyle = styleId == nil || styleId == defaultParaStyle
        var p = styles.defaultPara
        var r = styles.defaultRun.with(styles.character(defaultCharStyle))
        // A table style sits between the defaults and the paragraph style, except that it beats
        // the default paragraph style (Normal), as in Word (Table Grid's single spacing wins).
        if isDefaultStyle {
            p = p.with(sp).with(ctx.tablePara)
            r = r.with(sr).with(ctx.tableRun)
        } else {
            p = p.with(ctx.tablePara).with(sp)
            r = r.with(ctx.tableRun).with(sr)
        }
        // Numbering's indents sit between the style and direct formatting.
        let numId = direct?.numId ?? p.numId
        let ilvl = direct?.ilvl ?? p.ilvl ?? 0
        if let numId, numId != "0", let lp = numbering.level(numId, ilvl)?.para {
            var x = ParaProps()
            x.indLeft = lp.indLeft
            x.indRight = lp.indRight
            x.indFirst = lp.indFirst
            x.tabs = lp.tabs
            p = p.with(x)
        }
        p = p.with(direct?.withoutStyle())
        p.styleId = styleId
        p.numId = numId
        p.ilvl = ilvl
        return Resolved(p, r, styleId)
    }

    /**
     Word sizes each line by the text on it, but CSS also counts the paragraph's own font size
     (its strut), so 10 pt text in an 11 pt paragraph would get 11 pt lines. The paragraph's CSS
     takes its smallest text's size instead, and larger runs write their own.
     */
    func smallestRun(_ e: XmlElement, _ res: Resolved) -> Resolved {
        var minSize = Double.greatestFiniteMagnitude
        var minCs = Double.greatestFiniteMagnitude
        func visit(_ n: XmlElement) {
            for k in n.kids {
                switch k.name {
                case "r":
                    if !k.kids.contains(where: { $0.name == "t" && !$0.text.isEmpty }) { continue }
                    let direct = RunProps.of(k.kid("rPr"))
                    let rp = res.styleRun.with(direct?.styleId.map { styles.character($0) }).with(direct?.withoutStyle())
                    if rp.hidden == true { continue }
                    if let s = rp.sizePt, s < minSize { minSize = s }
                    if let s = rp.sizeCsPt ?? rp.sizePt, s < minCs { minCs = s }
                case "pPr", "rPr", "txbxContent", "drawing", "pict", "object", "oMath", "oMathPara":
                    break
                default:
                    visit(k)
                }
            }
        }
        visit(e)
        let base = res.styleRun
        let size: Double? = minSize < (base.sizePt ?? .greatestFiniteMagnitude) ? minSize : nil
        let sizeCs: Double? = minCs < (base.sizeCsPt ?? base.sizePt ?? .greatestFiniteMagnitude) ? minCs : nil
        if size == nil && sizeCs == nil { return res }
        var css = base
        css.sizePt = size ?? base.sizePt
        css.sizeCsPt = sizeCs ?? base.sizeCsPt
        return Resolved(res.p, base, res.styleId, cssBase: css)
    }

    private static let decoration = WordRegex("text-decoration:[^;]*;")

    /// Tab-stop alignments and leaders go into an attribute: only plain words get through.
    static func token(_ s: String) -> String {
        String(s.unicodeScalars.filter { ($0.value >= 0x41 && $0.value <= 0x5A) || ($0.value >= 0x61 && $0.value <= 0x7A) }.map(Character.init))
    }

    func paragraph(_ e: XmlElement, _ ctx: Ctx, _ out: inout [Block]) {
        let res = smallestRun(e, resolve(e.kid("pPr"), ctx))
        let p = res.p
        let base = res.styleRun
        let cssBase = res.cssBase
        let markRun = base.with(p.markRun?.withoutStyle())
        if markRun.hidden == true && !e.kids.contains(where: { $0.name == "r" || $0.name == "hyperlink" }) { return }

        // List label.
        var label = ""
        if let numId = p.numId, numId != "0" {
            let lvl = numbering.level(numId, p.ilvl ?? 0)
            let text = numbering.next(numId, p.ilvl ?? 0)
            if let lvl, let text {
                let lr = markRun.with(lvl.run)
                let shown = lvl.format == "bullet" ? WordSymbols.bullet(lr.font, text) : text
                var labelRun = lr
                if WordSymbols.isSymbolFont(lr.font) {
                    labelRun.font = base.font
                    labelRun.fontTheme = base.fontTheme
                }
                var css = runCss(labelRun, cssBase, shown)
                if lvl.format == "bullet" { css = DocxHtml.decoration.replace(css, with: "") }
                if !shown.isEmpty {
                    label += "<span class=\"n\""
                    if !css.isEmpty { label += " style=\"\(css)\"" }
                    label += ">" + DocxHtml.esc(shown) + "</span>"
                }
                switch lvl.suffix {
                case "space": label += " "
                case "nothing": break
                default: label += "<span class=\"t\"></span>"
                }
            }
        }

        var inner = ""
        inlines(e, ctx, res, &inner)
        // A complex field's link still open at the paragraph's end is closed with it.
        if let f = fields.last, f.linkOpen {
            inner += "</a>"
            f.linkOpen = false
        }

        let content = label + inner
        let pieces = splitBreaks(content)
        let empty = pieces.allSatisfy { visibleEmpty($0.0) } && label.isEmpty

        var css = Ordered<String>()
        let heading = styles.headingLevel(res.styleId, outline: p.outlineLvl)
        let tag = heading != nil && ctx.tablePara == nil ? "h\(heading!)" : "p"
        // Base font for the paragraph (runs only write what differs from it).
        let baseForCss = empty ? markRun : cssBase
        fontCss(baseForCss, &css, content)
        // Line spacing.
        let sizePt = baseForCss.sizePt ?? 11
        let factor = WordFonts.lineFactor(fontName(baseForCss))
        if let line = p.line {
            if p.lineRule == "exact" {
                css["line-height"] = fmt(line / 20) + "pt"
            } else if p.lineRule == "atLeast" {
                css["line-height"] = fmt(max(line / 20, sizePt * factor)) + "pt"
            } else {
                css["line-height"] = fmt(factor * line / 240)
            }
        } else {
            css["line-height"] = fmt(factor)
        }
        // Indents (negative ones reach into the margin, as in Word).
        let left = p.indLeft ?? 0
        let right = p.indRight ?? 0
        if left > 0 { css["padding-inline-start"] = fmt(left) + "pt" } else if left < 0 { css["margin-inline-start"] = fmt(max(left, -page.left)) + "pt" }
        if right > 0 { css["padding-inline-end"] = fmt(right) + "pt" } else if right < 0 { css["margin-inline-end"] = fmt(max(right, -page.right)) + "pt" }
        if let f = p.indFirst, f != 0 { css["text-indent"] = fmt(f) + "pt" }
        switch p.align {
        case "center": css["text-align"] = "center"
        case "right", "end": css["text-align"] = p.bidi == true ? "left" : "right"
        case "both", "distribute", "lowKashida", "mediumKashida", "highKashida", "thaiDistribute": css["text-align"] = "justify"
        case "left", "start": if p.bidi == true { css["text-align"] = "right" }
        default: break
        }
        if p.bidi == true { css["direction"] = "rtl" }
        if p.keepNext == true { css["break-after"] = "avoid" }
        if p.keepLines == true { css["break-inside"] = "avoid" }
        if p.widowControl == false {
            css["widows"] = "1"
            css["orphans"] = "1"
        }
        let shaded = p.shading != nil
        if let s = p.shading { css["background-color"] = s }
        var bordered = false
        for (side, b) in p.borders?.pairs ?? [] {
            if b.none || !["top", "bottom", "left", "right"].contains(side) { continue }
            bordered = true
            css["border-\(side)"] = b.css()
            if b.spacePt > 0 { css["padding-\(side)"] = fmt(b.spacePt) + "pt" }
        }

        var attrs = ""
        if content.contains("class=\"t\"") {
            let stops = p.tabStops().filter { $0.align != "bar" }
            if !stops.isEmpty {
                let value = stops.map { "\(fmt($0.posPt)),\(DocxHtml.token($0.align)),\(DocxHtml.token($0.leader ?? ""))" }.joined(separator: ";")
                attrs += " data-tabs=\"" + DocxHtml.escAttr(value) + "\""
            }
            if (p.indFirst ?? 0) < 0 { attrs += " data-hang=\"" + fmt(left) + "\"" }
        }

        let before = p.beforeAuto == true ? 14 : (p.spaceBefore ?? 0)
        let after = p.afterAuto == true ? 14 : (p.spaceAfter ?? 0)
        let para = Para(tag: tag, css: css, attrs: attrs, pieces: pieces, before: before, after: after,
                        useMargins: shaded || bordered, contextual: p.contextualSpacing == true,
                        styleId: res.styleId, empty: empty)
        if p.pageBreakBefore == true { para.breakBefore = "page" }
        out.append(.para(para))
    }

    private static let tags = WordRegex("<[^>]*>")

    func visibleEmpty(_ html: String) -> Bool {
        if html.isEmpty { return true }
        if html.contains("<img") || html.contains("<math") || html.contains("class=\"tb\"") || html.contains("class=\"pic\"") { return false }
        let text = DocxHtml.tags.replace(html, with: "").replacingOccurrences(of: "&nbsp;", with: " ")
        return text.allSatisfy { $0.isWhitespace }
    }

    func splitBreaks(_ html: String) -> [(String, String?)] {
        if !html.contains(DocxHtml.breakMark) { return [(html, nil)] }
        let parts = html.components(separatedBy: DocxHtml.breakMark)
        var out: [(String, String?)] = [(parts[0], nil)]
        var i = 1
        while i + 1 < parts.count {
            out.append((parts[i + 1], parts[i]))
            i += 2
        }
        return out
    }

    // MARK: - runs

    func inlines(_ parent: XmlElement, _ ctx: Ctx, _ res: Resolved, _ out: inout String, linkDepth: Int = 0) {
        for k in parent.kids {
            switch k.name {
            case "pPr", "rPr": break
            case "r": run(k, ctx, res, &out)
            case "hyperlink":
                var href: String?
                if let id = k.attr("id"), let rel = rels()[id], rel.external { href = rel.target }
                if href == nil, let a = k.attr("anchor") { href = "#" + a }
                let safe = href.flatMap(DocxHtml.safeHref)
                if let safe, linkDepth == 0, !inFieldInstr() {
                    out += "<a href=\"" + DocxHtml.escAttr(safe) + "\">"
                    inlines(k, ctx, res, &out, linkDepth: linkDepth + 1)
                    out += "</a>"
                } else {
                    inlines(k, ctx, res, &out, linkDepth: linkDepth)
                }
            case "fldSimple", "ins", "moveTo", "smartTag", "customXml", "dir", "bdo":
                inlines(k, ctx, res, &out, linkDepth: linkDepth)
            case "sdt":
                if let c = k.kid("sdtContent") { inlines(c, ctx, res, &out, linkDepth: linkDepth) }
            case "bookmarkStart":
                if !inFieldInstr(), let a = anchor(k) { out += a }
            case "oMathPara":
                out += "<span class=\"mathp\">" + OmmlMath.block(k) + "</span>"
            case "oMath":
                out += OmmlMath.inline(k)
            case "AlternateContent":
                if let alt = alternate(k) { inlines(alt, ctx, res, &out, linkDepth: linkDepth) }
            default:
                break
            }
        }
    }

    private static let knownRequires: Set<String> = ["wps", "wpg", "wpc", "w14", "w15", "wp14", "a14", "v", "o", ""]

    /// mc:AlternateContent: the Choice when it's one we draw, otherwise the Fallback.
    func alternate(_ k: XmlElement) -> XmlElement? {
        let choice = k.kid("Choice")
        let req = choice?.attr("Requires") ?? ""
        let known = req.split(separator: " ", omittingEmptySubsequences: false).allSatisfy { DocxHtml.knownRequires.contains(String($0)) }
        if let choice, known { return choice }
        return k.kid("Fallback") ?? choice
    }

    func inFieldInstr() -> Bool { fields.contains { !$0.result } }

    func run(_ r: XmlElement, _ ctx: Ctx, _ res: Resolved, _ out: inout String) {
        let direct = RunProps.of(r.kid("rPr"))
        let charStyle = direct?.styleId.map { styles.character($0) }
        let rp = res.styleRun.with(charStyle).with(direct?.withoutStyle())
        if rp.hidden == true {
            // Hidden text isn't printed, but a field inside it still has to be followed.
            for k in r.kids where k.name == "fldChar" || k.name == "instrText" { fieldPart(k, &out) }
            return
        }
        let symbolFont = WordSymbols.isSymbolFont(rp.font)
        var plainRun = rp
        plainRun.font = res.styleRun.font
        plainRun.fontTheme = res.styleRun.fontTheme
        // Text is gathered into one span per run.
        var text = ""
        func flush(_ out: inout String) {
            if text.isEmpty { return }
            let s = text
            text = ""
            let shown = symbolFont ? WordSymbols.map(rp.font, s) : s
            let css = runCss(symbolFont ? plainRun : rp, res.cssBase, shown)
            let escaped = DocxHtml.esc(shown)
            if css.isEmpty { out += escaped } else { out += "<span style=\"" + css + "\">" + escaped + "</span>" }
        }
        for k in r.kids {
            if k.name == "fldChar" || k.name == "instrText" {
                flush(&out)
                fieldPart(k, &out)
                continue
            }
            if inFieldInstr() { continue }
            switch k.name {
            case "t":
                text += k.text
            case "tab":
                flush(&out)
                out += "<span class=\"t\"></span>"
            case "ptab":
                flush(&out)
                out += "<span class=\"t\" data-p=\"" + DocxHtml.escAttr(k.attr("alignment") ?? "left") + "\"></span>"
            case "br", "cr":
                flush(&out)
                switch k.attr("type") {
                case "page": out += DocxHtml.breakMark + "page" + DocxHtml.breakMark
                case "column": out += DocxHtml.breakMark + "column" + DocxHtml.breakMark
                default: out += "<br>"
                }
            case "noBreakHyphen":
                text += "\u{2011}"
            case "softHyphen":
                text += "\u{00AD}"
            case "sym":
                flush(&out)
                guard let code = k.attr("char").flatMap({ Int($0, radix: 16) }), let c = WordSymbols.character(code) else { continue }
                let ch = WordSymbols.map(k.attr("font"), c)
                let css = runCss(plainRun, res.cssBase, ch)
                out += "<span style=\"" + css + "\">" + DocxHtml.esc(ch) + "</span>"
            case "drawing":
                flush(&out)
                drawing(k, ctx, &out)
            case "pict", "object":
                flush(&out)
                vml(k, ctx, &out)
            case "footnoteReference", "endnoteReference":
                flush(&out)
                guard let id = k.attr("id") else { continue }
                let f = k.name == "footnoteReference"
                let n: Int
                if f {
                    footnoteCount += 1
                    n = footnoteCount
                } else {
                    endnoteCount += 1
                    n = endnoteCount
                }
                noteOrder.append((f ? "f" : "e", id, n))
                let mark = f ? String(n) : Numbering.roman(n).lowercased()
                out += "<sup class=\"fnr\"><a href=\"#\(f ? "f" : "e")n\(n)\">" + mark + "</a></sup>"
            case "footnoteRef", "endnoteRef":
                flush(&out)
                if let note = currentNote { out += "<sup>" + DocxHtml.esc(note) + "</sup> " }
            case "AlternateContent":
                flush(&out)
                if let alt = alternate(k) {
                    for c in alt.kids {
                        if c.name == "drawing" { drawing(c, ctx, &out) } else if c.name == "pict" { vml(c, ctx, &out) }
                    }
                }
            default:
                break
            }
        }
        flush(&out)
    }

    private static let quoted = WordRegex("\"([^\"]+)\"")
    private static let anchorSwitch = WordRegex("\\\\l\\s+\"([^\"]+)\"")
    private static let fontSwitch = WordRegex("\\\\f\\s+\"([^\"]+)\"")

    static func fieldName(_ instr: String) -> String {
        let t = instr.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = t.split(separator: " ", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? t
        return name.uppercased()
    }

    /// Follows w:fldChar / w:instrText. Only results are printed; a HYPERLINK result becomes a link.
    func fieldPart(_ k: XmlElement, _ out: inout String) {
        switch k.name {
        case "instrText":
            if let f = fields.last, !f.result { f.instr += k.text }
        case "fldChar":
            switch k.attr("fldCharType") {
            case "begin":
                fields.append(Field())
            case "separate":
                guard let f = fields.last else { return }
                f.result = true
                let instr = f.instr.trimmingCharacters(in: .whitespacesAndNewlines)
                if DocxHtml.fieldName(instr) == "HYPERLINK" && fields.count == 1 {
                    let url = DocxHtml.quoted.first(instr)
                    let anchor = DocxHtml.anchorSwitch.first(instr)
                    if let href = DocxHtml.safeHref(anchor.map { "#" + $0 } ?? url ?? "") {
                        out += "<a href=\"" + DocxHtml.escAttr(href) + "\">"
                        f.linkOpen = true
                    }
                }
            case "end":
                guard let f = fields.popLast() else { return }
                if f.linkOpen { out += "</a>" }
                if !f.result {
                    // A field with no stored result: a few can be printed anyway.
                    let instr = f.instr.trimmingCharacters(in: .whitespacesAndNewlines)
                    if DocxHtml.fieldName(instr) == "SYMBOL" {
                        let parts = instr.split(whereSeparator: { $0.isWhitespace })
                        var code: Int?
                        if parts.count > 1 {
                            let s = String(parts[1])
                            code = s.lowercased().hasPrefix("0x") ? Int(s.dropFirst(2), radix: 16) : Int(s)
                        }
                        let font = DocxHtml.fontSwitch.first(instr)
                        if let code, let c = WordSymbols.character(code) { out += DocxHtml.esc(WordSymbols.map(font, c)) }
                    }
                }
            default:
                break
            }
        default:
            break
        }
    }

    // MARK: - run formatting

    func isComplex(_ text: String) -> Bool {
        text.unicodeScalars.contains { u in
            let x = u.value
            return (0x0590...0x08FF).contains(x) || (0x0900...0x0DFF).contains(x) || (0x0E00...0x0EFF).contains(x)
                || (0xFB1D...0xFDFF).contains(x) || (0xFE70...0xFEFF).contains(x)
        }
    }

    /// The font family Word would use for [rp].
    func fontName(_ rp: RunProps, complex: Bool = false) -> String? {
        if complex {
            return rp.fontCs ?? styles.themeFont(rp.fontCsTheme) ?? rp.font ?? styles.themeFont(rp.fontTheme)
        }
        return rp.font ?? styles.themeFont(rp.fontTheme)
    }

    func fontCss(_ rp: RunProps, _ css: inout Ordered<String>, _ text: String) {
        let complex = isComplex(text)
        if let name = fontName(rp, complex: complex) {
            css["font-family"] = WordFonts.css(name)
            if let a = WordFonts.alias(name) { fontsUsed.insert(a) }
        }
        let size = complex ? (rp.sizeCsPt ?? rp.sizePt) : rp.sizePt
        if let size { css["font-size"] = fmt(size) + "pt" }
        let bold = complex ? (rp.boldCs ?? rp.bold) : rp.bold
        let italic = complex ? (rp.italicCs ?? rp.italic) : rp.italic
        if bold == true { css["font-weight"] = "bold" }
        if italic == true { css["font-style"] = "italic" }
        if let c = rp.color { css["color"] = c }
    }

    /// CSS for a run: only what differs from the paragraph's [base] run, which the paragraph sets.
    func runCss(_ rp: RunProps, _ base: RunProps, _ text: String) -> String {
        let complex = isComplex(text)
        var b = ""
        let name = fontName(rp, complex: complex)
        if name != fontName(base, complex: complex), let name {
            b += "font-family:" + WordFonts.css(name) + ";"
            if let a = WordFonts.alias(name) { fontsUsed.insert(a) }
        }
        let size = complex ? (rp.sizeCsPt ?? rp.sizePt) : rp.sizePt
        let baseSize = complex ? (base.sizeCsPt ?? base.sizePt) : base.sizePt
        if let size, size != baseSize { b += "font-size:" + fmt(size) + "pt;" }
        let bold = (complex ? (rp.boldCs ?? rp.bold) : rp.bold) == true
        let baseBold = (complex ? (base.boldCs ?? base.bold) : base.bold) == true
        if bold != baseBold { b += bold ? "font-weight:bold;" : "font-weight:normal;" }
        let italic = (complex ? (rp.italicCs ?? rp.italic) : rp.italic) == true
        let baseItalic = (complex ? (base.italicCs ?? base.italic) : base.italic) == true
        if italic != baseItalic { b += italic ? "font-style:italic;" : "font-style:normal;" }
        if rp.color != base.color { b += "color:" + (rp.color ?? "#000") + ";" }
        var deco: [String] = []
        let u = rp.underline == "none" ? nil : rp.underline
        if u != nil { deco.append("underline") }
        if rp.strike == true || rp.dstrike == true { deco.append("line-through") }
        if !deco.isEmpty {
            b += "text-decoration:" + deco.joined(separator: " ")
            if u == "double" || rp.dstrike == true {
                b += " double"
            } else if u == "dotted" || u == "dottedHeavy" {
                b += " dotted"
            } else if let u, u.hasPrefix("dash") {
                b += " dashed"
            } else if let u, u.hasPrefix("wav") {
                b += " wavy"
            }
            if let c = rp.underlineColor { b += " " + c }
            b += ";"
            if u == "thick" || u?.hasSuffix("Heavy") == true { b += "text-decoration-thickness:0.12em;" }
        } else if (base.underline != nil && base.underline != "none") || base.strike == true {
            b += "text-decoration:none;"
        }
        if let bg = rp.highlight ?? rp.shading, bg != (base.highlight ?? base.shading) { b += "background-color:" + bg + ";" }
        if rp.caps == true && base.caps != true { b += "text-transform:uppercase;" }
        if rp.smallCaps == true && base.smallCaps != true { b += "font-variant:small-caps;" }
        if let s = rp.spacingPt, s != 0, s != base.spacingPt { b += "letter-spacing:" + fmt(s) + "pt;" }
        // Stretched letters: layout.js widens the run's spacing to the stretched width, so lines
        // break where Word breaks them.
        if let w = rp.scale, w != 100 { b += "--w:" + fmt(w / 100) + ";" }
        switch rp.vertAlign {
        case "superscript": b += "vertical-align:super;font-size:" + fmt((size ?? 11) * 0.65) + "pt;line-height:0;"
        case "subscript": b += "vertical-align:sub;font-size:" + fmt((size ?? 11) * 0.65) + "pt;line-height:0;"
        default: break
        }
        if let pos = rp.positionPt, pos != 0 { b += "vertical-align:" + fmt(pos) + "pt;" }
        if let border = rp.border, !border.none { b += "border:" + border.css() + ";" }
        return b
    }

    // MARK: - serialising blocks

    /// Drops blank paragraphs and breaks at the very end: they would only add an empty page.
    func trimEnd(_ blocks: inout [Block]) {
        while case .para(let last)? = blocks.last, last.empty { blocks.removeLast() }
        guard case .para(let last)? = blocks.last else { return }
        // A page break at the end of the last paragraph.
        if last.pieces.count > 1 && visibleEmpty(last.pieces[last.pieces.count - 1].0) {
            blocks[blocks.count - 1] = .para(Para(tag: last.tag, css: last.css, attrs: last.attrs, pieces: Array(last.pieces.dropLast()),
                                                  before: last.before, after: last.after, useMargins: last.useMargins,
                                                  contextual: last.contextual, styleId: last.styleId, empty: last.empty,
                                                  breakBefore: last.breakBefore))
        }
    }

    /**
     Writes [blocks]. Returns the kind of a break left at the very end ("page", "column") that
     wasn't written, for the caller to decide on (a section that starts a new page anyway
     needs no second break).
     */
    @discardableResult
    func serialize(_ blocks: [Block], _ out: inout String) -> String? {
        // Word's "don't add space between paragraphs of the same style".
        for i in blocks.indices {
            guard case .para(let p) = blocks[i], p.contextual else { continue }
            if i > 0, case .para(let prev) = blocks[i - 1], prev.styleId == p.styleId { p.before = 0 }
            if i + 1 < blocks.count, case .para(let next) = blocks[i + 1], next.styleId == p.styleId { p.after = 0 }
        }
        var pending: String?
        for b in blocks {
            switch b {
            case .raw(let r):
                let brk = r.breakBefore ?? pending
                pending = nil
                if let brk { out += "<div style=\"break-before:\(brk)\"></div>" }
                out += r.html
            case .para(let p):
                pending = writePara(p, p.breakBefore ?? pending, &out)
            }
        }
        return pending
    }

    /**
     One paragraph, split into pieces at its page and column breaks. A break at the start of a
     paragraph moves the whole paragraph; one at its end moves what follows (returned). Two
     breaks with nothing between them make one break, not a blank page.
     */
    func writePara(_ b: Para, _ breakBefore: String?, _ out: inout String) -> String? {
        let pieces = b.pieces
        let visible = pieces.count == 1 ? [0] : pieces.indices.filter { !visibleEmpty(pieces[$0].0) }
        if visible.isEmpty { return pieces[pieces.count - 1].1 ?? breakBefore }
        for (n, idx) in visible.enumerated() {
            let (html, kind) = pieces[idx]
            let brk: String? = n == 0 ? (idx == 0 ? breakBefore : (kind ?? breakBefore)) : kind
            var css = b.css
            if let brk { css["break-before"] = brk }
            if idx != 0 { css["text-indent"] = nil }
            if n != 0 { css["border-top"] = nil }
            if n != visible.count - 1 { css["border-bottom"] = nil }
            // Space before as a margin (dropped at the top of a page, as in Word); space after as
            // padding, so the two add up between paragraphs as they do in Word.
            if n == 0 && b.before > 0 { css["margin-top"] = fmt(b.before) + "pt" }
            if n == visible.count - 1 && b.after > 0 { css[b.useMargins ? "margin-bottom" : "padding-bottom"] = fmt(b.after) + "pt" }
            out += "<" + b.tag
            if !css.isEmpty {
                out += " style=\""
                for (k, v) in css.pairs { out += k + ":" + v + ";" }
                out += "\""
            }
            out += b.attrs + ">"
            out += html
            // An empty line still takes a line's height.
            if visibleEmpty(html) && !html.hasSuffix("<br>") { out += "<br>" }
            out += "</" + b.tag + ">"
        }
        return visible[visible.count - 1] != pieces.count - 1 ? pieces[pieces.count - 1].1 : nil
    }

    // MARK: - notes and title

    func notesOf(_ kind: String, _ tag: String) -> [String: XmlElement] {
        guard let rel = docRels.first(kind: kind), let root = pkg.xml(rel.target) else { return [:] }
        var out: [String: XmlElement] = [:]
        for n in root.kids(tag) where n.attr("type") == nil || n.attr("type") == "normal" {
            if let id = n.attr("id") { out[id] = n }
        }
        return out
    }

    func coreTitle() -> String? {
        let core = pkg.rels("").first(kind: "core-properties")?.target ?? "docProps/core.xml"
        guard let t = pkg.xml(core)?.kid("title")?.text.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty else { return nil }
        return t
    }

    // MARK: - stylesheet

    func baseCss() -> String {
        let dr = styles.defaultRun.with(styles.paragraph(defaultParaStyle).1)
        var bodyFont = "sans-serif"
        if let name = fontName(dr) {
            if let a = WordFonts.alias(name) { fontsUsed.insert(a) }
            bodyFont = WordFonts.css(name)
        }
        let size = dr.sizePt ?? 11
        var c = "html{-webkit-text-size-adjust:none;text-size-adjust:none;-webkit-print-color-adjust:exact;print-color-adjust:exact;background:#fff}"
        // The page is laid out exactly as wide as WebKit prints it (the text column and the reach
        // into each margin), so it prints at true size and tab stops measured on screen hold on
        // paper. Anything hanging out further is clipped, so it can't widen the page and shrink it.
        c += "body{margin:0;padding:0;width:\(fmt(page.printWidth))pt;color:#000;font-family:\(bodyFont);font-size:\(fmt(size))pt;"
        c += "white-space:pre-wrap;overflow-wrap:break-word;widows:2;orphans:2;font-kerning:normal;text-rendering:geometricPrecision}"
        c += ".pj{padding:0 \(fmt(page.reachRight))pt 0 \(fmt(page.reachLeft))pt;overflow-x:clip}"
        c += "p,h1,h2,h3,h4,h5,h6{margin:0;font-size:inherit;font-weight:normal;}"
        c += "h1,h2,h3,h4,h5,h6{break-after:avoid}"
        c += "a{color:inherit;text-decoration:inherit}"
        c += "img{max-width:100%;vertical-align:baseline}"
        c += "table{border-spacing:0;margin:0}td,th{text-align:inherit;font-weight:inherit;overflow-wrap:break-word}"
        c += "td>p,th>p{white-space:pre-wrap}"
        c += "thead{display:table-header-group}"
        c += ".t{display:inline-block;width:\(fmt(defaultTab / 2))pt;height:0.8em}"
        c += ".t.l-dot{background:radial-gradient(circle,currentColor 0.5pt,transparent 0.7pt) left bottom/3.6pt 1.6pt repeat-x}"
        c += ".t.l-middleDot{background:radial-gradient(circle,currentColor 0.5pt,transparent 0.7pt) left 60%/3.6pt 1.6pt repeat-x}"
        c += ".t.l-hyphen{background:linear-gradient(currentColor,currentColor) left 60%/100% 0.6pt repeat-x}"
        c += ".t.l-underscore,.t.l-heavy{border-bottom:0.75pt solid currentColor}"
        c += ".n{white-space:pre}"
        c += ".bp{display:block}"
        c += ".sec{display:flow-root}"
        c += ".notes{margin-top:12pt;font-size:0.9em}.notes hr{border:none;border-top:0.5pt solid #000;width:33%;margin:0 0 6pt}"
        c += ".mathp{display:block;text-align:center;margin:3pt 0}"
        c += "math{font-size:1.05em}"
        c += ".chunk{white-space:normal}.chunk img{max-width:100%;height:auto}.chunk table{max-width:100%}"
        return c
    }

    // MARK: - escaping

    static func esc(_ s: String) -> String {
        var b = ""
        b.reserveCapacity(s.utf8.count + 16)
        for u in s.unicodeScalars {
            switch u {
            case "<": b += "&lt;"
            case ">": b += "&gt;"
            case "&": b += "&amp;"
            case "\u{1}": break
            default: b.unicodeScalars.append(u)
            }
        }
        return b
    }

    static func escAttr(_ s: String) -> String { esc(s).replacingOccurrences(of: "\"", with: "&quot;") }

    /// Links kept in the PDF: web, mail, phone and places in the document only.
    static func safeHref(_ h: String) -> String? {
        let t = h.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.hasPrefix("#") { return t }
        guard let colon = t.firstIndex(of: ":") else { return nil }
        let scheme = t[..<colon].lowercased()
        return ["http", "https", "mailto", "tel"].contains(scheme) ? t : nil
    }
}
