import Foundation

/// A formula, read from LaTeX; MathsMl and MathsText write it.
indirect enum MathsTerm: Equatable {
    case row([MathsTerm])
    case num(String, bold: Bool = false)
    /// A letter, set slanted as a variable unless [upright].
    case id(String, upright: Bool = false, bold: Bool = false)
    /// A function's name: sin, log.
    case fn(String)
    case op(MathsSign)
    case words(String)
    /// In em.
    case space(Double)
    /// [big]: full-sized in a line of text too.
    case frac(MathsTerm, MathsTerm, line: Bool = true, big: Bool = false)
    case root(MathsTerm, index: MathsTerm? = nil)
    /// [limits]: over and under the base, not beside it.
    case script(MathsTerm, sub: MathsTerm?, sup: MathsTerm?, limits: Bool)
    /// A [mark] over or under something; a [wide] one covers all of it.
    case marked(MathsTerm, mark: String, wide: Bool, under: Bool = false)
    /// Brackets as high as what is in them; an empty one isn't there.
    case fence(String, MathsTerm, String)
    case grid(MathsGrid)
    /// Leaves its space free.
    case blank(MathsTerm)
    case struck(MathsTerm)
    case boxed(MathsTerm)

    static let nothing = MathsTerm.row([])

    static func sign(_ text: String, _ kind: MathsSign.Kind = .plain, high: Double = 0) -> MathsTerm { .op(MathsSign(text: text, kind: kind, high: high)) }

    /// The terms of a row, or the one there is.
    var terms: [MathsTerm] { if case .row(let all) = self { all } else { [self] } }
    var sign: MathsSign? { if case .op(let s) = self { s } else { nil } }

    /// One term by itself, any other number as a row.
    static func of(_ terms: [MathsTerm]) -> MathsTerm { terms.count == 1 ? terms[0] : .row(terms) }
}

struct MathsSign: Equatable {
    /// What an operator is decides the space around it, and where a long formula may break.
    enum Kind { case plain, binary, relation, open, close, comma, big }

    var text: String
    var kind = Kind.plain
    /// How high \big and its like make a bracket, in em.
    var high = 0.0
}

struct MathsGrid: Equatable {
    /// Equations below each other have their own spaces: align a wide one before every further equation, system none, array is eqnarray.
    enum Kind { case plain, align, system, array }

    var rows: [[MathsTerm]]
    /// l, c or r for each column, with | for a line before it or after the last one.
    var align: String
    /// The rows with a line above, the number of rows for one at the end.
    var lines: Set<Int> = []
    var kind = Kind.plain
}

/**
 Reads the part of LaTeX that school and university mathematics needs. It never fails: a command it
 doesn't know stands there as its name, a bracket that is missing is thought of.
 */
struct MathsLatex {
    private let s: [Unicode.Scalar]
    private var i = 0
    private var depth = 0

    private init(_ text: String) { s = Array(text.unicodeScalars) }

    static func read(_ latex: String) -> MathsTerm {
        var reader = MathsLatex(repaired(latex).trimmingCharacters(in: .whitespacesAndNewlines))
        let (rows, _) = reader.rows { _ in false }
        return rows.count == 1 && rows[0].count == 1 ? rows[0][0] : .grid(MathsGrid(rows: rows, align: "rl", kind: .align))
    }

    /**
     In JSON "\frac" is a form feed and "rac" unless the backslash was doubled; the same goes for
     \beta, \theta, \right and \neq. \nu, \ni and \ne stay lost: a new line that starts with the
     variable u, i or e is more common.
     */
    static func repaired(_ s: String) -> String {
        s.replacingOccurrences(of: "\u{0C}", with: "\\f").replacingOccurrences(of: "\u{08}", with: "\\b")
            .replacingOccurrences(of: "\t(?=[a-zA-Z])", with: "\\\\t", options: .regularExpression)
            .replacingOccurrences(of: "\r(?=[a-zA-Z])", with: "\\\\r", options: .regularExpression)
            .replacingOccurrences(of: "\n(?=(eq|abla|ot|otin|eg|mid|leq|geq|parallel|subseteq|exists)(?![a-zA-Z]))", with: "\\\\n", options: .regularExpression)
    }

