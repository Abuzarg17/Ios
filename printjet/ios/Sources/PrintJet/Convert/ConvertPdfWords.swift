import PDFKit
import UIKit

/// The words that a page of a PDF has itself, with their places as the page is shown.
enum ConvertPdfWords {
    /// Fonts of the unseen words that scanners lay over a page: their sizes are heights of boxes.
    private static let unseen = ["PrintJetText", "GlyphLessFont"]

    /// A word on the page, or a whole line where PDFKit doesn't find the words.
    private struct Found {
        var text: String
        /// Where it is in the page's text, as PDFKit counts; nil for a line.
        var range: NSRange?
        var box: CGRect
        /// The size its font says; 0 if it says none.
        var size = 0.0
        var bold = false
        /// What the page itself writes there.
        var run: ConvertFonts.Run?
        /// Whether it stands in a line with Hebrew or Arabic.
        var rtl = false
    }

    /// Nil if the page has hardly any words, as when it was scanned. [fonts]: those the page itself is written in; without them PDFKit's count.
    static func of(_ page: PDFPage, _ fonts: ConvertFonts.Page? = nil) -> ConvertWords? {
        guard let text = page.string, ConvertReader.enough(text) else { return nil }
        let paper = page.bounds(for: .cropBox), turns = (page.rotation % 360 + 360) % 360
        let size = turns % 180 == 0 ? paper.size : CGSize(width: paper.height, height: paper.width), whole = CGRect(origin: .zero, size: size)
        func shown(_ box: CGRect) -> CGRect { ConvertWay.shown(box, paper, turns) }
        let lines = (found(text, page) ?? foundLines(page)).map { line in
            line.compactMap { w -> Found? in
                var w = w
                w.run = fonts?.run(at: w.box)
                w.bold = w.run?.bold ?? w.bold
                // What the page's edge cuts off isn't on it. Marks alone go with a letter, wherever PDFKit has them.
                if !w.box.isNull { w.box = shown(w.box) }
                return w.rtl && ConvertLayout.isMark(w.text) || whole.contains(CGPoint(x: w.box.midX, y: w.box.midY)) ? w : nil
            }
        }
        /// Each with its place as seen by one who reads along its line.
        var placed: [(line: ConvertLine, words: [(Found, letters: [ConvertLine.Letter], at: (left: Double, right: Double, middle: Double, high: Double))])] = []
        for some in lines {
            func letters(_ w: Found) -> [ConvertLine.Letter] { parts(w.text, w.range?.location, page).map { (text: $0.text, box: $0.box.map(shown)) } }
            let isRight = some.contains(where: \.rtl), found = isRight ? some.map(letters) : []
            // PDFKit takes its time for each letter: one word has to do where the order is clear.
            guard let one = some.max(by: { $0.text.count < $1.text.count }), case let line = ConvertLine(isRight ? found : [letters(one)]) else { continue }
            var words = some, all = found
            if isRight {
                let whole = line.joined(found, some.map(\.box), size).compactMap { r in joined(Array(some[r])).map { (word: $0, letters: Array(found[r].joined())) } }
                (words, all) = (whole.map(\.word), whole.map(\.letters))
            }
            guard let longest = words.max(by: { $0.text.count < $1.text.count }) else { continue }
            if line.isMuddled, isRight {
                var whole = longest
                whole.text = words.map(\.text).joined(separator: " ")
                whole.box = words.reduce(CGRect.null) { $0.union($1.box) }
                placed.append((line, [(whole, [], line.way.place(whole.box, size))]))
            } else { placed.append((line, words.enumerated().map { i, w in (w, isRight ? all[i] : [], line.way.place(w.box, size)) })) }
        }
        let sizes = ConvertSizes(placed.flatMap { line in line.words.map { w, _, at in (high: at.high, said: w.size) } })
        var ways: [ConvertWay: [ConvertWord]] = [:]
        for (line, some) in placed {
            for (w, letters, at) in some {
                let points = sizes.size(high: at.high, said: w.size, drawn: w.run?.size)
                let text = letters.isEmpty ? ConvertLayout.plain(w.text) : line.text(letters, size)
                if points > 0, !ConvertLayout.isBlank(text) { ways[line.way, default: []].append(ConvertWord(text: text, left: at.left, right: at.right, middle: at.middle, size: points, bold: w.bold)) }
            }
        }
        // Text that runs up the side of the page has places of its own; it follows the rest.
        var words: [ConvertWord] = []
        for some in ways.values.sorted(by: { count($0) > count($1) }) {
            let top = some.map { $0.middle - $0.size * 3 }.min() ?? 0
            let down = words.map { $0.middle + $0.size }.max().map { $0 - top } ?? 0
            words += some.map { w in
                var w = w
                w.middle += down
                return w
            }
        }
        return ConvertWords(words: words, exact: !hasUnseen(page))
    }

    /// Pieces that are one word. Marks alone don't tell where it is.
    private static func joined(_ pieces: [Found]) -> Found? {
        let real = pieces.filter { !ConvertLayout.isMark($0.text) }, some = real.isEmpty ? pieces : real
        guard var whole = some.max(by: { $0.text.count < $1.text.count }) else { return nil }
        whole.text = pieces.map(\.text).joined()
        whole.box = some.reduce(CGRect.null) { $0.union($1.box) }
        return whole.box.isNull ? nil : whole
    }

