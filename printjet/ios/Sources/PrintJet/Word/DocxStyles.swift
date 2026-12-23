import Foundation

/// A small map that keeps the order keys were first set in, as Kotlin's LinkedHashMap does:
/// CSS written from it comes out the same on every run.
struct Ordered<V> {
    private(set) var keys: [String] = []
    private var values: [String: V] = [:]

    init() {}

    init(_ pairs: [(String, V)]) {
        for (k, v) in pairs { self[k] = v }
    }

    subscript(key: String) -> V? {
        get { values[key] }
        set {
            if let newValue {
                if values[key] == nil { keys.append(key) }
                values[key] = newValue
            } else if values.removeValue(forKey: key) != nil {
                keys.removeAll { $0 == key }
            }
        }
    }

    var isEmpty: Bool { keys.isEmpty }
    var count: Int { keys.count }
    var pairs: [(String, V)] { keys.map { ($0, values[$0]!) } }

    /// [over]'s entries replace or follow these, as `map + map` does in Kotlin.
    func merged(_ over: Ordered<V>) -> Ordered<V> {
        var out = self
        for (k, v) in over.pairs { out[k] = v }
        return out
    }
}

/// A border line: w:top, w:bottom… with style, width (pt), colour and spacing (pt).
struct Border {
    let style: String
    let widthPt: Double
    let color: String?
    var spacePt: Double = 0

    var none: Bool { style == "nil" || style == "none" }

    func css() -> String {
        if none { return "none" }
        let w = max(widthPt, 0.25)
        let s: String
        switch style {
        case "double", "doubleWave", "triple", "thinThickSmallGap", "thickThinSmallGap", "thinThickMediumGap",
             "thickThinMediumGap", "thinThickLargeGap", "thickThinLargeGap", "thinThickThinSmallGap":
            s = "double"
        case "dotted": s = "dotted"
        case "dashed", "dashSmallGap", "dotDash", "dotDotDash", "dashDotStroked": s = "dashed"
        case "inset": s = "inset"
        case "outset": s = "outset"
        default: s = "solid"
        }
        // A double line needs room for two strokes and the gap between.
        let width = s == "double" ? max(w, 2.25) : w
        return "\(fmt(width))pt \(s) \(color ?? "#000")"
    }

    static func of(_ e: XmlElement?) -> Border? {
        guard let e, let style = e.v() else { return nil }
        // w:sz is in eighths of a point (2..96).
        let sz = (e.num("sz") ?? 4) / 8
        return Border(style: style, widthPt: sz, color: wordColor(e.attr("color")), spacePt: e.num("space") ?? 0)
    }
}

struct TabStop {
    let posPt: Double
    let align: String
    let leader: String?
}

/// Character formatting (w:rPr), every field optional so layers can be merged.
struct RunProps {
    var styleId: String?
    var bold: Bool?
    var italic: Bool?
    var underline: String?
    var underlineColor: String?
    var strike: Bool?
    var dstrike: Bool?
    var caps: Bool?
    var smallCaps: Bool?
    var hidden: Bool?
    var color: String?
    var highlight: String?
    var shading: String?
    var sizePt: Double?
    var sizeCsPt: Double?
    var font: String?
    var fontTheme: String?
    var fontEa: String?
    var fontCs: String?
    var fontCsTheme: String?
    var boldCs: Bool?
    var italicCs: Bool?
    var vertAlign: String?
    var spacingPt: Double?
    var positionPt: Double?
    var rtl: Bool?
    var emboss: Bool?
    var border: Border?
    /// Character scale (w:w) in per cent: letters stretched or squeezed sideways.
    var scale: Double?

    init() {}

