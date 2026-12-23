import Foundation

/// A page of a new PDF: where it comes from, and what is done with it, in this order.
struct PagePlan: Equatable {
    /// Which of the PDFs, and which of its pages, both counted from 0.
    var file = 0
    var page: Int
    /// What is left of it, in points from the left upper corner of the page as it is shown.
    var crop: PdfBox?
    /// Clockwise, on top of how its file has it: 0, 90, 180 or 270.
    var turn = 0
    /// The paper it goes on, in points, as shown then; nil for the size it has.
    var paper: PdfSize?
    /// On paper of another shape the page keeps its own, with white beside it; otherwise it is stretched.
    var fit = false
}

/**
 Puts pages of one or more PDFs together as a new one. A page stays the page it was, with its
 text, links, pictures and form fields: it isn't drawn again. What leads to a page that is left out
 is cut, so that nothing of that page can be dug out of the new file. The files given stay as they
 are.
 */
final class PdfBinder {
    /// What comes along besides the pages and the fields on them.
    enum Rest {
        /// Nothing that tells of the other pages: these are to be given away.
        case nothing
        /// The first file goes on, with its chapters, attachments and description.
        case first
        /// One file after the other, each with its chapters and attachments.
        case all
    }

    let out = PdfRaw()
    /// The numbers of the new pages, in their order.
    private(set) var pages: [Int] = []
    private let movers: [PdfMover]
    private let rest: Rest
    private let tree: Int
    private let root: Int
    /// The outline for screen readers goes on: every page of the first file is there once.
    private let tagged: Bool
    /// The fields on pages that are there once more, for each file.
    private var copies: [[Int]]
    /// The bookmarks.
    private var marks: [Int] = []

    static func bind(_ files: [PdfRaw], _ plan: [PagePlan], _ rest: Rest, step: () throws -> Void = {}) throws -> PdfRaw { try PdfBinder(files, plan, rest, step: step).out }

    /// All pages of [files], one file after the other.
    static func join(_ files: [PdfRaw], step: () throws -> Void = {}) throws -> PdfRaw {
        try bind(files, files.enumerated().flatMap { i, file in file.pages().indices.map { PagePlan(file: i, page: $0) } }, .all, step: step)
    }

    /// Only these pages of [file], counted from 0, in this order.
    static func take(_ pages: [Int], from file: PdfRaw, step: () throws -> Void = {}) throws -> PdfRaw { try bind([file], pages.map { PagePlan(page: $0) }, .nothing, step: step) }

    private init(_ files: [PdfRaw], _ plan: [PagePlan], _ rest: Rest, step: () throws -> Void) throws {
        self.rest = rest
        let out = out
        let movers = files.map { PdfMover($0, out) }
        self.movers = movers
        copies = files.map { _ in [] }
        guard !plan.isEmpty, plan.allSatisfy({ movers.indices.contains($0.file) && movers[$0.file].pages.indices.contains($0.page) }) else { throw OddPdf() }
        root = out.add(PdfEntry(object: .null))
        tree = out.add(PdfEntry(object: .null))
        out.version = files.map(\.version).max() ?? out.version
        let first = plan.filter { $0.file == 0 }.map(\.page)
        tagged = rest == .first && first.count == movers[0].pages.count && Set(first).count == first.count

        // The pages get their numbers first, so that what leads to one still does.
        var again: [Bool] = []
        for p in plan {
            let old = movers[p.file].pages[p.page].number, isNew = movers[p.file].new[old] == nil
            pages.append(isNew ? movers[p.file].reserve(old) : out.add(PdfEntry(object: .null)))
            again.append(!isNew)
        }
        for (i, mover) in movers.enumerated() {
            mover.leaveOthers()
            mover.isPart = Set(plan.filter { $0.file == i }.map(\.page)).count < mover.pages.count
        }
        let fields = movers.map(self.fields)
        for (i, p) in plan.enumerated() {
            try step()
            page(p.file, p.page, pages[i], again: again[i], tags: tagged && p.file == 0)
        }
        var catalog = whole()
        if rest != .nothing, let chapters = chapters() { catalog["Outlines"] = chapters }
        for mover in movers { try mover.finish(step) }
        catalog["AcroForm"] = form(zip(fields, copies).map { $0 + $1 })
        catalog["OCProperties"] = layers()
        catalog["Type"] = .name("Catalog")
        catalog["Pages"] = .ref(tree)
        out[root] = PdfEntry(object: .dict(catalog))
        out[tree] = PdfEntry(object: .dict(["Type": .name("Pages"), "Kids": .array(pages.map(PdfObject.ref)), "Count": .int(pages.count)]))
        out.trailer["Root"] = .ref(root)
        for mover in movers { try mover.finish(step) }
        out.dropSignatures()
        var moved: [Int: PdfMatrix] = [:]
        for (i, p) in plan.enumerated() {
            if let crop = p.crop { out.crop(pages[i], crop) }
            if p.turn % 360 != 0 { out[pages[i]].dict["Rotate"] = .int((out.place(out[pages[i]].dict).turn + p.turn % 360 + 360) % 360) }
            if let paper = p.paper { moved[pages[i]] = out.put(pages[i], on: paper, fit: p.fit) }
        }
        if !moved.isEmpty { lead(moved) }
    }

