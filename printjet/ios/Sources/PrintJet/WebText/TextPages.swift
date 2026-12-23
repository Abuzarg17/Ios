import UIKit

/**
 Plain text laid out on pages of the chosen paper, as a PDF for the print screen.

 TextKit fills one text container per page until the text runs out, so lines are never cut in
 half and long words wrap. The same as the Android app's shared-text pages (11 pt there, 56 pt
 margins), with the size and margins chosen in the Text screen.
 */
enum TextPages {

    enum Margins: String, CaseIterable, Identifiable {
        case narrow, normal, wide

        var id: String { rawValue }

        var label: String {
            switch self {
            case .narrow: "Narrow"
            case .normal: "Normal"
            case .wide: "Wide"
            }
        }

        /// 0.5, about 0.78 (Android's 56 pt) and 1 inch.
        var points: CGFloat {
            switch self {
            case .narrow: 36
            case .normal: 56
            case .wide: 72
            }
        }
    }

    static let fontSizes: ClosedRange<Int> = 8...28
    static let defaultFontSize = 12
    /// Stops a runaway layout; about a novel at the smallest size.
    private static let maxPages = 2000

    /// [text] as pages of [paper] points. Safe to call off the main thread.
    static func pdf(_ text: String, fontSize: CGFloat, margins: CGFloat, paper: CGSize) -> Data {
        let inset = min(margins, paper.width / 5, paper.height / 5)
        let bounds = CGRect(origin: .zero, size: paper)
        let box = CGSize(width: max(36, paper.width - 2 * inset), height: max(36, paper.height - 2 * inset))

        let paragraph = NSMutableParagraphStyle()
        paragraph.lineHeightMultiple = 1.2
        paragraph.lineBreakMode = .byWordWrapping
        let storage = NSTextStorage(string: text.replacingOccurrences(of: "\r\n", with: "\n"), attributes: [
            .font: UIFont.systemFont(ofSize: fontSize),
            .foregroundColor: UIColor.black,
            .paragraphStyle: paragraph,
        ])
        let layout = NSLayoutManager()
        storage.addLayoutManager(layout)

        // One container per page, added until every glyph has a place.
        var containers: [NSTextContainer] = []
        repeat {
            let container = NSTextContainer(size: box)
            container.lineFragmentPadding = 0
            layout.addTextContainer(container)
            containers.append(container)
            let range = layout.glyphRange(for: container)
            if NSMaxRange(range) >= layout.numberOfGlyphs || (range.length == 0 && containers.count > 1) { break }
        } while containers.count < maxPages

        return UIGraphicsPDFRenderer(bounds: bounds).pdfData { ctx in
            for container in containers {
                ctx.beginPage()
                let range = layout.glyphRange(for: container)
                guard range.length > 0 else { continue }
                layout.drawBackground(forGlyphRange: range, at: CGPoint(x: inset, y: inset))
                layout.drawGlyphs(forGlyphRange: range, at: CGPoint(x: inset, y: inset))
            }
        }
    }

    /// The job's name: the first line, shortened, as Android does.
    static func title(for text: String) -> String {
        let first = text.trimmingCharacters(in: .whitespacesAndNewlines)
            .split(whereSeparator: \.isNewline).first.map(String.init)?
            .trimmingCharacters(in: .whitespaces) ?? ""
        guard !first.isEmpty else { return "Text" }
        return first.count > 40 ? String(first.prefix(40)).trimmingCharacters(in: .whitespaces) + "…" : first
    }
}
