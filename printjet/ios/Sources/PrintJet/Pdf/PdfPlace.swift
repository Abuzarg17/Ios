import Foundation

struct PdfSize: Equatable {
    var width: Double
    var height: Double
}

/// A part of a page. Its [y0] is the lower one in a PDF's own points, and the upper one in points as shown on a screen.
struct PdfBox: Equatable {
    var x0: Double
    var y0: Double
    var x1: Double
    var y1: Double

    var width: Double { x1 - x0 }
    var height: Double { y1 - y0 }
    var object: PdfObject { .array([x0, y0, x1, y1].map(PdfObject.number)) }

    /// What both have; nil if that is nothing.
    func within(_ other: PdfBox) -> PdfBox? {
        let b = PdfBox(x0: max(x0, other.x0), y0: max(y0, other.y0), x1: min(x1, other.x1), y1: min(y1, other.y1))
        return b.width > 0 && b.height > 0 ? b : nil
    }

    /// The box around these points.
    static func around(_ points: [(x: Double, y: Double)]) -> PdfBox {
        PdfBox(x0: points.map(\.x).min() ?? 0, y0: points.map(\.y).min() ?? 0, x1: points.map(\.x).max() ?? 0, y1: points.map(\.y).max() ?? 0)
    }

    var corners: [(x: Double, y: Double)] { [(x0, y0), (x1, y0), (x1, y1), (x0, y1)] }
}

/// Moves, turns and stretches points, as PDFs write it.
struct PdfMatrix: Equatable {
    var a = 1.0, b = 0.0, c = 0.0, d = 1.0, x = 0.0, y = 0.0

    /// First this one, then [n].
    func then(_ n: PdfMatrix) -> PdfMatrix {
        PdfMatrix(a: a * n.a + b * n.c, b: a * n.b + b * n.d, c: c * n.a + d * n.c, d: c * n.b + d * n.d, x: x * n.a + y * n.c + n.x, y: x * n.b + y * n.d + n.y)
    }

    func callAsFunction(_ px: Double, _ py: Double) -> (x: Double, y: Double) { (px * a + py * c + x, px * b + py * d + y) }

    func callAsFunction(_ box: PdfBox) -> PdfBox { .around(box.corners.map { self($0.x, $0.y) }) }

    private var all: [Double] { [a, b, c, d, x, y] }
    var object: PdfObject { .array(all.map(PdfObject.number)) }
    /// As a page's content writes it.
    var words: String { all.map(PdfObject.digits).joined(separator: " ") + " cm" }
}

/// How a page lies: what shows of it, in its own points, and how it is turned then, clockwise.
struct PdfPlace: Equatable {
    var box: PdfBox
    var turn: Int

    var shown: PdfSize { turn % 180 == 0 ? PdfSize(width: box.width, height: box.height) : PdfSize(width: box.height, height: box.width) }

    /// From points of the page as shown, its left lower corner at 0, to its own.
    var fromShown: PdfMatrix {
        switch turn {
        case 90: PdfMatrix(a: 0, b: 1, c: -1, d: 0, x: box.x1, y: box.y0)
        case 180: PdfMatrix(a: -1, b: 0, c: 0, d: -1, x: box.x1, y: box.y1)
        case 270: PdfMatrix(a: 0, b: -1, c: 1, d: 0, x: box.x0, y: box.y1)
        default: PdfMatrix(x: box.x0, y: box.y0)
        }
    }

    /// The same for points from its left upper corner, as on a screen.
    var fromScreen: PdfMatrix { PdfMatrix(d: -1, y: shown.height).then(fromShown) }
}

extension PdfRaw {
    /// Four numbers that are a box with something in it.
    func box(_ object: PdfObject?) -> PdfBox? {
        let n = list(object).compactMap(\.number)
        // No paper is that large: something is wrong with these.
        guard n.count == 4, n.allSatisfy({ abs($0) < 1e7 }) else { return nil }
        let b = PdfBox(x0: min(n[0], n[2]), y0: min(n[1], n[3]), x1: max(n[0], n[2]), y1: max(n[1], n[3]))
        return b.width > 0 && b.height > 0 ? b : nil
    }

    func place(_ page: [String: PdfObject]) -> PdfPlace {
        let paper = box(page["MediaBox"]) ?? PdfBox(x0: 0, y0: 0, x1: 612, y1: 792)
        let turn = page["Rotate"].flatMap { self[$0].object.int } ?? 0
        return PdfPlace(box: box(page["CropBox"])?.within(paper) ?? paper, turn: (turn % 360 + 360) % 360 / 90 * 90)
    }

    // MARK: - Changing a page, given by its number

    private func show(_ n: Int, _ box: PdfBox) {
        self[n].dict["CropBox"] = box.object
        // For print shops; they would lie outside of it.
        for key in ["TrimBox", "BleedBox", "ArtBox"] { self[n].dict[key] = nil }
    }

    /// Only this part of the page shows, given in points from its left upper corner as shown. The rest is still in the file.
    func crop(_ n: Int, _ part: PdfBox) {
        let place = place(self[n].dict)
        if let box = place.fromScreen(part).within(place.box) { show(n, box) }
    }

