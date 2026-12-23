import Foundation

// One document's way through the tools; run by Tests/run-handover-checks.sh.
// [tool] does with My files what ToolFrame does with what a tool made.

// The app has this beside a screen's code, which needs the iPhone (AI/AskModel.swift).
extension String {
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
}

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

let fm = FileManager.default
let root = fm.temporaryDirectory.appendingPathComponent("handover-checks-\(UUID().uuidString)", isDirectory: true)
try fm.createDirectory(at: root, withIntermediateDirectories: true)

func folder() -> URL {
    let new = root.appendingPathComponent(UUID().uuidString, isDirectory: true)
    try! fm.createDirectory(at: new, withIntermediateDirectories: true)
    return new
}

/// A file that has as many pages as it has letters.
func made(_ name: String, _ pages: Int) -> URL {
    let file = folder().appendingPathComponent(name)
    try! Data(String(repeating: "p", count: pages).utf8).write(to: file)
    return file
}

func page(_ words: String) -> TextPage { TextPage(parts: [.piece(TextPiece(id: 0, box: TextBox(0, 0, 1, 0.1), text: words))], source: .ai) }

/// Which words lie beside a document, page by page; nil if nothing does.
func words(_ l: LibraryStore, _ doc: Doc) -> [String?]? { TextKept.layout(in: l.side(of: doc)).map { $0.map { $0?.text } } }

func shops(_ l: LibraryStore, _ doc: Doc) -> String { (try? Data(contentsOf: l.side(of: doc).appendingPathComponent("receipt.json"))).map { String(decoding: $0, as: UTF8.self) } ?? "" }

func tool(_ l: LibraryStore, _ doc: Doc, _ ending: String, replaces: Bool, pages: [Int?]? = nil, anew: Set<Int> = [], ext: String = "pdf", set: (inout Doc) -> Void = { _ in }) throws -> Doc {
    let count = pages?.count ?? doc.pages, file = made("\(doc.name) (\(ending)).\(ext)", count)
    let side = ext == "pdf" ? l.handOver(doc, pages: pages, anew: anew, replacing: replaces, in: folder()) : nil
    if replaces { return try l.replace(doc.id, with: file, side: side, pages: pages, set: set)! }
    let new = try l.add([NewDoc(file, side: side, take: true)], to: doc.folder, from: [doc], set: set)[0]
    if ext == "pdf" { try l.follow(doc, to: new, pages: pages) }
    return new
}

enum Place: CaseIterable { case open, pin, folder, safe }

