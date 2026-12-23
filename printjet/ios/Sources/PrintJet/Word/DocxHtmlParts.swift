import Foundation

// Pictures, drawn shapes, text boxes and tables: the parts of DocxHtml that aren't plain text.
extension DocxHtml {

    // MARK: - pictures

    func mediaUrl(_ part: String) -> String? {
        if let u = mediaByPart[part] { return u }
        let file = part.split(separator: "/").last.map(String.init) ?? part
        let ext: String
        if let dot = file.lastIndex(of: ".") { ext = file[file.index(after: dot)...].lowercased() } else { ext = "" }
        if ["emf", "wmf", "tif", "tiff", "wdp", "jxr", "pict"].contains(ext) { return nil }
        if !pkg.has(part) { return nil }
        // The extension goes into a URL and an attribute: only letters and digits.
        let safeExt = String(ext.unicodeScalars.filter { ($0.value >= 0x30 && $0.value <= 0x39) || ($0.value >= 0x61 && $0.value <= 0x7A) }.map(Character.init))
        let url = "/m/\(media.count + 1).\(safeExt.isEmpty ? "bin" : safeExt)"
        media[url] = part
        mediaByPart[part] = url
        return url
    }

    func drawing(_ d: XmlElement, _ ctx: Ctx, _ out: inout String) {
        guard let holder = d.kids.first(where: { $0.name == "inline" || $0.name == "anchor" }) else { return }
        let anchored = holder.name == "anchor"
        let ext = holder.kid("extent")
        guard var w = WordMeasure.emu(ext?.num("cx")), var h = WordMeasure.emu(ext?.num("cy")) else { return }
        if w <= 0 || h <= 0 { return }
        guard let data = holder.find("graphicData") else { return }
        let uri = data.attr("uri") ?? ""

        // Where an anchored picture sits relative to the text around it.
        var style = ""
        // A drawn shape floating free of the text (wrapNone): placed against its paragraph.
        var at: (Double, Double)?
        var behindText = false
        if anchored {
            let wrap = holder.kids.first(where: { $0.name.hasPrefix("wrap") })?.name ?? "wrapNone"
            let behind = holder.attr("behindDoc") == "1" || holder.attr("behindDoc") == "true"
            behindText = behind
            let posH = holder.kid("positionH")
            let alignH = posH?.kv("align") ?? posH?.kid("align")?.text
            let offset = WordMeasure.emu(posH?.kid("posOffset").flatMap { Double($0.text.trimmingCharacters(in: .whitespacesAndNewlines)) }) ?? 0
            // A big picture behind the text is a page background or watermark: it can't follow
            // the text from page to page, so it is left out.
            if wrap == "wrapNone" && behind && (w > page.textWidth * 0.6 || h > page.heightPt * 0.4) {
                addNote("A background picture behind the text was left out.")
                return
            }
            if wrap == "wrapNone" {
                let posV = holder.kid("positionV")
                let x = offset - (posH?.attr("relativeFrom") == "page" ? page.left : 0)
                let rel = posV?.attr("relativeFrom")
                let y = rel == "paragraph" || rel == "line"
                    ? (WordMeasure.emu(posV?.kid("posOffset").flatMap { Double($0.text.trimmingCharacters(in: .whitespacesAndNewlines)) }) ?? 0)
                    : 0
                at = (x, y)
            }
            let distL = WordMeasure.emu(holder.num("distL")) ?? 9
            let distR = WordMeasure.emu(holder.num("distR")) ?? 9
            let right = alignH == "right" || alignH == "outside" || (alignH == nil && offset + w / 2 > ctx.availPt / 2)
            switch wrap {
            case "wrapSquare", "wrapTight", "wrapThrough":
                style = right ? "float:right;margin:2pt 0 2pt \(fmt(distL))pt;" : "float:left;margin:2pt \(fmt(distR))pt 2pt 0;"
            case "wrapTopAndBottom":
                switch alignH {
                case "center": style = "display:block;margin:4pt auto;"
                case "right": style = "display:block;margin:4pt 0 4pt auto;"
                default:
                    let x = min(max(offset, 0), max(ctx.availPt - w, 0))
                    style = "display:block;margin:4pt 0 4pt \(fmt(x))pt;"
                }
            default:
                style = ""
            }
        }
        // Wider than the column: scaled down to fit, keeping its shape.
        if options.tidy && w > ctx.availPt && ctx.availPt > 0 {
            h *= ctx.availPt / w
            w = ctx.availPt
        }
        if uri.hasSuffix("/picture") {
            picture(data, w, h, style, &out)
        } else if uri.hasSuffix("wordprocessingShape") {
            shape(data, w, h, style, ctx, &out, at: at, behind: behindText)
        } else if uri.hasSuffix("wordprocessingGroup") || uri.hasSuffix("wordprocessingCanvas") {
            // A group: its pictures and text boxes one after another.
            out += "<span class=\"pic\" style=\"display:inline-block;max-width:100%;\(style)\">"
            for pic in data.findAll("pic") { picture(pic, nil, nil, "", &out) }
            for sp in data.findAll("wsp") {
                if let c = sp.find("txbxContent") { textBox(c, nil, "", ctx, &out, shape: sp) }
            }
            out += "</span>"
        } else if uri.contains("chart") {
            charts += 1
        } else if data.find("blip") != nil {
            picture(data, w, h, style, &out)
        }
    }

