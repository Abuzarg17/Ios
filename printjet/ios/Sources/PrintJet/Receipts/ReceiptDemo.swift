import UIKit

/**
 Receipts on the sample screens: `-PJScreen tool-receipt` shows two drawn receipts before they are
 read, `tool-receipt-data` what was read from them, `tool-receipt-edit` the same while it is edited,
 and `tool-receipt-start` the tool's first screen.
 */
@MainActor
enum ReceiptDemo {
    private static let drawn: [ToolFile] = {
        let dir = ToolFolder.new()
        return [("Photo 1", first), ("Photo 2", second)].map { name, lines in
            let file = dir.appendingPathComponent(name + ".jpg")
            try? draw(lines).write(to: file)
            return ToolFile(url: file)
        }
    }()

    static var files: [ToolFile]? {
        guard let screen = DemoMode.screen, screen.hasPrefix("tool-receipt") else { return nil }
        return screen == "tool-receipt-start" ? [] : drawn
    }

    /// Goes on by itself to the screen that is wanted.
    static func play(_ model: ReceiptModel) async {
        let screen = DemoMode.screen
        guard screen == "tool-receipt-data" || screen == "tool-receipt-edit" else { return }
        while model.receipts.isEmpty, !Task.isCancelled {
            if !model.job.isBusy { model.ask() }
            try? await Task.sleep(for: .milliseconds(200))
        }
        while model.job.isBusy, !Task.isCancelled { try? await Task.sleep(for: .milliseconds(100)) }
        if screen == "tool-receipt-edit" { model.edit() }
    }

    private static let first = [
        "CORNER PANTRY", "12 Example Street, Springfield", "", "03/14/2026|18:42", "-", "Sourdough bread|5.49", "2 x 3.25 Oat milk|6.50", "Olive oil 500 ml|9.99", "Bananas 1.25 lb|2.49", "-",
        "Subtotal|24.47", "Sales tax 8.25%|2.02", "TOTAL|$26.49", "-", "VISA ************4821|26.49",
    ]
    private static let second = ["MILL LANE CAFE", "3 Mill Lane, Exampleford", "", "03/16/2026|10:31", "-", "Flat white|3.40", "Scone & jam|5.20", "-", "TOTAL|$8.60", "CONTACTLESS **** 0093|8.60"]

    private static func draw(_ lines: [String]) -> Data {
        let size = CGSize(width: 900, height: 1200), format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.9) { ctx in
            UIColor(red: 0.93, green: 0.92, blue: 0.9, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            UIColor.white.setFill()
            ctx.fill(CGRect(x: 110, y: 60, width: 680, height: 1080))
            for (i, line) in lines.enumerated() {
                let y = 110 + CGFloat(i) * 64, parts = line.split(separator: "|").map(String.init)
                let font = UIFont.monospacedSystemFont(ofSize: i == 0 ? 42 : 27, weight: i == 0 || line.hasPrefix("TOTAL") ? .bold : .regular)
                func width(_ s: String) -> CGFloat { (s as NSString).size(withAttributes: [.font: font]).width }
                func write(_ s: String, _ x: CGFloat) { (s as NSString).draw(at: CGPoint(x: x, y: y), withAttributes: [.font: font, .foregroundColor: UIColor.darkGray]) }
                if line == "-" { write(String(repeating: "-", count: 36), 150) } else if parts.count == 2 {
                    write(parts[0], 150)
                    write(parts[1], 750 - width(parts[1]))
                } else if let text = parts.first { write(text, 450 - width(text) / 2) }
            }
        }
    }

    /// What the stand-in for the AI reads from any of them. Its total is wrong, to show how that is said.
    nonisolated static let answer: JSON = {
        func amount(_ text: String, _ number: Double?) -> JSON { ["text": .string(text), "number": number.map { .number($0) } ?? .null] }
        func item(_ name: String, _ quantity: String, _ price: String, _ each: Double, _ sum: Double) -> JSON {
            ["name": .string(name), "quantity": .string(quantity), "price": .string(price), "price_number": .number(each), "line_total": .number(sum)]
        }
        return [
            "is_receipt": true, "category": "Groceries", "subcategory": "Supermarket", "merchant": "CORNER PANTRY", "address": "12 Example Street, Springfield", "phone": "555-0142", "email": "", "website": "",
            "country": "USA", "city": "Springfield", "date": "2026-03-14", "time": "18:42", "currency": "USD",
            "items": [item("Sourdough bread", "", "5.49", 5.49, 5.49), item("Oat milk", "2", "3.25", 3.25, 6.5), item("Olive oil 500 ml", "", "9.99", 9.99, 9.99), item("Bananas", "1.25 lb", "1.99", 1.99, 2.49)],
            "subtotal": amount("24.47", 24.47), "discount": amount("", nil), "discount_type": "", "tax": amount("2.02", 2.02), "tip": amount("", nil), "total": amount("28.49", 28.49),
            "payment_method": "Card", "card_type": "Visa", "card_last_digits": "4821", "amount_tendered": "", "change_due": "",
        ]
    }()
}