    /// Links and chapters lead to the same places as before on pages that are on another paper now.
    private func lead(_ moved: [Int: PdfMatrix]) {
        for n in marks + pages.flatMap({ out[out[$0].dict["Annots"] ?? .null].object.array?.compactMap(\.ref) ?? [] }) {
            if let to = out[n].dict["Dest"] { out[n].dict["Dest"] = out.moved(to, by: moved) }
            if case .dict(var action)? = out[n].dict["A"], action["S"]?.name == "GoTo", let to = action["D"] {
                action["D"] = out.moved(to, by: moved)
                out[n].dict["A"] = .dict(action)
            }
        }
        if let to = out[root].dict["OpenAction"] { out[root].dict["OpenAction"] = out.moved(to, by: moved) }
    }

    // MARK: - Pages

    private func page(_ file: Int, _ index: Int, _ number: Int, again: Bool, tags: Bool) {
        let mover = movers[file]
        var dict = mover.pages[index].dict
        let notes = dict["Annots"].flatMap { mover.from[$0].object.array } ?? []
        // Threads run over pages; what a program keeps for itself can hold the whole document.
        for key in ["Parent", "Annots", "B", "PieceInfo", "Thumb"] { dict[key] = nil }
        if !tags || again { dict["StructParents"] = nil }
        if rest == .nothing { for key in ["AA", "Metadata"] { dict[key] = nil } }
        if mover.isPart, let list = dict["Resources"] { dict["Resources"] = mover.lean(list, for: mover.from.streams(dict).map { mover.from[$0] }, notes.flatMap(mover.looks)) }
        var new = mover.move(.dict(dict)).dict ?? [:]
        new["Type"] = .name("Page")
        new["Parent"] = .ref(tree)
        if new["Resources"] == nil { new["Resources"] = .dict([:]) }
        let place = mover.from.place(dict)
        if mover.from.box(dict["MediaBox"]) == nil { new["MediaBox"] = place.box.object }
        if dict["CropBox"] != nil { new["CropBox"] = place.box.object }
        let kept = notes.compactMap { note(file, $0, number, again: again, tags: tags) }
        if !kept.isEmpty { new["Annots"] = .array(kept) }
        out[number] = PdfEntry(object: .dict(new))
    }

    /// A link, a comment or a form field on a page. Nil for a link that leads nowhere any more.
    private func note(_ file: Int, _ object: PdfObject, _ page: Int, again: Bool, tags: Bool) -> PdfObject? {
        let mover = movers[file], from = mover.from
        guard var dict = from[object].object.dict else { return nil }
        let kind = dict["Subtype"]?.name
        dict["P"] = nil
        if !tags || again { dict["StructParent"] = nil }
        if again {
            // The page once more has comments and fields of its own.
            if kind == "Popup" { return nil }
            dict["Popup"] = nil
            dict["IRT"] = nil
        }
        var leads: (key: String, to: PdfObject)?
        if let old = dict["Dest"] {
            leads = mover.destination(old).map { ("Dest", $0) }
            dict["Dest"] = nil
            if leads == nil, kind == "Link", dict["A"] == nil { return nil }
        }
        if let action = dict["A"].map({ from[$0].dict }), action["S"]?.name == "GoTo" {
            leads = mover.destination(action["D"]).map { ("A", .dict(["S": .name("GoTo"), "D": $0])) }
            dict["A"] = nil
            if leads == nil, kind == "Link" { return nil }
        }
        if kind == "Widget", again || dict["Parent"].map({ $0.ref.flatMap { mover.new[$0] } == nil }) == true { leaveForm(&dict, from) }
        if from.kind(of: dict) == "Sig" { dict["V"] = nil }
        var new = mover.move(.dict(dict)).dict ?? [:]
        new["P"] = .ref(page)
        if let leads { new[leads.key] = leads.to }
        if !again, let old = object.ref { return .ref(mover.put(old, .dict(new))) }
        let number = out.add(PdfEntry(object: .dict(new)))
        if again, kind == "Widget", object.ref.map(mover.isField) == true { copies[file].append(number) }
        return .ref(number)
    }

