import Foundation

/// A page that becomes a picture, given by its place in the document, counted from 0.
struct EditCovered {
    var page: Int
    /// All that is to be seen on it, as it is shown.
    var picture: PdfPicture
    /// What was covered, in points from the left upper corner of the page as shown.
    var covers: [CGRect]
}

/**
 A PDF that objects are written into. A page with Hide or Blur gets a picture in the place of all it
 had, so that what is covered is really gone, and every other trace of that page's words leaves the
 file: its fields and comments, what screen readers read, its bookmark's title, drawings that other
 pages list but don't use, and what is attached to or said about the whole document. PdfRaw then
 writes only what something still leads to. Off the main thread.
 */
final class EditPdf {
    let pdf: PdfRaw
    /// The numbers of the pages, in their order.
    let pages: [Int]

    /// The file given stays as it is. [only]: this one of its pages, for the screen.
    init(_ from: PdfRaw, only: Int? = nil, step: () throws -> Void = {}) throws {
        pdf = try PdfBinder.bind([from], only.map { [PagePlan(page: $0)] } ?? from.pages().indices.map { PagePlan(page: $0) }, .first, step: step)
        pages = pdf.pages().map(\.number)
    }

    /// How large the page is shown, in points.
    func size(_ page: Int) -> CGSize { CGSize(width: place(page).shown.width, height: place(page).shown.height) }

    private func place(_ page: Int) -> PdfPlace { pdf.place(pdf[pages[page]].dict) }

    // MARK: - Objects

    /// Draws each page of [sheets] over the page of this PDF that [on] says. They were made as large as those are shown.
    func draw(_ sheets: PdfRaw, on: [Int]) throws {
        let mover = PdfMover(sheets, pdf)
        mover.leaveOthers()
        guard mover.pages.count == on.count else { throw OddPdf() }
        for (sheet, page) in zip(mover.pages, on) {
            guard let content = sheets.content(sheet.dict) else { throw OddPdf() }
            var form: [String: PdfObject] = ["Type": .name("XObject"), "Subtype": .name("Form"), "BBox": sheets.place(sheet.dict).box.object, "Resources": mover.move(sheet.dict["Resources"] ?? .dict([:]))]
            if let group = sheet.dict["Group"] { form["Group"] = mover.move(group) }
            pdf.draw(pdf.add(pdf.packed(form, content)), over: pages[page])
        }
        try mover.finish { try Task.checkCancellation() }
    }

    // MARK: - The page's own text and pictures

    private static func unread() -> LibraryError { LibraryError("PrintJet can't change this page's own text.") }

    /// What page [page] has itself.
    func content(_ page: Int, measure: @escaping EditContent.Measure) throws -> EditContent { try EditContent(pdf, pages[page], page: page, measure: measure) }

    /// Takes the commands at [places] out of a page; what follows them stays where it is.
    func takeOut(_ page: Int, _ places: Set<EditPlace>, measure: @escaping EditContent.Measure) throws {
        guard !places.isEmpty else { return }
        let n = pages[page], moves = try content(page, measure: measure).moves
        guard let old = pdf.content(pdf[n].dict) else { throw Self.unread() }
        // Pages can share their lists: this page gets its own.
        var resources = pdf[n].dict["Resources"].map { pdf[$0].dict } ?? [:]
        let new = try without(places, old, &resources, moves, [])
        pdf[n].dict["Contents"] = .ref(pdf.add(pdf.packed([:], new)))
        pdf[n].dict["Resources"] = .dict(resources)
    }

    /// What readers are told in the place of what is drawn.
    private static let said = ["ActualText", "Alt", "E"]

