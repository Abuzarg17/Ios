import Foundation

/// The frame around a signature in a photo, with what it was before for Undo. A quarter turn of the photo is a step too.
struct SignatureFrame {
    /// It moves along with the finger; [step] follows when that is lifted.
    var corners: Corners
    /// The photo's, in pixels.
    private(set) var size: CGSize
    private var last: Corners
    /// Nil stands for a quarter turn.
    private var steps: [Corners?] = []

    /// Most of the photo to begin with, easy to take hold of.
    init(_ size: CGSize) {
        self.size = size
        corners = Corners(CGRect(origin: .zero, size: size).insetBy(dx: size.width * 0.1, dy: size.height * 0.1))
        last = corners
    }

    var whole: Corners { Corners(whole: size) }
    var canUndo: Bool { !steps.isEmpty }
    /// The last step was a turn: the photo has to be turned back as well.
    var undoesTurn: Bool { if case .some(.none) = steps.last { true } else { false } }

    mutating func step() {
        guard corners != last else { return }
        steps.append(last)
        last = corners
    }

    mutating func put(_ frame: Corners) {
        corners = frame
        step()
    }

    /// Goes with a quarter turn of the photo, clockwise.
    mutating func turn() {
        steps.append(nil)
        spin(back: false)
    }

    mutating func undo() {
        guard let before = steps.popLast() else { return }
        if let before { (corners, last) = (before, before) } else { spin(back: true) }
    }

    private mutating func spin(back: Bool) {
        let c = corners, (w, h) = (size.width, size.height)
        corners = back ? Corners([c.topRight, c.bottomRight, c.bottomLeft, c.topLeft].map { CGPoint(x: $0.y, y: w - $0.x) })
            : Corners([c.bottomLeft, c.topLeft, c.topRight, c.bottomRight].map { CGPoint(x: h - $0.y, y: $0.x) })
        (size, last) = (CGSize(width: h, height: w), corners)
    }
}
