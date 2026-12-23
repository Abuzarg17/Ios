import Foundation

/// A point set in the photo, in its pixels; [n] counts them in the order they were set.
struct MeasureSpot: Equatable {
    var at: CGPoint
    var n: Int
}

/**
 The line that is being measured, from point to point. While [drawing], a live line runs from the last
 point to the pointer. Nothing here knows the screen or the size of things: distances come from a MeasurePlane.
 */
struct MeasureOutline: Equatable {
    var spots: [MeasureSpot] = []
    var drawing = false
    var closed = false

    /// All lines together, in metres.
    static let most = 100.0

    /// What + would do with the pointer where it is.
    enum Next { case start, add, close, stop, carryOn, nothing }

    /// The first or the last point, whichever the pointer is within [reach] of; the first one goes first.
    func near(_ pointer: CGPoint, reach: Double) -> CGPoint? {
        closed ? nil : [spots.first, spots.last].compactMap { $0?.at }.first { $0.far(pointer) <= reach }
    }

    /// [pointer] as [near] gave it, if it was near a point.
    func next(_ pointer: CGPoint, _ plane: MeasurePlane) -> Next {
        guard plane.at(pointer) != nil, !closed else { return .nothing }
        guard let first = spots.first?.at, let last = spots.last?.at else { return .start }
        if !drawing { return pointer == first || pointer == last ? .carryOn : .nothing }
        if pointer == last { return .stop }
        // Two points don't enclose anything.
        if pointer == first { return spots.count > 2 && fits(pointer, plane) ? .close : .nothing }
        return fits(pointer, plane) ? .add : .nothing
    }

    /// After a tap on +.
    func plus(_ pointer: CGPoint, _ plane: MeasurePlane) -> MeasureOutline {
        var out = self
        switch next(pointer, plane) {
        case .nothing: break
        case .start, .add:
            out.spots.append(MeasureSpot(at: pointer, n: (spots.map(\.n).max() ?? 0) + 1))
            out.drawing = true
        case .close: (out.drawing, out.closed) = (false, true)
        case .stop: out.drawing = false
        case .carryOn:
            // From the first point: the line is taken from its other end.
            if pointer != spots.last?.at { out.spots.reverse() }
            out.drawing = true
        }
        return out
    }

    /// One step back. While drawing, that is only to stop; a closed shape opens again. Then the newest point goes, which is always at one of the two ends.
    func undo() -> MeasureOutline {
        var out = self
        if drawing || closed { (out.drawing, out.closed) = (false, false) } else {
            let newest = spots.map(\.n).max()
            out.spots.removeAll { $0.n == newest }
        }
        return out
    }

    /// The two ends of every line, with the one that closes the shape.
    var lines: [(CGPoint, CGPoint)] {
        let all = spots.map(\.at) + (closed ? spots.prefix(1).map(\.at) : [])
        return Array(zip(all, all.dropFirst()))
    }

    /// The length of every line in metres; nil for one with an end off the surface.
    func lengths(_ plane: MeasurePlane) -> [Double?] {
        lines.map { a, b in
            guard let a = plane.at(a), let b = plane.at(b) else { return nil }
            return a.to(b)
        }
    }

    /// Where the points are on the surface; nil when it doesn't reach one of them, as its corners were moved since.
    func places(_ plane: MeasurePlane) -> [MeasurePlace]? {
        let all = spots.compactMap { plane.at($0.at) }
        return all.count == spots.count ? all : nil
    }

    private func total(_ plane: MeasurePlane) -> Double { lengths(plane).reduce(0) { $0 + ($1 ?? 0) } }

    /// The end of the live line on the surface: where the pointer is, or as far towards it as is left of [most]. nil when there is no live line.
    func live(_ pointer: CGPoint, _ plane: MeasurePlane) -> MeasurePlace? {
        guard drawing, let last = spots.last, let from = plane.at(last.at), let to = plane.at(pointer) else { return nil }
        let far = from.to(to), left = max(0, Self.most - total(plane))
        if far <= left { return to }
        return MeasurePlace(x: from.x + (to.x - from.x) * left / far, y: from.y + (to.y - from.y) * left / far)
    }

    private func fits(_ pointer: CGPoint, _ plane: MeasurePlane) -> Bool {
        guard let last = spots.last, let from = plane.at(last.at), let to = plane.at(pointer) else { return false }
        return total(plane) + from.to(to) <= Self.most
    }
}

/// A finished measurement, in metres: what the drawing shows.
struct Measured: Equatable {
    var places: [MeasurePlace]
    var closed: Bool

    var lines: [(MeasurePlace, MeasurePlace)] {
        let all = places + (closed && places.count > 2 ? places.prefix(1) : [])
        return Array(zip(all, all.dropFirst()))
    }

    var total: Double { lines.reduce(0) { $0 + $1.0.to($1.1) } }

    /// nil for an open line, and where nothing is enclosed.
    var area: Double? {
        guard closed, places.count > 2 else { return nil }
        let twice = places.indices.reduce(0.0) { sum, i in
            let a = places[i], b = places[(i + 1) % places.count]
            return sum + a.x * b.y - b.x * a.y
        }
        return twice == 0 ? nil : abs(twice) / 2
    }

    /**
     How far off the total length may be, in metres: what comes of it when each corner of the known thing
     and each point is set [slip] pixels beside where it belongs, each in its own direction. Bent lines of
     a lens and things that stick out of the surface aren't in it. nil if the points can't be measured.
     */
    static func doubt(_ outline: MeasureOutline, _ corners: Corners, width: Double, height: Double, slip: Double) -> Double? {
        func total(_ corners: Corners, _ outline: MeasureOutline) -> Double? {
            outline.places(MeasurePlane(corners, width: width, height: height)).map { Measured(places: $0, closed: outline.closed).total }
        }
        guard let right = total(corners, outline) else { return nil }
        var sum = 0.0
        for (x, y) in [(slip, 0.0), (0.0, slip)] {
            for i in 0..<4 {
                var points = corners.all
                points[i] = CGPoint(x: points[i].x + x, y: points[i].y + y)
                guard let off = total(Corners(points), outline) else { return nil }
                sum += (off - right) * (off - right)
            }
            for i in outline.spots.indices {
                var moved = outline
                moved.spots[i].at = CGPoint(x: moved.spots[i].at.x + x, y: moved.spots[i].at.y + y)
                guard let off = total(corners, moved) else { return nil }
                sum += (off - right) * (off - right)
            }
        }
        return sum.squareRoot()
    }
}