    /// [over] wins wherever it says something.
    func with(_ over: RunProps?) -> RunProps {
        guard let over else { return self }
        var r = RunProps()
        r.styleId = over.styleId ?? styleId
        r.bold = over.bold ?? bold
        r.italic = over.italic ?? italic
        r.underline = over.underline ?? underline
        r.underlineColor = over.underlineColor ?? underlineColor
        r.strike = over.strike ?? strike
        r.dstrike = over.dstrike ?? dstrike
        r.caps = over.caps ?? caps
        r.smallCaps = over.smallCaps ?? smallCaps
        r.hidden = over.hidden ?? hidden
        r.color = over.color ?? color
        r.highlight = over.highlight ?? highlight
        r.shading = over.shading ?? shading
        r.sizePt = over.sizePt ?? sizePt
        r.sizeCsPt = over.sizeCsPt ?? sizeCsPt
        // Theme and named fonts replace each other: a later layer's choice wins whichever kind it is.
        let overFont = over.font != nil || over.fontTheme != nil
        r.font = overFont ? over.font : font
        r.fontTheme = overFont ? over.fontTheme : fontTheme
        r.fontEa = over.fontEa ?? fontEa
        let overCs = over.fontCs != nil || over.fontCsTheme != nil
        r.fontCs = overCs ? over.fontCs : fontCs
        r.fontCsTheme = overCs ? over.fontCsTheme : fontCsTheme
        r.boldCs = over.boldCs ?? boldCs
        r.italicCs = over.italicCs ?? italicCs
        r.vertAlign = over.vertAlign ?? vertAlign
        r.spacingPt = over.spacingPt ?? spacingPt
        r.positionPt = over.positionPt ?? positionPt
        r.rtl = over.rtl ?? rtl
        r.emboss = over.emboss ?? emboss
        r.border = over.border ?? border
        r.scale = over.scale ?? scale
        return r
    }

    func withoutStyle() -> RunProps {
        var r = self
        r.styleId = nil
        return r
    }

    static func of(_ e: XmlElement?) -> RunProps? {
        guard let e else { return nil }
        let fonts = e.kid("rFonts")
        var r = RunProps()
        r.styleId = e.kv("rStyle")
        r.bold = e.flag("b")
        r.italic = e.flag("i")
        r.boldCs = e.flag("bCs")
        r.italicCs = e.flag("iCs")
        if let u = e.kid("u") {
            r.underline = u.v() ?? "single"
            r.underlineColor = u.attr("color").flatMap(wordColor)
        }
        r.strike = e.flag("strike")
        r.dstrike = e.flag("dstrike")
        r.caps = e.flag("caps")
        r.smallCaps = e.flag("smallCaps")
        r.hidden = e.flag("vanish") ?? e.flag("specVanish")
        r.color = e.kid("color")?.v().flatMap(wordColor)
        r.highlight = e.kv("highlight").flatMap(highlightColor)
        r.shading = e.kid("shd").flatMap(shadingColor)
        r.sizePt = e.kid("sz")?.num("val").map { $0 / 2 }
        r.sizeCsPt = e.kid("szCs")?.num("val").map { $0 / 2 }
        if let f = fonts {
            r.font = f.attr("ascii") ?? f.attr("hAnsi")
            if f.attr("ascii") == nil && f.attr("hAnsi") == nil { r.fontTheme = f.attr("asciiTheme") ?? f.attr("hAnsiTheme") }
            r.fontEa = f.attr("eastAsia")
            r.fontCs = f.attr("cs")
            if f.attr("cs") == nil { r.fontCsTheme = f.attr("cstheme") }
        }
        r.vertAlign = e.kv("vertAlign")
        r.spacingPt = WordMeasure.twips(e.kid("spacing")?.num("val"))
        r.positionPt = e.kid("position")?.num("val").map { $0 / 2 }
        r.rtl = e.flag("rtl")
        r.emboss = e.flag("emboss")
        r.border = Border.of(e.kid("bdr"))
        if let w = e.kid("w")?.num("val"), w >= 1, w <= 600 { r.scale = w }
        return r
    }
}

/// Paragraph formatting (w:pPr).
struct ParaProps {
    var styleId: String?
    var align: String?
    var indLeft: Double?
    var indRight: Double?
    /// Positive: first line indent; negative: hanging indent.
    var indFirst: Double?
    var spaceBefore: Double?
    var spaceAfter: Double?
    var beforeAuto: Bool?
    var afterAuto: Bool?
    var line: Double?
    var lineRule: String?
    var keepNext: Bool?
    var keepLines: Bool?
    var pageBreakBefore: Bool?
    var widowControl: Bool?
    var contextualSpacing: Bool?
    var numId: String?
    var ilvl: Int?
    var tabs: [XmlElement]?
    var shading: String?
    var borders: Ordered<Border>?
    var bidi: Bool?
    var outlineLvl: Int?
    /// The paragraph mark's run properties: empty lines and list numbers use them.
    var markRun: RunProps?

