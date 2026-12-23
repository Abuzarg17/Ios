import Foundation

/**
 Headers and footers ("page furniture"), as the PDF renderer draws them. WebKit has no CSS
 page-margin boxes (@top-left and the like, which Android's Chromium prints), so instead of CSS
 the converter returns up to three slots (left, centre, right) per band, with PAGE and NUMPAGES
 left as placeholders the renderer fills in for each page.
 */
struct FurnitureSlot: Equatable {
    enum Piece: Equatable {
        case text(String)
        /// The page's number (Word's PAGE field).
        case page
        /// The number of pages (NUMPAGES, SECTIONPAGES).
        case pages
        case newline
    }

    struct Picture: Equatable {
        /// The picture's URL path ("/m/2.png"), a key of WordHtml.media.
        let url: String
        let widthPt: Double
        let heightPt: Double
    }

    struct Font: Equatable {
        /// The Word font name; nil for the system's sans-serif.
        var family: String?
        var sizePt: Double = 11
        var bold = false
        var italic = false
        /// "#rrggbb", or nil for black.
        var color: String?
    }

    var pieces: [Piece] = []
    var image: Picture?
    var font: Font?
    var hasText = false

    /// The text with the page numbers filled in.
    func text(page: Int, pages: Int) -> String {
        var s = ""
        for p in pieces {
            switch p {
            case .text(let t): s += t
            case .page: s += String(page)
            case .pages: s += String(pages)
            case .newline: s += "\n"
            }
        }
        return s
    }
}

/// One band (header or footer): slots by "left", "center" and "right".
typealias FurnitureBand = [String: FurnitureSlot]

struct PageFurniture: Equatable {
    var header: FurnitureBand = [:]
    var footer: FurnitureBand = [:]
    /// Word's "different first page": the first page's own header and footer.
    var titlePage = false
    var firstHeader: FurnitureBand = [:]
    var firstFooter: FurnitureBand = [:]
    /// Word's "different odd and even pages".
    var evenAndOdd = false
    var evenHeader: FurnitureBand = [:]
    var evenFooter: FurnitureBand = [:]

    /// The header and footer of the page at [index] (0 is the first page).
    func bands(page index: Int) -> (header: FurnitureBand, footer: FurnitureBand) {
        if titlePage && index == 0 { return (firstHeader, firstFooter) }
        if evenAndOdd && (index + 1) % 2 == 0 { return (evenHeader, evenFooter) }
        return (header, footer)
    }

    var isEmpty: Bool {
        [header, footer, firstHeader, firstFooter, evenHeader, evenFooter].allSatisfy { band in
            band.values.allSatisfy { !$0.hasText && $0.image == nil }
        }
    }
}

extension DocxHtml {

    func pageFurniture(_ sect: XmlElement?) -> PageFurniture {
        func ref(_ kind: String, _ type: String) -> String? {
            guard let id = sect?.kids("\(kind)Reference").first(where: { ($0.attr("type") ?? "default") == type })?.attr("id") else { return nil }
            return docRels[id]?.target
        }
        var f = PageFurniture()
        f.titlePage = sect?.flag("titlePg") == true
        f.evenAndOdd = settings?.flag("evenAndOddHeaders") == true
        f.header = marginSlots(ref("header", "default"))
        f.footer = marginSlots(ref("footer", "default"))
        if f.titlePage {
            f.firstHeader = marginSlots(ref("header", "first"))
            f.firstFooter = marginSlots(ref("footer", "first"))
        }
        if f.evenAndOdd {
            f.evenHeader = marginSlots(ref("header", "even"))
            f.evenFooter = marginSlots(ref("footer", "even"))
        }

        // "Page 1 of 3" where the document has no page number of its own.
        if options.pageNumbers && !hasOwnPageNumbers {
            func add(_ band: inout FurnitureBand) {
                guard let name = ["center", "right", "left"].first(where: { band[$0] == nil }) else { return }
                band[name] = FurnitureSlot(pieces: [.text("Page "), .page, .text(" of "), .pages], image: nil,
                                           font: FurnitureSlot.Font(family: nil, sizePt: 9, color: "#444444"), hasText: true)
            }
            add(&f.footer)
            if f.titlePage { add(&f.firstFooter) }
            if f.evenAndOdd { add(&f.evenFooter) }
        }
        return f
    }

