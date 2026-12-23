import PDFKit
import UIKit

/// The words that a page of a PDF has itself, with their places as the page is shown.
enum ConvertPdfWords {
    /// Fonts of the unseen words that scanners lay over a page: their sizes are heights of boxes.
    private static let unseen = ["PrintJetText", "GlyphLessFont"]

    private struct Found {
        var range: NSRange
        var box: CGRect
        /// The size its font says; 0 if it says none.
        var size: Double
        var bold: Bool
        /// What the page itself writes there.
        var run: ConvertFonts.Run?
    }

    /// Nil if the page has hardly any words, as when it was scanned. [fonts]: those the page itself is written in; without them PDFKit's count.
    static func of(_ page: PDFPage, _ fonts: ConvertFonts.Page? = nil) -> ConvertWords? {
        guard let text = page.string, ConvertReader.enough(text) else { return nil }
        let all = text as NSString
        let looks = page.attributedString.flatMap { $0.length == all.length ? $0 : nil }
        let paper = page.bounds(for: .cropBox), turns = (page.rotation % 360 + 360) % 360
        let size = turns % 180 == 0 ? paper.size : CGSize(width: paper.height, height: paper.width), whole = CGRect(origin: .zero, size: size)
        var lines: [[Found]] = []
        all.enumerateSubstrings(in: NSRange(location: 0, length: all.length), options: [.byLines, .substringNotRequired]) { _, line, _, _ in
            let words = word.matches(in: text, range: line).flatMap { found in
                let font = looks?.attribute(.font, at: found.range.location, effectiveRange: nil) as? UIFont
                return boxes(found.range, page, all, letters: font?.pointSize ?? 12).compactMap { range, box -> Found? in
                    let run = fonts?.run(at: box), box = ConvertWay.shown(box, paper, turns)
                    // What the page's edge cuts off isn't on it.
                    guard whole.contains(CGPoint(x: box.midX, y: box.midY)) else { return nil }
                    return Found(range: range, box: box, size: font.map { Double($0.pointSize) } ?? 0, bold: run?.bold ?? font.map(isBold) ?? false, run: run)
                }
            }
            if !words.isEmpty { lines.append(words) }
        }
        /// Each with its place as seen by one who reads along its line.
        var placed: [(way: ConvertWay, words: [(Found, at: (left: Double, right: Double, middle: Double, high: Double))])] = []
        for line in lines {
            guard let longest = line.max(by: { $0.range.length < $1.range.length }) else { continue }
            let way = direction(longest, page, all) { ConvertWay.shown($0, paper, turns) }
            placed.append((way, line.map { ($0, way.place($0.box, size)) }))
        }
        let sizes = ConvertSizes(placed.flatMap { line in line.words.map { w, at in (high: at.high, said: w.size) } })
        var ways: [ConvertWay: [ConvertWord]] = [:]
        for (way, line) in placed {
            for (w, at) in line {
                let points = sizes.size(high: at.high, said: w.size, drawn: w.run?.size)
                let text = letters(w.range, page, all)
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

    /// Where the letters of [range] stand, in the page's own points: one box, or one for each line if the word goes on in the next.
    private static func boxes(_ range: NSRange, _ page: PDFPage, _ all: NSString, letters: CGFloat) -> [(NSRange, CGRect)] {
        guard let whole = box(range, page) else { return [] }
        if whole.height > letters * 1.8, range.length > 1 {
            let parts = (page.selection(for: range)?.selectionsByLine() ?? []).map { ($0.string ?? "", $0.bounds(for: page)) }
            // They say what they are, but not where in the text.
            if parts.count > 1, parts.map(\.0).joined() == all.substring(with: range) {
                var at = range.location
                return parts.map { text, box in
                    defer { at += text.utf16.count }
                    return (NSRange(location: at, length: text.utf16.count), box)
                }
            }
        }
        return [(range, whole)]
    }

    private static func box(_ range: NSRange, _ page: PDFPage) -> CGRect? {
        if let box = page.selection(for: range)?.bounds(for: page), !box.isNull, box.width > 0, box.height > 0 { return box }
        let box = (range.location..<NSMaxRange(range)).map(page.characterBounds).filter { $0.width > 0 && $0.height > 0 }.reduce(CGRect.null) { $0.union($1) }
        return box.isNull ? nil : box
    }

    /// By where the first and the last letter of a word stand.
    private static func direction(_ w: Found, _ page: PDFPage, _ all: NSString, _ shown: (CGRect) -> CGRect) -> ConvertWay {
        guard w.range.length > 2, let first = box(all.rangeOfComposedCharacterSequence(at: w.range.location), page).map(shown),
              let last = box(all.rangeOfComposedCharacterSequence(at: NSMaxRange(w.range) - 1), page).map(shown) else { return .along }
        let rtl = ConvertLayout.isRtl(all.substring(with: w.range)), dx = last.midX - first.midX, dy = last.midY - first.midY
        if abs(dy) > abs(dx) { return (dy < 0) != rtl ? .up : .down }
        return dx < 0 && !rtl ? .over : .along
    }

    // MARK: - Words

    /// What stands there. Hebrew and Arabic can be written in a PDF from either side: their letters are put in order by their places.
    private static func letters(_ range: NSRange, _ page: PDFPage, _ all: NSString) -> String {
        var text = all.substring(with: range)
        if ConvertLayout.isRtl(text) {
            var letters: [(String, CGFloat)] = []
            all.enumerateSubstrings(in: range, options: .byComposedCharacterSequences) { letter, at, _, _ in
                if let letter, let box = box(at, page) { letters.append((letter, box.midX)) }
            }
            if letters.count > 1 { text = ConvertLayout.word(letters.sorted { $0.1 < $1.1 }.map(\.0)) }
        }
        // Letters that are drawn as one, such as "fi", and the shapes of Arabic letters become the letters themselves.
        return String(String.UnicodeScalarView(text.unicodeScalars.flatMap { u -> [Unicode.Scalar] in
            switch u.value {
            case 0..<32, 0xAD, 0xFFFC: []
            case 0xFB00...0xFB06, 0xFB50...0xFDFF, 0xFE70...0xFEFC: Array(String(u).precomposedStringWithCompatibilityMapping.unicodeScalars)
            default: [u]
            }
        }))
    }

    private static func isBold(_ font: UIFont) -> Bool { font.fontDescriptor.symbolicTraits.contains(.traitBold) || EditPdfFont.isBold(font.fontName) }

    private static func hasUnseen(_ page: PDFPage) -> Bool {
        var resources: CGPDFDictionaryRef?, fonts: CGPDFDictionaryRef?, found = false
        guard let dict = page.pageRef?.dictionary, CGPDFDictionaryGetDictionary(dict, "Resources", &resources), let resources,
              CGPDFDictionaryGetDictionary(resources, "Font", &fonts), let fonts else { return false }
        CGPDFDictionaryApplyBlock(fonts, { _, object, _ in
            var font: CGPDFDictionaryRef?, name: UnsafePointer<CChar>?
            if CGPDFObjectGetValue(object, .dictionary, &font), let font, CGPDFDictionaryGetName(font, "BaseFont", &name), let name {
                let name = String(cString: name)
                found = found || unseen.contains(where: name.contains)
            }
            return !found
        }, nil)
        return found
    }
}
