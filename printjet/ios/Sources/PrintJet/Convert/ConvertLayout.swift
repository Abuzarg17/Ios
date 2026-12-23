import Foundation

/**
 A word on a page, or a whole line where only lines are known (a photo that was read). Places are in
 points from the top left; [middle] is the height of the middle of its small letters.
 */
struct ConvertWord: Equatable {
    var text: String
    var left: Double
    var right: Double
    var middle: Double
    var size: Double
    var bold = false
}

/// The words of one page. [exact]: their sizes are those of a font, not the heights of boxes in a photo.
struct ConvertWords: Equatable {
    var words: [ConvertWord]
    var exact: Bool
}

/// Words with no wide gap between them: a line, or a cell of a table. In the order they are read.
struct ConvertPiece {
    let words: [ConvertWord]
    let left: Double
    let right: Double
    /// How many letters.
    let count: Int

    init(_ words: [ConvertWord]) {
        self.words = words
        count = words.reduce(words.count - 1) { $0 + $1.text.count }
        left = words.map(\.left).min() ?? 0
        right = words.map(\.right).max() ?? 0
    }

    var text: String { words.map(\.text).joined(separator: " ") }
}

/// A line across the page or column.
struct ConvertRow {
    let rtl: Bool
    /// The size of most of its letters.
    let size: Double
    let middle: Double
    let pieces: [ConvertPiece]
    let left: Double
    let right: Double

    /// [words] from left to right, at least one.
    init(_ words: [ConvertWord]) {
        rtl = ConvertLayout.isRtl(words.map(\.text).joined())
        let sorted = words.sorted { $0.size < $1.size }
        let half = sorted.reduce(0) { $0 + $1.text.count } / 2
        var seen = 0
        size = (sorted.first { w in
            seen += w.text.count
            return seen > half
        } ?? sorted[sorted.count - 1]).size
        middle = words.max { $0.text.count < $1.text.count }?.middle ?? 0
        let parted = ConvertLayout.pieces(words, size)
        pieces = rtl ? parted.reversed() : parted
        left = words.map(\.left).min() ?? 0
        right = words.map(\.right).max() ?? 0
    }

    /// Its text; wide gaps are tabs.
    var text: String { pieces.map(\.text).joined(separator: "\t") }
}

/// What stands on a page, from top to bottom, a column of text after the other.
enum ConvertPart {
    case lines([ConvertRow])
    /// Rows of cells, all of the same number; a cell can be empty.
    case table([[[ConvertWord]]])
}

/**
 Finds out from the places of the words what belongs together: lines, columns of text, simple tables,
 paragraphs and headings. A PDF knows none of these. Where it isn't clear, lines stay lines: words
 are never lost or guessed.
 */
enum ConvertLayout {
    /// A gap wider than this many letter sizes parts two cells or columns.
    static let gap = 1.2
    private static let long = 25.0
    /// Letters larger than the text by this are a heading's.
    private static let heading = 1.12
    private static let cellLines = 8
    /// After so many lines that don't fit into its columns a table is over.
    private static let misfits = 16
    private static let maxDepth = 3

    static func parts(_ page: ConvertWords) -> [ConvertPart] {
        let words = page.words.filter { !isBlank($0.text) && $0.size > 0 }
        return words.isEmpty ? [] : parts(words, 0)
    }

    private static func parts(_ words: [ConvertWord], _ depth: Int) -> [ConvertPart] {
        let rows = rows(words)
        var out: [ConvertPart] = [], from = 0, i = 0
        while i < rows.count {
            guard depth < maxDepth, let columns = textColumns(rows, i) else {
                i += 1
                continue
            }
            if i > from { out += tablesAndLines(Array(rows[from..<i])) }
            let sides = columns.sides
            for side in isRtl(sides.joined().map(\.text).joined()) ? sides.reversed() : sides { out += parts(side, depth + 1) }
            i = columns.end
            from = i
        }
        if from < rows.count { out += tablesAndLines(Array(rows[from...])) }
        return out
    }

