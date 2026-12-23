import Foundation

/// A page of one of the PDFs the tool has open, counted from 0, and its size as shown, in points.
struct PagesPart: Hashable {
    var file: URL
    var index: Int
    var width: Double
    var height: Double
}

/// Paper sizes for a page. The raw names are those of Android.
enum PagesSize: String, CaseIterable, Identifiable {
    case a4 = "A4", a5 = "A5", card = "CARD", letter = "LETTER", legal = "LEGAL"

    var id: String { rawValue }

    var title: String {
        switch self {
        case .a4: "A4"
        case .a5: "A5"
        case .card: "Business card"
        case .letter: "Letter"
        case .legal: "Legal"
        }
    }

    /// In points, upright.
    var upright: PdfSize {
        let (w, h) = switch self {
        case .a4: (8.27, 11.69)
        case .a5: (5.83, 8.27)
        case .card: (2.25, 3.75)
        case .letter: (8.5, 11.0)
        case .legal: (8.5, 14.02)
        }
        return PdfSize(width: w * 72, height: h * 72)
    }

    /// Upright or lying, as a page of this shape is.
    func like(_ size: PdfSize) -> PdfSize { size.width > size.height ? PdfSize(width: upright.height, height: upright.width) : upright }
}

/**
 What is left of a page, in points of the page as its file has it, from its left upper corner. A
 straight frame only hides the rest, and the text stays. For a tilted one [flat] is the
 straightened picture, a page of its own.
 */
struct PagesCrop: Hashable {
    var corners: Corners
    var flat: PagesPart?

    /// A frame drawn by hand is never quite straight: this much of a side's length is taken as such.
    private static let straight: CGFloat = 0.02

    static func isStraight(_ c: Corners) -> Bool {
        func level(_ a: CGPoint, _ b: CGPoint) -> Bool { abs(a.y - b.y) <= straight * abs(a.x - b.x) }
        func upright(_ a: CGPoint, _ b: CGPoint) -> Bool { abs(a.x - b.x) <= straight * abs(a.y - b.y) }
        return level(c.topLeft, c.topRight) && level(c.bottomLeft, c.bottomRight) && upright(c.topLeft, c.bottomLeft) && upright(c.topRight, c.bottomRight)
    }

    /// Whether [c] takes in all of a page of this size.
    static func isWhole(_ c: Corners, of page: PagesPart) -> Bool {
        let b = c.box
        return b.minX < 1 && b.minY < 1 && b.maxX > page.width - 1 && b.maxY > page.height - 1
    }

    var box: PdfBox { PdfBox(x0: corners.box.minX, y0: corners.box.minY, x1: corners.box.maxX, y1: corners.box.maxY) }
}

extension Corners {
    /// The same frame after the page, of this [size], was turned clockwise by 0, 90, 180 or 270 degrees.
    func turned(_ by: Int, in size: CGSize) -> Corners {
        if by % 360 == 0 { return self }
        return Corners([bottomLeft, topLeft, topRight, bottomRight].map { CGPoint(x: size.height - $0.y, y: $0.x) }).turned(by - 90, in: CGSize(width: size.height, height: size.width))
    }
}

/// The papers behind a page. The raw names stand in the notes of PrintJet's PDFs, on Android too.
enum PagesSheet: String, CaseIterable, Identifiable {
    case book = "BOOK", vintage = "VINTAGE", paper = "PAPER", beige = "BEIGE", watercolour = "WATERCOLOR", pink = "PINK"

    var id: String { rawValue }
    var title: String { self == .watercolour ? "Watercolour" : rawValue.capitalized }
}

/// What takes the place of white paper.
enum PagesBack: Hashable {
    case sheet(PagesSheet)
    case plain(Argb)

    var note: String {
        switch self {
        case .sheet(let sheet): sheet.rawValue
        case .plain(let colour): String(format: "#%06X", colour.value & 0xFF_FFFF)
        }
    }

    init?(note: String?) {
        guard let note else { return nil }
        if note.hasPrefix("#"), note.count == 7, let value = UInt32(note.dropFirst(), radix: 16) { self = .plain(Argb(value | 0xFF00_0000)) }
        else if let sheet = PagesSheet(rawValue: note) { self = .sheet(sheet) } else { return nil }
    }
}

/// A page of the new document: where it comes from, and what is done with it, in this order.
struct PagesPage: Identifiable, Hashable {
    let id: Int
    var part: PagesPart
    var crop: PagesCrop?
    /// Clockwise, on top of how its file has it: 0, 90, 180 or 270.
    var turn = 0
    /// Nil for the size it has.
    var size: PagesSize?
    /// On paper of another shape the page keeps its own, with white beside it; otherwise it is stretched to fill the paper.
    var fit = false
    var back: PagesBack?

    /// What the page is made from.
    var source: PagesPart { crop?.flat ?? part }

    /// Its size cut and turned, before another paper.
    var cut: PdfSize {
        let from = source
        let size = crop.flatMap { $0.flat == nil ? PdfSize(width: $0.box.width, height: $0.box.height) : nil } ?? PdfSize(width: from.width, height: from.height)
        return turn % 180 == 0 ? size : PdfSize(width: size.height, height: size.width)
    }

