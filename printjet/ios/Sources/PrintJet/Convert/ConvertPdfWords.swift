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
                w.box = shown(w.box)
                // What the page's edge cuts off isn't on it.
                return whole.contains(CGPoint(x: w.box.midX, y: w.box.midY)) ? w : nil
            }
        }
        /// Each with its place as seen by one who reads along its line.
        var placed: [(way: ConvertWay, words: [(Found, at: (left: Double, right: Double, middle: Double, high: Double))])] = []
        for line in lines {
            guard let longest = line.max(by: { $0.text.count < $1.text.count }) else { continue }
            let way = direction(longest, page, shown)
            placed.append((way, line.map { ($0, way.place($0.box, size)) }))
        }
        let sizes = ConvertSizes(placed.flatMap { line in line.words.map { w, at in (high: at.high, said: w.size) } })
        var ways: [ConvertWay: [ConvertWord]] = [:]
        for (way, line) in placed {
            for (w, at) in line {
                let points = sizes.size(high: at.high, said: w.size, drawn: w.run?.size)
                let text = letters(w, page) { box in
                    let at = way.place(shown(box), size)
                    return (at.left + at.right) / 2
                }
                if points > 0, !ConvertLayout.isBlank(text) { ways[way, default: []].append(ConvertWord(text: text, left: at.left, right: at.right, middle: at.middle, size: points, bold: w.bold)) }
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
                count += 1
                // Some versions of iOS don't count the line breaks.
                if let right = [0, breaks].first(where: { page.selection(for: at($0))?.string?.trimmingCharacters(in: .whitespacesAndNewlines) == said }) { lag = right } else { lost += 1 }
                let font = looks?.attribute(.font, at: found.range.location, effectiveRange: nil) as? UIFont
                return boxes(said, at(lag), page, letters: font?.pointSize ?? 12).map { text, range, box in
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

    /// These [letters], which begin at [from] in the page's text, each with its place in the page's own points if PDFKit knows that.
    private static func parts(_ letters: [String], _ from: Int?, _ page: PDFPage) -> [(text: String, box: CGRect?)] {
        var at = from ?? 0
        return letters.map { letter in
            defer { at += letter.utf16.count }
            return (letter, from == nil ? nil : box(NSRange(location: at, length: letter.utf16.count), page))
        }
    }

    /// By where the first and the last letter of a word stand.
    private static func direction(_ w: Found, _ page: PDFPage, _ shown: (CGRect) -> CGRect) -> ConvertWay {
        let letters = parts(w.text.map { String($0) }, w.range?.location, page)
        guard letters.count > 2, let first = letters[0].box.map(shown), let last = letters[letters.count - 1].box.map(shown) else { return .along }
        let rtl = ConvertLayout.isRtl(w.text), dx = last.midX - first.midX, dy = last.midY - first.midY
        if abs(dy) > abs(dx) { return (dy < 0) != rtl ? .up : .down }
        return dx < 0 && !rtl ? .over : .along
    }

    // MARK: - Words

    /// What stands there. [along]: how far along its line a place is.
    private static func letters(_ w: Found, _ page: PDFPage, _ along: (CGRect) -> Double) -> String {
        // Marks over letters have places of their own.
        w.rtl ? ConvertLayout.word(parts(w.text.unicodeScalars.map { String($0) }, w.range?.location, page).map { (text: $0.text, at: $0.box.map(along)) }) : ConvertLayout.plain(w.text)
    }

    /// A word of Hebrew or Arabic, which begins at [from] in the page's text, as PDFKit has put it into order, with lam and alef and the marks as they are read.
    static func mended(_ word: String, _ from: Int, _ page: PDFPage) -> String {
        let letters = parts(word.unicodeScalars.map { String($0) }, from, page), there = letters.compactMap(\.box)
        guard let first = there.first, let last = there.last else { return ConvertLayout.plain(word) }
        // It can run up the side of the page.
        let isAcross = abs(last.midX - first.midX) >= abs(last.midY - first.midY)
        return ConvertLayout.mended(letters.map { (text: $0.text, at: $0.box.map { isAcross ? $0.midX : $0.midY }) })
    }

    private static func isBold(_ font: UIFont) -> Bool { font.fontDescriptor.symbolicTraits.contains(.traitBold) || EditPdfFont.isBold(font.fontName) }

    private static func hasUnseen(_ page: PDFPage) -> Bool { TextDrawn(page)?.fonts.contains { font in unseen.contains(where: font.contains) } ?? false }
}
