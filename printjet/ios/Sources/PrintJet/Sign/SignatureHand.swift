import Foundation

/// A finger on the screen, and where it was the last time.
struct SignatureFinger {
    var was: CGPoint
    var now: CGPoint

    /// How far these moved together, how much farther apart they are, and by how many degrees they turned, clockwise.
    static func way(_ fingers: [SignatureFinger]) -> (move: CGSize, zoom: CGFloat, turn: CGFloat) {
        guard let a = fingers.first else { return (.zero, 1, 0) }
        guard fingers.count > 1 else { return (CGSize(width: a.now.x - a.was.x, height: a.now.y - a.was.y), 1, 0) }
        let b = fingers[1], move = CGSize(width: (a.now.x - a.was.x + b.now.x - b.was.x) / 2, height: (a.now.y - a.was.y + b.now.y - b.was.y) / 2)
        let (zoom, turn) = from(b.was.from(a.was), to: b.now.from(a.now))
        return (move, zoom, turn)
    }

    /// What makes one arrow of the other.
    fileprivate static func from(_ a: CGPoint, to b: CGPoint) -> (zoom: CGFloat, turn: CGFloat) {
        let before = hypot(a.x, a.y), after = hypot(b.x, b.y)
        guard before > 1, after > 1 else { return (1, 0) }
        let turn = (atan2(b.y, b.x) - atan2(a.y, a.x)) * 180 / .pi
        return (after / before, turn > 180 ? turn - 360 : turn < -180 ? turn + 360 : turn)
    }
}

/**
 What the fingers do on a page with signatures, from the first one down to the last one up. One finger moves a
 signature, or turns and resizes it by its handle; two do all of that at once, beside a small selected one too.
 Where no signature is held, two enlarge the page. All places are in points of the screen.
 */
struct SignatureHand {
    /// How far off a signature or its handle a finger may be, and how far it may slip in a tap.
    static let near: CGFloat = 14, reach: CGFloat = 28, slip: CGFloat = 10

    private let down: CGPoint
    private let hit: Int?
    private let byHandle: Bool
    private var way = CGSize.zero
    private var isMoving = false
    /// The signature that was changed.
    private var held: Int?

    init(_ finger: CGPoint, _ zoom: ZoomPlace, _ here: [SignatureStamp], selected: Int?) {
        down = finger
        let at = zoom.toPicture(finger), page = zoom.picture
        // The page's own points are smaller on the screen, or larger.
        let handle = here.first { $0.id == selected }.map { $0.corners(on: page)[2].far(at) * zoom.scale < Self.reach } == true
        byHandle = handle
        hit = handle ? selected : here.last { $0.holds(at, on: page, near: Self.near / zoom.scale) }?.id
    }

    mutating func move(_ fingers: [SignatureFinger], _ zoom: inout ZoomPlace, _ stamps: inout SignatureStamps, selected: inout Int?) {
        let now = SignatureFinger.way(fingers)
        way = CGSize(width: way.width + now.move.width, height: way.height + now.move.height)
        // The first movement counts from where the finger came down.
        let first = !isMoving
        if first {
            guard fingers.count > 1 || hypot(way.width, way.height) > Self.slip else { return }
            isMoving = true
            if let hit { selected = hit }
        }
        let move = first ? way : now.move
        guard let id = held ?? hit ?? (fingers.count > 1 ? selected : nil) else {
            let middle = fingers.count > 1 ? CGPoint(x: (fingers[0].was.x + fingers[1].was.x) / 2, y: (fingers[0].was.y + fingers[1].was.y) / 2) : fingers[0].was
            return zoom.by(now.zoom, around: middle, pan: CGPoint(x: move.width, y: move.height))
        }
        if held == nil { stamps.step() }
        held = id
        let page = zoom.picture, place = zoom
        stamps.change(id) { s in
            if byHandle, fingers.count == 1 {
                let middle = place.toScreen(s.middle(on: page)), by = SignatureFinger.from((first ? down : fingers[0].was).from(middle), to: fingers[0].now.from(middle))
                s.resize(by: by.zoom, turn: by.turn)
            } else {
                s.resize(by: now.zoom, turn: now.turn)
                s.move(by: CGSize(width: move.width / place.scale, height: move.height / place.scale), on: page)
            }
        }
    }

    /// The last finger is up. Gives the place on the page, in its own points, where a signature was asked for.
    func up(_ zoom: ZoomPlace, _ stamps: inout SignatureStamps, selected: inout Int?) -> CGPoint? {
        if let held { stamps.change(held) { $0.straighten() } }
        if isMoving { return nil }
        if hit != nil || selected != nil {
            selected = hit
            return nil
        }
        return zoom.isOnPicture(down) ? zoom.toPicture(down) : nil
    }
}