    private static let deep = 40

    // MARK: - Where it stands

    private var atEnd: Bool { i >= s.count }

    private func char(_ at: Int) -> Unicode.Scalar? { at < s.count ? s[at] : nil }

    private func peek(_ text: String) -> Bool {
        var at = i
        for c in text.unicodeScalars {
            guard at < s.count, s[at] == c else { return false }
            at += 1
        }
        return true
    }

    private mutating func blanks() { while i < s.count, s[i].properties.isWhitespace { i += 1 } }

    private func string(_ from: Int, _ to: Int) -> String {
        var out = String.UnicodeScalarView()
        if from < to { out.append(contentsOf: s[from..<to]) }
        return String(out)
    }

    /// The command here, without its backslash, not yet taken: letters, or one other character.
    private var command: String? {
        guard i < s.count, s[i] == "\\" else { return nil }
        var to = i + 1
        while to < s.count, s[to].isLatin { to += 1 }
        return string(i + 1, to > i + 1 ? to : min(i + 2, s.count))
    }

    private mutating func take(_ name: String) {
        i += 1 + name.unicodeScalars.count
        if name.unicodeScalars.first?.isLatin == true { blanks() }
        i = min(i, s.count)
    }

    // MARK: - Rows and groups

    private typealias End = (MathsLatex) -> Bool

    /// Rows of cells up to [end], for tables and for what has line breaks of its own; and the rows with a line above.
    private mutating func rows(_ end: End) -> ([[MathsTerm]], Set<Int>) {
        var rows: [[MathsTerm]] = [[]], lines: Set<Int> = []
        while true {
            blanks()
            while let rule = command, Self.rules.contains(rule) {
                take(rule)
                if rule == "cline" { _ = words() }
                blanks()
                lines.insert(rows.count - 1)
            }
            rows[rows.count - 1].append(row { r in r.peek("&") || r.command.map { Self.breaks.contains($0) || Self.rules.contains($0) } == true || end(r) })
            if atEnd || end(self) { break }
            if peek("&") {
                i += 1
            } else if let c = command, !Self.rules.contains(c) {
                take(c)
                // A distance to the next row: \\[4pt]
                option()
                rows.append([])
            }
        }
        // The last row often ends with a break too.
        if rows.count > 1, rows[rows.count - 1].allSatisfy({ $0 == .nothing }) { rows.removeLast() }
        return (rows, lines)
    }

    private mutating func row(_ end: End) -> MathsTerm {
        var out: [MathsTerm] = []
        depth += 1
        while true {
            blanks()
            if atEnd || end(self) { break }
            let from = i
            if depth > Self.deep {
                out.append(.id(String(s[i])))
                i += 1
            } else if let term = term(&out) { out.append(term) }
            if i == from { i += 1 }
        }
        depth -= 1
        return .of(out)
    }

    /// Passes over a distance or a place in square brackets.
    private mutating func option() {
        guard peek("[") else { return }
        if let end = s[i..<min(i + 9, s.count)].firstIndex(of: "]") { i = end + 1 }
    }

    /// What a command works on: a group in braces, or the next sign.
    private mutating func argument() -> MathsTerm {
        blanks()
        guard let c = char(i) else { return .nothing }
        if c == "{" { return group() }
        if c == "}" || depth > Self.deep { return .nothing }
        if c.isDigit {
            i += 1
            return .num(String(c))
        }
        depth += 1
        defer { depth -= 1 }
        return atom() ?? .nothing
    }

    private mutating func group() -> MathsTerm {
        i += 1
        return upTo("}")
    }

    private mutating func upTo(_ end: String) -> MathsTerm {
        let inside = row { $0.peek(end) }
        if peek(end) { i += 1 }
        return inside
    }

    /// What stands in square brackets after a command, if there are any.
    private mutating func inBrackets() -> MathsTerm? {
        blanks()
        guard peek("[") else { return nil }
        i += 1
        return upTo("]")
    }

    // MARK: - Words

