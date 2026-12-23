import Foundation

/// How the paper in the live picture lies.
enum CameraFit { case none, far, good }

/// What the camera tells the user while it looks for edges.
enum CameraTip: String {
    case looking = "Looking for the edges…"
    case closer = "Go closer."
    case still = "Hold still."
    case notFound = "No edges found. Manual takes the photo without them."
    case taken = "Taken. Ready for the next one."
}

/// Who takes PrintJet's photos of paper; chosen in Settings.
enum CameraChoice: String, CaseIterable, Identifiable {
    case apple, own

    var id: Self { self }
    var title: String { self == .apple ? "Apple's scanner" : "PrintJet's camera" }

    private static let key = "camera"

    static func chosen(_ store: UserDefaults = .standard) -> CameraChoice { store.string(forKey: key).flatMap(CameraChoice.init) ?? .apple }
    func choose(_ store: UserDefaults = .standard) { store.set(rawValue, forKey: Self.key) }
}

/// The light: a tap goes on to the next.
enum CameraFlash: String, CaseIterable {
    case auto, on, off

    var title: String {
        switch self {
        case .auto: "Flash: automatic"
        case .on: "Light on"
        case .off: "Flash off"
        }
    }

    var next: CameraFlash { Self.allCases[(Self.allCases.firstIndex(of: self)! + 1) % Self.allCases.count] }
}

/// What the camera remembers from one time to the next.
struct CameraHabits {
    var store = UserDefaults.standard

    var auto: Bool {
        get { store.object(forKey: "cameraAuto") as? Bool ?? true }
        nonmutating set { store.set(newValue, forKey: "cameraAuto") }
    }
    var flash: CameraFlash {
        get { store.string(forKey: "cameraFlash").flatMap(CameraFlash.init) ?? .auto }
        nonmutating set { store.set(newValue.rawValue, forKey: "cameraFlash") }
    }
    var grid: Bool {
        get { store.bool(forKey: "cameraGrid") }
        nonmutating set { store.set(newValue, forKey: "cameraGrid") }
    }
}

/// The rules of the camera, without a camera.
enum CameraRules {
    /// A sheet is big enough when it takes this part of the picture's width or height.
    private static let big: CGFloat = 0.65
    /// In a frame: smaller than this in both directions is too far away; outside of the frame made this much larger is beside it.
    private static let small: CGFloat = 0.8, around: CGFloat = 1.15
    /// A bank card's height to its width, and an open passport's.
    private static let card: CGFloat = 0.631, passport: CGFloat = 1.42
    /// The most a pinch enlarges.
    static let mostZoom: CGFloat = 2.5

    /// Whether paper at [seen] fills enough of a picture of [size].
    static func fit(_ seen: Corners?, _ size: CGSize) -> CameraFit {
        guard let box = seen?.box else { return .none }
        return box.width >= size.width * big || box.height >= size.height * big ? .good : .far
    }

    /// Whether what was [seen] is what the [frame] is for.
    static func fit(_ seen: Corners?, in frame: CGRect) -> CameraFit {
        guard let box = seen?.box else { return .none }
        if box.width < frame.width * small, box.height < frame.height * small { return .far }
        let more = (around - 1) / 2, room = frame.insetBy(dx: -frame.width * more, dy: -frame.height * more)
        return box.minX >= room.minX && box.minY >= room.minY && box.maxX <= room.maxX && box.maxY <= room.maxY ? .good : .none
    }

    /// The frame of [outline] in a picture of [area], in points; nil for a mode without one.
    static func frame(_ outline: CameraOutline, _ area: CGSize) -> CGRect? {
        let size: CGSize
        switch outline {
        case .card:
            // 40 to the left and right, and above and below where the picture is wide.
            let w = min(area.width - 80, (area.height - 80) / card)
            size = CGSize(width: w, height: w * card)
        case .passport:
            let w = min((area.height - 120) / passport, area.width - 80)
            size = CGSize(width: w, height: w * passport)
        case .none, .page: return nil
        }
        guard size.width > 0 else { return nil }
        return CGRect(x: (area.width - size.width) / 2, y: (area.height - size.height) / 2, width: size.width, height: size.height)
    }

    /// Around one exercise at first, from 0 to 1 of the picture.
    static let exercise = CGRect(x: 0.1, y: 0.35, width: 0.8, height: 0.25)

