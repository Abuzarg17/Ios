import Foundation

// Checks for My files on the iPhone; run by Tests/run-library-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

let fm = FileManager.default
let root = fm.temporaryDirectory.appendingPathComponent("library-checks-\(UUID().uuidString)", isDirectory: true)
try fm.createDirectory(at: root, withIntermediateDirectories: true)
defer { try? fm.removeItem(at: root) }

func made(_ name: String, _ text: String = "x") -> URL {
    let folder = root.appendingPathComponent(UUID().uuidString, isDirectory: true)
    try! fm.createDirectory(at: folder, withIntermediateDirectories: true)
    let url = folder.appendingPathComponent(name)
    try! Data(text.utf8).write(to: url)
    return url
}

func text(_ url: URL) -> String? { (try? Data(contentsOf: url)).map { String(decoding: $0, as: UTF8.self) } }

func library(_ name: String = UUID().uuidString, pages: Int = 0) -> LibraryStore {
    LibraryStore(dir: root.appendingPathComponent(name, isDirectory: true)) { $0.pathExtension.lowercased() == "pdf" ? pages : 0 }
}

// Keeping, and reading it again after a restart.
do {
    let l = library("restart", pages: 3)
    let a = try l.add([NewDoc(made("Letter.PDF", "one"))])[0]
    same("name", a.name, "Letter")
    same("ending in small letters", a.ext, "pdf")
    same("pages", a.pages, 3)
    same("content", text(l.file(of: a)), "one")
    let b = try l.add([NewDoc(made("Letter.pdf", "two"))])[0]
    same("a taken name gets a number", b.name, "Letter (1)")
    let c = try l.add([NewDoc(made("letter.txt"))])[0]
    same("another type may have the name", c.name, "letter")
    let again = library("restart", pages: 3)
    same("all three are there after a restart", again.docs, l.docs)
    try fm.removeItem(at: l.file(of: b))
    same("a file that is gone isn't listed", library("restart").docs.map(\.name), ["Letter", "letter"])
    try Data("{".utf8).write(to: root.appendingPathComponent("restart/index.json"))
    let found = library("restart", pages: 3)
    same("a damaged index loses no document", Set(found.docs.map(\.fileName)), ["Letter.pdf", "letter.txt"])
    same("nor its pages", found.docs.first { $0.ext == "pdf" }?.pages, 3)
}

// Moving instead of copying, and all or none.
do {
    let l = library()
    let file = made("Scan.pdf", "s")
    try l.add([NewDoc(file, name: "Trip", take: true)])
    check("a file that is taken is moved", !fm.fileExists(atPath: file.path))
    let one = made("One.pdf"), missing = root.appendingPathComponent("not-there.pdf")
    do {
        try l.add([NewDoc(one, take: true), NewDoc(missing)])
        check("a missing file fails", false)
    } catch { check("says so", error.localizedDescription == "The file couldn't be kept. The iPhone may be full.") }
    same("none of them is kept", l.docs.map(\.name), ["Trip"])
    check("and the taken one is back where it was", fm.fileExists(atPath: one.path))
    let left = try fm.contentsOfDirectory(atPath: l.dir.path).filter { $0 != "index.json" }
    same("nothing is left behind", left, [l.docs[0].id])
}

// Folders, moving and the bin.
do {
    let l = library()
    let work = try l.addFolder("Work"), bills = try l.addFolder("Bills", to: work.id)
    same("folders of one name get a number", try l.addFolder("work").name, "work (1)")
    let d = try l.add([NewDoc(made("May.pdf"))], to: bills.id)[0]
    same("inside", l.tree.under(work.id).map(\.name), ["Bills", "May"])
    try l.move([work.id], to: bills.id)
    same("a folder can't go into itself", l.tree[work.id]?.folder, nil)
    try l.move([work.id], to: work.id)
    same("nor straight into itself", l.tree[work.id]?.folder, nil)
    try l.move([d.id], to: nil)
    same("moved to the top", l.tree[d.id]?.folder, nil)
    try l.move([d.id], to: bills.id)
    try l.bin([work.id])
    check("what is in a binned folder is binned", l.tree.isBinned(l.tree[d.id]!))
    same("the bin shows the folder only", l.tree.bin(of: nil).map(\.name), ["Work"])
    check("hidden from lists", l.tree.isHidden(l.tree[d.id]!))
    try l.restore([d.id])
    same("out of a binned folder to the top", l.tree[d.id]?.folder, nil)
    try l.restore([work.id])
    same("back", l.tree.children(nil).map(\.name).sorted(), ["May", "Work", "work (1)"])
    let e = try l.add([NewDoc(made("June.pdf"))], to: bills.id)[0]
    let file = l.file(of: e)
    try l.delete([work.id])
    same("deleted with all it held", l.docs.map(\.name).sorted(), ["May", "work (1)"])
    check("the file too", !fm.fileExists(atPath: file.path))
}