    /// A picture (pic:pic) at w × h points; nil sizes use the picture's own xfrm extent.
    func picture(_ container: XmlElement, _ w0: Double?, _ h0: Double?, _ style: String, _ out: inout String) {
        guard let blip = container.find("blip"), let id = blip.attr("embed") else { return }
        guard let w = w0 ?? WordMeasure.emu(container.find("ext")?.num("cx")),
              let h = h0 ?? WordMeasure.emu(container.find("ext")?.num("cy")) else { return }
        guard let rel = rels()[id], !rel.external else { return }
        guard let url = mediaUrl(rel.target) else {
            unsupportedPictures += 1
            out += "<span class=\"pic\" style=\"display:inline-block;width:\(fmt(w))pt;height:\(fmt(h))pt;\(style)\"></span>"
            return
        }
        let crop = container.find("srcRect")
        let l = (crop?.num("l") ?? 0) / 100000
        let t = (crop?.num("t") ?? 0) / 100000
        let r = (crop?.num("r") ?? 0) / 100000
        let b = (crop?.num("b") ?? 0) / 100000
        if l + r > 0.001 || t + b > 0.001 {
            // A crop: the whole picture, larger, seen through a window of the shown size.
            let fw = w / max(1 - l - r, 0.01)
            let fh = h / max(1 - t - b, 0.01)
            out += "<span class=\"pic\" style=\"display:inline-block;overflow:hidden;width:\(fmt(w))pt;height:\(fmt(h))pt;\(style)\">"
            out += "<img src=\"\(DocxHtml.origin)\(url)\" style=\"width:\(fmt(fw))pt;height:\(fmt(fh))pt;max-width:none;margin:-\(fmt(fh * t))pt 0 0 -\(fmt(fw * l))pt\">"
            out += "</span>"
        } else {
            out += "<img src=\"\(DocxHtml.origin)\(url)\" style=\"width:\(fmt(w))pt;height:\(fmt(h))pt;\(style)\">"
        }
    }

    /// A drawn shape: printed only when it holds text (a text box), or as a line or box.
    func shape(_ data: XmlElement, _ w: Double, _ h: Double, _ style: String, _ ctx: Ctx, _ out: inout String,
               at: (Double, Double)? = nil, behind: Bool = false) {
        let wsp = data.kid("wsp") ?? data
        guard let content = wsp.find("txbxContent") else {
            if data.find("blip") != nil {
                picture(data, w, h, style, &out)
                return
            }
            let spPr = wsp.kid("spPr")
            let geom = spPr?.kid("prstGeom")?.attr("prst") ?? "rect"
            let ln = spPr?.kid("ln")
            let lineColor = ln?.kid("solidFill").flatMap(drawingColor) ?? wsp.kid("style")?.kid("lnRef").flatMap(drawingColor)
            let stroke: String? = ln?.kid("noFill") != nil ? nil : (lineColor ?? (ln != nil ? "#000" : nil))
            let fill: String? = spPr?.kid("noFill") != nil ? nil : spPr?.kid("solidFill").flatMap(drawingColor)
            let weight = WordMeasure.emu(ln?.num("w")) ?? 0.75
            let line = geom.lowercased().contains("line") || geom.contains("Connector") || h <= 1.5 || w <= 1.5
            if let at {
                drawn(line: line, w: w, h: h, stroke: stroke, weight: weight, fill: line ? nil : fill, round: geom == "ellipse", at: at, behind: behind, &out)
                return
            }
            out += "<span style=\"display:inline-block;\(style)\">"
            drawn(line: line, w: w, h: h, stroke: stroke, weight: weight, fill: line ? nil : fill, round: geom == "ellipse", at: nil, behind: false, &out)
            out += "</span>"
            return
        }
        textBox(content, w, style, ctx, &out, shape: wsp)
    }

