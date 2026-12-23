import Foundation

/**
 One side of a card, or an open passport: its photo as taken ([size] in pixels, upright), what of it is
 the card, and how the cut-out card is turned.
 */
struct IdSide: Hashable {
    var file: URL
    var size: CGSize
    var corners: Corners
    /// Quarter turns clockwise.
    var turns = 0
    /// From the photo library or a file, not from the scanner.
    var chosen = false

    /// The cut-out card's size in the photo's pixels, turned.
    var cut: CGSize {
        let w = max(1, corners.size.width.rounded()), h = max(1, corners.size.height.rounded())
        return turns % 2 == 0 ? CGSize(width: w, height: h) : CGSize(width: h, height: w)
    }

    var isWide: Bool { cut.width > cut.height }
    /// The cut-out card's width for its height.
    var shape: Double { cut.width / cut.height }

    /**
     Where the card is in a photo: all of it if it has the card's shape already, as a scan has; else
     what [find] sees, if that can be a card seen a little from the side.
     */
    static func corners(in size: CGSize, _ type: IdType, find: () -> Corners?) -> Corners {
        let whole = Corners(whole: size)
        return fits(whole, type, 0.04) ? whole : find().flatMap { fits($0, type) ? $0 : nil } ?? whole
    }

    /// Whether these can be the corners of such a card; by default, one seen a little from the side.
    static func fits(_ c: Corners, _ type: IdType, _ off: Double = 0.25) -> Bool {
        let s = c.size
        return IdPapers.isNear(max(s.width, s.height) / max(1, min(s.width, s.height)), type.shape, off)
    }
}

/// Which side of which page.
struct IdSpot: Hashable {
    var page: Int
    var side: Int
}

/// The frame being set around one side; [fresh] until its photo is accepted.
struct IdCrop: Equatable {
    var at: IdSpot
    var corners: Corners
    var fresh: Bool
}

/// Everything the user has done so far.
struct IdState: Equatable {
    var type = IdType.card
    /// Both sides are wanted: with one there, the back is still to come.
    var both = false
    var paper = IdPaper.a4
    /// ScanFilter's name.
    var filter = "original"
    var rounded = true
    /// As typed by the user; nil for the usual name.
    var name: String?
    /// Each page holds one side, or the front and the back.
    var pages: [[IdSide]] = []
    var crop: IdCrop?

    var needsBack: Bool { both && pages.count == 1 && pages[0].count == 1 }
    /// No page has two sides.
    var isSingle: Bool { pages.allSatisfy { $0.count == 1 } }

    subscript(at: IdSpot) -> IdSide? {
        get { pages.indices.contains(at.page) && pages[at.page].indices.contains(at.side) ? pages[at.page][at.side] : nil }
        set { if let newValue, self[at] != nil { pages[at.page][at.side] = newValue } }
    }

    /// What a side is called: "Front", "Back", or what it is if it is the only one.
    func name(of at: IdSpot) -> String {
        let two = both || pages.indices.contains(at.page) && pages[at.page].count == 2
        return two ? (at.side == 0 ? "Front" : "Back") : type == .card ? "Card" : type.label
    }
}

/// The steps of the ID card tool, with Undo; without photos and files, so that they can be checked.
struct IdDesk {
    private(set) var state: IdState
    private(set) var history: [IdState] = []
    private let settings: UserDefaults

    private static let steps = 20
    private static let keyBoth = "idCardBoth", keyPaper = "idCardPaper", keyRounded = "idCardRounded"

    init(_ settings: UserDefaults = .standard, type: IdType = .card) {
        self.settings = settings
        state = Self.first(type, settings)
    }

    /// Nothing photographed yet: a card on A4, a passport on the size that was chosen last, and always in its own colours.
    private static func first(_ type: IdType, _ settings: UserDefaults) -> IdState {
        IdState(type: type, both: type == .card && settings.bool(forKey: keyBoth),
                paper: type == .card ? .a4 : settings.string(forKey: keyPaper).flatMap(IdPaper.init) ?? .a4,
                rounded: settings.object(forKey: keyRounded) as? Bool ?? true)
    }

    /// A step that Undo takes back.
    private mutating func change(_ by: (inout IdState) -> Void) {
        var new = state
        by(&new)
        guard new != state else { return }
        remember()
        state = new
    }

    private mutating func remember() {
        var old = state
        old.crop = nil
        history = (history + [old]).suffix(Self.steps)
    }

    mutating func undo() { if let last = history.popLast() { state = last } }

    // MARK: - Photos

