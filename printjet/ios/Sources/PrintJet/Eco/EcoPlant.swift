import SwiftUI

/// The plant of a level, growing in a disc.
struct EcoPlant: View {
    var level: EcoLevel
    /// For a picture with colours of its own; otherwise as the iPhone is.
    var dark: Bool?
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        Canvas { context, size in
            var pen = EcoPen(context: context, dark: dark ?? (scheme == .dark))
            pen.context.scaleBy(x: size.width / 100, y: size.width / 100)
            pen.context.clip(to: Path(ellipseIn: CGRect(x: 0, y: 0, width: 100, height: 100)))
            pen.draw(level)
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }
}

/// Draws in a square of 100 by 100.
private struct EcoPen {
    var context: GraphicsContext
    let sky: Color, soil: Color, wood: Color, leafy: Color, shade: Color
    private let ground: CGFloat = 76

    init(context: GraphicsContext, dark: Bool) {
        self.context = context
        func colour(_ light: Int, _ night: Int) -> Color {
            let c = dark ? night : light
            return Color(red: Double(c >> 16 & 255) / 255, green: Double(c >> 8 & 255) / 255, blue: Double(c & 255) / 255)
        }
        sky = colour(0xE3F3E6, 0x1B2A20)
        soil = colour(0xB9977A, 0x5B4636)
        wood = colour(0x7A573D, 0xA98467)
        leafy = colour(0x2E9150, 0x7DD99A)
        shade = colour(0x1B7F3B, 0x4FAE70)
    }

    private func fill(_ path: Path, _ colour: Color) { context.fill(path, with: .color(colour)) }

    /// A leaf from its stalk at [x], [y], [long] long, pointing [degrees] from straight up.
    private func leaf(_ x: CGFloat, _ y: CGFloat, _ long: CGFloat, _ degrees: Double, dark: Bool = false) {
        var own = context
        own.translateBy(x: x, y: y)
        own.rotate(by: .degrees(degrees))
        var path = Path()
        path.move(to: .zero)
        path.addQuadCurve(to: CGPoint(x: 0, y: -long), control: CGPoint(x: -long * 0.45, y: -long * 0.5))
        path.addQuadCurve(to: .zero, control: CGPoint(x: long * 0.45, y: -long * 0.5))
        own.fill(path, with: .color(dark ? shade : leafy))
    }

    private func stem(_ width: CGFloat, _ from: (CGFloat, CGFloat), _ bend: (CGFloat, CGFloat), _ to: (CGFloat, CGFloat), green: Bool = false) {
        var path = Path()
        path.move(to: CGPoint(x: from.0, y: from.1))
        path.addQuadCurve(to: CGPoint(x: to.0, y: to.1), control: CGPoint(x: bend.0, y: bend.1))
        context.stroke(path, with: .color(green ? shade : wood), style: StrokeStyle(lineWidth: width, lineCap: .round))
    }

    private func crown(_ balls: [(CGFloat, CGFloat, CGFloat)]) {
        for (i, ball) in balls.enumerated() {
            fill(Path(ellipseIn: CGRect(x: ball.0 - ball.2, y: ball.1 - ball.2, width: 2 * ball.2, height: 2 * ball.2)), i % 2 == 0 ? shade : leafy)
        }
    }

    private func trunk(_ half: CGFloat, _ top: CGFloat) {
        var path = Path()
        path.move(to: CGPoint(x: 50 - half * 1.5, y: ground + 1))
        path.addQuadCurve(to: CGPoint(x: 50 - half * 0.8, y: top), control: CGPoint(x: 50 - half, y: ground - 6))
        path.addLine(to: CGPoint(x: 50 + half * 0.8, y: top))
        path.addQuadCurve(to: CGPoint(x: 50 + half * 1.5, y: ground + 1), control: CGPoint(x: 50 + half, y: ground - 6))
        path.closeSubpath()
        fill(path, wood)
    }

    private func roots(_ long: CGFloat) {
        let sides: [CGFloat] = [-1, -0.45, 0.45, 1]
        for s in sides {
            let deep: CGFloat = 1.05 - abs(s) * 0.6
            stem(2.6, (50 + s * 5, ground), (50 + s * long * 0.5, ground + 3), (50 + s * long, ground + long * deep))
        }
    }