    /// The words of a group, with the formulas in them: \text{if $x \ge 0$}.
    private mutating func text() -> MathsTerm {
        let terms = Self.parts(raw()).enumerated().map { n, part in n % 2 == 1 ? Self.read(part) : .words(Self.said(part)) }.filter { $0 != .nothing && $0 != .words("") }
        return terms.isEmpty ? .words("") : .of(terms)
    }

    /// Cut where a formula within words starts or ends: at $, \( and \).
    private static func parts(_ text: String) -> [String] {
        let s = Array(text.unicodeScalars)
        var out = [String.UnicodeScalarView()], i = 0
        while i < s.count {
            if s[i] == "$", i == 0 || s[i - 1] != "\\" {
                out.append(.init())
            } else if s[i] == "\\", i + 1 < s.count, s[i + 1] == "(" || s[i + 1] == ")" {
                out.append(.init())
                i += 1
            } else { out[out.count - 1].append(s[i]) }
            i += 1
        }
        return out.map { String($0) }
    }

    /// The plain text of a group.
    private mutating func words() -> String { Self.said(raw()) }

    /// A group as it was written.
    private mutating func raw() -> String {
        blanks()
        guard peek("{") else {
            guard let c = char(i) else { return "" }
            i += 1
            return String(c)
        }
        var open = 0
        let from = i + 1
        reading: while i < s.count {
            switch s[i] {
            case "\\": i += 1
            case "{": open += 1
            case "}":
                open -= 1
                if open == 0 { break reading }
            default: break
            }
            i += 1
        }
        let text = string(min(from, s.count), min(i, s.count))
        i = min(i + 1, s.count)
        return text
    }

    /// In one go, so that \$ stays and a bare $ goes.
    private static func said(_ text: String) -> String {
        let s = Array(text.unicodeScalars)
        var out = "", i = 0
        while i < s.count {
            let c = s[i]
            i += 1
            if c == "~" { out += " " } else if c == "\\", i < s.count, ",;: ".unicodeScalars.contains(s[i]) {
                out += " "
                i += 1
            } else if c == "\\", i < s.count, "%$#&_{}".unicodeScalars.contains(s[i]) {
                out.unicodeScalars.append(s[i])
                i += 1
            } else if c == "\\", i < s.count, s[i].isLatin {
                var name = ""
                while i < s.count, s[i].isLatin { name.unicodeScalars.append(s[i]); i += 1 }
                let space = i < s.count && s[i] == " "
                if space { i += 1 }
                out += letters[name] ?? (binaries[name] ?? relations[name]).map { space ? $0 + " " : $0 } ?? ""
            } else if !"{}$".unicodeScalars.contains(c) { out.unicodeScalars.append(c) }
        }
        return out
    }

    // MARK: - Terms

    /// One term with what stands above and below its line.
    private mutating func term(_ before: inout [MathsTerm]) -> MathsTerm? {
        var base = MathsTerm.nothing
        if !(peek("^") || peek("_") || peek("'")) {
            guard let atom = atom() else { return nil }
            base = atom
        }
        var sub: MathsTerm?, sup: MathsTerm?
        var limits = switch base {
        case .op(let sign): sign.kind == .big && !Self.integrals.contains(sign.text)
        case .fn(let name): Self.withLimits.contains(name)
        case .marked(_, let mark, let wide, _): wide && MathsMl.braces.contains(mark)
        default: false
        }
        while true {
            blanks()
            let free = sup.map(Self.isPrimes) ?? true
            if command == "limits" || command == "nolimits" {
                limits = command == "limits"
                take(command!)
            } else if peek("^"), free {
                i += 1
                sup = Self.joined(sup, argument())
            } else if peek("_"), sub == nil {
                i += 1
                sub = argument()
            } else if peek("'"), free {
                i += 1
                sup = Self.joined(sup, .sign("′"))
            } else { break }
        }
        if sub == nil && sup == nil { return base }
        // 90^\circ is ninety degrees, not ninety to the power of a ring.
        if sub == nil, sup == .sign("∘", .binary) || sup == .id("°", upright: true) {
            if base != .nothing { before.append(base) }
            return .id("°", upright: true)
        }
        return .script(base, sub: sub, sup: sup, limits: limits)
    }

