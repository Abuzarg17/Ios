import Foundation

/**
 Where typed letters go in the place of a page's handwriting, in the pixels of its picture. The page
 becomes that picture, because the iPhone's own letters are needed for all scripts.
 */
struct TextTyped {
    struct Row: Equatable {
        var text: String
        var place: CGRect
    }

    /// One piece of handwriting: what is covered of it, and what is written there instead.
    struct Line: Equatable {
        var cover: CGRect
        var rows: [Row]
    }

    let lines: [Line]
    /// One size of letters for the page, as far as the lines have room for it.
    private let size: Double

    init(_ page: TextPage, width: Int, height: Int) {
        let (w, h) = (Double(width), Double(height))
        lines = page.parts.compactMap { part in
            guard case .piece(let p) = part, p.hand, !p.text.isBlank else { return nil }
            let rows = p.text.textLines, box = CGRect(x: p.box.left * w, y: p.box.top * h, width: p.box.width * w, height: p.box.height * h), each = box.height / Double(rows.count)
            // Letters written by hand reach a little beyond their line.
            return Line(cover: box.insetBy(dx: -box.height * 0.12, dy: -box.height * 0.12),
                        rows: rows.enumerated().map { Row(text: $1.trimmingCharacters(in: .whitespaces), place: CGRect(x: box.minX, y: box.minY + Double($0) * each, width: box.width, height: each)) })
        }
        let heights = lines.map { $0.rows[0].place.height }.sorted()
        size = heights.isEmpty ? 0 : heights[heights.count / 2] * 0.68
    }

    /// The size of the letters in [row], where one of size 1 makes it [wide].
    func size(of row: Row, wide: Double) -> Double {
        let size = min(size, row.place.height * 0.85)
        return wide * size > row.place.width ? row.place.width / wide : size
    }

    /// The colour around a line of writing: the middle one of the points on its frame.
    static func paper(_ points: [(red: UInt8, green: UInt8, blue: UInt8)]) -> (red: UInt8, green: UInt8, blue: UInt8) {
        guard !points.isEmpty else { return (255, 255, 255) }
        func middle(_ part: ((red: UInt8, green: UInt8, blue: UInt8)) -> UInt8) -> UInt8 { points.map(part).sorted()[points.count / 2] }
        return (middle { $0.red }, middle { $0.green }, middle { $0.blue })
    }

    /// Dark paper, such as a blackboard, needs light letters.
    static func isDark(_ c: (red: UInt8, green: UInt8, blue: UInt8)) -> Bool {
        func light(_ v: UInt8) -> Double { pow(Double(v) / 255, 2.2) }
        return 0.2126 * light(c.red) + 0.7152 * light(c.green) + 0.0722 * light(c.blue) < 0.4
    }

    // MARK: - In a PDF

    /// Page [n] of [pdf], from 0, shows [picture] from now on, and nothing else.
    static func show(_ picture: PdfPicture, on n: Int, in pdf: PdfRaw) {
        let pages = pdf.pages()
        guard pages.indices.contains(n) else { return }
        let (number, page) = pages[n], place = pdf.place(page), at = PdfMatrix(a: place.shown.width, d: place.shown.height).then(place.fromShown)
        pdf[number].dict["Resources"] = .dict(["XObject": .dict(["Page": .ref(pdf.add(picture))])])
        pdf[number].dict["Contents"] = .ref(pdf.add(PdfEntry(object: .dict([:]), stream: Data("q \(at.words) /Page Do Q".utf8))))
    }

    /// A photo as a PDF: one page of its shape, as long as A4, with nothing white around it.
    static func pdf(_ picture: PdfPicture) -> PdfRaw {
        let pdf = PdfRaw(), long = 842 / Double(max(picture.width, picture.height, 1)), box = PdfBox(x0: 0, y0: 0, x1: Double(picture.width) * long, y1: Double(picture.height) * long)
        let pages = pdf.add(PdfEntry(object: .null)), page = pdf.add(PdfEntry(object: .dict(["Type": .name("Page"), "Parent": .ref(pages), "MediaBox": box.object])))
        pdf[pages] = PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array([.ref(page)]), "Count": .int(1)]))
        pdf.trailer["Root"] = .ref(pdf.add(PdfEntry(object: .dict(["Type": .name("Catalog"), "Pages": .ref(pages)]))))
        show(picture, on: 0, in: pdf)
        return pdf
    }
}