    /// Words grouped into lines, the lines from top to bottom, the words from left to right.
    static func rows(_ words: [ConvertWord]) -> [ConvertRow] {
        var groups: [(words: [ConvertWord], longest: ConvertWord)] = []
        for w in words.sorted(by: { $0.middle < $1.middle }) {
            let n = groups.indices.suffix(3).last { i in
                let r = groups[i].longest
                return abs(r.middle - w.middle) <= 0.5 * min(max(r.size, w.size), 2 * min(r.size, w.size))
            }
            guard let n else {
                groups.append(([w], w))
                continue
            }
            groups[n].words.append(w)
            if w.text.count > groups[n].longest.text.count { groups[n].longest = w }
        }
        return groups.map { g in ConvertRow(g.words.sorted { $0.left < $1.left }) }.sorted { $0.middle < $1.middle }
    }

    /// [words] of one line, from left to right, cut where a gap is wide. A list's sign stays with what follows it.
    static func pieces(_ words: [ConvertWord], _ size: Double) -> [ConvertPiece] {
        var out: [[ConvertWord]] = [], right = 0.0
        for w in words {
            let sign = out.count == 1 && out[0].count == 1 && isBullet(out[0][0].text) && w.left - right < 4 * size
            if var before = out.last?.last, w.left - right <= gap * size || sign {
                // In the middle of a line nobody sees it.
                if before.text.last == "\u{AD}" {
                    before.text.removeLast()
                    out[out.count - 1][out[out.count - 1].count - 1] = before
                }
                out[out.count - 1].append(w)
            } else { out.append([w]) }
            right = max(right, w.right)
        }
        return out.map { ConvertPiece(readingOrder($0)) }
    }

    /**
     From right to left where the writing does. Western words in between, with the numbers beside
     them, keep their own order; numbers alone follow each other from the right as well.
     */
    private static func readingOrder(_ words: [ConvertWord]) -> [ConvertWord] {
        guard words.count > 1, isRtl(words.map(\.text).joined()) else { return words }
        let near = words.lazy.compactMap { w in w.text.unicodeScalars.first(where: isRtlLetter) }.first
        var out: [ConvertWord] = [], western: [ConvertWord] = []
        func close() {
            if western.contains(where: { w in w.text.unicodeScalars.contains(where: isLetter) }) { out += western.reversed() } else {
                out += western.map { w in
                    var w = w
                    w.text = number(w.text, near)
                    return w
                }
            }
            western = []
        }
        for w in words.reversed() {
            if w.text.unicodeScalars.contains(where: isRtlLetter) {
                close()
                out.append(w)
            } else { western.append(w) }
        }
        close()
        return out
    }

    /**
     A number as it is seen between words from the right, in the order it was typed. By Unicode's rules
     "03-1234567" is shown as "1234567-03" after Arabic. If it is seen the right way round nevertheless, as
     telephone numbers mostly are, it stays so: a mark that isn't seen lets other programs show it so, too.
     */
    private static func number(_ seen: String, _ near: Unicode.Scalar?) -> String {
        let typed = fromTheRight(seen.map(String.init), near)
        func isPhone(_ s: String) -> Bool { s.first == "+" || s.first == "0" }
        return typed != seen && isPhone(seen) && !isPhone(typed) && seen.contains(where: \.isNumber) ? leftMark + seen : typed
    }

    /// Unicode's left-to-right mark.
    static let leftMark = "\u{200E}"

    // MARK: - Columns of text

    /**
     Whether text in columns, as in a magazine, starts at line [start]: lines that leave a stripe
     free from top to bottom, with enough long lines on each side of it. A table has such stripes
     too, but short cells.
     */
    private static func textColumns(_ rows: [ConvertRow], _ start: Int) -> (sides: [[ConvertWord]], end: Int)? {
        let whole = (rows.map(\.right).max() ?? 0) - (rows.map(\.left).min() ?? 0)
        var stripes: [ClosedRange<Double>] = [], covered: [ClosedRange<Double>] = []
        var end = start
        while end < rows.count {
            let row = rows[end]
            // Something far below is another part of the page.
            if end > start, row.middle - rows[end - 1].middle > 6 * row.size { break }
            if row.pieces.contains(where: { $0.right - $0.left > 0.62 * whole }) { break }
            // In most lines nothing stands where nothing stood before.
            if !row.pieces.allSatisfy({ p in covered.contains { $0.lowerBound <= p.left && $0.upperBound >= p.right } }) {
                let next = merged(covered + row.pieces.map { $0.left...max($0.left, $0.right) }, gap * row.size)
                if !stripes.isEmpty, next.count < 2 { break }
                covered = next
                stripes = zip(next, next.dropFirst()).map { $0.upperBound...$1.lowerBound }
            }
            end += 1
        }
        if stripes.isEmpty { return nil }
        let region = rows[start..<end]
        // A stripe counts when there is text on both sides of it.
        let bounds = [-Double.infinity] + stripes.map { ($0.lowerBound + $0.upperBound) / 2 } + [Double.infinity]
        var sides: [[ConvertWord]] = []
        for (a, b) in zip(bounds, bounds.dropFirst()) {
            var count = 0, letters = 0
            for r in region { for p in r.pieces where p.left > a && p.right < b { (count, letters) = (count + 1, letters + p.count) } }
            if count < 4 || Double(letters) / Double(count) < long { return nil }
            sides.append(region.flatMap { r in r.pieces.filter { $0.left > a && $0.right < b }.flatMap(\.words) })
        }
        return (sides, end)
    }

