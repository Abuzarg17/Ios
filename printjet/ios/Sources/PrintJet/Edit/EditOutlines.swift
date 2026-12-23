import Foundation

/// An outline to fill or to draw, on the screen and in a PDF.
struct EditOutline: Equatable {
    enum Step: Equatable {
        case move(CGPoint)
        case line(CGPoint)
        case curve(CGPoint, CGPoint, to: CGPoint)
        case close
    }

    var steps: [Step] = []

    /// How far a curve's handles are from its ends to look like a quarter of a circle.
    private static let round: CGFloat = 0.5523

    fileprivate mutating func lines(_ points: [CGPoint], closed: Bool) {
        steps += points.enumerated().map { $0 == 0 ? .move($1) : .line($1) }
        if closed { steps.append(.close) }
    }

    /// A box with corners of [radius] (nil: all round), with a speech bubble's tail down to [tail].
    fileprivate mutating func rounded(_ box: CGRect, _ radius: CGFloat?, tail: CGFloat? = nil) {
        let (l, t, r, b) = (box.minX, box.minY, box.maxX, box.maxY)
        let rx = min(radius ?? .infinity, box.width / 2), ry = min(radius ?? .infinity, box.height / 2)
        let cx = rx * (1 - Self.round), cy = ry * (1 - Self.round)
        func p(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }
        steps += [.move(p(l + rx, t)), .line(p(r - rx, t)), .curve(p(r - cx, t), p(r, t + cy), to: p(r, t + ry)), .line(p(r, b - ry)), .curve(p(r, b - cy), p(r - cx, b), to: p(r - rx, b))]
        if let tail { steps += [.line(p(l + box.width * 0.45, b)), .line(p(l + box.width * 0.2, tail)), .line(p(l + box.width * 0.25, b))] }
        steps += [.line(p(l + rx, b)), .curve(p(l + cx, b), p(l, b - cy), to: p(l, b - ry)), .line(p(l, t + ry)), .curve(p(l, t + cy), p(l + cx, t), to: p(l + rx, t)), .close]
    }
}

/// The shapes in the order they are offered; filled ones have an inside.
enum EditShapeKind: String, Codable, CaseIterable, Identifiable {
    case rectangle, oval, pentagon, triangle, hexagon, star, rounded, bubble, arrow, thinArrow, check, line, cross, wave

    var id: String { rawValue }

    var title: String {
        switch self {
        case .rectangle: "Rectangle"
        case .oval: "Oval"
        case .pentagon: "Pentagon"
        case .triangle: "Triangle"
        case .hexagon: "Hexagon"
        case .star: "Star"
        case .rounded: "Rounded rectangle"
        case .bubble: "Speech bubble"
        case .arrow: "Arrow"
        case .thinArrow: "Thin arrow"
        case .check: "Check"
        case .line: "Line"
        case .cross: "Cross"
        case .wave: "Wave"
        }
    }

    var isFilled: Bool { ![.thinArrow, .check, .line, .cross, .wave].contains(self) }

    /// Width by height at first.
    var ratio: CGFloat {
        switch self {
        case .rectangle, .oval, .rounded, .cross: 1
        case .pentagon, .star: 1.05
        case .triangle, .hexagon: 1.15
        case .bubble: 1.3
        case .arrow: 1.6
        case .thinArrow: 2.5
        case .check: 1.2
        case .line: 8
        case .wave: 3
        }
    }

