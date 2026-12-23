import Foundation

/// A saved signature: black ink on nothing, in a PNG; [color] is what it is shown in.
struct Signature: Hashable, Identifiable {
    var file: URL
    var color: Argb
    /// In pixels.
    var width: Int
    var height: Int

    var id: URL { file }
}

/**
 A signature on a page. Its place ([x], [y], its middle) and [width] are parts of the page as it is
 shown, whatever way the page is stored; [angle] is in degrees, clockwise.
 */
struct SignatureStamp: Hashable, Identifiable {
    var id: Int
    var signature: Signature
    var page: Int
    var x: CGFloat
    var y: CGFloat
    var width: CGFloat = 0.35
    var angle: CGFloat = 0
    var color: Argb
    /// The same for all copies made with All pages.
    var origin: Int

    static let widths: ClosedRange<CGFloat> = 0.04...1.5

    /// How large it is on a page of this size.
    func size(on page: CGSize) -> CGSize { CGSize(width: width * page.width, height: width * page.width * CGFloat(signature.height) / CGFloat(signature.width)) }

    func middle(on page: CGSize) -> CGPoint { CGPoint(x: x * page.width, y: y * page.height) }

    /// A place on the page as seen from the stamp's middle, with its turn undone.
    func inside(_ p: CGPoint, on page: CGSize) -> CGPoint {
        let a = -angle * .pi / 180, d = p.from(middle(on: page))
        return CGPoint(x: d.x * cos(a) - d.y * sin(a), y: d.x * sin(a) + d.y * cos(a))
    }

    /// The corners of its frame on the page, clockwise from the left upper one.
    func corners(on page: CGSize) -> [CGPoint] {
        let a = angle * .pi / 180, half = size(on: page), at = middle(on: page)
        return [(-0.5, -0.5), (0.5, -0.5), (0.5, 0.5), (-0.5, 0.5)].map { (px: CGFloat, py: CGFloat) in
            let x = px * half.width, y = py * half.height
            return CGPoint(x: at.x + x * cos(a) - y * sin(a), y: at.y + x * sin(a) + y * cos(a))
        }
    }

    /// Whether a finger at [p] is on it, or as [near] as this.
    func holds(_ p: CGPoint, on page: CGSize, near: CGFloat) -> Bool {
        let d = inside(p, on: page), size = size(on: page)
        return abs(d.x) < size.width / 2 + near && abs(d.y) < size.height / 2 + near
    }

    /// Whether the two lie over each other, by their frames.
    func overlaps(_ other: SignatureStamp, on page: CGSize) -> Bool {
        let a = corners(on: page), b = other.corners(on: page)
        // Apart if a line along one of their sides separates them.
        return [a, b].allSatisfy { r in
            [(r[0], r[1]), (r[1], r[2])].allSatisfy { p, q in
                func far(_ c: [CGPoint]) -> [CGFloat] { c.map { $0.x * (p.y - q.y) + $0.y * (q.x - p.x) } }
                let one = far(a), two = far(b)
                return one.max()! > two.min()! && two.max()! > one.min()!
            }
        }
    }

    mutating func resize(by k: CGFloat, turn: CGFloat) {
        width = min(Self.widths.upperBound, max(Self.widths.lowerBound, width * k))
        angle += turn
    }

    /// Its middle stays on the page.
    mutating func move(by way: CGSize, on page: CGSize) { (x, y) = (min(1, max(0, x + way.width / page.width)), min(1, max(0, y + way.height / page.height))) }

    /// Where on the page, for VoiceOver: "upper left", "middle".
    var whereabouts: String {
        let up = y < 1 / 3.0 ? "upper" : y > 2 / 3.0 ? "lower" : "", side = x < 1 / 3.0 ? "left" : x > 2 / 3.0 ? "right" : ""
        if up.isEmpty { return side.isEmpty ? "middle" : "middle \(side)" }
        return side.isEmpty ? "\(up) middle" : "\(up) \(side)"
    }

    /// Nearly level or upright becomes exactly so.
    mutating func straighten() {
        let nearest = (angle / 90).rounded() * 90
        angle = (abs(angle - nearest) < 3 ? nearest : angle).truncatingRemainder(dividingBy: 360)
    }
}

/// All signatures placed in a document, the uppermost last, with what they were before for Undo.
struct SignatureStamps {
    private(set) var all: [SignatureStamp] = []
    private var before: [[SignatureStamp]] = []
    /// As they are in a file that was kept.
    private var kept: [SignatureStamp] = []
    private var last = 0