    init() {}

    func with(_ over: ParaProps?) -> ParaProps {
        guard let over else { return self }
        var p = ParaProps()
        p.styleId = over.styleId ?? styleId
        p.align = over.align ?? align
        p.indLeft = over.indLeft ?? indLeft
        p.indRight = over.indRight ?? indRight
        p.indFirst = over.indFirst ?? indFirst
        p.spaceBefore = over.spaceBefore ?? (over.beforeAuto == true ? nil : spaceBefore)
        p.spaceAfter = over.spaceAfter ?? (over.afterAuto == true ? nil : spaceAfter)
        p.beforeAuto = over.beforeAuto ?? (over.spaceBefore != nil ? false : beforeAuto)
        p.afterAuto = over.afterAuto ?? (over.spaceAfter != nil ? false : afterAuto)
        p.line = over.line ?? line
        p.lineRule = over.line != nil ? over.lineRule : lineRule
        p.keepNext = over.keepNext ?? keepNext
        p.keepLines = over.keepLines ?? keepLines
        p.pageBreakBefore = over.pageBreakBefore ?? pageBreakBefore
        p.widowControl = over.widowControl ?? widowControl
        p.contextualSpacing = over.contextualSpacing ?? contextualSpacing
        p.numId = over.numId ?? numId
        p.ilvl = over.ilvl ?? (over.numId != nil ? nil : ilvl)
        if let t = over.tabs { p.tabs = (tabs ?? []) + t } else { p.tabs = tabs }
        p.shading = over.shading ?? shading
        if let b = over.borders { p.borders = (borders ?? Ordered()).merged(b) } else { p.borders = borders }
        p.bidi = over.bidi ?? bidi
        p.outlineLvl = over.outlineLvl ?? outlineLvl
        if let m = markRun { p.markRun = m.with(over.markRun) } else { p.markRun = over.markRun }
        return p
    }

    func withoutStyle() -> ParaProps {
        var p = self
        p.styleId = nil
        return p
    }

    /// The tab stops in force: later layers add stops or clear ones set below them.
    func tabStops() -> [TabStop] {
        var stops = Ordered<TabStop>()
        for t in tabs ?? [] {
            guard let pos = WordMeasure.twips(t.num("pos")) else { continue }
            let key = String(javaRound(pos * 10))
            let v = t.v() ?? "left"
            if v == "clear" {
                stops[key] = nil
            } else {
                let leader = t.attr("leader").flatMap { $0 == "none" ? nil : $0 }
                stops[key] = TabStop(posPt: pos, align: v, leader: leader)
            }
        }
        // A stable sort, as Kotlin's sortedBy.
        return stops.pairs.map { $0.1 }.enumerated()
            .sorted { $0.element.posPt != $1.element.posPt ? $0.element.posPt < $1.element.posPt : $0.offset < $1.offset }
            .map { $0.element }
    }

    static func of(_ e: XmlElement?) -> ParaProps? {
        guard let e else { return nil }
        let ind = e.kid("ind")
        let spacing = e.kid("spacing")
        let numPr = e.kid("numPr")
        var first: Double?
        if let i = ind {
            if let h = i.num("hanging") { first = -h } else { first = i.num("firstLine") }
        }
        var p = ParaProps()
        p.styleId = e.kv("pStyle")
        p.align = e.kv("jc")
        p.indLeft = WordMeasure.twips(ind.flatMap { $0.num("left") ?? $0.num("start") })
        p.indRight = WordMeasure.twips(ind.flatMap { $0.num("right") ?? $0.num("end") })
        p.indFirst = WordMeasure.twips(first)
        p.spaceBefore = WordMeasure.twips(spacing?.num("before"))
        p.spaceAfter = WordMeasure.twips(spacing?.num("after"))
        p.beforeAuto = spacing?.attr("beforeAutospacing").map { $0 == "1" || $0 == "true" || $0 == "on" }
        p.afterAuto = spacing?.attr("afterAutospacing").map { $0 == "1" || $0 == "true" || $0 == "on" }
        p.line = spacing?.num("line")
        p.lineRule = spacing?.attr("lineRule") ?? (spacing?.num("line") != nil ? "auto" : nil)
        p.keepNext = e.flag("keepNext")
        p.keepLines = e.flag("keepLines")
        p.pageBreakBefore = e.flag("pageBreakBefore")
        p.widowControl = e.flag("widowControl")
        p.contextualSpacing = e.flag("contextualSpacing")
        p.numId = numPr?.kv("numId")
        p.ilvl = numPr?.kv("ilvl").flatMap { Int($0) }
        p.tabs = e.kid("tabs")?.kids("tab")
        p.shading = e.kid("shd").flatMap(shadingColor)
        if let b = e.kid("pBdr") {
            var m = Ordered<Border>()
            for k in b.kids { if let border = Border.of(k) { m[k.name] = border } }
            if !m.isEmpty { p.borders = m }
        }
        p.bidi = e.flag("bidi")
        p.outlineLvl = e.kv("outlineLvl").flatMap { Int($0) }
        p.markRun = RunProps.of(e.kid("rPr"))
        return p
    }
}

