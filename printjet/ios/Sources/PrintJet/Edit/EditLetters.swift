import Foundation

/// How letters look.
struct EditLetters: Hashable, Codable {
    var font = PageFont.sans
    var bold = false
    var italic = false
    /// In points on the page.
    var size: CGFloat = 16
    var colour = Argb.black
}

/// The letters from [from] up to [to] of a text (counted as UIKit does, in UTF-16) that look different from the rest of it.
struct EditSpan: Hashable, Codable {
    var from: Int
    var to: Int
    var letters: EditLetters
}

extension EditWords {
    /// Before every line of a list; it is part of the text, so other programs and the clipboard have it too.
    static let dot = "• "
    private static let newLine: UInt16 = 10

    var count: Int { text.utf16.count }

    private var each: [EditLetters] {
        var all = [EditLetters](repeating: letters, count: count)
        for s in spans { for i in s.from..<max(s.from, min(s.to, all.count)) { all[i] = s.letters } }
        return all
    }

    /// This text with one look for each of its letters; if they are all the same, it is the text's.
    private func looking(_ each: [EditLetters]) -> EditWords {
        var new = self
        new.spans = []
        guard let first = each.first else { return new }
        if each.allSatisfy({ $0 == first }) {
            new.letters = first
            return new
        }
        var each = each
        // Both halves of a sign such as 😀 look the same, or it couldn't be drawn.
        for (i, c) in text.utf16.enumerated() where i > 0 && UTF16.isTrailSurrogate(c) { each[i] = each[i - 1] }
        for (i, l) in each.enumerated() {
            if let last = new.spans.last, last.to == i, last.letters == l { new.spans[new.spans.count - 1].to = i + 1 } else if l != letters { new.spans.append(EditSpan(from: i, to: i + 1, letters: l)) }
        }
        return new
    }

    /// The looks there are in [range], or before the cursor if that is empty; everywhere if left out.
    func looks(_ range: Range<Int>? = nil) -> [EditLetters] {
        if spans.isEmpty || text.isEmpty { return [letters] }
        let each = each, range = (range ?? 0..<count).clamped(to: 0..<count)
        if range.isEmpty { return [each[min(each.count - 1, max(0, range.lowerBound - 1))]] }
        return each[range].reduce(into: []) { out, l in if !out.contains(l) { out.append(l) } }
    }

    /// Changes the look in [range], or of the whole text if that is empty or left out.
    func changed(_ range: Range<Int>? = nil, _ by: (EditLetters) -> EditLetters) -> EditWords {
        if let range, !range.isEmpty { return looking(each.enumerated().map { range.contains($0) ? by($1) : $1 }) }
        var new = self
        new.letters = by(letters)
        return new.looking(each.map(by))
    }

    /// All of it [k] times as large.
    func scaled(_ k: CGFloat) -> EditWords {
        var new = self
        new.letters.size *= k
        for i in spans.indices { new.spans[i].letters.size *= k }
        return new
    }

    /// Now it says [text]: what was typed looks like the letters before it, or like those it took the place of.
    func retyped(_ text: String) -> EditWords {
        var new = self
        new.text = text
        if spans.isEmpty { return new }
        let was = Array(self.text.utf16), now = Array(text.utf16), each = each
        let start = zip(was, now).prefix { $0 == $1 }.count
        let end = zip(was[start...].reversed(), now[start...].reversed()).prefix { $0 == $1 }.count
        let gone = was.count - end - start, at = gone > 0 ? start : max(0, start - 1)
        let like = each.indices.contains(at) ? each[at] : letters
        new.spans = []
        return new.looking(each.prefix(start) + [EditLetters](repeating: like, count: now.count - end - start) + each.suffix(end))
    }

    // MARK: - Lists

    /// Where the lines that [range] touches begin; all lines if that is only a cursor.
    private func lineStarts(_ range: Range<Int>?) -> [Int] {
        let starts = [0] + text.utf16.enumerated().filter { $1 == Self.newLine }.map { $0.offset + 1 }
        guard let range, !range.isEmpty else { return starts }
        return starts.enumerated().filter { i, s in s < range.upperBound && (i + 1 < starts.count ? starts[i + 1] : count + 1) > range.lowerBound }.map(\.element)
    }

    private func hasDot(_ at: Int) -> Bool { text.utf16.dropFirst(at).starts(with: Self.dot.utf16) }

    func isList(_ range: Range<Int>? = nil) -> Bool { lineStarts(range).allSatisfy(hasDot) }

    /// Lines with a dot before each, or without. Also gives where a place in the old text is now.
    func listed(_ on: Bool, _ range: Range<Int>? = nil) -> (words: EditWords, moved: (Int) -> Int) {
        let at = lineStarts(range).filter { hasDot($0) != on }, dot = Array(Self.dot.utf16)
        var text = Array(self.text.utf16), each = each
        for s in at.reversed() {
            if on {
                text.insert(contentsOf: dot, at: s)
                each.insert(contentsOf: [EditLetters](repeating: each.indices.contains(s) ? each[s] : letters, count: dot.count), at: s)
            } else {
                text.removeSubrange(s..<(s + dot.count))
                each.removeSubrange(s..<(s + dot.count))
            }
        }
        var new = self
        new.text = String(decoding: text, as: UTF16.self)
        if !spans.isEmpty { new = new.looking(each) }
        return (new, { p in p + at.reduce(0) { $0 + (on ? ($1 <= p ? dot.count : 0) : -min(dot.count, max(0, p - $1))) } })
    }