    private static func merged(_ ranges: [ClosedRange<Double>], _ gap: Double) -> [ClosedRange<Double>] {
        var out: [ClosedRange<Double>] = []
        for r in ranges.sorted(by: { $0.lowerBound < $1.lowerBound }) {
            if let last = out.last, r.lowerBound - last.upperBound < gap { out[out.count - 1] = last.lowerBound...max(last.upperBound, r.upperBound) } else { out.append(r) }
        }
        return out
    }

    // MARK: - Tables

    private static func tablesAndLines(_ rows: [ConvertRow]) -> [ConvertPart] {
        var out: [ConvertPart] = [], lines: [ConvertRow] = [], i = 0
        while i < rows.count {
            guard rows[i].pieces.count > 1, let (cells, end) = table(rows, i) else {
                lines.append(rows[i])
                i += 1
                continue
            }
            if !lines.isEmpty { out.append(.lines(lines)) }
            lines = []
            out.append(.table(cells))
            i = end
        }
        if !lines.isEmpty { out.append(.lines(lines)) }
        return out
    }

    /// The table that starts at line [start], and the line after it; nil if the lines don't stand in columns. [stop]: where others begin.
    private static func table(_ rows: [ConvertRow], _ start: Int, _ stop: Int = .max) -> ([[[ConvertWord]]], Int)? {
        var best: ConvertColumns?, last = start, end = start + 1
        // How many lines more lately didn't fit than did, and where the table ended before the first of them.
        var odd = 0, sure = (columns: best, last: start)
        // From the top: each line fits into the columns so far, or all of them are looked at anew.
        while let next = near(rows, end), next <= stop, next - last <= misfits {
            end = next
            if best?.take(rows[last..<next]) == true {
                last = next
                odd = max(0, odd - 1)
            } else {
                let isFirst = best == nil
                if let new = ConvertColumns(rows[start..<next]) { (best, last) = (new, next) }
                if !isFirst { odd += 1 }
            }
            if odd == 0 { sure = (best, last) } else if odd == misfits / 2 {
                // What follows only looks like a part of it.
                (best, last) = sure
                break
            }
        }
        guard let best, case let columns = ConvertColumns(rows[start..<last]) ?? best else { return nil }
        if let stop = columns.change(rows[start..<last]) { return table(rows, start, stop) }
        // The last cells can have more lines too.
        while last < rows.count, rows[last].pieces.count == 1, !columns.crosses(rows[last]), columns.sameCell(rows[last - 1], rows[last]) { last += 1 }
        return (cells(Array(rows[start..<last]), columns), last)
    }

    /// The line after the next one with several pieces, if that is near enough to belong to the table that goes on at line [end].
    private static func near(_ rows: [ConvertRow], _ end: Int) -> Int? {
        guard end < rows.count else { return nil }
        let row = rows[end], step = row.middle - rows[end - 1].middle
        if row.pieces.count > 1, step <= 4 * row.size { return end + 1 }
        if step > 2 * row.size { return nil }
        // Lines of one piece are part of it when the table goes on right after them: a cell of several lines.
        var next = end + 1
        while next < rows.count, next - end < cellLines, rows[next].pieces.count == 1, rows[next].middle - rows[next - 1].middle <= 2 * row.size { next += 1 }
        return next < rows.count && rows[next].pieces.count > 1 && rows[next].middle - rows[next - 1].middle <= 3 * row.size ? next + 1 : nil
    }

