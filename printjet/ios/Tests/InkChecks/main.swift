import Foundation

// Checks for the ink helpers (Sources/PrintJet/IPP/InkSupply.swift) and how marker-levels are
// read (IppPrinterInfo): friendly names, negative levels, ink-tank printers, outlines.
//   Tests/run-ink-checks.sh

var failures = 0
var checks = 0
func expect(_ ok: Bool, _ what: String, line: Int = #line) {
    checks += 1
    if !ok { failures += 1; print("FAIL line \(line): \(what)") }
}
func expectEqual<T: Equatable>(_ got: T, _ want: T, line: Int = #line) {
    expect(got == want, "got \(got), want \(want)", line: line)
}

// MARK: - Names

expectEqual(InkSupply.friendlyName("cyan ink"), "Cyan")
expectEqual(InkSupply.friendlyName("magenta ink"), "Magenta")
expectEqual(InkSupply.friendlyName("yellow ink"), "Yellow")
expectEqual(InkSupply.friendlyName("black ink"), "Black")
expectEqual(InkSupply.friendlyName("Black Cartridge"), "Black")
expectEqual(InkSupply.friendlyName("black ink cartridge"), "Black")
expectEqual(InkSupply.friendlyName("Tri-color Cartridge"), "Tri-colour")
expectEqual(InkSupply.friendlyName("TRI-COLOR"), "Tri-colour")
expectEqual(InkSupply.friendlyName("tricolor ink"), "Tri-colour")
expectEqual(InkSupply.friendlyName("Color"), "Colour")
expectEqual(InkSupply.friendlyName("BLACK"), "Black")
expectEqual(InkSupply.friendlyName("Black Toner"), "Black")
expectEqual(InkSupply.friendlyName("photo black ink"), "Photo black")
expectEqual(InkSupply.friendlyName("PGBK"), "Pigment black")
expectEqual(InkSupply.friendlyName("BK"), "Black")
expectEqual(InkSupply.friendlyName("PGBK ink"), "Pigment black")
expectEqual(InkSupply.friendlyName("  cyan   ink "), "Cyan")
expectEqual(InkSupply.friendlyName("Ink"), "Ink")
expectEqual(InkSupply.friendlyName("ink cartridge"), "Ink")
expectEqual(InkSupply.friendlyName(""), "Ink")
// Unknown names keep their words, with a capital first letter.
expectEqual(InkSupply.friendlyName("waste ink box"), "Waste ink box")
expectEqual(InkSupply.friendlyName("waste ink"), "Waste ink")
expectEqual(InkSupply.friendlyName("Black(BK)"), "Black")
expectEqual(InkSupply.friendlyName("Cyan Toner (C)"), "Cyan")
expectEqual(InkSupply.friendlyName("(BK)"), "(BK)")
expectEqual(InkSupply.friendlyName("maintenance kit"), "Maintenance kit")
expectEqual(InkSupply.friendlyName("HP 63 Black"), "HP 63 Black")
expectEqual(InkSupply.friendlyName("gris clair"), "Gris clair")
expectEqual(InkSupply.fallbackColor(name: "black ink"), "#000000")
expectEqual(InkSupply.fallbackColor(name: "Photo Black"), "#000000")
expectEqual(InkSupply.fallbackColor(name: "light cyan ink"), "#7FFFFF")
expectEqual(InkSupply.fallbackColor(name: "Yellow"), "#FFFF00")
expect(InkSupply.fallbackColor(name: "waste ink box") == nil, "no colour for a waste box")
// Names in other languages keep their words, and the usual colours are still recognised.
expectEqual(InkSupply.friendlyName("Schwarz(BK)"), "Schwarz")
expectEqual(InkSupply.friendlyName("encre noire"), "Encre noire")
expectEqual(InkSupply.friendlyName("ブラック"), "ブラック")
for (name, hex) in [("Schwarz", "#000000"), ("encre noire", "#000000"), ("Tinta negra", "#000000"), ("Nero", "#000000"),
                    ("黒インク", "#000000"), ("フォトブラック", "#000000"), ("Черный", "#000000"), ("Cian", "#00FFFF"),
                    ("シアン", "#00FFFF"), ("Magenta", "#FF00FF"), ("マゼンタ", "#FF00FF"), ("Gelb", "#FFFF00"),
                    ("Jaune", "#FFFF00"), ("Amarillo", "#FFFF00"), ("Giallo", "#FFFF00"), ("イエロー", "#FFFF00"), ("黄", "#FFFF00")] {
    expectEqual(InkSupply.fallbackColor(name: name), hex)
}
expect(InkSupply.fallbackColor(name: "Regular") == nil, "\"gul\" only at the start of a word")
expect(InkSupply.fallbackColor(name: "Grau") == nil, "grey has no fallback")

