import Foundation

/// What draws for the PDFs of the Pages tool; the checks have one of their own.
struct PagesPress {
    var setter: PagesSetter
    /// A PDF with a page for each of these, and nothing but the lines on it.
    var words: ([(lines: [PagesLine], page: PdfSize)]) throws -> PdfRaw
    /// A PDF of one page of this size with the watermark on it.
    var mark: (PagesMark, PdfSize) throws -> PdfRaw
    var sheet: (PagesSheet) throws -> PdfPicture
}

/**
 Reads and writes the PDFs of the Pages tool. A page stays the page it was, with its text, links and
 pictures: it is turned, cut and put in its place, not drawn again. Numbers, footer and papers come
 off when a PDF is opened, so that they can be changed, and are right after pages have moved. Slow:
 off the main thread.
 */
enum PagesFile {
    /// What a PDF has.
    struct Found {
        /// Each page's size as shown.
        var pages: [PdfSize]
        var numbers: PagesNumbers?
        var footer: PagesFooter?
        var backs: [Int: PagesBack] = [:]
        var mark: PagesMark?
        var isMixed = false
        /// The PDF without them; nil if there was nothing to take off.
        var bare: PdfRaw?
    }

    /// With [unmark], PrintJet's watermarks come off, too.
    static func read(_ from: PdfRaw, unmark: Bool = false) throws -> Found {
        let pdf = try PdfBinder.bind([from], from.pages().indices.map { PagePlan(page: $0) }, .first), pages = pdf.pages()
        var found = Found(pages: pages.map { pdf.place($0.dict).shown })
        let marks = Set(pages.flatMap { pdf.watermarks(on: $0.number) }.compactMap(PagesMark.init))
        found.mark = marks.count == 1 ? marks.first.flatMap { $0.isEverywhere ? $0 : nil } : nil
        found.isMixed = !marks.isEmpty && found.mark == nil
        // Another app may have written some pages anew, with their numbers in them. Then all pages keep theirs.
        let ours = pages.map(\.number).filter(pdf.isDressed), isOurs = !ours.isEmpty && ours.allSatisfy(pdf.isAsDressed)
        if isOurs {
            for (i, page) in pages.enumerated() {
                guard let note = PagesNote(pdf.undress(page.number)) else { continue }
                found.numbers = found.numbers ?? note.numbers
                found.footer = found.footer ?? note.footer
                found.backs[i] = note.back
            }
        }
        let isBare = unmark && !marks.isEmpty
        if isBare { pages.forEach { pdf.removeWatermarks(on: $0.number) } }
        found.bare = isOurs || isBare ? pdf : nil
        return found
    }

    /// The PDFs that pages come from, each read once for all that is made of them.
    final class Sources {
        private var open: [URL: PdfRaw] = [:]

        func callAsFunction(_ file: URL) throws -> PdfRaw {
            if let there = open[file] { return there }
            let new = try PdfRaw(file)
            open[file] = new
            return new
        }
    }

    /**
     The PDF of [edit]. With [isPart] it is a document of its own that holds what belongs to its
     pages, and nothing else of the one they are from: no chapters, attachments or description.
     */
    static func make(_ edit: PagesEdit, isPart: Bool = false, from sources: Sources = Sources(), _ press: PagesPress, step: () throws -> Void = {}) throws -> PdfRaw {
        var files = isPart ? [] : [edit.base], places: [URL: Int] = isPart ? [:] : [edit.base: 0]
        let plan = edit.pages.map { p -> PagePlan in
            let from = p.source
            if places[from.file] == nil {
                places[from.file] = files.count
                files.append(from.file)
            }
            let crop = p.crop.flatMap { $0.flat == nil ? $0.box : nil }
            return PagePlan(file: places[from.file] ?? 0, page: from.index, crop: crop, turn: p.turn, paper: p.size?.like(p.cut), fit: p.fit)
        }
        let new = try PdfBinder.bind(files.map(sources.callAsFunction), plan, isPart ? .nothing : .first, step: step)
        let numbers = new.pages().map(\.number)
        try mark(new, numbers, edit, press)
        try dress(new, numbers, edit, press, step)
        return new
    }

    /// Pages from elsewhere get the document's watermark in place of their own.
    private static func mark(_ pdf: PdfRaw, _ numbers: [Int], _ edit: PagesEdit, _ press: PagesPress) throws {
        guard !edit.mixed else { return }
        var drawings: [(size: PdfSize, number: Int)] = []
        for (n, page) in zip(numbers, edit.pages) where page.part.file != edit.base {
            pdf.removeWatermarks(on: n)
            guard let mark = edit.mark else { continue }
            let size = pdf.place(pdf[n].dict).shown
            if !drawings.contains(where: { $0.size == size }) { drawings.append((size, try pdf.drawing(of: press.mark(mark, size), watermark: mark.note))) }
            if let drawing = drawings.first(where: { $0.size == size }) { pdf.draw(drawing.number, over: n) }
        }
    }