    private static let colorName = WordRegex("^[a-z]{3,20}$")

    /// An sRGB colour in DrawingML (a:srgbClr); theme colours aren't resolved and read as nil.
    func drawingColor(_ e: XmlElement) -> String? {
        if let c = e.kid("srgbClr")?.attr("val").flatMap(wordColor) { return c }
        guard let p = e.kid("prstClr")?.attr("val")?.lowercased(), DocxHtml.colorName.matches(p) else { return nil }
        return p
    }

    private static let openHeading = WordRegex("<h([1-6])")
    private static let closeHeading = WordRegex("</h[1-6]>")

    func textBox(_ content: XmlElement, _ w: Double?, _ style: String, _ ctx: Ctx, _ out: inout String, shape: XmlElement? = nil) {
        let line = shape?.find("ln")
        let noLine = line?.kid("noFill") != nil
        let lineColor = line?.find("srgbClr")?.attr("val").flatMap(wordColor)
        let fill = shape?.find("spPr")?.kid("solidFill")?.find("srgbClr")?.attr("val").flatMap(wordColor)
        var border = ""
        if let line, !noLine {
            border = "border:\(fmt(max(WordMeasure.emu(line.num("w")) ?? 0.75, 0.25)))pt solid \(lineColor ?? "#000");"
        }
        let width = w.map { "width:\(fmt(min($0, ctx.availPt)))pt;" } ?? ""
        let bg = fill.map { "background-color:\($0);" } ?? ""
        out += "<span class=\"tb\" style=\"display:inline-block;vertical-align:top;box-sizing:border-box;padding:3.6pt 7.2pt;\(width)\(border)\(bg)\(style)\">"
        var inner = ""
        serialize(blocks(content, Ctx(availPt: min(w ?? ctx.availPt, ctx.availPt) - 14.4)), &inner)
        // Blocks inside an inline box: kept as blocks with display:block spans.
        var s = inner.replacingOccurrences(of: "<p", with: "<span class=\"bp\"").replacingOccurrences(of: "</p>", with: "</span>")
        s = DocxHtml.openHeading.replace(s, with: "<span class=\"bp\"")
        s = DocxHtml.closeHeading.replace(s, with: "</span>")
        s = s.replacingOccurrences(of: "<div", with: "<span class=\"bp\"").replacingOccurrences(of: "</div>", with: "</span>")
        out += s
        out += "</span>"
    }

    /// Older VML pictures, text boxes and drawn lines and boxes (w:pict, w:object).
    func vml(_ k: XmlElement, _ ctx: Ctx, _ out: inout String) {
        guard let shape = k.find("shape") ?? k.find("rect") ?? k.find("roundrect") ?? k.find("line") ?? k.find("oval") else { return }
        let raw = vmlProps(shape.attr("style") ?? "")
        let st = vmlStyle(shape.attr("style") ?? "")
        var w = st["width"]
        var h = st["height"]
        if let tb = shape.find("textbox")?.find("txbxContent") {
            textBox(tb, w, "", ctx, &out)
            return
        }
        guard let img = shape.find("imagedata") else {
            vmlDrawn(shape, raw, st, &out)
            return
        }
        guard let id = img.attr("id"), let rel = rels()[id] else { return }
        guard var ww = w, var hh = h else { return }
        if options.tidy && ww > ctx.availPt {
            hh *= ctx.availPt / ww
            ww = ctx.availPt
        }
        w = ww
        h = hh
        if rel.external { return }
        if let url = mediaUrl(rel.target) {
            out += "<img src=\"\(DocxHtml.origin)\(url)\" style=\"width:\(fmt(ww))pt;height:\(fmt(hh))pt\">"
        } else {
            unsupportedPictures += 1
            out += "<span class=\"pic\" style=\"display:inline-block;width:\(fmt(ww))pt;height:\(fmt(hh))pt\"></span>"
        }
    }