    private static func isPrimes(_ t: MathsTerm) -> Bool { t != .nothing && t.terms.allSatisfy { $0 == .sign("′") } }

    private static func joined(_ a: MathsTerm?, _ b: MathsTerm) -> MathsTerm { a.map { .row($0.terms + [b]) } ?? b }

    private mutating func atom() -> MathsTerm? {
        let c = s[i]
        if c == "{" {
            // Braces make a sign an ordinary one, without space around it: 0{,}5.
            let inside = group()
            guard case .op(var sign) = inside, sign.kind != .big else { return inside }
            sign.kind = .plain
            return .op(sign)
        }
        if c == "\\" {
            let name = command ?? ""
            take(name)
            return run(name)
        }
        if c.isDigit || c == "." && char(i + 1)?.isDigit == true { return number() }
        if c.isLetter, !c.isLatin, !(0x370...0x3FF).contains(c.value), c.value <= 0xFFFF {
            let from = i
            while let n = char(i), n.isLetter && !n.isLatin || n.properties.generalCategory == .nonspacingMark { i += 1 }
            return .words(string(from, i))
        }
        i += 1
        if c.isLatin { return .id(String(c)) }
        if c == "}" || c == "&" || c == "$" { return nil }
        if c == "~" { return .space(0.25) }
        if c.value > 0xFFFF { return .id(String(c), upright: true) }
        return c.isLetter ? .id(String(c)) : Self.sign(String(c))
    }

    /// Digits with their point, and what LaTeX needs braces for: 3{,}5 and 12{.}000.
    private mutating func number() -> MathsTerm {
        var out = ""
        while let c = char(i) {
            if c.isDigit || c == "." && char(i + 1)?.isDigit == true {
                out.unicodeScalars.append(c)
                i += 1
            } else if c == "{", let mark = char(i + 1), mark == "," || mark == ".", char(i + 2) == "}", char(i + 3)?.isDigit == true {
                out.unicodeScalars.append(mark)
                i += 3
            } else { break }
        }
        return .num(out)
    }

    private static func sign(_ c: String) -> MathsTerm {
        switch c {
        case "-": .sign("−", .binary)
        case "*": .sign("∗", .binary)
        case "+", "±", "∓", "·", "×", "÷", "∘", "∩", "∪", "∧", "∨", "−", "⋅": .sign(c, .binary)
        case "=", "<", ">", ":", "≤", "≥", "≠", "≈", "≡", "∼", "≅", "∈", "∉", "→", "⇒", "⇔", "⟹", "⟺", "⊂", "⊆", "∥", "⊥", "∣", "∝": .sign(c, .relation)
        case "(", "[": .sign(c, .open)
        case ")", "]", "!": .sign(c, .close)
        case ",", ";": .sign(c, .comma)
        case "∑", "∏", "∫": .sign(c, .big)
        case "%", "°", "∞", "€", "£", "∅": .id(c, upright: true)
        default: .sign(c)
        }
    }

    // MARK: - Commands

