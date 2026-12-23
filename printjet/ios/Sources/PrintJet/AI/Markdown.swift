import Foundation

/// The few Markdown shapes the AI writes, for the screen and for Word.
enum MarkBlock: Equatable {
    case line(MarkLine)
    /// [head]: the first row says what stands in the columns.
    case table(rows: [[[MarkRun]]], head: Bool)

    var words: String {
        switch self {
        case .line(let l): l.runs.words
        case .table(let rows, _): rows.flatMap { $0 }.map(\.words).joined()
        }
    }

    var isRightToLeft: Bool { words.isRightToLeft }
}

/// [level] 1 to 3 for a heading, 0 for a paragraph; [bullet] such as "•" or "2." for a list line.
struct MarkLine: Equatable {
    var runs: [MarkRun]
    var level = 0
    var bullet: String?
    var indent = 0
}

/// [code]: in letters of equal width, as what stands under each other there belongs together.
struct MarkRun: Equatable {
    var text: String
    var bold = false
    var italic = false
    var code = false
}

extension Array where Element == MarkRun {
    var words: String { map(\.text).joined() }
}

extension String {
    /// The first letter that has a direction decides, as in every text on the phone.
    var isRightToLeft: Bool {
        for u in unicodeScalars where u.properties.isAlphabetic {
            switch u.value {
            case 0x0590...0x08FF, 0xFB1D...0xFDFF, 0xFE70...0xFEFF, 0x10800...0x10FFF, 0x1E800...0x1EFFF: return true
            default: return false
            }
        }
        return false
    }
}

enum Markdown {
    private static func rule(_ pattern: String) -> NSRegularExpression { try! NSRegularExpression(pattern: pattern) }