    /**
     After a new line was begun at [cursor] of a list, which made [old] into [new]: that one gets a dot,
     too, and a line with nothing but a dot ends the list. Gives the text and where the cursor is then;
     nil if it is none of that.
     */
    static func nextInList(_ old: String, _ new: String, _ cursor: Int) -> (text: String, cursor: Int)? {
        let was = Array(old.utf16), now = Array(new.utf16), dot = Array(Self.dot.utf16)
        guard now.count == was.count + 1, (1...now.count).contains(cursor), now[cursor - 1] == newLine, Array(now[..<(cursor - 1)] + now[cursor...]) == was else { return nil }
        let start = (was[..<(cursor - 1)].lastIndex(of: newLine) ?? -1) + 1
        guard was[start...].starts(with: dot) else { return nil }
        func text(_ all: some Sequence<UInt16>) -> String { String(decoding: Array(all), as: UTF16.self) }
        if Array(was[start..<max(start, cursor - 1)]) == dot { return (text(was[..<start] + was[(cursor - 1)...]), start) }
        return cursor - 1 < start + dot.count ? nil : (text(now[..<cursor] + dot + now[cursor...]), cursor + dot.count)
    }

    /// [saved] at the cursor, or in the place of what is selected; and where the cursor then stands.
    func with(_ saved: String, at range: Range<Int>) -> (words: EditWords, cursor: Int) {
        let was = Array(text.utf16), range = range.clamped(to: 0..<was.count)
        let new = String(decoding: Array(was[..<range.lowerBound]) + Array(saved.utf16) + Array(was[range.upperBound...]), as: UTF16.self)
        return (retyped(new), range.lowerBound + saved.utf16.count)
    }
}

extension String {
    /// The text runs from right to left: so say its first letters.
    var runsLeft: Bool { unicodeScalars.first { $0.properties.isAlphabetic }?.runsLeft == true }

    /**
     A line as it is read, from its letters in the order in which they stand on the page from left to
     right: Hebrew and Arabic are turned round, numbers and Latin words in them are not.
     */
    var asRead: String {
        let all = Array(unicodeScalars), left = all.map(\.runsLeft)
        guard left.contains(true) else { return self }
        /// +1 for what runs to the left, -1 to the right, 0 for signs and spaces, which go with what is around them.
        var way = zip(all, left).map { s, l in l ? 1 : s.properties.isAlphabetic || s.properties.numericType != nil ? -1 : 0 }
        let base = way.filter { $0 == 1 }.count > zip(all, way).filter { $1 == -1 && $0.properties.isAlphabetic }.count ? 1 : -1
        var i = 0
        while i < way.count {
            guard way[i] == 0 else { i += 1; continue }
            var j = i
            while j < way.count, way[j] == 0 { j += 1 }
            let both = i > 0 && j < way.count && way[i - 1] == way[j] ? way[j] : base
            for k in i..<j { way[k] = both }
            i = j
        }
        var runs: [[Unicode.Scalar]] = [], ways: [Int] = []
        for (s, w) in zip(all, way) {
            if ways.last == w { runs[runs.count - 1].append(s) } else {
                runs.append([s])
                ways.append(w)
            }
        }
        // Accents stay behind their letter.
        func back(_ run: [Unicode.Scalar]) -> [Unicode.Scalar] { String(String.UnicodeScalarView(run)).reversed().flatMap { $0.unicodeScalars.map { Self.brackets[$0] ?? $0 } } }
        let read = zip(runs, ways).map { $1 == 1 ? back($0) : $0 }
        return String(String.UnicodeScalarView((base == 1 ? read.reversed() : read).flatMap { $0 }))
    }

    private static let brackets: [Unicode.Scalar: Unicode.Scalar] = ["(": ")", ")": "(", "[": "]", "]": "[", "{": "}", "}": "{", "<": ">", ">": "<", "«": "»", "»": "«"]
}

extension Unicode.Scalar {
    /// Hebrew, Arabic and the scripts beside them.
    fileprivate var runsLeft: Bool { (0x0590...0x08FF).contains(value) && properties.isAlphabetic || (0xFB1D...0xFDFF).contains(value) || (0xFE70...0xFEFC).contains(value) }
}

extension PageFont {
    /**
     The one that comes closest to a PDF's own font, by its name; [serif] is what the font says
     about itself. "Roman" and "Book" only mean the normal weight in many families without serifs.
     */
    static func like(_ name: String, serif: Bool = false) -> PageFont {
        let n = name.lowercased()
        func any(_ parts: String...) -> Bool { parts.contains { n.contains($0) } }
        if any("courier", "mono", "consol", "typewriter", "cmtt") { return .mono }
        if any("calibri", "carlito", "lato", "officesans") { return .officeSans }
        if any("cambria", "caladea", "officeserif") { return .officeSerif }
        if any("sans", "helvetica", "arial", "frutiger", "univers", "avenir", "gotham", "gothic", "futura", "cmss", "verdana", "roboto", "grotesk") { return .sans }
        if any("times", "serif", "georgia", "garamond", "newroman", "palatino", "bookman", "bookantiqua", "minion", "nimbusrom", "cmr", "cmb", "cmti", "cmsl", "sfrm", "century", "tinos") { return .serif }
        return serif ? .serif : .sans
    }
}