    func draw(_ level: EcoLevel) {
        fill(Path(CGRect(x: 0, y: 0, width: 100, height: 100)), sky)
        fill(Path(CGRect(x: 0, y: ground, width: 100, height: 100 - ground)), soil)
        switch level {
        case .seed:
            fill(Path(ellipseIn: CGRect(x: 41, y: 77, width: 18, height: 11)), wood)
            stem(2.4, (50, 78), (49, 70), (50, 62), green: true)
            leaf(50, 63, 11, -40)
            leaf(50, 63, 11, 40, dark: true)
        case .firstLeaves:
            stem(2.8, (50, ground), (48, 60), (50, 46), green: true)
            leaf(50, 47, 24, -48)
            leaf(50, 47, 24, 48, dark: true)
        case .seedling:
            stem(3, (50, ground), (47, 50), (51, 26))
            leaf(49, 60, 20, -62)
            leaf(49, 53, 20, 62, dark: true)
            leaf(49, 44, 18, -55, dark: true)
            leaf(50, 36, 18, 55)
            leaf(51, 28, 16, 0)
        case .sapling:
            stem(4, (50, ground), (47, 50), (50, 24))
            stem(3, (49, 60), (40, 52), (27, 48))
            stem(3, (49, 50), (60, 44), (73, 41))
            let leaves: [(CGFloat, CGFloat, Double)] = [(27, 48, -80), (33, 50, -20), (36, 51, -150), (73, 41, 80), (66, 43, 20), (63, 44, 150), (50, 25, 0), (49, 32, -55), (49, 36, 55)]
            for one in leaves { leaf(one.0, one.1, 15, one.2, dark: one.2 > 0) }
        case .youngTree:
            trunk(2.6, 46)
            crown([(50, 38, 15), (42, 44, 10), (58, 44, 10), (50, 32, 10)])
        case .trunk:
            trunk(5, 44)
            crown([(50, 34, 18), (37, 42, 13), (63, 42, 13), (48, 29, 12)])
        case .roots:
            roots(24)
            trunk(5.5, 42)
            crown([(50, 32, 19), (34, 41, 14), (66, 41, 14), (47, 27, 13)])
        case .tree:
            roots(30)
            trunk(7, 44)
            crown([(50, 30, 21), (29, 41, 16), (71, 41, 16), (40, 27, 14), (50, 45, 15), (61, 26, 14)])
        }
    }
}

/// A picture to show others: how many pages, and what they have grown into. The same on every iPhone, whatever its text size.
struct EcoCertificate: View {
    static let size = CGSize(width: 1080, height: 1350)
    var pages: Int
    var level: EcoLevel
    var dark: Bool
    var day = Date()

    private func grey(_ light: Double, _ night: Double) -> Color { Color(white: dark ? night : light) }

    var body: some View {
        let ink = grey(0.11, 0.89), quiet = grey(0.36, 0.78), green = dark ? Color(red: 0.49, green: 0.85, blue: 0.6) : Color(red: 0.11, green: 0.5, blue: 0.23)
        VStack(spacing: 0) {
            Text("Paper left unused").font(.system(size: 60, weight: .bold)).foregroundStyle(ink)
            EcoPlant(level: level, dark: dark).frame(width: 480, height: 480).padding(.top, 46).padding(.bottom, 30)
            Text(level.title).font(.system(size: 48, weight: .bold)).foregroundStyle(green)
            Text(EcoWords.number(pages)).font(.system(size: 150, weight: .bold)).foregroundStyle(ink).lineLimit(1).minimumScaleFactor(0.4).padding(.top, 14)
            Text(EcoWords.saved(pages)).font(.system(size: 46)).foregroundStyle(ink)
            Text("That is about \(EcoWords.wood(pages)) of wood.").font(.system(size: 38)).foregroundStyle(quiet).padding(.top, 14)
            Spacer(minLength: 0)
            Text("PrintJet · " + day.formatted(.dateTime.day().month(.wide).year().locale(Locale(identifier: "en_GB")))).font(.system(size: 34)).foregroundStyle(quiet)
        }
        .multilineTextAlignment(.center)
        .padding(.horizontal, 90)
        .padding(.top, 96)
        .padding(.bottom, 88)
        .frame(width: Self.size.width, height: Self.size.height)
        .background(dark ? Color(red: 0.07, green: 0.075, blue: 0.095) : Color.white)
        .overlay { RoundedRectangle(cornerRadius: 36, style: .continuous).strokeBorder(green, lineWidth: 4).padding(40) }
        .environment(\.colorScheme, dark ? .dark : .light)
        .environment(\.dynamicTypeSize, .large)
    }

    /// Nil if there isn't enough memory.
    @MainActor
    func picture() -> UIImage? {
        let renderer = ImageRenderer(content: self)
        renderer.scale = 1
        renderer.isOpaque = true
        return renderer.uiImage
    }

    /// The picture as a file of its own. What was shared before stays: another app may not have read it yet.
    static func file(_ picture: UIImage) throws -> URL {
        let to = ToolFolder.new().appendingPathComponent("Paper left unused.png")
        guard let png = picture.pngData() else { throw LibraryError("The picture couldn't be made. Close other apps, then try again.") }
        do { try png.write(to: to) } catch { throw LibraryError("The picture couldn't be saved. The iPhone may be full.") }
        return to
    }
}