    private static let heading = rule(#"^(#{1,6})\s+(.*)$"#)
    private static let item = rule(#"^(\s*)([-*+](?:\s+\[[ xX]\])?|\d+[.)])\s+(.*)$"#)
    /// "> said"; "> 5 kg" isn't a quote.
    private static let quote = rule(#"^\s*(>\s*)+(?=[^\s\d>=]|$)"#)
    private static let fence = rule(#"^`{3,}([^`]*)$"#)
    private static let divider = rule(#"^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$"#)
    private static let column = rule(#"(?<!\\)\|"#)

    /// Beside these a * or _ is no sign: 2*3*4, file_name_2, C:\_old_\a.
    private static let near = #"[\p{L}\p{N}*_/\\]"#

    /// What has a look of its own in a line: `code`, **bold**, *italic*, _italic_, [words](address), a break in a table.
    private static let shape = rule(
        "`+([^`]+)`+"
            + #"|(?<!\*)\*\*(?=\*?[^\s*])(.+?)(?<!\s)\*\*(?!\*)"#
            + "|(?<!\(near))" + #"\*(?![\s*])([^*]+(?:\*\*[^*]+\*\*[^*]*)*)(?<!\s)\*"# + "(?!\(near))"
            + "|(?<!\(near))" + #"_(?![\s_])([^_]+)(?<!\s)_"# + "(?!\(near))"
            + #"|\[([^\[\]]+)\]\(((?:https?://|mailto:|tel:)[^\s()]*(?:\([^\s()]*\)[^\s()]*)*)\)"#
            + "|<br ?/?>"
            // Here so that it stays as it is, whatever signs are in it.
            + #"|https?://\S+"#
    )

    /// The groups of the first match, the whole of it first; what isn't in it is "".
    private static func find(_ rule: NSRegularExpression, _ s: String) -> [String]? {
        let all = s as NSString
        return rule.firstMatch(in: s, range: NSRange(location: 0, length: all.length)).map { m in
            (0..<m.numberOfRanges).map { m.range(at: $0).location == NSNotFound ? "" : all.substring(with: m.range(at: $0)) }
        }
    }

    /// [quotes]: a > before a line makes it a quote. In the text of a paper it is only a sign.
    static func parse(_ text: String, quotes: Bool = true) -> [MarkBlock] { read(text, quotes).map(\.block) }

    /// The blocks, and for each whether something parts it from the one before: mostly an empty line.
    private static func read(_ text: String, _ quotes: Bool) -> [(block: MarkBlock, apart: Bool)] {
        var out: [(block: MarkBlock, apart: Bool)] = []
        var table: [[[MarkRun]]] = []
        var apart = false
        // After a line with ```, until the next one: what is named beside it, mostly nothing or a language.
        var fenced: String?
        func add(_ b: MarkBlock) {
            out.append((b, apart))
            apart = false
        }
        func endTable() {
            // Markdown can't leave the head out: a table without one begins with an empty row.
            let head = table.first?.contains { !$0.isEmpty } == true
            let rows = head ? table : Array(table.dropFirst())
            if !rows.isEmpty { add(.table(rows: rows, head: head)) }
            table = []
        }
        for raw in text.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") {
            // Between such lines everything stays as it is; but a whole answer can stand there too.
            let code = fenced != nil && fenced != "markdown" && fenced != "md"
            let quoted = quotes && !code ? find(quote, raw)?[0] ?? "" : ""
            var line = String(raw.dropFirst(quoted.count))
            while line.last?.isWhitespace == true { line.removeLast() }
            let t = line.trimmingCharacters(in: .whitespaces)
            if !code, t.hasPrefix("|"), t.count > 1 {
                if find(divider, t) == nil {
                    var cells = String(t.dropFirst())
                    if cells.hasSuffix("|"), !cells.hasSuffix("\\|") { cells.removeLast() }
                    table.append(split(cells).map { runs($0.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "\\|", with: "|")) })
                }
                continue
            }
            endTable()
            let ticks = find(fence, t)
            if let ticks { fenced = fenced == nil ? ticks[1].trimmingCharacters(in: .whitespaces).lowercased() : nil }
            if ticks != nil || t.isEmpty || !code && (t == "---" || t == "***") {
                apart = true
                continue
            }
            let deeper = quoted.filter { $0 == ">" }.count
            if code {
                add(.line(MarkLine(runs: [MarkRun(text: line, code: true)])))
            } else if let h = find(heading, t) {
                add(.line(MarkLine(runs: runs(h[2]), level: min(h[1].count, 3), indent: deeper)))
            } else if let i = find(item, line) {
                add(.line(MarkLine(runs: runs(i[3]), bullet: bullet(i[2]), indent: min(i[1].count / 2 + deeper, 4))))
            } else {
                add(.line(MarkLine(runs: runs(t), indent: deeper)))
            }
        }
        endTable()
        return out
    }

    private static func split(_ cells: String) -> [String] {
        let all = cells as NSString
        var out: [String] = [], at = 0
        for m in column.matches(in: cells, range: NSRange(location: 0, length: all.length)) {
            out.append(all.substring(with: NSRange(location: at, length: m.range.location - at)))
            at = m.range.location + m.range.length
        }
        return out + [all.substring(from: at)]
    }

    private static func bullet(_ sign: String) -> String {
        sign.first?.isNumber == true ? sign : sign.contains("[ ]") ? "☐" : sign.contains("[") ? "☑" : "•"
    }

    private static func runs(_ s: String, bold: Bool = false, italic: Bool = false) -> [MarkRun] {
        var out: [MarkRun] = [], at = 0
        let all = s as NSString
        func add(_ text: String) { if !text.isEmpty { out.append(MarkRun(text: text, bold: bold, italic: italic)) } }
        // Most lines of a long answer have no sign in them, and looking for the shapes takes a while.
        if s.contains(where: { "`*_[<".contains($0) }) {
            for m in shape.matches(in: s, range: NSRange(location: 0, length: all.length)) {
                func group(_ n: Int) -> String { m.range(at: n).location == NSNotFound ? "" : all.substring(with: m.range(at: n)) }
                let whole = all.substring(with: m.range)
                if whole.hasPrefix("http") { continue }
                add(all.substring(with: NSRange(location: at, length: m.range.location - at)))
                if !group(1).isEmpty {
                    out.append(MarkRun(text: group(1), bold: bold, italic: italic))
                } else if !group(2).isEmpty {
                    out += runs(group(2), bold: true, italic: italic)
                } else if !group(5).isEmpty {
                    out += runs(link(group(5), group(6)), bold: bold, italic: italic)
                } else if whole.hasPrefix("<") {
                    out.append(MarkRun(text: "\n"))
                } else {
                    out += runs(group(3) + group(4), bold: bold, italic: true)
                }
                at = m.range.location + m.range.length
            }
        }
        add(all.substring(from: at))
        return out
    }

    /// [words] and where they lead: they could name one address and open another.
    private static func link(_ words: String, _ address: String) -> String {
        var to = address
        for start in ["mailto:", "tel:"] where to.hasPrefix(start) { to = String(to.dropFirst(start.count)) }
        func short(_ s: String) -> String {
            var t = s.lowercased()
            if let r = t.range(of: "://") { t = String(t[r.upperBound...]) }
            if t.hasPrefix("www.") { t = String(t.dropFirst(4)) }
            return t.hasSuffix("/") ? String(t.dropLast()) : t
        }
        return short(words) == short(to) ? words : "\(words) (\(to))"
    }

    /// The text without Markdown signs, for Copy and Share: with its empty lines, and tabs between the cells of a table.
    static func plain(_ text: String) -> String {
        read(text, true).enumerated().map { n, found in
            let before = found.apart && n > 0 ? "\n" : ""
            switch found.block {
            case .line(let l): return before + String(repeating: "  ", count: l.indent) + (l.bullet.map { "\($0) " } ?? "") + l.runs.words
            case .table(let rows, _): return before + rows.map { $0.map { $0.words.replacingOccurrences(of: "\n", with: " ") }.joined(separator: "\t") }.joined(separator: "\n")
            }
        }.joined(separator: "\n")
    }

    // MARK: - Word

    /// [text] as a Word file.
    static func docx(_ text: String) -> Data {
        wordFile(parse(text).map { b in
            switch b {
            case .line(let l): paragraph(l)
            case .table(let rows, let head): wordTable(rows, head: head, rtl: b.isRightToLeft)
            }
        }.joined())
    }

    /// A Word file of these paragraphs and tables, written as in word/document.xml.
    static func wordFile(_ body: String) -> Data {
        let head = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
        let parts = [
            ("[Content_Types].xml", #"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"#),
            ("_rels/.rels", #"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"#),
            ("word/document.xml", #"<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>\#(body)<w:sectPr><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="709" w:footer="709" w:gutter="0"/></w:sectPr></w:body></w:document>"#)
        ]
        return DocxWriter.zip(parts.map { ($0.0, Data((head + $0.1).utf8)) })
    }

    private static func paragraph(_ l: MarkLine) -> String {
        let left = 360 * l.indent + (l.bullet != nil ? 360 : 0)
        let size = switch l.level { case 1: 32; case 2: 28; case 3: 24; default: 22 }
        let rtl = l.runs.words.isRightToLeft
        let bullet = l.bullet.map { wordRun(MarkRun(text: $0), size, rtl) + "<w:r><w:tab/></w:r>" } ?? ""
        let runs = l.runs.map { wordRun($0, size, rtl, bold: $0.bold || l.level > 0) }.joined()
        return "<w:p><w:pPr>\(rtl ? "<w:bidi/>" : "")<w:spacing w:before=\"\(l.level > 0 ? 200 : 0)\" w:after=\"100\"/><w:ind w:left=\"\(left)\"\(l.bullet != nil ? " w:hanging=\"360\"" : "")/></w:pPr>\(bullet)\(runs)</w:p>"
    }

    private static func wordTable(_ rows: [[[MarkRun]]], head: Bool, rtl: Bool) -> String {
        let columns = max(rows.map(\.count).max() ?? 1, 1)
        let edges = ["top", "left", "bottom", "right", "insideH", "insideV"].map { "<w:\($0) w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"999999\"/>" }.joined()
        let body = rows.enumerated().map { n, r in
            "<w:tr>" + (0..<columns).map { c in
                let cell = c < r.count ? r[c] : []
                let rtl = cell.words.isRightToLeft
                return "<w:tc><w:tcPr><w:tcW w:w=\"\(9600 / columns)\" w:type=\"dxa\"/></w:tcPr><w:p>\(rtl ? "<w:pPr><w:bidi/></w:pPr>" : "")"
                    + cell.map { wordRun($0, 20, rtl, bold: $0.bold || head && n == 0) }.joined() + "</w:p></w:tc>"
            }.joined() + "</w:tr>"
        }.joined()
        let grid = String(repeating: "<w:gridCol w:w=\"\(9600 / columns)\"/>", count: columns)
        return "<w:tbl><w:tblPr>\(rtl ? "<w:bidiVisual/>" : "")<w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>\(edges)</w:tblBorders></w:tblPr><w:tblGrid>\(grid)</w:tblGrid>\(body)</w:tbl><w:p/>"
    }

    /// Word takes the looks of Hindi, Arabic and the like from the second of each pair.
    private static func wordRun(_ r: MarkRun, _ size: Int, _ rtl: Bool, bold: Bool = false) -> String {
        let look = (r.code ? #"<w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/>"# : "") + (bold ? "<w:b/><w:bCs/>" : "") + (r.italic ? "<w:i/><w:iCs/>" : "")
            + "<w:sz w:val=\"\(size)\"/><w:szCs w:val=\"\(size)\"/>" + (rtl ? "<w:rtl/>" : "")
        return "<w:r><w:rPr>\(look)</w:rPr>" + r.text.components(separatedBy: "\n").map { "<w:t xml:space=\"preserve\">\(xml($0))</w:t>" }.joined(separator: "<w:br/>") + "</w:r>"
    }

    /// Escaped, and without the control characters that XML 1.0 can't hold.
    static func xml(_ s: String) -> String {
        String(String.UnicodeScalarView(s.unicodeScalars.filter { $0.value >= 32 && $0.value != 0xFFFE && $0.value != 0xFFFF || $0 == "\t" }))
            .replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;").replacingOccurrences(of: ">", with: "&gt;")
    }
}
