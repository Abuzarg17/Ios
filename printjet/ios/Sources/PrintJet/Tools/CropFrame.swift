import SwiftUI

/**
 A picture with a frame of four corners over it, to say what of it counts: a page in a photo, a card,
 an exercise. Corners, sides and the whole frame can be dragged; a magnifier shows what is under a
 corner while it moves, and two fingers enlarge the picture. [corners] are in the coordinates of [size]
 (the picture's pixels if left out). [onDone] is called when a drag ends: one step for Undo. What
 comes out is made with CGImage.straightened.
 */
struct CropFrame: View {
    var picture: UIImage
    @Binding var corners: Corners
    var label = "Picture with a frame"
    var size: CGSize?
    var onDone: () -> Void = {}
    @StateObject private var zoom = Zoom()
    /// What is held, and the frame as it was when it was taken: so the finger and the grip never drift apart.
    @State private var held: (grip: Corners.Grip, from: Corners)?

    private static let margin: CGFloat = 16, reach: CGFloat = 32, apart: CGFloat = 12, dot: CGFloat = 6, lens: CGFloat = 100

    private var own: CGSize { size ?? CGSize(width: picture.size.width * picture.scale, height: picture.size.height * picture.scale) }

    var body: some View {
        ZoomPicture(picture: picture, label: label, zoom: zoom, size: own, canMove: false, margin: Self.margin, grip: grip) {
            Canvas { c, frame in
                let line = path(zoom.toScreen)
                c.fill(line, with: .color(.brand.opacity(0.2)))
                c.stroke(line, with: .color(.brand), lineWidth: 1.5)
                for g in Corners.Grip.allCases {
                    let at = zoom.toScreen(corners.at(g))
                    var c = c
                    if g == held?.grip { c.opacity = 0.2 }
                    c.fill(circle(at, Self.dot + 1), with: .color(.brand))
                    c.fill(circle(at, Self.dot - 1), with: .color(.white))
                }
                if let held, held.grip.isCorner { magnify(c, frame, corners.at(held.grip)) }
            }
            .accessibilityHidden(true)
        }
        // VoiceOver can't drag: each side in or out by a twentieth of the picture.
        .accessibilityElement(children: .combine)
        .accessibilityActions {
            ForEach(Self.nudges, id: \.name) { n in
                Button("Cut more at the \(n.name)") { nudge(n.grip, n.x, n.y) }
                Button("Cut less at the \(n.name)") { nudge(n.grip, -n.x, -n.y) }
            }
        }
        .sensoryFeedback(.selection, trigger: held?.grip) { $1 != nil }
    }

    private var grip: ZoomGrip {
        ZoomGrip(takes: { finger in
            guard let grip = corners.grip(at: zoom.toPicture(finger), reach: Self.reach / zoom.scale) else { return false }
            held = (grip, corners)
            return true
        }, moves: { _, way in
            guard let held else { return }
            let by = CGSize(width: way.width / zoom.scale, height: way.height / zoom.scale)
            if let new = held.from.pulledFar(held.grip, by, in: own, apart: Self.apart / zoom.scale) { corners = new }
        }, ends: {
            held = nil
            onDone()
        })
    }

    private static let nudges: [(grip: Corners.Grip, name: String, x: CGFloat, y: CGFloat)] = [(.top, "top", 0, 1), (.bottom, "bottom", 0, -1), (.left, "left", 1, 0), (.right, "right", -1, 0)]

    private func nudge(_ grip: Corners.Grip, _ x: CGFloat, _ y: CGFloat) {
        corners = corners.pulled(grip, CGSize(width: x * own.width / 20, height: y * own.height / 20), in: own, apart: min(own.width, own.height) / 20)
        onDone()
    }

    private func path(_ place: (CGPoint) -> CGPoint) -> Path {
        Path { p in
            p.addLines(corners.all.map(place))
            p.closeSubpath()
        }
    }

    private func circle(_ at: CGPoint, _ radius: CGFloat) -> Path { Path(ellipseIn: CGRect(x: at.x - radius, y: at.y - radius, width: radius * 2, height: radius * 2)) }

    /// Right at the top, or left when the finger is there.
    private func magnify(_ c: GraphicsContext, _ frame: CGSize, _ under: CGPoint) {
        let finger = zoom.toScreen(under), radius = Self.lens / 2, edge = 12 + radius
        let at = CGPoint(x: finger.y < frame.height / 4 && finger.x > frame.width / 2 ? edge : frame.width - edge, y: edge)
        let scale = zoom.scale * 2, lens = circle(at, radius)
        func inLens(_ p: CGPoint) -> CGPoint { CGPoint(x: at.x + (p.x - under.x) * scale, y: at.y + (p.y - under.y) * scale) }
        c.fill(lens, with: .color(.black))
        var inside = c
        inside.clip(to: lens)
        inside.draw(Image(uiImage: picture), in: CGRect(origin: inLens(.zero), size: CGSize(width: own.width * scale, height: own.height * scale)))
        inside.stroke(path(inLens), with: .color(.brand), lineWidth: 1.5)
        inside.fill(circle(at, 2), with: .color(.brand))
        c.stroke(lens, with: .color(.brand), lineWidth: 2)
    }
}