    private static func cells(_ rows: [ConvertRow], _ columns: ConvertColumns) -> [[[ConvertWord]]] {
        var out: [[[ConvertWord]]] = []
        for (i, row) in rows.enumerated() {
            // One piece goes on with the cell above it: always in a column other than the first, there if it is near.
            let only = row.pieces.count == 1 ? columns.column(of: row.pieces[0]) : nil
            let goesOn = only.map { n in (n > 0 || i > 0 && columns.sameCell(rows[i - 1], row)) && out.last?[n].isEmpty == false } ?? false
            if !goesOn { out.append(Array(repeating: [], count: columns.count)) }
            for p in row.pieces { out[out.count - 1][columns.column(of: p)] += p.words }
        }
        // In reading order, as a table from the AI is.
        return isRtlTable(out.map { r in r.map { c in c.map(\.text).joined(separator: " ") } }) ? out.map { $0.reversed() } : out
    }

    // MARK: - Paragraphs and headings

    /// The sizes of a document's letters: of the text, and of its headings from the largest.
    struct Sizes: Equatable {
        var body: Double
        var headings: [Double]
    }

    static func sizes(_ pages: [ConvertWords]) -> Sizes {
        var letters: [Int: Int] = [:]
        for w in pages.lazy.flatMap(\.words) { letters[Int((w.size * 2).rounded()), default: 0] += w.text.count }
        // Of two as frequent the smaller, so that it is the same every time.
        let body = Double(letters.max { $0.value != $1.value ? $0.value < $1.value : $0.key > $1.key }?.key ?? 0) / 2
        var headings: [Double] = []
        if body > 0 {
            for s in Set(pages.filter(\.exact).flatMap(\.words).map(\.size)).filter({ $0 >= heading * body }).sorted(by: >) where headings.last.map({ s < 0.95 * $0 }) ?? true { headings.append(s) }
        }
        return Sizes(body: body, headings: headings)
    }

    /// Lines joined into paragraphs, headings by their size, lists, tables.
    static func blocks(_ page: ConvertWords, _ sizes: Sizes) -> [MarkBlock] {
        var out: [MarkBlock] = []
        for p in parts(page) {
            switch p {
            case .table(let rows): out.append(.table(rows: rows.map { $0.map(runs) }, head: false))
            case .lines(let rows):
                let next = paragraphs(rows, sizes, page.exact)
                // A paragraph that goes on at the top of the next column.
                if case .line(var before)? = out.last, case .line(let first)? = next.first, before.level == 0, first.level == 0, first.bullet == nil,
                   let end = before.runs.words.last, end.isLetter || end.isNumber || end == ",", first.runs.words.first?.isLowercase == true {
                    before.runs = joined(before.runs + [MarkRun(text: " ", bold: before.runs.last?.bold ?? false)] + first.runs)
                    out[out.count - 1] = .line(before)
                    out += next.dropFirst()
                } else { out += next }
            }
        }
        return out
    }

    private static func paragraphs(_ rows: [ConvertRow], _ sizes: Sizes, _ exact: Bool) -> [MarkBlock] {
        let left = rows.map(\.left).min() ?? 0, right = rows.map(\.right).max() ?? 0
        let steps = zip(rows, rows.dropFirst()).map { ($1.middle - $0.middle) / max($0.size, $1.size) }.sorted()
        // Lines of one paragraph are as far apart as most are; text with double spacing too.
        let usual = steps.isEmpty ? 1.2 : min(max(steps[steps.count / 2], 1), 2.6)
        var out: [MarkBlock] = [], open: [ConvertRow] = []

        func close() {
            guard let first = open.first else { return }
            var words: [ConvertWord] = []
            for (i, p) in first.pieces.enumerated() {
                var next = p.words
                if i > 0 { next[0].text = "\t" + next[0].text }
                words += next
            }
            words += open.dropFirst().flatMap { r in r.pieces.flatMap(\.words) }
            let sign = words.count > 1 && isBullet(words[0].text) ? words[0].text : nil
            let level = sign == nil ? level(open, sizes, exact) : 0
            if sign != nil {
                words.removeFirst()
                words[0].text = String(words[0].text.drop { $0 == "\t" })
            }
            var line = MarkLine(runs: runs(words), level: level)
            if level > 0 { line.runs = joined(line.runs.map { MarkRun(text: $0.text) }) }
            if let sign {
                let counts = sign.first == "(" || sign.unicodeScalars.first.map { isLetter($0) || isDigit($0) } == true
                line.bullet = counts ? sign : "•"
                line.indent = min(max(Int((first.rtl ? right - first.right : first.left - left) / (2 * first.size)), 0), 4)
            }
            out.append(.line(line))
            open = []
        }

        for row in rows {
            if let before = open.last, !goesOn(before, row, isFirst: open.count == 1, open[0], left, right, usual) { close() }
            open.append(row)
        }
        close()
        return out
    }

