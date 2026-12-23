import SwiftUI

/*
 Ink drawn the same way everywhere: the printer details screen, the "Check my printer" card and
 the Home Screen widget (compiled into the widget extension too, see xcodegen.yml). Each ink keeps
 the printer's own colour; very dark and very light inks get a hairline so black shows on a dark
 card and yellow on a white one, and every bar sits on a visible track.
 */
enum InkStyle {
    /// The hairline round inks that would fade into the card (InkSupply.needsOutline). It is
    /// 3.4:1 on the white card and 4.4:1 on the dark one, so it shows where the ink doesn't.
    static let outline = Color.primary.opacity(0.45)
    /// The empty part of a level bar.
    static let track = Color.primary.opacity(0.13)
}

extension Color {
    /// marker-colors' "#RRGGBB"; grey when there is none.
    init(inkHex hex: String?) {
        if let c = InkSupply.rgb(hex) {
            self.init(red: c.r, green: c.g, blue: c.b)
        } else {
            self.init(white: 0.55)
        }
    }
}

/// The ink's colour as a dot; a three-colour cartridge shows its three side by side.
struct InkDot: View {
    var colors: [String]
    var size: CGFloat = 10

    var body: some View {
        HStack(spacing: 3) {
            ForEach(Array((colors.isEmpty ? [""] : colors).enumerated()), id: \.offset) { _, hex in
                Circle()
                    .fill(Color(inkHex: hex))
                    .frame(width: size, height: size)
                    .overlay(Circle().strokeBorder(InkSupply.needsOutline(hex) ? InkStyle.outline : .clear, lineWidth: 1))
            }
        }
        .accessibilityHidden(true)
    }
}

/// A bar filled to [level] (0...100) in the ink's colours, over a track that shows what is used.
struct InkLevelBar: View {
    var level: Int
    var colors: [String]
    var height: CGFloat = 8

    private var fills: [String] { colors.isEmpty ? [""] : colors }
    private var outlined: Bool { fills.contains { InkSupply.needsOutline($0) } }

    var body: some View {
        GeometryReader { geo in
            let fraction = CGFloat(min(max(level, 0), 100)) / 100
            // A sliver stays a rounded end, not a dot thinner than the bar.
            let width = level > 0 ? max(geo.size.width * fraction, height) : 0
            ZStack(alignment: .leading) {
                Capsule().fill(InkStyle.track)
                if width > 0 {
                    HStack(spacing: 0) {
                        ForEach(Array(fills.enumerated()), id: \.offset) { _, hex in
                            Rectangle().fill(Color(inkHex: hex))
                        }
                    }
                    .frame(width: width)
                    .clipShape(Capsule())
                    .overlay(
                        Capsule().strokeBorder(outlined ? InkStyle.outline : .clear,
                                               lineWidth: height < 7 ? 0.75 : 1)
                    )
                }
            }
        }
        .frame(height: height)
    }
}

/// An ink the printer can't measure (RFC 3805's -1, -2, -3) where there is no room to say so in
/// words (the widget): its colour as a dot, then a dashed track, so it doesn't read as empty.
struct InkUnknownBar: View {
    var colors: [String]
    var height: CGFloat = 8

    var body: some View {
        HStack(spacing: 2) {
            InkDot(colors: colors, size: height)
            Capsule().strokeBorder(InkStyle.outline, style: StrokeStyle(lineWidth: 1, dash: [2, 2]))
        }
        .frame(height: height)
    }
}