    /// Puts the page on another paper: what it draws becomes one drawing, stretched to fill it, or centred with its own shape. See `isBroken` for what can't be read.
    /// Back comes where things on it are now.
    func put(_ n: Int, on paper: PdfSize, fit: Bool) -> PdfMatrix {
        even(n)
        var page = self[n].dict
        let place = place(page), box = place.box
        let (w, h) = place.turn % 180 == 0 ? (paper.width, paper.height) : (paper.height, paper.width)
        var x = w / box.width, y = h / box.height
        if fit {
            x = min(x, y)
            y = x
        }
        let m = PdfMatrix(a: x, d: y, x: (w - box.width * x) / 2 - box.x0 * x, y: (h - box.height * y) / 2 - box.y0 * y)
        var drawing: [String: PdfObject] = ["Type": .name("XObject"), "Subtype": .name("Form"), "BBox": box.object, "Matrix": m.object, "Resources": page["Resources"] ?? .dict([:])]
        drawing["Group"] = page["Group"]
        guard let made = made(drawing, content(page)) else {
            isBroken = true
            return m
        }
        page["Resources"] = .dict(["XObject": .dict(["PJPage": .ref(add(made))])])
        page["Contents"] = .ref(add(packed([:], Data("/PJPage Do".utf8))))
        page["MediaBox"] = PdfBox(x0: 0, y0: 0, x1: w, y1: h).object
        // Its points were larger than others; the paper is given in usual ones.
        page["UserUnit"] = nil
        self[n].dict = page
        show(n, PdfBox(x0: 0, y0: 0, x1: w, y1: h))
        for note in (page["Annots"].flatMap { self[$0].object.array } ?? []).compactMap(\.ref) {
            for key in ["Rect", "QuadPoints", "Vertices", "L", "CL"] { if let there = moved(self[note].dict[key], m) { self[note].dict[key] = there } }
            if let lines = self[note].dict["InkList"].flatMap({ self[$0].object.array }) { self[note].dict["InkList"] = .array(lines.map { moved($0, m) ?? $0 }) }
        }
        return m
    }

    /// A place that a link or a chapter leads to, once its page was put on another paper; [all] has what `put` gave back for each of these pages.
    func moved(_ place: PdfObject, by all: [Int: PdfMatrix]) -> PdfObject {
        guard var a = self[place].object.array, let m = a.first?.ref.flatMap({ all[$0] }), a.count > 2 else { return place }
        // Whether each of the numbers is one across. "As it was" is no number, and stays.
        let across: [Bool] = switch a[1].name {
        case "XYZ": [true, false]
        case "FitH", "FitBH": [false]
        case "FitV", "FitBV": [true]
        case "FitR": [true, false, true, false]
        default: []
        }
        for (i, isAcross) in zip(a.indices.dropFirst(2), across) { if let old = self[a[i]].object.number { a[i] = .number(isAcross ? old * m.a + m.x : old * m.d + m.y) } }
        return .array(a)
    }

    /// A list of points (x, y, x, y…) moved along; nil if it isn't one.
    private func moved(_ points: PdfObject?, _ m: PdfMatrix) -> PdfObject? {
        guard let old = points.flatMap({ self[$0].object.array }), old.count >= 4, old.count % 2 == 0 else { return nil }
        let n = old.compactMap { self[$0].object.number }
        guard n.count == old.count else { return nil }
        return .array(stride(from: 0, to: n.count, by: 2).flatMap { i -> [PdfObject] in
            let p = m(n[i], n[i + 1])
            return [.number(p.x), .number(p.y)]
        })
    }

    // MARK: - What pages draw

    /// The streams a page draws, one after the other.
    func streams(_ page: [String: PdfObject]) -> [PdfObject] {
        guard let all = page["Contents"] else { return [] }
        return (self[all].object.array ?? [all]).filter { self[$0].stream != nil }
    }

    /// All that a page draws, as one text; nil if a part of it is packed in an unknown way.
    func content(_ page: [String: PdfObject]) -> Data? {
        var out = Data()
        for part in streams(page) {
            guard let text = decoded(self[part]) else { return nil }
            out.append(text)
            out.append(10)
        }
        return out
    }

    /// Sees to it that what page [n] draws ends in the state it began with, so that something can be drawn over it. What can't be read stays as it is.
    func even(_ n: Int) {
        if let text = content(self[n].dict).flatMap(PdfReader.even) { self[n].dict["Contents"] = .ref(add(packed([:], text))) }
    }

    func packed(_ dict: [String: PdfObject], _ body: Data) -> PdfEntry {
        guard let small = PdfPacking.pack(body) else { return PdfEntry(object: .dict(dict), stream: body) }
        return PdfEntry(object: .dict(dict.merging(["Filter": .name("FlateDecode")]) { _, new in new }), stream: small)
    }

    private func made(_ dict: [String: PdfObject], _ body: Data?) -> PdfEntry? { body.map { packed(dict, $0) } }
}
