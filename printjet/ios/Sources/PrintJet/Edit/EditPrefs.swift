import Foundation

/// What Mark up and Hide draw with. [size] is in points on a page as wide as A4; [opacity] is 0 to 1.
struct EditBrush: Codable, Hashable {
    var colour: Argb
    var size: CGFloat = 20
    var opacity: CGFloat = 1
}

/// The options each tool was last used with.
struct EditPrefs: Codable, Hashable {
    private(set) var text = EditWords()
    private var date = EditWords()
    private var filled = EditShape(kind: .rectangle, fill: Argb(0xFFDF_DFE4))
    private var line = EditShape(kind: .line, edge: .black)
    /// The colour of dots, checks and crosses.
    private(set) var mark = Argb.black
    var pen = EditBrush(colour: Argb(0xFFDD_F145), opacity: 0.3)
    var cover = EditBrush(colour: .white)
    /// How large the rubber was last.
    var rubber: CGFloat?
    /// The user has drawn once, and knows that two fingers move the page.
    var drawn = false

    /// Today's date, as the last one was written.
    var today: EditWords { date.on(EditDateStyle.today, date.style) }

    /// Every new one keeps its proportions.
    func shape(_ kind: EditShapeKind) -> EditShape {
        var new = kind.isFilled ? filled : line
        (new.kind, new.ratio) = (kind, true)
        return new
    }

    /// The next object of this kind starts with these options. A text's words and background are new each time.
    mutating func remember(_ look: EditLook) {
        switch look {
        case .words(let w):
            let plain = EditWords(letters: w.letters, align: w.align, style: w.style)
            if w.day == nil { text = plain } else { date = plain }
        case .shape(let s): if s.kind.isFilled { filled = s } else { line = s }
        case .mark(let m): mark = m.colour
        default: break
        }
    }

    private static let key = "edit options"

    static func load(_ from: UserDefaults = .standard) -> EditPrefs { from.data(forKey: key).flatMap { try? JSONDecoder().decode(EditPrefs.self, from: $0) } ?? EditPrefs() }
    func save(_ to: UserDefaults = .standard) { if let data = try? JSONEncoder().encode(self) { to.set(data, forKey: Self.key) } }
}