    /**
     A header or footer part as up to three slots (left, centre, right). Tabs split a line the
     way Word's Header style does (centre stop, right stop); a one-row table's cells go left,
     centre, right.
     */
    func marginSlots(_ partPath: String?) -> FurnitureBand {
        guard let partPath, let root = pkg.xml(partPath) else { return [:] }
        let partRels = pkg.rels(partPath)
        var slots: FurnitureBand = [:]

        func paraInto(_ p: XmlElement, _ fixed: String?) {
            let res = resolve(p.kid("pPr"), Ctx(availPt: page.textWidth))
            var segs: [[FurnitureSlot.Piece]] = [[]]
            var image: FurnitureSlot.Picture?
            var any = false
            var stack: [Field] = []
            var firstRun: RunProps?

            func numbers(_ name: String) -> Bool {
                switch name {
                case "PAGE":
                    segs[segs.count - 1].append(.page)
                    any = true
                    hasOwnPageNumbers = true
                    return true
                case "NUMPAGES", "SECTIONPAGES":
                    segs[segs.count - 1].append(.pages)
                    any = true
                    return true
                default:
                    return false
                }
            }

            func walk(_ e: XmlElement) {
                for k in e.kids {
                    switch k.name {
                    case "r":
                        if firstRun == nil && k.kids("t").contains(where: { !$0.text.allSatisfy { $0.isWhitespace } }) {
                            let d = RunProps.of(k.kid("rPr"))
                            let layer = d.map { d in d.styleId.map { styles.character($0) }?.with(d) ?? d }
                            firstRun = res.styleRun.with(layer)
                        }
                        for c in k.kids {
                            switch c.name {
                            case "fldChar":
                                switch c.attr("fldCharType") {
                                case "begin":
                                    stack.append(Field())
                                case "separate":
                                    if let f = stack.last {
                                        f.result = true
                                        if numbers(DocxHtml.fieldName(f.instr)) { f.link = "skip" }
                                    }
                                case "end":
                                    if let f = stack.popLast(), !f.result { _ = numbers(DocxHtml.fieldName(f.instr)) }
                                default:
                                    break
                                }
                            case "instrText":
                                if let f = stack.last, !f.result { f.instr += c.text }
                            default:
                                if stack.contains(where: { !$0.result || $0.link == "skip" }) { continue }
                                switch c.name {
                                case "t":
                                    let t = c.text
                                    if !t.isEmpty {
                                        segs[segs.count - 1].append(.text(t))
                                        any = true
                                    }
                                case "tab", "ptab":
                                    segs.append([])
                                case "br", "cr":
                                    segs[segs.count - 1].append(.newline)
                                case "drawing", "pict":
                                    let blip = c.find("blip")?.attr("embed") ?? c.find("imagedata")?.attr("id")
                                    let ext = c.find("extent")
                                    let target = blip.flatMap { partRels[$0] }.flatMap { $0.external ? nil : $0.target }
                                    let url = target.flatMap { mediaUrl($0) }
                                    let shapeStyle = vmlStyle(c.find("shape")?.attr("style") ?? "")
                                    let w = WordMeasure.emu(ext?.num("cx")) ?? shapeStyle["width"]
                                    let h = WordMeasure.emu(ext?.num("cy")) ?? shapeStyle["height"]
                                    if let url, let w, let h, w > 0, h > 0, image == nil {
                                        image = FurnitureSlot.Picture(url: url, widthPt: w, heightPt: h)
                                    }
                                default:
                                    break
                                }
                            }
                        }
                    case "fldSimple":
                        if !numbers(DocxHtml.fieldName(k.attr("instr") ?? "")) { walk(k) }
                    case "hyperlink", "ins", "smartTag", "sdt", "sdtContent", "customXml", "AlternateContent", "Choice":
                        walk(k)
                    default:
                        break
                    }
                }
            }
            walk(p)

            let font = firstRun ?? res.styleRun
            var joined = ""
            for seg in segs { for piece in seg { if case .text(let t) = piece { joined += t } } }
            let slotFont = furnitureFont(font, joined)
            if !any && image == nil { return }
            let names: [String]
            if let fixed {
                names = [fixed]
            } else if segs.count == 1 {
                switch res.p.align {
                case "center": names = ["center"]
                case "right", "end": names = ["right"]
                default: names = ["left"]
                }
            } else if segs.count == 2 {
                // "A<tab>B": B goes where the first tab stop says (Word's Header style: centre).
                let stop = res.p.tabStops().first
                names = ["left", stop?.align == "center" ? "center" : "right"]
            } else {
                names = ["left", "center", "right"]
            }
            for (i, seg) in segs.enumerated() {
                let name = i < names.count ? names[i] : "right"
                var s = slots[name] ?? FurnitureSlot()
                if !seg.isEmpty {
                    if !s.pieces.isEmpty { s.pieces.append(.newline) }
                    s.pieces += seg
                    s.hasText = true
                    if s.font == nil { s.font = slotFont }
                }
                slots[name] = s
            }
            if let image {
                let name = segs.count == 1 && fixed == nil ? names[0] : (fixed ?? names[0])
                var s = slots[name] ?? FurnitureSlot()
                if s.image == nil { s.image = image }
                slots[name] = s
            }
        }

        currentRels = partRels
        defer { currentRels = nil }
        for k in root.kids {
            switch k.name {
            case "p":
                paraInto(k, nil)
            case "tbl":
                let trs = k.kids("tr")
                let cells = trs.first?.kids("tc") ?? []
                let names: [String]
                switch cells.count {
                case 1: names = ["center"]
                case 2: names = ["left", "right"]
                default: names = ["left", "center", "right"]
                }
                for tr in trs {
                    for (i, tc) in tr.kids("tc").enumerated() {
                        for p in tc.kids("p") { paraInto(p, i < names.count ? names[i] : "right") }
                    }
                }
            case "sdt":
                for p in k.kid("sdtContent")?.kids("p") ?? [] { paraInto(p, nil) }
            default:
                break
            }
        }
        return slots
    }

    func furnitureFont(_ rp: RunProps, _ text: String) -> FurnitureSlot.Font {
        let complex = isComplex(text)
        var f = FurnitureSlot.Font()
        f.family = fontName(rp, complex: complex)
        f.sizePt = (complex ? (rp.sizeCsPt ?? rp.sizePt) : rp.sizePt) ?? 11
        f.bold = (complex ? (rp.boldCs ?? rp.bold) : rp.bold) == true
        f.italic = (complex ? (rp.italicCs ?? rp.italic) : rp.italic) == true
        f.color = rp.color
        return f
    }
}
