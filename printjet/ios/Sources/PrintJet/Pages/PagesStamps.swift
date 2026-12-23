import Foundation

/// Where a number or the footer's lines stand between the page's edges.
enum PagesSide: String, CaseIterable, Identifiable {
    case left = "LEFT", centre = "CENTRE", right = "RIGHT"

    var id: String { rawValue }
    var title: String { rawValue.capitalized }
}

enum PagesFormat: String, CaseIterable, Identifiable {
    case plain = "PLAIN", page = "PAGE", of = "OF"

    var id: String { rawValue }

    func text(_ n: Int, of count: Int) -> String {
        switch self {
        case .plain: "\(n)"
        case .page: "Page \(n)"
        case .of: "Page \(n) of \(count)"
        }
    }
}

/// How letters look; [font] is the raw name of a PageFont.
struct PagesLetters: Hashable {
    var font = "SANS"
    var bold = false
    var italic = false
}

/**
 The page numbers: each page's place in the document. The size is 2500 times a letter's height as a
 part of the page's, so that it looks the same on every paper; the footer's is, too. The names in the
 note are those of PrintJet for Android.
 */
struct PagesNumbers: Hashable {
    static let sizes = 8...240
    /// A frame is 1 to 4 lines high, and its sides are at most this far from the page's edges, as a part of its width.
    static let mostLines = 4
    static let mostMargin = 0.3

    var format = PagesFormat.plain
    var size = 64
    var side = PagesSide.left
    var top = false
    var colour = Argb.black
    /// Also on the first page; the second is 2 either way.
    var first = true
    /// Its frame: how far from the left and right edge, and how many lines high. The number stands at the inner edge.
    var margin = 0.05
    var lines = 1

    init() {}

    /// Whatever [note] holds: within what the tool offers.
    init(note: JSON?) {
        guard let note else { return }
        format = note["format"]?.text.flatMap(PagesFormat.init) ?? format
        size = note.whole("size", in: Self.sizes) ?? size
        side = note["side"]?.text.flatMap(PagesSide.init) ?? side
        top = note["top"]?.flag ?? top
        colour = note.colour ?? colour
        first = note["first"]?.flag ?? first
        margin = note.part("margin", in: 0...Self.mostMargin) ?? margin
        lines = note.whole("lines", in: 1...Self.mostLines) ?? lines
    }

    var note: JSON {
        ["format": .string(format.rawValue), "size": .number(Double(size)), "side": .string(side.rawValue), "top": .bool(top),
         "color": .number(Double(colour.stored)), "first": .bool(first), "margin": .number(margin), "lines": .number(Double(lines))]
    }
}

/// One text at the bottom of every page.
struct PagesFooter: Hashable {
    static let leastWidth = 0.3
    /// Letters; four lines of the smallest take fewer.
    static let longest = 2000

    var text = ""
    var letters = PagesLetters()
    var size = 64
    var side = PagesSide.left
    var colour = Argb.black
    var first = true
    /// Its frame: where it starts and how wide it is, as parts of the page's width, and how many lines high. The text begins at its upper edge.
    var left = 0.05
    var width = 0.9
    var lines = 1

    var right: Double { left + width }
    /// A footer without text is none.
    var isEmpty: Bool { text.allSatisfy(\.isWhitespace) }

    init() {}

    init(note: JSON?) {
        guard let note else { return }
        text = String((note["text"]?.text ?? "").prefix(Self.longest))
        letters = PagesLetters(font: note["letters"]?.text ?? letters.font, bold: note["bold"]?.flag ?? false, italic: note["italic"]?.flag ?? false)
        size = note.whole("size", in: PagesNumbers.sizes) ?? size
        side = note["side"]?.text.flatMap(PagesSide.init) ?? side
        colour = note.colour ?? colour
        first = note["first"]?.flag ?? first
        lines = note.whole("lines", in: 1...PagesNumbers.mostLines) ?? lines
        let l = note.part("left", in: 0...1) ?? left
        frame(left: l, right: l + (note.part("width", in: 0...1) ?? width))
    }

    /// Moves the frame's left or right side: it stays wide enough, and near enough to the page's edges.
    mutating func frame(left l: Double? = nil, right r: Double? = nil) {
        let far = PagesNumbers.mostMargin, right = min(max(r ?? self.right, 1 - far), 1)
        left = min(max(l ?? left, 0), far)
        width = max(right - left, Self.leastWidth)
    }

    var note: JSON {
        ["text": .string(text), "letters": .string(letters.font), "bold": .bool(letters.bold), "italic": .bool(letters.italic), "size": .number(Double(size)),
         "side": .string(side.rawValue), "color": .number(Double(colour.stored)), "first": .bool(first), "left": .number(left), "width": .number(width), "lines": .number(Double(lines))]
    }
}

private extension JSON {
    func whole(_ key: String, in range: ClosedRange<Int>) -> Int? { part(key, in: Double(range.lowerBound)...Double(range.upperBound)).map { Int($0) } }
    func part(_ key: String, in range: ClosedRange<Double>) -> Double? { self[key]?.number.map { min(max($0, range.lowerBound), range.upperBound) } }
    var colour: Argb? { part("color", in: Double(Int32.min)...Double(UInt32.max)).map { Argb(stored: Int($0)) } }
}

