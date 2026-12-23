import Foundation

/// How wide Helvetica's letters are (and, a little wrong for the others, what the checks need), in thousandths.
private let widths: [Character: Double] = [
    " ": 278, "D": 722, "I": 278, "M": 833, "S": 667, "U": 722, "a": 556, "b": 556, "c": 500, "d": 556, "e": 556, "f": 278, "g": 556, "h": 556, "i": 222, "k": 500, "l": 222, "m": 833, "n": 556, "o": 556, "p": 556, "r": 333, "s": 500, "t": 278, "w": 722,
    "W": 944, "E": 667, "L": 556, "v": 500, "y": 500, "u": 556, "x": 500, "1": 556, "2": 556, "3": 556, ".": 278, "K": 667, "T": 611, "R": 722, "N": 722, "B": 667, "G": 778, "P": 667,
]

func measure(_ text: String, _ font: PageFont, _ bold: Bool, _ italic: Bool) -> Double { text.reduce(0) { $0 + (widths[$1] ?? 556) / 1000 } }

/// Times Bold as programs describe it, from the space to "z"; only the letters used here are right.
private let bold: String = {
    let known: [Character: Int] = [" ": 250, "F": 611, "N": 722, "d": 556, "e": 444, "i": 278, "l": 278, "n": 556, "o": 500, "r": 444, "s": 389, "t": 333, "w": 722, "x": 500]
    let all = (32...122).map { known[Character(UnicodeScalar(UInt8($0)))] ?? 500 }.map(String.init).joined(separator: " ")
    return "<< /Type /Font /Subtype /TrueType /BaseFont /ABCDEF+TimesNewRomanPS-BoldMT /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 122 /Widths [\(all)] >>"
}()

/// One page, 400 x 500, with these objects after it: from 5 on.
private func page(_ content: String, _ resources: String, turn: Int = 0, _ more: [Data] = [], root: String = "") -> PdfRaw {
    made([latin("<< /Type /Catalog /Pages 2 0 R \(root) >>"), latin("<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [0 0 400 500] >>"), latin("<< /Type /Page /Parent 2 0 R /Contents 4 0 R /Rotate \(turn) /Resources << \(resources) >> >>"), stream("", content)] + more)
}

private func pieces(_ pdf: PdfRaw, _ n: Int = 0) throws -> [EditPiece] { try EditPdf(pdf).content(n, measure: measure).pieces }

private func without(_ pdf: PdfRaw, _ places: Set<EditPlace>, _ name: String) throws -> (file: URL, pdf: PdfRaw) {
    let out = try EditPdf(pdf)
    try out.takeOut(0, places, measure: measure)
    return try written(out.pdf, name)
}

/// Where pdftotext sees a word: its left side and its lower one.
private func word(_ word: String, _ file: URL) -> CGPoint? {
    guard let out = other("pdftotext", ["-bbox"], file, ["-"]).map({ String(decoding: $0, as: UTF8.self) }), let line = out.split(separator: "\n").first(where: { $0.contains(">\(word)<") }) else { return nil }
    func number(_ key: String) -> CGFloat? { line.range(of: key + "=\"").flatMap { Double(line[$0.upperBound...].prefix { $0 != "\"" }) }.map { CGFloat($0) } }
    guard let x = number("xMin"), let y = number("yMax") else { return nil }
    return CGPoint(x: x, y: y)
}

