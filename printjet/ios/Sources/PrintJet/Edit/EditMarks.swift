import Foundation

/// Where the lines of a text stand in its box.
enum EditAlign: String, Codable, CaseIterable { case start, centre, end }

enum EditDateStyle: String, Codable, CaseIterable {
    case short, medium, long

    var title: String {
        switch self {
        case .short: "Short"
        case .medium: "Medium"
        case .long: "Long"
        }
    }

    /// [day] (days since 1970) as the iPhone's language writes it.
    func write(_ day: Int) -> String {
        let format = DateFormatter()
        format.dateStyle = self == .short ? .short : self == .medium ? .medium : .long
        format.timeZone = TimeZone(secondsFromGMT: 0)
        return format.string(from: Date(timeIntervalSince1970: (Double(day) + 0.5) * 86400))
    }

    /// Today, where the iPhone is.
    static var today: Int { Int(((Date().timeIntervalSince1970 + Double(TimeZone.current.secondsFromGMT())) / 86400).rounded(.down)) }
}

/// One movement of the finger. [erase] rubs out what is below it in the same drawing.
struct EditStroke: Hashable, Codable {
    var points: [CGPoint]
    var width: CGFloat
    /// With its transparency in it.
    var colour: Argb
    var erase = false
}

/**
 Text, or a date if [day] is set (days since 1970), whose text follows from [style]. [fixed]: its
 width was set by hand. Where [spans] say nothing else, all letters look the same.
 */
struct EditWords: Hashable, Codable {
    var text = ""
    var letters = EditLetters()
    var back: Argb?
    var align = EditAlign.start
    var fixed = false
    var day: Int?
    var style = EditDateStyle.short
    var spans: [EditSpan] = []

    func on(_ day: Int, _ style: EditDateStyle) -> EditWords {
        var new = self
        (new.day, new.style, new.text, new.spans) = (day, style, style.write(day), [])
        return new
    }

    var isBlank: Bool { text.allSatisfy(\.isWhitespace) }
}

/// A picture: [crop] is four corners as parts of [file], [clear] makes its white see-through.
struct EditPhoto: Hashable, Codable {
    var file: URL
    var width: CGFloat
    var height: CGFloat
    var opacity: CGFloat = 1
    var clear = false
    var flipX = false
    var flipY = false
    var crop: Corners?
}

/// What was drawn before Done, on paper of [width] x [height]; Hide's drawings [covers] what is below.
struct EditDrawing: Hashable, Codable {
    var strokes: [EditStroke]
    var width: CGFloat
    var height: CGFloat
    var covers: Bool
}

struct EditShape: Hashable, Codable {
    var kind: EditShapeKind
    var fill: Argb?
    var edge: Argb?
    var line: CGFloat = 10
    var ratio = true

    /// How thick its border is in a box of this size: thicker than the shape it would be a blot.
    func border(_ w: CGFloat, _ h: CGFloat) -> CGFloat { min(line, max(min(w, h) - 1, 0.5)) }
}

struct EditMark: Hashable, Codable {
    var kind: EditMarkKind
    var colour: Argb
}

/// A copy of a saved signature: black ink on nothing.
struct EditSigned: Hashable, Codable {
    var file: URL
    var width: CGFloat
    var height: CGFloat
    /// What it is saved in, and what it is shown in here.
    var own: Argb
    var colour: Argb
}

/// What an object on a page is.
enum EditLook: Hashable, Codable {
    case words(EditWords)
    case photo(EditPhoto)
    case drawing(EditDrawing)
    case shape(EditShape)
    case mark(EditMark)
    case signed(EditSigned)
    case blur
    /// A piece of paper over text in a picture, for new text to go on.
    case patch(Argb)

    /// It takes away what is below it: the page is saved as a picture.
    var covers: Bool {
        switch self {
        case .drawing(let d): d.covers
        case .blur, .patch: true
        default: false
        }
    }

    enum Kind { case words, date, photo, drawing, shape, mark, signed, blur, patch }

    /// What several objects must have in common to be changed together.
    var kind: Kind {
        switch self {
        case .words(let w): w.day == nil ? .words : .date
        case .photo: .photo
        case .drawing: .drawing
        case .shape: .shape
        case .mark: .mark
        case .signed: .signed
        case .blur: .blur
        case .patch: .patch
        }
    }