/// A conditional part of a table style (first row, banded rows…).
struct TableStylePart {
    let para: ParaProps?
    let run: RunProps?
    let cellShading: String?
    let cellBorders: Ordered<Border>?
    let tableBorders: Ordered<Border>?
}

final class WordStyle {
    let id: String
    let type: String
    let name: String?
    let basedOn: String?
    let para: ParaProps?
    let run: RunProps?
    let element: XmlElement

    init(id: String, type: String, name: String?, basedOn: String?, para: ParaProps?, run: RunProps?, element: XmlElement) {
        self.id = id
        self.type = type
        self.name = name
        self.basedOn = basedOn
        self.para = para
        self.run = run
        self.element = element
    }
}

/// styles.xml with inheritance (w:basedOn) resolved on demand.
final class StyleSheet {
    let styles: [String: WordStyle]
    let defaultRun: RunProps
    let defaultPara: ParaProps
    private var defaults: [String: String] = [:]
    private let theme: WordTheme
    private var paraCache: [String: (ParaProps, RunProps)] = [:]

    init(_ root: XmlElement?, theme: WordTheme) {
        self.theme = theme
        var map: [String: WordStyle] = [:]
        var defs: [String: String] = [:]
        for s in root?.kids("style") ?? [] {
            guard let id = s.attr("styleId") else { continue }
            let type = s.attr("type") ?? "paragraph"
            if let d = s.attr("default"), d == "1" || d == "true" || d == "on", defs[type] == nil { defs[type] = id }
            map[id] = WordStyle(id: id, type: type, name: s.kv("name"), basedOn: s.kv("basedOn"),
                                para: ParaProps.of(s.kid("pPr")), run: RunProps.of(s.kid("rPr")), element: s)
        }
        styles = map
        defaults = defs
        let dd = root?.kid("docDefaults")
        // Word's built-in defaults when styles.xml says nothing: 10 pt, single spacing, no space.
        var base = RunProps()
        base.sizePt = 10
        defaultRun = base.with(RunProps.of(dd?.kid("rPrDefault")?.kid("rPr")))
        defaultPara = ParaProps().with(ParaProps.of(dd?.kid("pPrDefault")?.kid("pPr")))
    }

    func defaultStyle(_ type: String) -> String? { defaults[type] }

    /// The chain from the root ancestor down to [id] (cycles and missing styles cut it short).
    private func chain(_ id: String?) -> [WordStyle] {
        var out: [WordStyle] = []
        var cur = id
        var seen = Set<String>()
        while let c = cur, seen.insert(c).inserted {
            guard let s = styles[c] else { break }
            out.append(s)
            cur = s.basedOn
        }
        return out.reversed()
    }

    /// A paragraph style's own paragraph and run properties, inheritance applied (no defaults).
    func paragraph(_ id: String?) -> (ParaProps, RunProps) {
        let key = id ?? ""
        if let hit = paraCache[key] { return hit }
        var p = ParaProps()
        var r = RunProps()
        for s in chain(id) {
            p = p.with(s.para?.withoutStyle())
            r = r.with(s.run)
        }
        paraCache[key] = (p, r)
        return (p, r)
    }

    /// A character style's run properties, inheritance applied.
    func character(_ id: String?) -> RunProps {
        var r = RunProps()
        for s in chain(id) { r = r.with(s.run?.withoutStyle()) }
        return r
    }

