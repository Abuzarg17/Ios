import Foundation

/// A count, step by step: the photo, the frame around one thing, the marks, the page. The total is always the number of marks.
struct CountDesk: Equatable {
    /// Tapping one thing, fitting the frame around it, correcting the marks, looking at the page.
    enum Step { case tap, frame, marks, page }

    let size: CGSize
    private(set) var step = Step.tap
    private(set) var frame: CountMark?
    private(set) var marks: [CountMark] = []
    /// What there was before each change, for Undo.
    private var before: [[CountMark]] = []
    /// The mark that is being moved, as it was.
    private var held: (place: Int, from: CountMark)?
    var page = CountPage()

    private static let steps = 100

    init(size: CGSize) { self.size = size }

    static func == (a: CountDesk, b: CountDesk) -> Bool { a.size == b.size && a.step == b.step && a.frame == b.frame && a.marks == b.marks && a.before == b.before && a.page == b.page }

    var total: Int { marks.count }
    var canUndo: Bool { !before.isEmpty }
    /// There is or was a mark: leaving would lose something.
    var hasWork: Bool { step == .marks || step == .page ? !marks.isEmpty || before.contains { !$0.isEmpty } : false }

    // MARK: Example

    /// A frame around the thing that was tapped, as far as it could be told.
    mutating func framed(_ mark: CountMark) { (frame, step) = (mark, .frame) }
    mutating func setFrame(_ mark: CountMark) { if step == .frame { frame = mark } }
    mutating func anotherExample() { (frame, step) = (nil, .tap) }

    // MARK: Marks

    /**
     What was found. Of a second count that finds nothing the marks stay, as some may be set by hand; the
     first one opens the marks without any, to be set by hand. A second count can be undone.
     */
    mutating func found(_ new: [CountMark]) {
        if step == .marks { if !new.isEmpty { change { $0 = new } } } else { (marks, before, step) = (new, [], .marks) }
    }

    /// The nearest of the marks at [at], within [beyond] around them.
    func mark(at: CGPoint, beyond: Double = 0) -> Int? {
        func off(_ i: Int) -> Double {
            let p = marks[i].inside(at)
            return hypot(p.x / max(1, marks[i].width), p.y / max(1, marks[i].height))
        }
        let here = marks.indices.filter { marks[$0].contains(at) }
        return (here.isEmpty ? marks.indices.filter { marks[$0].contains(at, beyond: beyond) } : Array(here)).min { off($0) < off($1) }
    }

    /// A mark like the nearest one, or like the example.
    mutating func add(at: CGPoint) {
        guard CGRect(origin: .zero, size: size).contains(at) else { return }
        let usual = max(size.width, size.height) / 20
        var m = marks.min { hypot($0.x - at.x, $0.y - at.y) < hypot($1.x - at.x, $1.y - at.y) } ?? frame ?? CountMark(x: 0, y: 0, width: usual, height: usual)
        (m.x, m.y) = (at.x, at.y)
        change { $0.append(m) }
    }

    /// Several at once are one step for Undo.
    mutating func remove(_ places: Set<Int>) {
        guard places.contains(where: marks.indices.contains) else { return }
        change { all in all = all.enumerated().filter { !places.contains($0.offset) }.map(\.element) }
    }

    /// A finger takes the mark at [place]; what it does until [letGo] is one step.
    mutating func hold(_ place: Int) {
        guard marks.indices.contains(place) else { return }
        held = (place, marks[place])
    }

    mutating func move(_ way: CGSize) {
        guard let held, marks.indices.contains(held.place) else { return }
        marks[held.place] = held.from.moved(way, in: size)
    }

    mutating func letGo() {
        guard let held else { return }
        self.held = nil
        guard marks.indices.contains(held.place), marks[held.place] != held.from else { return }
        var old = marks
        old[held.place] = held.from
        remember(old)
    }

    mutating func undo() {
        held = nil
        if let old = before.popLast() { marks = old }
    }

    private mutating func change(_ how: (inout [CountMark]) -> Void) {
        letGo()
        let old = marks
        how(&marks)
        remember(old)
    }

    private mutating func remember(_ old: [CountMark]) { before = (before + [old]).suffix(Self.steps) }

