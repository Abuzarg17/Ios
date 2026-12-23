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
        var lines: [Line] = []
        for case .piece(let p) in page.parts where p.hand && !p.text.isBlank {
            let texts = p.text.textLines, box = CGRect(x: p.box.left * w, y: p.box.top * h, width: p.box.width * w, height: p.box.height * h), each: Double = box.height / Double(texts.count)
            var rows: [Row] = []
            for (i, text) in texts.enumerated() { rows.append(Row(text: text.trimmingCharacters(in: .whitespaces), place: CGRect(x: box.minX, y: box.minY + Double(i) * each, width: box.width, height: each))) }
            // Letters written by hand reach a little beyond their line.
            let more: Double = -0.12 * box.height
            lines.append(Line(cover: box.insetBy(dx: more, dy: more), rows: rows))
        }
        self.lines = lines
        let heights = lines.map { $0.rows[0].place.height }.sorted()
        size = heights.isEmpty ? 0 : heights[heights.count / 2] * 0.68
    }

    /// The size of the letters in [row], where one of size 1 makes it [wide].
    func size(of row: Row, wide: Double) -> Double {
        let size = min(size, row.place.height * 0.85)
        return wide * size > row.place.width ? row.place.width / wide : size
    }

    typealias Colour = (red: UInt8, green: UInt8, blue: UInt8)

    /// The colour around a line of writing: the middle one of the points on its frame.
    static func paper(_ points: [Colour]) -> Colour {
        guard !points.isEmpty else { return (255, 255, 255) }
        func middle(_ part: (Colour) -> UInt8) -> UInt8 { points.map(part).sorted()[points.count / 2] }
        return (middle { $0.red }, middle { $0.green }, middle { $0.blue })
    }

    /// Dark paper, such as a blackboard, needs light letters.
    static func isDark(_ c: Colour) -> Bool {
        func light(_ v: UInt8) -> Double { pow(Double(v) / 255, 2.2) }
        let red: Double = 0.2126 * light(c.red), green: Double = 0.7152 * light(c.green), blue: Double = 0.0722 * light(c.blue)
        return red + green + blue < 0.4
    }

    // MARK: - In a PDF

    /// Page [n] of [pdf], from 0, shows [picture] from now on, and nothing else.
    static func show(_ picture: PdfPicture, on n: Int, in pdf: PdfRaw) {
        let pages = pdf.pages()
        guard pages.indices.contains(n) else { return }
        let (number, page) = pages[n], place = pdf.place(page), at = PdfMatrix(a: place.shown.width, d: place.shown.height).then(place.fromShown)
        dropNotes(from: number, in: pdf)
        pdf[number].dict["Resources"] = .dict(["XObject": .dict(["Page": .ref(pdf.add(picture))])])
        pdf[number].dict["Contents"] = .ref(pdf.add(PdfEntry(object: .dict([:]), stream: Data("q \(at.words) /Page Do Q".utf8))))
    }

    /// Notes, drawings and fields are in the picture now: over it, the old writing would stand on the typed letters. Links stay.
    private static func dropNotes(from page: Int, in pdf: PdfRaw) {
        let notes = pdf[page].dict["Annots"].flatMap { pdf[$0].object.array } ?? [], links = notes.filter { pdf[$0].dict["Subtype"]?.name == "Link" }
        guard links.count < notes.count else { return }
        pdf[page].dict["Annots"] = links.isEmpty ? nil : .array(links)
        let gone = Set(notes.compactMap(\.ref)).subtracting(links.compactMap(\.ref))
        if let root = pdf.trailer["Root"]?.ref, let form = pdf[root].dict["AcroForm"] {
            var dict = pdf[form].dict
            let fields = (dict["Fields"].flatMap { pdf[$0].object.array } ?? []).filter { $0.ref.map(gone.contains) != true }
            dict["Fields"] = .array(fields)
            // The same values a second time.
            dict["XFA"] = nil
            pdf[root].dict["AcroForm"] = fields.isEmpty ? nil : .dict(dict)
        }
        // Something could still lead there, such as a field with boxes on other pages.
        for n in gone { pdf[n] = PdfEntry(object: .null) }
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
