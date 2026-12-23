import Foundation

/// A place on the measured surface, in metres from the left upper corner of the known thing.
struct MeasurePlace: Equatable {
    var x: Double
    var y: Double
    func to(_ other: MeasurePlace) -> Double { hypot(other.x - x, other.y - y) }
}

/// What lies in the photo to measure by: something flat with four right angles, its sides in metres.
struct MeasureKnown: Equatable {
    enum Kind: String, CaseIterable {
        case a4, letter, card, own

        var title: String {
            switch self {
            case .a4: "A4"
            case .letter: "Letter"
            case .card: "Bank card"
            case .own: "Own size"
            }
        }

        /// For "the corners of ...".
        var noun: String {
            switch self {
            case .a4, .letter: "the sheet"
            case .card: "the card"
            case .own: "the thing"
            }
        }
    }

    var kind: Kind
    var short: Double
    var long: Double

    /// A side of an own size: between a millimetre and what can be measured at all.
    static let sides = 0.001...MeasureOutline.most
    static let a4 = MeasureKnown(kind: .a4, short: 0.210, long: 0.297)
    static let letter = MeasureKnown(kind: .letter, short: 0.2159, long: 0.2794)
    /// ISO 7810 ID-1: every bank card, and most driving licences and ID cards.
    static let card = MeasureKnown(kind: .card, short: 0.05398, long: 0.0856)
    static func own(_ a: Double, _ b: Double) -> MeasureKnown { MeasureKnown(kind: .own, short: min(a, b), long: max(a, b)) }

    /// Whether [corners] in a photo look like this at all, lying across or upright; only what is far off doesn't.
    func fits(_ corners: Corners, photo: CGSize, lens: Double) -> Bool {
        let seen = MeasurePlane.shape(corners, photo: photo, lens: lens)
        return abs(max(seen, 1 / seen) / (long / short) - 1) < 0.25
    }
}

/**
 The flat surface a photo shows, found from something on it of known size: [corners] are where its
 corners are in the photo, [width] is the length of its upper and lower edge in metres and [height]
 that of the others. A photo shows a flat surface in perspective, and four points settle that
 completely, so every place on the same surface can be measured however the camera was held.
 */
struct MeasurePlane {
    /// From metres to the photo, row by row; [back] is its inverse.
    private let forth: [Double]
    private let back: [Double]

    init(_ corners: Corners, width: Double, height: Double) {
        let square = Self.squareTo(corners.all)
        let m = square.enumerated().map { $1 / ($0 % 3 == 0 ? width : $0 % 3 == 1 ? height : 1) }
        let inverse = [m[4] * m[8] - m[5] * m[7], m[2] * m[7] - m[1] * m[8], m[1] * m[5] - m[2] * m[4],
                       m[5] * m[6] - m[3] * m[8], m[0] * m[8] - m[2] * m[6], m[2] * m[3] - m[0] * m[5],
                       m[3] * m[7] - m[4] * m[6], m[1] * m[6] - m[0] * m[7], m[0] * m[4] - m[1] * m[3]]
        // So that everything on the near side of the horizon has a positive third coordinate.
        let c = corners.topLeft, sign: Double = inverse[6] * c.x + inverse[7] * c.y + inverse[8] < 0 ? -1 : 1
        forth = m
        back = inverse.map { $0 * sign }
    }

    /// What is seen at [p] in the photo; nil at the horizon and above it, where the surface isn't.
    func at(_ p: CGPoint) -> MeasurePlace? {
        let (x, y, w) = Self.times(back, p.x, p.y)
        guard w > 0, (x / w).isFinite, (y / w).isFinite else { return nil }
        return MeasurePlace(x: x / w, y: y / w)
    }

    /// Where [p] is in the photo.
    func toPhoto(_ p: MeasurePlace) -> CGPoint {
        let (x, y, w) = Self.times(forth, p.x, p.y)
        return CGPoint(x: x / w, y: y / w)
    }

    private static func times(_ m: [Double], _ x: Double, _ y: Double) -> (Double, Double, Double) {
        (m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5], m[6] * x + m[7] * y + m[8])
    }

    /// The perspective that puts the corners of a square of side 1 onto [p].
    private static func squareTo(_ p: [CGPoint]) -> [Double] {
        let x = p.map { Double($0.x) }, y = p.map { Double($0.y) }
        let ax = x[1] - x[2], ay = y[1] - y[2], bx = x[3] - x[2], by = y[3] - y[2]
        let sx = x[0] - x[1] + x[2] - x[3], sy = y[0] - y[1] + y[2] - y[3], d = ax * by - bx * ay
        let g = (sx * by - bx * sy) / d, h = (ax * sy - sx * ay) / d
        return [x[1] - x[0] + g * x[1], x[3] - x[0] + h * x[3], x[0],
                y[1] - y[0] + g * y[1], y[3] - y[0] + h * y[3], y[0],
                g, h, 1]
    }

    /// How wide the thing between [corners] is for its height, as far as a photo tells: what leans away
    /// looks shorter, and how much depends on the photo's [lens].
    static func shape(_ corners: Corners, photo: CGSize, lens: Double) -> Double {
        let m = squareTo(corners.all.map { CGPoint(x: $0.x - photo.width / 2, y: $0.y - photo.height / 2) }), far = lens * max(photo.width, photo.height)
        func side(_ i: Int) -> Double { ((m[i] * m[i] + m[i + 3] * m[i + 3]) / (far * far) + m[i + 6] * m[i + 6]).squareRoot() }
        return side(0) / side(1)
    }

    /// The focal length for a longer side of 1, from what it would be on 35 mm [film]: cameras write that into their photos. Without it, that of a phone's main camera.
    static func lens(film: Double?, photo: CGSize) -> Double {
        let film = film.flatMap { $0 > 0 && $0.isFinite ? $0 : nil } ?? 26
        return film / 43.27 * hypot(photo.width, photo.height) / max(photo.width, photo.height)
    }
}