    /// [frame], from 0 to 1, pulled at a corner, or moved with [.all]; it stays in the picture and at least [least] in size.
    static func pulled(_ frame: CGRect, _ grip: Corners.Grip, by: CGSize, least: CGSize) -> CGRect {
        func within(_ x: CGFloat, _ low: CGFloat, _ high: CGFloat) -> CGFloat { max(low, min(high, x)) }
        guard grip.isCorner else { return frame.offsetBy(dx: within(by.width, -frame.minX, 1 - frame.maxX), dy: within(by.height, -frame.minY, 1 - frame.maxY)) }
        let left = grip == .topLeft || grip == .bottomLeft, upper = grip == .topLeft || grip == .topRight
        let l = left ? within(frame.minX + by.width, 0, frame.maxX - least.width) : frame.minX, r = left ? frame.maxX : within(frame.maxX + by.width, frame.minX + least.width, 1)
        let t = upper ? within(frame.minY + by.height, 0, frame.maxY - least.height) : frame.minY, b = upper ? frame.maxY : within(frame.maxY + by.height, frame.minY + least.height, 1)
        return CGRect(x: l, y: t, width: r - l, height: b - t)
    }

    /// What a finger at [at] takes hold of: the nearest corner within 40, or the whole frame from inside. In points, as [frame].
    static func grip(_ frame: CGRect, at: CGPoint) -> Corners.Grip? {
        let corners = Corners(frame), near = Corners.Grip.allCases.filter(\.isCorner).map { g in (g, hypot(corners.at(g).x - at.x, corners.at(g).y - at.y)) }.min { $0.1 < $1.1 }
        if let near, near.1 < 40 { return near.0 }
        return frame.contains(at) ? .all : nil
    }

    /// What must be free before another photo, with [taken] bytes of photos already: they are copied, and a document is made of them.
    static func needed(_ taken: Int64) -> Int64 { taken * 3 + 50 * 1024 * 1024 }

    /// The next zoom of the button: 2x from 1x, and from anything else back to 1x.
    static func nextZoom(_ now: CGFloat) -> CGFloat { abs(now - 1) < 0.05 ? 2 : 1 }

    static func zoom(_ wanted: CGFloat, least: CGFloat, most: CGFloat) -> CGFloat { min(max(wanted, least), max(least, min(most, mostZoom))) }

    static func zoomText(_ zoom: CGFloat) -> String { zoom == zoom.rounded() ? "\(Int(zoom))x" : String(format: "%.1fx", Double(zoom)) }

    /**
     The corners of a photo: those [found] in it, if they agree with the ones the user saw [live] or
     there were none; otherwise what was seen is what is meant. All from 0 to 1.
     */
    static func meant(live: Corners?, found: Corners?) -> Corners? {
        guard let live else { return found }
        guard let found else { return live }
        return zip(live.all, found.all).allSatisfy { hypot($0.x - $1.x, $0.y - $1.y) < 0.06 } ? found : live
    }

    /// What of a photo is meant in a mode with this [outline]: a card is where the [frame] was, if its edges can't be told or something else was found.
    static func meant(_ outline: CameraOutline, live: Corners?, found: Corners?, frame: Corners?) -> Corners? {
        let seen = outline == .none ? nil : meant(live: live, found: found)
        guard outline == .card || outline == .passport, let frame else { return seen ?? frame }
        return seen.flatMap { fit($0, in: frame.box) == .good ? $0 : nil } ?? frame
    }
}

extension Corners {
    /// From 0 to 1, in the pixels or points of a picture of [size].
    func on(_ size: CGSize) -> Corners { Corners(all.map { CGPoint(x: $0.x * size.width, y: $0.y * size.height) }) }

    /// Back: from 0 to 1 of a picture of [size].
    func parts(of size: CGSize) -> Corners { on(CGSize(width: 1 / size.width, height: 1 / size.height)) }

    var middle: CGPoint { CGPoint(x: all.reduce(0) { $0 + $1.x } / 4, y: all.reduce(0) { $0 + $1.y } / 4) }
}

/// The paper as it is drawn: one look that doesn't find it mustn't make its outline blink.
struct CameraHeld: Equatable {
    static let long = 300
    private(set) var paper: Corners?
    private var at = 0

    mutating func see(_ new: Corners?, _ now: Int) {
        if new != nil { (paper, at) = (new, now) } else if now - at > Self.long { paper = nil }
    }
}

/**
 Whether the paper lies still: for a second within 12 of where it was. From then on it counts as still
 until it is more than 36 from there, so that a hand's shaking doesn't stop the count. Places are
 measured in a picture 640 long; times in milliseconds.
 */
struct CameraSteady {
    enum State { case lost, moving, steady }

