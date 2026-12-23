import Foundation

/// A place on a page as it is shown: parts of its width and height, from the top left.
struct TextBox: Hashable {
    var left, top, right, bottom: Double

    init(_ left: Double, _ top: Double, _ right: Double, _ bottom: Double) { (self.left, self.top, self.right, self.bottom) = (left, top, right, bottom) }

    init(_ r: CGRect) { self.init(r.minX, r.minY, r.maxX, r.maxY) }

    /// A place in a PDF's own points, from below, on a page that shows [box] of itself, turned by [turn] clockwise.
    init(_ r: CGRect, on box: CGRect, turn: Int) {
        guard box.width > 0, box.height > 0 else { self = .page; return }
        let left = (r.minX - box.minX) / box.width, right = (r.maxX - box.minX) / box.width, top = (box.maxY - r.maxY) / box.height, bottom = (box.maxY - r.minY) / box.height
        switch (turn % 360 + 360) % 360 {
        case 90: self.init(1 - bottom, left, 1 - top, right)
        case 180: self.init(1 - right, 1 - bottom, 1 - left, 1 - top)
        case 270: self.init(top, 1 - right, bottom, 1 - left)
        default: self.init(left, top, right, bottom)
        }
    }

    var width: Double { right - left }
    var height: Double { bottom - top }
    var rect: CGRect { CGRect(x: left, y: top, width: width, height: height) }

    static let page = TextBox(0, 0, 1, 1)

    /// The smallest that has all of [boxes] in it.
    static func around(_ boxes: some Collection<TextBox>) -> TextBox {
        guard let first = boxes.first else { return page }
        return boxes.dropFirst().reduce(first) { TextBox(min($0.left, $1.left), min($0.top, $1.top), max($0.right, $1.right), max($0.bottom, $1.bottom)) }
    }

    /// Width and height exchanged.
    var turned: TextBox { TextBox(top, left, bottom, right) }
}

/// Kept as four numbers.
extension TextBox: Codable {
    init(from decoder: any Decoder) throws {
        var c = try decoder.unkeyedContainer()
        self.init(try c.decode(Double.self), try c.decode(Double.self), try c.decode(Double.self), try c.decode(Double.self))
    }

    func encode(to encoder: any Encoder) throws {
        var c = encoder.unkeyedContainer()
        // Finer than any screen or printer; a page of numbers with 17 digits each would be four times as long.
        for n in [left, top, right, bottom] { try c.encode((n * 100_000).rounded() / 100_000) }
    }
}

/// Where a page's text comes from; the PDF's own can be seen on the page, or lie unseen over a scan.
enum TextSource: String, Codable { case phone, ai, seen, unseen }

/// A line of text; more than one if the user typed them. [hand]: written by hand, as the AI saw it.
struct TextPiece: Hashable, Codable, Identifiable {
    var id: Int
    var box: TextBox
    var text: String
    var hand = false
}

/// A piece of a page's text in its place. Its id is its own among the page's.
enum TextPart: Hashable, Identifiable {
    case piece(TextPiece)
    case table(TextTable)

    var id: Int {
        switch self {
        case .piece(let p): p.id
        case .table(let t): t.id
        }
    }

    var box: TextBox {
        switch self {
        case .piece(let p): p.box
        case .table(let t): t.box
        }
    }

    /// As plain text; the cells of a table are parted by tabs.
    var plain: String {
        switch self {
        case .piece(let p): p.text
        case .table(let t): t.plain
        }
    }
}

extension TextPart: Codable {
    private enum Key: CodingKey { case cells }

    init(from decoder: any Decoder) throws {
        let isTable = try decoder.container(keyedBy: Key.self).contains(.cells)
        self = isTable ? .table(try TextTable(from: decoder)) : .piece(try TextPiece(from: decoder))
    }

    func encode(to encoder: any Encoder) throws {
        switch self {
        case .piece(let p): try p.encode(to: encoder)
        case .table(let t): try t.encode(to: encoder)
        }
    }
}

/// What one page says. [sure] is how well it was read, 0 to 1.
struct TextPage: Hashable, Codable {
    var parts: [TextPart]
    var source: TextSource
    var sure = 1.0

    var text: String { parts.map(\.plain).filter { !$0.isBlank }.joined(separator: "\n") }

