import SwiftUI
import UIKit.UIGestureRecognizerSubclass

/**
 All fingers on a view, from the moment the first one comes down. Whatever is around the view, such as a
 list that scrolls or a sheet that can be pulled down, gets none of them then.
 */
final class SignatureTouches: UIGestureRecognizer {
    /// Where the first one came down.
    var onDown: (CGPoint) -> Void = { _ in }
    /// The oldest one first; the event knows the places it went through in between.
    var onMove: ([SignatureFinger], UIEvent) -> Void = { _, _ in }
    /// The last one is up; true if iOS took them away, as for a call.
    var onUp: (Bool) -> Void = { _ in }
    /// The one that came first, until it is lifted.
    private(set) var first: UITouch?
    private var down: [(touch: UITouch, at: CGPoint)] = []

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        down += touches.map { ($0, $0.location(in: view)) }
        guard state == .possible, let one = down.first else { return }
        first = one.touch
        state = .began
        onDown(one.at)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
        let fingers = down.map { SignatureFinger(was: $0.at, now: $0.touch.location(in: view)) }
        for (i, finger) in fingers.enumerated() { down[i].at = finger.now }
        state = .changed
        onMove(fingers, event)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) { lift(touches, .ended) }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) { lift(touches, .cancelled) }

    private func lift(_ touches: Set<UITouch>, _ how: UIGestureRecognizer.State) {
        down.removeAll { touches.contains($0.touch) }
        if let one = first, touches.contains(one) { first = nil }
        guard down.isEmpty else { return }
        onUp(how == .cancelled)
        state = how
    }

    /// Also when it is switched off in the middle of a stroke: no finger is lifted then as far as it knows.
    override func reset() {
        let wasDown = !down.isEmpty
        (first, down) = (nil, [])
        if wasDown { DispatchQueue.main.async { self.onUp(true) } }
    }
}

/// SignatureTouches for a SwiftUI view, in the points of its frame.
struct SignatureTouchPad: UIViewRepresentable {
    var onDown: (CGPoint) -> Void
    var onMove: ([SignatureFinger]) -> Void
    var onUp: (Bool) -> Void

    func makeCoordinator() -> SignatureTouches { SignatureTouches() }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.isMultipleTouchEnabled = true
        view.addGestureRecognizer(context.coordinator)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        let touches = context.coordinator
        touches.isEnabled = context.environment.isEnabled
        (touches.onDown, touches.onMove, touches.onUp) = (onDown, { fingers, _ in onMove(fingers) }, onUp)
    }
}

/**
 See-through paper to draw on with one finger. With [zooms], as over the [ink] of a photo, two fingers
 enlarge it, and lines become finer in it then.
 */
struct SignaturePaper: UIViewRepresentable {
    @Binding var pad: SignaturePad
    var colour: Argb
    /// Black on nothing, as large as the pad.
    var ink: CGImage?
    var zooms = false
    var erase: Bool
    /// How much thicker all lines are than the finger drew them.
    var weight: CGFloat = 1
    /// How thick a line gets, in points of the screen, for the finger's speed and how thick it was before.
    var thick: (CGFloat, CGFloat?) -> CGFloat
    /// A finger is down, or up again.
    var onDrawing: (Bool) -> Void = { _ in }

    func makeUIView(context: Context) -> SignaturePaperView { SignaturePaperView(self) }
    func updateUIView(_ view: SignaturePaperView, context: Context) { view.show(self, context.environment.isEnabled) }
}

final class SignaturePaperView: UIView {
    private var paper: SignaturePaper
    private var zoom = ZoomPlace(most: 8)
    private let touches = SignatureTouches()
    /// The one being drawn.
    private var line: SignatureLine?
    private var time: TimeInterval = 0
    private var isZooming = false
    /// The ink in its colour.
    private var picture: UIImage?

