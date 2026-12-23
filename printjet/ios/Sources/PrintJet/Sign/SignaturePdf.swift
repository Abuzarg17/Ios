import Foundation

/// Puts signatures and watermarks on the pages of a PDF from PdfBinder.
extension PdfRaw {
    /**
     Draws the stamps, the first one lowest. [ink] gives a signature in its colour as a one-page PDF with
     nothing beside it; however often it stands in the document, its picture is in there once.
     */
    func sign(_ stamps: [SignatureStamp], step: () throws -> Void = {}, ink: (Signature) throws -> PdfRaw) throws {
        let pages = pages()
        var drawings: [Signature: Int] = [:]
        for stamp in stamps where pages.indices.contains(stamp.page) {
            try step()
            var look = stamp.signature
            look.color = stamp.color
            let drawing = try drawings[look] ?? drawing(of: ink(look))
            drawings[look] = drawing
            var placed = self[drawing]
            guard let own = box(placed.dict["BBox"]) else { throw OddPdf() }
            let n = pages[stamp.page].number, shown = place(self[n].dict).shown, size = stamp.size(on: CGSize(width: shown.width, height: shown.height))
            placed.dict["Matrix"] = PdfMatrix.placed(own, PdfSize(width: size.width, height: size.height), x: stamp.x * shown.width, y: (1 - stamp.y) * shown.height, angle: stamp.angle).object
            let drawn = add(placed)
            draw(drawn, over: n)
            lift(drawn, over: n)
        }
    }

    /**
     Repeats a text over the pages it is meant for. [word]: the text as a one-page PDF, in the middle of a
     page that may be larger than the text's own [size]. Pages of the same shape share one drawing.
     */
    func mark(_ look: WatermarkLook, word: PdfRaw, size: PdfSize, step: () throws -> Void = {}) throws {
        var drawings: [[Double]: Int] = [:]
        for (i, page) in pages().enumerated() where look.isOn(i) {
            try step()
            let shown = place(page.dict).shown, shape = [shown.width, shown.height]
            let drawing = try drawings[shape] ?? drawing(of: Self.sheet(look, word, size, shown), watermark: look.note)
            drawings[shape] = drawing
            draw(drawing, over: page.number)
        }
    }

    /// A page of this size with nothing but the watermark on it.
    private static func sheet(_ look: WatermarkLook, _ word: PdfRaw, _ size: PdfSize, _ shown: PdfSize) throws -> PdfRaw {
        let out = PdfRaw(), drawing = try out.drawing(of: word)
        guard let own = out.box(out[drawing].dict["BBox"]) else { throw OddPdf() }
        let full = PdfSize(width: own.width, height: own.height)
        let lines = look.places(shown.width, shown.height, word: size).map { "q \(PdfMatrix.placed(own, full, x: $0.x, y: shown.height - $0.y, angle: WatermarkLook.angle).words) /W Do Q\n" }
        let faint: PdfObject = .dict(["Type": .name("ExtGState"), "ca": .number(look.opacity), "CA": .number(look.opacity)])
        let page = out.add(PdfEntry(object: .dict([
            "Type": .name("Page"), "MediaBox": PdfBox(x0: 0, y0: 0, x1: shown.width, y1: shown.height).object,
            "Resources": .dict(["ExtGState": .dict(["F": faint]), "XObject": .dict(["W": .ref(drawing)])]),
            "Contents": .ref(out.add(out.packed([:], Data(("/F gs\n" + lines.joined()).utf8)))),
        ])))
        let tree = out.add(PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array([.ref(page)]), "Count": .int(1)])))
        out.trailer["Root"] = .ref(out.add(PdfEntry(object: .dict(["Type": .name("Catalog"), "Pages": .ref(tree)]))))
        return out
    }
}

private extension PdfMatrix {
    /// Makes what lies in [box] as large as [size] and turns it clockwise by [angle] degrees, its middle at [x], [y] from the left lower corner.
    static func placed(_ box: PdfBox, _ size: PdfSize, x: Double, y: Double, angle: Double) -> PdfMatrix {
        let a = -angle * .pi / 180
        return PdfMatrix(x: -(box.x0 + box.x1) / 2, y: -(box.y0 + box.y1) / 2).then(PdfMatrix(a: size.width / box.width, d: size.height / box.height))
            .then(PdfMatrix(a: cos(a), b: sin(a), c: -sin(a), d: cos(a), x: x, y: y))
    }
}
