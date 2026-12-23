import Foundation

// Checks of PINs, waiting times, what asks for which PIN, and the Safe. Nothing here is a real document.
var passed = 0, failed = 0
func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}
func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

let fm = FileManager.default
let work = fm.temporaryDirectory.appendingPathComponent("printjet-lock-\(UUID().uuidString)", isDirectory: true)
try fm.createDirectory(at: work, withIntermediateDirectories: true)

func made(_ name: String, _ text: String = "x") throws -> URL {
    let dir = work.appendingPathComponent(UUID().uuidString, isDirectory: true)
    try fm.createDirectory(at: dir, withIntermediateDirectories: true)
    let file = dir.appendingPathComponent(name)
    try Data(text.utf8).write(to: file)
    return file
}

/// What an iPhone would leave out of its backup: noted by the names of the folders.
final class Outside {
    var names: Set<String> = []
    var refuses = false
    var shelter: LibraryStore.Shelter {
        LibraryStore.Shelter(set: { url, on in
            if self.refuses, on { throw CocoaError(.fileWriteUnknown) }
            if on { self.names.insert(url.lastPathComponent) } else { self.names.remove(url.lastPathComponent) }
        }, isSet: { self.names.contains($0.lastPathComponent) })
    }
}

func dir() -> URL { work.appendingPathComponent(UUID().uuidString, isDirectory: true) }
func text(_ url: URL) -> String { (try? String(contentsOf: url, encoding: .utf8)) ?? "" }

/// Every file that was ever put into [l], by its text, whatever became of its entry.
func texts(_ l: LibraryStore) -> [String] { l.docs.filter { !$0.isFolder }.map { text(l.file(of: $0)) }.sorted() }

// PINs as they are kept.
do {
    let a = Pins.keep("0427"), b = Pins.keep("0427")
    check("the right one", Pins.matches("0427", a))
    check("a wrong one", !Pins.matches("0428", a) && !Pins.matches("427", a) && !Pins.matches("", a))
    check("two kept forms differ", a != b && Pins.matches("0427", b))
    check("it isn't in there", !a.contains("0427"))
    // Worked out with Python's hashlib.pbkdf2_hmac("sha256", b"1234", b"0123456789abcdef", 1000).
    check("the usual PBKDF2", Pins.matches("1234", "1000:MDEyMzQ1Njc4OWFiY2RlZg==:lthrw4diKhMqjsP6Pb8Ut8JakDM53i2wZ0MKCGR8gn4="))
    for bad in [nil, "", "::", "0:AAAA:AAAA", "1000:AAAA:", "-5:AAAA:AAAA", "x:y:z", "1000:MDEyMzQ1Njc4OWFiY2RlZg==:AAAA", "99999999999:AAAA:AAAA"] as [String?] {
        check("not one of ours: \(bad ?? "nil")", !Pins.matches("1234", bad))
    }
}