    func name(_ id: String?) -> String? { id.flatMap { styles[$0]?.name } }

    /// Heading level 1-6 for a "heading N" / "Title" style, by outline level or name.
    func headingLevel(_ id: String?, outline: Int?) -> Int? {
        if let o = outline, (0...5).contains(o) { return o + 1 }
        var cur = id
        var seen = Set<String>()
        while let c = cur, seen.insert(c).inserted {
            guard let s = styles[c] else { break }
            if let o = s.para?.outlineLvl { return (0...5).contains(o) ? o + 1 : nil }
            if let n = s.name?.lowercased().trimmingCharacters(in: .whitespacesAndNewlines) {
                if n.count == 9, n.hasPrefix("heading "), let d = n.last?.wholeNumberValue, (1...6).contains(d), n.last!.isASCII { return d }
                if n == "title" { return 1 }
            }
            cur = s.basedOn
        }
        return nil
    }

    /// A table style: its whole-table layer and its conditional parts, inheritance applied.
    func table(_ id: String?) -> TableStyle {
        var props = TableStyleProps()
        var para = ParaProps()
        var run = RunProps()
        var parts: [String: TableStylePart] = [:]
        for s in chain(id ?? defaultStyle("table")) {
            if s.type != "table" { continue }
            props = props.with(TableStyleProps.of(s.element.kid("tblPr")))
            para = para.with(s.para?.withoutStyle())
            run = run.with(s.run)
            if let shd = s.element.kid("tcPr")?.kid("shd").flatMap(shadingColor) { props.cellShading = shd }
            for c in s.element.kids("tblStylePr") {
                guard let type = c.attr("type") else { continue }
                let tcPr = c.kid("tcPr")
                let prev = parts[type]
                parts[type] = TableStylePart(
                    para: (prev?.para ?? ParaProps()).with(ParaProps.of(c.kid("pPr"))),
                    run: (prev?.run ?? RunProps()).with(RunProps.of(c.kid("rPr"))),
                    cellShading: tcPr?.kid("shd").flatMap(shadingColor) ?? prev?.cellShading,
                    cellBorders: tcPr?.kid("tcBorders").map(bordersOf) ?? prev?.cellBorders,
                    tableBorders: c.kid("tblPr")?.kid("tblBorders").map(bordersOf) ?? prev?.tableBorders
                )
            }
        }
        return TableStyle(props: props, para: para, run: run, parts: parts)
    }

    func themeFont(_ name: String?) -> String? { theme.font(name) }
}

struct TableStyleProps {
    var borders: Ordered<Border>?
    var cellMargins: Ordered<Double>?
    var cellShading: String?
    var bandRows: Int?
    var bandCols: Int?

    init() {}

    func with(_ o: TableStyleProps?) -> TableStyleProps {
        guard let o else { return self }
        var t = TableStyleProps()
        if let b = o.borders { t.borders = (borders ?? Ordered()).merged(b) } else { t.borders = borders }
        if let m = o.cellMargins { t.cellMargins = (cellMargins ?? Ordered()).merged(m) } else { t.cellMargins = cellMargins }
        t.cellShading = o.cellShading ?? cellShading
        t.bandRows = o.bandRows ?? bandRows
        t.bandCols = o.bandCols ?? bandCols
        return t
    }

    static func of(_ e: XmlElement?) -> TableStyleProps? {
        guard let e else { return nil }
        var t = TableStyleProps()
        t.borders = e.kid("tblBorders").map(bordersOf)
        t.cellMargins = e.kid("tblCellMar").map(marginsOf)
        t.cellShading = e.kid("shd").flatMap(shadingColor)
        t.bandRows = e.kv("tblStyleRowBandSize").flatMap { Int($0) }
        t.bandCols = e.kv("tblStyleColBandSize").flatMap { Int($0) }
        return t
    }
}

struct TableStyle {
    let props: TableStyleProps
    let para: ParaProps
    let run: RunProps
    let parts: [String: TableStylePart]
}

private func sideName(_ n: String) -> String {
    switch n {
    case "start": return "left"
    case "end": return "right"
    default: return n
    }
}