    /// A field's box on its own: it takes along what it has from its field, whose other boxes may be on pages left out.
    private func leaveForm(_ dict: inout [String: PdfObject], _ from: PdfRaw) {
        var up = dict["Parent"], steps = 0
        while let parent = up, steps < 32 {
            let above = from[parent].dict
            for key in ["FT", "V", "DA", "Ff", "MaxLen", "Opt", "Q", "T"] where dict[key] == nil { dict[key] = above[key] }
            up = above["Parent"]
            steps += 1
        }
        dict["Parent"] = nil
    }

    // MARK: - Forms

    /// The fields with a box on one of the new pages, in the tree they have.
    private func fields(_ mover: PdfMover) -> [Int] {
        let from = mover.from
        guard let form = from.root["AcroForm"], let top = from[form].dict["Fields"] else { return [] }
        var seen: Set<Int> = []
        func field(_ object: PdfObject, _ depth: Int) -> Int? {
            guard let n = object.ref, depth < 32, seen.insert(n).inserted else { return nil }
            var dict = from[n].dict
            guard let kids = dict["Kids"].flatMap({ from[$0].object.array }), !kids.isEmpty else {
                guard mover.boxes.contains(n) else { return nil }
                mover.fields.insert(n)
                return mover.reserve(n)
            }
            // It has its number before them, for they lead back to it.
            mover.reserve(n)
            let kept = kids.compactMap { field($0, depth + 1) }
            guard !kept.isEmpty else {
                mover.new[n] = nil
                return nil
            }
            dict["Kids"] = nil
            if from.kind(of: dict) == "Sig" { dict["V"] = nil }
            var new = mover.move(.dict(dict)).dict ?? [:]
            new["Kids"] = .array(kept.map(PdfObject.ref))
            return mover.put(n, .dict(new))
        }
        return (from[top].object.array ?? []).compactMap { field($0, 0) }
    }

    private func form(_ fields: [[Int]]) -> PdfObject? {
        guard fields.contains(where: { !$0.isEmpty }) else { return nil }
        var form: [String: PdfObject]?, names: Set<String> = [], all: [PdfObject] = []
        for (mover, own) in zip(movers, fields) where !own.isEmpty {
            var dict = mover.from[mover.from.root["AcroForm"]!].dict
            dict["Fields"] = nil
            // The form once more in another language, and the order to add things up in: only right for the whole of it.
            if !tagged || movers.count > 1 { for key in ["XFA", "CO"] { dict[key] = nil } }
            let fonts = mover.from[dict["DR"] ?? .null].dict.mapValues { mover.from[$0].object }
            dict["DR"] = nil
            let new = mover.move(.dict(dict)).dict ?? [:], resources = mover.move(.dict(fonts)).dict ?? [:]
            if form == nil { form = new.merging(["DR": .dict(resources)]) { a, _ in a } } else {
                // Its fonts are there under their own names, if the first form has no such name.
                let there = form?["DR"]?.dict ?? [:]
                form?["DR"] = .dict(there.merging(resources) { a, b in if let x = a.dict, let y = b.dict { .dict(y.merging(x) { _, first in first }) } else { a } })
                if new["NeedAppearances"] == .bool(true) { form?["NeedAppearances"] = .bool(true) }
            }
            for n in own {
                // Two fields of one name would be one, and hold the same text.
                let name = out[n].dict["T"].flatMap { out[$0].object.text } ?? ""
                var free = name, i = 2
                while names.contains(free) {
                    free = "\(name) \(i)"
                    i += 1
                }
                names.insert(free)
                if free != name { out[n].dict["T"] = .text(free) }
                all.append(.ref(n))
            }
        }
        form?["Fields"] = .array(all)
        return form.map { .dict($0) }
    }

