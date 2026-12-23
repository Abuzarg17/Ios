import Foundation

/// A sentence of a [ListenScript]: its place in the text, and the page and paragraph it is on (from 0).
struct ListenSentence: Equatable {
    var start: Int
    var end: Int
    var page: Int
    var paragraph: Int
}

/**
 A document's text the way it is read aloud: lines joined to paragraphs, cut into sentences.
 Places in it are counted in UTF-16, as the phone's voice counts them. The voice doesn't tell
 beforehand how long it needs, so all times are estimates from the letters, at normal speed.
 */
final class ListenScript: Sendable {
    let text: String
    let sentences: [ListenSentence]
    /// The sentences of each paragraph.
    let paragraphs: [[ListenSentence]]

    private let units: [UInt16]
    /// Seconds from the beginning to each place.
    private let times: [Double]

    var count: Int { units.count }
    var seconds: Double { times[count] }

    init(pages: [String]) {
        var units: [UInt16] = []
        var paragraphs: [[ListenSentence]] = []
        for (page, words) in pages.enumerated() {
            for p in Self.paragraphs(words) {
                if !units.isEmpty { units.append(Self.newLine) }
                let from = units.count, own = Array(p.utf16)
                units += own
                paragraphs.append(Self.cut(own).map { ListenSentence(start: from + $0.lowerBound, end: from + $0.upperBound, page: page, paragraph: paragraphs.count) })
            }
        }
        var times = [0.0]
        times.reserveCapacity(units.count + 1)
        for u in units { times.append(times[times.count - 1] + Self.seconds(u)) }
        self.units = units
        self.times = times
        self.paragraphs = paragraphs
        sentences = paragraphs.flatMap { $0 }
        text = String(decoding: units, as: UTF16.self)
    }

    func words(_ start: Int, _ end: Int) -> String { String(decoding: units[start..<end], as: UTF16.self) }

    // MARK: - Places and times

    func seconds(at place: Int) -> Double { times[min(max(0, place), count)] }

    func place(at seconds: Double) -> Int { min(Self.first(times.count) { times[$0] >= seconds }, count) }

    /// The number of the sentence at [place], or of the next one if it is between two; the last one at the end. -1 if there is none.
    func sentence(at place: Int) -> Int { min(Self.first(sentences.count) { sentences[$0].end > place }, sentences.count - 1) }

    /// Where page [number] begins, from 0, or the next one with words on it; the beginning if there is none.
    func place(ofPage number: Int) -> Int { sentences.first { $0.page >= number }?.start ?? 0 }

    /// The beginning of the word at [place]: reading can start there.
    func word(at place: Int) -> Int {
        guard place < count, !sentences.isEmpty else { return count }
        let first = sentences[sentence(at: place)].start
        if place <= first { return first }
        let least = max(first, place - Self.longestWord)
        if let space = (least...place).last(where: { units[$0] == Self.space }) { return space + 1 }
        // Chinese and Japanese have no spaces: any character will do, but not half of one.
        return least == first ? first : UTF16.isTrailSurrogate(units[place]) ? place - 1 : place
    }

    /// The first number below [count] for which [so] holds, if it holds for all after it; [count] if for none.
    private static func first(_ count: Int, _ so: (Int) -> Bool) -> Int {
        var low = 0, high = count
        while low < high {
            let middle = (low + high) / 2
            if so(middle) { high = middle } else { low = middle + 1 }
        }
        return low
    }

    private static let space: UInt16 = 32, newLine: UInt16 = 10
    private static let longestWord = 30

    /// About 150 words a minute, and a moment after a sentence.
    private static func seconds(_ u: UInt16) -> Double {
        switch u {
        case newLine: 0.4
        case 0x2E, 0x21, 0x3F, 0x3A, 0x3B: 0.3
        case ..<0x1100: 0.065
        case 0x3002, 0xFF01, 0xFF1F: 0.4
        default:
            switch Unicode.Scalar(u).flatMap(ListenWriting.init) {
            case .han, .hangul: 0.21
            case .kana: 0.14
            default: 0.065
            }
        }
    }

    // MARK: - Paragraphs

    /// Lines up to this long may have been broken to fit a page.
    private static let pageWidth = 130

    private static func rule(_ pattern: String) -> NSRegularExpression { try! NSRegularExpression(pattern: pattern) }

