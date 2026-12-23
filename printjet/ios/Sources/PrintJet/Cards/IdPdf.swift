import Foundation

/**
 The PDF of cards at their real size. It says that it is to be printed at its own size, not shrunk into
 the printer's margins: once for other apps, and once for PrintJet, in the same words as PrintJet for Android.
 */
enum IdPdf {
    /// One side on its page: the cut-out card as a JPEG file's bytes, and the text read on it, its places as parts of the card.
    struct Placed {
        var jpeg: Data
        var text: [OcrLine] = []
    }

    /// [side] is asked for one side after the other, so that only one is in memory as a picture.
    static func make(_ layouts: [IdLayout], step: () throws -> Void = {}, side: (_ page: Int, _ side: Int) throws -> Placed) throws -> PdfRaw {
        let pdf = PdfRaw(), tree = pdf.add(PdfEntry(object: .null))
        var kids: [PdfObject] = [], texts: [Int: TextPage] = [:]
        for (p, layout) in layouts.enumerated() {
            let width = layout.width * 72, height = layout.height * 72
            var pictures: [String: PdfObject] = [:], content = "", words: [TextPart] = []
            for (i, place) in layout.places.enumerated() {
                try step()
                let one = try side(p, i)
                guard let (w, h, parts) = PdfShrinker.jpegSize(one.jpeg) else { throw LibraryError("The page couldn't be made. The iPhone may be full.") }
                pictures["Im\(i)"] = .ref(pdf.add(PdfPicture(data: one.jpeg, isJpeg: true, width: w, height: h, parts: parts)))
                let at = PdfMatrix(a: place.width * 72, d: place.height * 72, x: place.minX * 72, y: height - place.maxY * 72)
                content += "q \(at.words) /Im\(i) Do Q\n"
                for line in one.text {
                    func x(_ part: Double) -> Double { (place.minX + part * place.width) / layout.width }
                    func y(_ part: Double) -> Double { (place.minY + part * place.height) / layout.height }
                    words.append(.piece(TextPiece(id: words.count, box: TextBox(x(line.box.minX), y(line.box.minY), x(line.box.maxX), y(line.box.maxY)), text: line.text)))
                }
            }
            if !words.isEmpty { texts[p] = TextPage(parts: words, source: .phone) }
            kids.append(.ref(pdf.add(PdfEntry(object: .dict([
                "Type": .name("Page"), "Parent": .ref(tree), "MediaBox": PdfBox(x0: 0, y0: 0, x1: width, y1: height).object,
                "Resources": .dict(["XObject": .dict(pictures)]), "Contents": .ref(pdf.add(pdf.packed([:], Data(content.utf8)))),
            ])))))
        }
        pdf[tree] = PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array(kids), "Count": .int(kids.count)]))
        pdf.trailer["Root"] = .ref(pdf.add(PdfEntry(object: .dict([
            "Type": .name("Catalog"), "Pages": .ref(tree), "ViewerPreferences": .dict(["PrintScaling": .name("None")]), RealSize.mark: .bool(true), RealSize.pages: .int(layouts.count),
        ]))))
        try TextUnseen.write(texts, in: pdf, step: step)
        return pdf
    }
}
