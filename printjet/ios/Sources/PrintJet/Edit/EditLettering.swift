import UIKit

/// Text as it is measured and drawn: the same lines on the screen and in the PDF, where it stays text. From any thread.
enum EditLettering {
    /// Wider than any page.
    private static let endless: CGFloat = 100_000

    static let ruler = EditRuler(box: box, wide: wide, shows: { EditArt.raster($0, 0.5) != nil })

    private static func styled(_ words: EditWords) -> NSAttributedString {
        let out = NSMutableAttributedString()
        func look(_ l: EditLetters) -> [NSAttributedString.Key: Any] {
            // Joined letters such as "fi" couldn't be coloured apart, and some programs don't find them.
            [.font: l.font.font(l.size, bold: l.bold, italic: l.italic), .foregroundColor: l.colour.ui, .ligature: 0]
        }
        out.append(NSAttributedString(string: words.text, attributes: look(words.letters)))
        for s in words.spans where s.to <= out.length { out.setAttributes(look(s.letters), range: NSRange(location: s.from, length: s.to - s.from)) }
        // Otherwise a last line that is still empty wouldn't count.
        if words.text.isEmpty || words.text.hasSuffix("\n") { out.append(NSAttributedString(string: " ", attributes: look(words.looks(out.length..<out.length).first ?? words.letters))) }
        let all = out.string as NSString
        all.enumerateSubstrings(in: NSRange(location: 0, length: all.length), options: [.byParagraphs, .substringNotRequired]) { _, line, whole, _ in
            let text = all.substring(with: line), style = NSMutableParagraphStyle(), left = text.runsLeft
            style.baseWritingDirection = left ? .rightToLeft : .leftToRight
            style.alignment = switch words.align {
            case .start: left ? .right : .left
            case .centre: .center
            case .end: left ? .left : .right
            }
            // A long line of a list goes on behind its dot.
            if text.hasPrefix(EditWords.dot) { style.headIndent = out.attributedSubstring(from: NSRange(location: line.location, length: EditWords.dot.utf16.count)).size().width }
            out.addAttribute(.paragraphStyle, value: style, range: whole)
        }
        return out
    }

    private static func measured(_ text: NSAttributedString, _ width: CGFloat) -> CGSize {
        text.boundingRect(with: CGSize(width: width, height: endless), options: .usesLineFragmentOrigin, context: nil).size
    }

    /// How long the lines are if none is broken.
    static func wide(_ words: EditWords) -> CGFloat { measured(styled(words), endless).width }

    /// The same for letters of size 1, for text that a PDF has without saying how wide it is.
    static func wide(_ text: String, _ font: PageFont, _ bold: Bool, _ italic: Bool) -> Double {
        text.size(withAttributes: [.font: font.font(100, bold: bold, italic: italic), .kern: 0, .ligature: 0]).width / 100
    }

    /// [piece] as an object, its letters where they were.
    static func item(_ piece: EditPiece) -> EditItem {
        var words = EditWords(text: piece.text ?? "", letters: EditLetters(font: piece.font, bold: piece.bold, italic: piece.italic, size: piece.size, colour: piece.colour ?? .black))
        // How large the letters in a picture are is only a guess; how long the line is isn't.
        if piece.places.isEmpty { words.letters.size = min(piece.size * 1.5, max(piece.size * 0.6, piece.size * piece.box.w / max(1, wide(words)))) }
        var item = piece.box
        let size = box(words, nil, endless), top = -item.h / 2 + piece.base - baseline(words)
        item.middle = item.outside(CGPoint(x: -item.w / 2 - EditRuler.pad + size.width / 2, y: top + size.height / 2))
        (item.w, item.h, item.look) = (size.width, size.height, .words(words))
        return item
    }

    /// The box for [words]: [width] wide, or as wide as they are but at most [most].
    static func box(_ words: EditWords, _ width: CGFloat?, _ most: CGFloat) -> CGSize {
        let text = styled(words), pad = EditRuler.pad
        // A line can be measured a little too short, and then it would break: one point more.
        let inside = max(1, (width ?? min(measured(text, endless).width.rounded(.up) + 1 + 2 * pad, most)) - 2 * pad)
        return CGSize(width: inside + 2 * pad, height: measured(text, inside).height.rounded(.up) + 2 * pad)
    }

    /// Where the letters of the first line stand, from the upper edge of the box.
    static func baseline(_ words: EditWords) -> CGFloat {
        let first = words.text.utf16.prefix { $0 != 10 }.count
        return EditRuler.pad + (words.looks(0..<first).map { $0.font.font($0.size, bold: $0.bold, italic: $0.italic).ascender }.max() ?? 0)
    }

    /// Into UIKit's present context, whose left upper corner is that of the box.
    static func draw(_ words: EditWords, _ size: CGSize) {
        if let back = words.back {
            back.ui.setFill()
            UIBezierPath(rect: CGRect(origin: .zero, size: size)).fill()
        }
        let pad = EditRuler.pad
        styled(words).draw(with: CGRect(x: pad, y: pad, width: max(1, size.width - 2 * pad), height: endless), options: .usesLineFragmentOrigin, context: nil)
    }
}
