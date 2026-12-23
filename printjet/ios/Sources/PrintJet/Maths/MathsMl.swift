import Foundation

/**
 Formulas as MathML, which WebKit draws by itself. Everything in it is written here, sign by sign:
 nothing of the AI's answer gets into the page as markup.
 */
enum MathsMl {
    static let braces: Set<String> = ["⏞", "⏟"]
    /// Laid over the sign before it.
    static let slash = "\u{0338}"

    static let style = """
    .fx{direction:ltr;unicode-bidi:isolate}math{font-family:PJMath,math,serif;font-size:1.1em}.fx>span{display:inline-block}\
    mtd{padding:.25em .4em}mtable.eq mtd{padding:.25em 0}mtable.eq mtd.g{padding-left:2em}mtable.eq mtd.m{padding-left:.28em;padding-right:.28em}\
    mtd.t{border-top:1px solid}mtd.v{border-left:1px solid}mtd.b{border-bottom:1px solid}mtd.w{border-right:1px solid}mo.k{height:.35em}math .bd{font-weight:700}\
    msup>*+*,msub>*+*,msubsup>*+*,munderover>*+*{font-feature-settings:"ssty"}
    """

    /**
     [term] for a line of text, or, if [tall], for a line of its own. It is cut before its equals
     signs, and between the parts of a sum, so a long one goes on in the next line: WebKit never
     breaks a formula.
     */
    static func of(_ term: MathsTerm, tall: Bool) -> String {
        let terms = term.terms
        let body = pieces(terms, tall).map { "<span><math aria-hidden=\"true\"\(tall ? " displaystyle=\"true\"" : "")>\(row(terms, $0))</math></span>" }
        return "<span class=\"fx\" role=\"math\" aria-label=\"\(escaped(MathsText.of(term).replacingOccurrences(of: "\n", with: ", ")))\">\(body.joined(separator: "<wbr>"))</span>"
    }

    /// Sign by sign: for Swift's own search a quotation mark with an accent is another letter, and would stay.
    static func escaped(_ s: String) -> String {
        var out = ""
        for c in s.unicodeScalars {
            switch c {
            case "&": out += "&amp;"
            case "<": out += "&lt;"
            case ">": out += "&gt;"
            case "\"": out += "&quot;"
            default: if c.value >= 32 || c == "\n" || c == "\t" { out.unicodeScalars.append(c) }
            }
        }
        return out
    }

    /// Shorter formulas stay in one piece within a sentence.
    private static let long = 6
    private static let bar = MathsTerm.sign("|")

    /// The parts of a formula. On a line of its own even a short one may be too wide: fraction = fraction.
    private static func pieces(_ terms: [MathsTerm], _ tall: Bool) -> [Range<Int>] {
        if terms.count < long && !tall { return [0..<terms.count] }
        var cuts = [0], open = 0
        // |x + 1| has no left and right: such a formula is cut at its equals signs only.
        let sums = terms.count >= long && !terms.contains(bar)
        for (i, t) in terms.enumerated() {
            guard let sign = t.sign else { continue }
            if sign.kind == .open { open += 1 }
            if sign.kind == .close, sign.text != "!" { open -= 1 }
            let sum = sums && ["+", "−", "±"].contains(sign.text) && !isSign(terms, i)
            if open <= 0, i > cuts[cuts.count - 1], sign.kind == .relation || sum { cuts.append(i) }
        }
        return cuts.indices.map { cuts[$0]..<($0 + 1 < cuts.count ? cuts[$0 + 1] : terms.count) }
    }

    /// A minus that belongs to what follows (−3), not between two terms.
    static func isSign(_ terms: [MathsTerm], _ i: Int) -> Bool {
        guard let sign = terms[i].sign, ["+", "−", "±", "∓"].contains(sign.text) else { return false }
        guard i > 0 else { return true }
        // The first line of |−2| opens it, the second closes it.
        if terms[i - 1] == bar { return terms[..<i].filter { $0 == bar }.count % 2 == 1 }
        return terms[i - 1].sign.map { [.binary, .relation, .open, .comma, .big].contains($0.kind) } ?? false
    }