    private func without(_ places: Set<EditPlace>, _ content: Data, _ resources: inout [String: PdfObject], _ moves: [EditPlace: Double], _ path: EditPlace) throws -> Data {
        var own = resources, edits: [(at: Range<Int>, new: String)] = [], n = -1, problem: (any Error)?
        /// The parts around what is taken out.
        var marked: [(at: Range<Int>, all: [PdfObject], hit: Bool)] = []
        /// A name that isn't in this list yet.
        func add(_ kind: String, _ one: PdfObject) -> String {
            var list = own[kind].map { pdf[$0].dict } ?? [:], i = 0
            while list["PJ\(i)"] != nil { i += 1 }
            list["PJ\(i)"] = one
            own[kind] = .dict(list)
            return "/PJ\(i)"
        }
        func close() {
            guard let last = marked.popLast(), last.hit, last.all.count == 2, let tag = last.all[0].name, let dict = last.all[1].dict ?? last.all[1].name.flatMap({ name in own["Properties"].flatMap { pdf[$0].dict[name] }.map { pdf[$0].dict } }) else { return }
            // It could say what has gone.
            let kept = dict.filter { !Self.said.contains($0.key) }
            if kept.count < dict.count { edits.append((last.at, "/\(tag.allSatisfy { $0.isLetter && $0.isASCII } ? tag : "Span") \(add("Properties", .dict(kept))) BDC")) }
        }
        EditCommands(content).eachWithPlace { command, all, at in
            n += 1
            let here = path + [n]
            if command == "BDC" || command == "BMC" { marked.append((at, all, false)) } else if command == "EMC" { close() }
            let isInside = places.contains { $0.count > here.count && $0.starts(with: here) }
            guard isInside || places.contains(here) else { return true }
            for i in marked.indices { marked[i].hit = true }
            do {
                if isInside {
                    guard let name = all.first?.name, let old = own["XObject"].flatMap({ pdf[$0].dict[name] }).map({ pdf[$0] }), let inner = pdf.decoded(old) else { throw Self.unread() }
                    var dict = old.dict.filter { !["Length", "Filter", "DecodeParms", "F"].contains($0.key) }, new: Data
                    if var list = dict["Resources"].map({ pdf[$0].dict }) {
                        new = try without(places, inner, &list, moves, here)
                        dict["Resources"] = .dict(list)
                    } else { new = try without(places, inner, &own, moves, here) }
                    edits.append((at, add("XObject", .ref(pdf.add(pdf.packed(dict, new)))) + " Do"))
                } else if ["Tj", "TJ", "'", "\""].contains(command) {
                    guard let by = moves[here] else { throw Self.unread() }
                    let v = all.compactMap(\.number).map(PdfObject.digits)
                    // These set the spaces and begin a new line first.
                    edits.append((at, (command == "\"" && v.count == 2 ? "\(v[0]) Tw \(v[1]) Tc " : "") + (command == "'" || command == "\"" ? "T* " : "") + "[\(PdfObject.digits(by))] TJ"))
                } else { edits.append((at, "")) }
            } catch { problem = error }
            return problem == nil
        }
        if let problem { throw problem }
        while !marked.isEmpty { close() }
        var out = Data(), from = 0
        for one in edits.sorted(by: { $0.at.lowerBound < $1.at.lowerBound }) {
            out.append(content.subdata(in: from..<one.at.lowerBound))
            out.append(Data(" \(one.new) ".utf8))
            from = one.at.upperBound
        }
        out.append(content.subdata(in: from..<content.count))
        // Drawings that nothing uses any more would stay in the file if they were still listed.
        let unused = names(content, resources, 0).subtracting(names(out, own, 0))
        if let list = own["XObject"].map({ pdf[$0].dict }), list.keys.contains(where: unused.contains) { own["XObject"] = .dict(list.filter { !unused.contains($0.key) }) }
        resources = own
        return out
    }

    /// Leaves nothing on a page but the picture at [place], and makes the page as large as this has dots, but at most [most] on its long side.
    func keepOnly(_ page: Int, _ place: EditPlace, most: Double, measure: @escaping EditContent.Measure) throws {
        guard let picture = try content(page, measure: measure).picture(at: place) else { throw LibraryError("This picture can't be changed.") }
        let k = min(1, most / max(picture.width, picture.height)), w = (picture.width * k).rounded(.up), h = (picture.height * k).rounded(.up), n = pages[page]
        pdf[n].dict = ["Type": .name("Page"), "MediaBox": PdfBox(x0: 0, y0: 0, x1: w, y1: h).object, "Resources": .dict(picture.resources)].merging(pdf[n].dict.filter { $0.key == "Parent" }) { own, _ in own }
        pdf[n].dict["Contents"] = .ref(pdf.add(pdf.packed([:], Data("\(PdfMatrix(a: w, d: h).words) ".utf8) + picture.command)))
    }

