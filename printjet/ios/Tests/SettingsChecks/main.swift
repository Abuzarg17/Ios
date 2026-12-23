// Checks for the settings a newly opened document starts with (PrintOptions.forNewDocument in
// Models.swift). No UIKit, so this runs anywhere: Tests/run-settings-checks.sh
import Foundation

var failures = 0
var checks = 0
func expect(_ ok: Bool, _ what: String, line: Int = #line) {
    checks += 1
    if !ok { failures += 1; print("FAIL line \(line): \(what)") }
}

let defaults = PrintOptions()

// Every field away from its default, so each one shows whether it is kept or reset.
var used = PrintOptions()
used.copies = 4
used.collate = !defaults.collate
used.pageSet = .odd
used.range = "2-5"
used.reverse = true
used.layout = .nUp(9)
used.borderLines = true
used.sides = .manual
used.flip = .short
used.reverseBacks = !defaults.reverseBacks
used.rotateBacks = !defaults.rotateBacks
used.imageSize = .s4x6
used.fillSheet = true
used.scaling = .crop
used.orientation = .landscape
used.margins = .none
used.position = .top
used.paper = defaults.paper == .letter ? .a5 : .letter
used.paperType = .photo
used.quality = .best
used.color = .grayscale

/// Each field of PrintOptions, by name, as text (Mirror), to compare one by one.
func fields(_ o: PrintOptions) -> [String: String] {
    var out: [String: String] = [:]
    for child in Mirror(reflecting: o).children { if let name = child.label { out[name] = "\(child.value)" } }
    return out
}

// Kept from the last document, and back to the default for every new one. A field added to
// PrintOptions later fails here until it is put in one of the two lists (and forNewDocument).
let kept: Set<String> = ["collate", "flip", "reverseBacks", "rotateBacks", "imageSize", "scaling",
                         "orientation", "margins", "position", "paper", "quality", "color"]
let reset: Set<String> = ["copies", "pageSet", "range", "reverse", "layout", "borderLines", "sides",
                          "paperType", "fillSheet"]

let before = fields(used), base = fields(defaults)
expect(kept.isDisjoint(with: reset), "no field is both kept and reset")
expect(Set(before.keys) == kept.union(reset),
       "every PrintOptions field is decided: undecided \(Set(before.keys).subtracting(kept.union(reset)).sorted()), unknown \(kept.union(reset).subtracting(before.keys).sorted())")
for name in before.keys.sorted() {
    expect(before[name] != base[name], "the test sets \(name) away from its default")
}

let after = fields(used.forNewDocument())
for name in kept.sorted() {
    expect(after[name] == before[name], "\(name) is kept for the next document (got \(after[name] ?? "nil"), was \(before[name] ?? "nil"))")
}
for name in reset.sorted() {
    expect(after[name] == base[name], "\(name) goes back to its default for a new document (got \(after[name] ?? "nil"), default \(base[name] ?? "nil"))")
}

// The owner's case: document A on photo paper, 9 per sheet, two-sided by hand, Letter, Best,
// grayscale, landscape, 3 copies, odd pages. Document B (a Word file from WhatsApp) opens.
do {
    var a = PrintOptions()
    a.paperType = .photo
    a.layout = .nUp(9)
    a.sides = .manual
    a.paper = .letter
    a.quality = .best
    a.color = .grayscale
    a.orientation = .landscape
    a.copies = 3
    a.pageSet = .odd
    let b = a.forNewDocument()
    expect(b.paperType == .plain, "B: plain paper")
    expect(b.layout == .single, "B: one page per sheet")
    expect(b.sides == .one, "B: one side")
    expect(b.pageSet == .all && b.range.isEmpty && !b.reverse, "B: all pages, in order")
    expect(b.copies == 1, "B: 1 copy")
    expect(b.paper == .letter, "B: still Letter")
    expect(b.quality == .best, "B: still Best")
    expect(b.color == .grayscale, "B: still grayscale")
    expect(b.orientation == .landscape, "B: still landscape")
    expect(!b.isTwoSided, "B: not two-sided")
}

// Booklets and posters are one-off too.
for layout in [Layout.booklet, .poster(3), .nUp(2)] {
    var o = PrintOptions(); o.layout = layout
    expect(o.forNewDocument().layout == .single, "\(layout.label) is not carried to a new document")
}

// Opening twice changes nothing more, and defaults stay defaults.
expect(used.forNewDocument().forNewDocument() == used.forNewDocument(), "applying it twice is the same as once")
expect(defaults.forNewDocument() == defaults, "the defaults are a new document's settings")

// Stored settings: what 0.7.0 saved (the same Codable shape) reads back; junk reads as nothing
// (AppState then starts from the defaults) instead of crashing.
do {
    let data = try JSONEncoder().encode(used)
    let back = try JSONDecoder().decode(PrintOptions.self, from: data)
    expect(back == used, "stored settings read back")
    expect(back.forNewDocument() == used.forNewDocument(), "stored settings give the same new document")
    expect((try? JSONDecoder().decode(PrintOptions.self, from: Data("{\"copies\":\"x\"}".utf8))) == nil, "junk is refused, not a crash")
    expect((try? JSONDecoder().decode(PrintOptions.self, from: Data("[]".utf8))) == nil, "wrong shape is refused")
} catch {
    expect(false, "encoding settings: \(error)")
}

print(failures == 0 ? "settings checks: \(checks)/\(checks) passed" : "settings checks: \(failures) of \(checks) FAILED")
exit(failures == 0 ? 0 : 1)
