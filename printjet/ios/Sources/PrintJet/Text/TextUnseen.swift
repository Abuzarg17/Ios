import Foundation

/**
 Puts text unseen on the pages of a PDF, in the places it was read at: the pages look and print as
 before, and can be searched, marked and copied. PrintJet for Android writes the same.
 */
enum TextUnseen {
    /**
     Writes the text of [pages], by page number from 0, into [pdf]. Unseen text that a page had goes;
     text that can be seen stays as it is.
     */
    static func write(_ pages: [Int: TextPage], in pdf: PdfRaw, step: () throws -> Void = {}) throws {
        let all = pdf.pages()
        var font: Int?
        for (n, text) in pages.sorted(by: { $0.key < $1.key }) where all.indices.contains(n) {
            try step()
            let (number, page) = all[n]
            var resources = page["Resources"].map { pdf[$0].dict } ?? [:]
            // What PrintJet wrote here before stands in streams of its own.
            var parts = pdf.streams(page).filter { pdf.decoded(pdf[$0])?.starts(with: mark) != true }
            if let look = Look.at(content(parts, pdf), resources, pdf), let left = look.left {
                parts = [.ref(pdf.add(pdf.packed([:], left)))]
                resources = look.resources(resources, pdf)
            }
            let words = words(text, pdf.place(page))
            if !words.isEmpty {
                let ours = font ?? addFont(pdf)
                font = ours
                // Resources are often shared with other pages: a copy is this page's own.
                var fonts = resources["Font"].map { pdf[$0].dict } ?? [:]
                fonts[name] = .ref(ours)
                resources["Font"] = .dict(fonts)
                // What a page draws may leave a changed state behind, so it stands between the two, and ends all that it begins.
                if let even = content(parts, pdf).flatMap(PdfReader.even) { parts = [.ref(pdf.add(pdf.packed([:], even)))] }
                parts = [.ref(pdf.add(PdfEntry(object: .dict([:]), stream: mark + Data("q\n".utf8))))] + parts + [.ref(pdf.add(pdf.packed([:], mark + Data("Q\n\(words)".utf8))))]
            }
            pdf[number].dict["Resources"] = .dict(resources)
            pdf[number].dict["Contents"] = .array(parts)
        }
    }

    /// Whether most of the text on a page of [pdf] can't be seen, as over a scan.
    static func isUnseen(_ page: [String: PdfObject], in pdf: PdfRaw) -> Bool {
        guard let look = Look.at(content(pdf.streams(page), pdf), page["Resources"].map { pdf[$0].dict } ?? [:], pdf) else { return false }
        return look.unseen > look.seen
    }

    private static let name = "PrintJetText"
    private static let mark = Data("%PrintJet text\n".utf8)

    private static func content(_ parts: [PdfObject], _ pdf: PdfRaw) -> Data? {
        var out = Data()
        for part in parts {
            guard let text = pdf.decoded(pdf[part]) else { return nil }
            out.append(text)
            out.append(10)
        }
        return out
    }

    // MARK: - What is there

    /// What a page or a drawing says, without its unseen text.
    private struct Look {
        /// How many bytes of text can be seen, and how many can't.
        var seen = 0, unseen = 0
        /// All but the unseen text; nil if there is none of it.
        var left: Data?
        /// The drawings with unseen text that it draws.
        var forms: [String: (dict: [String: PdfObject], look: Look)] = [:]

        /// Drawings in drawings: no more than this, in case one draws itself.
        private static let deepest = 8

        /// Nil if it is packed in a way that PrintJet doesn't know. [mode]: how text is written when it begins; 3 is unseen.
        static func at(_ content: Data?, _ resources: [String: PdfObject], _ pdf: PdfRaw, mode first: Int = 0, _ depth: Int = 0) -> Look? {
            guard let content else { return nil }
            let objects = resources["XObject"].map { pdf[$0].dict } ?? [:]
            var out = Look(), cuts: [(from: Int, to: Int, instead: Data)] = []
            var r = PdfReader(content), given: [PdfObject] = [], begin: Int?
            var mode = first, outer: [Int] = []
            while true {
                r.space()
                let at = r.at
                guard let item = r.next() else {
                    guard r.at < r.end else { break }
                    // A bracket that nothing opened.
                    r.at += 1
                    continue
                }
                begin = begin ?? at
                guard case .word(let what) = item else { given.append(item); continue }
                switch what {
                case "q": outer.append(mode)
                // Programs pass over one too many.
                case "Q": mode = outer.popLast() ?? mode
                case "Tr": mode = given.last?.int ?? mode
                case "ID": skipPicture(&r)
                case "Tj", "TJ", "'", "\"":
                    let bytes = (given.last?.array ?? given.suffix(1)).reduce(0) { $0 + ($1.bytes?.count ?? 0) }
                    guard mode == 3 else { out.seen += bytes; break }
                    out.unseen += bytes
                    // These two also begin the next line, and one of them says how far apart letters stand.
                    let gaps = given.count > 2 ? "\(given[0].number.map(PdfObject.digits) ?? "0") Tw \(given[1].number.map(PdfObject.digits) ?? "0") Tc " : ""
                    cuts.append((begin ?? at, r.at, Data((what == "'" ? "T*" : what == "\"" ? gaps + "T*" : "").utf8)))
                case "Do":
                    // Many scanning programs put the unseen text into a drawing that the page draws.
                    guard depth < deepest, let name = given.last?.name, let form = objects[name].map({ pdf[$0] }), form.dict["Subtype"]?.name == "Form",
                          let look = Look.at(pdf.decoded(form), form.dict["Resources"].map { pdf[$0].dict } ?? resources, pdf, mode: mode, depth + 1) else { break }
                    out.seen += look.seen
                    out.unseen += look.unseen
                    if look.left != nil { out.forms[name] = (form.dict, look) }
                default: break
                }
                given.removeAll(keepingCapacity: true)
                begin = nil
            }
            guard !cuts.isEmpty || !out.forms.isEmpty else { return out }
            var left = Data(), from = 0
            for cut in cuts {
                left.append(content[from..<cut.from])
                left.append(cut.instead)
                from = cut.to
            }
            left.append(content[from...])
            out.left = left
            return out
        }