// Waiting after wrong ones.
do {
    // Seconds since the iPhone was started: the time of day has no part in it.
    let start = 50_000.0
    var t = PinTries(), waits: [Int] = []
    for _ in 0..<12 {
        t.failed(start)
        waits.append(Int(t.left(start)))
    }
    same("more and more, up to a quarter of an hour", waits, [0, 0, 0, 0, 30, 60, 300, 900, 900, 900, 900, 900])
    same("it runs down", Int(t.left(start + 600)), 300)
    same("and is over", Int(t.left(start + 900)), 0)
    check("forgotten after a day", t.isOver(start + 90000) && !t.isOver(start + 1000))
    // The iPhone was restarted: the wait begins again, but it ends, and nothing is forgotten by it.
    check("a restart ends nothing", !t.isOver(20))
    same("the wait begins again", Int(t.left(20)), 900)
    same("doesn't lock anybody out", Int(t.left(920)), 0)
    // As an older PrintJet kept it, with the time of day.
    var old = try JSONDecoder().decode(PinTries.self, from: Data(#"{"count": 8, "at": 700000000}"#.utf8))
    check("an older one still counts", !old.isOver(5000) && old.left(5000) == 900 && old.left(5900) == 0)
    let now = PinTries.clock()
    check("the clock runs", now > 0 && PinTries.clock() >= now)
}

// The state: an older version's, and which PIN of the Safe is which.
do {
    let old = try JSONDecoder().decode(LockState.self, from: Data("{\"safe\":\"x\"}".utf8))
    check("what is missing gets its usual value", old.safeVisible && old.nextFace && old.safe == "x" && old.app == nil)
    var s = LockState()
    s.safe = Pins.keep("3333")
    s.decoy = Pins.keep("4444")
    same("the real one", s.safePin("3333"), .real)
    same("the false one", s.safePin("4444"), .falseOne)
    same("none", s.safePin("5555"), nil)
    // Finding 6: whoever was given the false PIN makes one of their own. All has to look as if theirs were the real one.
    check("with the real PIN there is a false one", s.hasFalse(for: .real))
    check("with the false one there seems to be none", !s.hasFalse(for: .falseOne))
    let theirs = LockState.newFalse(for: .falseOne)
    s.set(theirs, Pins.keep("5555"))
    same("theirs opens another Safe", s.safePin("5555").map { $0.folder }, LibraryStore.decoyOfDecoy)
    check("now there is one for them too", s.hasFalse(for: .falseOne))
    same("three Safes", Set(SafePin.allCases.map(\.folder)).count, 3)
    check("each is one", SafePin.allCases.allSatisfy { LibraryStore.isSafe($0.folder) })
}

// What asks for which PIN.
do {
    let l = LibraryStore(dir: dir())
    func lock(_ pin: String) -> ItemLock { ItemLock(pin: pin, face: true) }
    let outer = try l.addFolder("Outer"), inner = try l.addFolder("Inner", to: outer.id, lock: lock("inner"))
    let deep = try l.add([NewDoc(try made("Deep.txt"))], to: inner.id)[0]
    try l.update(deep.id) { $0.lock = lock("deep") }
    let open = try l.add([NewDoc(try made("Open.txt"))])[0], safe = try l.add([NewDoc(try made("Hidden.txt"))], to: LibraryStore.safe)[0]
    func asks(_ docs: [Doc], inside: Bool = false, open: OpenPins = OpenPins(), hasSafe: Bool = true) -> [String] {
        PinNeed.all(docs, l.tree, open: open, hasSafe: hasSafe, inside: inside).map(\.key)
    }
    same("nothing for one without", asks([open]), [])
    // Finding 2: opening a folder asks only for its own.
    same("opening a folder with locked ones in it", asks([outer]), [])
    same("deleting or sharing it", asks([outer], inside: true), ["inner", "deep"])
    same("a document: the folders around it first", asks([deep]), ["inner", "deep"])
    same("not what is open", asks([deep], open: OpenPins(pins: ["inner"])), ["deep"])
    same("each once", asks([deep, inner, deep], inside: true), ["inner", "deep"])
    same("in the Safe", asks([safe]), [LibraryStore.safe])
    same("not if the Safe is open", asks([safe], open: OpenPins(safe: LibraryStore.safe)), [])
    same("another Safe doesn't open it", asks([safe], open: OpenPins(safe: LibraryStore.decoy)), [LibraryStore.safe])
    // Finding 15: a Safe without a PIN asks for none, as every one would be wrong.
    same("a Safe without a PIN", asks([safe], hasSafe: false), [])
    // An old entry of a document that was locked meanwhile.
    var before = l.tree[deep.id]!
    before.lock = nil
    same("as it is now", asks([before]), ["inner", "deep"])

    // What stays open: only what is on the screen.
    let all = OpenPins(pins: ["inner", "deep", "other"], safe: LibraryStore.safe)
    same("with the document open", all.used(by: [deep.id], l.tree), OpenPins(pins: ["inner", "deep"]))
    same("with nothing open", all.used(by: [], l.tree), OpenPins())
    same("with a document of the Safe", all.used(by: [safe.id], l.tree), OpenPins(safe: LibraryStore.safe))
    same("with the Safe itself", all.used(by: [LibraryStore.safe], l.tree), OpenPins(safe: LibraryStore.safe))
    try l.bin([safe.id])
    same("a binned one counts as in the Safe", asks([safe]), [LibraryStore.safe])

    // Deleted for good, a folder takes along what was binned out of it before.
    let old = try l.addFolder("Old"), gone = try l.add([NewDoc(try made("Gone.txt"))], to: old.id)[0]
    try l.update(gone.id) { $0.lock = lock("gone") }
    try l.bin([gone.id])
    same("the binned one alone doesn't count", asks([l.tree[old.id]!], inside: true), [])
    same("but it goes with the folder", asks(l.tree.whole([l.tree[old.id]!]), inside: true), ["gone"])
    same("each once, and all of it", l.tree.whole([old, gone, open]).map(\.id).sorted(), [old.id, gone.id, open.id].sorted())
    try l.delete([old.id])
    check("that is so", l.tree[gone.id] == nil)

    // Side 2 of a print, or the print screen, after PrintJet was left.
    func pin(_ ids: [String], hasSafe: Bool = true) -> PrintPin { PrintPin.of(ids, l.tree, hasSafe: hasSafe) }
    same("a print from a locked document", pin([deep.id]), .pins)
    same("from the Safe", pin([safe.id]), .pins)
    same("of several, one of them locked", pin([open.id, deep.id]), .pins)
    same("whose PIN was taken away since", pin([open.id]), .nobody)
    same("of which nobody knows the document", pin([]), .owner)
    same("whose document is gone", pin(["gone"]), .owner)
    same("one of them is gone, the other isn't private", pin([open.id, "gone"]), .owner)
    same("one of them is gone, the other is locked", pin([deep.id, "gone"]), .pins)
    same("the PIN of the Safe is lost", pin([safe.id], hasSafe: false), .owner)
    let secret = PrintOrigin(docs: [deep.id], isPrivate: true), plain = PrintOrigin(isPrivate: false)
    same("private pages make it private", PrintOrigin.of([plain, secret, nil]), secret)
    same("two private ones", PrintOrigin.of([secret, PrintOrigin(docs: [safe.id], isPrivate: true)]).docs, [deep.id, safe.id])
    same("one that nothing is known of", PrintOrigin.of([plain, nil]).isPrivate, nil)
    same("none that is private", PrintOrigin.of([plain, plain]), plain)

    // The bin: deleting for good asks as sharing does, also for what a folder in it holds.
    try l.bin([outer.id])
    same("a folder in the bin with locked ones in it", asks(l.tree.bin(of: nil), inside: true), ["inner", "deep"])
    try l.restore([outer.id])

    // Names outside the app.
    let cv = try l.add([NewDoc(try made("CV.pdf"))])[0]
    try l.update(cv.id) { $0.lock = lock("cv") }
    // Finding 13.
    same("one that begins alike", PublicName.of("CV Anna", l.tree), "CV Anna")
    for title in ["CV", "cv", "CV.pdf", "CV (signed)", "CV (1)", "CV page 3", "CV, page 12", "CV, pages 2-4", "CV, 5 pages", "CV (signed) (2).pdf"] { same(title, PublicName.of(title, l.tree), PublicName.locked) }
    same("in a locked folder", PublicName.of("Deep, page 1", l.tree), PublicName.locked)
    same("any other", PublicName.of("Passport photos", l.tree), "Passport photos")
}

// The Safe: its files aren't in the backup, and its names in no list that is.
do {
    let at = dir(), out = Outside()
    var l = LibraryStore(dir: at, shelter: out.shelter)
    let open = try l.add([NewDoc(try made("Open.txt", "open"))])[0]
    let will = try l.add([NewDoc(try made("Will.txt", "will"))])[0]
    try l.move([will.id], to: LibraryStore.safe)
    let sub = try l.addFolder("Taxes", to: LibraryStore.safe), deep = try l.add([NewDoc(try made("Deep.txt", "deep"))], to: sub.id)[0]
    let fake = try l.add([NewDoc(try made("Fake.txt", "fake"))], to: LibraryStore.decoy)[0]
    let index = at.appendingPathComponent("index.json"), list = at.appendingPathComponent("safe.json")
    check("left out of the backup", [will.id, deep.id, fake.id, "safe.json"].allSatisfy(out.names.contains) && !out.names.contains(open.id))
    check("their names too", !["Will", "Taxes", "Deep", "Fake"].contains { text(index).contains($0) } && text(list).contains("Taxes"))
    l = LibraryStore(dir: at, shelter: out.shelter)
    same("after a new start", l.tree[deep.id]?.folder, sub.id)
    same("the folder too", l.tree[sub.id]?.folder, LibraryStore.safe)
    same("in its own Safe", l.tree[fake.id]?.folder, LibraryStore.decoy)

    // A file that is replaced stays out of it.
    out.names.remove(will.id)
    try l.replace(will.id, with: try made("n.txt", "will 2"))
    check("replaced", out.names.contains(will.id))
    // In the bin of the Safe, and back.
    try l.bin([will.id])
    check("in the Safe's bin", out.names.contains(will.id) && !text(index).contains("Will"))
    try l.restore([will.id])
    same("back in the Safe", l.tree[will.id]?.folder, LibraryStore.safe)

    // A backup restored on a new iPhone: neither the files of the Safe nor its list.
    let new = dir()
    try fm.copyItem(at: at, to: new)
    for name in out.names { try? fm.removeItem(at: new.appendingPathComponent(name)) }
    let restored = LibraryStore(dir: new, shelter: Outside().shelter)
    same("the rest is there, and nothing else", restored.docs.map(\.name), ["Open"])
    same("and can be opened", texts(restored), ["open"])
    _ = try restored.add([NewDoc(try made("Later.txt"))], to: LibraryStore.safe)
    same("a new Safe can be used", restored.docs.count, 2)

    // The same, from a PrintJet that had one list for all.
    let older = dir()
    try fm.copyItem(at: at, to: older)
    let both = try JSONSerialization.jsonObject(with: Data(contentsOf: list)) as! [String: Any], first = try JSONSerialization.jsonObject(with: Data(contentsOf: index)) as! [String: Any]
    try JSONSerialization.data(withJSONObject: ["docs": (first["docs"] as! [Any]) + (both["docs"] as! [Any])]).write(to: older.appendingPathComponent("index.json"))
    try fm.removeItem(at: older.appendingPathComponent("safe.json"))
    var one = LibraryStore(dir: older, shelter: out.shelter)
    same("all are there", one.docs.count, l.docs.count)
    try one.update(open.id) { $0.starred = true }
    check("and part ways", !text(older.appendingPathComponent("index.json")).contains("Taxes"))
    one = LibraryStore(dir: older, shelter: out.shelter)
    same("with nothing lost", one.docs.count, l.docs.count)

    // Out of the Safe: in the backup again.
    try l.move([will.id], to: nil)
    check("in the backup again", !out.names.contains(will.id) && text(index).contains("Will") && !text(list).contains("Will"))
    same("with its text", text(l.file(of: l.tree[will.id]!)), "will 2")
    // The last one leaves: the list goes.
    try l.delete([fake.id, sub.id])
    check("no list for an empty Safe", !fm.fileExists(atPath: list.path))
    same("deleted for good", Set(l.docs.map(\.name)), ["Open", "Will"])
}

// PrintJet is closed at any moment while something goes into the Safe or out of it.
do {
    for goesIn in [true, false] {
        let at = dir(), out = Outside(), l = LibraryStore(dir: at, shelter: out.shelter)
        let folder = try l.addFolder("F")
        let doc = try l.add([NewDoc(try made("Doc.txt", "text"))], to: goesIn ? folder.id : LibraryStore.safe)[0]
        _ = try l.add([NewDoc(try made("Other.txt", "other"))], to: LibraryStore.safe)
        try l.update(doc.id) { $0.starred = true }
        func lists() -> [String: Data] { Dictionary(uniqueKeysWithValues: ["index.json", "safe.json"].map { ($0, try! Data(contentsOf: at.appendingPathComponent($0))) }) }
        let before = lists(), marks = out.names
        try l.move([doc.id], to: goesIn ? LibraryStore.safe : folder.id)
        let after = lists()
        // The list it goes into is written first, so one is new and the other old. The marks may be old or new.
        let first = goesIn ? "safe.json" : "index.json", second = goesIn ? "index.json" : "safe.json"
        for (named, names) in [("old", marks), ("new", out.names)] {
            let there = dir(), phone = Outside()
            try fm.copyItem(at: at, to: there)
            try after[first]!.write(to: there.appendingPathComponent(first))
            try before[second]!.write(to: there.appendingPathComponent(second))
            phone.names = names
            let again = LibraryStore(dir: there, shelter: phone.shelter), found = again.docs.filter { $0.id == doc.id }
            same("there once, \(goesIn ? "in" : "out"), \(named) marks", found.count, 1)
            check("with what belonged to it", found.first?.starred == true && text(again.file(of: found[0])) == "text")
            check("not in the open", again.tree.isInSafe(found[0]) && phone.names.contains(doc.id))
        }
        // Closed after both lists, before the mark: it mustn't stay out of the backup without a word.
        let phone = Outside()
        phone.names = marks
        let again = LibraryStore(dir: at, shelter: phone.shelter)
        same("the mark is put right", phone.names.contains(doc.id), goesIn)
        same("and nothing is lost", texts(again), ["other", "text"])
    }
}

// It really is written where it goes first: looked at the moment the Safe's list has been written.
do {
    let at = dir(), index = at.appendingPathComponent("index.json")
    var seen: [Bool] = []
    let shelter = LibraryStore.Shelter(set: { url, on in if on, url.lastPathComponent == "safe.json" { seen.append(text(index).contains("Moves")) } })
    let l = LibraryStore(dir: at, shelter: shelter), doc = try l.add([NewDoc(try made("Moves.txt"))])[0]
    _ = try l.add([NewDoc(try made("Other.txt"))], to: LibraryStore.safe)
    seen = []
    try l.move([doc.id], to: LibraryStore.safe)
    same("going in, the other list still has it", seen, [true])
    seen = []
    try l.move([doc.id], to: nil)
    same("going out, the other list has it already", seen, [true])
}

// Lists that are damaged, or can't be read.
do {
    let at = dir(), out = Outside(), l = LibraryStore(dir: at, shelter: out.shelter)
    let doc = try l.add([NewDoc(try made("Private.txt", "private"))], to: LibraryStore.safe)[0]
    _ = try l.add([NewDoc(try made("Open.txt", "open"))])
    let list = at.appendingPathComponent("safe.json")
    try Data("{ broken".utf8).write(to: list)
    let again = LibraryStore(dir: at, shelter: out.shelter)
    same("found again, and not in the open", again.tree[doc.id]?.folder, LibraryStore.safe)
    check("the damaged list is kept", text(list.appendingPathExtension("damaged")) == "{ broken")
    try fm.removeItem(at: list)
    same("without a list at all", LibraryStore(dir: at, shelter: out.shelter).tree[doc.id]?.folder, LibraryStore.safe)

    // One that is there but can't be read, as on an iPhone that is still locked: a folder stands in for it.
    let index = at.appendingPathComponent("index.json"), kept = try Data(contentsOf: index)
    try fm.removeItem(at: index)
    try fm.createDirectory(at: index, withIntermediateDirectories: true)
    let closed = LibraryStore(dir: at, shelter: out.shelter)
    check("it knows", closed.isClosed && closed.docs.isEmpty)
    check("and changes nothing", (try? closed.addFolder("X")) == nil && fm.fileExists(atPath: at.appendingPathComponent(doc.id).path))
    try fm.removeItem(at: index)
    try kept.write(to: index)
    closed.reopen()
    same("later all is there", texts(closed), ["open", "private"])
    check("and can be changed", !closed.isClosed && (try? closed.addFolder("X")) != nil)
}

// What was in a locked folder doesn't come out of the bin in the open.
do {
    let l = LibraryStore(dir: dir()), pin = ItemLock(pin: "folder", face: false)
    let folder = try l.addFolder("Private", lock: pin), sub = try l.addFolder("Sub", to: folder.id)
    let doc = try l.add([NewDoc(try made("Passport.txt"))], to: sub.id)[0], own = try l.add([NewDoc(try made("Own.txt"))], to: folder.id)[0]
    try l.update(own.id) { $0.lock = ItemLock(pin: "own", face: false) }
    try l.bin([doc.id, own.id])
    try l.restore([doc.id])
    check("back in its folder it needs none of its own", l.tree[doc.id]?.lock == nil && l.tree[doc.id]?.folder == sub.id)
    try l.bin([doc.id])
    try l.bin([folder.id])
    same("the PIN of the folder is asked for", PinNeed.all([l.tree[doc.id]!], l.tree, open: OpenPins(), hasSafe: false, inside: false).map(\.key), ["folder"])
    try l.restore([doc.id, own.id])
    same("at the top, with the folder's PIN", l.tree[doc.id].map { [$0.folder, $0.lock?.pin] }, [nil, "folder"])
    same("its own stays", l.tree[own.id]?.lock?.pin, "own")
}

// Damaged lists, and one that is older than the file: no PIN and no folder is lost.
do {
    let at = dir(), out = Outside(), l = LibraryStore(dir: at, shelter: out.shelter)
    let folder = try l.addFolder("Private", lock: ItemLock(pin: "a", face: false))
    let doc = try l.add([NewDoc(try made("Will.txt", "will"))], to: folder.id)[0]
    let hidden = try l.add([NewDoc(try made("Hidden.txt", "hidden"))], to: LibraryStore.decoy)[0]
    try l.update(doc.id) { $0.starred = true }
    try l.update(hidden.id) { $0.starred = true }
    let index = at.appendingPathComponent("index.json"), safe = at.appendingPathComponent("safe.json")
    for list in [index, safe] { try Data("{ broken".utf8).write(to: list) }
    let again = LibraryStore(dir: at, shelter: out.shelter)
    check("a damaged list: behind its PIN as before", again.tree[doc.id]?.folder == folder.id && again.tree[folder.id]?.lock?.pin == "a")
    same("and in its own Safe", again.tree[hidden.id]?.folder, LibraryStore.decoy)
    try again.update(doc.id) { $0.starred = true }
    for list in [index, safe] { try Data("{ broken".utf8).write(to: list) }
    check("the broken one didn't replace the good one", LibraryStore(dir: at, shelter: out.shelter).tree[doc.id]?.folder == folder.id)
    check("neither copy in the backup", out.names.isSuperset(of: ["index.previous.json", "safe.previous.json"]))
    let l2 = LibraryStore(dir: at, shelter: out.shelter)
    try l2.openUp(SafePin.allCases.map(\.folder), locks: true)
    check("no list of an empty Safe is left", !fm.fileExists(atPath: at.appendingPathComponent("safe.previous.json").path))

    // Closed after the file got its new name, but before the list did.
    try l2.update(doc.id) { ($0.lock, $0.starred) = (ItemLock(pin: "b", face: false), true) }
    try fm.moveItem(at: l2.file(of: doc), to: at.appendingPathComponent(doc.id).appendingPathComponent("Last will.txt"))
    let renamed = LibraryStore(dir: at, shelter: out.shelter).tree[doc.id]
    check("the new name, and all else as it was", renamed?.name == "Last will" && renamed?.lock?.pin == "b" && renamed?.folder == folder.id && renamed?.starred == true)
}

// Looking for the Safe's PIN with the false one, or by making new ones.
do {
    var state = LockState()
    for _ in 0..<5 {
        state.tried(LockState.safeKey, right: false)
        state.tried(LockState.safeKey, right: true)
        state.tried(LockState.newSafeKey, right: true)
        state.tried("doc", right: false)
        state.tried("doc", right: true)
    }
    check("a right one in between doesn't help", state.tries[LockState.safeKey]!.left() > 0)
    check("nor do new ones that are free", state.tries[LockState.newSafeKey]!.left() > 0)
    check("elsewhere it ends the counting", state.tries["doc"] == nil)
    state.tried("doc", right: false, PinTries.clock() + 90000)
    check("a day later nothing is left of it", state.tries[LockState.safeKey] == nil && state.tries[LockState.newSafeKey] == nil)
}

check("a name with more pages", PublicName.isOf("Contract", "Contract + more") && !PublicName.isOf("Contract", "Contracts + more"))

// PrintJet is closed while a new file made from something private is kept: seen at the moment the list is about to be written.
do {
    for (what, isSafe, copies) in [("a copy with a PIN", false, true), ("a copy in the Safe", true, true), ("one made from a locked one", false, false), ("one made in the Safe", true, false)] {
        let at = dir(), out = Outside(), there = dir()
        var isWatching = false
        let shelter = LibraryStore.Shelter(set: { url, on in
            try out.shelter.set(url, on)
            if isWatching, !fm.fileExists(atPath: there.path), url.lastPathComponent.hasSuffix(".previous.json") { try fm.copyItem(at: at, to: there) }
        }, isSet: out.shelter.isSet)
        let l = LibraryStore(dir: at, shelter: shelter)
        let doc = try l.add([NewDoc(try made("Secret.txt", "secret"))], to: isSafe ? LibraryStore.safe : nil) { if !isSafe { $0.lock = ItemLock(pin: "a", face: false) } }[0]
        isWatching = true
        let new = copies ? try l.copy([doc.id], to: doc.folder)[0] : try l.add([NewDoc(try made("New.txt", "new"))], from: [doc])[0]
        isWatching = false
        check("\(what): seen", fm.fileExists(atPath: there.path))
        let before = LibraryStore(dir: there, shelter: out.shelter)
        check("\(what): nothing in the open", before.docs.allSatisfy(before.tree.isPrivate) && before.docs.contains { $0.id == doc.id })

        // A moment later: the list has it, but its folder isn't ready.
        try fm.moveItem(at: at.appendingPathComponent(new.id), to: at.appendingPathComponent(new.id + ".part"))
        // One that no list knows wasn't complete.
        try fm.createDirectory(at: at.appendingPathComponent("half.part"), withIntermediateDirectories: true)
        let after = LibraryStore(dir: at, shelter: out.shelter)
        check("\(what): it isn't lost, and private", after.tree[new.id].map { after.tree.isPrivate($0) && text(after.file(of: $0)) == (copies ? "secret" : "new") } == true)
        check("\(what): nothing half-made stays", try !fm.contentsOfDirectory(atPath: at.path).contains { $0.hasSuffix(".part") })
    }
}

// What can't be kept out of the backup doesn't go into the Safe, and stays what it was.
do {
    let at = dir(), out = Outside(), l = LibraryStore(dir: at, shelter: out.shelter)
    let doc = try l.add([NewDoc(try made("Doc.txt", "text"))])[0]
    out.refuses = true
    check("refused", (try? l.move([doc.id], to: LibraryStore.safe)) == nil)
    same("where it was", l.tree[doc.id]?.folder, nil)
    check("a new one too", (try? l.add([NewDoc(try made("New.txt"))], to: LibraryStore.safe)) == nil)
    let again = LibraryStore(dir: at, shelter: out.shelter)
    same("also after a new start", again.docs, l.docs)
    same("one", again.docs.count, 1)
}

// PINs taken away: every document is there and can be opened.
do {
    let at = dir(), out = Outside(), l = LibraryStore(dir: at, shelter: out.shelter)
    let locked = try l.addFolder("Locked", lock: ItemLock(pin: "a", face: false))
    _ = try l.add([NewDoc(try made("In it.txt", "1"))], to: locked.id)
    let sub = try l.addFolder("Sub", to: LibraryStore.safe)
    _ = try l.add([NewDoc(try made("Deep.txt", "2"))], to: sub.id)
    let gone = try l.add([NewDoc(try made("Binned.txt", "3"))], to: LibraryStore.safe)[0]
    try l.bin([gone.id])
    let same1 = try l.add([NewDoc(try made("Same.txt", "4"))], to: LibraryStore.decoy)[0]
    _ = try l.add([NewDoc(try made("Same.txt", "5"))], to: LibraryStore.decoyOfDecoy)
    try l.update(same1.id) { $0.lock = ItemLock(pin: "b", face: true) }
    let before = texts(l)
    // Only the false one's.
    let copy = dir()
    try fm.copyItem(at: at, to: copy)
    let half = LibraryStore(dir: copy, shelter: out.shelter)
    try half.openUp([LibraryStore.decoy, LibraryStore.decoyOfDecoy], locks: false)
    same("two ordinary folders", half.tree.children(nil).map(\.name), ["Locked", "Safe", "Safe (1)"])
    check("a document's own PIN stays", half.tree[same1.id]?.lock?.pin == "b" && half.tree[sub.id]?.folder == LibraryStore.safe)
    // All of them.
    try l.openUp(SafePin.allCases.map(\.folder), locks: true)
    check("no PIN, no Safe", l.docs.allSatisfy { $0.lock == nil && !l.tree.isInSafe($0) } && out.names.intersection(l.docs.map(\.id)).isEmpty)
    same("nothing lost", texts(l), before)
    same("the binned one is in the bin", l.tree.bin(of: nil).map(\.id), [gone.id])
    try l.restore([gone.id])
    check("and comes out of it", !l.tree.isBinned(l.tree[gone.id]!))
    same("after a new start", texts(LibraryStore(dir: at, shelter: out.shelter)), before)

    // The PINs are gone without anybody's doing: what only a false one opened is in the Safe.
    let lost = LibraryStore(dir: dir(), shelter: out.shelter)
    for (i, safe) in SafePin.allCases.enumerated() { _ = try lost.add([NewDoc(try made("Same.txt", "\(i)"))], to: safe.folder) }
    try lost.joinSafes()
    same("all in one", Set(lost.tree.children(LibraryStore.safe).map(\.name)), ["Same", "Same (1)", "Same (2)"])
    same("with their texts", texts(lost), ["0", "1", "2"])
}

// Documents made from private ones stay where they are private.
do {
    let l = LibraryStore(dir: dir())
    for safe in SafePin.allCases.map(\.folder) {
        let doc = try l.add([NewDoc(try made("A.txt"))], to: safe)[0]
        same("beside it", try l.add([NewDoc(try made("B.txt"))], from: [doc])[0].folder, safe)
        check("hidden and private", l.tree.isHidden(doc) && l.tree.isPrivate(doc) && !l.tree.recent().contains(doc) && !l.tree.open(nil).contains(doc))
    }
}

// Back after a while.
check("a short way", !AppLockRule.locks(leftFor: .seconds(599)) && !AppLockRule.locks(leftFor: nil))
check("a long one", AppLockRule.locks(leftFor: .seconds(601)))

try? fm.removeItem(at: work)
print("PINs and the Safe: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
