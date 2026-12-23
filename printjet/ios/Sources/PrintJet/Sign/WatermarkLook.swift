import Foundation

/// Text repeated over the page, slanted. Sizes are in points; [pages] nil means every page.
struct WatermarkLook: Equatable {
    var text = ""
    /// PageFont's raw name.
    var face = "SANS"
    var color = Argb(0xFF5F_6368)
    var size = 48.0
    var opacity = 0.25
    var spacing = 40.0
    var pages: Set<Int>?

    /// Clockwise, in degrees.
    static let angle = 45.0
    /// What the tool offers. With a spacing below 0, `places` would never end.
    static let sizes = 12.0...144, opacities = 0.05...1.0, spacings = 5.0...200
    static let longest = 80
    /// About how often it stands in the square around a page.
    static let most = 5000
    /// What PrintJet for Android can read too; its plain ones are bold there.
    static let faces = ["SANS", "SERIF", "MONO", "GREAT_VIBES", "DANCING", "SACRAMENTO", "CAVEAT"]

    /// The text as it is drawn.
    var words: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    func isOn(_ page: Int) -> Bool { !words.isEmpty && pages?.contains(page) != false }

    /// Puts it on [page] of [count] or takes it off.
    mutating func turn(_ page: Int, of count: Int) {
        var now = pages ?? Set(0..<count)
        if now.remove(page) == nil { now.insert(page) }
        pages = now.count == count ? nil : now
    }

    /**
     The middles of the repeated text on a page of [width] by [height] points, as shown, from its left upper
     corner; the text itself is as large as [word]. Rows over a square as wide as the page's diagonal, every
     other one half a step to the side.
     */
    func places(_ width: Double, _ height: Double, word: PdfSize) -> [(x: Double, y: Double)] {
        let side = hypot(width, height)
        var across = word.width + 2 * spacing, down = word.height + spacing
        // A small text on a very large page would be drawn a million times.
        let more = side / across * side / down / Double(Self.most)
        if more > 1 { (across, down) = (across * more.squareRoot(), down * more.squareRoot()) }
        let turn = Self.angle * .pi / 180, reach = hypot(word.width, word.height) / 2
        var out: [(x: Double, y: Double)] = []
        for (row, top) in stride(from: 0, to: side, by: down).enumerated() {
            for left in stride(from: row % 2 == 0 ? 0 : -across / 2, to: side, by: across) {
                let dx = left + word.width / 2 - side / 2, dy = top + word.height / 2 - side / 2
                let x = width / 2 + dx * cos(turn) - dy * sin(turn), y = height / 2 + dx * sin(turn) + dy * cos(turn)
                if x > -reach, x < width + reach, y > -reach, y < height + reach { out.append((x, y)) }
            }
        }
        return out
    }

    // MARK: - The note

    /// How it is set up, for the note in the PDF: pages added later can get the same one. PrintJet for Android writes and reads it too.
    var note: String {
        let all: [String: Any] = ["text": text, "face": face, "color": color.stored, "size": size, "opacity": opacity, "spacing": spacing, "all": pages == nil]
        return (try? JSONSerialization.data(withJSONObject: all, options: .sortedKeys)).map { String(decoding: $0, as: UTF8.self) } ?? "{}"
    }

    /// What the next watermark begins with: how this one looks, but not what it says.
    var habit: String {
        var new = self
        (new.text, new.pages) = ("", nil)
        return new.note
    }

    init() {}

    /// A note comes from a PDF, which may hold anything: within what the tool itself offers. One for some pages only has an empty set of them.
    init?(note: String) {
        guard let all = (try? JSONSerialization.jsonObject(with: Data(note.utf8))) as? [String: Any], let text = all["text"] as? String,
              let face = all["face"] as? String, Self.faces.contains(face), let color = all["color"] as? Int,
              let size = all["size"] as? Double, let opacity = all["opacity"] as? Double, let spacing = all["spacing"] as? Double, let everywhere = all["all"] as? Bool else { return nil }
        func within(_ v: Double, _ range: ClosedRange<Double>) -> Double { min(range.upperBound, max(range.lowerBound, v)) }
        (self.text, self.face, self.color) = (text, face, Argb(stored: color))
        (self.size, self.opacity, self.spacing) = (within(size, Self.sizes), within(opacity, Self.opacities), within(spacing, Self.spacings))
        pages = everywhere ? nil : []
    }
}
