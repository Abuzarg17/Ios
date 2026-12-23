import Foundation

/**
 Word equations (Office Math, m:oMath) as MathML, which WebKit draws: fractions, scripts, roots,
 brackets, big operators, accents, matrices and equation arrays. Anything else keeps its text.
 */
enum OmmlMath {

    static func inline(_ e: XmlElement) -> String { "<math>" + row(e) + "</math>" }

    static func block(_ e: XmlElement) -> String {
        e.kids("oMath").map { "<math display=\"block\">" + row($0) + "</math>" }.joined(separator: "<br>")
    }

    private static func row(_ e: XmlElement?) -> String {
        guard let e else { return "<mrow></mrow>" }
        var inner = ""
        for k in e.kids { inner += node(k) }
        return "<mrow>\(inner)</mrow>"
    }

    private static func arg(_ e: XmlElement, _ name: String) -> String { row(e.kid(name)) }

    private static func chr(_ e: XmlElement, _ prop: String, _ name: String, _ fallback: String) -> String {
        guard let p = e.kid(prop)?.kid(name) else { return fallback }
        return p.attr("val") ?? ""
    }

    private static func on(_ v: String?) -> Bool { v == "1" || v == "on" || v == "true" }

    private static func node(_ e: XmlElement) -> String {
        switch e.name {
        case "r":
            return run(e)
        case "f":
            let type = e.kid("fPr")?.kid("type")?.attr("val")
            if type == "lin" { return arg(e, "num") + "<mo>/</mo>" + arg(e, "den") }
            let bar = type == "noBar" ? " linethickness=\"0\"" : ""
            return "<mfrac\(bar)>" + arg(e, "num") + arg(e, "den") + "</mfrac>"
        case "sSup":
            return "<msup>" + arg(e, "e") + arg(e, "sup") + "</msup>"
        case "sSub":
            return "<msub>" + arg(e, "e") + arg(e, "sub") + "</msub>"
        case "sSubSup":
            return "<msubsup>" + arg(e, "e") + arg(e, "sub") + arg(e, "sup") + "</msubsup>"
        case "sPre":
            return "<mmultiscripts>" + arg(e, "e") + "<mprescripts/>" + arg(e, "sub") + arg(e, "sup") + "</mmultiscripts>"
        case "rad":
            let hide = on(e.kid("radPr")?.kid("degHide")?.attr("val"))
            if let deg = e.kid("deg"), !hide, !deg.kids.isEmpty {
                return "<mroot>" + arg(e, "e") + row(deg) + "</mroot>"
            }
            return "<msqrt>" + arg(e, "e") + "</msqrt>"
        case "d":
            let beg = chr(e, "dPr", "begChr", "(")
            let end = chr(e, "dPr", "endChr", ")")
            let sep = chr(e, "dPr", "sepChr", "|")
            let parts = e.kids("e").map { row($0) }.joined(separator: "<mo>\(esc(sep))</mo>")
            return "<mrow><mo fence=\"true\">\(esc(beg))</mo>\(parts)<mo fence=\"true\">\(esc(end))</mo></mrow>"
        case "nary":
            let op = chr(e, "naryPr", "chr", "∫")
            let limLoc = e.kid("naryPr")?.kid("limLoc")?.attr("val")
            let sub = e.kid("sub")
            let sup = e.kid("sup")
            let subHide = on(e.kid("naryPr")?.kid("subHide")?.attr("val"))
            let supHide = on(e.kid("naryPr")?.kid("supHide")?.attr("val"))
            let base = "<mo largeop=\"true\">\(esc(op))</mo>"
            let under = limLoc == "undOvr" || (limLoc == nil && op != "∫" && op != "∬" && op != "∭" && op != "∮")
            let withLimits: String
            if subHide && supHide {
                withLimits = base
            } else if supHide {
                withLimits = (under ? "<munder>" : "<msub>") + base + row(sub) + (under ? "</munder>" : "</msub>")
            } else if subHide {
                withLimits = (under ? "<mover>" : "<msup>") + base + row(sup) + (under ? "</mover>" : "</msup>")
            } else {
                withLimits = (under ? "<munderover>" : "<msubsup>") + base + row(sub) + row(sup) + (under ? "</munderover>" : "</msubsup>")
            }
            return "<mrow>\(withLimits)\(arg(e, "e"))</mrow>"
        case "func":
            return "<mrow>" + arg(e, "fName") + "<mo>&#x2061;</mo>" + arg(e, "e") + "</mrow>"
        case "acc":
            return "<mover accent=\"true\">" + arg(e, "e") + "<mo>\(esc(chr(e, "accPr", "chr", "\u{0302}")))</mo></mover>"
        case "bar":
            if e.kid("barPr")?.kid("pos")?.attr("val") == "bot" { return "<munder>" + arg(e, "e") + "<mo>_</mo></munder>" }
            return "<mover>" + arg(e, "e") + "<mo>¯</mo></mover>"
        case "groupChr":
            let c = chr(e, "groupChrPr", "chr", "⏟")
            if e.kid("groupChrPr")?.kid("pos")?.attr("val") == "top" { return "<mover>" + arg(e, "e") + "<mo>\(esc(c))</mo></mover>" }
            return "<munder>" + arg(e, "e") + "<mo>\(esc(c))</mo></munder>"
        case "limLow":
            return "<munder>" + arg(e, "e") + arg(e, "lim") + "</munder>"
        case "limUpp":
            return "<mover>" + arg(e, "e") + arg(e, "lim") + "</mover>"
        case "eqArr":
            return "<mtable>" + e.kids("e").map { "<mtr><mtd>" + row($0) + "</mtd></mtr>" }.joined() + "</mtable>"
        case "m":
            let rows = e.kids("mr").map { r in "<mtr>" + r.kids("e").map { "<mtd>" + row($0) + "</mtd>" }.joined() + "</mtr>" }.joined()
            return "<mrow><mo>(</mo><mtable>" + rows + "</mtable><mo>)</mo></mrow>"
        case "box", "borderBox", "phant":
            return arg(e, "e")
        case "e", "num", "den", "sub", "sup", "deg", "fName", "lim", "oMath":
            return row(e)
        default:
            if e.name.hasSuffix("Pr") { return "" }
            return e.kids.map { node($0) }.joined()
        }
    }