    var words: EditWords? { if case .words(let w) = self { w } else { nil } }
    var photo: EditPhoto? { if case .photo(let p) = self { p } else { nil } }
    var drawing: EditDrawing? { if case .drawing(let d) = self { d } else { nil } }
    var shape: EditShape? { if case .shape(let s) = self { s } else { nil } }
    var mark: EditMark? { if case .mark(let m) = self { m } else { nil } }
    var signed: EditSigned? { if case .signed(let s) = self { s } else { nil } }

    /// The picture it needs.
    var file: URL? {
        get { photo?.file ?? signed?.file }
        set {
            guard let newValue else { return }
            switch self {
            case .photo(var p):
                p.file = newValue
                self = .photo(p)
            case .signed(var s):
                s.file = newValue
                self = .signed(s)
            default: break
            }
        }
    }

    /// The sizes of its letters or its border [k] times as large.
    func enlarged(_ k: CGFloat) -> EditLook {
        switch self {
        case .words(let w): return .words(w.scaled(k))
        case .shape(var s):
            s.line *= k
            return .shape(s)
        default: return self
        }
    }
}

/// Which part of an object's frame is held; [x] and [y] say which way it is from the middle.
enum EditHold: CaseIterable {
    case topLeft, topRight, bottomRight, bottomLeft, top, right, bottom, left

    var x: CGFloat {
        switch self {
        case .topLeft, .left, .bottomLeft: -1
        case .top, .bottom: 0
        default: 1
        }
    }

    var y: CGFloat {
        switch self {
        case .topLeft, .top, .topRight: -1
        case .left, .right: 0
        default: 1
        }
    }

    var isCorner: Bool { x != 0 && y != 0 }
}

/**
 An object on a page. Its middle ([x], [y]) and size are in points on the page as it is shown, from
 its left upper corner; [angle] is in degrees, clockwise. An object and its copies on the other
 pages have the same [set].
 */
struct EditItem: Hashable, Codable, Identifiable {
    var id: Int
    var page: Int
    var x: CGFloat
    var y: CGFloat
    var w: CGFloat
    var h: CGFloat
    var look: EditLook
    var angle: CGFloat = 0
    var set: Int?

    /// No object gets smaller than this.
    static let least: CGFloat = 6

    var middle: CGPoint {
        get { CGPoint(x: x, y: y) }
        set { (x, y) = (newValue.x, newValue.y) }
    }

    /// [p] as seen from the middle, with the turn undone.
    func inside(_ p: CGPoint) -> CGPoint { p.from(middle).turned(-angle) }

    /// The other way: a place in the object's own box, on the page.
    func outside(_ p: CGPoint) -> CGPoint { middle.plus(p.turned(angle)) }

    /// Clockwise from the left upper one.
    var corners: [CGPoint] { [(-1, -1), (1, -1), (1, 1), (-1, 1)].map { outside(CGPoint(x: w / 2 * $0.0, y: h / 2 * $0.1)) } }

    /// Its outer edges.
    var bounds: CGRect { .around(corners) }

    /// The parts of the frame to pull: all of them, but text only gets wider or narrower, and a signature keeps its shape.
    var holds: [EditHold] {
        switch look {
        case .words: [.left, .right]
        case .signed: EditHold.allCases.filter(\.isCorner)
        default: EditHold.allCases
        }
    }

    var turns: Bool { look.kind != .patch }

    /// Moved, but its middle stays on the page.
    func moved(_ by: CGPoint, _ page: CGSize) -> EditItem {
        var new = self
        new.middle = middle.plus(by).within(page)
        return new
    }

    /// All of it on the page, if it fits there.
    func movedIn(_ page: CGSize) -> EditItem {
        func shift(_ from: CGFloat, _ to: CGFloat, _ most: CGFloat) -> CGFloat { to - from > most ? most / 2 - (from + to) / 2 : from < 0 ? -from : to > most ? most - to : 0 }
        let b = bounds
        var new = self
        new.x += shift(b.minX, b.maxX, page.width)
        new.y += shift(b.minY, b.maxY, page.height)
        return new
    }