    /// How wide the first word of a line is; where only lines are known, about.
    static func firstWord(_ row: ConvertRow) -> Double {
        let word = row.pieces[0].words[0]
        return Double(word.text.prefix { $0 != " " }.count) / Double(max(word.text.count, 1)) * (word.right - word.left)
    }

    /// Whether [next] carries on the paragraph that begins with [first] and has [before] as its last line.
    private static func goesOn(_ before: ConvertRow, _ next: ConvertRow, isFirst: Bool, _ first: ConvertRow, _ left: Double, _ right: Double, _ usual: Double) -> Bool {
        let size = before.size
        if abs(next.size - size) > 0.12 * size || next.pieces.count > 1 || before.rtl != next.rtl { return false }
        if next.middle - before.middle > 1.3 * usual * size { return false }
        // "Invoice        12 May" is a line of its own.
        if before.pieces.count > 1, let last = before.pieces.last, last.right - last.left < 15 * size { return false }
        if next.pieces[0].words.count > 1, isBullet(next.pieces[0].words[0].text) { return false }
        func isBold(_ r: ConvertRow) -> Bool { r.pieces.allSatisfy { $0.words.allSatisfy(\.bold) } }
        if isFirst, isBold(before) != isBold(next) { return false }
        // The first line of a paragraph can stand further in than the ones after it, not the other way round.
        let hangs = isBullet(first.pieces[0].words[0].text)
        let inset = next.rtl ? before.right - next.right : next.left - before.left
        if inset > size, !(hangs && isFirst) { return false }
        // A short line ends a paragraph: the next word would still have fitted. Short lines all
        // over, as in an address, aren't text that was broken to fit.
        if right - left < 15 * size { return false }
        let room = next.rtl ? before.left - left : right - before.right
        return firstWord(next) + 0.2 * size > room
    }

    private static func level(_ rows: [ConvertRow], _ sizes: Sizes, _ exact: Bool) -> Int {
        if sizes.body <= 0 || rows.count > 3 { return 0 }
        let size = rows.map(\.size).max() ?? 0, times = size / sizes.body
        // The box around a line in a photo is higher when it has long letters: only clear cases.
        if !exact { return times >= 2 ? 1 : times >= 1.6 ? 2 : 0 }
        if times < heading { return 0 }
        return min(sizes.headings.firstIndex { size >= 0.95 * $0 } ?? 2, 2) + 1
    }

    /// Words as text, bold ones apart; a word broken at the end of a line is put together again.
    private static func runs(_ words: [ConvertWord]) -> [MarkRun] {
        var out: [MarkRun] = [], before: ConvertWord?
        for w in words {
            var space = " "
            if let last = before, let end = last.text.last, let start = w.text.first, start != "\t" {
                if end == "\u{AD}" {
                    // It says itself that the word goes on.
                    out[out.count - 1].text.removeLast()
                    space = ""
                } else if w.left <= last.left, last.text.count > 2, "-\u{2010}".contains(end), last.text.dropLast().last?.isLowercase == true, start.isLowercase {
                    // On the next line: "docu-" and "ment".
                    out[out.count - 1].text.removeLast()
                    space = ""
                } else if isCjk(end), isCjk(start) { space = "" }
            } else { space = "" }
            out.append(MarkRun(text: space + w.text, bold: w.bold))
            before = w
        }
        // Its other half isn't on this page: as it is seen.
        if out.last?.text.last == "\u{AD}" { out[out.count - 1].text = hyphened(out[out.count - 1].text) }
        return joined(out)
    }

    /// The words of a cell, or of a line, as one text.
    static func text(_ words: [ConvertWord]) -> String { runs(words).words }