    private static let thin = "<mspace width=\"0.17em\"></mspace>"

    private static func row(_ terms: [MathsTerm], _ range: Range<Int>? = nil) -> String {
        var out = ""
        for i in range ?? 0..<terms.count {
            let t = terms[i]
            // sin x and 2 sin x, but sin(x).
            if t.isFunction, i > 0, terms[i - 1].ends { out += thin }
            if let sign = t.sign { out += op(sign, isSign(terms, i) ? "prefix" : sign.kind == .binary || sign.kind == .relation ? "infix" : nil) } else { out += one(t) }
            if t.isFunction, i + 1 < terms.count, terms[i + 1].needsGap { out += thin }
        }
        return out
    }

    private static func group(_ t: MathsTerm) -> String { "<mrow>\(row(t.terms))</mrow>" }

    private static func one(_ t: MathsTerm) -> String {
        switch t {
        case .row: return group(t)
        case .num(let text, let bold): return "<mn\(bold ? thick : "")>\(escaped(text))</mn>"
        case .id(let text, let upright, let bold):
            let own = bold ? String(String.UnicodeScalarView(text.unicodeScalars.map(Self.bold))) : text
            return "<mi\(bold && own == text ? thick : "")\(upright ? " mathvariant=\"normal\"" : "")>\(escaped(own))</mi>"
        case .fn(let name): return "<mi mathvariant=\"normal\">\(escaped(name))</mi>"
        case .op(let sign): return op(sign, nil)
        // The spaces at its ends would be lost.
        case .words(let text): return "<mtext>\(escaped(text.replacingOccurrences(of: " ", with: "\u{A0}")))</mtext>"
        case .space(let em): return "<mspace width=\"\(em)em\"></mspace>"
        case .frac(let top, let bottom, let line, let big):
            // Its line is longer than those of the fractions in it: which one is the main line would be unclear.
            let side = line && (top.hasFraction || bottom.hasFraction) ? "<mspace width=\"0.1em\"></mspace>" : ""
            let frac = "<mfrac\(line ? "" : " linethickness=\"0\"")><mrow>\(side)\(row(top.terms))\(side)</mrow><mrow>\(side)\(row(bottom.terms))\(side)</mrow></mfrac>"
            return big ? "<mstyle displaystyle=\"true\">\(frac)</mstyle>" : frac
        case .root(let of, let index): return index.map { "<mroot>\(group(of))\(group($0))</mroot>" } ?? "<msqrt>\(group(of))</msqrt>"
        case .script(let base, let sub, let sup, let limits): return script(base, sub, sup, limits)
        case .marked(let of, let mark, let wide, let under): return marked(of, mark, wide, under)
        case .fence(let open, let of, let close):
            let grows = !of.isLow
            return "<mrow>\(edge(open, "prefix", grows))\(group(of))\(edge(close, "postfix", grows))</mrow>"
        case .grid(let grid): return table(grid)
        case .blank(let of): return "<mphantom>\(group(of))</mphantom>"
        case .struck(let of): return enclosed(group(of), "updiagonalstrike")
        case .boxed(let of): return enclosed(group(of), "box")
        }
    }

    private static let thick = " class=\"bd\""

    private static func enclosed(_ inside: String, _ how: String) -> String { "<menclose notation=\"\(how)\">\(inside)</menclose>" }

    /// The font has bold letters of its own, but only Latin ones.
    private static func bold(_ c: Unicode.Scalar) -> Unicode.Scalar {
        if ("A"..."Z").contains(c) { return Unicode.Scalar(0x1D400 + c.value - 0x41)! }
        if ("a"..."z").contains(c) { return Unicode.Scalar(0x1D41A + c.value - 0x61)! }
        return c
    }

    /// The signs of the font that grow over several letters.
    private static let growing = ["→": "\u{20D7}", "←": "\u{20D6}", "↔": "\u{20E1}", "^": "\u{0302}"]

    private static func marked(_ of: MathsTerm, _ mark: String, _ wide: Bool, _ under: Bool) -> String {
        // Over a single letter a sign that grows is wider than the place WebKit keeps for it.
        let own = under ? nil : growing[mark]
        let grows = wide && mark != "~" && (own == nil && mark != "‾" || MathsText.of(of).unicodeScalars.count > 1)
        if grows, mark == "‾" || mark == "_" { return enclosed(group(of), under ? "bottom" : "top") }
        let tag = under ? "munder" : "mover"
        // A sign that doesn't grow stands a whole line above the letter, unless its box is low (.k).
        return "<\(tag)\(under ? "" : " accent=\"true\"")>\(group(of))<mo stretchy=\"\(grows)\" lspace=\"0\" rspace=\"0\"\(grows || under ? "" : " class=\"k\"")>\(escaped(grows ? own ?? mark : mark))</mo></\(tag)>"
    }

    private static func script(_ base: MathsTerm, _ sub: MathsTerm?, _ sup: MathsTerm?, _ limits: Bool) -> String {
        let tag = sub == nil ? (limits ? "mover" : "msup") : sup == nil ? (limits ? "munder" : "msub") : limits ? "munderover" : "msubsup"
        let first = switch base {
        // In a line of text the limits of a sum stand beside it, as in a book.
        case .op(let sign): sign.high > 0 ? group(base) : op(sign, sign.kind == .big ? "prefix" : nil)
        case .fn(let name): limits ? "<mo form=\"prefix\" movablelimits=\"true\" lspace=\"0\" rspace=\"0\">\(escaped(name))</mo>" : one(base)
        default: group(base)
        }
        return "<\(tag)>\(first)\([sub, sup].compactMap { $0.map(group) }.joined())</\(tag)>"
    }

    private static func op(_ sign: MathsSign, _ form: String?) -> String {
        // The font has no slash to lay over a sign.
        if sign.text.unicodeScalars.last == slash.unicodeScalars.first {
            var bare = sign
            bare.text = String(String.UnicodeScalarView(sign.text.unicodeScalars.dropLast()))
            return enclosed(op(bare, form), "updiagonalstrike")
        }
        let how = if sign.high > 0 {
            (sign.kind == .relation ? " lspace=\".28em\" rspace=\".28em\"" : " lspace=\"0\" rspace=\"0\"") + " stretchy=\"true\" symmetric=\"true\" minsize=\"\(sign.high)em\" maxsize=\"\(sign.high)em\""
        } else if sign.kind == .plain {
            // An ordinary sign, without space around it.
            " stretchy=\"false\" lspace=\"0\" rspace=\"0\""
        } else if sign.kind == .open || sign.kind == .close {
            " stretchy=\"false\" form=\"\(sign.kind == .open ? "prefix" : "postfix")\""
        } else if ["mod", ":", "∣", "∥"].contains(sign.text) {
            " form=\"infix\" stretchy=\"false\" lspace=\".28em\" rspace=\".28em\""
        } else { form.map { " form=\"\($0)\"" } ?? "" }
        return "<mo\(how)>\(escaped(sign.text))</mo>"
    }

    private static func edge(_ sign: String, _ form: String, _ grows: Bool) -> String {
        sign.isEmpty ? "" : "<mo form=\"\(form)\" stretchy=\"\(grows)\" symmetric=\"true\" fence=\"true\" lspace=\"0\" rspace=\"0\">\(escaped(sign))</mo>"
    }

    private static func table(_ t: MathsGrid) -> String {
        let columns = t.rows.map(\.count).max() ?? 0, sides = t.align.filter { $0 != "|" }.map { $0 }, equations = t.kind != .plain
        var out = equations ? "<mtable class=\"eq\" displaystyle=\"true\">" : "<mtable>"
        for (r, cells) in t.rows.enumerated() {
            out += "<mtr>"
            for c in 0..<columns {
                let side: Character = columns == 1 && equations ? "l" : c < sides.count ? sides[c] : t.align == "rl" && equations ? (c % 2 == 0 ? "r" : "l") : sides.last ?? "c"
                var classes: [String] = []
                if t.lines.contains(r) { classes.append("t") }
                if r == t.rows.count - 1, t.lines.contains(t.rows.count) { classes.append("b") }
                // A second equation or a remark beside the first.
                if t.kind == .align, c > 0, c % 2 == 0 { classes.append("g") }
                // An equals sign alone in its cell gets no space of its own.
                if t.kind == .array, c == 1 { classes.append("m") }
                if t.hasLine(before: c) { classes.append("v") }
                if c == columns - 1, t.hasLine(before: columns) { classes.append("w") }
                // Not -webkit-right and its like: they push the signs of a cell apart.
                out += "<mtd style=\"text-align:\(side == "l" ? "left" : side == "r" ? "right" : "center")\"\(classes.isEmpty ? "" : " class=\"\(classes.joined(separator: " "))\"")>"
                if c < cells.count {
                    let terms = cells[c].terms
                    // The second column of an equation starts with its equals sign.
                    if c > 0, equations, let first = terms.first?.sign, first.kind == .binary { out += op(first, "infix") + row(Array(terms.dropFirst())) } else { out += row(terms) }
                }
                out += "</mtd>"
            }
            out += "</mtr>"
        }
        return out + "</mtable>"
    }
}

