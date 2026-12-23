import SwiftUI

extension Argb {
    init(_ colour: UIColor) {
        var (r, g, b, a) = (CGFloat(0), CGFloat(0), CGFloat(0), CGFloat(0))
        colour.getRed(&r, green: &g, blue: &b, alpha: &a)
        self.init(red: r, green: g, blue: b, alpha: a)
    }

    var ui: UIColor { UIColor(red: red, green: green, blue: blue, alpha: alpha) }
    var color: Color { Color(uiColor: ui) }
}

/// The colours a tool offers, with their names for VoiceOver.
struct Palette {
    var colours: [(name: String, colour: Argb)]

    static let markUp = Palette(colours: [("Yellow", Argb(0xFFDD_F145)), ("Light blue", Argb(0xFF3D_F1FF)), ("Orange", Argb(0xFFFE_A741)), ("Blue", Argb(0xFF62_78FF))])
    static let hide = Palette(colours: [("White", .white), ("Black", .black)])
    static let text = Palette(colours: [("Black", .black), ("Dark blue", Argb(0xFF10_269A)), ("Red", Argb(0xFFCB_160D))])
    static let shape = Palette(colours: [("Light grey", Argb(0xFFDF_DFE4)), ("Blue", Argb(0xFF19_B4FF)), ("Black", .black), ("Green", Argb(0xFF88_E14C))])
    static let form = Palette(colours: [("Black", .black), ("Dark blue", Argb(0xFF10_269A)), ("Red", Argb(0xFFCB_160D)), ("Green", Argb(0xFF5E_9D33))])
}

/**
 A row of colours to choose from, and one the user mixes or takes from the screen, see-through too unless
 [solid]. The last mixed one stays in the row, by its [key]. With [none] there can also be no colour: nil.
 [mixed]: what is chosen has several.
 */
struct ColourLine: View {
    var label: String
    var palette: Palette
    @Binding var colour: Argb?
    var key: String
    var solid = false
    var none = false
    var mixed = false
    @State private var own: Argb?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.subheadline)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 0) {
                    if none {
                        Button { colour = nil } label: {
                            Image(systemName: "nosign").font(.system(size: 26)).foregroundStyle(colour == nil && !mixed ? Color.brand : .secondary).frame(width: 44, height: 44)
                        }
                        .accessibilityLabel("No colour").accessibilityAddTraits(colour == nil && !mixed ? .isSelected : [])
                    }
                    ForEach(palette.colours, id: \.colour) { swatch($0.name, $0.colour) }
                    if let own, !offered(own) { swatch("Own colour", own) }
                    // One that something on the page has already.
                    if let colour, colour != own, !offered(colour) { swatch("Present colour", colour) }
                    ColorPicker("Mix a colour", selection: Binding { (colour ?? own ?? palette.colours[0].colour).color } set: { mix(Argb(UIColor($0))) }, supportsOpacity: !solid)
                        .labelsHidden().frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(label)
        .task(id: key) { own = (UserDefaults.standard.object(forKey: saved) as? Int).map { Argb(stored: $0) } }
    }

    private var saved: String { "own colour \(key)" }

    private func offered(_ c: Argb) -> Bool { palette.colours.contains { $0.colour == c } }

    private func mix(_ c: Argb) {
        let c = solid ? c.opacity(1) : c
        colour = c
        guard !offered(c) else { return }
        own = c
        UserDefaults.standard.set(c.stored, forKey: saved)
    }

    private func swatch(_ name: String, _ c: Argb) -> some View {
        Button { colour = c } label: {
            ZStack {
                Circle().fill(.white)
                Circle().fill(c.color)
                Circle().strokeBorder(Color(uiColor: .separator), lineWidth: 1)
                if c == colour && !mixed { Image(systemName: "checkmark").font(.footnote.weight(.bold)).foregroundStyle(c.isLight ? Color.black : .white) }
            }
            .frame(width: 30, height: 30).frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityLabel(name).accessibilityAddTraits(c == colour && !mixed ? .isSelected : [])
    }
}
