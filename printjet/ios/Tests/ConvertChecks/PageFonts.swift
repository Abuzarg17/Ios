import Foundation

/// A PDF of one page, 400 by 500, whose fonts are given by name; [more] are objects from 5 on.
private func pdf(_ content: String, _ resources: String, page: String = "", more: [String] = []) -> PdfRaw {
    func stream(_ dict: String, _ body: String) -> String { "<< \(dict) /Length \(body.utf8.count) >>\nstream\n\(body)\nendstream" }
    // What the page has from the one above it: its size and its fonts.
    let objects = ["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [0 0 400 500] /Resources << \(resources) >> >>", "<< /Type /Page /Parent 2 0 R /Contents 4 0 R \(page) >>", stream("", content)] + more
    var out = "%PDF-1.4\n", places: [Int] = []
    for (i, o) in objects.enumerated() {
        places.append(out.utf8.count)
        out += "\(i + 1) 0 obj\n\(o)\nendobj\n"
    }
    let table = out.utf8.count
    out += "xref\n0 \(objects.count + 1)\n0000000000 65535 f \n" + places.map { String(repeating: "0", count: 10 - String($0).count) + "\($0) 00000 n \n" }.joined()
    return try! PdfRaw(Data((out + "trailer\n<< /Size \(objects.count + 1) /Root 1 0 R >>\nstartxref\n\(table)\n%%EOF\n").utf8))
}

/// A font in which every letter is half as wide as it is large.
private func font(_ name: String, _ about: String = "") -> String {
    "<< /Type /Font /Subtype /TrueType /BaseFont /\(name) /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 122 /Widths [\(Array(repeating: "500", count: 91).joined(separator: " "))] /FontDescriptor << /Type /FontDescriptor /FontName /\(name) \(about) >> >>"
}

/// Every letter of a font that doesn't say how wide they are.
private func measure(_ text: String, _ font: PageFont, _ bold: Bool, _ italic: Bool) -> Double { 0.5 * Double(text.count) }

private func page(_ pdf: PdfRaw) -> ConvertFonts.Page? { try! ConvertFonts(pdf, pages: 1, measure: measure)?.page(0) }

/// The font at a place in the page's own points, as if a small word stood there.
private func at(_ page: ConvertFonts.Page?, _ x: Double, _ y: Double) -> String? {
    page?.run(at: CGRect(x: x - 5, y: y - 5, width: 10, height: 10)).map { "\($0.name) \(($0.size * 10).rounded() / 10)\($0.bold ? " bold" : "")" }
}