private extension MathsGrid {
    /// Whether a line stands before column [n], or after the last one.
    func hasLine(before n: Int) -> Bool {
        var column = 0
        for c in align { if c != "|" { column += 1 } else if column == n { return true } }
        return false
    }
}

private extension MathsTerm {
    var isFunction: Bool {
        switch self {
        case .fn: true
        case .script(let base, _, _, _): base.isFunction
        default: false
        }
    }

    /// Something stands there that a function after it keeps away from.
    var ends: Bool {
        switch self {
        case .op(let sign): sign.kind == .close
        case .space: false
        default: true
        }
    }

    /// After a function's name.
    var needsGap: Bool {
        switch self {
        case .op, .fence, .space: false
        default: !isFunction
        }
    }

    var hasFraction: Bool {
        switch self {
        case .frac(_, _, let line, _): line
        case .row(let terms): terms.contains(where: \.hasFraction)
        default: false
        }
    }

    /// No higher than a usual bracket.
    var isLow: Bool {
        switch self {
        case .row(let terms): terms.allSatisfy(\.isLow)
        case .fence(_, let of, _): of.isLow
        case .script(let base, let sub, let sup, let limits): !limits && [base, sub, sup].allSatisfy { $0?.isLow ?? true }
        case .op(let sign): sign.kind != .big && sign.high == 0
        case .num, .id, .fn, .words, .space: true
        default: false
        }
    }
}