    // MARK: - The rest of the document

    /// What the new file has from the first one's root.
    private func whole() -> [String: PdfObject] {
        let mover = movers[0], old = mover.from.root
        if rest == .nothing { return old["Lang"].map { ["Lang": mover.move($0)] } ?? [:] }
        out.trailer["Info"] = mover.from.trailer["Info"].map(mover.move)
        if out.trailer["Info"] == .null { out.trailer["Info"] = nil }
        var dict = old
        for key in ["Type", "Pages", "Outlines", "AcroForm", "OCProperties", "Names", "Dests", "PageLabels", "Threads", "OpenAction", "Perms"] { dict[key] = nil }
        if !tagged { for key in ["StructTreeRoot", "MarkInfo"] { dict[key] = nil } }
        if rest == .all { for key in ["Metadata", "AF", "Collection"] { dict[key] = nil } }
        var new = mover.move(.dict(dict)).dict ?? [:]
        // Numbers such as "iv", if all pages are where they were.
        if tagged, pages.count == mover.pages.count, zip(pages, mover.pages).allSatisfy({ $0 == mover.new[$1.number] }) { new["PageLabels"] = old["PageLabels"].map(mover.move) }
        if let start = old["OpenAction"] {
            let action = mover.from[start].object
            if let to = mover.destination(action.array != nil ? action : action.dict?["S"]?.name == "GoTo" ? action.dict?["D"] : nil) { new["OpenAction"] = to }
        }
        if let names = names() { new["Names"] = names }
        return new
    }

    /// Attachments, and in a file that goes on also its scripts.
    private func names() -> PdfObject? {
        var files: [(name: Data, key: PdfObject, value: PdfObject)] = []
        for mover in rest == .all ? movers : Array(movers.prefix(1)) {
            guard let tree = mover.from.root["Names"].flatMap({ mover.from[$0].dict["EmbeddedFiles"] }) else { continue }
            for (name, value) in mover.from.named(tree) {
                var name = name, key = PdfObject.string(Data("<".utf8) + Data(name.map { String(format: "%02X", $0) }.joined().utf8) + Data(">".utf8))
                if files.contains(where: { $0.name == name }) {
                    name.append(contentsOf: Data(" \(files.count + 1)".utf8))
                    key = .string(Data("<".utf8) + Data(name.map { String(format: "%02X", $0) }.joined().utf8) + Data(">".utf8))
                }
                files.append((name, key, mover.move(value)))
            }
        }
        var out: [String: PdfObject] = [:]
        if !files.isEmpty { out["EmbeddedFiles"] = .dict(["Names": .array(files.sorted { $0.name.lexicographicallyPrecedes($1.name) }.flatMap { [$0.key, $0.value] })]) }
        if rest == .first, let scripts = movers[0].from.root["Names"].flatMap({ movers[0].from[$0].dict["JavaScript"] }) { out["JavaScript"] = movers[0].move(scripts) }
        return out.isEmpty ? nil : .dict(out)
    }

    private struct Chapter {
        var dict: [String: PdfObject]
        var open: Bool
        var below: [Chapter]
    }