    init(_ paper: SignaturePaper) {
        self.paper = paper
        super.init(frame: .zero)
        backgroundColor = .clear
        isMultipleTouchEnabled = true
        contentMode = .redraw
        addGestureRecognizer(touches)
        touches.onDown = { [weak self] in self?.start($0) }
        touches.onMove = { [weak self] in self?.move($0, $1) }
        touches.onUp = { [weak self] _ in self?.end() }
        tint()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not from a storyboard") }

    func show(_ new: SignaturePaper, _ enabled: Bool) {
        let old = paper
        paper = new
        touches.isEnabled = enabled
        if old.ink !== new.ink || old.colour != new.colour { tint() }
        place()
        setNeedsDisplay()
    }

    private func tint() { picture = paper.ink.map { Signature.tinted($0, paper.colour) } }

    override func layoutSubviews() {
        super.layoutSubviews()
        place()
    }

    private func place() {
        zoom.resize(bounds.size)
        zoom.hold(paper.pad.size == .zero ? bounds.size : paper.pad.size, margin: 0)
    }

    // MARK: - Drawing

    private func start(_ at: CGPoint) {
        paper.pad.fit(bounds.size)
        place()
        (isZooming, time) = (false, touches.first?.timestamp ?? 0)
        line = SignatureLine(dots: [dot(at, paper.thick(1, nil))], erase: paper.erase)
        paper.onDrawing(true)
        setNeedsDisplay()
    }

    private func move(_ fingers: [SignatureFinger], _ event: UIEvent) {
        if paper.zooms, fingers.count > 1 {
            // What the first finger drew on the way isn't meant.
            (isZooming, line) = (true, nil)
            let way = SignatureFinger.way(fingers), middle = CGPoint(x: (fingers[0].was.x + fingers[1].was.x) / 2, y: (fingers[0].was.y + fingers[1].was.y) / 2)
            zoom.by(way.zoom, around: middle, pan: CGPoint(x: way.move.width, y: way.move.height))
            return setNeedsDisplay()
        }
        guard !isZooming, let touch = touches.first, var line else { return }
        let known = line.dots.count
        for step in event.coalescedTouches(for: touch) ?? [touch] {
            let at = step.location(in: self), last = line.dots[line.dots.count - 1], from = zoom.toScreen(CGPoint(x: last.x, y: last.y))
            guard at != from else { continue }
            let speed = at.far(from) / max(1, CGFloat(step.timestamp - time) * 1000)
            line.dots.append(dot(at, paper.thick(speed, last.width * zoom.scale)))
            time = step.timestamp
        }
        self.line = line
        redraw(line.dots[max(0, known - 3)...])
    }

    private func end() {
        if let line { paper.pad.add(line) }
        line = nil
        // Two fingers that hardly moved apart: all of it again.
        if zoom.level < 1.03 { zoom.reset() }
        paper.onDrawing(false)
        setNeedsDisplay()
    }

    private func dot(_ at: CGPoint, _ width: CGFloat) -> SignatureDot {
        let p = zoom.toPicture(at)
        return SignatureDot(x: p.x, y: p.y, width: width / zoom.scale)
    }

    /// Only where the line goes on; the last steps before that change once more, as corners are made round.
    private func redraw(_ dots: ArraySlice<SignatureDot>) {
        let far = (dots.map(\.width).max() ?? 0) * max(1, paper.weight) * zoom.scale + 2
        for (a, b) in zip(dots, dots.dropFirst()) {
            let from = zoom.toScreen(CGPoint(x: a.x, y: a.y)), to = zoom.toScreen(CGPoint(x: b.x, y: b.y))
            setNeedsDisplay(CGRect(x: min(from.x, to.x), y: min(from.y, to.y), width: abs(from.x - to.x), height: abs(from.y - to.y)).insetBy(dx: -far, dy: -far))
        }
    }

    override func draw(_ rect: CGRect) {
        guard let c = UIGraphicsGetCurrentContext() else { return }
        let from = zoom.toPicture(rect.origin), scale = zoom.scale
        c.translateBy(x: zoom.corner.x, y: zoom.corner.y)
        c.scaleBy(x: scale, y: scale)
        picture?.draw(in: CGRect(origin: .zero, size: paper.pad.size))
        SignatureLine.draw(paper.pad.lines + (line.map { [$0] } ?? []), in: c, paper.colour.ui, weight: paper.weight, only: CGRect(origin: from, size: CGSize(width: rect.width / scale, height: rect.height / scale)))
    }
}