    /// A soft hyphen at the end of a line is seen as a hyphen.
    static func hyphened(_ s: String) -> String { s.last == "\u{AD}" ? s.dropLast() + "-" : s }

    private static func joined(_ runs: [MarkRun]) -> [MarkRun] {
        var out: [MarkRun] = []
        for r in runs where !r.text.isEmpty { if out.last?.bold == r.bold { out[out.count - 1].text += r.text } else { out.append(r) } }
        return out
    }

    // MARK: - As plain text

    /// The page's lines; the cells of a table are parted by tabs.
    static func plain(_ page: ConvertWords) -> String {
        parts(page).flatMap { p -> [String] in
            switch p {
            case .lines(let rows): return rows.map { hyphened($0.text) }
            case .table(let rows): return rows.map { r in
                var line = r.map(text).joined(separator: "\t")
                while line.last?.isWhitespace == true { line.removeLast() }
                return line
            }
            }
        }.joined(separator: "\n")
    }

    // MARK: - Letters

    private static let bullet = try! NSRegularExpression(pattern: #"\A(?:[•●▪■◦‣·–—*-]|\(?\d{1,2}[.)]|\(?[a-z][.)])\z"#)

    private static func isBullet(_ s: String) -> Bool { s.utf16.count < 6 && bullet.firstMatch(in: s, range: NSRange(location: 0, length: s.utf16.count)) != nil }

    static func isBlank(_ s: String) -> Bool { s.unicodeScalars.allSatisfy(\.properties.isWhitespace) }

    static func isLetter(_ u: Unicode.Scalar) -> Bool {
        if u.value < 128 { return u.value | 32 >= 97 && u.value | 32 <= 122 }
        switch u.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: return true
        default: return false
        }
    }

    static func isDigit(_ u: Unicode.Scalar) -> Bool { u.value < 128 ? u.value >= 48 && u.value <= 57 : u.properties.generalCategory == .decimalNumber }

    /// How a sign behaves between texts of both directions, as far as it matters here (Unicode's Bidi_Class).
    private enum Way { case left, right, arabic, number, arabicNumber, plus, unit, comma, mark, other }

    private static func way(_ u: Unicode.Scalar) -> Way {
        switch u.value {
        case 0x30...0x39, 0xB2, 0xB3, 0xB9, 0x6F0...0x6F9, 0x2070, 0x2074...0x2079, 0x2080...0x2089, 0xFF10...0xFF19: return .number
        case 0x600...0x605, 0x660...0x669, 0x66B, 0x66C, 0x6DD: return .arabicNumber
        case 0x2B, 0x2D, 0x207A, 0x207B, 0x208A, 0x208B, 0x2212, 0xFE62, 0xFE63, 0xFF0B, 0xFF0D: return .plus
        case 0x23...0x25, 0xB0, 0xB1, 0x609, 0x60A, 0x66A, 0x2030...0x2034, 0x2213, 0xFF03...0xFF05: return .unit
        case 0x2C, 0x2E, 0x2F, 0x3A, 0xA0, 0x60C, 0x202F, 0x2044, 0xFF0C, 0xFF0E, 0xFF0F, 0xFF1A: return .comma
        default: break
        }
        switch u.properties.generalCategory {
        case .nonspacingMark, .enclosingMark: return .mark
        case .currencySymbol: return .unit
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .letterNumber, .spacingMark:
            switch u.value {
            case 0x590...0x5FF, 0x7C0...0x85F, 0xFB1D...0xFB4F, 0x10800...0x10FFF, 0x1E800...0x1EDFF, 0x1EF00...0x1EFFF: return .right
            case 0x600...0x7BF, 0x860...0x8FF, 0xFB50...0xFDFF, 0xFE70...0xFEFF, 0x1EE00...0x1EEFF: return .arabic
            default: return .left
            }
        default: return .other
        }
    }

    private static func isRtlLetter(_ u: Unicode.Scalar) -> Bool {
        if u.value < 0x590 { return false }
        let w = way(u)
        return w == .right || w == .arabic
    }

    /// Whether any of it is Arabic, Hebrew or the like.
    static func hasRtl(_ s: String) -> Bool { s.unicodeScalars.contains(where: isRtlLetter) }