    private mutating func run(_ name: String) -> MathsTerm? {
        if let letter = Self.letters[name] {
            let c = letter.unicodeScalars.first!
            return .id(letter, upright: !(0x3B1...0x3C9).contains(c.value) && !"ϵϑϕϖϱı".unicodeScalars.contains(c))
        }
        if let sign = Self.binaries[name] { return .sign(sign, .binary) }
        if let sign = Self.relations[name] { return .sign(sign, .relation) }
        if let sign = Self.bigs[name] { return .sign(sign, .big) }
        if let sign = Self.brackets[name] { return .sign(sign, name.hasPrefix("r") || name == "}" ? .close : name.hasPrefix("l") || name == "{" ? .open : .plain) }
        if let em = Self.spaces[name] { return em == 0 ? nil : .space(em) }
        if let accent = Self.accents[name] {
            let of = argument()
            let many = if case .row = of { true } else { false }
            return .marked(of, mark: accent.mark, wide: accent.wide || many, under: name.hasPrefix("under"))
        }
        if Self.functions.contains(name) { return .fn(name) }
        if let high = Self.heights[name] ?? Self.heights[String(name.dropLast())], let last = name.last, "lrmgG".contains(last) {
            let mark = bracket()
            let kind: MathsSign.Kind = switch last {
            case "l": .open
            case "r": .close
            case "m": .relation
            default: mark.first.flatMap { Self.sign(String($0)).sign?.kind } ?? .plain
            }
            return .sign(mark, kind, high: high)
        }
        switch name {
        case "frac", "tfrac", "dfrac", "cfrac":
            let top = argument()
            return .frac(top, argument(), big: name.hasPrefix("d") || name.hasPrefix("c"))
        case "binom", "dbinom", "tbinom":
            let top = argument()
            return .fence("(", .frac(top, argument(), line: false, big: name.hasPrefix("d")), ")")
        case "sqrt":
            let index = inBrackets()
            return .root(argument(), index: index)
        case "left":
            let open = bracket()
            let inside = row { $0.command == "right" }
            if command == "right" { take("right") }
            return .fence(open, inside, bracket())
        case "right":
            _ = bracket()
            return nil
        case "middle": return .sign(bracket(), .relation)
        case "text", "textrm", "textbf", "textit", "textsf", "texttt", "textnormal", "mbox", "hbox", "emph": return text()
        case "mathrm", "mathsf", "mathtt": return argument().upright
        case "operatorname":
            if peek("*") { i += 1 }
            return .fn(words())
        case "mathbb": return .id(words().unicodeScalars.map(Self.doubled).joined(), upright: true)
        case "mathbf", "boldsymbol", "bm", "pmb": return argument().bold
        case "mathcal", "mathscr", "mathfrak", "mathit", "mathop", "mathbin", "mathrel", "mathord", "displaylines": return argument()
        case "phantom", "hphantom": return .blank(argument())
        case "smash":
            option()
            return argument()
        // The number of an equation, which the text refers to.
        case "tag":
            let bare = peek("*")
            if bare { i += 1 }
            let number = text()
            return .row([.space(2)] + (bare ? [number] : [.words("("), number, .words(")")]))
        case "vphantom", "cline", "label", "vspace", "hspace", "require":
            if peek("*") { i += 1 }
            _ = words()
            return name == "hspace" ? .space(1) : nil
        case "color", "textcolor":
            _ = words()
            return name == "textcolor" ? argument() : nil
        case "cancel", "bcancel", "xcancel", "sout": return .struck(argument())
        case "boxed": return .boxed(argument())
        case "fbox": return .boxed(text())
        case "overset", "stackrel":
            let over = argument(), of = argument()
            return over.sign?.text == "⌢" ? .marked(of, mark: "⏜", wide: true) : .script(of, sub: nil, sup: over, limits: true)
        case "underset":
            let under = argument()
            return .script(argument(), sub: under, sup: nil, limits: true)
        case "xrightarrow", "xleftarrow":
            let under = inBrackets()
            return .script(.sign(name == "xrightarrow" ? "→" : "←", .relation), sub: under, sup: argument(), limits: true)
        case "substack":
            guard peek("{") else { return nil }
            i += 1
            let (rows, _) = self.rows { $0.peek("}") }
            if peek("}") { i += 1 }
            return .grid(MathsGrid(rows: rows, align: "c"))
        case "pmod": return .row([.space(0.5), .sign("(", .open), .fn("mod"), .space(0.2), argument(), .sign(")", .close)])
        case "not":
            let of = argument()
            switch of {
            case .op(var sign):
                sign.text = Self.nots[sign.text] ?? sign.text + MathsMl.slash
                return .op(sign)
            case .id(let text, let upright, let bold) where Self.nots[text] != nil: return .id(Self.nots[text]!, upright: upright, bold: bold)
            default: return .struck(of)
            }
        case "begin": return table(words())
        case "end":
            _ = words()
            return nil
        case "%", "$", "#", "&", "_": return .id(name, upright: true)
        case "|": return .sign("‖")
        default: return Self.breaks.contains(name) || name.allSatisfy(\.isWhitespace) ? nil : .fn(name)
        }
    }