    /// The bookmarks, but for those that lead to pages left out. One with others below it stays as their heading.
    private func chapters() -> PdfObject? {
        func read(_ mover: PdfMover) -> [Chapter] {
            let from = mover.from
            var seen: Set<Int> = []
            func list(_ first: PdfObject?, _ depth: Int) -> [Chapter] {
                var out: [Chapter] = [], at = first
                while let n = at?.ref, seen.insert(n).inserted {
                    let old = from[n].dict
                    let below = depth < 32 ? list(old["First"], depth + 1) : []
                    var new = mover.move(.dict(old.filter { ["Title", "C", "F"].contains($0.key) })).dict ?? [:]
                    var gone = false
                    let action = old["A"].map { from[$0].dict }
                    if let to = old["Dest"] ?? (action?["S"]?.name == "GoTo" ? action?["D"] : nil) {
                        new["Dest"] = mover.destination(to)
                        gone = new["Dest"] == nil
                    } else if let action { new["A"] = mover.move(.dict(action)) }
                    if !gone || !below.isEmpty { out.append(Chapter(dict: new, open: (old["Count"].flatMap { from[$0].object.int } ?? 0) >= 0, below: below)) }
                    at = old["Next"]
                }
                return out
            }
            return from.root["Outlines"].map { list(from[$0].dict["First"], 0) } ?? []
        }
        let all = (rest == .all ? movers : Array(movers.prefix(1))).flatMap(read)
        guard !all.isEmpty else { return nil }
        let top = out.add(PdfEntry(object: .null))
        /// How many of them show.
        func write(_ list: [Chapter], _ parent: Int) -> (first: Int, last: Int, showing: Int) {
            let numbers = list.map { _ in out.add(PdfEntry(object: .null)) }
            marks += numbers
            var showing = list.count
            for (i, one) in list.enumerated() {
                var dict = one.dict
                dict["Parent"] = .ref(parent)
                if i > 0 { dict["Prev"] = .ref(numbers[i - 1]) }
                if i + 1 < numbers.count { dict["Next"] = .ref(numbers[i + 1]) }
                if !one.below.isEmpty {
                    let below = write(one.below, numbers[i])
                    dict["First"] = .ref(below.first)
                    dict["Last"] = .ref(below.last)
                    // Less than 0: they are folded up.
                    dict["Count"] = .int(one.open ? below.showing : -below.showing)
                    if one.open { showing += below.showing }
                }
                out[numbers[i]] = PdfEntry(object: .dict(dict))
            }
            return (numbers[0], numbers[numbers.count - 1], showing)
        }
        let ends = write(all, top)
        out[top] = PdfEntry(object: .dict(["Type": .name("Outlines"), "First": .ref(ends.first), "Last": .ref(ends.last), "Count": .int(ends.showing)]))
        return .ref(top)
    }

    /// The layers of the pages, with those switched off that were; without this they would all show.
    private func layers() -> PdfObject? {
        var groups: [PdfObject] = [], off: [PdfObject] = [], order: [PdfObject] = [], when: [PdfObject] = []
        for mover in movers {
            let from = mover.from
            guard let all = from.root["OCProperties"].map({ from[$0].dict }), let groupsThere = all["OCGs"].flatMap({ from[$0].object.array })?.compactMap(\.ref) else { continue }
            let how = all["D"].map { from[$0].dict } ?? [:]
            func refs(_ key: String) -> Set<Int> { Set((how[key].flatMap { from[$0].object.array } ?? []).compactMap(\.ref)) }
            let on = refs("ON"), out = refs("OFF"), usually = how["BaseState"]?.name != "OFF"
            for n in groupsThere where rest != .nothing || mover.new[n] != nil {
                let new = mover.move(.ref(n))
                groups.append(new)
                if usually ? out.contains(n) : !on.contains(n) { off.append(new) }
            }
            if rest != .nothing, let there = how["Order"].flatMap({ from[$0].object.array }) { order += there.map(mover.move) }
            // Some show only on the screen, or only on paper.
            for event in how["AS"].flatMap({ from[$0].object.array }) ?? [] {
                var dict = from[event].dict
                dict["OCGs"] = .array((dict["OCGs"].flatMap { from[$0].object.array } ?? []).filter { $0.ref.map { mover.new[$0] != nil } == true })
                when.append(mover.move(.dict(dict)))
            }
        }
        guard !groups.isEmpty else { return nil }
        var how: [String: PdfObject] = [:]
        for (key, list) in [("OFF", off), ("Order", order), ("AS", when)] where !list.isEmpty { how[key] = .array(list) }
        return .dict(["OCGs": .array(groups), "D": .dict(how)])
    }
}

