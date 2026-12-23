import Foundation

/// What replaces the white of a page.
enum PdfPaper {
    /// Red, green and blue, each 0 to 1.
    case plain(Double, Double, Double)
    /// A picture in the PDF, by its number, and where it lies: in points from the left lower corner of the page as shown.
    case picture(Int, PdfBox)
}

/**
 What PrintJet puts on pages: drawings of their own, with a note by which they are found again, to
 change them or to take them off. PrintJet for Android writes and reads the same notes. All this is
 for a PDF from PdfBinder: there each page has its own list of what it draws with.
 */
extension PdfRaw {
    /// In a watermark's drawing: how it was set up.
    private static let watermark = "PrintJetWatermark"
    /// In a page: its numbers, footer and paper. Their drawings stand between two comments.
    private static let dress = "PrintJetPages"
    private static let begin = Data("%PrintJet begin\n".utf8), end = Data("\n%PrintJet end\n".utf8)

    /// A picture for pages to draw.
    func add(_ picture: PdfPicture) -> Int {
        let space = picture.parts == 1 ? "DeviceGray" : picture.parts == 4 ? "DeviceCMYK" : "DeviceRGB"
        let dict: [String: PdfObject] = ["Type": .name("XObject"), "Subtype": .name("Image"), "Width": .int(picture.width), "Height": .int(picture.height), "BitsPerComponent": .int(8), "ColorSpace": .name(space)]
        return add(picture.isJpeg ? PdfEntry(object: .dict(dict.merging(["Filter": .name("DCTDecode")]) { a, _ in a }), stream: picture.data) : packed(dict, picture.data))
    }

    /// What the first page of [other] draws, as a drawing for this PDF, its left lower corner at 0.
    func drawing(of other: PdfRaw, watermark: String? = nil) throws -> Int {
        let mover = PdfMover(other, self)
        mover.leaveOthers()
        guard let page = mover.pages.first?.dict, let content = other.content(page) else { throw OddPdf() }
        let box = other.place(page).box
        var dict: [String: PdfObject] = ["Type": .name("XObject"), "Subtype": .name("Form"), "BBox": box.object, "Resources": mover.move(page["Resources"] ?? .dict([:]))]
        if box.x0 != 0 || box.y0 != 0 { dict["Matrix"] = PdfMatrix(x: -box.x0, y: -box.y0).object }
        if let group = page["Group"] { dict["Group"] = mover.move(group) }
        if let watermark { dict[Self.watermark] = .text(watermark) }
        let number = add(packed(dict, content))
        try mover.finish {}
        return number
    }

    /// Draws it over all that page [n] has; it was made for the page as it is shown.
    func draw(_ drawing: Int, over n: Int) {
        even(n)
        let name = name(drawing, "PJMark", on: n)
        wrap(n, Data("q\n".utf8), Data("\nQ\nq \(place(self[n].dict).fromShown.words) /\(name) Do Q\n".utf8))
    }

    /// Puts a drawing on the page's own list; pages often share theirs.
    private func name(_ drawing: Int, _ wanted: String, on n: Int, always: Bool = false) -> String {
        var resources = self[self[n].dict["Resources"] ?? .null].dict
        var objects = self[resources["XObject"] ?? .null].dict
        var name = wanted, i = 2
        while !always, objects[name] != nil {
            name = "\(wanted)\(i)"
            i += 1
        }
        objects[name] = .ref(drawing)
        resources["XObject"] = .dict(objects)
        self[n].dict["Resources"] = .dict(resources)
        return name
    }

    /// What a page draws may leave a changed state behind, so it stands between the two. First it has to be `even`.
    private func wrap(_ n: Int, _ before: Data, _ after: Data) {
        let old = streams(self[n].dict)
        self[n].dict["Contents"] = .array([.ref(add(packed([:], before)))] + old + [.ref(add(packed([:], after)))])
    }

    /// The same drawing once more as a note, if [box] of the page has fields or notes on it: they lie over all that a page draws.
    func lift(_ drawing: Int, over n: Int) {
        guard let own = box(self[drawing].dict["BBox"]) else { return }
        let place = place(self[n].dict), old = self[n].dict["Annots"].flatMap { self[$0].object.array } ?? []
        let numbers = list(self[drawing].dict["Matrix"]).compactMap(\.number)
        let there = numbers.count == 6 ? PdfMatrix(a: numbers[0], b: numbers[1], c: numbers[2], d: numbers[3], x: numbers[4], y: numbers[5]) : PdfMatrix()
        let matrix = there.then(place.fromShown), at = matrix(own)
        let covers = old.contains { note in
            let dict = self[note].dict
            // Hidden ones and those without a look don't cover anything; a link is only a place to tap.
            guard dict["Subtype"]?.name != "Popup", dict["Subtype"]?.name != "Link", (dict["F"].flatMap { self[$0].object.int } ?? 0) & 2 == 0, let rect = box(dict["Rect"]) else { return false }
            return rect.within(at) != nil
        }
        guard covers else { return }
        var look = self[drawing]
        look.dict["Matrix"] = matrix.object
        // 4: printed, 64 and 128: nobody moves it by accident.
        let note = add(PdfEntry(object: .dict([
            "Type": .name("Annot"), "Subtype": .name("Stamp"), "Rect": at.object, "F": .int(4 | 64 | 128), "P": .ref(n), "AP": .dict(["N": .ref(add(look))]),
        ])))
        self[n].dict["Annots"] = .array(old + [.ref(note)])
    }