    /**
     Pulled at [hold] by [by] (on the page): the side across from it stays where it is. Everything
     keeps its shape but free shapes, blurred parts, and text, which only gets wider or narrower.
     */
    func pulled(_ hold: EditHold, _ by: CGPoint, _ page: CGSize) -> EditItem {
        let d = by.turned(-angle), most = max(page.width, page.height) * 3
        let free = [.blur, .patch, .words, .date].contains(look.kind) || look.shape?.ratio == false
        var nw = w + hold.x * d.x, nh = h + hold.y * d.y
        if !free {
            let k = hold.isCorner ? (nw * w + nh * h) / (w * w + h * h) : hold.x != 0 ? nw / w : nh / h
            let kept = min(most / max(w, h), max(Self.least / max(min(w, h), Self.least), k))
            (nw, nh) = (w * kept, h * kept)
        }
        nw = min(most, max(Self.least, nw))
        nh = min(most, max(Self.least, nh))
        var new = self
        new.middle = outside(CGPoint(x: (nw - w) / 2 * hold.x, y: (nh - h) / 2 * hold.y)).within(page)
        (new.w, new.h) = (nw, nh)
        return new
    }

    /// Turned to [to] degrees; nearly level or upright becomes exactly so.
    func turnedTo(_ to: CGFloat) -> EditItem {
        let level = (to / 90).rounded() * 90
        var new = self
        new.angle = (abs(to - level) < 5 ? level : to).wrapped(360)
        return new
    }

    /// Whether a finger at [p] means this object; [near] is how far off it may be.
    func isAt(_ p: CGPoint, _ near: CGFloat) -> Bool {
        let q = inside(p)
        if abs(q.x) > max(w / 2, near) + near / 2 || abs(q.y) > max(h / 2, near) + near / 2 { return false }
        guard let drawing = look.drawing else { return true }
        // What lies between the lines of a large drawing can still be reached.
        let kx = drawing.width / w, ky = drawing.height / h
        let at = CGPoint(x: (q.x + w / 2) * kx, y: (q.y + h / 2) * ky)
        return drawing.strokes.contains { !$0.erase && $0.isNear(at, $0.width / 2 + near * kx) }
    }
}

/// A place in what a page draws, for its own text and pictures: the command's number, and before it those of the drawings around it.
typealias EditPlace = [Int]

/**
 All that was changed in a document: the objects on its pages, the lowest first, and what was
 taken out of the pages themselves ([gone]: for each page, the places in its content).
 */
struct EditMarks: Hashable {
    var items: [EditItem] = []
    var gone: [Int: Set<EditPlace>] = [:]

    var isEmpty: Bool { items.isEmpty && gone.values.allSatisfy(\.isEmpty) }

    func on(_ page: Int) -> [EditItem] { items.filter { $0.page == page } }

    subscript(_ id: Int?) -> EditItem? { items.first { $0.id == id } }

    /// The pages that will be saved as pictures.
    var covered: Set<Int> { Set(items.filter(\.look.covers).map(\.page)) }

    mutating func change(_ ids: Set<Int>, _ by: (EditItem) -> EditItem) { items = items.map { ids.contains($0.id) ? by($0) : $0 } }

    func without(_ ids: Set<Int>) -> EditMarks { EditMarks(items: items.filter { !ids.contains($0.id) }, gone: gone) }

    mutating func takeOut(_ page: Int, _ places: Set<EditPlace>) { if !places.isEmpty { gone[page, default: []].formUnion(places) } }

    /// The nearest object above ([up]) or below that overlaps this one: what it changes places with.
    private func neighbour(_ item: EditItem, _ up: Bool) -> Int? {
        guard let at = items.firstIndex(where: { $0.id == item.id }) else { return nil }
        let way = up ? Array(items.indices[(at + 1)...]) : Array(items.indices[..<at].reversed())
        return way.first { items[$0].page == item.page && items[$0].bounds.overlaps(item.bounds) }
    }

    func canShift(_ item: EditItem, up: Bool) -> Bool { neighbour(item, up) != nil }