    private static func dress(_ pdf: PdfRaw, _ numbers: [Int], _ edit: PagesEdit, _ press: PagesPress, _ step: () throws -> Void) throws {
        guard edit.numbers != nil || edit.footer != nil || edit.pages.contains(where: { $0.back != nil }) else { return }
        // Pages with the same words share them, and all have their letters from one place.
        var drawn: [(lines: [PagesLine], page: PdfSize)] = [], known: [[PagesLine]: [Int]] = [:], places: [Int?] = []
        let sizes = numbers.map { pdf.place(pdf[$0].dict).shown }
        for (i, size) in sizes.enumerated() {
            try step()
            let lines = press.setter.on(i, of: numbers.count, size, edit.numbers, edit.footer).lines
            if lines.isEmpty {
                places.append(nil)
            } else if let there = known[lines]?.first(where: { drawn[$0].page == size }) {
                places.append(there)
            } else {
                known[lines, default: []].append(drawn.count)
                places.append(drawn.count)
                drawn.append((lines, size))
            }
        }
        let words = drawn.isEmpty ? [] : try pdf.drawings(of: press.words(drawn), step)
        var sheets: [PagesSheet: Int] = [:]
        for (i, n) in numbers.enumerated() {
            try step()
            let back = edit.pages[i].back, note = PagesNote(numbers: edit.numbers, footer: edit.footer, back: back)
            guard !note.isEmpty else { continue }
            var paper: PdfPaper?
            switch back {
            case .plain(let c): paper = .plain(c.red, c.green, c.blue)
            case .sheet(let sheet):
                let picture = try sheets[sheet] ?? pdf.add(press.sheet(sheet))
                sheets[sheet] = picture
                paper = .picture(picture, PagesPapers.cover(sizes[i]))
            case nil: break
            }
            pdf.dress(n, note: note.text, paper: paper, words: places[i].map { words[$0] })
        }
    }

    // MARK: - New pages

    /// A PDF of one page, empty or with a picture that fills it. [turn]: how far clockwise the picture has to be turned to stand upright.
    static func page(_ shown: PdfSize, _ picture: PdfPicture? = nil, turn: Int = 0) -> PdfRaw {
        let pdf = PdfRaw(), size = turn % 180 == 0 ? shown : PdfSize(width: shown.height, height: shown.width)
        var page: [String: PdfObject] = ["Type": .name("Page"), "MediaBox": PdfBox(x0: 0, y0: 0, x1: size.width, y1: size.height).object, "Resources": .dict([:])]
        if let picture {
            page["Resources"] = .dict(["XObject": .dict(["Im": .ref(pdf.add(picture))])])
            page["Contents"] = .ref(pdf.add(pdf.packed([:], Data("q \(PdfMatrix(a: size.width, d: size.height).words) /Im Do Q".utf8))))
        }
        if turn != 0 { page["Rotate"] = .int(turn) }
        let number = pdf.add(PdfEntry(object: .null)), tree = pdf.add(PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array([.ref(number)]), "Count": .int(1)])))
        page["Parent"] = .ref(tree)
        pdf[number] = PdfEntry(object: .dict(page))
        pdf.trailer["Root"] = .ref(pdf.add(PdfEntry(object: .dict(["Type": .name("Catalog"), "Pages": .ref(tree)]))))
        return pdf
    }

    /// A JPEG without what the camera wrote into it, such as the place where it was taken: that is of no use in a PDF, and nobody would look for it there. Nil if it can't be read.
    static func bare(_ jpeg: Data) -> Data? {
        let d = [UInt8](jpeg)
        guard d.count > 4, d[0] == 0xFF, d[1] == 0xD8 else { return nil }
        var out = Data([0xFF, 0xD8]), i = 2
        while i + 4 <= d.count, d[i] == 0xFF {
            let kind = d[i + 1], end = i + 2 + Int(d[i + 2]) << 8 + Int(d[i + 3])
            // From here on it is the picture itself.
            if kind == 0xDA { return out + d[i...] }
            guard kind != 0xFF, end > i + 3, end <= d.count else { return nil }
            // EXIF and XMP, and what Photoshop notes.
            if kind != 0xE1, kind != 0xED { out += d[i..<end] }
            i = end
        }
        return nil
    }

    /// The page for a picture: its own shape, as large as fits on A4.
    static func size(for picture: PdfSize) -> PdfSize {
        let paper = PagesSize.a4.like(picture), k = min(paper.width / picture.width, paper.height / picture.height)
        return PdfSize(width: picture.width * k, height: picture.height * k)
    }
}

private extension PdfRaw {
    /// What each page of [other] draws, as a drawing for this PDF. What these pages share, such as their letters, is there once.
    func drawings(of other: PdfRaw, _ step: () throws -> Void) throws -> [Int] {
        let mover = PdfMover(other, self)
        mover.leaveOthers()
        let numbers = try mover.pages.map { page in
            guard let content = other.content(page.dict) else { throw OddPdf() }
            var dict: [String: PdfObject] = ["Type": .name("XObject"), "Subtype": .name("Form"), "BBox": other.place(page.dict).box.object, "Resources": mover.move(page.dict["Resources"] ?? .dict([:]))]
            if let group = page.dict["Group"] { dict["Group"] = mover.move(group) }
            return add(packed(dict, content))
        }
        try mover.finish(step)
        return numbers
    }
}