    // MARK: - Watermarks

    /// How the watermarks on page [n] were set up.
    func watermarks(on n: Int) -> [String] {
        var out: [String] = []
        eachDrawing(self[n].dict["Resources"]) { _, dict in if let said = dict[Self.watermark].flatMap({ self[$0].object.text }) { out.append(said) } }
        return out
    }

    /// Takes PrintJet's watermarks off page [n], and off no other: pages share these drawings, so this one gets empty ones in their place.
    func removeWatermarks(on n: Int) {
        var known: [Int: Int] = [:]
        if let bare = unmarked(self[n].dict["Resources"], &known) { self[n].dict["Resources"] = bare }
    }

    /// [resources] without a watermark in any of their drawings; nil if there is none. [known]: the drawings seen, and what stands in their place.
    private func unmarked(_ resources: PdfObject?, _ known: inout [Int: Int], _ depth: Int = 0) -> PdfObject? {
        guard let resources, depth < 12 else { return nil }
        var all = self[resources].dict, objects = self[all["XObject"] ?? .null].dict, states = self[all["ExtGState"] ?? .null].dict, found = false
        func bare(_ drawing: PdfObject) -> PdfObject? {
            guard let n = drawing.ref else { return nil }
            if let there = known[n] { return there == n ? nil : .ref(there) }
            known[n] = n
            var entry = self[n]
            if entry.dict[Self.watermark] != nil {
                entry = PdfEntry(object: .dict(["Type": .name("XObject"), "Subtype": .name("Form"), "BBox": .array([.int(0), .int(0), .int(1), .int(1)])]), stream: Data())
            } else if let own = unmarked(entry.dict["Resources"], &known, depth + 1) { entry.dict["Resources"] = own } else { return nil }
            let new = add(entry)
            known[n] = new
            return .ref(new)
        }
        for (name, drawing) in objects {
            guard let new = bare(drawing) else { continue }
            objects[name] = new
            found = true
        }
        // The paper behind a page has the page once more, as its mask.
        for (name, state) in states {
            var dict = self[state].dict, mask = self[dict["SMask"] ?? .null].dict
            guard let new = mask["G"].flatMap(bare) else { continue }
            mask["G"] = new
            dict["SMask"] = .dict(mask)
            states[name] = .dict(dict)
            found = true
        }
        guard found else { return nil }
        if !objects.isEmpty { all["XObject"] = .dict(objects) }
        if !states.isEmpty { all["ExtGState"] = .dict(states) }
        return .dict(all)
    }

    /// Every drawing, also one inside another: a page on another paper is one drawing.
    private func eachDrawing(_ resources: PdfObject?, _ work: (Int, [String: PdfObject]) -> Void) {
        var todo = [resources], seen: Set<Int> = []
        while let next = todo.popLast() {
            for object in (next.flatMap { self[$0].dict["XObject"] }.map { self[$0].dict } ?? [:]).values {
                guard let n = object.ref, seen.insert(n).inserted else { continue }
                let dict = self[n].dict
                work(n, dict)
                todo.append(dict["Resources"])
            }
        }
    }

    // MARK: - Numbers, footer and paper

    /// Puts them on page [n], with [note] on how they were set up. [words] is a drawing for the page as it
    /// is shown; the paper shows where the page is white, or nearly so. The note is one line.
    /// See `isBroken` for a page that can't be read.
    func dress(_ n: Int, note: String, paper: PdfPaper?, words: Int?) {
        even(n)
        let m = place(self[n].dict).fromShown.words
        var after = "Q\n"
        if let paper {
            if let behind = behind(n, paper) { after += "q /\(name(behind, "PJBack", on: n, always: true)) Do Q\n" } else { isBroken = true }
        }
        if let words { after += "q \(m) /\(name(words, "PJStamp", on: n, always: true)) Do Q\n" }
        wrap(n, Self.begin + Data("%\(note)\nq\n".utf8) + Self.end, Self.begin + Data(after.utf8) + Self.end)
        self[n].dict[Self.dress] = .text(note)
    }