    /// Just above or just below the nearest object that overlaps it.
    func shift(_ item: EditItem, up: Bool) -> EditMarks {
        guard let to = neighbour(item, up) else { return self }
        // Taking it out moves what was above it down by one.
        var new = without([item.id])
        new.items.insert(item, at: to)
        return new
    }
}

/// The sides that several objects can be lined up on, in the frame around them.
enum EditSide: CaseIterable {
    case left, centre, right, top, middle, bottom

    var title: String {
        switch self {
        case .left: "Align left"
        case .centre: "Align centre"
        case .right: "Align right"
        case .top: "Align top"
        case .middle: "Align middle"
        case .bottom: "Align bottom"
        }
    }

    var symbol: String {
        switch self {
        case .left: "align.horizontal.left"
        case .centre: "align.horizontal.center"
        case .right: "align.horizontal.right"
        case .top: "align.vertical.top"
        case .middle: "align.vertical.center"
        case .bottom: "align.vertical.bottom"
        }
    }
}

extension [EditItem] {
    /// All of them [by] times as large, and as much further from [about]; as far as none gets too small or too large for [page].
    func sized(_ by: CGFloat, about: CGPoint, _ page: CGSize) -> [EditItem] {
        let least = Swift.min(1, map { i in Swift.max(EditItem.least / Swift.min(i.w, i.h), i.look.words.map { 4 / $0.letters.size } ?? 0) }.max() ?? 1)
        let most = Swift.max(1, map { Swift.max(page.width, page.height) * 3 / Swift.max($0.w, $0.h) }.min() ?? 1)
        let k = Swift.min(most, Swift.max(least, by))
        return map { i in
            var new = i
            new.middle = about.plus(i.middle.from(about).times(k))
            (new.w, new.h) = (i.w * k, i.h * k)
            if let words = i.look.words { new.look = .words(words.scaled(k)) }
            return new
        }
    }

    /// All of them turned together, by [by] degrees around [about]; if the first one is then nearly level or upright, so far that it is.
    func turned(_ by: CGFloat, about: CGPoint) -> [EditItem] {
        guard let first else { return self }
        let turn = first.turnedTo(first.angle + by).angle - first.angle
        return map { i in
            var new = i
            new.middle = about.plus(i.middle.from(about).turned(turn))
            new.angle = (i.angle + turn).wrapped(360)
            return new
        }
    }

    /// The frame around several objects, turned ones by their outer edges.
    var frame: CGRect { .around(flatMap(\.corners)) }

    func aligned(_ side: EditSide) -> [EditItem] {
        let f = frame
        return map { i in
            let b = i.bounds
            var new = i
            switch side {
            case .left: new.x += f.minX - b.minX
            case .centre: new.x += f.midX - b.midX
            case .right: new.x += f.maxX - b.maxX
            case .top: new.y += f.minY - b.minY
            case .middle: new.y += f.midY - b.midY
            case .bottom: new.y += f.maxY - b.maxY
            }
            return new
        }
    }
}

/// How far to move a box so that it meets a guide line, and those lines: an x and a y on the page.
struct EditSnap: Equatable {
    var by = CGPoint.zero
    var across: CGFloat?
    var down: CGFloat?

    init() {}

    /// Snaps the edges and the middle of [box] to those of the page and of [others], if they are within [reach].
    init(_ box: CGRect, _ page: CGSize, _ others: [CGRect], reach: CGFloat) {
        func best(_ own: [CGFloat], _ lines: [CGFloat]) -> (by: CGFloat, line: CGFloat)? {
            lines.flatMap { l in own.map { (by: l - $0, line: l) } }.filter { abs($0.by) <= reach }.min { abs($0.by) < abs($1.by) }
        }
        let x = best([box.minX, box.midX, box.maxX], [0, page.width / 2, page.width] + others.flatMap { [$0.minX, $0.midX, $0.maxX] })
        let y = best([box.minY, box.midY, box.maxY], [0, page.height / 2, page.height] + others.flatMap { [$0.minY, $0.midY, $0.maxY] })
        by = CGPoint(x: x?.by ?? 0, y: y?.by ?? 0)
        (across, down) = (x?.line, y?.line)
    }
}