/// Copies things from one PDF into another, each of them once.
final class PdfMover {
    let from: PdfRaw
    let to: PdfRaw
    let pages: [(number: Int, dict: [String: PdfObject])]
    /// The numbers that things of the old file have in the new one.
    var new: [Int: Int] = [:]
    /// The comments, links and fields on the pages that come along.
    private(set) var boxes: Set<Int> = []
    /// Those of them that the form knows.
    var fields: Set<Int> = []
    /// Pages are left out. Many PDFs have one list of pictures and fonts for all their pages: only what is drawn of it comes along.
    var isPart = false
    /// See `lacks`.
    private var lacking: [Int: Set<String>?] = [:]
    /// Pages, what holds them together, and what is on those left out.
    private var others: Set<Int> = []
    private var done: Set<Int> = []
    private var todo: [Int] = []
    private lazy var names = destinations()

    init(_ from: PdfRaw, _ to: PdfRaw) {
        self.from = from
        self.to = to
        (pages, others) = from.pageTree()
    }

    /// Once the pages that come along have their numbers.
    func leaveOthers() {
        var gone: Set<Int> = []
        for page in pages {
            let notes = (page.dict["Annots"].flatMap { from[$0].object.array } ?? []).compactMap(\.ref)
            if new[page.number] != nil { boxes.formUnion(notes) } else { gone.formUnion(notes) }
        }
        others.formUnion(gone.subtracting(boxes))
    }

    func isField(_ n: Int) -> Bool { fields.contains(n) }

    /// The number of a thing in the new file, before what it is.
    @discardableResult
    func reserve(_ n: Int) -> Int {
        if let there = new[n] { return there }
        let number = to.add(PdfEntry(object: .null))
        new[n] = number
        return number
    }

    /// A thing as it shall be in the new file.
    func put(_ n: Int, _ object: PdfObject) -> Int {
        let number = reserve(n)
        to[number] = PdfEntry(object: object)
        done.insert(n)
        return number
    }

    /// The same for the new file. What led to something left out leads nowhere.
    func move(_ object: PdfObject) -> PdfObject {
        switch object {
        case .ref(let n):
            if let there = new[n] { return .ref(there) }
            guard !others.contains(n) else { return .null }
            let there = from[n]
            // Also a page that an earlier version of the file had.
            if there.object == .null || ["Page", "Pages"].contains(there.dict["Type"]?.name) { return .null }
            todo.append(n)
            return .ref(reserve(n))
        case .array(let a): return .array(a.map(move))
        case .dict(let d):
            return .dict(d.compactMapValues { value in
                let there = move(value)
                return there == .null ? nil : there
            })
        default: return object
        }
    }

    /// Copies all that the things copied so far lead to.
    func finish(_ step: () throws -> Void) throws {
        while let n = todo.popLast() {
            guard done.insert(n).inserted, let number = new[n] else { continue }
            try step()
            var entry = from[n]
            if entry.stream != nil { entry.dict["Length"] = nil }
            if isPart, let list = entry.dict["Resources"], let drawn = drawn(entry) { entry.dict["Resources"] = lean(list, for: drawn) }
            to[number] = PdfEntry(object: move(entry.object), stream: entry.stream)
        }
    }

    // MARK: - What pages draw with

    /// A list of pictures, fonts and the like with only those that [drawn], streams that draw, and [others] take from it; all of it if one of them can't be read.
    func lean(_ list: PdfObject, for drawn: [PdfEntry], _ others: [PdfObject] = []) -> PdfObject {
        let all = from[list].dict.mapValues { from[$0].object }
        guard let names = used(drawn, others, all, 0) else { return list }
        // These count without being named.
        let kept = names.union(["DefaultGray", "DefaultRGB", "DefaultCMYK"])
        return .dict(all.mapValues { things in things.dict.map { .dict($0.filter { kept.contains($0.key) }) } ?? things })
    }

    /// The names in [drawn], and those that [others] and what is drawn from the list [all] look for in there, too. Nil if one of them can't be read.
    private func used(_ drawn: [PdfEntry], _ others: [PdfObject], _ all: [String: PdfObject], _ depth: Int) -> Set<String>? {
        var out: Set<String> = [], things = others
        for entry in drawn {
            guard let text = from.decoded(entry) else { return nil }
            out.formUnion(PdfReader.names(in: text))
        }
        var todo = Array(out)
        while true {
            while let thing = things.popLast() {
                guard let more = lacks(thing, depth) else { return nil }
                todo += more.subtracting(out)
                out.formUnion(more)
            }
            guard let name = todo.popLast() else { return out }
            things = all.values.compactMap { $0.dict?[name] }
        }
    }

