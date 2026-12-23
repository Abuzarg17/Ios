import Foundation

/**
 Where a picture stands on the screen: fitted into its frame, then enlarged and moved. The picture
 has its own coordinates (its pixels, or a page's points), so what is drawn on it stays in its
 place at any zoom.
 */
struct ZoomPlace: Equatable {
    var most: CGFloat = 5
    /// The picture's own size.
    private(set) var picture = CGSize.zero
    /// The frame's size on the screen; zero before there is one.
    private(set) var frame = CGSize.zero
    /// Left free around the fitted picture.
    private(set) var margin: CGFloat = 0
    /// 1: fitted.
    private(set) var level: CGFloat = 1
    private var shift = CGPoint.zero

    init(most: CGFloat = 5) { self.most = most }

    /// Points of the screen for one unit of the picture.
    var scale: CGFloat {
        let w = frame.width - margin * 2, h = frame.height - margin * 2
        guard picture.width > 0, picture.height > 0, w > 0, h > 0 else { return 1 }
        return min(w / picture.width, h / picture.height) * level
    }

    /// Where the picture's left upper corner is, in the frame.
    var corner: CGPoint { CGPoint(x: (frame.width - picture.width * scale) / 2 + shift.x, y: (frame.height - picture.height * scale) / 2 + shift.y) }

    /// Where the whole picture is, in the frame.
    var box: CGRect { CGRect(origin: corner, size: CGSize(width: picture.width * scale, height: picture.height * scale)) }

    func toScreen(_ p: CGPoint) -> CGPoint { CGPoint(x: corner.x + p.x * scale, y: corner.y + p.y * scale) }

    func toPicture(_ p: CGPoint) -> CGPoint { CGPoint(x: (p.x - corner.x) / scale, y: (p.y - corner.y) / scale) }

    /// Whether this place in the frame is on the picture.
    func isOnPicture(_ p: CGPoint) -> Bool {
        let q = toPicture(p)
        return q.x >= 0 && q.y >= 0 && q.x <= picture.width && q.y <= picture.height
    }

    /// Enlarges around [center], and moves by [pan]; the picture can't leave the frame.
    mutating func by(_ factor: CGFloat, around center: CGPoint, pan: CGPoint = .zero) {
        let under = toPicture(center)
        level = min(most, max(1, level * factor))
        let now = toScreen(under)
        shift.x += center.x + pan.x - now.x
        shift.y += center.y + pan.y - now.y
        keep()
    }

    mutating func reset() { (level, shift) = (1, .zero) }

    mutating func hold(_ picture: CGSize, margin: CGFloat) {
        (self.picture, self.margin) = (picture, margin)
        keep()
    }

    /// The phone was turned, or the frame made room: what was in the middle stays there.
    mutating func resize(_ to: CGSize) {
        let middle = toPicture(CGPoint(x: frame.width / 2, y: frame.height / 2)), before = frame != .zero
        frame = to
        if before {
            let now = toScreen(middle)
            shift.x += to.width / 2 - now.x
            shift.y += to.height / 2 - now.y
        }
        keep()
    }

    private mutating func keep() {
        let x = max(0, (picture.width * scale - frame.width) / 2 + margin), y = max(0, (picture.height * scale - frame.height) / 2 + margin)
        shift = CGPoint(x: min(x, max(-x, shift.x)), y: min(y, max(-y, shift.y)))
    }

    /// Part of the way from here to [end], from 0 to 1, for a gentle change.
    func towards(_ end: ZoomPlace, _ part: CGFloat) -> ZoomPlace {
        var out = end
        out.level = level + (end.level - level) * part
        out.shift = CGPoint(x: shift.x + (end.shift.x - shift.x) * part, y: shift.y + (end.shift.y - shift.y) * part)
        return out
    }
}