    /// One side, both sides or a passport; which of the first two is remembered.
    mutating func choose(_ type: IdType, both: Bool) {
        guard state.pages.isEmpty else { return }
        if type == .card { settings.set(both, forKey: Self.keyBoth) }
        history = []
        state = Self.first(type, settings)
    }

    /// Pictures from elsewhere: two of a card are its two sides, others get a page each.
    mutating func open(_ sides: [IdSide], _ type: IdType) {
        let both = type == .card && sides.count == 2
        history = []
        state = Self.first(type, settings)
        state.both = both
        state.pages = both ? [sides] : sides.map { [$0] }
    }

    /// A new photo, or one in the place of [at]. Where nobody has cut it out yet, or a side follows, its frame comes first.
    mutating func add(_ side: IdSide, at: IdSpot? = nil) {
        let at = at.flatMap { state[$0] == nil ? nil : $0 }
        // Taken again before it was accepted: one step for Undo and Back, not two.
        if at == nil || state.crop?.fresh != true || state.crop?.at != at { remember() }
        state.crop = nil
        if let at { state[at] = side } else if state.needsBack { state.pages[0].append(side) } else {
            state.both = state.both && state.pages.isEmpty
            state.pages.append([side])
        }
        if state.both || side.chosen {
            state.crop = IdCrop(at: at ?? IdSpot(page: state.pages.count - 1, side: state.pages[state.pages.count - 1].count - 1), corners: side.corners, fresh: true)
        } else { settle() }
    }

    /// A new photo is accepted. Undo takes back changes and photos replaced, not photos added: Delete is for those.
    private mutating func settle() {
        func sides(_ s: IdState?) -> Int? { s?.pages.reduce(0) { $0 + $1.count } }
        if sides(history.last) != sides(state) { history = [] }
    }

    // MARK: - The frame around a side

    mutating func crop(_ at: IdSpot) { state.crop = state[at].map { IdCrop(at: at, corners: $0.corners, fresh: false) } }

    mutating func frame(_ corners: Corners) { state.crop?.corners = corners }

    /// The side in the frame.
    var cropped: IdSide? { state.crop.flatMap { state[$0.at] } }

    /// Leaving the frame would lose something: a photo just taken, or a frame that was moved.
    var cropUnsaved: Bool { state.crop.map { $0.fresh || cropped?.corners != $0.corners } ?? false }

    mutating func cropDone() {
        guard let crop = state.crop else { return }
        func set(_ s: inout IdState) {
            s.crop = nil
            s[crop.at]?.corners = crop.corners
        }
        if crop.fresh {
            set(&state)
            settle()
        } else if cropUnsaved { change(set) } else { state.crop = nil }
    }

    /// Back from the frame: a new photo goes, and the one it replaced comes back; an old one keeps its frame.
    mutating func cropCancel() {
        if state.crop?.fresh == true { undo() } else { state.crop = nil }
    }

    // MARK: - The finished pages

    /// Enough with the front.
    mutating func frontOnly() { state.both = false }

    mutating func addBack() {
        change {
            guard $0.pages.count == 1, $0.pages[0].count == 1 else { return }
            $0.both = true
            if $0.paper == .original { $0.paper = .a4 }
        }
    }

    mutating func turn(_ at: IdSpot) { change { s in s[at].map { s[at]?.turns = ($0.turns + 1) % 4 } } }

    mutating func remove(_ at: IdSpot) {
        let settings = settings
        change {
            guard $0[at] != nil else { return }
            $0.pages[at.page].remove(at: at.side)
            $0.pages.removeAll(where: \.isEmpty)
            // Without its last side the tool starts again, on A4: Original has no page for two.
            if $0.pages.isEmpty { $0 = Self.first($0.type, settings) } else { $0.both = $0.pages[0].count == 2 }
        }
    }

    /// A passport is one picture: a page with two sides stays a card.
    mutating func setType(_ type: IdType) { change { if type == .card || $0.isSingle { $0.type = type } } }

    /// Original has no page for two sides: each becomes a page of its own. The screen asks first.
    mutating func setPaper(_ paper: IdPaper) {
        change {
            $0.paper = paper
            guard paper == .original else { return }
            $0.both = false
            $0.pages = $0.pages.flatMap { $0.map { [$0] } }
        }
        settings.set(paper.rawValue, forKey: Self.keyPaper)
    }

    mutating func setFilter(_ filter: String) { change { $0.filter = filter } }

    mutating func setRounded(_ rounded: Bool) {
        change { $0.rounded = rounded }
        settings.set(rounded, forKey: Self.keyRounded)
    }

    mutating func setName(_ name: String) {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        change { $0.name = name.isEmpty ? nil : LibraryStore.clean(name) }
    }
}