    /// The marks a finger going from [a] to [b] touches.
    func touched(from a: CGPoint, to b: CGPoint, step: Double) -> Set<Int> {
        let n = min(1000, max(1, Int((hypot(b.x - a.x, b.y - a.y) / max(0.001, step)).rounded(.up))))
        let way = (0...n).map { CGPoint(x: a.x + (b.x - a.x) * Double($0) / Double(n), y: a.y + (b.y - a.y) * Double($0) / Double(n)) }
        return Set(marks.indices.filter { i in way.contains { marks[i].contains($0) } })
    }

    // MARK: Steps

    mutating func toPage() { if step == .marks { letGo(); step = .page } }

    /// One step back; from the marks they go. False: there is nothing before this.
    mutating func back() -> Bool {
        switch step {
        case .page: step = .marks
        case .marks: (marks, before, held, step) = ([], [], nil, frame == nil ? .tap : .frame)
        case .frame: anotherExample()
        case .tap: return false
        }
        return true
    }
}

/// The page that is saved: the photo with its marks, and the total under it or, on a page across, beside it.
struct CountPage: Equatable {
    enum Paper: String, CaseIterable {
        case original, a4, letter, legal

        var title: String {
            switch self {
            case .original: "Original"
            case .a4: "A4"
            case .letter: "Letter"
            case .legal: "Legal"
            }
        }

        /// Upright, in points; nil: as large as what is on it.
        var size: CGSize? {
            switch self {
            case .original: nil
            case .a4: CGSize(width: 595, height: 842)
            case .letter: CGSize(width: 612, height: 792)
            case .legal: CGSize(width: 612, height: 1008)
            }
        }
    }

    var paper = Paper.original
    var lying = false
    var showsMarks = true

    static let label = 12.0, number = 60.0

    /// Where everything stands, in points. [k]: how much larger than on a page 400 wide.
    struct Layout: Equatable {
        var size: CGSize
        var photo: CGRect
        /// The middle and the top of the words, and of the number under them.
        var words: CGPoint
        var total: CGPoint
        var k: Double
    }

    func layout(photo: CGSize, total: Int) -> Layout {
        let short = 400.0, margin = 15.0, gap = 10.0, line = 1.2
        // A digit is a little over half as wide as it is high.
        let wide = max(50, Double("\(total)".count) * Self.number * 0.58) + 2 * gap, high = gap + Self.label * line + gap + Self.number * line + gap
        let page: CGSize, at: CGRect
        if let size = paper.size {
            let long = short * size.height / size.width
            page = lying ? CGSize(width: long, height: short) : CGSize(width: short, height: long)
            let room = CGSize(width: page.width - 2 * margin - (lying ? wide : 0), height: page.height - 2 * margin - (lying ? 0 : high))
            let k = min(room.width / photo.width, room.height / photo.height), w = photo.width * k, h = photo.height * k
            at = lying ? CGRect(x: (page.width - w - wide) / 2, y: (page.height - h) / 2, width: w, height: h) : CGRect(x: (page.width - w) / 2, y: margin, width: w, height: h)
        } else {
            let k = short / min(photo.width, photo.height), w = photo.width * k, h = photo.height * k
            page = lying ? CGSize(width: w + wide, height: max(h, high)) : CGSize(width: max(w, wide), height: h + high)
            at = lying ? CGRect(x: 0, y: (page.height - h) / 2, width: w, height: h) : CGRect(x: (page.width - w) / 2, y: 0, width: w, height: h)
        }
        let x = lying ? at.maxX + wide / 2 : page.width / 2, top = lying ? (page.height - high) / 2 : at.maxY
        // An Original page is as long as A4.
        let k = (paper.size?.height ?? 842) / max(page.width, page.height)
        return Layout(size: CGSize(width: page.width * k, height: page.height * k), photo: CGRect(x: at.minX * k, y: at.minY * k, width: at.width * k, height: at.height * k),
                      words: CGPoint(x: x * k, y: (top + gap) * k), total: CGPoint(x: x * k, y: (top + 2 * gap + Self.label * line) * k), k: k)
    }

    /// Whether the highest number has room in every mark, with [free] on each side; if not, all of them are dots.
    static func numbersFit(_ marks: [CountMark], scale: Double, letters: Double, free: Double) -> Bool {
        let wide = Double("\(marks.count)".count) * letters * 0.62 + 2 * free, high = letters * 0.75 + 2 * free
        // Numbers stand upright in marks that slant: a circle in the mark has to hold them.
        return marks.allSatisfy { m in
            let w = m.width * scale, h = m.height * scale
            return m.turn == 0 ? w >= wide && h >= high : min(w, h) >= hypot(wide, high)
        }
    }
}