// Copying.
do {
    let l = library()
    let f = try l.addFolder("A")
    let d = try l.add([NewDoc(made("x.txt", "hello"))], to: f.id) { $0.starred = true }[0]
    try l.beside(d) { try Data("side".utf8).write(to: $0.appendingPathComponent("text.json")) }
    let copy = try l.copy([f.id], to: nil)[0]
    same("the copy's name", copy.name, "A (1)")
    let x = l.tree.children(copy.id)[0]
    same("the content", text(l.file(of: x)), "hello")
    same("what stands beside it", text(l.side(of: x).appendingPathComponent("text.json")), "side")
    check("the star stays behind", !x.starred)
    let into = try l.copy([f.id], to: f.id)[0]
    same("a folder copied into itself holds what it held before", l.tree.under(into.id).map(\.name), ["x"])
}

// Replacing, renaming.
do {
    let l = library(pages: 2)
    let d = try l.add([NewDoc(made("Plan.pdf", "old"))])[0]
    try l.beside(d) { try Data("t".utf8).write(to: $0.appendingPathComponent("text.json")) }
    let new = try l.replace(d.id, with: made("other.pdf", "newer")) { $0.signed = true }!
    same("content", text(l.file(of: new)), "newer")
    check("changed", new.signed && new.size == 5 && new.changed > d.changed)
    check("what was read from the old one is gone", !fm.fileExists(atPath: l.side(of: new).path))
    let kept = try l.add([NewDoc(made("Same pages.pdf", "large"))])[0]
    try l.beside(kept) { try Data("t".utf8).write(to: $0.appendingPathComponent("text.json")) }
    let smaller = try l.replace(kept.id, with: made("other.pdf", "small"), side: l.side(of: kept))!
    same("what still fits can stay beside it", text(l.side(of: smaller).appendingPathComponent("text.json")), "t")
    do { try l.replace(d.id, with: made("x.txt")); check("another type fails", false) } catch { same("message", error.localizedDescription, "This is another type of file.") }
    same("and leaves it as it was", text(l.file(of: l.tree[d.id]!)), "newer")
    try l.beside(d) { _ in check("nothing is written beside a file that changed", false) }
    let r = try l.update(d.id) { $0.name = "Plan: B?" }!
    same("a file's name can't have these", r.name, "Plan  B")
    same("the file goes by the name", text(l.file(of: r)), "newer")
    same("gone", try l.update("nobody") { $0.name = "x" }, nil)
}

// Privacy: what is made from something private stays private.
do {
    let l = library()
    let lock = ItemLock(pin: "hash", face: false)
    let shut = try l.addFolder("Private", lock: lock)
    let d = try l.add([NewDoc(made("Pay.pdf"))], to: shut.id)[0]
    let part = try l.add([NewDoc(made("Pay page 1.pdf"))], from: [d])[0]
    same("stays in the locked folder", part.folder, shut.id)
    let open = try l.add([NewDoc(made("Diary.pdf"))]) { $0.lock = lock }[0]
    same("gets the PIN of what it was made from", try l.add([NewDoc(made("Diary text.txt"))], from: [open])[0].lock, lock)
    let safe = try l.add([NewDoc(made("Key.pdf"))], to: LibraryStore.safe)[0]
    same("stays in the Safe", try l.add([NewDoc(made("Key 2.pdf"))], from: [safe])[0].folder, LibraryStore.safe)
    same("lists of everything don't show what is behind a PIN", l.tree.open(nil).map(\.name), ["Private", "Diary", "Diary text"])
    try l.bin([safe.id])
    same("the Safe has a bin of its own", l.tree.bin(of: LibraryStore.safe).map(\.name), ["Key"])
    same("which nobody else sees", l.tree.bin(of: nil), [])
    try l.restore([safe.id])
    same("back into the Safe", l.tree[safe.id]?.folder, LibraryStore.safe)
}

// The folders PrintJet makes by itself.
do {
    let l = library("auto")
    let id = try l.folderFor(.idCards)
    same("made once", try l.folderFor(.idCards), id)
    same("its name", l.tree[id]?.name, "ID cards")
    same("known after a restart", try library("auto").folderFor(.idCards), id)
    try l.delete([id!])
    same("deleted: not made again", try l.folderFor(.idCards), nil)
}