extension EditStroke {
    fileprivate func isNear(_ p: CGPoint, _ reach: CGFloat) -> Bool {
        if points.count == 1 { return points[0].far(p) <= reach }
        return zip(points, points.dropFirst()).contains { a, b in
            let d = b.from(a), l = d.x * d.x + d.y * d.y
            let t = l == 0 ? 0 : min(1, max(0, ((p.x - a.x) * d.x + (p.y - a.y) * d.y) / l))
            return a.plus(d.times(t)).far(p) <= reach
        }
    }

    /// The strokes of one page as one object, cut to what was drawn; [id] is the new object's.
    static func drawing(_ id: Int, _ page: Int, _ strokes: [EditStroke], covers: Bool) -> EditItem {
        let box = strokes.reduce(CGRect.null) { $0.union(.around($1.points).insetBy(dx: -$1.width / 2, dy: -$1.width / 2)) }
        let own = strokes.map { s in
            var new = s
            new.points = s.points.map { $0.from(box.origin) }
            return new
        }
        return EditItem(id: id, page: page, x: box.midX, y: box.midY, w: box.width, h: box.height, look: .drawing(EditDrawing(strokes: own, width: box.width, height: box.height, covers: covers)))
    }

    /// A stroke on the page, in the coordinates of [drawing], which is what [item] is.
    func within(_ item: EditItem, _ drawing: EditDrawing) -> EditStroke {
        let kx = drawing.width / item.w, ky = drawing.height / item.h
        var new = self
        new.points = points.map { p in
            let q = item.inside(p)
            return CGPoint(x: (q.x + item.w / 2) * kx, y: (q.y + item.h / 2) * ky)
        }
        new.width = width * (kx + ky) / 2
        return new
    }

    /// Without the points that change nothing: less than [least] from the last one.
    func thinned(_ least: CGFloat) -> EditStroke {
        guard points.count > 2 else { return self }
        var new = self
        new.points = [points[0]]
        for p in points[1..<(points.count - 1)] where p.far(new.points[new.points.count - 1]) >= least { new.points.append(p) }
        new.points.append(points[points.count - 1])
        return new
    }
}

extension CGSize {
    var shorter: CGFloat { min(width, height) }

    /// Points on this page for one on A4: a photo as a page can be ten times as large.
    var unit: CGFloat { shorter / 595 }

    /// The same for letters and borders. On paper a point is a point; what is much larger is looked at as if it were A4.
    var enlarged: CGFloat { unit > 1.5 ? unit : 1 }
}

extension CGPoint {
    func plus(_ by: CGPoint) -> CGPoint { CGPoint(x: x + by.x, y: y + by.y) }
    func times(_ k: CGFloat) -> CGPoint { CGPoint(x: x * k, y: y * k) }
    func within(_ page: CGSize) -> CGPoint { CGPoint(x: min(page.width, max(0, x)), y: min(page.height, max(0, y))) }

    /// Around the origin, clockwise as seen on a screen.
    func turned(_ degrees: CGFloat) -> CGPoint {
        if degrees == 0 { return self }
        let a = degrees * .pi / 180
        return CGPoint(x: x * cos(a) - y * sin(a), y: x * sin(a) + y * cos(a))
    }
}

extension CGRect {
    static func around(_ points: [CGPoint]) -> CGRect {
        guard let first = points.first else { return .null }
        var (l, t, r, b) = (first.x, first.y, first.x, first.y)
        for p in points { (l, t, r, b) = (min(l, p.x), min(t, p.y), max(r, p.x), max(b, p.y)) }
        return CGRect(x: l, y: t, width: r - l, height: b - t)
    }

    /// They share more than an edge.
    func overlaps(_ other: CGRect) -> Bool { minX < other.maxX && other.minX < maxX && minY < other.maxY && other.minY < maxY }

    var centre: CGPoint { CGPoint(x: midX, y: midY) }
}

extension CGFloat {
    /// From 0 up to [whole], as angles are counted.
    func wrapped(_ whole: CGFloat) -> CGFloat {
        let r = truncatingRemainder(dividingBy: whole)
        return r < 0 ? r + whole : r
    }
}