    // MARK: - Fields, stamps and comments

    private func notes(_ page: Int) -> [Int] { (pdf[pages[page]].dict["Annots"].flatMap { pdf[$0].object.array } ?? []).compactMap(\.ref) }

    /// Where it is on the page as shown, from the left upper corner.
    private func shown(_ note: Int, _ place: PdfPlace) -> CGRect? {
        guard let rect = pdf.box(pdf[note].dict["Rect"]) else { return nil }
        let b = place.fromScreen.inverse(rect)
        return CGRect(x: b.x0, y: b.y0, width: b.width, height: b.height)
    }

    private func flag(_ note: [String: PdfObject], _ bits: Int) -> Bool { (note["F"].flatMap { pdf[$0].object.int } ?? 0) & bits != 0 }

    /// How it looks, as a drawing.
    private func look(_ note: [String: PdfObject]) -> Int? {
        guard var look = note["AP"].flatMap({ pdf[$0].dict["N"] }) else { return nil }
        // One for each state, such as ticked and not.
        if pdf[look].stream == nil {
            guard let state = note["AS"]?.name, let own = pdf[look].dict[state] else { return nil }
            look = own
        }
        guard let n = look.ref, pdf[n].stream != nil else { return nil }
        pdf[n].dict["Type"] = .name("XObject")
        pdf[n].dict["Subtype"] = .name("Form")
        return n
    }

    /**
     Fields, stamps and comments that touch one of [areas] become part of the page, so that what is
     put there next stands over them: programs draw them over everything else. [draft] draws what was
     typed in a field that leaves this to the program.
     */
    func flatten(_ page: Int, under areas: [CGRect], draft: (_ typed: String, _ size: PdfSize, _ style: String) -> PdfRaw?) throws {
        let place = place(page), all = notes(page)
        let touched = all.filter { n in
            guard ![nil, "Link", "Popup"].contains(pdf[n].dict["Subtype"]?.name), !flag(pdf[n].dict, 2), let at = shown(n, place) else { return false }
            return areas.contains { $0.overlaps(at) }
        }
        guard !touched.isEmpty else { return }
        var objects: [String: PdfObject] = [:], text = ""
        for n in touched {
            let note = pdf[n].dict
            guard !flag(note, 32), let rect = pdf.box(note["Rect"]) else { continue }
            var form = look(note)
            if form == nil, let typed = typed(note), let own = draft(typed.text, PdfSize(width: rect.width, height: rect.height), typed.style) { form = try pdf.drawing(of: own) }
            guard let form, let box = pdf.box(pdf[form].dict["BBox"]) else { continue }
            // Its own box, by its own matrix, is stretched to its place.
            let n = pdf.list(pdf[form].dict["Matrix"]).compactMap(\.number), from = (n.count == 6 ? PdfMatrix(a: n[0], b: n[1], c: n[2], d: n[3], x: n[4], y: n[5]) : PdfMatrix())(box)
            guard from.width > 0, from.height > 0 else { continue }
            let kx = rect.width / from.width, ky = rect.height / from.height, name = "N\(objects.count)"
            objects[name] = .ref(form)
            text += "q \(PdfMatrix(a: kx, d: ky, x: rect.x0 - from.x0 * kx, y: rect.y0 - from.y0 * ky).words) /\(name) Do Q\n"
        }
        if !objects.isEmpty {
            let sheet: [String: PdfObject] = ["Type": .name("XObject"), "Subtype": .name("Form"), "BBox": place.box.object, "Matrix": place.fromShown.inverse.object, "Resources": .dict(["XObject": .dict(objects)])]
            pdf.draw(pdf.add(pdf.packed(sheet, Data(text.utf8))), over: pages[page])
        }
        drop(Set(touched), from: page)
    }