    func vmlProps(_ s: String) -> [String: String] {
        var m: [String: String] = [:]
        for kv in s.split(separator: ";", omittingEmptySubsequences: false) {
            let parts = kv.split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false)
            let name = parts[0].trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if name.isEmpty { continue }
            m[name] = parts.count > 1 ? parts[1].trimmingCharacters(in: .whitespacesAndNewlines) : ""
        }
        return m
    }

    func vmlPt(_ v: String?) -> Double? {
        guard let v else { return nil }
        if let tw = WordMeasure.parse(v) {
            // A plain number in VML is in pixels; a measure comes back in twips.
            return Double(v.trimmingCharacters(in: .whitespacesAndNewlines)) != nil ? tw * 0.75 : tw / 20
        }
        var t = v
        if t.hasSuffix("px") { t.removeLast(2) }
        if let n = Double(t), n.isFinite { return n * 0.75 }
        return nil
    }

    func vmlStyle(_ s: String) -> [String: Double] {
        var m: [String: Double] = [:]
        for (name, v) in vmlProps(s) where ["width", "height", "left", "top", "margin-left", "margin-top"].contains(name) {
            if let pt = vmlPt(v) { m[name] = pt }
        }
        return m
    }

    /// A VML line, rectangle or oval with no text or picture: rules under headings, coloured bars.
    func vmlDrawn(_ shape: XmlElement, _ raw: [String: String], _ st: [String: Double], _ out: inout String) {
        func on(_ v: String?) -> Bool { v == nil || !["f", "false", "0", "off"].contains(v!.lowercased()) }
        func vmlColor(_ v: String?, _ fallback: String?) -> String? {
            guard let v else { return fallback }
            let c = (v.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: " ", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? "").lowercased()
            if c.hasPrefix("#") && (c.count == 7 || c.count == 4) && c.dropFirst().allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) }) { return c }
            if DocxHtml.colorName.matches(c) { return c }
            return fallback
        }
        var w: Double
        var h: Double
        var x = st["margin-left"] ?? st["left"] ?? 0
        var y = st["margin-top"] ?? st["top"] ?? 0
        if shape.name == "line" {
            let from = (shape.attr("from") ?? "").split(separator: ",", omittingEmptySubsequences: false).map { vmlPt($0.trimmingCharacters(in: .whitespaces)) ?? 0 }
            let to = (shape.attr("to") ?? "").split(separator: ",", omittingEmptySubsequences: false).map { vmlPt($0.trimmingCharacters(in: .whitespaces)) ?? 0 }
            if from.count < 2 || to.count < 2 { return }
            x = min(from[0], to[0])
            y = min(from[1], to[1])
            w = abs(to[0] - from[0])
            h = abs(to[1] - from[1])
        } else {
            guard let sw = st["width"], let sh = st["height"] else { return }
            w = sw
            h = sh
        }
        let stroke = on(shape.attr("stroked")) ? vmlColor(shape.attr("strokecolor") ?? shape.kid("stroke")?.attr("color"), "#000") : nil
        let weight = vmlPt(shape.attr("strokeweight")) ?? 0.75
        let fill = shape.name != "line" && on(shape.attr("filled")) ? vmlColor(shape.attr("fillcolor") ?? shape.kid("fill")?.attr("color"), "#fff") : nil
        let absolute = raw["position"] == "absolute"
        // Placed against the page: measured from the text column instead.
        if absolute && raw["mso-position-horizontal-relative"] == "page" { x -= page.left }
        let behind = (raw["z-index"].flatMap { Int($0) } ?? 0) < 0
        drawn(line: shape.name == "line" || h <= 1.5 || w <= 1.5, w: w, h: h, stroke: stroke, weight: weight, fill: fill,
              round: shape.name == "oval", at: absolute ? (x, y) : nil, behind: behind, &out)
    }

    /**
     A drawn line or box. [at] places it against the paragraph it's anchored in (left from the
     text column, top from the paragraph's first line); without it, it sits in the text.
     */
    func drawn(line: Bool, w: Double, h: Double, stroke: String?, weight: Double, fill: String?, round: Bool,
               at: (Double, Double)?, behind: Bool, _ out: inout String) {
        if stroke == nil && fill == nil { return }
        var css = "box-sizing:border-box;"
        if line {
            guard let stroke else { return }
            if w >= h {
                css += "width:\(fmt(min(w, page.widthPt)))pt;height:0;border-top:\(fmt(max(weight, 0.25)))pt solid \(stroke);"
            } else {
                css += "width:0;height:\(fmt(min(h, page.heightPt)))pt;border-left:\(fmt(max(weight, 0.25)))pt solid \(stroke);"
            }
        } else {
            css += "width:\(fmt(min(w, page.widthPt)))pt;height:\(fmt(min(h, page.heightPt)))pt;"
            if let fill { css += "background:\(fill);" }
            if let stroke { css += "border:\(fmt(max(weight, 0.25)))pt solid \(stroke);" }
            if round { css += "border-radius:50%;" }
        }
        if let (x, y) = at {
            out += "<span style=\"position:relative;display:inline-block;width:0;height:0;vertical-align:top\">"
            out += "<span class=\"pic\" style=\"position:absolute;left:\(fmt(x))pt;top:\(fmt(y))pt;\(behind ? "z-index:-1;" : "")\(css)\"></span></span>"
        } else {
            out += "<span class=\"pic\" style=\"display:inline-block;vertical-align:middle;\(css)\"></span>"
        }
    }

    // MARK: - tables

    /// w:gridSpan, w:gridBefore, w:gridAfter: Word allows 63 columns, so larger values are cut there.
    static func gridCount(_ v: String?) -> Int {
        guard let v, let n = Int(v) else { return 0 }
        return min(max(n, 0), 64)
    }

    struct Cell {
        let tc: XmlElement
        let col: Int
        let span: Int
        let vMerge: String?
    }

    func table(_ tbl: XmlElement, _ ctx: Ctx) -> String {
        let tblPr = tbl.kid("tblPr")
        let ts = styles.table(tblPr?.kv("tblStyle"))
        let look = tblPr?.kid("tblLook")
        func lookFlag(_ name: String, _ bit: Int, _ fallback: Bool) -> Bool {
            if let a = look?.attr(name) { return a == "1" || a == "true" || a == "on" }
            if let v = look?.v().flatMap({ Int($0, radix: 16) }) { return v & bit != 0 }
            return fallback
        }
        let firstRowOn = lookFlag("firstRow", 0x0020, true)
        let lastRowOn = lookFlag("lastRow", 0x0040, false)
        let firstColOn = lookFlag("firstColumn", 0x0080, true)
        let lastColOn = lookFlag("lastColumn", 0x0100, false)
        let hBand = !lookFlag("noHBand", 0x0200, false)
        let vBand = !lookFlag("noVBand", 0x0400, true)

        let tblBorders = (ts.props.borders ?? Ordered()).merged(tblPr?.kid("tblBorders").map(bordersOf) ?? Ordered())
        var defMargins = Ordered<Double>([("left", 5.4), ("right", 5.4), ("top", 0), ("bottom", 0)])
        defMargins = defMargins.merged(ts.props.cellMargins ?? Ordered()).merged(tblPr?.kid("tblCellMar").map(marginsOf) ?? Ordered())

        // Column grid.
        var grid = tbl.kid("tblGrid")?.kids("gridCol").map { WordMeasure.twips($0.num("w")) ?? 0 } ?? []
        var rows: [XmlElement] = []
        for r in tbl.kids {
            switch r.name {
            case "tr": rows.append(r)
            case "sdt": rows += r.kid("sdtContent")?.kids("tr") ?? []
            case "customXml": rows += r.kids("tr")
            default: break
            }
        }
        if rows.isEmpty { return "" }
        let cellsByRow: [[Cell]] = rows.map { tr in
            let trPr = tr.kid("trPr")
            var col = DocxHtml.gridCount(trPr?.kv("gridBefore"))
            var cells: [Cell] = []
            var tcs: [XmlElement] = []
            for c in tr.kids {
                switch c.name {
                case "sdt": tcs += c.kid("sdtContent")?.kids("tc") ?? []
                case "tc": tcs.append(c)
                case "customXml": tcs += c.kids("tc")
                default: break
                }
            }
            for tc in tcs {
                let tcPr = tc.kid("tcPr")
                let span = max(DocxHtml.gridCount(tcPr?.kv("gridSpan")), 1)
                let vm = tcPr?.kid("vMerge").map { $0.v() ?? "continue" }
                // Old files merge across with w:hMerge.
                let hm = tcPr?.kid("hMerge").map { $0.v() ?? "continue" }
                if hm == "continue", let last = cells.popLast() {
                    cells.append(Cell(tc: last.tc, col: last.col, span: last.span + span, vMerge: last.vMerge))
                } else {
                    cells.append(Cell(tc: tc, col: col, span: span, vMerge: vm))
                }
                col += span
            }
            return cells
        }
        let columns = max(grid.count, cellsByRow.map { r in r.last.map { $0.col + $0.span } ?? 0 }.max() ?? 0)
        if grid.count < columns || grid.allSatisfy({ $0 <= 0 }) {
            // No usable grid: share the width out by the first row's cell widths, or evenly.
            let even = ctx.availPt / Double(max(columns, 1))
            grid = (0..<columns).map { i in i < grid.count && grid[i] > 0 ? grid[i] : even }
        }
        let tblW = tblPr?.kid("tblW")
        let wType = tblW?.attr("type")
        let gridSum = grid.reduce(0, +)
        var width: Double
        switch wType {
        case "pct":
            var v = tblW?.num("w") ?? 5000
            if tblW?.attr("w")?.hasSuffix("%") != true { v /= 50 }
            width = v / 100 * ctx.availPt
        case "dxa":
            if let t = WordMeasure.twips(tblW?.num("w")), t > 0 { width = t } else { width = gridSum }
        default:
            width = gridSum
        }
        if !(width > 0) { width = ctx.availPt }
        let colW = grid.map { $0 * width / max(gridSum, 0.01) }
        let jc = tblPr?.kv("jc")
        // Before Word 2013 the indent was measured to the first cell's text, so the table's edge
        // sits one cell margin left of it (and of the page margin when there's no indent).
        let shift = compatMode < 15 && !["center", "right", "end"].contains(jc ?? "") ? (defMargins["left"] ?? 0) : 0
        let indent = (WordMeasure.twips(tblPr?.kid("tblInd")?.num("w")) ?? 0) - shift

        // Fit: a table wider than the column is scaled down as a whole (text included), so it
        // keeps its layout and doesn't run off the paper.
        var zoom = 1.0
        let needed = width + max(indent, 0)
        if options.tidy && needed > ctx.availPt + 1 { zoom = max(ctx.availPt / needed, 0.5) }
        let effWidth = needed * zoom > ctx.availPt + 1 ? ctx.availPt / zoom - max(indent, 0) : width
        let colScale = effWidth / width

        // vMerge: how many rows each restarting cell spans, and the cells it covers.
        var rowspans: [Int: [Int: Int]] = [:]
        var coveredCells = Set<Int>()
        for (ri, cells) in cellsByRow.enumerated() {
            for c in cells where c.vMerge == "restart" {
                var n = 1
                while ri + n < cellsByRow.count && cellsByRow[ri + n].contains(where: { $0.col == c.col && $0.vMerge == "continue" }) {
                    coveredCells.insert((ri + n) << 32 | c.col)
                    n += 1
                }
                rowspans[ri, default: [:]][c.col] = n
            }
        }
        func covered(_ ri: Int, _ col: Int) -> Bool { coveredCells.contains(ri << 32 | col) }

        // Heading rows: those marked to repeat, or (tidy) a long table's first row that looks like one.
        var headRows = rows.prefix { $0.kid("trPr")?.flag("tblHeader") == true }.count
        if headRows == 0 && options.tidy && rows.count >= 8 && looksLikeHeading(rows[0], rows[1]) { headRows = 1 }

        var sb = ""
        var tableCss = "table-layout:fixed;border-collapse:collapse;width:\(fmt(effWidth))pt;"
        switch jc {
        case "center": tableCss += "margin-left:auto;margin-right:auto;"
        case "right", "end": tableCss += "margin-left:auto;"
        default: if indent != 0 { tableCss += "margin-left:\(fmt(indent))pt;" }
        }
        if let s = tblPr?.kid("shd").flatMap(shadingColor) { tableCss += "background-color:\(s);" }
        if zoom < 1 { sb += "<div class=\"fit\" data-z=\"\(fmt(zoom))\" style=\"zoom:\(fmt(zoom))\">" }
        if tblPr?.flag("bidiVisual") == true { tableCss += "direction:rtl;" }
        sb += "<table style=\"\(tableCss)\"><colgroup>"
        for cw in colW { sb += "<col style=\"width:\(fmt(cw * colScale))pt\">" }
        sb += "</colgroup>"

        let bandRows = max(ts.props.bandRows ?? 1, 1)
        let bandCols = max(ts.props.bandCols ?? 1, 1)
        for (ri, tr) in rows.enumerated() {
            if ri == 0 && headRows > 0 { sb += "<thead>" }
            if ri == headRows { sb += "<tbody>" }
            let trPr = tr.kid("trPr")
            var rowCss = ""
            if options.tidy || trPr?.flag("cantSplit") == true { rowCss += "break-inside:avoid;" }
            if let th = trPr?.kid("trHeight"), let v = WordMeasure.twips(th.num("val")), v > 0 { rowCss += "height:\(fmt(v))pt;" }
            sb += "<tr"
            if !rowCss.isEmpty { sb += " style=\"\(rowCss)\"" }
            sb += ">"
            let cells = cellsByRow[ri]
            let before = DocxHtml.gridCount(trPr?.kv("gridBefore"))
            if before > 0 { sb += "<td colspan=\"\(before)\" style=\"border:none\"></td>" }
            let isFirstRow = ri < max(headRows, 1) && firstRowOn
            let isLastRow = ri == rows.count - 1 && lastRowOn
            for c in cells {
                if c.vMerge == "continue" && covered(ri, c.col) { continue }
                let tcPr = c.tc.kid("tcPr")
                // Conditional formatting from the table style, in Word's order of precedence.
                var parts: [TableStylePart] = []
                let bodyRow = ri - (firstRowOn ? 1 : 0)
                let lastCol = c.col + c.span == columns
                if vBand && !(firstColOn && c.col == 0) && !(lastColOn && lastCol) {
                    let bc = c.col - (firstColOn ? 1 : 0)
                    if let p = ts.parts[(bc / bandCols) % 2 == 0 ? "band1Vert" : "band2Vert"] { parts.append(p) }
                }
                if hBand && !isFirstRow && !isLastRow && bodyRow >= 0,
                   let p = ts.parts[(bodyRow / bandRows) % 2 == 0 ? "band1Horz" : "band2Horz"] { parts.append(p) }
                if firstColOn && c.col == 0, let p = ts.parts["firstCol"] { parts.append(p) }
                if lastColOn && lastCol, let p = ts.parts["lastCol"] { parts.append(p) }
                if isFirstRow, let p = ts.parts["firstRow"] { parts.append(p) }
                if isLastRow, let p = ts.parts["lastRow"] { parts.append(p) }
                if isFirstRow && firstColOn && c.col == 0, let p = ts.parts["nwCell"] { parts.append(p) }
                if isFirstRow && lastColOn && lastCol, let p = ts.parts["neCell"] { parts.append(p) }
                if isLastRow && firstColOn && c.col == 0, let p = ts.parts["swCell"] { parts.append(p) }
                if isLastRow && lastColOn && lastCol, let p = ts.parts["seCell"] { parts.append(p) }

                var cellPara = ts.para
                var cellRun = ts.run
                var shade = ts.props.cellShading
                var condBorders = Ordered<Border>()
                var tableBorders = tblBorders
                for pt in parts {
                    cellPara = cellPara.with(pt.para)
                    cellRun = cellRun.with(pt.run)
                    if let s = pt.cellShading { shade = s }
                    if let cb = pt.cellBorders { condBorders = condBorders.merged(cb) }
                    if let tb = pt.tableBorders { tableBorders = tableBorders.merged(tb) }
                }
                if let s = tcPr?.kid("shd").flatMap(shadingColor) { shade = s }
                let own = tcPr?.kid("tcBorders").map(bordersOf) ?? Ordered()
                let rs = rowspans[ri]?[c.col] ?? 1
                let top = own["top"] ?? condBorders["top"] ?? (ri == 0 ? tableBorders["top"] : tableBorders["insideH"])
                let bottom = own["bottom"] ?? condBorders["bottom"] ?? (ri + rs - 1 == rows.count - 1 ? tableBorders["bottom"] : tableBorders["insideH"])
                let left = own["left"] ?? condBorders["left"] ?? (c.col == 0 ? tableBorders["left"] : tableBorders["insideV"])
                let right = own["right"] ?? condBorders["right"] ?? (c.col + c.span >= columns ? tableBorders["right"] : tableBorders["insideV"])
                let margins = defMargins.merged(tcPr?.kid("tcMar").map(marginsOf) ?? Ordered())
                let mTop = margins["top"] ?? 0
                let mRight = margins["right"] ?? 5.4
                let mBottom = margins["bottom"] ?? 0
                let mLeft = margins["left"] ?? 5.4
                var css = "padding:\(fmt(mTop))pt \(fmt(mRight))pt \(fmt(mBottom))pt \(fmt(mLeft))pt;"
                css += "border-top:\(top?.css() ?? "none");border-bottom:\(bottom?.css() ?? "none");"
                css += "border-left:\(left?.css() ?? "none");border-right:\(right?.css() ?? "none");"
                if let shade { css += "background-color:\(shade);" }
                switch tcPr?.kv("vAlign") {
                case "center": css += "vertical-align:middle;"
                case "bottom": css += "vertical-align:bottom;"
                default: css += "vertical-align:top;"
                }
                if tcPr?.flag("noWrap") == true { css += "white-space:nowrap;" }
                var cw = 0.0
                if c.col < colW.count {
                    for i in c.col..<min(c.col + c.span, colW.count) { cw += colW[i] }
                }
                cw *= colScale
                let inner = max(cw - mLeft - mRight, 12)
                let tag = ri < headRows ? "th" : "td"
                sb += "<" + tag
                if c.span > 1 { sb += " colspan=\"\(c.span)\"" }
                if rs > 1 { sb += " rowspan=\"\(rs)\"" }
                sb += " style=\"\(css)\">"
                serialize(blocks(c.tc, Ctx(availPt: inner, tablePara: cellPara, tableRun: cellRun)), &sb)
                sb += "</" + tag + ">"
            }
            let after = DocxHtml.gridCount(trPr?.kv("gridAfter"))
            if after > 0 { sb += "<td colspan=\"\(after)\" style=\"border:none\"></td>" }
            sb += "</tr>"
            if ri == headRows - 1 { sb += "</thead>" }
        }
        if rows.count > headRows { sb += "</tbody>" }
        sb += "</table>"
        if zoom < 1 { sb += "</div>" }
        return sb
    }

    private static let figure = WordRegex("^[\\p{Sc}+-]?[0-9.,/:%-]+\\p{Sc}?$")

    /// A first row that is all bold, or shaded unlike the row under it: a heading row.
    func looksLikeHeading(_ first: XmlElement, _ second: XmlElement) -> Bool {
        func shade(_ tr: XmlElement) -> [String?] { tr.kids("tc").map { $0.kid("tcPr")?.kid("shd").flatMap(shadingColor) } }
        let s1 = shade(first)
        if !s1.isEmpty && s1.allSatisfy({ $0 != nil && $0 != "#ffffff" }) && s1 != shade(second) { return true }
        let runs = first.findAll("r").filter { r in r.kids("t").contains { !$0.text.allSatisfy { $0.isWhitespace } } }
        if !runs.isEmpty && runs.allSatisfy({ $0.kid("rPr")?.flag("b") == true }) { return true }
        // Plain labels over figures: "No. | Name | Amount" above "1 | Asha | 120.00".
        let t1 = first.kids("tc").map { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) }
        let t2 = second.kids("tc").map { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) }
        return t1.count == t2.count && t1.count >= 2
            && t1.allSatisfy { !$0.isEmpty && $0.utf16.count <= 40 && !DocxHtml.figure.matchesWhole($0) }
            && t2.contains { DocxHtml.figure.matchesWhole($0) }
    }
}
