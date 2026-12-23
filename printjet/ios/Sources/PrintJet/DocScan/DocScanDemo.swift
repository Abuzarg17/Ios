import UIKit

/**
 Screenshot mode for Scan document (`-PJScreen docscan`, and `docscan-original`, `-colour`, `-cleanup`,
 `-crop`, `-preview`, `-order`, `-size`): the simulator has no camera, so the screen gets three made-up
 phone photos of paper pages, with a shadow across them and uneven light.
 */
enum DocScanDemo {
    /// What follows "docscan-"; empty for the screen itself, nil for other screens.
    static var part: String? {
        guard let screen = DemoMode.screen, screen == "docscan" || screen.hasPrefix("docscan-") else { return nil }
        return String(screen.dropFirst("docscan-".count))
    }

    static var opensFromHome: Bool { part != nil }

    /// The sample pages as files, as if they had been chosen from the photos.
    static func files() async -> [ToolFile] {
        (try? await aside {
            let dir = ToolFolder.new()
            return (1...3).compactMap { n in autoreleasepool { ScanImaging.store(photo(page: n), in: dir) } }.map { ToolFile(url: $0, kind: .picture) }
        }) ?? []
    }

    private static func photo(page n: Int) -> UIImage {
        let size = CGSize(width: 1240, height: 1754)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let cg = ctx.cgContext
            // Slightly warm paper.
            UIColor(red: 0.93, green: 0.91, blue: 0.86, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))

            let ink = UIColor(red: 0.13, green: 0.13, blue: 0.16, alpha: 1)
            func text(_ s: String, _ x: CGFloat, _ y: CGFloat, _ size: CGFloat, bold: Bool = false, color: UIColor = ink) {
                let font = bold ? UIFont.boldSystemFont(ofSize: size) : UIFont(name: "Georgia", size: size) ?? .systemFont(ofSize: size)
                (s as NSString).draw(at: CGPoint(x: x, y: y), withAttributes: [.font: font, .foregroundColor: color])
            }
            let titles = ["Tenancy agreement", "Schedule of payments", "Signatures"]
            text(titles[n - 1], 110, 120, 52, bold: true)
            text("Page \(n) of 3", 110, 196, 26, color: UIColor(white: 0.35, alpha: 1))
            let body = "The tenant agrees to pay the rent on the first day of each month, by bank transfer to the account named in clause 4, and to keep the property clean and in good repair."
            var y: CGFloat = 290
            for paragraph in 0..<4 {
                let rect = CGRect(x: 110, y: y, width: size.width - 220, height: 230)
                (body as NSString).draw(in: rect, withAttributes: [
                    .font: UIFont(name: "Georgia", size: 28) ?? .systemFont(ofSize: 28), .foregroundColor: ink,
                ])
                y += paragraph == 1 && n == 2 ? 200 : 190
                if paragraph == 1 && n == 2 {
                    // A small table of payments.
                    cg.setStrokeColor(ink.cgColor)
                    cg.setLineWidth(2)
                    for row in 0...4 {
                        cg.move(to: CGPoint(x: 110, y: y + CGFloat(row) * 54)); cg.addLine(to: CGPoint(x: size.width - 110, y: y + CGFloat(row) * 54))
                    }
                    cg.strokePath()
                    for (row, item) in ["January  £850", "February  £850", "March  £850", "April  £850"].enumerated() {
                        text(item, 130, y + CGFloat(row) * 54 + 12, 26)
                    }
                    y += 260
                }
            }
            if n < 3 {
                // Text where the phone's shadow falls, to show it stays black there.
                let note = "Initialled by both parties. Any change to this page must be agreed in writing and signed by the tenant and the landlord."
                (note as NSString).draw(in: CGRect(x: 110, y: 1330, width: size.width - 220, height: 200), withAttributes: [
                    .font: UIFont(name: "Georgia", size: 28) ?? .systemFont(ofSize: 28), .foregroundColor: ink,
                ])
                text("Tenant ______________    Landlord ______________", 110, 1560, 26)
            }
            if n == 3 {
                // A signature in blue ink, and a red stamp.
                let sign = UIBezierPath()
                sign.move(to: CGPoint(x: 140, y: 1500))
                sign.addCurve(to: CGPoint(x: 420, y: 1470), controlPoint1: CGPoint(x: 220, y: 1380), controlPoint2: CGPoint(x: 300, y: 1560))
                sign.addCurve(to: CGPoint(x: 600, y: 1480), controlPoint1: CGPoint(x: 480, y: 1420), controlPoint2: CGPoint(x: 540, y: 1530))
                sign.lineWidth = 5
                UIColor(red: 0.1, green: 0.2, blue: 0.6, alpha: 1).setStroke()
                sign.stroke()
                UIColor(red: 0.75, green: 0.15, blue: 0.15, alpha: 0.8).setStroke()
                let stamp = UIBezierPath(ovalIn: CGRect(x: 800, y: 1380, width: 220, height: 220))
                stamp.lineWidth = 8
                stamp.stroke()
                text("PAID", 852, 1462, 48, bold: true, color: UIColor(red: 0.75, green: 0.15, blue: 0.15, alpha: 0.8))
            }

            // Uneven light: darker towards one corner, and the phone's shadow across the bottom.
            let space = CGColorSpaceCreateDeviceRGB()
            let light = CGGradient(colorsSpace: space, colors: [UIColor(white: 0, alpha: 0).cgColor, UIColor(white: 0, alpha: 0.32).cgColor] as CFArray, locations: [0, 1])!
            cg.drawLinearGradient(light, start: CGPoint(x: 200, y: 300), end: CGPoint(x: size.width, y: size.height), options: [.drawsAfterEndLocation])
            let shadow = CGGradient(colorsSpace: space, colors: [UIColor(white: 0, alpha: 0).cgColor, UIColor(white: 0.05, alpha: 0.38).cgColor] as CFArray, locations: [0, 1])!
            cg.drawLinearGradient(shadow, start: CGPoint(x: 0, y: size.height * 0.62), end: CGPoint(x: 0, y: size.height * 0.75),
                                  options: [.drawsAfterEndLocation])
        }
    }
}