    private static let unspeakable = rule(#"[\u0000-\u0008\u000E-\u001F\u200B\uFEFF\uFFFD]"#)
    /// The dots of a table of contents, lines to write on.
    private static let rules = rule(#"([.·_=*\-–—…~#])\1{3,}|(?:\. ?){4,}"#)
    private static let spaces = rule(#"[ \t\u00A0\u2000-\u200A\u202F\u3000]+"#)
    /// The first line of a point in a list.
    private static let point = rule(#"^(?:[•●▪◦‣*–-] ?|\(?\d{1,3}[.)] |[a-zA-Z]\) )"#)

    private static func swap(_ rule: NSRegularExpression, in s: String, for new: String) -> String {
        rule.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: s.utf16.count), withTemplate: new)
    }

    private static func has(_ rule: NSRegularExpression, _ s: String) -> Bool {
        rule.firstMatch(in: s, range: NSRange(location: 0, length: s.utf16.count)) != nil
    }

    /// What was broken into lines to fit a page, put together again.
    static func paragraphs(_ page: String) -> [String] {
        let lines = swap(unspeakable, in: page, for: "")
            .replacingOccurrences(of: "\r\n", with: "\n")
            .components(separatedBy: .newlines)
            .map { swap(spaces, in: swap(rules, in: $0, for: " "), for: " ").trimmingCharacters(in: .whitespaces) }
        let lengths = lines.map(\.count).filter { $0 > 0 }.sorted()
        let width = lengths.isEmpty ? 0 : lengths[min(lengths.count * 9 / 10, lengths.count - 1)]
        var found: [String] = [], now = "", last = ""
        func end() {
            // Something to say, not only a dash or a bullet.
            if now.contains(where: { $0.isLetter || $0.isNumber }) { found.append(now.replacingOccurrences(of: "\u{AD}", with: "")) }
            now = ""
        }
        for line in lines {
            // A sentence that ends well before the edge ends its paragraph: a PDF's text has no empty lines.
            let room = last.last.map { ".!?:。".contains($0) } == true ? 0.9 : 0.6
            if line.isEmpty || width > pageWidth || Double(last.count) < Double(width) * room || has(point, line) { end() }
            if let before = now.last, let next = line.first {
                let hyphen = "-\u{AD}\u{2010}".contains(before) && now.dropLast().last?.isLetter == true
                if hyphen, next.isLowercase { now.removeLast() } else if !hyphen, !(isWide(before) && isWide(next)) { now += " " }
            }
            now += line
            last = line
        }
        end()
        return found
    }

    /// Written without spaces between words.
    private static func isWide(_ c: Character) -> Bool {
        switch c.unicodeScalars.first?.value ?? 0 {
        case 0x2E80...0x9FFF, 0xF900...0xFAFF, 0xFF00...0xFFEF, 0x20000...0x3FFFF: true
        default: false
        }
    }

    // MARK: - Sentences

    /// Longer ones are cut: a mark over half a page shows nothing.
    private static let longestSentence = 600

    /// "Dr. ", "No. ", "J. ", "1. ": no end of a sentence.
    private static let short = rule(#"(?:^|[\s(])(?:\p{Lu}\p{Ll}{0,2}|\d{1,2})\.\s*$"#)

    /// The space after a sentence isn't part of it.
    private static func cut(_ p: [UInt16]) -> [Range<Int>] {
        var found: [Range<Int>] = [], start = 0
        func add(_ end: Int) {
            var last = end
            while last > start, p[last - 1] == space { last -= 1 }
            if last > start { found.append(start..<last) }
            start = end
        }
        for end in ends(p) {
            let piece = String(decoding: p[start..<end], as: UTF16.self)
            if end < p.count, !piece.contains(where: \.isLetter) || has(short, piece) { continue }
            while end - start > longestSentence { add(pause(p, start)) }
            add(end)
        }
        return found
    }

    /// Where a sentence longer than [longestSentence] can be cut: after a comma, else between words.
    private static func pause(_ p: [UInt16], _ start: Int) -> Int {
        let most = start + longestSentence, half = start + longestSentence / 2..<most
        // , ; ， 、
        var at = (half.last { [0x2C, 0x3B, 0xFF0C, 0x3001].contains(p[$0]) } ?? half.last { p[$0] == space }).map { $0 + 1 } ?? most
        if UTF16.isTrailSurrogate(p[at]) { at -= 1 }
        while at < p.count - 1, p[at] == space { at += 1 }
        return at
    }

    /**
     Where sentences end, with the space after them, and the end of the text. Unicode's rules in
     short: a full stop needs a space behind it and no small letter after that; ! and ? need the
     space; those of writings without spaces need nothing.
     */
    private static func ends(_ p: [UInt16]) -> [Int] {
        var found: [Int] = [], i = 0
        while i < p.count {
            guard let mark = Mark(p[i]) else { i += 1; continue }
            var wide = mark == .wide, dot = mark == .dot
            i += 1
            while i < p.count {
                if let more = Mark(p[i]) {
                    wide = wide || more == .wide
                    dot = dot && more == .dot
                } else if !closing.contains(p[i]) { break }
                i += 1
            }
            let spaced = i < p.count && p[i] == space
            while i < p.count, p[i] == space { i += 1 }
            guard i < p.count, wide || spaced else { continue }
            let next = Unicode.Scalar(p[i])
            if dot, next?.properties.isLowercase == true { continue }
            // , : ; -
            if [0x2C, 0x3A, 0x3B, 0x2D].contains(p[i]) { continue }
            found.append(i)
        }
        return found + (p.isEmpty ? [] : [p.count])
    }

    private enum Mark {
        case dot, mark, wide

        init?(_ u: UInt16) {
            switch u {
            case 0x2E, 0x2026: self = .dot
            // ! ? and those of Arabic, Urdu, Hindi, Armenian, Ethiopic, Khmer and Burmese.
            case 0x21, 0x3F, 0x061F, 0x06D4, 0x0964, 0x0965, 0x0589, 0x1362, 0x17D4, 0x104B: self = .mark
            case 0x3002, 0xFF01, 0xFF1F, 0xFF61: self = .wide
            default: return nil
            }
        }
    }

    /// " ' ) ] » › ’ ” “ 」 』 ） 】
    private static let closing: Set<UInt16> = [0x22, 0x27, 0x29, 0x5D, 0xBB, 0x203A, 0x2019, 0x201D, 0x201C, 0x300D, 0x300F, 0xFF09, 0x3011]
}
