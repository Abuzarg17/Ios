import SwiftUI

/// A page with the signatures on it, and the fingers that place, move, turn and resize them.
struct SignatureStage: View {
    var picture: UIImage
    var page: Int
    /// In points.
    var size: CGSize
    @Binding var stamps: SignatureStamps
    @Binding var selected: Int?
    /// A signature was asked for here, in the page's points.
    var onPlace: (CGPoint) -> Void
    @State private var zoom = ZoomPlace()
    @State private var hand: SignatureHand?

    private var here: [SignatureStamp] { stamps.on(page) }
    private var chosen: SignatureStamp? { here.first { $0.id == selected } }

    var body: some View {
        GeometryReader { frame in
            ZStack(alignment: .topLeading) {
                Color.clear
                paper.frame(width: zoom.box.width, height: zoom.box.height).clipped().background(.white).shadow(color: .black.opacity(0.15), radius: 4, y: 1).position(x: zoom.box.midX, y: zoom.box.midY)
                if let chosen { grip(chosen) }
                SignatureTouchPad(onDown: { hand = SignatureHand($0, zoom, here, selected: selected) }, onMove: { hand?.move($0, &zoom, &stamps, selected: &selected) }, onUp: up)
            }
            .onChange(of: frame.size, initial: true) { zoom.resize(frame.size) }
            .onChange(of: size, initial: true) { zoom.hold(size, margin: Self.margin) }
        }
        .clipped()
        .accessibilityElement()
        .accessibilityLabel("Page \(page + 1), " + (here.count == 1 ? "1 signature" : "\(here.count) signatures"))
        .accessibilityValue(here.firstIndex { $0.id == selected }.map(told) ?? "")
        .accessibilityActions { actions }
        .sensoryFeedback(.selection, trigger: selected) { $1 != nil }
    }

    /// Room for the handle of a signature at the edge of the page.
    private static let margin: CGFloat = 10

    private var paper: some View {
        ZStack(alignment: .topLeading) {
            Image(uiImage: picture).resizable().interpolation(.high)
            ForEach(here) { s in
                let own = s.size(on: zoom.box.size)
                SignaturePicture(signature: s.signature, colour: s.color).frame(width: own.width, height: own.height).rotationEffect(.degrees(s.angle)).position(s.middle(on: zoom.box.size))
            }
        }
    }

    private func grip(_ s: SignatureStamp) -> some View {
        let corners = s.corners(on: size).map(zoom.toScreen)
        return ZStack {
            Path { p in
                p.addLines(corners)
                p.closeSubpath()
            }
            .stroke(Color.brand, lineWidth: 1.5)
            Circle().fill(Color.brand).overlay { Circle().fill(.white).padding(5) }.frame(width: 16, height: 16).position(corners[2])
        }
    }

    private func up(_ cancelled: Bool) {
        let place = hand?.up(zoom, &stamps, selected: &selected)
        hand = nil
        // Two fingers that hardly moved apart: the whole page again.
        if zoom.level < 1.03 { zoom.reset() }
        if let place, !cancelled { onPlace(place) }
    }

    // MARK: - For VoiceOver, which can't drag

    private func told(_ i: Int) -> String { "Signature \(i + 1) selected, \(here[i].whereabouts)" }

    @ViewBuilder
    private var actions: some View {
        Button("Place the signature in the middle") { onPlace(CGPoint(x: size.width / 2, y: size.height / 2)) }
        ForEach(Array(here.enumerated()), id: \.element.id) { i, s in Button("Select signature \(i + 1), \(s.whereabouts)") {
            selected = s.id
            UIAccessibility.post(notification: .announcement, argument: told(i))
        } }
        if let chosen {
            ForEach(Self.nudges, id: \.name) { n in
                Button(n.name) {
                    stamps.step()
                    stamps.change(chosen.id) {
                        $0.move(by: CGSize(width: n.x * size.width, height: n.y * size.height), on: size)
                        $0.resize(by: n.zoom, turn: n.turn)
                    }
                }
            }
        }
    }

    private static let nudges: [(name: String, x: CGFloat, y: CGFloat, zoom: CGFloat, turn: CGFloat)] = [
        ("Move up", 0, -0.05, 1, 0), ("Move down", 0, 0.05, 1, 0), ("Move left", -0.05, 0, 1, 0), ("Move right", 0.05, 0, 1, 0), ("Make it larger", 0, 0, 1.2, 0), ("Make it smaller", 0, 0, 1 / 1.2, 0),
        ("Turn it to the left", 0, 0, 1, -15), ("Turn it to the right", 0, 0, 1, 15),
    ]
}

/// Over the empty paper of a page that can't be drawn.
struct PageNotShown: View {
    var body: some View {
        Text("This page can't be shown.").font(.subheadline.weight(.medium)).foregroundStyle(.white)
            .padding(.horizontal, 14).padding(.vertical, 8)
            .background(.black.opacity(0.7), in: Capsule())
    }
}