    /// A run's text as identifiers, numbers and operators.
    private static func run(_ r: XmlElement) -> String {
        let text = Array(r.kids("t").map { $0.text }.joined())
        let plain = r.kid("rPr")?.kid("sty")?.attr("val") == "p"
        var b = ""
        var i = 0
        while i < text.count {
            let c = text[i]
            if isDigit(c) || (c == "." && i + 1 < text.count && isDigit(text[i + 1])) {
                let start = i
                while i < text.count && (isDigit(text[i]) || text[i] == ".") { i += 1 }
                b += "<mn>" + esc(String(text[start..<i])) + "</mn>"
                continue
            }
            if c.isLetter {
                if plain {
                    let start = i
                    while i < text.count && text[i].isLetter { i += 1 }
                    b += "<mi mathvariant=\"normal\">" + esc(String(text[start..<i])) + "</mi>"
                    continue
                }
                b += "<mi>" + esc(String(c)) + "</mi>"
            } else if c == " " {
                b += "<mspace width=\"0.25em\"/>"
            } else {
                b += "<mo>" + esc(String(c)) + "</mo>"
            }
            i += 1
        }
        return b
    }

    /// Kotlin's Char.isDigit: any Unicode decimal digit.
    private static func isDigit(_ c: Character) -> Bool {
        c.unicodeScalars.count == 1 && c.unicodeScalars.first!.properties.numericType == .decimal
    }

    private static func esc(_ s: String) -> String { DocxHtml.esc(s) }
}