// Sorting and filters.
do {
    func doc(_ name: String, _ ext: String = "pdf", size: Int64 = 1, at: TimeInterval = 0, folder: Bool = false) -> Doc {
        var d = Doc(name: name, ext: folder ? "" : ext, size: size)
        d.isFolder = folder
        d.created = Date(timeIntervalSince1970: at)
        d.changed = d.created
        return d
    }
    let list = [doc("page 10", size: 5, at: 3), doc("Page 9", size: 9, at: 1), doc("übung", size: 5, at: 2), doc("Zoo", folder: true), doc("alpha", folder: true)]
    same("by name", DocSort.nameUp.of(list).map(\.name), ["alpha", "Page 9", "page 10", "übung", "Zoo"])
    same("and back", DocSort.nameDown.of(list).map(\.name), ["Zoo", "übung", "page 10", "Page 9", "alpha"])
    same("newest first", DocSort.createdNew.of(Array(list.prefix(3))).map(\.name), ["page 10", "übung", "Page 9"])
    same("by size, folders last", DocSort.sizeLarge.of(list) { $0.name == "Zoo" ? 4 : 1 }.map(\.name), ["Page 9", "page 10", "übung", "Zoo", "alpha"])
    var scan = doc("Scan")
    scan.scanned = true
    scan.pages = 20
    let kinds = [scan, doc("a"), doc("b", "docx"), doc("c", "xlsx"), doc("d", "pps"), doc("e", "txt"), doc("f", "png")]
    func fit(_ f: DocFilter...) -> [String] { kinds.filter { f.fit($0) }.map(\.name) }
    same("large", fit(.large), ["Scan"])
    same("PDF is none of the own scans", fit(.pdf), ["a"])
    same("other formats", fit(.other), ["f"])
    same("any of several", fit(.doc, .xls), ["b", "c"])
    same("all", fit(), kinds.map(\.name))
    same("tapped twice", [DocFilter]().toggled(.pdf).toggled(.doc).toggled(.pdf), [.doc])
    same("the chosen ones stand first", [DocFilter.ppt].chips.prefix(2).map(\.title), ["PPT", "Starred"])
}

// A replacement whose list can't be written leaves the old file, its size and what is beside it.
do {
    let l = library()
    let d = try l.add([NewDoc(made("deed.pdf", "old"))])[0]
    try l.beside(d) { try Data("read".utf8).write(to: $0.appendingPathComponent("text.txt")) }
    // A folder with something in it can't be written over by a file.
    let index = l.dir.appendingPathComponent("index.json")
    try FileManager.default.removeItem(at: index)
    try FileManager.default.createDirectory(at: index.appendingPathComponent("x"), withIntermediateDirectories: true)
    do { try l.replace(d.id, with: made("other.pdf", "newer")); check("a list that can't be written fails", false) } catch {
        same("it says so", error.localizedDescription, "The list of files couldn't be saved. The iPhone may be full.")
    }
    same("the old file is there", try String(contentsOf: l.file(of: d), encoding: .utf8), "old")
    same("and what was beside it", try String(contentsOf: l.side(of: d).appendingPathComponent("text.txt"), encoding: .utf8), "read")
    same("nothing half-made", try FileManager.default.contentsOfDirectory(atPath: l.dir.path).filter { $0.hasSuffix(".part") }, [])
}

// Names.
do {
    let day = Calendar.current.date(from: DateComponents(year: 2026, month: 12, day: 22, hour: 9, minute: 5))!
    let en = Locale(identifier: "en_GB")
    same("usual", DocNames.name(DocNames.usual, day, number: 1, locale: en), "Dec 22, Doc 1")
    same("with a time", DocNames.name([.init(kind: .date, value: "dd-MM-yy"), .init(kind: .time, value: "H.mm"), .init(kind: .text, value: "Trip ")], day, number: 1, locale: en), "22-12-26 - 9.05 - Trip")
    var d = Doc(name: DocNames.name(DocNames.usual, day, number: 2), ext: "txt")
    d.created = day
    var p = d
    p.name = "Other"
    p.ext = "pdf"
    same("a name of today isn't used again", DocNames.number([d, p], DocNames.usual, now: day), 3)
    same("tomorrow it begins again", DocNames.number([d, p], DocNames.usual, now: day.addingTimeInterval(86400)), 1)
    same("cleaned", LibraryStore.clean(" ..a/b:c* "), "a b c")
    same("nothing left", LibraryStore.clean("..."), "Document")
    let long = LibraryStore.clean(String(repeating: "ü", count: 300), ending: " page 3")
    check("a long name is cut and keeps its ending", long.utf8.count <= 200 && long.hasSuffix("ü page 3"))
    let tree = DocTree([Doc(name: "Plan", ext: "pdf")])
    func problem(_ n: String, _ e: String = "pdf") -> String? { LibraryStore.problem(n, ext: e, isFolder: false, folder: nil, tree: tree) }
    same("taken", problem("plan"), "There is already a file with this name.")
    same("another type", problem("plan", "txt"), nil)
    same("empty", problem("  "), "Enter a name.")
    same("dot", problem(".x"), "A name can't start with a dot.")
    check("forbidden", problem("a?b")?.hasPrefix("A name can't have any of these:") == true)
    same("too long", problem(String(repeating: "x", count: 201)), "This name is too long.")
}

print("My files: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