func fonts() {
    let two = "/Font << /B \(font("ABCDEF+Lato-Bold")) /R \(font("ABCDEF+Lato-Regular")) >>"
    // A heading, two fonts in one line, and one text that is only made larger.
    let text = "BT /B 24 Tf 60 400 Td (Winter prices) Tj /R 11 Tf 0 -40 Td [(Total) -500 (amount )] TJ /B 11 Tf (12 pieces) Tj /R 1 Tf 18 0 0 18 60 300 Tm (Made larger) Tj ET"
    let first = page(pdf(text, two))
    same("a heading", at(first, 70, 408), "Lato-Bold 24.0 bold")
    same("its last word, 12 points on for each letter", at(first, 210, 408), "Lato-Bold 24.0 bold")
    same("behind it is nothing", at(first, 260, 408), nil)
    same("nor above it", at(first, 70, 430), nil)
    same("text", at(first, 70, 364), "Lato-Regular 11.0")
    same("a bold word in the same line", at(first, 145, 364), "Lato-Bold 11.0 bold")
    same("text that is made larger", at(first, 70, 306), "Lato-Regular 18.0")

    // The page's own points don't know of its turns, nor of what shows of it.
    for turn in [90, 180, 270] { same("on a page turned by \(turn)", at(page(pdf(text, two, page: "/Rotate \(turn) /CropBox [40 50 400 480]")), 145, 364), "Lato-Bold 11.0 bold") }
    let up = page(pdf("BT /B 12 Tf 0 1 -1 0 100 200 Tm (Up the side) Tj ET", two))
    same("text that runs up the side", [at(up, 96, 210), at(up, 96, 260), at(up, 96, 290), at(up, 130, 206)], ["Lato-Bold 12.0 bold", "Lato-Bold 12.0 bold", nil, nil])

    // A drawing within the page, with fonts of its own, moved and made half as large; what follows is as before.
    let inner = "BT /X 20 Tf 0 0 Td (Inside) Tj ET"
    let form = page(pdf("BT /R 10 Tf 50 400 Td (Before) Tj ET q 0.5 0 0 0.5 100 200 cm /D Do Q BT /R 10 Tf 50 100 Td (After) Tj ET", two + " /XObject << /D 5 0 R >>", more: [
        "<< /Type /XObject /Subtype /Form /BBox [0 0 400 500] /Resources << /Font << /X \(font("Heavy-Duty-Black")) >> >> /Length \(inner.utf8.count) >>\nstream\n\(inner)\nendstream",
    ]))
    same("in a drawing", at(form, 110, 203), "Heavy-Duty-Black 10.0 bold")
    same("before and after it", [at(form, 60, 403), at(form, 60, 103)], ["Lato-Regular 10.0", "Lato-Regular 10.0"])

    // Unseen text lies over a scan: its font says nothing.
    same("unseen text", at(page(pdf("BT 3 Tr /B 12 Tf 50 400 Td (Unseen) Tj ET", two)), 60, 404), nil)
    same("edges as thick as they are for bold text", at(page(pdf("BT 2 Tr 0.4 w /R 12 Tf 50 400 Td (Thick) Tj ET", two)), 60, 404), "Lato-Regular 12.0 bold")
    same("edges nobody sees", at(page(pdf("BT 2 Tr 0 w /R 12 Tf 50 400 Td (Thin) Tj ET", two)), 60, 404), "Lato-Regular 12.0")
    same("edges of another colour", at(page(pdf("BT 2 Tr 1 0 0 RG 0.4 w /R 12 Tf 50 400 Td (Red) Tj ET", two)), 60, 404), "Lato-Regular 12.0")
    same("what stands over other text counts", at(page(pdf("BT /R 12 Tf 50 400 Td (Below) Tj /B 12 Tf 1 0 0 1 50 400 Tm (Above) Tj ET", two)), 60, 404), "Lato-Bold 12.0 bold")
    same("letters nobody can read have a font, too", at(page(pdf("BT /S 12 Tf 50 400 Td <0102> Tj ET", "/Font << /S << /Type /Font /Subtype /TrueType /BaseFont /Signs-Bold /FirstChar 1 /LastChar 2 /Widths [600 600] >> >>")), 55, 404), "Signs-Bold 12.0 bold")
    same("as many pages as PDFKit has, or none", ConvertFonts(pdf(text, two), pages: 2, measure: measure) == nil, true)
    same("nothing on an empty page", at(page(pdf("", "")), 60, 404), nil)

    // What says that a font is bold.
    for name in ["Helvetica-Bold", "ArialMT-BoldItalic", "Lato-Black", "Inter-SemiBold", "AvenirNext-DemiBold", "FranklinGothic-Demi", "FranklinGothicDemiCond", "ITC-DEMI", "Kabel demi", "CMBX12", "SFBX1000", "NimbusRomNo9L-Medi", "NimbusRomNo9L-MediItal", "Trade-Bd2", "HelveticaNeueLTStd-Bd", "HelveticaNeueLTStd-BdCn", "HelveticaNeueLTStd-HvCnO", "HelveticaNeueLTStd-XBlkCn", "Univers-BdIt", "Avenir-Hv", "Avenir-HvObl", "Frutiger-SmBd", "Gill-BdCnIt", ".SFUI-Regular_wdth_opsz180000_GRAD_wght2BC0000", ".SFNS-Regular_wght2580000", "Inter_700wght", "Inter_wght800"] {
        same("bold: \(name)", EditPdfFont.isBold(name), true)
    }
    for name in ["Helvetica", "ArialMT", "NotoSansCJKjp-DemiLight", "Academic-Regular", "academic", "ACADEMICA", "Academy-Regular", "AcademyEngravedLetPlain", "Akademie-Book", "ABCDBD+Lato-Regular", "Univers-Bk", "Univers-Md", "Lato-Medium", "CMR10", "CMMI10", "SFRM1000", "Bodoni-Book", "HelveticaNeue-MediumItalic", ".SFUI-Regular_wdth_opsz110000_GRAD_wght1900000", "Inter_400wght", "Inter_wght", "F1", ""] {
        same("not bold: \(name)", EditPdfFont.isBold(name), false)
    }
    /// The first font writes most of the page, the second one word.
    func stems(_ most: String, _ word: String, _ name: String = "F2") -> Bool? {
        page(pdf("BT /A 12 Tf 50 400 Td (Most of the text is in this one) Tj /B 12 Tf 0 -50 Td (Word) Tj ET", "/Font << /A \(font("F1", most)) /B \(font(name, word)) >>"))?.run(at: CGRect(x: 55, y: 350, width: 10, height: 8))?.bold
    }
    same("by its weight", stems("", "/FontWeight 700"), true)
    same("by its marks", stems("", "/Flags 262176"), true)
    same("without a name, by its thicker strokes", stems("/StemV 84", "/StemV 140"), true)
    same("strokes a little thicker", stems("/StemV 84", "/StemV 100"), false)
    same("as thick as all of them", stems("/StemV 140", "/StemV 140"), false)
    same("a number that can't be", stems("/StemV 150", "/StemV 260"), false)
    same("its weight says more than its strokes", stems("/StemV 84", "/StemV 140 /FontWeight 400"), false)
    for name in ["Slab-Regular", "LiberationSans", "LiberationSans-Italic"] { same("so does its name", stems("/StemV 84", "/StemV 140", name), false) }
    same("slanted letters only look thicker", stems("/StemV 84", "/StemV 140 /Flags 96"), false)
    same("a name that says nothing", stems("/StemV 84", "/StemV 140", "T3Font_0"), true)
    same("the others say nothing", stems("", "/StemV 140"), false)

    // Sizes. A box is 1.193 times as high as the letters of iOS's own font, 1.107 times with Times.
    let sizes = ConvertSizes([(28.6, 24), (13.1, 11), (13.1, 11)])
    same("as PDFKit says", sizes.size(high: 28.6, said: 24, drawn: nil), 24)
    same("as the page draws it", sizes.size(high: 28.6, said: 24, drawn: 24.5), 24.5)
    same("a font with units of its own", sizes.size(high: 28.6, said: 24, drawn: 2400), 24)
    same("only the box is known", (sizes.size(high: 23, said: 0, drawn: nil) * 10).rounded() / 10, 20)
    let larger = ConvertSizes([(23, 1), (11.5, 0.5), (11.5, 0.5)])
    same("letters made larger", (larger.size(high: 23, said: 1, drawn: nil) * 10).rounded() / 10, 20)
}
