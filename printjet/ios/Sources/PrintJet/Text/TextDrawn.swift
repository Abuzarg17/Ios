import Foundation

/// What a page draws. Its list of pictures and fonts doesn't tell: many programs give all pages of a PDF the same one.
struct TextDrawn {
    /// What stands behind a name in such a list.
    enum One {
        case picture(dots: Double)
        case font(String)
        /// A drawing with a list of its own.
        case drawing(Data, List)
    }

    /// [kind]: "XObject" or "Font".
    typealias List = (_ kind: String, _ name: String) -> One?

    /// How many dots its pictures have, all together: a scan can be cut into strips.
    private(set) var dots = 0.0
    /// The names of the fonts it writes with.
    private(set) var fonts: Set<String> = []
    /// So much is looked at, in bytes: a map can have more, and one drawing can draw others over and over.
    private var left = 8 << 20
    private static let deepest = 8

    init(_ content: Data, _ list: List) { read(content, list, 0) }

    private mutating func read(_ content: Data, _ list: List, _ depth: Int) {
        left -= content.count + 1000
        guard left > 0 else { return }
        var r = PdfReader(content), name: String?
        while true {
            guard let item = r.next() else {
                guard r.at < r.end else { return }
                // A bracket that nothing opened.
                r.at += 1
                continue
            }
            guard case .word(let what) = item else {
                name = item.name ?? name
                continue
            }
            if what == "ID" { r.skipPicture() }
            if what == "Tf", let name, case .font(let font)? = list("Font", name) { fonts.insert(font) }
            if what == "Do", let name {
                switch list("XObject", name) {
                case .picture(let more)?: dots += more
                case .drawing(let inner, let own)? where depth < Self.deepest: read(inner, own, depth + 1)
                default: break
                }
            }
            name = nil
        }
    }
}