/// Formulas in plain characters, for VoiceOver and for titles. Different formulas never look the same.
enum MathsText {
    static func of(_ t: MathsTerm) -> String {
        switch t {
        case .row(let terms): return trimmed(row(terms))
        case .num(let text, _), .id(let text, _, _), .fn(let text), .words(let text): return text
        case .op(let sign): return sign.text == "⋅" ? "·" : sign.text
        case .space(let em): return em >= 0.5 ? "  " : " "
        case .frac(let top, let bottom, let line, _): return line ? "\(tight(top, twoX: true))/\(tight(bottom))" : "\(of(top)) over \(of(bottom))"
        case .root(let inside, let index):
            guard let index = index.map(of) else { return "√" + tight(inside) }
            return (["3": "∛", "4": "∜"][index] ?? raised(index, up).map { $0 + "√" } ?? "\(index)-√") + tight(inside)
        case .script(let base, let sub, let sup, let limits): return script(base, sub, sup, limits)
        case .marked(let inside, let mark, let wide, let under): return marked(of(inside), mark, wide, under)
        case .fence(let open, let inside, let close): return open + of(inside).replacingOccurrences(of: "\n", with: "; ") + close
        case .grid(let grid):
            return grid.rows.map { cells in
                if grid.kind == .plain {
                    var line = cells.map(of).joined(separator: ", ")
                    while line.last?.isWhitespace == true { line.removeLast() }
                    return line
                }
                // One row again, so that a plus at the start of a cell stands between two terms.
                return trimmed(row(cells.enumerated().flatMap { c, cell in (c > 0 ? [.space(0.25)] : []) + cell.terms })).replacingOccurrences(of: " {2,}", with: " ", options: .regularExpression)
            }.joined(separator: "\n")
        case .blank(let inside): return String(repeating: "\u{2007}", count: of(inside).utf16.count)
        case .struck(let inside), .boxed(let inside): return of(inside)
        }
    }

