import SwiftUI

/// Made-up signatures for the sample screens: `tool-sign`, and `tool-sign-list`, `-draw`, `-type`, `-crop`, `-touch`.
@MainActor
enum SignatureDemo {
    /// What comes after `tool-sign`, empty for the tool itself; nil on every other screen and in normal use.
    static var part: String? {
        guard let words = DemoMode.screen?.split(separator: "-"), words.starts(with: ["tool", "sign"]) else { return nil }
        return words.count > 2 ? String(words[2]) : ""
    }

    static func signature() -> Signature? {
        if let own = SignatureStore.list().first { return own }
        for name in ["Robin Example", "R. Example"] {
            if let ink = try? SignatureDrawing.typed(name, .greatVibes, bold: 0.2) { _ = try? SignatureStore.save(ink, Palette.ink.colours[1].colour) }
        }
        return SignatureStore.list().first
    }

    static func start(_ making: SignatureMaking) {
        guard let part else { return }
        making.habits.colour = Palette.ink.colours[1].colour
        switch part {
        case "draw":
            making.draw()
            making.drawn.fit(CGSize(width: 360, height: 330))
            making.drawn.add(line(CGRect(x: 50, y: 120, width: 260, height: 110)))
        case "type":
            making.type()
            making.name = "Robin Example"
        case "crop", "touch":
            let (photo, box) = photo()
            var crop = SignatureMaking.Crop(photo)
            crop.frame.put(Corners(box))
            (making.crop, making.path) = (crop, [.crop])
            guard part == "touch", let paper = try? SignatureDrawing.cut(photo, Corners(box), edge: 1400) else { return }
            (making.touch, making.path) = (SignatureMaking.Touch(paper), [.crop, .touch])
        default: break
        }
    }

    /// Loops, as from a quick hand.
    private static func line(_ box: CGRect) -> SignatureLine {
        SignatureLine(dots: (0...90).map { i in
            let t = CGFloat(i) / 90, turn = t * 9 * .pi, high = box.height * (0.5 - 0.35 * t)
            return SignatureDot(x: box.minX + box.width * t - sin(turn) * box.width * 0.08, y: box.midY - cos(turn) * high, width: 3 + sin(turn * 2))
        })
    }

    /// A sheet with some print and a signature on it, and where that is.
    static func photo() -> (CGImage, CGRect) {
        let size = CGSize(width: 1200, height: 900), box = CGRect(x: 420, y: 480, width: 620, height: 260), format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let picture = UIGraphicsImageRenderer(size: size, format: format).image { page in
            UIColor(white: 0.93, alpha: 1).setFill()
            page.fill(CGRect(origin: .zero, size: size))
            for (i, text) in ["The parties agree to the points above.", "Place and date: Sampletown, 1 March", "Signature:"].enumerated() {
                NSAttributedString(string: text, attributes: [.font: UIFont.systemFont(ofSize: 40), .foregroundColor: UIColor.darkGray]).draw(at: CGPoint(x: 90, y: 120 + i * 130 + i / 2 * 160))
            }
            SignatureLine.draw([line(box.insetBy(dx: 70, dy: 40))], in: page.cgContext, UIColor(red: 0.1, green: 0.2, blue: 0.5, alpha: 1), weight: 2.2)
        }
        return (picture.cgImage!, box)
    }
}
