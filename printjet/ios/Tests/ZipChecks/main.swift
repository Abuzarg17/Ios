import Foundation

// Checks for packing and unpacking; run by Tests/run-zip-checks.sh. ZipChecks/archives.py has made the
// archives in the folder it is given, and ZipChecks/open.py opens what is packed there.

var passed = 0, failed = 0

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    if got == want { passed += 1 } else {
        failed += 1
        print("FAILED line \(line): \(what)\n  got  \(got)\n  want \(want)")
    }
}

guard CommandLine.arguments.count > 1 else { fatalError("Which folder?") }
let dir = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
let work = dir.appendingPathComponent("work", isDirectory: true), into = work.appendingPathComponent("into", isDirectory: true)
let fm = FileManager.default
try fm.createDirectory(at: work, withIntermediateDirectories: true)

func unpack(_ name: String, _ password: String? = nil, step: @escaping (Double) throws -> Void = { _ in }) throws -> [Unpacked] {
    try? fm.removeItem(at: into)
    return try Unpacker.unpack(dir.appendingPathComponent(name), name: name, into: into, password: password, step: step)
}

/// "Bills/March.txt: march" for files, "Bills/" for folders.
func shown(_ all: [Unpacked]) -> Set<String> {
    Set(all.map { u in
        let path = (u.folders + [u.name]).joined(separator: "/")
        guard let file = u.file else { return path + "/" }
        let text = String(decoding: (try? Data(contentsOf: file)) ?? Data(), as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        return path + (u.ending.isEmpty ? "" : "." + u.ending) + ": " + (text.count > 60 ? "\(text.prefix(5))…\(text.count)" : text)
    })
}

/// What comes out, or why nothing does.
func came(_ name: String, _ password: String? = nil) -> Set<String> {
    do { return shown(try unpack(name, password)) } catch let e as UnpackLocked { return [e.wrong ? "wrong" : "locked"] } catch { return [error.localizedDescription] }
}

/// What it says when it fails: a sentence, "locked", "wrong", or what came out after all.
func problem(_ name: String, _ password: String? = nil) -> String {
    do { return "\(shown(try unpack(name, password)))" } catch let e as UnpackLocked { return e.wrong ? "wrong" : "locked" } catch { return error.localizedDescription }
}

// MARK: - Archives of other programs

let long = String(repeating: "Long ", count: 25) + "name"
let all: Set<String> = ["Bills/", "Bills/March.txt: march", "Bills/Années/", "Bills/Années/Reçu été.txt: été", "Bills/\(long).txt: long", "Empty/",
                        "README: readme", "config: hidden", "Letter to Mr. Smith: Dear"]
for name in ["infozip.zip", "gnu.tar", "pax.tar.gz"] { same(name, came(name), all) }
same("a single file", came("notes.txt.gz"), ["notes.txt: march"])
for name in ["cp437.zip", "macos.zip"] { same(name, came(name), ["Réponse.txt: oui"]) }
same("sizes only behind the contents", came("oneway.zip"), ["a/b.txt: one w…71999"])
for name in ["long-gnu.tar", "long-pax.tar"] {
    let u = try unpack(name)
    same(name, u.count, 1)
    same(name, u[0].name.hasPrefix("größer größer") && u[0].ending == "txt" && u[0].folders[0].hasPrefix("Sehr langer") && u[0].folders[0].utf8.count <= 200, true)
}
same("an old TAR", came("v7.tar"), ["old.txt: old"])
same("a size in bytes", came("size-bytes.tar"), ["n.txt: plain"])
same("two members and filling", came("two.txt.gz"), ["two.txt: one two"])
same("a GZ with every field", came("fields.gz"), ["fields: with all fields"])
same("a GZ with nothing", came("nothing.gz"), ["nothing: "])

// MARK: - Passwords

for bits in [128, 192, 256] {
    let name = "aes\(bits).zip"
    same(name, problem(name), "locked")
    same(name, problem(name, "wrong"), "wrong")
    same(name, problem(name, ""), "wrong")
    same(name, came(name, "Password 1"), ["a.txt: a.txt…15000", "Grüße.txt: Grüße…27000"])
}
same("stored and locked", came("aes-stored.zip", "secret"), ["a.txt: a.txt…15000", "Grüße.txt: Grüße…27000"])
same("a locked file that was changed", problem("aes-changed.zip", "secret"), "This archive couldn't be unpacked. It may be damaged.")
same("the old lock", problem("zipcrypto.zip"), "locked")
// One wrong password in 256 passes its first check: every one must be told from a broken file.
same("wrong passwords for the old lock", (0..<600).filter { problem("zipcrypto.zip", "wrong\($0)") != "wrong" }, [])
same("the old lock opens", came("zipcrypto.zip", "secret"), ["Bills/March.txt: march", "README: readme"])
same("a password nobody asked for", came("oneway.zip", "secret").count, 1)

// MARK: - Hostile ones

/// Everything lies where it should, as plain files, and nothing outside.
func stays(_ u: [Unpacked], line: Int = #line) {
    let home = into.resolvingSymlinksInPath().path + "/"
    same("inside", u.compactMap(\.file).filter { !$0.resolvingSymlinksInPath().path.hasPrefix(home) }.count, 0, line: line)
    same("no links", (fm.enumerator(atPath: into.path)?.allObjects as? [String] ?? []).filter { (try? fm.destinationOfSymbolicLink(atPath: into.path + "/" + $0)) != nil }, [], line: line)
    same("no path in a name", u.flatMap { $0.folders + [$0.name, $0.ending] }.filter { $0.contains("/") || $0.contains("\\") || $0 == ".." || $0 == "." || $0.hasPrefix(".") }, [], line: line)
    same("only the archive's folder was written to", try? fm.contentsOfDirectory(atPath: work.path), ["into"], line: line)
}
var u = try unpack("slip.zip")
same("slip.zip", shown(u), ["evil.txt: x", "etc/passwd: x", "C/Windows/win.ini: x", "a/b.txt: x", "dir/"])
stays(u)
u = try unpack("hostile.zip")
stays(u)
let names = shown(u)
for want in ["evil.txt: ../../evil.txt", "etc/passwd: /etc/passwd", "hidden: .hidden", "link/through.txt: through", "txt: .txt", "~/x: ~/x"] { same(want, names.contains(want), true) }
same("the link itself isn't there", u.contains { $0.name == "link" }, false)
same("nor what a Mac leaves", u.contains { $0.folders.contains("__MACOSX") || $0.name.contains("DS_Store") || $0.name == "_b" }, false)
same("names are short enough", u.map { $0.name.utf8.count }.max()! <= 200, true)
u = try unpack("hostile.tar")
stays(u)
same("hostile.tar", shown(u), ["evil.txt: x", "abs/olute.txt: x", "ln/passwd: inside", "Ordner/"])

let damaged = "This archive couldn't be unpacked. It may be damaged."
for name in ["size-minus.tar", "size-words.tar", "wrong.gz", "liar.zip", "damaged.zip"] { same(name, problem(name), damaged) }
same("a size beyond everything", problem("size-far.tar"), ZipRoom.message)
Unpacker.bombFrom = 20_000_000
for name in ["bomb.zip", "bomb.gz", "shared.zip"] {
    same(name, problem(name).hasPrefix("This archive would fill the iPhone"), true)
    let left = (fm.enumerator(at: into, includingPropertiesForKeys: [.fileSizeKey])?.allObjects as? [URL] ?? []).reduce(0) { $0 + ((try? $1.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) }
    same("\(name) stopped in time", left <= 21_000_000, true)
}
Unpacker.bombFrom = 500_000_000
same("one that says how much it is", try unpack("bomb.zip").count, 1)
same("too many files", problem("many.zip"), "This archive has more than 10000 files. That is too many to unpack here.")
same("and none of them came out", try fm.contentsOfDirectory(atPath: into.path), [])
Unpacker.mostFiles = 100_000
same("70,000 files are read all the same", try unpack("many.zip").count, 70_000)
Unpacker.mostFiles = 10_000

// Cut off anywhere, or with a wrong byte anywhere: an answer, never a crash, and nothing outside.
for name in ["infozip.zip", "gnu.tar", "pax.tar.gz", "notes.txt.gz", "aes256.zip", "zipcrypto.zip", "long-pax.tar", "slip.zip"] {
    let whole = try Data(contentsOf: dir.appendingPathComponent(name)), at = dir.appendingPathComponent("broken")
    let word = name.hasPrefix("aes") ? "Password 1" : name.hasPrefix("zipc") ? "secret" : nil
    for cut in stride(from: 0, to: whole.count, by: max(1, whole.count / 60)) {
        try whole.prefix(cut).write(to: at)
        if let got = try? unpack("broken", word) { stays(got) }
    }
    if !name.hasSuffix("tar") {
        try whole.prefix(whole.count * 2 / 3).write(to: at)
        same("two thirds of \(name)", problem("broken", word), damaged)
    }
    for i in stride(from: 0, to: whole.count, by: max(1, whole.count / 300)) {
        for bit: UInt8 in [1, 0x80, 0xFF] {
            var d = whole
            d[i] ^= bit
            try d.write(to: at)
            if let got = try? unpack("broken", word) { stays(got) }
        }
    }
}

// MARK: - What isn't an archive, or another kind

for name in ["text-a.zip", "text-b.tar", "text-c.gz", "nothing.zip"] { same(name, problem(name), "This isn't an archive that can be unpacked here. " + Unpacker.refusal) }
for name in ["rar4.rar", "rar5.rar", "real.7z"] { same(name, problem(name), Unpacker.refusal) }
same("bzip2 in a ZIP", problem("bzip2.zip"), "This archive is packed in a way that isn't supported.")
same("a piece of several", problem("part.zip"), "This is one part of an archive in several files. It can't be unpacked here.")
same("empty", problem("empty.zip"), "This archive is empty.")
same("gone", problem("not there.zip"), damaged)

// MARK: - Room, progress, stopping

struct Stop: Error {}
var parts: [Double] = []
_ = try unpack("aes256.zip", "Password 1") { parts.append($0) }
same("it gets on", parts == parts.sorted() && parts.last == 1, true)
parts = []
_ = try unpack("pax.tar.gz") { parts.append($0) }
same("a TAR gets on too", parts == parts.sorted() && parts.last == 1, true)
do {
    _ = try unpack("oneway.zip") { _ in throw CancellationError() }
    same("stopped", false, true)
} catch { same("stopped", error is CancellationError, true) }

let room = ZipRoom.free
let mib: Int64 = 1 << 20
func size(_ name: String) -> Int64 { (try! fm.attributesOfItem(atPath: dir.appendingPathComponent(name).path)[.size] as! NSNumber).int64Value }
ZipRoom.free = { _ in size("infozip.zip") + 50 * mib }
same("room for the archive", problem("infozip.zip"), ZipRoom.message)
ZipRoom.free = { _ in size("bomb.zip") + 60 * mib }
same("room for what is in it", problem("bomb.zip"), ZipRoom.message)

// MARK: - Packing

func file(_ name: String, _ data: Data) throws -> URL {
    let at = dir.appendingPathComponent("pack-" + name)
    try data.write(to: at)
    return at
}
let a = try file("a.txt", Data("first".utf8)), b = try file("b", Data(String(repeating: "second", count: 5000).utf8))
let big = try file("big.bin", Data((0..<700_000).map { UInt8($0 * 7 % 251) }))
try fm.setAttributes([.modificationDate: Calendar.current.date(from: DateComponents(year: 2026, month: 12, day: 22, hour: 12))!], ofItemAtPath: a.path)
let packed = dir.appendingPathComponent("packed.zip")

ZipRoom.free = { _ in 5 + 50 * mib }
func packing(_ files: [ZipPacked], _ step: (Double) throws -> Void = { _ in }) -> String {
    do { try Zipper.pack(files, to: packed, step: step) } catch { return error is CancellationError ? "stopped" : error.localizedDescription }
    return "packed"
}
same("no room", packing([ZipPacked(path: "a", file: a)]), ZipRoom.message)
ZipRoom.free = { _ in 6 + 50 * mib }
same("just enough", packing([ZipPacked(path: "a", file: a)]), "packed")
ZipRoom.free = room
same("a file that is gone", packing([ZipPacked(path: "a", file: a), ZipPacked(path: "b", file: dir.appendingPathComponent("gone"))]), "The ZIP couldn't be made. Try again.")
same("leaves nothing", fm.fileExists(atPath: packed.path), false)
same("stopping", packing([ZipPacked(path: "a", file: big)]) { if $0 > 0.3 { throw CancellationError() } }, "stopped")
same("leaves nothing either", fm.fileExists(atPath: packed.path), false)

parts = []
try Zipper.pack([
    ZipPacked(path: "Bills/March.txt", file: a), ZipPacked(path: "a.txt", file: a), ZipPacked(path: "A.txt", file: b), ZipPacked(path: "a.txt", file: a), ZipPacked(path: "Bills/2026/a", file: a),
    ZipPacked(path: "Bills/2026/a", file: a), ZipPacked(path: "Nothing", file: nil), ZipPacked(path: "Nothing", file: nil), ZipPacked(path: "Rec\u{327}u e\u{301}te\u{301}.txt", file: try file("c", Data("ça".utf8))),
    ZipPacked(path: "photo.jpg", file: try file("d.jpg", Data(repeating: 1, count: 4000)))
], to: packed) { parts.append($0) }
same("packing gets on", parts == parts.sorted() && parts.last == 1, true)
same("and it unpacks", came("packed.zip").isSuperset(of: ["Bills/March.txt: first", "A_1.txt: secon…30000", "Nothing/", "Reçu été.txt: ça"]), true)

let locked = dir.appendingPathComponent("locked.zip")
try Zipper.pack([ZipPacked(path: "big.bin", file: big), ZipPacked(path: "empty.txt", file: try file("e", Data())), ZipPacked(path: "F/b.txt", file: b), ZipPacked(path: "Leer", file: nil)], to: locked, password: "Password 1")
same("locked", problem("locked.zip"), "locked")
same("against others", problem("locked.zip", "password 1"), "wrong")
u = try unpack("locked.zip", "Password 1")
same("and it opens", shown(u.filter { $0.name != "big" }), ["empty.txt: ", "F/b.txt: secon…30000", "Leer/"])
same("whole", try Data(contentsOf: u[0].file!), try Data(contentsOf: big))
try Zipper.pack([ZipPacked(path: "b", file: b)], to: dir.appendingPathComponent("umlaut.zip"), password: "Schlüssel 🔑")
same("a password of any letters", came("umlaut.zip", "Schlüssel 🔑"), ["b: secon…30000"])
let once = try Data(contentsOf: locked)
try Zipper.pack([ZipPacked(path: "big.bin", file: big)], to: dir.appendingPathComponent("twice.zip"), password: "Password 1")
same("a new salt each time", once[37..<64] == (try Data(contentsOf: dir.appendingPathComponent("twice.zip")))[37..<64], false)

let much = try ZipWriter(dir.appendingPathComponent("much.zip"))
for i in 0..<70_000 { try much.add("\(i % 100)/\(i).txt", Data()) }
try much.close()
Unpacker.mostFiles = 100_000
same("more than 65,535", try unpack("much.zip").count, 70_000)

try? fm.removeItem(at: work)
print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