/// One line on a page: its left end and baseline, in points from the page's left upper corner as shown.
struct PagesLine: Hashable {
    var text: String
    var x: Double
    var baseline: Double
    var width: Double
    var size: Double
    var colour: Argb
    var letters: PagesLetters
}

/// What stands on one page. Boxes are in points from its left upper corner.
struct PagesStamps: Equatable {
    var lines: [PagesLine] = []
    /// The frame of the page number, and the footer's.
    var numbers: PdfBox?
    var footer: PdfBox?
    /// Not all of the footer fits into its frame.
    var isCut = false
}

/// Sets page numbers and footers: the same lines for the screen and for the PDF.
struct PagesSetter {
    /// How wide a text is in letters 1 point high.
    var measure: (String, PagesLetters) -> Double

    static let edge = 0.03, leading = 1.2, ascent = 0.93
    /// How high letters of [size] are on a page of this height, in points.
    static func points(_ size: Int, _ height: Double) -> Double { Double(size) * height / 2500 }

    /// What stands on page [index] (from 0) of [count], of this [size] as shown.
    func on(_ index: Int, of count: Int, _ page: PdfSize, _ numbers: PagesNumbers?, _ footer: PagesFooter?) -> PagesStamps {
        let (w, h) = (page.width, page.height), edge = h * Self.edge
        var out = PagesStamps(), taken: PdfBox?
        if let n = numbers {
            let size = Self.points(n.size, h), line = size * Self.leading, letters = PagesLetters()
            func left(_ width: Double) -> Double {
                switch n.side {
                case .left: w * n.margin
                case .centre: (w - width) / 2
                case .right: w * (1 - n.margin) - width
                }
            }
            let top = n.top ? edge + line * Double(n.lines - 1) : h - edge - line * Double(n.lines)
            out.numbers = PdfBox(x0: w * n.margin, y0: n.top ? edge : top, x1: w * (1 - n.margin), y1: n.top ? top + line : h - edge)
            if index > 0 || n.first {
                let text = n.format.text(index + 1, of: count), width = measure(text, letters) * size
                out.lines.append(PagesLine(text: text, x: left(width), baseline: top + size * Self.ascent, width: width, size: size, colour: n.colour, letters: letters))
            }
            // The room the longest number takes: the footer is at one height on all pages.
            let widest = measure(n.format.text(count, of: count), letters) * size
            taken = n.top ? nil : PdfBox(x0: left(widest), y0: top, x1: left(widest) + widest, y1: top + line)
        }
        guard let f = footer, !f.isEmpty else { return out }
        let size = Self.points(f.size, h), line = size * Self.leading, room = f.width * w, start = f.left * w
        let (texts, isCut) = Self.wrap(f.text, most: f.lines) { fits($0, room / size, f.letters) }
        let placed = texts.map { text -> PagesLine in
            let width = measure(text, f.letters) * size, x = f.side == .left ? 0 : f.side == .centre ? (room - width) / 2 : room - width
            return PagesLine(text: text, x: start + x, baseline: 0, width: width, size: size, colour: f.colour, letters: f.letters)
        }
        let top = h - edge - line * Double(f.lines)
        let block = PdfBox(x0: placed.map(\.x).min() ?? start, y0: top, x1: placed.map { $0.x + $0.width }.max() ?? start, y1: top + line * Double(texts.count))
        // Above the page numbers where they would run into each other.
        let up = taken.flatMap { block.within($0) == nil ? nil : block.y1 - $0.y0 } ?? 0
        out.footer = PdfBox(x0: start, y0: top - up, x1: start + room, y1: h - edge - up)
        out.isCut = isCut
        if index > 0 || f.first {
            out.lines += placed.enumerated().map { i, l in
                var l = l
                l.baseline = top - up + line * Double(i) + size * Self.ascent
                return l
            }
        }
        return out
    }

    /// How many lines [footer] takes on a page of this size; at most 4.
    func lines(_ footer: PagesFooter, on page: PdfSize) -> Int {
        Self.wrap(footer.text, most: PagesNumbers.mostLines) { fits($0, footer.width * page.width / Self.points(footer.size, page.height), footer.letters) }.lines.count
    }

    /// How many letters of [text] fit into [width], in letters 1 point high.
    private func fits(_ text: ArraySlice<Character>, _ width: Double, _ letters: PagesLetters) -> Int {
        func fit(_ n: Int) -> Bool { measure(String(text.prefix(n)), letters) <= width }
        // Not all of a long text is measured for each of its lines.
        var least = 0, most = 32
        while most < text.count, fit(most) { (least, most) = (most, most * 2) }
        most = min(most, text.count)
        if fit(most) { return most }
        while most - least > 1 {
            let middle = (least + most) / 2
            if fit(middle) { least = middle } else { most = middle }
        }
        return least
    }

