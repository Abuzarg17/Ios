import SwiftUI
import UIKit

/// A ZoomPlace that a screen shows, and changes.
@MainActor
final class Zoom: ObservableObject {
    @Published fileprivate(set) var place: ZoomPlace
    private var change: Task<Void, Never>?

    init(most: CGFloat = 5) { place = ZoomPlace(most: most) }

    /// 1: the whole picture is in its frame.
    var level: CGFloat { place.level }
    /// Points of the screen for one unit of the picture.
    var scale: CGFloat { place.scale }
    func toScreen(_ p: CGPoint) -> CGPoint { place.toScreen(p) }
    func toPicture(_ p: CGPoint) -> CGPoint { place.toPicture(p) }

    /// The whole picture again, at once: another one is shown.
    func reset() {
        change?.cancel()
        place.reset()
    }

    /// Moves the picture no further than it takes to see [box] of it, or its left upper part.
    func show(_ box: CGRect) {
        let from = toScreen(box.origin), to = toScreen(CGPoint(x: box.maxX, y: box.maxY)), frame = place.frame
        func way(_ low: CGFloat, _ high: CGFloat, _ room: CGFloat) -> CGFloat { max(min(0, room - high), -low) }
        by(1, around: .zero, pan: CGPoint(x: way(from.x, to.x, frame.width), y: way(from.y, to.y, frame.height)))
    }

    func by(_ factor: CGFloat, around center: CGPoint, pan: CGPoint = .zero) {
        change?.cancel()
        place.by(factor, around: center, pan: pan)
    }

    /// A double tap: the place itself changes step by step, so that all that is drawn on the picture goes with it.
    fileprivate func toggle(at center: CGPoint) {
        let from = place
        var end = place
        if level > 1 { end.reset() } else { end.by(2.5, around: center) }
        change?.cancel()
        if UIAccessibility.isReduceMotionEnabled { return place = end }
        change = Task { [weak self] in
            let start = ContinuousClock.now
            while !Task.isCancelled {
                let t = min(1, start.duration(to: .now) / .milliseconds(220))
                // It may have been turned meanwhile, or be gone.
                guard let self, place.frame == from.frame, place.picture == from.picture else { return }
                place = t < 1 ? from.towards(end, 1 - pow(1 - t, 3)) : end
                if t >= 1 { return }
                try? await Task.sleep(for: .milliseconds(8))
            }
        }
    }
}

/// One finger that takes hold of something on the picture. All places are in the frame's points; Zoom.toPicture gives the picture's own.
struct ZoomGrip {
    /// Whether there is something to hold here. Asked once, with the place where the finger came down.
    var takes: (CGPoint) -> Bool
    /// Where the finger is now, and how far it has come since it came down.
    var moves: (CGPoint, CGSize) -> Void
    /// The finger is up.
    var ends: () -> Void = {}
}

/**
 A picture or a page, fitted into its place; two fingers enlarge it, and one moves it while [canMove].
 A double tap enlarges it, or fits it again. [size] is its size in its own coordinates (its pixels if
 left out), in which [onTap] and [onLongPress] tell where it was touched; [onTapBeside] is for the empty
 place around it. [over] draws on top, in the frame's points: Zoom.toScreen gives the places. It lets
 fingers through; for what shall be touched itself, set [touchable]. [grip] is for things to drag.
 [margin] leaves room to hold what is at the picture's edge. In a pager, [canMove] is
 `zoom.level > 1`: then the pager gets the swipes at rest. Without [doubleTaps] each of two quick
 taps counts by itself, and at once.
 */
struct ZoomPicture<Over: View>: View {
    var picture: UIImage
    var label: String
    @ObservedObject var zoom: Zoom
    var size: CGSize?
    var canMove = true
    var margin: CGFloat = 0
    var grip: ZoomGrip?
    var onTap: ((CGPoint) -> Void)?
    var onLongPress: ((CGPoint) -> Void)?
    var onTapBeside: (() -> Void)?
    var touchable = false
    var doubleTaps = true
    @ViewBuilder var over: Over

    private var own: CGSize { size ?? CGSize(width: picture.size.width * picture.scale, height: picture.size.height * picture.scale) }

    var body: some View {
        GeometryReader { frame in
            let box = zoom.place.box
            ZStack(alignment: .topLeading) {
                Color.clear
                if zoom.place.frame != .zero {
                    Image(uiImage: picture).resizable().interpolation(.high)
                        .frame(width: box.width, height: box.height)
                        .position(x: box.midX, y: box.midY)
                        .accessibilityLabel(label)
                }
                TouchPad(zoom: zoom, canMove: canMove, doubleTaps: doubleTaps, grip: grip, onTap: tap, onLongPress: onLongPress.map { say in { p in if zoom.place.isOnPicture(p) { say(zoom.toPicture(p)) } } })
                over.allowsHitTesting(touchable)
            }
            .onChange(of: frame.size, initial: true) { zoom.place.resize(frame.size) }
            .onChange(of: own, initial: true) { zoom.place.hold(own, margin: margin) }
            .onChange(of: margin) { zoom.place.hold(own, margin: margin) }
        }
        .clipped()
    }