    /// What was typed in a field, and how it is to look; from its field if it doesn't say so itself.
    private func typed(_ note: [String: PdfObject]) -> (text: String, style: String)? {
        guard ["Tx", "Ch"].contains(pdf.kind(of: note)) else { return nil }
        func say(_ key: String) -> PdfObject? {
            var dict = note, steps = 0
            while dict[key] == nil, let up = dict["Parent"], steps < 32 {
                dict = pdf[up].dict
                steps += 1
            }
            return dict[key].map { pdf[$0].object }
        }
        // A password isn't to be read.
        if pdf.kind(of: note) == "Tx", (say("Ff")?.int ?? 0) & 1 << 13 != 0 { return nil }
        return say("V")?.text.flatMap { $0.isEmpty ? nil : ($0, say("DA")?.text ?? "") }
    }

    /// Takes them off a page and out of the form, with what was typed in them and with their windows for comments.
    private func drop(_ gone: Set<Int>, from page: Int) {
        guard !gone.isEmpty else { return }
        let gone = gone.union(notes(page).filter { n in pdf[n].dict["Subtype"]?.name == "Popup" && pdf[n].dict["Parent"]?.ref.map(gone.contains) == true })
        let left = notes(page).filter { !gone.contains($0) }
        pdf[pages[page]].dict["Annots"] = left.isEmpty ? nil : .array(left.map(PdfObject.ref))
        dropFields(gone)
        // Something could still lead there, such as a button on another page.
        for n in gone { pdf[n] = PdfEntry(object: .null) }
    }

    private func dropFields(_ gone: Set<Int>) {
        guard let root = pdf.trailer["Root"]?.ref, let form = pdf[root].dict["AcroForm"] else { return }
        var dict = pdf[form].dict, seen: Set<Int> = []
        /// The fields that still have a box on a page.
        func left(_ fields: [PdfObject], _ depth: Int) -> [PdfObject] {
            fields.filter { field in
                guard let n = field.ref, depth < 32, seen.insert(n).inserted, !gone.contains(n) else { return false }
                guard let kids = pdf[n].dict["Kids"].flatMap({ pdf[$0].object.array }), !kids.isEmpty else { return true }
                let kept = left(kids, depth + 1)
                if kept.isEmpty { pdf[n] = PdfEntry(object: .null) } else if kept.count < kids.count { pdf[n].dict["Kids"] = .array(kept) }
                return !kept.isEmpty
            }
        }
        let fields = left(dict["Fields"].flatMap { pdf[$0].object.array } ?? [], 0)
        dict["Fields"] = .array(fields)
        // The same values a second time, and the order in which fields are worked out.
        for key in ["XFA", "CO"] { dict[key] = nil }
        pdf[root].dict["AcroForm"] = fields.isEmpty ? nil : .dict(dict)
    }

    // MARK: - Covering

    /// What of a page and of the whole document stays when something was covered: only what can't tell of it.
    private static let ofPage = ["Type", "Parent", "MediaBox", "CropBox", "Rotate", "UserUnit", "Annots"]
    private static let ofAll = ["Type", "Pages", "Outlines", "AcroForm", "OCProperties", "PageLabels", "Lang", "ViewerPreferences", "PageLayout", "PageMode", "OpenAction", "OutputIntents", "Version"]

    /// The files in this PDF, which could hold what is covered, will be left out then.
    static func hasAttachments(_ pdf: PdfRaw) -> Bool { pdf.root["AF"] != nil || pdf.root["Names"].flatMap { pdf[$0].dict["EmbeddedFiles"] } != nil }