// MARK: - Levels (RFC 3805: -1 other, -2 unknown, -3 some remaining)

expectEqual(InkSupply.Level(raw: 100), .percent(100))
expectEqual(InkSupply.Level(raw: 0), .percent(0))
expectEqual(InkSupply.Level(raw: 140), .percent(100))
expectEqual(InkSupply.Level(raw: -1), .unknown)
expectEqual(InkSupply.Level(raw: -2), .unknown)
expectEqual(InkSupply.Level(raw: -3), .someLeft)
expectEqual(InkSupply.Level(raw: -7), .unknown)
expectEqual(InkSupply.Level(raw: nil), .unknown)
expectEqual(InkSupply.Level(raw: 72).text, "72%")
expectEqual(InkSupply.Level(raw: -3).text, "Some ink left")
expectEqual(InkSupply.Level(raw: -2).text, "Unknown")
expect(InkSupply.Level(raw: -3).percent == nil, "no bar for some left")
expect(InkSupply.Level(raw: -1).percent == nil, "no bar for unknown")
expectEqual(InkSupply.Level(percent: nil, someLeft: true), .someLeft)
expectEqual(InkSupply.Level(percent: nil, someLeft: false), .unknown)
expectEqual(InkSupply.Level(percent: 55, someLeft: false), .percent(55))

// What a supply is called: toner isn't ink, and a waste box is neither.
expectEqual(InkSupply.Kind(type: nil), .ink)
expectEqual(InkSupply.Kind(type: "ink-cartridge"), .ink)
expectEqual(InkSupply.Kind(type: "toner-cartridge"), .toner)
expectEqual(InkSupply.Kind(type: "waste-toner"), .other)
expectEqual(InkSupply.Kind(type: "waste-ink"), .other)
expectEqual(InkSupply.Kind(type: "fuser"), .other)
expectEqual(InkSupply.Level(raw: -3).text(.toner), "Some toner left")
expectEqual(InkSupply.Level(raw: -3).text(.other), "Some left")
expectEqual(InkSupply.Level(raw: -3).spoken(.toner), "some toner left")
expectEqual(InkSupply.Level(raw: 40).text(.other), "40%")
// VoiceOver: "Black ink", "Black toner", never "Ink ink" or "Waste ink box ink".
expectEqual(InkSupply.spokenName("black ink", kind: .ink), "Black ink")
expectEqual(InkSupply.spokenName("Black Toner Cartridge", kind: .toner), "Black toner")
expectEqual(InkSupply.spokenName("Ink", kind: .ink), "Ink")
expectEqual(InkSupply.spokenName("waste ink box", kind: .other), "Waste ink box")
expectEqual(InkSupply.spokenName("waste ink box", kind: .ink), "Waste ink box")
expectEqual(InkSupply.spokenName("Toner", kind: .toner), "Toner")
expectEqual(InkSupply.spokenName("Tri-color Cartridge", kind: .ink), "Tri-colour ink")

// The same values as the printer sends them, through IppPrinterInfo.
var attributes: [String: [IppValue]] = [
    "printer-make-and-model": [.string("HP OfficeJet Pro 9010 series")],
    "marker-names": ["black ink", "cyan ink", "magenta ink", "yellow ink", "waste ink"].map { IppValue.string($0) },
    "marker-levels": [100, -1, -2, -3, 40].map { IppValue.integer($0) },
    "marker-colors": ["#000000", "#00FFFF", "#FF00FF", "#FFFF00", "none"].map { IppValue.string($0) },
    "marker-types": ["ink", "ink", "ink", "ink", "waste-ink"].map { IppValue.string($0) },
]
var info = IppPrinterInfo(IppResponse(version: 0x0101, status: 0, requestID: 1, attributes: attributes))
let levels = info.markers.map { InkSupply.Level(percent: $0.level, someLeft: $0.someLeft) }
expectEqual(levels, [.percent(100), .unknown, .unknown, .someLeft, .percent(40)])
expect(info.markers[4].colors.isEmpty, "\"none\" is no colour")
expect(!info.markers[3].isLow, "some left isn't low")
// One fewer level than names: the last counts as unknown.
attributes["marker-levels"] = [100, 100, 100, 100].map { IppValue.integer($0) }
info = IppPrinterInfo(IppResponse(version: 0x0101, status: 0, requestID: 1, attributes: attributes))
expectEqual(InkSupply.Level(percent: info.markers[4].level, someLeft: info.markers[4].someLeft), .unknown)