    /// Mostly Arabic, Hebrew and the like.
    static func isRtl(_ s: String) -> Bool {
        if s.utf8.allSatisfy({ $0 < 128 }) { return false }
        let right = s.unicodeScalars.reduce(0) { isRtlLetter($1) ? $0 + 1 : $0 }
        return right > 0 && right * 2 > s.unicodeScalars.reduce(0) { isLetter($1) ? $0 + 1 : $0 }
    }

    /// Whether the first column of a table with these cells stands at the right.
    static func isRtlTable(_ rows: [[String]]) -> Bool { rows.filter { $0.contains(where: isRtl) }.count * 2 > rows.count }

    /**
     Puts [letters], as they stand from left to right in a text that runs from the right, into the
     order they are read in: that of numbers and Western words is kept, and brackets, which are drawn
     the way they look, open and close again. The rules are those by which such text is shown
     (Unicode's), the other way round. [near]: a letter of the text before.
     */
    private static func fromTheRight(_ letters: [String], _ near: Unicode.Scalar? = nil) -> String {
        let turned = Array(letters.reversed())
        let signs = (near.map { [$0] } ?? []) + turned.map { l in l.unicodeScalars.first { isLetter($0) || isDigit($0) } ?? l.unicodeScalars.first ?? " " }
        let flags = Array(western(signs.map(way)).suffix(turned.count))
        var out = "", i = 0
        while i < turned.count {
            var end = i + 1
            while end < turned.count, flags[end] == flags[i] { end += 1 }
            out += flags[i] ? turned[i..<end].reversed().joined() : turned[i..<end].map(mirrored).joined()
            i = end
        }
        return out
    }

    /// Which signs of a text that runs from the right keep the order from the left: Unicode's rules W1 to W7, N1 and N2.
    private static func western(_ ways: [Way]) -> [Bool] {
        var w = ways
        var before = Way.right, strong = Way.right
        for i in w.indices {
            if w[i] == .mark { w[i] = before }
            before = w[i]
            if [.left, .right, .arabic].contains(w[i]) { strong = w[i] }
            if w[i] == .number, strong == .arabic { w[i] = .arabicNumber }
        }
        for i in w.indices where w[i] == .plus || w[i] == .comma {
            let a = i > 0 ? w[i - 1] : .other, b = i + 1 < w.count ? w[i + 1] : .other
            w[i] = a == b && (a == .number || a == .arabicNumber && ways[i] == .comma) ? a : .other
        }
        var i = 0
        while i < w.count {
            guard w[i] == .unit else {
                i += 1
                continue
            }
            var end = i
            while end < w.count, w[end] == .unit { end += 1 }
            let beside = i > 0 && w[i - 1] == .number || end < w.count && w[end] == .number
            for n in i..<end { w[n] = beside ? .number : .other }
            i = end
        }
        strong = .right
        for i in w.indices {
            if [.left, .right, .arabic].contains(w[i]) { strong = w[i] }
            if w[i] == .number, strong == .left { w[i] = .left }
        }
        // Signs between two Western texts belong to them; numbers count as the writing around them.
        i = 0
        while i < w.count {
            guard w[i] == .other else {
                i += 1
                continue
            }
            var end = i
            while end < w.count, w[end] == .other { end += 1 }
            if i > 0, end < w.count, w[i - 1] == .left, w[end] == .left { for n in i..<end { w[n] = .left } }
            i = end
        }
        return w.map { [.left, .number, .arabicNumber].contains($0) }
    }

    /// Each beside its counterpart.
    private static let brackets = Array("()[]{}<>«»‹›").map(String.init)

    private static func mirrored(_ s: String) -> String { brackets.firstIndex(of: s).map { brackets[$0 ^ 1] } ?? s }

    private static func isCjk(_ c: Character) -> Bool {
        guard let u = c.unicodeScalars.first?.value else { return false }
        return (0x2E80...0x9FFF).contains(u) || (0xF900...0xFAFF).contains(u) || (0xFF00...0xFFEF).contains(u) || (0x20000...0x3FFFF).contains(u)
    }

    /**
     A word from its letters as they stand on the page from left to right: right-to-left words are
     turned round, but for numbers in them, and joined signs ("ﬁ", Arabic letter shapes) become
     letters again.
     */
    static func word(_ letters: [String]) -> String { plain(letters.contains { $0.unicodeScalars.contains(where: isRtlLetter) } ? fromTheRight(letters) : letters.joined()) }