    private static let word = try! NSRegularExpression(pattern: #"\S+"#)

    private static func count(_ words: [ConvertWord]) -> Int { words.reduce(0) { $0 + $1.text.count } }

    // MARK: - Places

    /// Every word with its place in the page's own points, line by line; nil if PDFKit doesn't find them again.
    private static func found(_ text: String, _ page: PDFPage) -> [[Found]]? {
        let all = text as NSString, looks = page.attributedString.flatMap { $0.length == all.length ? $0 : nil }
        var out: [[Found]] = [], breaks = 0, lag = 0, count = 0, lost = 0
        all.enumerateSubstrings(in: NSRange(location: 0, length: all.length), options: [.byLines, .substringNotRequired]) { _, line, whole, _ in
            let rtl = ConvertLayout.hasRtl(all.substring(with: line))
            let words = word.matches(in: text, range: line).flatMap { found -> [Found] in
                let said = all.substring(with: found.range)
                func at(_ lag: Int) -> NSRange { NSRange(location: found.range.location - lag, length: found.range.length) }
                let isMark = rtl && ConvertLayout.isMark(said)
                // Some versions of iOS don't count the line breaks.
                let right = [0, breaks].first { page.selection(for: at($0))?.string?.trimmingCharacters(in: .whitespacesAndNewlines) == said }
                lag = right ?? lag
                if !isMark { (count, lost) = (count + 1, lost + (right == nil ? 1 : 0)) }
                let font = looks?.attribute(.font, at: found.range.location, effectiveRange: nil) as? UIFont
                let found = boxes(said, at(lag), page, letters: font?.pointSize ?? 12)
                return (found.isEmpty && isMark ? [(said, at(lag), .null)] : found).map { text, range, box in
                    Found(text: text, range: range, box: box, size: font.map { Double($0.pointSize) } ?? 0, bold: font.map(isBold) ?? false, rtl: rtl)
                }
            }
            if !words.isEmpty { out.append(words) }
            breaks += whole.length - line.length
        }
        // One word in twenty can be a strange one. More, and places belong to other words than they seem to.
        return lost * 20 > count ? nil : out
    }

    /// Whole lines with their places.
    private static func foundLines(_ page: PDFPage) -> [[Found]] {
        (page.selection(for: page.bounds(for: .cropBox))?.selectionsByLine() ?? []).compactMap { line in
            guard let text = line.string?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty, case let box = line.bounds(for: page), box.width > 0, box.height > 0 else { return nil }
            return [Found(text: text, box: box)]
        }
    }

    /// Where a word stands: one box, or one for each line if it goes on in the next.
    private static func boxes(_ text: String, _ range: NSRange, _ page: PDFPage, letters: CGFloat) -> [(String, NSRange, CGRect)] {
        guard let whole = box(range, page) else { return [] }
        if whole.height > letters * 1.8, range.length > 1 {
            let parts = (page.selection(for: range)?.selectionsByLine() ?? []).map { ($0.string ?? "", $0.bounds(for: page)) }
            // They say what they are, but not where in the text.
            if parts.count > 1, parts.map(\.0).joined() == text {
                var at = range.location
                return parts.map { text, box in
                    defer { at += text.utf16.count }
                    return (text, NSRange(location: at, length: text.utf16.count), box)
                }
            }
        }
        return [(text, range, whole)]
    }

    private static func box(_ range: NSRange, _ page: PDFPage) -> CGRect? {
        if let box = page.selection(for: range)?.bounds(for: page), !box.isNull, box.width > 0, box.height > 0 { return box }
        let box = (range.location..<NSMaxRange(range)).map(page.characterBounds).filter { $0.width > 0 && $0.height > 0 }.reduce(CGRect.null) { $0.union($1) }
        return box.isNull ? nil : box
    }

    /// The letters of [text], which begins at [from] in the page's text, each with its place in the page's own points if PDFKit knows that. Marks over letters have places of their own.
    private static func parts(_ text: String, _ from: Int?, _ page: PDFPage) -> [(text: String, box: CGRect?)] {
        var at = from ?? 0
        return text.unicodeScalars.map { u in
            let letter = String(u), long = letter.utf16.count
            defer { at += long }
            return (letter, from == nil ? nil : box(NSRange(location: at, length: long), page))
        }
    }

    // MARK: - Words

    /**
     The words of a line with Hebrew or Arabic in the order PDFKit has put them into, with lam and alef and the marks as
     they are read, and without spaces that nobody sees. [line]: each with where it begins in the page's text and its
     box in the page's own points; marks alone can have neither.
     */
    static func mended(_ line: [(text: String, at: Int?, box: CGRect)], _ page: PDFPage) -> [(text: String, box: CGRect)] {
        let paper = page.bounds(for: .cropBox), turns = (page.rotation % 360 + 360) % 360
        let size = turns % 180 == 0 ? paper.size : CGSize(width: paper.height, height: paper.width)
        func shown(_ box: CGRect) -> CGRect { box.isNull ? box : ConvertWay.shown(box, paper, turns) }
        let letters = line.map { w in parts(w.text, w.at, page).map { (text: $0.text, box: $0.box.map(shown)) } }, way = ConvertLine(letters)
        return way.joined(letters, line.map { shown($0.box) }, size).compactMap { r in
            let real = line[r].filter { !ConvertLayout.isMark($0.text) }, box = (real.isEmpty ? Array(line[r]) : real).reduce(CGRect.null) { $0.union($1.box) }
            return box.isNull ? nil : (way.mended(Array(letters[r].joined()), size), box)
        }
    }

    private static func isBold(_ font: UIFont) -> Bool { font.fontDescriptor.symbolicTraits.contains(.traitBold) || EditPdfFont.isBold(font.fontName) }

    private static func hasUnseen(_ page: PDFPage) -> Bool { TextDrawn(page)?.fonts.contains { font in unseen.contains(where: font.contains) } ?? false }
}