// MARK: - Ink-tank printers

for name in ["HP Smart Tank 580-590 series", "HP Smart Tank Plus 550", "HP Ink Tank Wireless 410 series",
             "HP DeskJet GT 5820 series", "EPSON ET-2850 Series", "EPSON ET-M1170 Series", "EPSON L3250 Series",
             "EPSON M2140 Series", "Epson EcoTank ET-4760", "Canon G3010 series", "Canon PIXMA G3270",
             "Canon GX6000 series", "Canon GM2000 series", "Canon MegaTank", "Brother DCP-T720DW",
             "Brother MFC-T930DW", "Brother HL-T4000DW"] {
    expect(InkSupply.isInkTankPrinter([nil, name]), "\(name) is an ink-tank printer")
}
for name in ["HP OfficeJet Pro 9010 series", "HP DeskJet 2700 series", "HP ENVY 6000 series", "HP LaserJet M110we",
             "EPSON XP-4200 Series", "EPSON WF-M5799 Series", "EPSON WF-2930 Series", "Canon TS8350 series",
             "Canon MG3600 series", "Canon MF743C", "Brother MFC-J4335DW", "Brother HL-L2350DW series",
             "Brother DCP-L2550DW", "Kyocera ECOSYS M2540dn"] {
    expect(!InkSupply.isInkTankPrinter([name, nil]), "\(name) isn't an ink-tank printer")
}

func supplies(_ raw: [Int], type: String = "ink") -> [(level: InkSupply.Level, type: String?)] {
    raw.map { (InkSupply.Level(raw: $0), type) }
}
let tank = ["HP Smart Tank 580-590 series"]
let unknown = InkSupply.inkTankNote(printer: tank, supplies: supplies([-2, -2, -3, -1]))
expect(unknown?.contains("ink windows") == true, "a tank printer without levels gets the note")
expect(InkSupply.isFalseFull(printer: tank, supplies: supplies([100, 100, 100, 100])), "all full on a Smart Tank isn't a level")
expect(InkSupply.isFalseFull(printer: tank, supplies: supplies([100, -3, 100, 100])), "full and some left")
expect(!InkSupply.isFalseFull(printer: tank, supplies: supplies([100, 72, 100, 100])), "levels that move are kept")
expect(!InkSupply.isFalseFull(printer: ["HP OfficeJet Pro 9010 series"], supplies: supplies([100, 100])), "new cartridges are full")
expect(!InkSupply.isFalseFull(printer: tank, supplies: supplies([100, 100], type: "toner-cartridge")), "toner")
expect(InkSupply.isFalseFull(printer: [nil, "EPSON ET-2850 Series"], supplies: supplies([100, 100]) + [(.percent(40), "waste-ink")]), "waste box ignored")
// The owner's HP Smart Tank 580: 100% for every ink, whatever is in the tanks.
let tankAnswer: [String: [IppValue]] = [
    "printer-make-and-model": [.string("HP Smart Tank 580-590 series")],
    "marker-names": ["cyan ink", "magenta ink", "yellow ink", "black ink"].map { .string($0) },
    "marker-types": ["ink", "ink", "ink", "ink"].map { .string($0) },
    "marker-levels": [100, 100, 100, 100].map { .integer($0) },
]
let tankInfo = IppPrinterInfo(IppResponse(version: 0x0200, status: 0, requestID: 1, attributes: tankAnswer))
expectEqual(tankInfo.markers.map(\.level), [nil, nil, nil, nil])
var unnamed = tankAnswer
unnamed["printer-make-and-model"] = nil
var bonjourOnly = IppPrinterInfo(IppResponse(version: 0x0200, status: 0, requestID: 1, attributes: unnamed))
expectEqual(bonjourOnly.markers[0].level, 100)
bonjourOnly.dropFalseFull(names: ["HP Smart Tank 580-590 series [57D5B5]", nil])
expectEqual(bonjourOnly.markers[0].level, nil)
let tankWidget = InkSupply.widgetSupplies(printer: tank, names: ["cyan ink", "black ink"], levels: [100, 100], colors: [], types: ["ink", "ink"], lows: [])
expectEqual(tankWidget.map(\.level), [-2, -2])
expect(InkSupply.inkTankNote(printer: tank, supplies: supplies([100, 72, 100, 100])) == nil, "a measured level: no note")
expect(InkSupply.inkTankNote(printer: tank, supplies: []) == nil, "no inks: no note")
// A waste-ink box's level doesn't count.
// A CUPS queue name, with underscores for spaces.
expect(InkSupply.isInkTankPrinter(["HP_Smart_Tank_580-590"]), "HP_Smart_Tank")
expect(InkSupply.isInkTankPrinter(["Canon_G3010_series"]), "Canon_G3010")
// Toner "tanks" are lasers, not ink tanks.
expect(!InkSupply.isInkTankPrinter(["HP LaserJet Tank MFP 2604sdw"]), "HP LaserJet Tank")
expect(!InkSupply.isInkTankPrinter(["HP Neverstop Laser 1000w"]), "HP Neverstop")
expect(!InkSupply.isInkTankPrinter(["HP DeskJet Ink Advantage 2775"]), "HP Ink Advantage (cartridges)")
expect(!InkSupply.isInkTankPrinter(["EPSON AL-M310DN"]), "Epson laser")