    private func tap(_ p: CGPoint) { if zoom.place.isOnPicture(p) { onTap?(zoom.toPicture(p)) } else { onTapBeside?() } }
}

extension ZoomPicture where Over == EmptyView {
    init(picture: UIImage, label: String, zoom: Zoom, size: CGSize? = nil, canMove: Bool = true, margin: CGFloat = 0, onTap: ((CGPoint) -> Void)? = nil) {
        self.init(picture: picture, label: label, zoom: zoom, size: size, canMove: canMove, margin: margin, onTap: onTap) { EmptyView() }
    }
}

/// The fingers on a ZoomPicture. SwiftUI's own gestures don't tell one finger from two, so UIKit's are used.
private struct TouchPad: UIViewRepresentable {
    var zoom: Zoom
    var canMove: Bool
    var doubleTaps: Bool
    var grip: ZoomGrip?
    var onTap: (CGPoint) -> Void
    var onLongPress: ((CGPoint) -> Void)?

    func makeCoordinator() -> Fingers { Fingers(self) }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .clear
        view.isMultipleTouchEnabled = true
        context.coordinator.listen(on: view)
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        context.coordinator.pad = self
        context.coordinator.press.isEnabled = onLongPress != nil
        context.coordinator.double.isEnabled = doubleTaps
    }

    @MainActor
    final class Fingers: NSObject, UIGestureRecognizerDelegate {
        var pad: TouchPad
        lazy var press = UILongPressGestureRecognizer(target: self, action: #selector(pressed))
        lazy var double = UITapGestureRecognizer(target: self, action: #selector(doubleTapped))
        private lazy var pinch = UIPinchGestureRecognizer(target: self, action: #selector(pinched))
        private lazy var two = UIPanGestureRecognizer(target: self, action: #selector(moved))
        private lazy var one = UIPanGestureRecognizer(target: self, action: #selector(dragged))
        /// The finger holds something on the picture, not the picture.
        private var holds: ZoomGrip?

        init(_ pad: TouchPad) { self.pad = pad }

        func listen(on view: UIView) {
            double.numberOfTapsRequired = 2
            let tap = UITapGestureRecognizer(target: self, action: #selector(tapped))
            tap.require(toFail: double)
            two.minimumNumberOfTouches = 2
            one.maximumNumberOfTouches = 1
            for g in [double, tap, press, pinch, two, one] {
                g.delegate = self
                view.addGestureRecognizer(g)
            }
        }

        func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
            guard g === one, let view = g.view else { return true }
            let now = one.location(in: view), way = one.translation(in: view)
            holds = pad.grip.flatMap { $0.takes(now.from(way)) ? $0 : nil }
            // Whatever is around the picture, such as a pager, gets the finger otherwise.
            return holds != nil || pad.canMove
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            [pinch, two].contains(g) && [pinch, two].contains(other)
        }

        @objc private func tapped(_ g: UITapGestureRecognizer) { pad.onTap(g.location(in: g.view)) }

        @objc private func doubleTapped(_ g: UITapGestureRecognizer) { pad.zoom.toggle(at: g.location(in: g.view)) }

        @objc private func pressed(_ g: UILongPressGestureRecognizer) { if g.state == .began { pad.onLongPress?(g.location(in: g.view)) } }

        @objc private func pinched(_ g: UIPinchGestureRecognizer) {
            // With one finger left, its place is not the middle of two any more.
            if g.numberOfTouches > 1 { pad.zoom.by(g.scale, around: g.location(in: g.view)) }
            g.scale = 1
            // Two fingers that hardly moved apart: the picture is fitted again, not enlarged by a trace.
            if g.state == .ended || g.state == .cancelled, pad.zoom.level < 1.03 { pad.zoom.reset() }
        }

        @objc private func moved(_ g: UIPanGestureRecognizer) {
            pad.zoom.by(1, around: .zero, pan: g.translation(in: g.view))
            g.setTranslation(.zero, in: g.view)
        }

        @objc private func dragged(_ g: UIPanGestureRecognizer) {
            guard holds != nil else { return moved(g) }
            switch g.state {
            case .began, .changed:
                let way = g.translation(in: g.view)
                // The picture's own one: what it does may have changed with the screen since.
                pad.grip?.moves(g.location(in: g.view), CGSize(width: way.x, height: way.y))
            default:
                holds = nil
                pad.grip?.ends()
            }
        }
    }
}