        /// Past the bytes of a picture that stands in the content itself: up to "EI" between spaces.
        private static func skipPicture(_ r: inout PdfReader) {
            var at = r.at + 1
            while at + 1 < r.end {
                if r.data[at] == 69, r.data[at + 1] == 73, PdfReader.isSpace(r.data[at - 1]), at + 2 == r.end || PdfReader.isSpace(r.data[at + 2]),
                   // Not by chance within the picture: what follows is text.
                   r.data[(at + 2)..<min(r.end, at + 12)].allSatisfy({ PdfReader.isSpace($0) && $0 != 0 || (32...126).contains($0) }) {
                    r.at = at + 2
                    return
                }
                at += 1
            }
            r.at = r.end
        }

        /// [old] with the drawings that lost their unseen text. Others may use the same, so these are copies.
        func resources(_ old: [String: PdfObject], _ pdf: PdfRaw) -> [String: PdfObject] {
            guard !forms.isEmpty else { return old }
            var out = old, objects = old["XObject"].map { pdf[$0].dict } ?? [:]
            for (name, form) in forms {
                var dict = form.dict
                for key in ["Length", "Filter", "DecodeParms", "F", "DP"] { dict[key] = nil }
                if !form.look.forms.isEmpty { dict["Resources"] = .dict(form.look.resources(dict["Resources"].map { pdf[$0].dict } ?? old, pdf)) }
                objects[name] = .ref(pdf.add(pdf.packed(dict, form.look.left ?? Data())))
            }
            out["XObject"] = .dict(objects)
            return out
        }
    }

    // MARK: - What is written

    /// One run for each line, stretched to its width.
    private static func words(_ text: TextPage, _ place: PdfPlace) -> String {
        let (w, h) = (place.shown.width, place.shown.height)
        var out = ""
        for line in text.placed {
            // A code has two bytes: signs beyond that, such as pictures, have none.
            let units = String(String.UnicodeScalarView(line.text.unicodeScalars.filter { $0.value < 0x10000 && $0.properties.generalCategory != .control }))
            // A cell is higher than its text.
            let size = line.fills ? line.box.height * h : min(line.box.height * h * 0.8, 14), width = line.box.width * w
            guard !units.isEmpty, size > 0, width > 0 else { continue }
            let wide = 100 * width / (Double(units.utf16.count) * size * Double(letter) / 1000)
            // Upright as the page is shown, however it is stored; the baseline is a fifth above the bottom.
            let at = PdfMatrix(x: line.box.left * w, y: h - line.box.bottom * h + size * 0.2).then(place.fromShown)
            out += "/\(name) \(PdfObject.digits(size)) Tf \(PdfObject.digits(line.fills ? wide : min(wide, 100))) Tz \(at.words.dropLast(2))Tm <"
            for unit in TextBidi.seen(units).utf16 { out += String(format: "%04X", Int(unit)) }
            out += "> Tj\n"
        }
        return out.isEmpty ? "" : "BT 3 Tr\n" + out + "ET\n"
    }

    /// The width of every letter of the font, in thousandths of its size.
    private static let letter = 500

    /// Nothing is ever drawn with this font, so it has no letters: each code of two bytes is a UTF-16
    /// unit, and its map tells programs so, which is what searching, marking and copying use.
    private static func addFont(_ pdf: PdfRaw) -> Int {
        let descriptor: PdfObject = .dict([
            "Type": .name("FontDescriptor"), "FontName": .name(name), "Flags": .int(4), "FontBBox": .array([.int(0), .int(-200), .int(letter), .int(800)]),
            "ItalicAngle": .int(0), "Ascent": .int(800), "Descent": .int(-200), "CapHeight": .int(700), "StemV": .int(80),
        ])
        let letters: PdfObject = .dict([
            "Type": .name("Font"), "Subtype": .name("CIDFontType2"), "BaseFont": .name(name),
            "CIDSystemInfo": .dict(["Registry": .text("Adobe"), "Ordering": .text("Identity"), "Supplement": .int(0)]),
            "FontDescriptor": .ref(pdf.add(PdfEntry(object: descriptor))), "DW": .int(letter), "CIDToGIDMap": .name("Identity"),
        ])
        return pdf.add(PdfEntry(object: .dict([
            "Type": .name("Font"), "Subtype": .name("Type0"), "BaseFont": .name(name), "Encoding": .name("Identity-H"),
            "DescendantFonts": .array([.ref(pdf.add(PdfEntry(object: letters)))]), "ToUnicode": .ref(pdf.add(pdf.packed([:], Data(map.utf8)))),
        ])))
    }

    /// Every code is the UTF-16 unit itself.
    private static let map: String = {
        var out = "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
            + "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n"
        // One range for each first byte, as none may go across it, and at most 100 in a block. D8 to DF are no letters on their own.
        let firsts = (0...255).filter { !(0xD8...0xDF).contains($0) }
        for from in stride(from: 0, to: firsts.count, by: 100) {
            let block = firsts[from..<min(from + 100, firsts.count)]
            out += "\(block.count) beginbfrange\n" + block.map { String(format: "<%02X00> <%02XFF> <%02X00>\n", $0, $0, $0) }.joined() + "endbfrange\n"
        }
        return out + "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n"
    }()
}