// MARK: - Colours

expect(InkSupply.needsOutline("#000000"), "black gets an outline")
expect(InkSupply.needsOutline("#1A1A1A"), "near black gets an outline")
expect(InkSupply.needsOutline("#0000FF"), "dark blue gets an outline")
expect(InkSupply.needsOutline("#FFFFFF"), "white gets an outline")
expect(InkSupply.needsOutline("#FFFF00"), "yellow gets an outline")
expect(InkSupply.needsOutline("#FFFF80"), "light yellow gets an outline")
expect(!InkSupply.needsOutline("#FF00FF"), "magenta doesn't")
expect(!InkSupply.needsOutline("#808080"), "grey doesn't")
expect(!InkSupply.needsOutline("none"), "no colour, no outline")
// Inks under 3:1 against the white card or the dark one (#1C1C1E) get the hairline...
expect(InkSupply.needsOutline("#FF7FFF"), "light magenta (2.2:1 on white)")
expect(InkSupply.needsOutline("#FFA500"), "orange (2.0:1 on white)")
expect(InkSupply.needsOutline("#C0C0C0"), "light grey (1.8:1 on white)")
expect(InkSupply.needsOutline("#00A0E9"), "a mid cyan (2.9:1 on white)")
expect(InkSupply.needsOutline("#C00000"), "dark red (2.6:1 on dark)")
expect(InkSupply.needsOutline("#800080"), "purple (1.8:1 on dark)")
// ...and inks at 3:1 or more on both don't.
expect(!InkSupply.needsOutline("#FF0000"), "red")
expect(!InkSupply.needsOutline("#E4007F"), "a deep magenta")
expect(!InkSupply.needsOutline("#008000"), "dark green")
// Every ink is either 3:1 on both cards or outlined: computed for a spread of 64 colours.
for r in stride(from: 0, through: 255, by: 85) {
    for g in stride(from: 0, through: 255, by: 85) {
        for b in stride(from: 0, through: 255, by: 85) {
            let hex = String(format: "#%02X%02X%02X", r, g, b)
            let l = InkSupply.luminance(hex)!
            let plain = InkSupply.contrast(l, InkSupply.lightCard) >= 3 && InkSupply.contrast(l, InkSupply.darkCard) >= 3
            expect(plain != InkSupply.needsOutline(hex), "\(hex): outline exactly when under 3:1 on a card")
        }
    }
}
expect(abs(InkSupply.darkCard - 0.0117) < 0.0005, "the dark card is #1C1C1E")
expect(InkSupply.rgb("#00FF00")?.g == 1, "green")
expect(InkSupply.rgb("#00FF0") == nil && InkSupply.rgb("00FF00") == nil && InkSupply.rgb("#GG0000") == nil, "bad hex")
expect(abs((InkSupply.luminance("#FFFFFF") ?? 0) - 1) < 0.0001, "white is 1")
expect(InkSupply.luminance("#000000") == 0, "black is 0")