    /**
     A word of a PDF, whose [letters] come in the PDF's order: each with where its middle stands, or nil
     if that isn't known. Hebrew and Arabic can be written from either side, and so can the numbers
     beside them: by their places they get into order. Numbers stay as they are seen. [order]: that of
     the whole line, if it is known.
     */
    static func word(_ letters: [(text: String, at: Double?)], _ order: ConvertLine.Order? = nil) -> String {
        let text = letters.map(\.text).joined(), isWord = isRtl(text)
        guard isWord || !text.unicodeScalars.contains(where: isLetter) else { return plain(text) }
        let signs = signs(letters)
        guard signs.count > 1 else { return plain(signs.first?.text ?? text) }
        if isWord, order.map({ $0 == .read }) ?? (signs[0].at > signs[signs.count - 1].at) { return plain(signs.map(\.text).joined()) }
        let seen = signs.sorted { $0.at < $1.at }.map(\.text)
        return isWord ? word(seen) : plain(seen.joined())
    }

    /**
     What was drawn as one sign each, in the order of [letters], with the marks over it. Programs that turn Arabic
     round letter by letter also turn lam and alef, which are one sign, and put marks before their letters. Empty
     if no letter has a place.
     */
    private static func signs(_ letters: [(text: String, at: Double?)]) -> [(text: String, at: Double)] {
        // Letters that are drawn as one, such as lam and alef, share their place, or only the first has one.
        var signs: [(text: String, at: Double)] = [], first = "", over = ""
        for (i, l) in letters.enumerated() {
            if isMark(l.text) {
                // It belongs to the letter it stands over, whichever of the two comes first.
                func far(_ from: Double?) -> Double { if let at = l.at, let from { abs(at - from) } else { .infinity } }
                let isAhead = far(letters[(i + 1)...].first { !isMark($0.text) }?.at) < far(signs.last?.at)
                if isAhead || signs.isEmpty && first.isEmpty { over += l.text } else if signs.isEmpty { first += l.text } else { signs[signs.count - 1].text += l.text }
                continue
            }
            let new = l.text + over
            over = ""
            if let at = l.at, signs.last.map({ abs($0.at - at) > 0.01 }) ?? true {
                signs.append((first + new, at))
                first = ""
            } else if signs.isEmpty {
                first += new
            } else if l.at != nil, l.text == "\u{644}", let alef = signs[signs.count - 1].text.unicodeScalars.first, "\u{622}\u{623}\u{625}\u{627}\u{671}".unicodeScalars.contains(alef) {
                // As one sign it is always lam and then alef: these were turned round.
                signs[signs.count - 1].text = new + signs[signs.count - 1].text
            } else { signs[signs.count - 1].text += new }
        }
        return signs
    }

    /// The same without looking at the order: a word that a program has put into order already.
    static func mended(_ letters: [(text: String, at: Double?)]) -> String {
        let signs = signs(letters)
        return plain((signs.isEmpty ? letters.map(\.text) : signs.map(\.text)).joined())
    }

    /// Whether it is nothing but marks, which lie over letters.
    static func isMark(_ s: String) -> Bool { s.unicodeScalars.allSatisfy { $0.properties.generalCategory == .nonspacingMark } }

    /// The letters themselves in place of shapes and of letters drawn as one, such as "ﬁ"; without signs that nobody sees.
    static func plain(_ s: String) -> String {
        // Word draws the dots of its lists with a font of signs, which have no letters of their own.
        if s.unicodeScalars.count == 1, let u = s.unicodeScalars.first, (0xE000...0xF8FF).contains(u.value) { return "•" }
        let last = s.unicodeScalars.count - 1
        return String(String.UnicodeScalarView(s.unicodeScalars.enumerated().flatMap { i, u -> [Unicode.Scalar] in
            switch u.value {
            // A soft hyphen counts only at the end of a line, until the halves are joined.
            case 0xAD: i == last && i > 0 ? [u] : []
            case 0..<32, 0xFFFC: []
            case 0xFB00...0xFDFF, 0xFE70...0xFEFC: Array(String(u).precomposedStringWithCompatibilityMapping.unicodeScalars)
            default: [u]
            }
        }))
    }
}