    /// The bracket after \left, \right and \big; empty for a dot.
    private mutating func bracket() -> String {
        blanks()
        if let name = command {
            take(name)
            return Self.brackets[name] ?? (name == "|" ? "‖" : "")
        }
        guard let c = char(i) else { return "" }
        i += 1
        return c == "." ? "" : String(c)
    }

    private mutating func table(_ name: String) -> MathsTerm {
        let kind = name.hasSuffix("*") ? String(name.dropLast()) : name
        var align = switch kind {
        case "cases", "rcases", "dcases": "l"
        case "aligned", "align", "split", "flalign", "alignedat", "alignat": "rl"
        case "eqnarray": "rcl"
        default: "c"
        }
        // Where the table stands in its line, as in \begin{array}[t]{cc}
        if ["[t]", "[b]", "[c]", "[l]", "[r]"].contains(where: { peek($0) }) { option() }
        if kind == "array" || kind == "tabular" {
            let columns = words().filter { "lcr|".contains($0) }
            if !columns.isEmpty { align = columns }
        }
        if kind == "alignedat" || kind == "alignat" { _ = words() }
        let (rows, lines) = self.rows { $0.command == "end" }
        if command == "end" {
            take("end")
            _ = words()
        }
        let fence = Self.fences[kind]
        let how: MathsGrid.Kind = switch kind {
        case "aligned", "align", "split", "flalign": .align
        case "alignedat", "alignat": .system
        case "eqnarray": .array
        default: .plain
        }
        let grid = rows.count == 1 && rows[0].count == 1 && fence == nil ? rows[0][0] : MathsTerm.grid(MathsGrid(rows: rows, align: align, lines: lines, kind: how))
        return fence.map { .fence($0.0, grid, $0.1) } ?? grid
    }
}

private extension MathsTerm {
    /// Letters that belong together become one word: "cm", "kg".
    var upright: MathsTerm {
        switch self {
        case .id(let text, _, let bold): return .id(text, upright: true, bold: bold)
        case .row(let terms):
            var out: [MathsTerm] = []
            for t in terms {
                if case .id(let text, _, _) = t, case .id(let last, _, _)? = out.last { out[out.count - 1] = .id(last + text, upright: true) } else { out.append(t.upright) }
            }
            return .of(out)
        case .script(let base, let sub, let sup, let limits): return .script(base.upright, sub: sub?.upright, sup: sup?.upright, limits: limits)
        case .frac(let top, let bottom, let line, let big): return .frac(top.upright, bottom.upright, line: line, big: big)
        default: return self
        }
    }

    /// Latin letters stand upright then, as in a book.
    var bold: MathsTerm {
        switch self {
        case .row(let terms): .row(terms.map(\.bold))
        case .id(let text, let upright, _): .id(text, upright: upright || text.unicodeScalars.allSatisfy(\.isLatin), bold: true)
        case .num(let text, _): .num(text, bold: true)
        case .script(let base, let sub, let sup, let limits): .script(base.bold, sub: sub?.bold, sup: sup?.bold, limits: limits)
        case .frac(let top, let bottom, let line, let big): .frac(top.bold, bottom.bold, line: line, big: big)
        default: self
        }
    }
}

extension Unicode.Scalar {
    /// a to z and A to Z.
    fileprivate var isLatin: Bool { ("a"..."z").contains(self) || ("A"..."Z").contains(self) }
    fileprivate var isDigit: Bool { properties.generalCategory == .decimalNumber }
    fileprivate var isLetter: Bool {
        switch properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: true
        default: false
        }
    }
}

// MARK: - What the commands mean

private extension MathsLatex {
    static let integrals: Set<String> = ["∫", "∬", "∭", "∮", "∯"]
    static let rules: Set<String> = ["hline", "cline", "toprule", "midrule", "bottomrule"]
    /// What ends a row.
    static let breaks: Set<String> = ["\\", "cr", "newline"]