    /// Its size as shown, in points.
    var shown: PdfSize { size?.like(cut) ?? cut }

    /// The same page once more.
    func again(_ id: Int) -> PagesPage { PagesPage(id: id, part: part, crop: crop, turn: turn, size: size, fit: fit, back: back) }
}

/**
 The document as it will be: its pages in order, and what stands on all of them. [base] is the PDF
 it started from, whose chapters and form stay. Nothing is written until it is saved.
 */
struct PagesEdit: Equatable {
    var base: URL
    var pages: [PagesPage]
    var numbers: PagesNumbers?
    var footer: PagesFooter?
    /// The base's own watermark, if its pages have only one: pages from elsewhere get it in place of theirs.
    var mark: PagesMark?
    /// The base's pages differ in their watermarks: those from elsewhere keep theirs.
    var mixed = false

    var ids: Set<Int> { Set(pages.map(\.id)) }

    func at(_ id: Int) -> Int? { pages.firstIndex { $0.id == id } }

    mutating func change(_ ids: Set<Int>, _ by: (inout PagesPage) -> Void) {
        for i in pages.indices where ids.contains(pages[i].id) { by(&pages[i]) }
    }

    func without(_ ids: Set<Int>) -> PagesEdit {
        var new = self
        new.pages.removeAll { ids.contains($0.id) }
        return new
    }

    func only(_ ids: Set<Int>) -> PagesEdit {
        var new = self
        new.pages.removeAll { !ids.contains($0.id) }
        return new
    }

    mutating func turn(_ ids: Set<Int>, _ by: Int = 90) { change(ids) { $0.turn = (($0.turn + by) % 360 + 360) % 360 } }

    /// The pages [ids] together, in their own order, with [to] of the other pages before them.
    mutating func move(_ ids: Set<Int>, to: Int) {
        let block = pages.filter { ids.contains($0.id) }
        var others = pages.filter { !ids.contains($0.id) }
        others.insert(contentsOf: block, at: min(max(to, 0), others.count))
        pages = others
    }

    /// How many of the other pages stand before the first of [ids].
    func before(_ ids: Set<Int>) -> Int { pages.prefix { !ids.contains($0.id) }.count }

    /// The same for a place between two pages that has [index] pages before it.
    func before(_ index: Int, but ids: Set<Int>) -> Int { pages.prefix(index).filter { !ids.contains($0.id) }.count }

    /// The page that shows once [ids] have gone and [at] was one of them: the next one, or the last before it.
    func next(to at: Int, without ids: Set<Int>) -> Int? {
        guard let i = self.at(at) else { return pages.first { !ids.contains($0.id) }?.id }
        return (pages[i...].first { !ids.contains($0.id) } ?? pages[..<i].last { !ids.contains($0.id) })?.id
    }

    /// What a new file of the pages [ids] is called, without ".pdf"; [name] is that of the document.
    func name(for ids: Set<Int>, of name: String) -> String {
        let at = pages.indices.filter { ids.contains(pages[$0].id) }
        guard at.count < pages.count, !at.isEmpty else { return LibraryStore.clean(name) }
        return PdfNames.split(name, [at])[0]
    }

    /// Which of [old]'s pages each page is, itself or as its copy; nil for one from elsewhere.
    func order(in old: PagesEdit) -> [Int?] { pages.map { p in old.at(p.id) ?? old.pages.firstIndex { $0.part == p.part } } }

    /// The pages that are turned, cut or on another paper, so that nothing stands where it did.
    var changed: Set<Int> { Set(pages.indices.filter { pages[$0].turn != 0 || pages[$0].crop != nil || pages[$0].size != nil }) }

    /// Which page of [file] each page is; nil for one from elsewhere.
    func places(in file: URL) -> [Int?] { pages.map { $0.part.file == file ? $0.part.index : nil } }
}

/// Every step of the work on a document, for Undo and Redo.
struct PagesHistory {
    private(set) var now: PagesEdit
    private var past: [PagesEdit] = []
    private var future: [PagesEdit] = []
    /// Steps with the same mark that follow each other are one for Undo: a slider being moved, a text being typed.
    private var mark: String?

    init(_ edit: PagesEdit) { now = edit }

    var canUndo: Bool { !past.isEmpty }
    var canRedo: Bool { !future.isEmpty }

    /// False if this changes nothing: then there is nothing to undo.
    @discardableResult
    mutating func change(_ mark: String? = nil, _ by: (inout PagesEdit) -> Void) -> Bool {
        var new = now
        by(&new)
        guard new != now else { return false }
        if mark == nil || mark != self.mark { past.append(now) }
        self.mark = mark
        future = []
        now = new
        return true
    }

    /// What follows is a step of its own.
    mutating func pause() { mark = nil }

    mutating func undo() {
        guard let then = past.popLast() else { return }
        future.append(now)
        mark = nil
        now = then
    }

    mutating func redo() {
        guard let then = future.popLast() else { return }
        past.append(now)
        mark = nil
        now = then
    }
}