    var isUnsaved: Bool { !all.isEmpty && all != kept }
    var canUndo: Bool { !before.isEmpty }

    subscript(id: Int) -> SignatureStamp? { all.first { $0.id == id } }

    func on(_ page: Int) -> [SignatureStamp] { all.filter { $0.page == page } }

    func copies(_ stamp: SignatureStamp) -> Int { all.filter { $0.origin == stamp.origin }.count }

    /// [these] are in a file that was kept.
    mutating func keep(_ these: [SignatureStamp]) { kept = these }

    /// Undo leads back to how it is now. Once before what goes on as long as a finger is down.
    mutating func step() {
        before.append(all)
        if before.count > 50 { before.removeFirst() }
    }

    mutating func undo() { if let was = before.popLast() { all = was } }

    /// Puts [signature] on a page of [size], its middle at [at] or as near as it stays on the page; gives back its number.
    mutating func place(_ signature: Signature, page: Int, at: CGPoint, on size: CGSize) -> Int {
        step()
        last += 1
        var new = SignatureStamp(id: last, signature: signature, page: page, x: 0, y: 0, color: signature.color, origin: last)
        func within(_ at: CGFloat, _ half: CGFloat) -> CGFloat { half >= 0.5 ? 0.5 : min(1 - half, max(half, at)) }
        let own = new.size(on: size)
        (new.x, new.y) = (within(at.x / size.width, own.width / size.width / 2), within(at.y / size.height, own.height / size.height / 2))
        all.append(new)
        return last
    }

    /// A copy beside it, on top of everything.
    mutating func duplicate(_ stamp: SignatureStamp, on size: CGSize) -> Int {
        step()
        last += 1
        var new = stamp
        (new.id, new.origin) = (last, last)
        let by = stamp.size(on: size).height * 0.15
        new.move(by: CGSize(width: by, height: by), on: size)
        all.append(new)
        return last
    }

    /// Without a step for Undo: many of these make one.
    mutating func change(_ id: Int, _ by: (inout SignatureStamp) -> Void) { if let i = all.firstIndex(where: { $0.id == id }) { by(&all[i]) } }

    /// One colour after the other, as while the user mixes one, is one step for Undo.
    mutating func colour(_ id: Int, _ new: Argb) {
        guard let now = self[id]?.color else { return }
        var last = before.last ?? []
        if let i = last.firstIndex(where: { $0.id == id }) { last[i].color = now }
        if last != all { step() }
        change(id) { $0.color = new }
    }

    /// The next one over it ([up]) or under it that touches it: what it can change places with.
    func neighbour(_ stamp: SignatureStamp, up: Bool, on size: CGSize) -> SignatureStamp? {
        guard let at = all.firstIndex(where: { $0.id == stamp.id }) else { return nil }
        let side = up ? Array(all[(at + 1)...]) : all[..<at].reversed()
        return side.first { $0.page == stamp.page && $0.overlaps(all[at], on: size) }
    }

    /// Just over or under [other], whichever side of it [stamp] wasn't.
    mutating func swap(_ stamp: SignatureStamp, _ other: SignatureStamp) {
        guard let from = all.firstIndex(where: { $0.id == stamp.id }), let to = all.firstIndex(where: { $0.id == other.id }) else { return }
        step()
        all.insert(all.remove(at: from), at: to)
    }

    /**
     The same on every page, in place of copies made before; [sizes] are those of all pages. On a larger page
     it isn't larger, and on a smaller one it is smaller, so that it fits there as here.
     */
    mutating func spread(_ stamp: SignatureStamp, _ sizes: [CGSize]) {
        guard let first = self[stamp.id], sizes.indices.contains(first.page) else { return }
        step()
        all.removeAll { $0.id != first.id && $0.origin == first.origin }
        let from = sizes[first.page]
        for (page, to) in sizes.enumerated() where page != first.page {
            last += 1
            var copy = first
            (copy.id, copy.page) = (last, page)
            copy.width *= min(1, to.height / from.height * from.width / to.width)
            all.append(copy)
        }
    }

    mutating func delete(_ stamp: SignatureStamp, everywhere: Bool) {
        step()
        all.removeAll { everywhere ? $0.origin == stamp.origin : $0.id == stamp.id }
    }
}