    private static let still = 12.0, long = 1000, gap = 300
    /// Paper that moved this far is another one, or in another place.
    static let gone = 36.0

    private var first = 0, last = 0, count = 0
    private var sum = CGPoint.zero
    /// Where it was when it had been still long enough.
    private var held: CGPoint?

    /// Its middle is [at], or it isn't seen, at [now].
    mutating func see(_ at: CGPoint?, _ now: Int) -> State {
        if count > 0, now - last > Self.gap { count = 0 }
        guard let at else { return state(now) }
        if count == 0 { held = nil }
        let from = held ?? (count == 0 ? at : CGPoint(x: sum.x / CGFloat(count), y: sum.y / CGFloat(count))), off = Double(hypot(at.x - from.x, at.y - from.y))
        if count == 0 || off > (held == nil ? Self.still : Self.gone) { (held, first, sum, count) = (nil, now, .zero, 0) }
        sum = CGPoint(x: sum.x + at.x, y: sum.y + at.y)
        count += 1
        last = now
        if held == nil, now - first >= Self.long { held = at }
        return off > Self.gone ? .lost : state(now)
    }

    /// What is so at [now] if nothing new was seen.
    func state(_ now: Int) -> State {
        if count == 0 || now - last > Self.gap { return .lost }
        return last - first >= Self.long ? .steady : .moving
    }
}

/**
 Takes the photo by itself: once the paper lies well and still it counts 3-2-1, unless something changes
 meanwhile. After a photo it waits until that paper has gone, so none is taken twice; with [waits] it
 does so from the start. The camera tells it what it sees (`see`), and asks it often what to show
 (`at`). Times are in milliseconds.
 */
struct CameraShutter {
    /// What shows; [take]: now.
    struct Step: Equatable {
        var tip: CameraTip
        var count: Int?
        var take = false
    }

    static let step = 950
    private static let patience = 5000, away = 600, calm = 400

    private var steady = CameraSteady()
    private var fit = CameraFit.none
    private var waiting: Bool
    private var counting: Int?
    /// Where the paper was last, where it was when its photo was taken, and when it was last there.
    private var last: CGPoint?, taken: CGPoint?
    private var near: Int
    /// Since when the pictures show no paper; nil while they do, or none came.
    private var bare: Int?
    /// When it last lay as it should, or was only too small.
    private var useful: Int
    private var tip: CameraTip, next: CameraTip
    private var since: Int

    init(_ now: Int, waits: Bool = false) {
        waiting = waits
        (near, useful, since) = (now, now, now)
        tip = waits ? .taken : .looking
        next = tip
    }

    mutating func see(_ middle: CGPoint?, _ fit: CameraFit, _ now: Int) {
        let state = steady.see(middle, now)
        guard let middle else {
            // Only pictures show that it has gone: not the time in which none came.
            let from = bare ?? now
            bare = from
            if now - from >= Self.away { waiting = false }
            return
        }
        bare = nil
        if state == .lost { counting = nil }
        if waiting {
            // One wrong look isn't another page: it has to stay elsewhere.
            let from = taken ?? middle
            taken = from
            if Double(hypot(middle.x - from.x, middle.y - from.y)) <= CameraSteady.gone { near = now } else if now - near >= Self.away { waiting = false }
        }
        last = middle
        self.fit = fit
        if fit != .none { useful = now }
        if fit != .good { counting = nil }
    }

    mutating func at(_ now: Int) -> Step {
        let state = steady.state(now)
        if state == .lost { (fit, counting) = (.none, nil) }
        if !waiting, fit == .good, state == .steady, counting == nil { counting = now }
        if state != .steady { counting = nil }
        if let from = counting, now - from >= 3 * Self.step { return Step(tip: .still, take: true) }
        say(waiting ? .taken : fit == .good ? .still : fit == .far ? .closer : now - useful >= Self.patience ? .notFound : .looking, now)
        return Step(tip: tip, count: counting.map { 3 - (now - $0) / Self.step })
    }

    /// The words change only when what they say has been so for a moment: they are read, and read out.
    private mutating func say(_ new: CameraTip, _ now: Int) {
        if new != next { (next, since) = (new, now) }
        if next != tip, now - since >= Self.calm || next == .taken || next == .notFound { tip = next }
    }

    /// It looks again after a question or another screen: what it didn't see meanwhile hasn't gone.
    mutating func resumed(_ now: Int) { (bare, near, useful) = (nil, now, now) }

    /// A photo was taken, by hand too.
    mutating func took(_ now: Int) { (counting, waiting, taken, near, bare, useful) = (nil, true, last, now, nil, now) }
}