for place in Place.allCases {
    for replaces in [true, false] {
        let l = LibraryStore(dir: folder()) { Int(((try? fm.attributesOfItem(atPath: $0.path))?[.size] as? NSNumber)?.intValue ?? 0) }
        let what = "\(place), \(replaces ? "replaced" : "saved as new")", lock = ItemLock(pin: "made up", face: false)
        let home = place == .folder ? try l.addFolder("Locked", lock: lock).id : place == .safe ? LibraryStore.safe : nil

        // Scan document, with its pages and its text beside it. The user gave it a reminder, a star and a PIN.
        let beside = folder(), date = ScanDate(kind: ScanDateKind.allCases[0], day: ScanDay("2030-12-31")!)
        try fm.createDirectory(at: beside.appendingPathComponent(LibraryStore.scan), withIntermediateDirectories: true)
        try TextKept.keep([page("one"), page("two"), page("three")], in: beside)
        try ScanDates.keep([date], in: beside)
        try Data(#"{"pages":[{"page":1,"receipt":{"shop":"Made-up shop"}}]}"#.utf8).write(to: beside.appendingPathComponent("receipt.json"))
        var doc = try l.add([NewDoc(made("Scan.pdf", 3), side: beside)], to: home)[0]
        let reminder = DocReminder(at: Date(timeIntervalSince1970: 2_000_000_000), text: "Pay"), scan = doc.id
        doc = try l.update(doc.id) { (d: inout Doc) in
            (d.reminder, d.starred) = (reminder, true)
            if place == .pin { d.lock = lock }
        }!
        check("\(what): a scan", doc.scanned)

        func still(_ step: String, _ doc: Doc, line: Int = #line) {
            check("\(what), \(step): private", l.tree.isPrivate(doc) == (place != .open), line: line)
            same("\(what), \(step): folder", doc.folder, home, line: line)
            same("\(what), \(step): PIN", doc.lock, place == .pin ? lock : nil, line: line)
            same("\(what), \(step): reminder", doc.reminder, replaces ? reminder : nil, line: line)
            same("\(what), \(step): star", doc.starred, replaces, line: line)
            same("\(what), \(step): the same document", doc.id == scan, replaces, line: line)
            check("\(what), \(step): its file", fm.fileExists(atPath: l.file(of: doc).path), line: line)
            if replaces { same("\(what), \(step): name", doc.name, "Scan", line: line) }
        }

        // Edit PDF put something on the first page: that is read again.
        doc = try tool(l, doc, "edited", replaces: replaces, anew: [0])
        still("edited", doc)
        same("\(what), edited: text", words(l, doc), [nil, "two", "three"])
        check("\(what), edited: receipt", shops(l, doc).contains("Made-up shop"))
        check("\(what), edited: no pages of a scan", !doc.scanned)
        same("\(what), edited: dates", ScanDates.kept(in: l.side(of: doc)), replaces ? [date] : [])

        doc = try tool(l, doc, "signed", replaces: replaces) { $0.signed = true }
        still("signed", doc)
        same("\(what), signed: text", words(l, doc), [nil, "two", "three"])
        check("\(what), signed: receipt", shops(l, doc).contains("Made-up shop"))
        same("\(what), signed: dates", ScanDates.kept(in: l.side(of: doc)), replaces ? [date] : [])

        // Pages: the last one goes to the front, turned; the first one goes; a new one comes to the end.
        let signed = doc.signed
        doc = try tool(l, doc, "pages", replaces: replaces, pages: [2, 1, nil], anew: [0]) { $0.signed = signed }
        still("pages", doc)
        check("\(what), pages: signed", doc.signed)
        same("\(what), pages: text", words(l, doc), [nil, "two", nil])
        check("\(what), pages: receipt", shops(l, doc).contains("Made-up shop"))
        same("\(what), pages: dates of a page that may be gone", ScanDates.kept(in: l.side(of: doc)), [])

        // Something is covered: nothing tells what it was.
        doc = try tool(l, doc, "covered", replaces: replaces, pages: [0, nil, 2], anew: [1])
        same("\(what), covered: text", words(l, doc), nil)
        check("\(what), covered: receipt", !shops(l, doc).contains("Made-up shop"))

        // Convert makes a new document of another kind, always.
        let word = try tool(l, doc, "converted", replaces: false, ext: "docx")
        check("\(what), converted: private", l.tree.isPrivate(word) == (place != .open))
        same("\(what), converted: folder", word.folder, home)
        check("\(what), converted: nothing beside it", !fm.fileExists(atPath: l.side(of: word).path))
        if !replaces {
            let first = l.docs.first { $0.id == scan }!
            check("\(what): the scan is as it was", first.scanned && first.reminder == reminder && words(l, first) == ["one", "two", "three"])
        }
    }
}

// Two tools have the same document open; one of them has given it a new file meanwhile.
do {
    let l = LibraryStore(dir: folder()) { Int(((try? fm.attributesOfItem(atPath: $0.path))?[.size] as? NSNumber)?.intValue ?? 0) }
    func begin() throws -> (old: Doc, new: Doc) {
        let beside = folder()
        try TextKept.keep([page("one"), page("two")], in: beside)
        try Data(#"{"pages":[{"page":0,"receipt":{"shop":"First shop"}}]}"#.utf8).write(to: beside.appendingPathComponent("receipt.json"))
        let old = try l.add([NewDoc(made("Bill.pdf", 2), side: beside)])[0]
        Thread.sleep(forTimeInterval: 0.01)
        // The other tool turned the pages' order round, and laid something of its own beside them.
        let new = try tool(l, old, "pages", replaces: true, pages: [1, 0])
        try l.beside(new) { try Data("own".utf8).write(to: $0.appendingPathComponent("own")) }
        same("the receipt is on the second page now", shops(l, new).contains(#""page":1"#), true)
        return (old, new)
    }
    func beside(_ doc: Doc) -> [String] { ((try? fm.contentsOfDirectory(atPath: l.side(of: doc).path)) ?? []).sorted() }

    for keepsBeside in [true, false] {
        for pages in [nil, [0, 1]] as [[Int?]?] {
            let (old, new) = try begin()
            let last = try l.takePlace(of: old.id, with: made("Small.pdf", 2), opened: old.changed, asked: new.changed, keepsBeside: keepsBeside, pages: pages)!
            same("nothing of the newer version lies beside the older pages, \(keepsBeside), \(pages == nil)", beside(last), [])
        }
    }
    let (old, new) = try begin()
    var said = ""
    do { _ = try l.takePlace(of: old.id, with: made("Small.pdf", 2), opened: old.changed, asked: old.changed) } catch let error as LibraryError { said = error.errorDescription ?? "" }
    check("a change that nobody was asked about stops it: \(said)", said.contains("just changed"))
    check("and the document is as it was", l.docs.first { $0.id == new.id } == new && beside(new).contains("own"))
    let small = try l.takePlace(of: new.id, with: made("Small.pdf", 2), opened: new.changed, asked: new.changed, keepsBeside: true)!
    same("the version that is open keeps all", beside(small), ["own", "receipt.json", "text.json"])
    let turned = try l.takePlace(of: small.id, with: made("Turned.pdf", 2), opened: small.changed, asked: small.changed, side: l.handOver(small, pages: [1, 0], replacing: true, in: folder()), pages: [1, 0])!
    same("its text goes with its pages", words(l, turned), ["one", "two"])
    check("and its receipt", shops(l, turned).contains(#""page":0"#))
    same("one that is gone", try l.takePlace(of: "gone", with: made("Small.pdf", 2), opened: nil, asked: nil), nil)
}

// What doesn't fit goes nowhere.
do {
    let from = folder(), to = folder()
    try TextKept.keep([page("one")], in: from)
    try TextKept.follow(from, to: to, pages: [nil, 4])
    same("no page of it", TextKept.layout(in: to) == nil, true)
    try TextKept.follow(from, to: to, pages: [0], anew: [0])
    same("all are read again", TextKept.layout(in: to) == nil, true)
    try TextKept.follow(from, to: to, pages: [0, 0])
    same("a page that is there twice", TextKept.layout(in: to)?.map { $0?.text }, ["one", "one"])
}

try? fm.removeItem(at: root)
print("Handover: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