    /// Puts pictures in the place of all that these pages have. Links beside what is covered stay.
    func replace(_ covered: [EditCovered]) throws {
        guard !covered.isEmpty, let root = pdf.trailer["Root"]?.ref else { return }
        let numbers = Set(covered.map { pages[$0.page] })
        try dropUnused(numbers)
        rename(covered.map(\.page))
        pdf[root].dict = pdf[root].dict.filter { Self.ofAll.contains($0.key) }
        for key in ["Info", "ID"] { pdf.trailer[key] = nil }
        for one in covered {
            let n = pages[one.page], place = place(one.page)
            let left = notes(one.page).filter { note in
                guard pdf[note].dict["Subtype"]?.name == "Link", let at = shown(note, place) else { return false }
                return !one.covers.contains { $0.overlaps(at) }
            }
            drop(Set(notes(one.page)).subtracting(left), from: one.page)
            for note in left { for key in ["Contents", "NM", "StructParent", "AP", "AA", "PA"] { pdf[note].dict[key] = nil } }
            var page = pdf[n].dict.filter { Self.ofPage.contains($0.key) }
            for key in ["MediaBox", "CropBox"] { page[key] = place.box.object }
            page["Resources"] = .dict(["XObject": .dict(["PJPage": .ref(pdf.add(one.picture))])])
            page["Contents"] = .ref(pdf.add(PdfEntry(object: .dict([:]), stream: Data("q \(PdfMatrix(a: place.shown.width, d: place.shown.height).then(place.fromShown).words) /PJPage Do Q".utf8))))
            pdf[n] = PdfEntry(object: .dict(page))
        }
        for n in pages { pdf[n].dict["StructParents"] = nil }
    }

    /// A bookmark is often the page's own heading.
    private func rename(_ covered: [Int]) {
        let names = Dictionary(uniqueKeysWithValues: covered.map { (pages[$0], "Page \($0 + 1)") })
        var seen: Set<Int> = []
        func walk(_ first: PdfObject?) {
            var at = first
            while let n = at?.ref, seen.insert(n).inserted {
                if let page = pdf[n].dict["Dest"]?.array?.first?.ref, let name = names[page] { pdf[n].dict["Title"] = .text(name) }
                walk(pdf[n].dict["First"])
                at = pdf[n].dict["Next"]
            }
        }
        walk(pdf.root["Outlines"].flatMap { pdf[$0].dict["First"] })
    }

    /// Some programs list the drawings of all pages on every page: those of the [covered] ones leave the others' lists, unless they are drawn there, too.
    private func dropUnused(_ covered: Set<Int>) throws {
        /// All that the lists of these pages name, also inside their drawings.
        var theirs: Set<Int> = [], seen: Set<Int> = []
        func add(_ resources: PdfObject?, _ depth: Int) {
            guard let resources, depth < 8 else { return }
            for (kind, list) in pdf[resources].dict {
                for one in pdf[list].dict.values {
                    guard let n = one.ref, theirs.insert(n).inserted, kind == "XObject" || kind == "Pattern" else { continue }
                    add(pdf[n].dict["Resources"], depth + 1)
                }
            }
        }
        for n in covered { add(pdf[n].dict["Resources"], 0) }
        guard !theirs.isEmpty else { return }

        /// [resources] without what [content] doesn't name; nil if there is nothing to leave out.
        func pruned(_ resources: PdfObject?, _ content: () -> Data?) throws -> PdfObject? {
            guard let resources else { return nil }
            var all = pdf[resources].dict, changed = false
            guard all.contains(where: { pdf[$1].dict.values.contains { $0.ref.map(theirs.contains) == true } }) else { return nil }
            guard let content = content() else { throw LibraryError("PrintJet can't make sure that what you covered is gone from this PDF, so it wasn't saved.") }
            let named = names(content, all, 0)
            for (kind, list) in all {
                guard case let there = pdf[list].dict, !there.isEmpty else { continue }
                let kept = there.filter { name, one in named.contains(name) || one.ref.map(theirs.contains) != true }
                if kept.count < there.count { (all[kind], changed) = (.dict(kept), true) }
            }
            // What is drawn can have a list of its own.
            for one in all["XObject"].map({ pdf[$0].dict.values }).map(Array.init) ?? [] {
                guard let n = one.ref, seen.insert(n).inserted else { continue }
                if let own = try pruned(pdf[n].dict["Resources"], { self.pdf.decoded(self.pdf[n]) }) { pdf[n].dict["Resources"] = own }
            }
            return changed ? .dict(all) : nil
        }
        for (page, n) in pages.enumerated() where !covered.contains(n) {
            let dict = pdf[n].dict
            if let own = try pruned(dict["Resources"], { self.pdf.content(dict) }) { pdf[n].dict["Resources"] = own }
            for note in notes(page) {
                guard let looks = pdf[note].dict["AP"].map({ pdf[$0].dict }) else { continue }
                for look in looks.values.flatMap({ pdf[$0].stream != nil ? [$0] : Array(pdf[$0].dict.values) }) {
                    guard let n = look.ref, seen.insert(n).inserted else { continue }
                    if let own = try pruned(pdf[n].dict["Resources"], { self.pdf.decoded(self.pdf[n]) }) { pdf[n].dict["Resources"] = own }
                }
            }
        }
    }