    /// The paper lies over the page, but shows only where the page is bright: the page itself, drawn as a
    /// mask, says where. So the text under it stays text.
    private func behind(_ n: Int, _ paper: PdfPaper) -> Int? {
        let page = self[n].dict, place = place(page), box = place.box
        guard let content = content(page) else { return nil }
        let all = [box.x0, box.y0, box.width, box.height].map(PdfObject.digits).joined(separator: " ")
        var mask = Data("q 1 1 1 rg \(all) re f Q\nq\n".utf8)
        mask.append(content)
        mask.append(Data("\nQ".utf8))
        let form: [String: PdfObject] = ["Type": .name("XObject"), "Subtype": .name("Form"), "BBox": box.object]
        let look = add(packed(form.merging(["Resources": page["Resources"] ?? .dict([:]), "Group": .dict(["S": .name("Transparency"), "CS": .name("DeviceRGB"), "I": .bool(true)])]) { a, _ in a }, mask))
        func flat(_ v: Int) -> PdfObject { .dict(["FunctionType": .int(2), "Domain": .array([.int(0), .int(1)]), "N": .int(1), "C0": .array([.int(v)]), "C1": .array([.int(v)])]) }
        let bright: PdfObject = .dict(["FunctionType": .int(3), "Domain": .array([.int(0), .int(1)]), "Bounds": .array([.number(Self.bright)]), "Encode": .array([.int(0), .int(1), .int(0), .int(1)]), "Functions": .array([flat(0), flat(1)])])
        let state: PdfObject = .dict(["Type": .name("ExtGState"), "SMask": .dict(["Type": .name("Mask"), "S": .name("Luminosity"), "G": .ref(look), "TR": bright])])
        var resources: [String: PdfObject] = ["ExtGState": .dict(["S": state])], draws: String
        switch paper {
        case .plain(let r, let g, let b): draws = "\([r, g, b].map(PdfObject.digits).joined(separator: " ")) rg \(all) re f"
        case .picture(let number, let at):
            // Not from inside another drawing: some programs would use the mask once more there, in the wrong place.
            resources["XObject"] = .dict(["P": .ref(number)])
            draws = "\(PdfMatrix(a: at.width, d: at.height, x: at.x0, y: at.y0).then(place.fromShown).words) /P Do"
        }
        return add(packed(form.merging(["Resources": .dict(resources)]) { a, _ in a }, Data("/S gs \(draws)".utf8)))
    }

    /// As bright as this counts as the page's paper; the same as on Android.
    static let bright = 0.9

    /// How they were set up. PDFKit, which writes PDFs with a password, may leave out what it doesn't know of a page, so the note stands among the drawings, too.
    private func note(on n: Int) -> String? {
        let page = self[n].dict
        if let said = page[Self.dress].flatMap({ self[$0].object.text }) { return said }
        for part in streams(page) {
            // It may also have made one drawing of all, or put something before them.
            guard let text = decoded(self[part]), let said = text.range(of: Self.begin + Data("%".utf8)) else { continue }
            return String(decoding: text[said.upperBound...].prefix { $0 != 10 && $0 != 13 }, as: UTF8.self)
        }
        return nil
    }

    func isDressed(_ n: Int) -> Bool { note(on: n) != nil }

    /// Another app may have written the page anew, with its numbers in it: then they can't be told from the rest.
    func isAsDressed(_ n: Int) -> Bool {
        isDressed(n) && streams(self[n].dict).reduce(0) { $0 + (decoded(self[$1]).map { Self.count(Self.begin, in: $0) } ?? 0) } >= 2
    }

    private static func count(_ what: Data, in text: Data) -> Int {
        var n = 0, at = 0
        while let found = text.range(of: what, in: at..<text.count) {
            n += 1
            at = found.upperBound
        }
        return n
    }

    /// Takes off what `dress` put on page [n], and gives back its note.
    func undress(_ n: Int) -> String? {
        guard isAsDressed(n) else { return nil }
        let page = self[n].dict, note = note(on: n)
        var left: [PdfObject] = []
        for part in streams(page) {
            guard var text = decoded(self[part]), text.range(of: Self.begin) != nil else {
                left.append(part)
                continue
            }
            while let from = text.range(of: Self.begin), let to = text.range(of: Self.end, in: from.lowerBound..<text.count) { text = Data(text[..<from.lowerBound] + text[to.upperBound...]) }
            if text.contains(where: { !PdfReader.isSpace($0) }) { left.append(.ref(add(packed([:], text)))) }
        }
        var resources = self[page["Resources"] ?? .null].dict
        var objects = self[resources["XObject"] ?? .null].dict
        for name in ["PJStamp", "PJBack"] { objects[name] = nil }
        resources["XObject"] = objects.isEmpty ? nil : .dict(objects)
        self[n].dict["Resources"] = .dict(resources)
        self[n].dict["Contents"] = .array(left)
        self[n].dict[Self.dress] = nil
        return note
    }
}