    static func doubled(_ c: Unicode.Scalar) -> String {
        let own: [Unicode.Scalar: String] = ["C": "ℂ", "H": "ℍ", "N": "ℕ", "P": "ℙ", "Q": "ℚ", "R": "ℝ", "Z": "ℤ"]
        if let sign = own[c] { return sign }
        return ("A"..."Z").contains(c) ? String(Unicode.Scalar(0x1D538 + c.value - 0x41)!) : String(c)
    }

    /// Names and signs by turns.
    static func signs(_ text: String) -> [String: String] {
        let words = text.split(whereSeparator: \.isWhitespace).map(String.init)
        return Dictionary(stride(from: 0, to: words.count - 1, by: 2).map { (words[$0], words[$0 + 1]) }, uniquingKeysWith: { $1 })
    }

    static let letters = signs("""
    alpha α beta β gamma γ delta δ epsilon ϵ varepsilon ε zeta ζ eta η theta θ vartheta ϑ iota ι kappa κ lambda λ mu μ nu ν xi ξ pi π varpi ϖ
    rho ρ varrho ϱ sigma σ varsigma ς tau τ upsilon υ phi ϕ varphi φ chi χ psi ψ omega ω Gamma Γ Delta Δ Theta Θ Lambda Λ Xi Ξ Pi Π Sigma Σ
    Upsilon Υ Phi Φ Psi Ψ Omega Ω infty ∞ partial ∂ nabla ∇ hbar ℏ ell ℓ Re ℜ Im ℑ aleph ℵ emptyset ∅ varnothing ∅ forall ∀ exists ∃ nexists ∄
    degree ° angle ∠ measuredangle ∡ triangle △ square □ Box □ blacksquare ■ qed ■ checkmark ✓ dots … ldots … dotsc … dotso … hdots … cdots ⋯ dotsb ⋯ dotsm ⋯ dotsi ⋯ vdots ⋮ ddots ⋱
    neg ¬ lnot ¬ top ⊤ bot ⊥ prime ′ euro € pounds £ imath ı bigcirc ○ star ⋆ bullet • sphericalangle ∢ blacktriangle ▲ triangledown ▽ bigtriangleup △ diamond ⋄
    lozenge ◊ Diamond ◊ bigstar ★ complement ∁ cent ¢ yen ¥ textdegree ° permil ‰ perthousand ‰ N ℕ Z ℤ Q ℚ R ℝ
    """)

    static let binaries = signs("""
    pm ± mp ∓ cdot ⋅ times × div ÷ ast ∗ circ ∘ cap ∩ cup ∪ setminus ∖ backslash ∖ wedge ∧ land ∧ vee ∨ lor ∨ oplus ⊕ ominus ⊖ otimes ⊗ odot ⊙ bmod mod
    smallsetminus ∖ uplus ⊎ sqcap ⊓ sqcup ⊔ centerdot ⋅ dagger †
    """)

    static let relations = signs("""
    le ≤ leq ≤ leqslant ≤ ge ≥ geq ≥ geqslant ≥ ne ≠ neq ≠ approx ≈ equiv ≡ sim ∼ simeq ≃ cong ≅ propto ∝ ll ≪ gg ≫ lt < gt > colon : in ∈ notin ∉ ni ∋
    subset ⊂ subseteq ⊆ supset ⊃ supseteq ⊇ nsubseteq ⊈ to → rightarrow → leftarrow ← gets ← leftrightarrow ↔ mapsto ↦ longrightarrow ⟶ longmapsto ↦
    Rightarrow ⇒ implies ⟹ Longrightarrow ⟹ Leftarrow ⇐ impliedby ⇐ Leftrightarrow ⇔ iff ⟺ Longleftrightarrow ⟺ uparrow ↑ downarrow ↓ rightleftharpoons ⇌
    parallel ∥ nparallel ∦ perp ⊥ mid ∣ nmid ∤ vdash ⊢ models ⊨ therefore ∴ because ∵ doteq ≐ triangleq ≜ coloneqq ≔ prec ≺ succ ≻ nearrow ↗ searrow ↘ swarrow ↙ nwarrow ↖
    updownarrow ↕ Uparrow ⇑ Downarrow ⇓ longleftrightarrow ⟷ longleftarrow ⟵ Longleftarrow ⟸ hookrightarrow ↪ rightharpoonup ⇀ leftharpoonup ↼ frown ⌢ smile ⌣
    subsetneq ⊊ supsetneq ⊋ nsupseteq ⊉ leqq ≦ geqq ≧ lesssim ≲ gtrsim ≳ ncong ≇ nless ≮ ngtr ≯ nleq ≰ ngeq ≱ vDash ⊨ asymp ≍ risingdotseq ≓ fallingdotseq ≒
    """)

