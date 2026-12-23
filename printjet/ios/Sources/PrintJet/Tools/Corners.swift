import Foundation

/// The four corners of a sheet, a card or an exercise in a picture, in the picture's own coordinates.
struct Corners: Hashable, Codable {
    var topLeft: CGPoint
    var topRight: CGPoint
    var bottomRight: CGPoint
    var bottomLeft: CGPoint

    /// Four points, clockwise from the left upper one.
    init(_ points: [CGPoint]) { (topLeft, topRight, bottomRight, bottomLeft) = (points[0], points[1], points[2], points[3]) }

    /// The whole picture.
    init(whole size: CGSize) { self.init(CGRect(origin: .zero, size: size)) }

    init(_ box: CGRect) {
        self.init([CGPoint(x: box.minX, y: box.minY), CGPoint(x: box.maxX, y: box.minY), CGPoint(x: box.maxX, y: box.maxY), CGPoint(x: box.minX, y: box.maxY)])
    }

    /// Clockwise from the left upper one.
    var all: [CGPoint] { [topLeft, topRight, bottomRight, bottomLeft] }

    /// The size it has once straightened: its longer edges, so nothing gets smaller.
    var size: CGSize {
        CGSize(width: max(topLeft.far(topRight), bottomLeft.far(bottomRight)), height: max(topLeft.far(bottomLeft), topRight.far(bottomRight)))
    }

    /// The upright box around it.
    var box: CGRect {
        let x = all.map(\.x), y = all.map(\.y)
        return CGRect(x: x.min()!, y: y.min()!, width: x.max()! - x.min()!, height: y.max()! - y.min()!)
    }

    func scaled(_ by: CGFloat) -> Corners { Corners(all.map { CGPoint(x: $0.x * by, y: $0.y * by) }) }

    /**
     Whether it can be the outline of something flat: it doesn't cross itself or fold inwards, no
     corner is almost a straight line, and neighbours are at least [apart] from each other.
     */
    func isSound(apart: CGFloat = 1) -> Bool {
        let p = all
        return p.indices.allSatisfy { i in
            let a = p[(i + 3) % 4].from(p[i]), b = p[(i + 1) % 4].from(p[i])
            let (far, near) = (hypot(a.x, a.y), hypot(b.x, b.y))
            guard far >= apart, near >= apart, far > 0, near > 0 else { return false }
            let angle = acos(min(1, max(-1, (a.x * b.x + a.y * b.y) / (far * near)))) * 180 / .pi
            return b.x * a.y - b.y * a.x > 0 && angle <= Self.widest
        }
    }

    private static let widest: CGFloat = 165

    // MARK: - Pulling at it

    /// What of the frame is held: a corner, a side, or all of it.
    enum Grip: Int, CaseIterable {
        case topLeft, topRight, bottomRight, bottomLeft, top, right, bottom, left, all

        var isCorner: Bool { rawValue <= Grip.bottomLeft.rawValue }
        /// A corner before a side, a side before the whole.
        fileprivate var rank: Int { isCorner ? 0 : self == .all ? 2 : 1 }
    }

    /// Where a grip is: the corner, the middle of the side, or the centre.
    func at(_ grip: Grip) -> CGPoint {
        func middle(_ points: CGPoint...) -> CGPoint {
            CGPoint(x: points.reduce(0) { $0 + $1.x } / CGFloat(points.count), y: points.reduce(0) { $0 + $1.y } / CGFloat(points.count))
        }
        return switch grip {
        case .topLeft: topLeft
        case .topRight: topRight
        case .bottomRight: bottomRight
        case .bottomLeft: bottomLeft
        case .top: middle(topLeft, topRight)
        case .right: middle(topRight, bottomRight)
        case .bottom: middle(bottomRight, bottomLeft)
        case .left: middle(bottomLeft, topLeft)
        case .all: middle(topLeft, topRight, bottomRight, bottomLeft)
        }
    }

    /// The grip a finger at [point] takes, if one is within [reach].
    func grip(at point: CGPoint, reach: CGFloat) -> Grip? {
        Grip.allCases.filter { abs(at($0).x - point.x) <= reach && abs(at($0).y - point.y) <= reach }
            .min { ($0.rank, at($0).far(point)) < ($1.rank, at($1).far(point)) }
    }

    /**
     The frame after pulling [grip] by [by]: a corner moves alone, a side straight up and down or
     left and right with its two corners. Nothing leaves the picture; what wouldn't be a sheet any
     more (see isSound) stays as it was.
     */
    func pulled(_ grip: Grip, _ by: CGSize, in picture: CGSize, apart: CGFloat) -> Corners {
        func moved(_ p: CGPoint, _ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: min(max(p.x + x, 0), picture.width), y: min(max(p.y + y, 0), picture.height)) }
        var new = self
        switch grip {
        case .topLeft: new.topLeft = moved(topLeft, by.width, by.height)
        case .topRight: new.topRight = moved(topRight, by.width, by.height)
        case .bottomRight: new.bottomRight = moved(bottomRight, by.width, by.height)
        case .bottomLeft: new.bottomLeft = moved(bottomLeft, by.width, by.height)
        case .top: (new.topLeft, new.topRight) = (moved(topLeft, 0, by.height), moved(topRight, 0, by.height))
        case .right: (new.topRight, new.bottomRight) = (moved(topRight, by.width, 0), moved(bottomRight, by.width, 0))
        case .bottom: (new.bottomRight, new.bottomLeft) = (moved(bottomRight, 0, by.height), moved(bottomLeft, 0, by.height))
        case .left: (new.bottomLeft, new.topLeft) = (moved(bottomLeft, by.width, 0), moved(topLeft, by.width, 0))
        case .all:
            let x = min(max(by.width, -box.minX), picture.width - box.maxX), y = min(max(by.height, -box.minY), picture.height - box.maxY)
            return Corners(all.map { CGPoint(x: $0.x + x, y: $0.y + y) })
        }
        return new.isSound(apart: apart) ? new : self
    }

    /// `pulled`, or as far on the way there as it stays a sheet, so that a corner goes along its limit
    /// with the finger; nil where it never is one.
    func pulledFar(_ grip: Grip, _ by: CGSize, in picture: CGSize, apart: CGFloat) -> Corners? {
        let whole = pulled(grip, by, in: picture, apart: apart)
        if whole != self || by == .zero { return whole }
        func part(_ k: CGFloat) -> Corners { pulled(grip, CGSize(width: by.width * k, height: by.height * k), in: picture, apart: apart) }
        var far: CGFloat = 0, step: CGFloat = 0.5
        for _ in 0..<10 {
            if part(far + step) != self { far += step }
            step /= 2
        }
        return far > 0 ? part(far) : nil
    }
}

extension CGPoint {
    /// How far apart two points are.
    func far(_ other: CGPoint) -> CGFloat { hypot(x - other.x, y - other.y) }

    /// The way from [other] to this one.
    func from(_ other: CGPoint) -> CGPoint { CGPoint(x: x - other.x, y: y - other.y) }
}
