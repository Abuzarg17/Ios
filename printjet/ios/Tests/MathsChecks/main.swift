import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

// Checks for Math: formulas from the AI's LaTeX, its answer, and the page they stand on. The cases of
// Android's SolutionTest. Run by Tests/run-maths-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

/// Sign by sign: Swift takes "≠" and "=" with a slash over it for the same.
func same(_ what: String, _ got: String, _ want: String, line: Int = #line) {
    check("\(what): got \(got), want \(want)", Array(got.unicodeScalars) == Array(want.unicodeScalars), line: line)
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

func plain(_ latex: String) -> String { MathsText.of(MathsLatex.read(latex)) }

func ml(_ latex: String) -> String {
    let all = MathsMl.of(MathsLatex.read(latex), tall: false)
    let start = all.range(of: "<math aria-hidden=\"true\">")!.upperBound, end = all.range(of: "</math>", options: .backwards)!.lowerBound
    return String(all[start..<end])
}

func all(_ pattern: String, _ text: String) -> [String] {
    let found = try! NSRegularExpression(pattern: pattern).matches(in: text, range: NSRange(text.startIndex..., in: text))
    return found.map { (text as NSString).substring(with: $0.range(at: $0.numberOfRanges > 1 ? 1 : 0)) }
}

func solution(_ json: JSON, _ language: String = "en-GB") -> MathsSolution { MathsSolution(json, language: language)! }

extension JSON {
    func with(_ key: String, _ value: JSON?) -> JSON {
        guard case .object(let members) = self else { return self }
        return .object(members.filter { $0.key != key } + (value.map { [Member(key: key, value: $0)] } ?? []))
    }
}

// Fractions, roots and powers are set as in a book.
do {
    same("a fraction", ml(#"\frac12"#), "<mfrac><mrow><mn>1</mn></mrow><mrow><mn>2</mn></mrow></mfrac>")
    same("a power", ml("x^{10}"), "<msup><mrow><mi>x</mi></mrow><mrow><mn>10</mn></mrow></msup>")
    same("only the next digit goes up", ml("x^10"), "<msup><mrow><mi>x</mi></mrow><mrow><mn>1</mn></mrow></msup><mn>0</mn>")
    same("a root", ml(#"\sqrt{x+1}"#), "<msqrt><mrow><mi>x</mi><mo form=\"infix\">+</mo><mn>1</mn></mrow></msqrt>")
    same("a cube root", ml(#"\sqrt[3]8"#), "<mroot><mrow><mn>8</mn></mrow><mrow><mn>3</mn></mrow></mroot>")
    same("above and below", ml("a_n^2"), "<msubsup><mrow><mi>a</mi></mrow><mrow><mi>n</mi></mrow><mrow><mn>2</mn></mrow></msubsup>")
    same("a decimal comma stands in its number", ml("3{,}5"), "<mn>3,5</mn>")
    same("degrees aren't a power", ml(#"90^\circ"#), "<mn>90</mn><mi mathvariant=\"normal\">°</mi>")
    let sum = ml("-3+(-5)"), bars = ml("|-2|-3")
    check("a minus of its own number has no space around it", sum.hasPrefix("<mo form=\"prefix\">−</mo>") && sum.contains("(</mo><mo form=\"prefix\">−</mo>"))
    check("also between bars", bars.contains("|</mo><mo form=\"prefix\">−") && bars.contains("|</mo><mo form=\"infix\">−"))
    check("limits over and under", ml(#"\sum_{k=1}^n k"#).hasPrefix("<munderover><mo form=\"prefix\">∑</mo>"))
    check("those of an integral beside it", ml(#"\int_0^1 x"#).hasPrefix("<msubsup><mo form=\"prefix\">∫</mo>"))
    let cases = ml(#"\begin{cases} x \\ y \end{cases}"#)
    check("cases", cases.contains(">{</mo>") && all("<mtr>", cases).count == 2)
}

// In plain characters too, and nothing in them can be mistaken for something else.
do {
    let expected: KeyValuePairs = [
        #"\frac{-b \pm \sqrt{b^2 - 4ac}}{2a}"#: "(−b ± √(b² − 4ac))/(2a)",
        #"2\frac{3}{4}"#: "2 3/4", #"x_1 = 3, x_2 = 1"#: "x₁ = 3, x₂ = 1", #"\sqrt[3]{27}"#: "∛27", #"e^{ix}"#: "eⁱˣ", #"e^{-x/2}"#: "e^(−x/2)",
        #"2\sin x"#: "2 sin x", #"\sin(x)"#: "sin(x)", #"\sum_{k=1}^{n} k"#: "∑ₖ₌₁ⁿ k", #"90^\circ"#: "90°", #"5\,\text{cm}"#: "5 cm",
        #"\begin{pmatrix} 1 & 2 \\ 3 & 4 \end{pmatrix}"#: "(1, 2; 3, 4)", #"\begin{aligned} 3x &= 9 \\ x &= 3 \end{aligned}"#: "3x = 9\nx = 3",
        #"25\% \text{ of } \$40"#: "25% of $40", #"f'(x)"#: "f′(x)", #"(a+b)^2"#: "(a + b)²", #"a \neq b"#: "a ≠ b", #"\{1; 2\}"#: "{1; 2}",
        #"12\ \mathrm{m/s^2}"#: "12 m/s²",
        // Says the same.
        #"\frac{1}{2x}"#: "1/(2x)", #"\frac{2x}{3}"#: "2x/3", #"\sqrt{2x}"#: "√(2x)", #"0.\overline{27}"#: "0.2\u{0305}7\u{0305}", #"\overline{AB}"#: "A\u{0305}B\u{0305}",
        #"\mathrm{cm}^2"#: "cm²", #"\text{Betrag: } \$5 \{a\}"#: "Betrag: $5{a}", #"\text{50\% of \$40 {x}}"#: "50% of $40 x", #"0{,}\overline{6}"#: "0,6\u{0305}",
        #"\left(\frac{1}{2}\right)^2"#: "(1/2)²", #"1\phantom{0}5"#: "1\u{2007}5",
        #"\frac{\cancel{x-2}}{x}"#: "(x − 2)/x", #"\frac{1}{\boxed{a+b}}"#: "1/(a + b)", #"5\,\text{kg} \xrightarrow{\cdot 2} 10\,\text{kg}"#: "5 kg → [· 2] 10 kg", #"a \xrightarrow{} b"#: "a → b",
        #"\overbrace{a+b}^{2}"#: "(a + b) [2]", #"\underbrace{1+1+1}_{3}"#: "(1 + 1 + 1) [3]", #"\mathrm{m/s}^2"#: "m/s²", #"2\sqrt[5]{x}"#: "2 ⁵√x",
        #"\sqrt{x}^2"#: "(√x)²", #"\sqrt{x^2}"#: "√x²", #"\frac{1}{2}\frac{3}{4}"#: "1/2 · 3/4", #"\frac1a\frac1b"#: "1/a · 1/b", #"\frac12 3^2"#: "1/2 · 3²",
        // Nothing of an equation is lost.
        #"2x + 3y = 12 \tag{1}"#: "2x + 3y = 12  (1)", #"x - y = 1 \tag*{II}"#: "x − y = 1  II",
        #"\begin{align} 2x + 3y &= 12 \tag{1} \\ x - y &= 1 \tag{2} \end{align}"#: "2x + 3y = 12 (1)\nx − y = 1 (2)",
        #"\not\exists x"#: "∄x", #"A \not\subset B"#: "A ⊄ B", #"a \not\Rightarrow b"#: "a ⇒\u{0338} b", #"\begin{aligned} a &= b \newline c &= d \end{aligned}"#: "a = b\nc = d",
        #"\mathbf{v} = \mathbf{12}"#: "v = 12", #"1 + \dotsm + n"#: "1 + ⋯ + n", #"\underline{\underline{5}}"#: "5\u{0332}\u{0332}",
        // What is only for the page of LaTeX doesn't show.
        #"\begin{array}[t]{cc} 1 & 2 \end{array}"#: "1, 2", #"\begin{aligned}[t] a &= b \end{aligned}"#: "a = b", #"\begin{flalign} a &= b \\ c &= d \end{flalign}"#: "a = b\nc = d",
        #"\require{cancel} \cancel{3}"#: "3", #"12\smash[b]{)}156"#: "12)156", #"\strut x"#: "x",
        // Signs within words stay.
        #"\text{since \(a \neq 0\), so}"#: "since a ≠ 0, so", #"20\,\text{\textdegree C}"#: "20 °C", #"\text{20 \euro}"#: "20 €", #"\text{x \ge 0}"#: "x ≥ 0",
        #"\text{costs \$5}"#: "costs $5", #"\text{an odd $}"#: "an odd ",
        // Signs of school books.
        #"\nearrow"#: "↗", #"\searrow"#: "↘", #"\longleftrightarrow"#: "⟷", #"\sphericalangle"#: "∢", #"\smallsetminus"#: "∖", #"\subsetneq"#: "⊊", #"\overset{\frown}{AB}"#: "⌢AB",
        #"\overleftrightarrow{AB}"#: "A\u{20E1}B\u{20E1}",
        #"\begin{alignedat}{2} 2x &+ 3y &&= 12 \end{alignedat}"#: "2x + 3y = 12",
        #"\begin{array}{cc} 1 & 2 \\ \cline{1-2} 3 & 4 \end{array}"#: "1, 2\n3, 4",
    ]
    for (latex, text) in expected { same(latex, plain(latex), text) }
}

// Whatever comes, it is sound and harmless.
do {
    func many(_ s: String, _ n: Int) -> String { String(repeating: s, count: n) }
    let odd = [
        "", "\\", "{", "}", "\\frac", "\\frac{1", "\\left(", "\\right)", "x^", "^2", "_", "\\begin{matrix}", "\\begin{", "\\end{x}", "\\sqrt[", "a & b \\\\ c", "\\text{", "\\unknown{x}", "$", "\\hline", "\\\\",
        "\\begin{array}{", "\\left\\{", "\\big", "x^2^3", "x''''", "\\not", "\\mathbb{}", "\\vec", many("{", 5000), many("\\frac", 5000), many("\\sqrt", 3000), many("\\left(", 3000), many("x^", 3000), "𝔸x\u{0301}",
        "\\text{<script>alert(1)</script>}", many("\\begin{matrix}", 2000), "<img src=x onerror=alert(1)>", "\\href{javascript:alert(1)}{x}", "\\text{\" onload=\"x}", "\\text{a\"\u{301} onload=\"\u{301}x <\u{301}b}", many("\\not", 3000), many("\\text{$", 400), "x\u{0}\u{1}y",
    ]
    final class Reader: NSObject, XMLParserDelegate {
        var bad: [String] = []
        static let known = Set("r span math mrow mn mi mo mtext mspace mfrac msqrt mroot msup msub msubsup munder mover munderover mtable mtr mtd mstyle menclose mphantom".split(separator: " ").map(String.init))
        func parser(_ parser: XMLParser, didStartElement name: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String]) {
            if !Self.known.contains(name) { bad.append(name) }
            bad += attributes.keys.filter { $0.hasPrefix("on") || $0 == "href" || $0 == "src" }
        }
    }
    for latex in odd + Exercises.formulas {
        for tall in [true, false] {
            let html = MathsMl.of(MathsLatex.read(latex), tall: tall).replacingOccurrences(of: "<wbr>", with: "")
            let parser = XMLParser(data: Data("<r>\(html)</r>".utf8)), reader = Reader()
            parser.delegate = reader
            check("\(latex.prefix(40)): sound", parser.parse())
            check("\(latex.prefix(40)): \(reader.bad)", reader.bad.isEmpty)
        }
        _ = plain(latex)
    }
    check("an unknown command stands there as its name", ml(#"\frac{a}{\foo b}"#).contains(">foo<"))
}

// Backslashes that JSON swallowed come back, but a new line is none.
do {
    let json = try JSON(parsing: Data(#"{"a":"\frac{\theta}{\beta} \neq \rho"}"#.utf8))
    same("swallowed", plain(json["a"]!.text!), "θ/β ≠ ρ")
    for letter in ["u", "i", "e"] { same(letter, plain("x = 1\n\(letter) = 2"), plain("x = 1 \(letter) = 2")) }
    same("\\neq", plain("a \neq b"), "a ≠ b")
}

// Struck out, hidden, marked.
do {
    check("struck out, as the font has no sign for it", ml(#"a \not\Rightarrow b"#).contains("<menclose notation=\"updiagonalstrike\"><mo form=\"infix\">⇒</mo></menclose>"))
    check("a struck number", ml(#"\frac{3}{\not 4}"#).contains("<menclose notation=\"updiagonalstrike\"><mrow><mn>4</mn></mrow></menclose>"))
    check("a gap", ml(#"1\phantom{0}5"#).contains("<mphantom><mrow><mn>0</mn>"))
    check("no space after such a comma", ml(#"0{,}\overline{6}"#).contains("<mo stretchy=\"false\" lspace=\"0\" rspace=\"0\">,</mo>"))
    func mark(_ latex: String) -> String { (all("<mo stretchy=\"(true|false)\"[^>]*>[^<]*</mo></mover>", ml(latex)).first ?? "") + (all("<mo stretchy=\"[^>]*>([^<]*)</mo></mover>", ml(latex)).first ?? "") }
    for command in ["overrightarrow", "vec"] { same(command, mark("\\\(command){i}"), "false→") }
    same("a hat", mark(#"\widehat{i}"#), "false^")
    same("a line", mark(#"\overline{i}"#), "false‾")
    check("a mark stands low over its letter", ml(#"\bar{x}"#).contains("class=\"k\"") && MathsMl.style.contains("mo.k{height:"))
    same("an arrow that grows", mark(#"\overrightarrow{AB}"#), "true\u{20D7}")
    same("a hat that grows", mark(#"\widehat{ABC}"#), "true\u{0302}")
    same("a tilde never grows", mark(#"\widetilde{AB}"#), "false~")
    same("a line over several letters is one piece", ml(#"\overline{AB}"#), "<menclose notation=\"top\"><mrow><mi>A</mi><mi>B</mi></mrow></menclose>")
    same("a line under", ml(#"\underline{5}"#), "<menclose notation=\"bottom\"><mrow><mn>5</mn></mrow></menclose>")
}

// Brackets are as high as what they hold.
do {
    func stretchy(_ latex: String) -> [String] { all("stretchy=\"(\\w+)\"[^>]*>[()]<", ml(latex)) }
    same("a low one stands close to its letter", stretchy(#"\left(x\right)"#), ["false", "false"])
    same("with powers", stretchy(#"\left(x_1^2 + 1\right)"#), ["false", "false"])
    same("a fraction", stretchy(#"\left(\frac{1}{2}\right)"#), ["true", "true"])
    same("a sum", stretchy(#"\left(\sum_{k=1}^n k\right)"#), ["true", "true"])
    let limits = ml(#"\frac{x^2}{2} \Big|_0^1"#)
    check(limits, limits.range(of: "<msubsup><mrow><mo [^>]*minsize=\"1.6em\" maxsize=\"1.6em\">\\|</mo></mrow>", options: .regularExpression) != nil)
    let sizes = ["big", "Big", "bigg", "Bigg"].map { Double(all("minsize=\"([^\"]*)em", ml("\\\($0)("))[0])! }
    check("each size its own", zip(sizes, sizes.dropFirst()).allSatisfy { $0 < $1 })
    check("the space of a sign between two sides", ml(#"x \bigm| y"#).contains("lspace=\".28em\""))
}

// Fractions and bold type as written.
do {
    same("full size within a sentence", ml(#"\dfrac12"#), "<mstyle displaystyle=\"true\"><mfrac><mrow><mn>1</mn></mrow><mrow><mn>2</mn></mrow></mfrac></mstyle>")
    check("a small one", !ml(#"\frac12"#).contains("displaystyle"))
    check("the main line is the longer one", all("0.1em", ml(#"\frac{\frac12}{3}"#)).count == 4)
    let bold = ml(#"\mathbf{x_1 = 5}"#)
    check(bold, bold.contains(">\u{1D431}</mi>") && bold.contains("<mn class=\"bd\">1</mn>") && bold.contains("<mn class=\"bd\">5</mn>"))
    same("a Greek letter", ml(#"\boldsymbol{\alpha}"#), "<mi class=\"bd\">α</mi>")
    let cases = #"|x| = \begin{cases} x & \text{if $x \ge 0$} \\ -x & \text{if $x \lt 0$} \end{cases}"#
    check(plain(cases), plain(cases).contains("if x ≥ 0") && plain(cases).contains("if x < 0"))
    check(ml(cases), ml(cases).contains("<mtext>if\u{A0}</mtext>") && ml(cases).contains("≥"))
}

// Every kind of table has its own spaces and lines.
do {
    func gaps(_ latex: String) -> Int { all("class=\"g\"", ml(latex)).count }
    same("two equations", gaps(#"\begin{align*} x &= 1 & y &= 2 \end{align*}"#), 1)
    same("a system of equations", gaps(#"\begin{alignedat}{2} 2x &+ 3y &&= 12 \end{alignedat}"#), 0)
    let array = ml(#"\begin{eqnarray} x &=& 3 \end{eqnarray}"#)
    check(array, !array.contains("class=\"g\"") && array.contains("class=\"eq\"") && all("text-align:(\\w+)", array) == ["right", "center", "left"] && array.contains("class=\"m\""))
    check("signs in a cell stay together", !array.contains("-webkit-"))
    let real = ml(#"\begin{array}{rl} 3 & \text{apples} \\ 12 & \text{pears} \end{array}"#)
    check("a real table keeps its spaces", !real.contains("class=\"eq\"") && !real.contains("class=\"g\""))
    same("a line above the result and one below it", all("class=\"([^\"]*)\"", ml(#"\begin{array}{r} 12 \\ + 5 \\ \hline 17 \\ \hline \end{array}"#)), ["t b"])
    same("the second equation stands apart", gaps(#"\begin{aligned} x &= 1 & y &= 2 \end{aligned}"#), 1)
}

// A line is words and formulas.
do {
    func read(_ text: String) -> String {
        MathsSolution.line(text).map { piece in
            switch piece {
            case .words(let w): w
            case .formula(let t): "[\(MathsText.of(t))]"
            }
        }.joined(separator: "|")
    }
    same("a sentence", read(#"For \(x = 3\): \(2 \cdot 3\)"#), "For |[x = 3]|: |[2 · 3]")
    same("other ways to mark one", read(#"So $x^2$ or \[x^3\]."#), "So |[x²]| or |[x³]|.")
    same("prices aren't formulas", read("A pen costs $5 and a book $12."), "A pen costs $5 and a book $12.")
    same("nor are these", read(#"It is \$5-\$6."#), "It is $5-$6.")
    same("not marked", read(#"\frac{1}{2} + x"#), "[1/2 + x]")
    same("a formula within the words of another", read(#"Since \(x \in \mathbb{R} \text{ with \(x > 0\), so}\) it follows."#), "Since |[x ∈ ℝ with x > 0, so]| it follows.")
    same("with dollars", read(#"$\text{a $b$ c}$ and $x$"#), "[a b c]| and |[x]")
    same("a brace too many", read(#"\( x = \frac{1}{2 \) and \(y\)"#), "[x = 1/2]| and |[y]")
    same("bold", read("**Bold** words"), "Bold words")
    same("nothing", read("  "), "")
    for odd in ["$", "$$", "$$$", "\\(", "\\(\\)", "\\", "$ $", "$$$$", "\\(\\"] { _ = read(odd) }
}

// Long formulas break before their signs.
do {
    let html = MathsMl.of(MathsLatex.read("a = b + (c + d) - e = f"), tall: false)
    same("in brackets nothing breaks", html.components(separatedBy: "<wbr>").map { $0.replacingOccurrences(of: "<[^>]*>", with: "", options: .regularExpression) }, ["a", "=b", "+(c+d)", "−e", "=f"])
    check("a short one stays whole", !MathsMl.of(MathsLatex.read("a = b + c"), tall: false).contains("<wbr>"))
    same("on a line of its own it may break before an equals sign", MathsMl.of(MathsLatex.read("a = b + c"), tall: true).components(separatedBy: "<wbr>").count, 2)
    check("VoiceOver gets it as one", html.contains("aria-label=\"a = b + (c + d) − e = f\""))
}

// The answer is read, and what is no exercise is none.
do {
    let s = solution(Exercises.german, "de-DE")
    same("headings", [s.exerciseTitle, s.solutionTitle, s.answerTitle], ["Aufgabe", "Lösung", "Ergebnis"])
    same("steps", s.steps.count, 3)
    check("no exercise", MathsSolution(Exercises.nothing, language: "en") == nil)
    check("recognised, but nothing came", MathsSolution(Exercises.nothing.with("recognised", true), language: "en") == nil)
    check("not the form at all", MathsSolution(["recognised": "yes", "steps": 5], language: "en") == nil && MathsSolution(["recognised": true, "steps": [5, nil]], language: "en")?.steps.count == 2)
    same("without headings the English ones", solution(Exercises.german.with("headings", nil)).answerTitle, "Answer")
    check("the language", MathsSolution.prompt("pt-BR").contains("Portuguese (Brazil) (pt-BR)"))
    check("1,000 would get a gap after its comma", MathsSolution.prompt("en-GB").contains("a comma in a number is written {,}"))
    check("the LaTeX marks", MathsSolution.prompt("en-GB").contains(#"as LaTeX between \( and \)."#))
}

// The page holds nothing that runs or loads.
do {
    let html = MathsPage.body(solution(Exercises.equation.with("answer", ["<script>x</script> <a href=http://x>y</a>"])), figure: nil)
    check("no script, no link", !html.contains("<script") && !html.contains("<a "))
    check("from right to left", MathsPage.body(solution(Exercises.arabic, "ar-EG"), figure: nil).contains("dir=\"rtl\""))
    check("from left to right", MathsPage.body(solution(Exercises.german, "de-DE"), figure: nil).contains("dir=\"ltr\""))
    let headings: JSON = ["exercise": "A \"b\" <c>", "solution": "", "answer": ""]
    check("the figure has a name", MathsPage.body(solution(Exercises.geometry.with("headings", headings)), figure: Data([1])).contains("<img alt=\"A &quot;b&quot; &lt;c&gt;\" src="))
    let colours = MathsPage.Colours(ground: "#fff", text: "#000", quiet: "#777")
    check("room for an arrow that is wider than its letters", MathsPage.screen("", style: "", colours: colours, size: 16).range(of: "p\\.f\\{[^}]*padding:\\.1em \\.5em;margin-left:-\\.5em", options: .regularExpression) != nil)
}

// The first frame is twice as wide as high, in the middle.
for (w, h) in [(3000.0, 4000.0), (4000, 3000), (4000, 1000)] {
    let f = MathsFrame.first(in: CGSize(width: w, height: h))
    check("its shape", abs(f.size.width / f.size.height - 2) < 0.001)
    check("in the middle", abs(f.box.midX - w / 2) < 0.1 && abs(f.box.midY - h / 2) < 0.1)
    check("with space around it", f.size.width <= w * 0.801 && f.size.height <= h * 0.801)
}
same("as large as fits", MathsFrame.first(in: CGSize(width: 3000, height: 4000)).size.width, 2400)

// What is kept on disk until the tool is left.
do {
    let files = FileManager.default, root = files.temporaryDirectory.appendingPathComponent("maths-\(UUID().uuidString)")
    defer { try? files.removeItem(at: root) }
    try files.createDirectory(at: root, withIntermediateDirectories: true)
    let photo = root.appendingPathComponent("a photo.jpg"), store = MathsStore(dir: root.appendingPathComponent("Maths"))
    try Data("photo".utf8).write(to: photo)
    let answer = String(decoding: Exercises.equation.data, as: UTF8.self)
    var kept = MathsKept(frame: [1, 2, 3, 2, 3, 4.5, 1, 4], turns: 3, from: "id", name: "Name", answer: nil, language: "en")
    check("nothing yet", store.read() == nil)
    try store.take(photo)
    store.write(kept)
    for _ in 1...3 { check("comes back, also several times", store.read() == kept) }
    kept.answer = answer
    try Data("cut".utf8).write(to: store.cut)
    store.write(kept)
    check("with its solution", store.read()?.solution == solution(Exercises.equation, "en"))
    try store.take(photo)
    check("a new photo comes without the last solution", store.read() == nil && !files.fileExists(atPath: store.dir.path))
    try store.take(photo)
    store.write(kept)
    store.write(nil)
    check("nothing of a private document", store.read() == nil && !files.fileExists(atPath: store.dir.path))
    for bad in [MathsKept(frame: [1, 2], turns: 0), MathsKept(frame: kept.frame, turns: 7), MathsKept(frame: kept.frame, turns: 0, answer: "{\"recognised\":false}")] {
        try store.take(photo)
        store.write(bad)
        check("damaged notes", store.read() == nil && !files.fileExists(atPath: store.dir.path))
    }
    store.clear()
    store.clear()

    let home = root.appendingPathComponent("Screens"), one = MathsStore.new(in: home), two = MathsStore.new(in: home), three = MathsStore.new(in: home)
    check("nothing left", MathsStore.left(in: home).isEmpty)
    for s in [one, two, three] {
        try s.take(photo)
        try Data("cut".utf8).write(to: s.cut)
    }
    try Data("another".utf8).write(to: two.photo)
    check("two screens, two photos", (try? Data(contentsOf: one.photo)) != (try? Data(contentsOf: two.photo)))
    one.write(kept)
    two.write(kept)
    try files.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -60)], ofItemAtPath: one.dir.appendingPathComponent("maths.json").path)
    check("what is open isn't touched", MathsStore.left(in: home, open: [two.dir, three.dir]).map(\.store.dir.lastPathComponent) == [one.dir.lastPathComponent] && files.fileExists(atPath: three.photo.path))
    check("the newest first", MathsStore.left(in: home).map(\.store.dir.lastPathComponent) == [two, one].map(\.dir.lastPathComponent))
    check("a photo without notes goes", !files.fileExists(atPath: three.dir.path))
}

// Pages to look at in a browser: --pages <folder> <font>.
if let i = CommandLine.arguments.firstIndex(of: "--pages") {
    let dir = URL(fileURLWithPath: CommandLine.arguments[i + 1]), style = MathsPage.style(font: try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[i + 2])))
    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    let light = MathsPage.Colours(ground: "#f2f2f7", text: "#000000", quiet: "#8e8e93"), dark = MathsPage.Colours(ground: "#000000", text: "#ffffff", quiet: "#8e8e93")
    for (name, json, language) in [("equation", Exercises.equation, "en"), ("calculus", Exercises.calculus, "en"), ("geometry", Exercises.geometry, "en"), ("german", Exercises.german, "de"), ("arabic", Exercises.arabic, "ar")] {
        try MathsPage.screen(MathsPage.body(solution(json, language), figure: nil), style: style, colours: name == "calculus" ? dark : light, size: 17).write(to: dir.appendingPathComponent("\(name).html"), atomically: true, encoding: .utf8)
    }
    let more = [
        #"\begin{array}{r} 12 \\ + 5 \\ \hline 17 \\ \hline\hline \end{array}"#, #"\begin{aligned} x &= 1 & y &= 2 \\ x+1 &= 2 & y-1 &= 1 \end{aligned}"#, #"0{,}\overline{6} = 0.\overline{27}"#,
        #"\overrightarrow{AB} + \widehat{ABC} + \overleftrightarrow{CD} + \overset{\frown}{AB} + \widetilde{xyz} + \vec{v}"#, #"1\phantom{000}5 \nearrow \searrow \longleftrightarrow \sphericalangle ABC"#,
        #"\overleftrightarrow{AB} \quad (O; \overrightarrow{i}, \overrightarrow{j}) \quad 2\widehat{i} \quad \widehat{l} \quad \overline{l} \quad \widetilde{AB}"#, #"\begin{eqnarray} x + 2 &=& 5 \\ x &=& 3 \end{eqnarray}"#,
        #"\begin{alignedat}{2} 2x &+ 3y &&= 12 \\ x &- y &&= 1 \end{alignedat} \quad \begin{array}{rl} 3 & \text{apples} \\ 12 & \text{pears} \end{array}"#,
        #"|x| = \begin{cases} x & \text{if $x \ge 0$} \\ -x & \text{if $x < 0$} \end{cases}"#, #"\frac{x^2 + 2x + 1}{x + 1} = \frac{(x + 1)^2}{x + 1}"#,
        #"\begin{align} 2x + 3y &= 12 \tag{1} \\ x - y &= 1 \tag{2} \end{align} \quad a \not\Rightarrow b \quad A \not\subset B \quad \frac{3}{\not 4}"#, #"12\overline{\smash{)}156} \quad \underline{\underline{x = 5}} \quad \overline{AB}"#,
        #"\frac{x^2}{2} \Big|_0^1 \quad \left(x\right) \quad \left(x_1^2 + 1\right) \quad \left]0; 1\right[ \quad \dfrac{\dfrac12}{\dfrac34} \quad \frac{\frac12}{\frac34} \quad \mathbf{x_1 = 12{,}5}"#,
        #"f'(x) + y'' + \sqrt{27} = 3\sqrt3 \quad e^{\sqrt{x}} \quad \frac{\cancel{12} \cdot 5}{\cancel{12}} \quad \frac{\cancel{(x - 2)}(x + 2)}{\cancel{x - 2}}"#,
    ]
    let every = (Exercises.formulas + more).map { "<p>\(MathsMl.of(MathsLatex.read($0), tall: true)) &nbsp; \(MathsMl.of(MathsLatex.read($0), tall: false)) &nbsp; \(MathsMl.escaped(plain($0)))</p>" }.joined()
    try MathsPage.screen(every, style: style, colours: light, size: 17).write(to: dir.appendingPathComponent("formulas.html"), atomically: true, encoding: .utf8)
}

print("Maths: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