func bordersOf(_ e: XmlElement) -> Ordered<Border> {
    var m = Ordered<Border>()
    for k in e.kids { if let b = Border.of(k) { m[sideName(k.name)] = b } }
    return m
}

/// Cell margins in points by side.
func marginsOf(_ e: XmlElement) -> Ordered<Double> {
    var m = Ordered<Double>()
    for k in e.kids {
        if let type = k.attr("type"), type != "dxa" { continue }
        if let w = WordMeasure.twips(k.num("w")) { m[sideName(k.name)] = w }
    }
    return m
}

/// The major/minor fonts of theme1.xml, for asciiTheme="minorHAnsi" and the like.
final class WordTheme {
    private var fonts: [String: String] = [:]

    init(_ root: XmlElement?) {
        let scheme = root?.find("fontScheme")
        for kind in ["major", "minor"] {
            let f = scheme?.kid("\(kind)Font")
            for (tag, key) in [("latin", "Latin"), ("ea", "Ea"), ("cs", "Cs")] {
                if let t = f?.kid(tag)?.attr("typeface"), !t.trimmingCharacters(in: .whitespaces).isEmpty {
                    fonts[kind + key] = t
                }
            }
        }
    }

    func font(_ theme: String?) -> String? {
        guard let theme else { return nil }
        let kind = theme.hasPrefix("major") ? "major" : "minor"
        let pick: String?
        if theme.hasSuffix("EastAsia") {
            pick = fonts[kind + "Ea"]
        } else if theme.hasSuffix("Bidi") {
            pick = fonts[kind + "Cs"]
        } else {
            pick = fonts[kind + "Latin"]
        }
        return pick ?? fonts[kind + "Latin"]
    }
}

// MARK: - numbering.xml

struct NumLevel {
    let start: Int
    let format: String
    let text: String?
    let restart: Int?
    let legal: Bool
    let suffix: String
    let align: String?
    let para: ParaProps?
    let run: RunProps?

    static func of(_ e: XmlElement, base: NumLevel? = nil) -> NumLevel {
        NumLevel(
            start: e.kv("start").flatMap { Int($0) } ?? base?.start ?? 1,
            format: e.kv("numFmt") ?? base?.format ?? "decimal",
            text: e.kid("lvlText")?.v() ?? base?.text,
            restart: e.kv("lvlRestart").flatMap { Int($0) } ?? base?.restart,
            legal: e.flag("isLgl") ?? base?.legal ?? false,
            suffix: e.kv("suff") ?? base?.suffix ?? "tab",
            align: e.kv("lvlJc") ?? base?.align,
            para: ParaProps.of(e.kid("pPr")) ?? base?.para,
            run: RunProps.of(e.kid("rPr")) ?? base?.run
        )
    }
}

/**
 Numbered and bulleted lists. Counters are kept per abstract list, as Word does: two w:num
 that share an abstract list continue each other unless one restarts with w:startOverride.
 */
final class Numbering {
    private var abstracts: [String: XmlElement] = [:]
    private var nums: [String: XmlElement] = [:]
    private var counters: [String: [Int]] = [:]
    private var used: [String: [Bool]] = [:]
    private var overridden = Set<String>()
    private let styles: () -> StyleSheet?

    init(_ root: XmlElement?, styles: @escaping () -> StyleSheet?) {
        self.styles = styles
        for a in root?.kids("abstractNum") ?? [] { if let id = a.attr("abstractNumId") { abstracts[id] = a } }
        for n in root?.kids("num") ?? [] { if let id = n.attr("numId") { nums[id] = n } }
    }

    /// The abstract list behind [numId], following w:numStyleLink through numbering styles.
    private func abstractOf(_ numId: String, depth: Int = 0) -> (String, XmlElement)? {
        guard let num = nums[numId], let absId = num.kv("abstractNumId"), let abs = abstracts[absId] else { return nil }
        if let link = abs.kv("numStyleLink"), depth < 4 {
            if let linked = styles()?.styles[link]?.para?.numId, linked != numId {
                return abstractOf(linked, depth: depth + 1)
            }
        }
        return (absId, abs)
    }