    private static func trimmed(_ s: String) -> String { s.trimmingCharacters(in: CharacterSet(charactersIn: " ")) }

    private static func row(_ terms: [MathsTerm]) -> String {
        var out = ""
        func gap() { if let last = out.unicodeScalars.last, !last.properties.isWhitespace { out += " " } }
        for (i, t) in terms.enumerated() {
            let before = i > 0 ? terms[i - 1] : nil
            var sign = t.sign, function = false, big = sign?.kind == .big
            if case .script(let base, _, _, let limits) = t {
                if limits { sign = base.sign }
                if case .fn = base { function = true }
                big = base.sign?.kind == .big
            } else if case .fn = t { function = true }
            let isOp = t.sign != nil
            let spaced = (sign?.kind == .relation || isOp && sign?.kind == .binary) && !MathsMl.isSign(terms, i)
            let said = if case .row(let inner) = t { row(inner) } else { of(t) }
            // 1/2 and 3/4 side by side are multiplied: 1/23/4 would be something else.
            let times = before.map { isFraction(core($0)) } == true && (isFraction(core(t)) || said.unicodeScalars.first?.properties.generalCategory == .decimalNumber)
            let afterFunction = before.map(isFunction) == true && !isOp && !isFence(t)
            // 2 and 3/4 side by side would read as 23/4.
            let mixed = before.map(isNumber) == true && (isNumber(t) || isFraction(core(t)))
            // The index of a root would be a power of what stands before it.
            var index = false
            if case .root(_, .some) = t, before != nil, before?.sign == nil { index = true }
            if times { out += " · " }
            if index || spaced || afterFunction || mixed || function && before != nil && before?.sign == nil { gap() }
            out += said
            if spaced || isOp && sign?.kind == .comma || big { gap() }
        }
        return out
    }

    private static func isFraction(_ t: MathsTerm) -> Bool { if case .frac = t { true } else { false } }
    private static func isNumber(_ t: MathsTerm) -> Bool { if case .num = t { true } else { false } }
    private static func isFence(_ t: MathsTerm) -> Bool { if case .fence = t { true } else { false } }
    private static func isFunction(_ t: MathsTerm) -> Bool {
        switch t {
        case .fn, .script(.fn, _, _, _): true
        default: false
        }
    }

    private static let marks = [
        "→": "\u{20D7}", "←": "\u{20D6}", "↔": "\u{20E1}", "‾": "\u{0304}", "ˇ": "\u{030C}", "˘": "\u{0306}", "´": "\u{0301}", "`": "\u{0300}",
        "˚": "\u{030A}", "^": "\u{0302}", "~": "\u{0303}", "˙": "\u{0307}", "¨": "\u{0308}",
    ]