    /// The names that [object] uses and has no list for, or not in its own: they are looked for in that of whoever uses it.
    private func lacks(_ object: PdfObject, _ depth: Int) -> Set<String>? {
        let entry = from[object]
        if entry.stream == nil, let mask = entry.dict["SMask"].flatMap({ from[$0].dict["G"] }) { return lacks(mask, depth) }
        guard let drawn = drawn(entry) else { return [] }
        if let n = object.ref, let known = lacking[n] { return known }
        // Drawings within drawings, so deep that no program makes them.
        guard depth < 50 else { return nil }
        if let n = object.ref { lacking[n] = [] }
        let own = entry.dict["Resources"].map { from[$0].dict.mapValues { from[$0].object } } ?? [:]
        let left = used(drawn, [], own, depth + 1)?.subtracting(own.values.flatMap { $0.dict.map { Array($0.keys) } ?? [] })
        if let n = object.ref { lacking.updateValue(left, forKey: n) }
        return left
    }

    /// The streams that draw with an object's own list: a drawing or pattern itself, the letters of a font. Nil for anything else.
    private func drawn(_ entry: PdfEntry) -> [PdfEntry]? {
        if entry.stream != nil { return entry.dict["BBox"] != nil || entry.dict["Subtype"]?.name == "Form" ? [entry] : nil }
        return entry.dict["CharProcs"].map { from[$0].dict.values.map { from[$0] } }
    }

    /// What a comment or field looks like: for each state a drawing, or some by their names.
    func looks(_ note: PdfObject) -> [PdfObject] {
        (from[note].dict["AP"].map { from[$0].dict } ?? [:]).values.flatMap { look in from[look].stream != nil ? [look] : Array(from[look].dict.values) }
    }

    // MARK: - Where links lead

    /// A place on a page for the new file; nil if the page isn't in it.
    func destination(_ object: PdfObject?, _ depth: Int = 0) -> PdfObject? {
        guard let object, depth < 4 else { return nil }
        switch from[object].object {
        case .array(let a):
            guard let first = a.first else { return nil }
            let page = first.ref ?? first.int.flatMap { pages.indices.contains($0) ? pages[$0].number : nil }
            guard let page, let there = new[page], others.contains(page) else { return nil }
            return .array([.ref(there)] + a.dropFirst().map(move))
        case .dict(let d): return destination(d["D"], depth + 1)
        case .name(let s): return destination(names[Data(s.unicodeScalars.map { UInt8(truncatingIfNeeded: $0.value) })], depth + 1)
        case let s: return s.bytes.flatMap { destination(names[$0], depth + 1) }
        }
    }

    private func destinations() -> [Data: PdfObject] {
        var out: [Data: PdfObject] = [:]
        for (key, value) in from.root["Dests"].map({ from[$0].dict }) ?? [:] { out[Data(key.unicodeScalars.map { UInt8(truncatingIfNeeded: $0.value) })] = value }
        if let tree = from.root["Names"].flatMap({ from[$0].dict["Dests"] }) { for (key, value) in from.named(tree) { out[key] = value } }
        return out
    }
}

extension PdfRaw {
    /// The things of a tree of names, in their order.
    func named(_ tree: PdfObject) -> [(Data, PdfObject)] {
        var out: [(Data, PdfObject)] = [], seen: Set<Int> = []
        func add(_ node: PdfObject, _ depth: Int) {
            if let n = node.ref, !seen.insert(n).inserted { return }
            let dict = self[node].dict
            let own = dict["Names"].flatMap { self[$0].object.array } ?? []
            for i in stride(from: 0, to: own.count - 1, by: 2) { if let key = self[own[i]].object.bytes { out.append((key, own[i + 1])) } }
            if depth < 32 { dict["Kids"].flatMap { self[$0].object.array }?.forEach { add($0, depth + 1) } }
        }
        add(tree, 0)
        return out
    }

    /// What kind of form field it is; its field may say it.
    func kind(of field: [String: PdfObject]) -> String? {
        var dict = field, steps = 0
        while dict["FT"] == nil, let up = dict["Parent"], steps < 32 {
            dict = self[up].dict
            steps += 1
        }
        return dict["FT"].flatMap { self[$0].object.name }
    }
}