    func level(_ numId: String, _ ilvl: Int) -> NumLevel? {
        guard let (_, abs) = abstractOf(numId) else { return nil }
        let base = abs.kids("lvl").first { $0.attr("ilvl").flatMap { Int($0) } == ilvl }.map { NumLevel.of($0) }
        let override = nums[numId]?.kids("lvlOverride").first { $0.attr("ilvl").flatMap { Int($0) } == ilvl }
        if let l = override?.kid("lvl") { return NumLevel.of(l, base: base) }
        return base
    }

    /// Counts one more paragraph at [ilvl] of list [numId] and returns its label, or nil for none.
    func next(_ numId: String, _ ilvl: Int) -> String? {
        if numId == "0" { return nil }
        guard let (absId, _) = abstractOf(numId), let lvl = level(numId, ilvl) else { return nil }
        var c = counters[absId] ?? Array(repeating: 0, count: 9)
        var u = used[absId] ?? Array(repeating: false, count: 9)
        // A w:startOverride restarts its level the first time this w:num is used.
        if overridden.insert(numId).inserted {
            for o in nums[numId]?.kids("lvlOverride") ?? [] {
                guard let l = o.attr("ilvl").flatMap({ Int($0) }) else { continue }
                guard let s = o.kv("startOverride").flatMap({ Int($0) }) ?? o.kid("lvl")?.kv("start").flatMap({ Int($0) }) else { continue }
                if (0...8).contains(l) {
                    c[l] = s &- 1
                    u[l] = true
                }
            }
        }
        let lv = min(max(ilvl, 0), 8)
        c[lv] = u[lv] ? c[lv] &+ 1 : lvl.start
        u[lv] = true
        // Deeper levels start again (w:lvlRestart can delay that; 0 means never restart).
        if lv < 8 {
            for d in (lv + 1)...8 {
                let restartAfter = level(numId, d)?.restart
                if restartAfter == 0 { continue }
                if restartAfter == nil || lv < restartAfter! { u[d] = false }
            }
        }
        counters[absId] = c
        used[absId] = u
        if lvl.format == "none" {
            guard let t = lvl.text, !t.contains("%") else { return "" }
            return t
        }
        guard let text = lvl.text else { return "" }
        // %1…%9 stand for the counters of levels 1…9.
        var out = ""
        let chars = Array(text)
        var i = 0
        while i < chars.count {
            if chars[i] == "%", i + 1 < chars.count, let d = chars[i + 1].wholeNumberValue, chars[i + 1].isASCII, d >= 1 {
                let k = d - 1
                let kl = k == lv ? lvl : level(numId, k)
                let value = k == lv ? c[lv] : (u[k] ? c[k] : (kl?.start ?? 1))
                let format = lvl.legal && k != lv ? "decimal" : (kl?.format ?? "decimal")
                out += format == "bullet" ? "%\(d)" : Numbering.formatNumber(value, format)
                i += 2
                continue
            }
            out.append(chars[i])
            i += 1
        }
        return out
    }

    static func formatNumber(_ n: Int, _ format: String) -> String {
        switch format {
        case "decimal", "decimalHalfWidth", "decimalFullWidth": return String(n)
        case "decimalZero": return (0...9).contains(n) ? "0\(n)" : String(n)
        case "upperRoman": return roman(n)
        case "lowerRoman": return roman(n).lowercased()
        case "upperLetter": return letters(n)
        case "lowerLetter": return letters(n).lowercased()
        case "ordinal": return String(n) + ordinalSuffix(n)
        case "decimalEnclosedCircle", "decimalEnclosedCircleChinese":
            if (1...20).contains(n), let s = Unicode.Scalar(0x2460 + n - 1) { return String(Character(s)) }
            return String(n)
        case "decimalEnclosedParen": return "(\(n))"
        case "decimalEnclosedFullstop": return "\(n)."
        case "hindiNumbers", "hindiCounting": return shiftDigits(n, 0x0966)
        case "arabicAbjad", "arabicAlpha": return shiftDigits(n, 0x0660)
        case "none": return ""
        default: return String(n)
        }
    }

    private static func shiftDigits(_ n: Int, _ zero: UInt32) -> String {
        var out = ""
        for ch in String(n).unicodeScalars {
            if let d = ch.properties.numericType == .decimal ? Int(String(ch)) : nil, let s = Unicode.Scalar(zero + UInt32(d)) {
                out.unicodeScalars.append(s)
            } else {
                out.unicodeScalars.append(ch)
            }
        }
        return out
    }