    /**
     [text] in at most [most] lines; a word that is too long is broken. [fits] says how many letters
     of a text fit into one line. [isCut] if there is more, which "…" then says.
     */
    static func wrap(_ text: String, most: Int, fits: (ArraySlice<Character>) -> Int) -> (lines: [String], isCut: Bool) {
        var lines: [[Character]] = []
        for paragraph in text.trimmingCharacters(in: .whitespacesAndNewlines).split(omittingEmptySubsequences: false, whereSeparator: \.isNewline) {
            var rest = Array(paragraph.split(whereSeparator: \.isWhitespace).joined(separator: " "))[...]
            while lines.count <= most {
                let n = fits(rest)
                if n >= rest.count {
                    lines.append(Array(rest))
                    break
                }
                let space = rest[...(rest.startIndex + n)].lastIndex(of: " ") ?? rest.startIndex
                let cut = space > rest.startIndex ? space : rest.startIndex + max(1, n)
                lines.append(Array(rest[..<cut]))
                rest = rest[cut...].drop { $0 == " " }
                if rest.isEmpty { break }
            }
            if lines.count > most { break }
        }
        guard lines.count > most else { return (lines.map { String($0) }, false) }
        var last = lines[most - 1]
        while !last.isEmpty, fits((last + ["…"])[...]) <= last.count { last.removeLast() }
        while last.last == " " { last.removeLast() }
        return (lines.prefix(most - 1).map { String($0) } + [String(last) + "…"], true)
    }
}

/// What PrintJet keeps in a page about what it put on it, for both apps.
struct PagesNote: Equatable {
    var numbers: PagesNumbers?
    var footer: PagesFooter?
    var back: PagesBack?

    var isEmpty: Bool { numbers == nil && footer == nil && back == nil }

    init(numbers: PagesNumbers?, footer: PagesFooter?, back: PagesBack?) { (self.numbers, self.footer, self.back) = (numbers, footer, back) }

    init?(_ text: String?) {
        guard let said = text.flatMap({ try? JSON(parsing: Data($0.utf8)) }) else { return nil }
        numbers = said["numbering"].map { PagesNumbers(note: $0) }
        footer = said["footer"].map { PagesFooter(note: $0) }
        back = PagesBack(note: said["back"]?.text)
    }

    var text: String {
        let all: [(String, JSON?)] = [("numbering", numbers?.note), ("footer", footer?.note), ("back", back.map { .string($0.note) })]
        return String(decoding: JSON.object(all.compactMap { key, value in value.map { JSON.Member(key: key, value: $0) } }).data, as: UTF8.self)
    }
}

/// A watermark that PrintJet put on a document: pages that are added get it, too.
struct PagesMark: Hashable {
    var text: String
    var letters: PagesLetters
    var colour: Argb
    var size: Double
    var opacity: Double
    var spacing: Double
    /// On all pages, not only on some.
    var isEverywhere: Bool

    static let angle = 45.0

    /// The note comes from a PDF, which may hold anything: within what the tool itself offers. With a spacing below 0, `places` would never end.
    init?(note: String) {
        guard let said = try? JSON(parsing: Data(note.utf8)), let text = said["text"]?.text?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty,
              let size = said.part("size", in: 12...144), let opacity = said.part("opacity", in: 0.05...1), let spacing = said.part("spacing", in: 5...200) else { return nil }
        let font = said["face"]?.text ?? "SANS"
        self.text = text
        letters = PagesLetters(font: font, bold: ["SANS", "SERIF", "MONO"].contains(font))
        colour = said.colour ?? .black
        (self.size, self.opacity, self.spacing) = (size, opacity, spacing)
        isEverywhere = said["all"]?.flag ?? true
    }

    var note: String {
        let said: JSON = ["text": .string(text), "face": .string(letters.font), "color": .number(Double(colour.stored)), "size": .number(size),
                          "opacity": .number(opacity), "spacing": .number(spacing), "all": .bool(isEverywhere)]
        return String(decoding: said.data, as: UTF8.self)
    }

    /**
     The middles of the repeated text on a page, for text of the size [tile] that is turned by 45
     degrees: rows over a square as wide as the page's diagonal, every other one half a step to the side.
     */
    func places(on page: PdfSize, _ tile: PdfSize) -> [(x: Double, y: Double)] {
        let (w, h) = (page.width, page.height), side = hypot(w, h), reach = hypot(tile.width, tile.height) / 2, turn = Self.angle * .pi / 180
        let stepX = tile.width + 2 * spacing, stepY = tile.height + spacing
        var out: [(x: Double, y: Double)] = [], row = 0
        while Double(row) * stepY < side {
            var left = row % 2 == 0 ? 0 : -stepX / 2
            while left < side {
                let dx = left + tile.width / 2 - side / 2, dy = Double(row) * stepY + tile.height / 2 - side / 2
                let x = w / 2 + dx * cos(turn) - dy * sin(turn), y = h / 2 + dx * sin(turn) + dy * cos(turn)
                if x > -reach, x < w + reach, y > -reach, y < h + reach { out.append((x, y)) }
                left += stepX
            }
            row += 1
        }
        return out
    }
}