    var isEmpty: Bool { parts.allSatisfy { $0.plain.isBlank } }

    var handwritten: Bool {
        parts.contains { if case .piece(let p) = $0 { p.hand && !p.text.isBlank } else { false } }
    }

    func with(_ part: TextPart) -> TextPage {
        var out = self
        if let i = parts.firstIndex(where: { $0.id == part.id }) { out.parts[i] = part }
        return out
    }

    func without(_ id: Int) -> TextPage {
        var out = self
        out.parts.removeAll { $0.id == id }
        return out
    }

    /// One line in its place. [fills]: the text is as wide as [box]; otherwise it only begins there.
    struct Placed: Hashable {
        var text: String
        var box: TextBox
        var fills: Bool
    }

    /// Every line of text with its place, for the unseen text of a PDF.
    var placed: [Placed] {
        parts.flatMap { part -> [Placed] in
            switch part {
            case .piece(let p): Self.lines(p.text, p.box, true)
            case .table(let t): t.cells.flatMap { c in c.at.map { Self.lines(c.text, $0, true) } ?? Self.lines(c.text, t.box(of: c), false) }
            }
        }
    }

    private static func lines(_ text: String, _ box: TextBox, _ fills: Bool) -> [Placed] {
        let lines = text.textLines, each = box.height / Double(lines.count)
        return lines.enumerated().compactMap { i, line in
            let line = line.trimmingCharacters(in: .whitespaces)
            return line.isEmpty ? nil : Placed(text: line, box: TextBox(box.left, box.top + Double(i) * each, box.right, box.top + Double(i + 1) * each), fills: fills)
        }
    }
}

extension Collection where Element == TextPage? {
    /// All the pages' text, with an empty line between pages.
    var joined: String { compactMap { $0?.text }.filter { !$0.isBlank }.joined(separator: "\n\n") }
}

extension String {
    /// Its lines, whatever ends them; at least one.
    var textLines: [String] { split(omittingEmptySubsequences: false, whereSeparator: \.isNewline).map(String.init) }
}

/**
 The text of a document as it lies beside its file in My files (LibraryStore.side), so that it isn't
 read twice, and search finds the document by what it says. With places, page by page; a page that
 isn't read yet is nil.
 */
struct TextKept: Codable {
    private static let name = "text.json"

    var layout: [TextPage?]

    /// The pages read so far; nil if none was. Blocking.
    static func layout(in side: URL) -> [TextPage?]? {
        guard let data = try? Data(contentsOf: side.appendingPathComponent(name)) else { return nil }
        return (try? JSONDecoder().decode(TextKept.self, from: data))?.layout
    }

    /// The document's text, page by page, if every page has been read. Blocking.
    static func known(in side: URL) -> [String]? {
        guard let pages = layout(in: side), !pages.isEmpty, !pages.contains(where: { $0 == nil }) else { return nil }
        return pages.map { $0?.text ?? "" }
    }

    /// What is kept as [old], with what was read meanwhile where that has nothing: something better may have come there since.
    static func filled(_ old: [TextPage?]?, with new: [TextPage?]) -> [TextPage?] {
        guard let old, old.count == new.count else { return new }
        return zip(old, new).map { $0 ?? $1 }
    }

    static func data(_ pages: [TextPage?]) throws -> Data { try JSONEncoder().encode(TextKept(layout: pages)) }

    static func write(_ data: Data, in side: URL) throws { try data.write(to: side.appendingPathComponent(name), options: .atomic) }

    static func keep(_ pages: [TextPage?], in side: URL) throws { try write(data(pages), in: side) }

    /**
     Takes what was read along to a file made from the document, from its side folder [from] into the new one [to].
     [pages]: which of the old pages each new one is, nil for one from elsewhere or one with something covered; left out,
     they are the same. [anew]: new pages that say something else now, or stand another way. Those are read again.
     */
    static func follow(_ from: URL, to: URL, pages: [Int?]? = nil, anew: Set<Int> = []) throws {
        guard let old = layout(in: from) else { return }
        let new = (pages ?? Array(old.indices)).enumerated().map { i, was in was.flatMap { !anew.contains(i) && old.indices.contains($0) ? old[$0] : nil } }
        guard new.contains(where: { $0 != nil }) else { return }
        try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true)
        try keep(new, in: to)
    }
}