    static func roman(_ n: Int) -> String {
        if n <= 0 || n >= 4000 { return String(n) }
        let v = [1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1]
        let s = ["M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"]
        var x = n
        var b = ""
        for i in v.indices { while x >= v[i] { b += s[i]; x -= v[i] } }
        return b
    }

    /// Word's letters: A…Z, then AA…ZZ, AAA… (the letter repeats, it doesn't carry).
    static func letters(_ n: Int) -> String {
        if n <= 0 { return String(n) }
        let letter = Character(Unicode.Scalar(UInt8(65 + (n - 1) % 26)))
        let times = min((n - 1) / 26 + 1, 1000)
        return String(repeating: String(letter), count: times)
    }

    private static func ordinalSuffix(_ n: Int) -> String {
        if (11...13).contains(n % 100) { return "th" }
        switch n % 10 {
        case 1: return "st"
        case 2: return "nd"
        case 3: return "rd"
        default: return "th"
        }
    }
}

// MARK: - colours

/// "FF0000" -> "#ff0000"; "auto" -> nil.
func wordColor(_ v: String?) -> String? {
    guard let v, v.lowercased() != "auto" else { return nil }
    var hex = v.trimmingCharacters(in: .whitespacesAndNewlines)
    if hex.hasPrefix("#") { hex.removeFirst() }
    guard hex.count == 6, hex.allSatisfy({ $0.isASCII && $0.isHexDigit }) else { return nil }
    return "#" + hex.lowercased()
}

func shadingColor(_ shd: XmlElement) -> String? {
    let fill = wordColor(shd.attr("fill"))
    let pattern = shd.v()
    let fg = wordColor(shd.attr("color"))
    if pattern == "solid" { return fg ?? "#000000" }
    if let pattern, pattern.hasPrefix("pct"), let fg {
        // A dot pattern of fg over fill: printed as the blend it looks like.
        // Int32 and clamped to 0-100, so an absurd percentage in the file can't overflow.
        guard let pct = Int32(pattern.dropFirst(3)) else { return fill }
        return blend(fg, fill ?? "#ffffff", Double(min(max(pct, 0), 100)) / 100)
    }
    return fill
}

private func blend(_ fg: String, _ bg: String, _ k: Double) -> String {
    func ch(_ c: String, _ i: Int) -> Int {
        let a = Array(c.utf8)
        return Int(String(decoding: a[(1 + i * 2)..<(3 + i * 2)], as: UTF8.self), radix: 16) ?? 0
    }
    let digits = Array("0123456789abcdef")
    var out = "#"
    for i in 0..<3 {
        let raw = Double(ch(fg, i)) * k + Double(ch(bg, i)) * (1 - k)
        let v = raw.isFinite ? Int(min(max(raw, 0), 255)) : 0
        out.append(digits[v / 16])
        out.append(digits[v % 16])
    }
    return out
}

func highlightColor(_ name: String) -> String? {
    switch name {
    case "yellow": return "#ffff00"
    case "green": return "#00ff00"
    case "cyan": return "#00ffff"
    case "magenta": return "#ff00ff"
    case "blue": return "#0000ff"
    case "red": return "#ff0000"
    case "darkBlue": return "#000080"
    case "darkCyan": return "#008080"
    case "darkGreen": return "#008000"
    case "darkMagenta": return "#800080"
    case "darkRed": return "#800000"
    case "darkYellow": return "#808000"
    case "darkGray": return "#808080"
    case "lightGray": return "#c0c0c0"
    case "black": return "#000000"
    case "white": return "#ffffff"
    default: return nil
    }
}

/// Java's Math.round: halves go up (towards positive infinity).
func javaRound(_ v: Double) -> Int64 {
    if !v.isFinite { return 0 }
    let r = (v + 0.5).rounded(.down)
    if r >= 9.2e18 { return Int64.max }
    if r <= -9.2e18 { return Int64.min }
    return Int64(r)
}

/// A CSS number: no trailing zeros, at most 2 decimals.
func fmt(_ v: Double) -> String {
    guard v.isFinite else { return "0" }
    let r = Double(javaRound(v * 100)) / 100
    if r == r.rounded(.down) { return String(Int64(r)) }
    return "\(r)"
}