// marker-colors as the widget keeps them: a three-colour cartridge is three colours, not grey.
expectEqual(InkSupply.colors("#00FFFF#FF00FF#FFFF00", name: "Tri-color Cartridge"), ["#00FFFF", "#FF00FF", "#FFFF00"])
expectEqual(InkSupply.colors("#000000", name: "Black"), ["#000000"])
expectEqual(InkSupply.colors("none", name: "black ink"), ["#000000"])
expectEqual(InkSupply.colors(nil, name: "Yellow"), ["#FFFF00"])
expectEqual(InkSupply.colors("none", name: "Tri-color"), [])

// MARK: - The widget's inks (Widgets/PrinterProbe.swift)

let widgetInks = InkSupply.widgetSupplies(printer: ["HP DeskJet 2700 series"],
    names: ["black ink", "Tri-color ink", "waste ink box", "cyan ink", "magenta ink"],
    levels: [140, -3, 40, 5],
    colors: ["#000000", "#00FFFF#FF00FF#FFFF00", "none"],
    types: ["ink-cartridge", "ink-cartridge", "waste-ink", "ink"],
    lows: [-1, 10, 10, 6])
expectEqual(widgetInks.map(\.name), ["Black", "Tri-colour", "Cyan", "Magenta"])
expectEqual(widgetInks.map(\.level), [100, -3, 5, -2])
expectEqual(widgetInks.map(\.isLow), [false, false, true, false])
expectEqual(widgetInks.map(\.color), ["#000000", "#00FFFF#FF00FF#FFFF00", nil, nil])
expectEqual(widgetInks.map(\.kind), [.ink, .ink, .ink, .ink])
let laserInks = InkSupply.widgetSupplies(printer: [], names: ["Black Toner", "Waste Toner Box", "Drum"], levels: [-3, 50, 80],
                                         colors: ["#000000"], types: ["toner-cartridge", "waste-toner", "opc"], lows: [])
expectEqual(laserInks.map(\.name), ["Black"])
expectEqual(laserInks.map(\.kind), [.toner])
expectEqual(InkSupply.spokenName(laserInks[0].name, kind: laserInks[0].kind), "Black toner")
expectEqual(InkSupply.Level(raw: laserInks[0].level).spoken(laserInks[0].kind), "some toner left")
// Snapshots saved before the widget knew toner still read: no "toner" key is ink.
let oldInk = try! JSONDecoder().decode(PrinterSnapshot.Ink.self,
                                       from: Data(#"{"name":"Black","level":40,"isLow":false}"#.utf8))
expect(oldInk.toner == nil, "an older snapshot's ink has no toner flag")
expect(InkSupply.widgetSupplies(printer: [], names: [], levels: [50], colors: [], types: [], lows: []).isEmpty, "no names, no inks")

// MARK: - Widget snapshot (HomeWidgets/PrinterSnapshot.swift)

// Inks without a level stay in the widget's snapshot, but the Lock Screen gauge only takes a
// measured one.
let mixed = PrinterSnapshot(printer: "HP DeskJet 2700 series", status: .ready, inks: [
    .init(name: "Black", level: 72, color: "#000000", isLow: false),
    .init(name: "Tri-colour", level: -3, color: nil, isLow: false),
    .init(name: "Cyan", level: -2, color: "#00FFFF", isLow: false),
], updated: Date())
expectEqual(mixed.lowestInk?.name, "Black")
let unmeasured = PrinterSnapshot(printer: "Canon G3010", status: .ready, inks: [
    .init(name: "Black", level: -3, color: "#000000", isLow: false),
], updated: Date())
expect(unmeasured.lowestInk == nil, "no gauge for an ink without a level")
expect(PrinterSnapshot.sampleStopped.inks.contains { InkSupply.Level(raw: $0.level) == .someLeft },
       "the widget gallery shows an unmeasured ink")
expect(!PrinterSnapshot.sampleStopped.inks.contains { $0.level < 0 && $0.isLow }, "an unmeasured ink isn't low")

print("ink checks: \(checks - failures)/\(checks) passed")
exit(failures == 0 ? 0 : 1)