    /// Its outline in a box of [w] x [h], [inset] from the edges so that the border stays inside.
    func outline(_ w: CGFloat, _ h: CGFloat, inset: CGFloat) -> EditOutline {
        let i = min(inset, min(w, h) * 0.45), iw = w - 2 * i, ih = h - 2 * i
        func at(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: i + iw * x, y: i + ih * y) }
        func lines(_ p: [(CGFloat, CGFloat)], closed: Bool = true) -> EditOutline {
            var out = EditOutline()
            out.lines(p.map { at($0.0, $0.1) }, closed: closed)
            return out
        }
        var out = EditOutline()
        switch self {
        case .rectangle: return lines([(0, 0), (1, 0), (1, 1), (0, 1)])
        case .oval: out.rounded(CGRect(x: i, y: i, width: iw, height: ih), nil)
        case .pentagon: return lines([(0.5, 0), (1, 0.382), (0.809, 1), (0.191, 1), (0, 0.382)])
        case .triangle: return lines([(0.5, 0), (1, 1), (0, 1)])
        case .hexagon: return lines([(0.25, 0), (0.75, 0), (1, 0.5), (0.75, 1), (0.25, 1), (0, 0.5)])
        case .star: return lines([(0.5, 0), (0.618, 0.382), (1, 0.382), (0.691, 0.618), (0.809, 1), (0.5, 0.764), (0.191, 1), (0.309, 0.618), (0, 0.382), (0.382, 0.382)])
        case .rounded: out.rounded(CGRect(x: i, y: i, width: iw, height: ih), min(w, h) * 0.2)
        case .bubble: out.rounded(CGRect(x: i, y: i, width: iw, height: ih * 0.78), min(w, h) * 0.16, tail: i + ih)
        case .arrow: return lines([(0, 0.28), (0.55, 0.28), (0.55, 0), (1, 0.5), (0.55, 1), (0.55, 0.72), (0, 0.72)])
        case .thinArrow:
            out = lines([(0, 0.5), (1, 0.5)], closed: false)
            // As long as it is high, so the head doesn't get flat in a long arrow.
            let back = i + iw - min(ih * 0.6, iw * 0.5)
            out.lines([CGPoint(x: back, y: i), at(1, 0.5), CGPoint(x: back, y: i + ih)], closed: false)
        case .check: return lines([(0, 0.55), (0.35, 1), (1, 0)], closed: false)
        case .line: return lines([(0, 0.5), (1, 0.5)], closed: false)
        case .cross:
            out = lines([(0, 0), (1, 1)], closed: false)
            out.steps += lines([(1, 0), (0, 1)], closed: false).steps
        case .wave:
            out.steps = [.move(at(0, 0.5))]
            for n in 0..<4 {
                // Half a swing each, up and down in turn; a curve reaches three quarters of the way to its handles.
                let peak: CGFloat = n % 2 == 0 ? 0.5 - 0.6667 : 0.5 + 0.6667, a = CGFloat(n) / 4
                out.steps.append(.curve(at(a + 0.0911, peak), at(a + 0.1589, peak), to: at(a + 0.25, 0.5)))
            }
        }
        return out
    }
}

/// The marks of a form.
enum EditMarkKind: String, Codable, CaseIterable, Identifiable {
    case dot, check, cross

    var id: String { rawValue }
    var title: String { self == .dot ? "Dot" : self == .check ? "Check" : "Cross" }

    /// How thick its lines are, as a part of its size; the dot is filled instead.
    static let line: CGFloat = 0.14

    func outline(_ w: CGFloat, _ h: CGFloat) -> EditOutline {
        switch self {
        case .dot:
            var out = EditOutline()
            out.rounded(CGRect(x: w * 0.1, y: h * 0.1, width: w * 0.8, height: h * 0.8), nil)
            return out
        case .check: return EditShapeKind.check.outline(w, h, inset: min(w, h) * (Self.line / 2 + 0.03))
        case .cross: return EditShapeKind.cross.outline(w, h, inset: min(w, h) * (Self.line / 2 + 0.05))
        }
    }
}

extension EditStroke {
    /// The finger's movement as curves through the middles between its points, so it has no corners.
    var outline: EditOutline {
        var out = EditOutline(steps: [.move(points[0])])
        if points.count == 1 {
            out.steps.append(.line(points[0]))
            return out
        }
        func between(_ a: CGPoint, _ b: CGPoint, _ part: CGFloat) -> CGPoint { a.plus(b.from(a).times(part)) }
        var at = between(points[0], points[1], 0.5)
        out.steps.append(.line(at))
        for i in 1..<(points.count - 1) {
            let end = between(points[i], points[i + 1], 0.5)
            out.steps.append(.curve(between(at, points[i], 2 / 3), between(end, points[i], 2 / 3), to: end))
            at = end
        }
        out.steps.append(.line(points[points.count - 1]))
        return out
    }
}