    /// The mark on every letter: 0.27 with a line over 27 isn't 0.27.
    private static func marked(_ s: String, _ mark: String, _ wide: Bool, _ under: Bool) -> String {
        if mark == "⏜" { return "⌢" + s }
        guard let sign = under ? (mark == "_" ? "\u{0332}" : nil) : mark == "‾" && wide ? "\u{0305}" : marks[mark] else { return s }
        return s.unicodeScalars.map { String($0) + ($0.properties.isWhitespace || $0.properties.generalCategory == .nonspacingMark ? "" : sign) }.joined()
    }

    private static func isBrace(_ t: MathsTerm) -> Bool { if case .marked(_, let mark, _, _) = t { MathsMl.braces.contains(mark) } else { false } }

    /// What decides about brackets: a line through it, a box or a brace doesn't hold a sum together.
    private static func core(_ t: MathsTerm) -> MathsTerm {
        switch t {
        case .struck(let of), .boxed(let of): core(of)
        case .marked(let of, _, _, _) where isBrace(t): core(of)
        case .script(let base, _, _, _) where isBrace(base): .row([t])
        case .row(let terms) where terms.count == 1: core(terms[0])
        default: t
        }
    }

    /// m/s, which needs no brackets for its square.
    private static func isUnit(_ terms: [MathsTerm]) -> Bool {
        terms.allSatisfy { t in
            if case .id(_, upright: true, _) = t { return true }
            return t.sign.map { ["/", "⋅", "·"].contains($0.text) } ?? false
        }
    }

    /// In brackets unless it is one thing: (a + b)/2, and x/(2y), as x/2y could be half of xy. Above the line 2x is clear ([twoX]).
    private static func tight(_ whole: MathsTerm, twoX: Bool = false) -> String {
        let s = of(whole), t = core(whole)
        var one = true
        if case .row(let terms) = t {
            one = false
            if twoX, terms.count == 2, case .num = terms[0], case .id = terms[1] { one = true }
        } else if case .frac = t { one = false }
        return one || s.utf16.count <= 1 ? s : "(\(s))"
    }

    private static func script(_ base: MathsTerm, _ sub: MathsTerm?, _ sup: MathsTerm?, _ limits: Bool) -> String {
        let loose = switch core(base) {
        case .row(let terms): !isUnit(terms)
        case .frac, .root: true
        default: false
        }
        var out = of(base)
        if loose, out.utf16.count > 1 { out = "(\(out))" }
        // What stands on an arrow or a brace is a remark, no power: → [· 2].
        if limits, base.sign?.kind == .relation || isBrace(base) {
            let remark = [sup, sub].compactMap { $0.map(of) }.filter { !$0.allSatisfy(\.isWhitespace) }.joined(separator: "; ")
            return remark.isEmpty ? out : "\(out) [\(remark)]"
        }
        func put(_ part: MathsTerm?, _ small: [Unicode.Scalar: Unicode.Scalar], _ mark: String) -> String {
            guard let text = part.map(of) else { return "" }
            return raised(text.replacingOccurrences(of: " ", with: ""), small) ?? mark + (text.utf16.count == 1 ? text : "(\(text))")
        }
        return out + put(sub, down, "_") + put(sup, up, "^")
    }

    private static func raised(_ s: String, _ small: [Unicode.Scalar: Unicode.Scalar]) -> String? {
        var out = String.UnicodeScalarView()
        for c in s.unicodeScalars {
            guard let new = small[c] else { return nil }
            out.append(new)
        }
        return String(out)
    }

    private static func pairs(_ from: String, _ to: String) -> [Unicode.Scalar: Unicode.Scalar] { Dictionary(uniqueKeysWithValues: zip(from.unicodeScalars, to.unicodeScalars)) }

    private static let up = pairs("0123456789+−=()nix′TabckmtdR", "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾ⁿⁱˣ′ᵀᵃᵇᶜᵏᵐᵗᵈᴿ")
    private static let down = pairs("0123456789+−=()aeoxhklmnpstijruv,", "₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎ₐₑₒₓₕₖₗₘₙₚₛₜᵢⱼᵣᵤᵥ,")
}