    static let bigs = signs("sum ∑ prod ∏ coprod ∐ int ∫ iint ∬ iiint ∭ oint ∮ bigcup ⋃ bigcap ⋂ bigvee ⋁ bigwedge ⋀ bigoplus ⨁ bigotimes ⨂ bigodot ⨀ oiint ∯")
    static let brackets = signs("{ { } } lbrace { rbrace } langle ⟨ rangle ⟩ lfloor ⌊ rfloor ⌋ lceil ⌈ rceil ⌉ lvert | rvert | vert | lVert ‖ rVert ‖ Vert ‖ lbrack [ rbrack ] lparen ( rparen )")
    static let nots = signs("= ≠ ∈ ∉ ∋ ∌ ∣ ∤ ∥ ∦ < ≮ > ≯ ≤ ≰ ≥ ≱ ⊂ ⊄ ⊃ ⊅ ⊆ ⊈ ⊇ ⊉ ≡ ≢ ≅ ≇ ∃ ∄")

    /// In em: a letter's bracket is about 0.9 high.
    static let heights = ["big": 1.2, "Big": 1.6, "bigg": 2.0, "Bigg": 2.5]

    /// Zero: only for LaTeX, nothing to see.
    static let spaces: [String: Double] = [
        ",": 0.17, ":": 0.22, ">": 0.22, ";": 0.28, " ": 0.25, "quad": 1, "qquad": 2, "enspace": 0.5, "thinspace": 0.17,
        "!": 0, "displaystyle": 0, "textstyle": 0, "scriptstyle": 0, "limits": 0, "nolimits": 0, "nonumber": 0, "notag": 0,
        "hline": 0, "bf": 0, "it": 0, "rm": 0, "small": 0, "large": 0, "strut": 0, "mathstrut": 0, "nobreak": 0, "allowbreak": 0, "hfill": 1,
    ]

    /// The mark, and whether it covers all of what is under it.
    static let accents: [String: (mark: String, wide: Bool)] = [
        "vec": ("→", false), "bar": ("‾", false), "hat": ("^", false), "tilde": ("~", false), "dot": ("˙", false), "ddot": ("¨", false),
        "check": ("ˇ", false), "breve": ("˘", false), "acute": ("´", false), "grave": ("`", false), "mathring": ("˚", false),
        "overline": ("‾", true), "underline": ("_", true), "overrightarrow": ("→", true), "overleftarrow": ("←", true), "widehat": ("^", true), "widetilde": ("~", true),
        "overbrace": ("⏞", true), "underbrace": ("⏟", true), "overleftrightarrow": ("↔", true), "underrightarrow": ("→", true), "underleftarrow": ("←", true),
        "overparen": ("⏜", true), "wideparen": ("⏜", true), "overarc": ("⏜", true), "underparen": ("⏝", true),
    ]

    static let functions = Set("""
    sin cos tan cot sec csc arcsin arccos arctan sinh cosh tanh coth log ln lg exp lim limsup liminf max min sup inf det gcd lcm ggT kgV deg dim ker arg mod Pr \
    tg ctg arctg sh ch th
    """.split(separator: " ").map(String.init))
    static let withLimits: Set<String> = ["lim", "limsup", "liminf", "max", "min", "sup", "inf", "det", "gcd"]

    static let fences: [String: (String, String)] = [
        "pmatrix": ("(", ")"), "bmatrix": ("[", "]"), "Bmatrix": ("{", "}"), "vmatrix": ("|", "|"), "Vmatrix": ("‖", "‖"),
        "cases": ("{", ""), "dcases": ("{", ""), "rcases": ("", "}"),
    ]
}