    /// Every name in what is drawn, also in drawings that use the list of what draws them.
    private func names(_ content: Data, _ resources: [String: PdfObject], _ depth: Int) -> Set<String> {
        var out: Set<String> = []
        EditCommands(content).each { command, operands in
            for case .name(let name) in operands { out.insert(name) }
            return true
        }
        guard depth < 8, let objects = resources["XObject"].map({ pdf[$0].dict }) else { return out }
        for (name, one) in objects where out.contains(name) {
            let entry = pdf[one]
            if entry.dict["Subtype"]?.name == "Form", entry.dict["Resources"] == nil, let inner = pdf.decoded(entry) { out.formUnion(names(inner, resources, depth + 1)) }
        }
        return out
    }
}

/// The commands of what a page draws, one after the other, each with what stands before it.
struct EditCommands {
    private let content: Data

    init(_ content: Data) { self.content = content }

    /// The picture in the text itself, between BI and EI, counts as one command, BI. [use] returns false to stop.
    func each(_ use: (_ command: String, _ operands: [PdfObject]) -> Bool) { eachWithPlace { command, operands, _ in use(command, operands) } }

    /// [range]: where the command stands in the content, with its operands.
    func eachWithPlace(_ use: (_ command: String, _ operands: [PdfObject], _ range: Range<Int>) -> Bool) {
        var r = PdfReader(content), operands: [PdfObject] = [], from: Int?
        while true {
            r.space()
            let start = r.at
            guard let next = r.next() else {
                // A bracket too many: programs read on behind it.
                guard r.at < r.end else { return }
                r.at += 1
                continue
            }
            guard case .word(let word) = next else {
                if from == nil { from = start }
                operands.append(next)
                continue
            }
            if word == "BI" { r.at = Self.behindPicture(content, r.at) }
            guard use(word, operands, (from ?? start)..<r.at) else { return }
            (operands, from) = ([], nil)
        }
    }

    /// Behind the EI that ends a picture: a word of its own with something readable after it.
    private static func behindPicture(_ d: Data, _ from: Int) -> Int {
        var i = from
        // Its bytes begin after ID and one space.
        while i + 2 < d.count, !(d[i] == 73 && d[i + 1] == 68 && PdfReader.isSpace(d[i + 2]) && PdfReader.isSpace(d[i - 1])) { i += 1 }
        i += 3
        while i + 1 < d.count {
            if d[i] == 69, d[i + 1] == 73, PdfReader.isSpace(d[i - 1]), i + 2 >= d.count || PdfReader.isSpace(d[i + 2]), d[min(d.count, i + 2)..<min(d.count, i + 12)].allSatisfy({ PdfReader.isSpace($0) || (32...126).contains($0) }) { return i + 2 }
            i += 1
        }
        return d.count
    }
}

extension PdfMatrix {
    /// What undoes it; itself if nothing can.
    var inverse: PdfMatrix {
        let k = a * d - b * c
        guard k != 0 else { return self }
        return PdfMatrix(a: d / k, b: -b / k, c: -c / k, d: a / k, x: (c * y - d * x) / k, y: (b * x - a * y) / k)
    }
}