func content() throws {
    // Text of several commands, in a drawing within the page, and a picture.
    do {
        let from = page(
            "0.796 0.086 0.051 rg BT /B 20 Tf 50 400 Td (First ) Tj [(wo) -20 (rds)] TJ 0 -40 Td 30 TL (Next line) Tj ET q 80 0 0 40 200 200 cm /Im Do Q /X Do",
            "/Font << /B 5 0 R >> /XObject << /Im 6 0 R /X 7 0 R >>",
            [latin(bold), stream("/Type /XObject /Subtype /Image /Width 2 /Height 1 /BitsPerComponent 8 /ColorSpace /DeviceRGB", "RED"), stream("/Type /XObject /Subtype /Form /BBox [0 0 400 500] /Resources << /Font << /F1 8 0 R >> >>", say("Inside the form", 50, 100)), helvetica]
        )
        let all = try pieces(from)
        same("what is found", Set(all.map { $0.text ?? "a picture" }), ["First words", "Next line", "Inside the form", "a picture"])
        let first = all.first { $0.text == "First words" }!
        near("how large its letters are", first.size, 20)
        same("its font", first.font, .serif)
        same("is it bold", [first.bold, first.italic], [true, false])
        same("its colour", first.colour, Argb(0xFFCB_160D))
        near("where it begins", first.box.x - first.box.w / 2, 50)
        near("its baseline", first.box.y - first.box.h / 2 + first.base, 100)
        // F i r s t _ w o r d s, and the letters pushed 20 thousandths apart.
        near("how long it is", first.box.w, CGFloat(611 + 278 + 444 + 389 + 333 + 250 + 722 + 500 + 20 + 444 + 556 + 389) / 1000 * 20)
        same("its commands", first.places.count, 2)
        let photo = all.first { $0.text == nil }!
        same("where the picture is", [photo.box.x, photo.box.y, photo.box.w, photo.box.h, photo.box.angle], [240, 280, 80, 40, 0])
        same("it isn't mirrored", photo.flipX, false)

        // Only the first of the two commands: the other stays in its place.
        let before = try written(from, "own"), half = try without(from, [first.places.min { $0.lexicographicallyPrecedes($1) }!], "half")
        if let old = text(before.file), let new = text(half.file) {
            same("all of it", old.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }, ["First words", "Next line", "Inside the form"])
            same("without the first word", new.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }, ["words", "Next line", "Inside the form"])
            if let was = word("words", before.file), let now = word("words", half.file) { check("the second word stays where it was: \(was), \(now)", was.far(now) < 0.05) } else { check("pdftotext finds the word", false) }
        }
        let gone = first.places.union(photo.places).union(all.first { $0.text == "Inside the form" }!.places), taken = try without(from, gone, "taken")
        if let left = text(taken.file) { same("what is left", left.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }, ["Next line"]) }
        let inFile = try everything(taken.file)
        check("nothing of it is in the file", !inFile.contains("Inside the form") && !inFile.contains("(First") && !inFile.contains("(wo)") && !inFile.contains("/Subtype /Image") && !inFile.contains("/Subtype/Image"))
        if let was = word("Next", before.file), let now = word("Next", taken.file) { check("the next line stays where it was", was.far(now) < 0.05) }
        same("what is found then", try pieces(taken.pdf).map(\.text), ["Next line"])

        // The picture alone.
        let alone = try EditPdf(from)
        try alone.keepOnly(0, photo.places.first!, most: 3000, measure: measure)
        same("a page as large as the picture has dots", alone.size(0), CGSize(width: 2, height: 1))
        let one = try written(alone.pdf, "alone")
        if let read = text(one.file) { same("no text beside it", read.joined().trimmingCharacters(in: .whitespacesAndNewlines), "") }
    }

    // Seen upright on a turned page.
    do {
        let from = page("BT /F1 12 Tf 0 1 -1 0 100 60 Tm (Upright here) Tj ET", "/Font << /F1 5 0 R >>", turn: 90, [helvetica]), all = try pieces(from)
        same("found on a turned page", all.map(\.text), ["Upright here"])
        near("it isn't turned", all[0].box.angle, 0)
        near("where it begins there", all[0].box.x - all[0].box.w / 2, 60)
        near("its baseline there", all[0].box.y - all[0].box.h / 2 + all[0].base, 100)
    }

    // Words without spaces between them, and spaced letters.
    do {
        let from = page("BT /F1 14 Tf 50 200 Td [(Dear) -300 (Mem) 20 (ber) -280 (Smith)] TJ ET BT 6 Tc 50 100 Td (WIDE) Tj ET", "/Font << /F1 5 0 R >>", [helvetica])
        same("words are kept apart", try pieces(from).map(\.text), ["Dear Member Smith", "WIDE"])
    }

    // What isn't seen or can't be read isn't offered, and what comes after it only where it is certain.
    do {
        let odd = latin("<< /Type /Font /Subtype /Type0 /BaseFont /Odd /Encoding /UniGB-UCS2-H /DescendantFonts [<< /Type /Font /Subtype /CIDFontType0 /BaseFont /Odd >>] >>")
        let from = page(
            "BT /F1 14 Tf 3 Tr 50 400 Td (Unseen) Tj 0 Tr 0 -30 Td (Seen) Tj /O 14 Tf 0 -30 Td <00410042> Tj /F1 14 Tf (lost) Tj 0 -30 Td (Found) Tj ET /OC /L BDC BT /F1 14 Tf 50 100 Td (Hidden layer) Tj ET EMC BT -1 0 0 1 300 50 Tm (Mirrored) Tj ET",
            "/Font << /F1 5 0 R /O 6 0 R >> /Properties << /L 7 0 R >>", [helvetica, odd, latin("<< /Type /OCG /Name (L) >>")], root: "/OCProperties << /OCGs [7 0 R] /D << /OFF [7 0 R] >> >>"
        )
        same("only what is certain", try pieces(from).map(\.text), ["Seen", "Found"])
    }

    // Fonts of two bytes with a table of their letters; the last letter's isn't in it.
    do {
        let map = "/CIDInit /ProcSet findresource begin 1 begincodespacerange <0000> <FFFF> endcodespacerange 1 beginbfchar <0003> <0020> endbfchar 2 beginbfrange <0010> <0012> <0061> <0020> <0021> [<00660069> <D83DDE00>] endbfrange"
        let font = latin("<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+Calibri /Encoding /Identity-H /ToUnicode 6 0 R /DescendantFonts [<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ABCDEF+Calibri /DW 500 /W [16 [400 600] 32 33 700] >>] >>")
        let from = page("BT /C 10 Tf 50 200 Td <0010001100120003002000210010> Tj 0 -40 Td <00100099> Tj ET", "/Font << /C 5 0 R >>", [font, stream("", map)]), all = try pieces(from)
        same("the letters of two bytes", all.map(\.text), ["abc fi😀a"])
        same("a font like it", all[0].font, .officeSans)
        near("how long they are", all[0].box.w, CGFloat(4 + 6 + 5 + 5 + 7 + 7 + 4))
        let half = try without(from, all[0].places, "wide")
        same("nothing of it is left", try pieces(half.pdf).count, 0)
    }

    // A font that swaps another shape in for a letter: its number isn't in the table, but what it is stands beside it.
    do {
        let map = "1 begincodespacerange <0000> <FFFF> endcodespacerange 1 beginbfrange <0010> <0012> <0061> endbfrange"
        let font = latin("<< /Type /Font /Subtype /Type0 /BaseFont /Inter /Encoding /Identity-H /ToUnicode 6 0 R /DescendantFonts [<< /Type /Font /Subtype /CIDFontType2 /BaseFont /Inter /DW 500 >>] >>")
        func say(_ open: String, _ close: String) -> PdfRaw { page("BT /C 10 Tf 50 200 Td <0010> Tj 5 0 Td \(open) <0099> Tj 5 0 Td <0098> Tj \(close) 5 0 Td <0011> Tj -15 -40 Td <00100012> Tj ET", "/Font << /C 5 0 R >>", [font, stream("", map)]) }
        let from = say("/Span << /ActualText (:-) >> BDC", "EMC"), all = try pieces(from)
        same("it is read from there, once", all.map(\.text), ["a:-b", "ac"])
        same("and belongs to its line", all[0].places.count, 4)
        near("which is as long as it looks", all[0].box.w, 20)
        let gone = try without(from, all[0].places, "swapped")
        check("nothing of it stays", try !everything(gone.file).contains("(:-)") && pieces(gone.pdf).map(\.text) == ["ac"])
        let list = page("BT /F1 10 Tf 50 200 Td /P /M0 BDC (Old) Tj EMC 0 -40 Td /P /M1 BDC (New) Tj EMC ET", "/Font << /F1 5 0 R >> /Properties << /M0 << /MCID 0 /ActualText (SECRET) >> /M1 6 0 R >>", [helvetica, latin("<< /MCID 1 /ActualText (kept) >>")])
        let left = try everything(without(list, pieces(list)[0].places, "listed").file)
        check("nor in the list of the page", !left.contains("SECRET") && left.contains("(kept)"))
        same("Hebrew that is told is read the right way", try pieces(say("/Span << /ActualText <FEFF05D005D105D2> >> BDC", "EMC")).map(\.text), ["bאבגa", "ac"])
        same("a line with letters that nothing explains isn't offered", try pieces(say("", "")).map(\.text), ["ac"])
        same("what can be read is", try pieces(page("BT /C 10 Tf 50 200 Td /Span << /ActualText (x) >> BDC <00100011> Tj EMC ET", "/Font << /C 5 0 R >>", [font, stream("", map)])).map(\.text), ["ab"])
    }

    // Letters that lean are as high as they stand, not as long as they are.
    do {
        let all = try pieces(page("BT /F1 1 Tf 30 0 9 10 50 200 Tm (Leaning) Tj ET", "/Font << /F1 5 0 R >>", [helvetica]))
        near("the size of leaning text", all[0].size, 10)
    }

    // Where the text is on pages that are turned and cut, counted as they are shown.
    for turn in [0, 90, 180, 270] {
        for corner in [(0, 0), (30, 50), (-20, -40)] {
            let (x, y) = corner, w = 300, h = 400
            let from = made([latin("<< /Type /Catalog /Pages 2 0 R >>"), latin("<< /Type /Pages /Count 1 /Kids [3 0 R] /MediaBox [-100 -100 700 900] >>"),
                latin("<< /Type /Page /Parent 2 0 R /Contents 4 0 R /Rotate \(turn) /CropBox [\(x) \(y) \(x + w) \(y + h)] /Resources << /Font << /F1 5 0 R >> >> >>"), stream("", "1 0 0 rg " + say("Movable", x + 60, y + 100, 20) + "0 g " + say("Staying", x + 60, y + 300, 20)), helvetica])
            let all = try pieces(from), name = "cut-\(turn)-\(x)"
            guard let one = all.first(where: { $0.text == "Movable" }) else { check("found on \(name)", false); continue }
            let before = try written(from, name + "-before"), after = try without(from, one.places, name), box = one.box.bounds
            if let old = Drawn(before.file, 0), let new = Drawn(after.file, 0) {
                let red = old.red.map { CGFloat($0) }
                check("the ink lies in its frame on \(name): \(red) in \(box)", red[0] >= box.minX - 2 && red[1] >= box.minY - 2 && red[2] <= box.maxX + 2 && red[3] <= box.maxY + 2 && red[2] - red[0] > 10)
                same("and is gone after it, on \(name)", new.red[2], 0)
                same("while the rest stays", (0..<old.height).allSatisfy { y in (0..<old.width).allSatisfy { x in old.dot(x, y)[0] != old.dot(x, y)[1] || old.dot(x, y) == new.dot(x, y) } }, true)
            }
        }
    }

    // iOS writes its bold text with a font of the weight 590 (0x24E), which its name gives in parts of 65,536.
    func system(_ weight: String) -> String { ".SFUI-Regular_wdth_opsz180000_GRAD_wght" + weight + "0000" }
    same("the system's bold text", [system("24E"), "ABCDEF+" + system("24E"), system("2BC")].map(EditPdfFont.isBold), [true, true, true])
    same("its regular and medium text", [system("190"), system("1FE")].map(EditPdfFont.isBold), [false, false])

    // Names of letters.
    same("letters by their names", ["A", "eacute", "Scaron", "uni20AC", "u1F600", "f_i", "one.alt", "quoteright", "gcommaaccent", "nbspace", "g12", "space"].map { EditPdfFont.letter($0) }, ["A", "é", "Š", "€", "😀", "fi", "1", "’", "ģ", " ", nil, " "])

    // ' and " begin a new line and set the spaces; what follows stays.
    do {
        let from = page("BT /F1 12 Tf 14 TL 50 300 Td (One) Tj (Two words) ' 3 1 (Three more words) \" (after) Tj T* (Last) Tj ET", "/Font << /F1 5 0 R >>", [helvetica])
        let all = try pieces(from), before = try written(from, "quotes")
        same("lines one below the other", all.map(\.text), ["One", "Two words", "Three more wordsafter", "Last"])
        let gone = try without(from, [[5], [6]], "quotes-gone")
        for one in ["after", "Last"] {
            if let was = word(one == "after" ? "wordsafter" : one, before.file), let now = word(one, gone.file) { check("“\(one)” keeps its line: \(was), \(now)", abs(was.y - now.y) < 0.05 && (one == "after" || abs(was.x - now.x) < 0.05)) }
        }
        let left = try pieces(gone.pdf)
        same("what is left of them", left.map(\.text), ["One", "after", "Last"])
        near("where the rest of the line stands", left[1].box.x - left[1].box.w / 2, all[2].box.x + all[2].box.w / 2 - left[1].box.w)
    }

    // What readers are told in the place of a text goes with it; the same drawing used twice loses it only once.
    do {
        let from = page(
            "/Span << /ActualText (SECRET) /MCID 1 >> BDC " + say("Shown", 50, 400) + "EMC /P << /ActualText (stays) >> BDC " + say("Other", 50, 350) + "EMC /X Do q 1 0 0 1 0 -100 cm /X Do Q", "/Font << /F1 5 0 R >> /XObject << /X 6 0 R >>",
            [helvetica, stream("/Type /XObject /Subtype /Form /BBox [0 0 400 500]", say("Twice", 50, 250) + say("Both", 200, 250))]
        )
        let all = try pieces(from)
        same("found twice", all.map(\.text), ["Shown", "Other", "Twice", "Both", "Twice", "Both"])
        let out = try without(from, all[0].places.union(all[2].places), "spoken"), inFile = try everything(out.file)
        same("only the first is gone", try pieces(out.pdf).map(\.text), ["Other", "Both", "Twice", "Both"])
        check("what was said of it is gone, too", !inFile.contains("SECRET") && inFile.contains("stays"))
    }

    // From right to left, however a program writes it.
    do {
        let map = "1 begincodespacerange <0000> <FFFF> endcodespacerange 1 beginbfrange <0001> <0004> [<05E9> <05DC> <05D5> <05DD>] endbfrange"
        let font = latin("<< /Type /Font /Subtype /Type0 /BaseFont /Arial /Encoding /Identity-H /ToUnicode 6 0 R /DescendantFonts [<< /Type /Font /Subtype /CIDFontType2 /BaseFont /Arial /DW 500 >>] >>")
        same("Hebrew written as it is seen", try pieces(page("BT /C 10 Tf 50 200 Td <0004000300020001> Tj ET", "/Font << /C 5 0 R >>", [font, stream("", map)])).map(\.text), ["שלום"])
        same("Hebrew written letter by letter", try pieces(page("BT /C 10 Tf 50 200 Td [<0001> 1000 <0002> 1000 <0003> 1000 <0004>] TJ ET", "/Font << /C 5 0 R >>", [font, stream("", map)])).map(\.text), ["שלום"])
    }

    // A scan is the page's paper; a mirrored picture is known as one; one in the text itself is found and taken out.
    do {
        let image = stream("/Type /XObject /Subtype /Image /Width 1 /Height 1 /BitsPerComponent 8 /ColorSpace /DeviceGray", "x")
        let from = page("q 400 0 0 500 0 0 cm /Im Do Q q -80 0 0 40 280 200 cm /Im Do Q q 50 0 0 50 20 20 cm BI /W 1 /H 1 /BPC 8 /CS /G ID x EI Q q 50 0 0 50 200 20 cm BI /W 8 /H 1 /IM true ID x EI Q", "/XObject << /Im 5 0 R >>", [image]), all = try pieces(from)
        same("the pictures on a scan", all.map { [$0.box.x, $0.box.y, $0.box.w, $0.box.h] }, [[240, 280, 80, 40], [45, 455, 50, 50]])
        same("one is mirrored", all.map(\.flipX), [true, false])
        let out = try without(from, all[1].places, "inline")
        same("the other is gone", try pieces(out.pdf).count, 1)
        let alone = try EditPdf(from)
        try alone.keepOnly(0, all[1].places.first!, most: 3000, measure: measure)
        same("one in the text itself, alone", alone.size(0), CGSize(width: 1, height: 1))
    }

    // Colours, and the one of an ink that only the page can show.
    do {
        let from = page(
            "/S cs 1 scn " + say("Ink", 50, 400) + "0 0 0 1 k " + say("Black", 50, 350) + "1 0 0 0 k " + say("Cyan", 50, 300) + "/I cs 0 0 1 sc " + say("Blue", 50, 250) + "q 1 0 0 rg Q " + say("Still blue", 50, 200),
            "/Font << /F1 5 0 R >> /ColorSpace << /S [/Separation /Own /DeviceRGB << /FunctionType 2 /Domain [0 1] /C0 [1 1 1] /C1 [0 1 0] /N 1 >>] /I [/ICCBased 6 0 R] >>", [helvetica, stream("/N 3", "profile")]
        )
        same("the colours", try pieces(from).map(\.colour), [green, .black, nil, Argb(0xFF00_00FF), Argb(0xFF00_00FF)])
    }

    // The colour of writing in a picture: the dots that differ most from the paper.
    do {
        func dots(_ all: [(Argb, Int)]) -> [UInt8] { all.flatMap { c, n in [[UInt8]](repeating: [UInt8(c.value >> 16 & 255), UInt8(c.value >> 8 & 255), UInt8(c.value & 255), 255], count: n).flatMap { $0 } } }
        let paper = Argb(0xFFF0_F0E8)
        same("blue ink", EditSmooth.ink(dots([(paper, 90), (Argb(0xFF80_80C0), 10), (Argb(0xFF10_20A0), 12)]), paper), Argb(0xFF10_20A0))
        same("nothing but paper", EditSmooth.ink(dots([(paper, 90), (Argb(0xFFE8_E8E0), 5)]), paper), .black)
    }
}
