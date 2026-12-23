import Foundation

/// Part of a line: words, or a formula.
enum MathsPiece: Equatable {
    case words(String)
    case formula(MathsTerm)
}

typealias MathsLine = [MathsPiece]

/// One step of a solution: what is done, and how.
struct MathsStep: Equatable {
    var title: String
    var lines: [MathsLine]
}

/// A solved exercise, as the AI gave it.
struct MathsSolution: Equatable {
    /// The language it is written in, as a tag such as "pt-BR".
    var language: String
    var exerciseTitle: String
    var exercise: [MathsLine]
    /// Its picture belongs to it: a figure, a graph, a table.
    var figure: Bool
    var solutionTitle: String
    var steps: [MathsStep]
    var answerTitle: String
    var answer: [MathsLine]

    /// What the AI is asked; the picture shows only what was in the frame.
    static func prompt(_ language: String) -> String {
        let locale = Locale(identifier: language), tag = locale.identifier(.bcp47)
        let known = "\(Locale(identifier: "en_US").localizedString(forIdentifier: locale.identifier) ?? tag) (\(tag))"
        return """
        The picture is an exercise that somebody photographed: mathematics, or another subject that is worked out with numbers. Read it and solve it step by step, so that a pupil can follow and learn how it is done.

        Set "recognised" to false if there is no exercise in the picture, or if you can't read a part of it that matters; then leave the other texts and lists empty. Never make up a number or a sign.

        - Write everything in \(known), whatever the language of the exercise, with the names and the notation taught at school there.
        - "exercise": the exercise as it is given, translated if need be, line by line.
        - "figure": true if a drawing, a graph or a table in the picture is needed to understand it.
        - "steps": what is done, one thing at a time and nothing left out. "title" says it in a few words, without a number. "lines" explain it in short sentences and show the calculation, each line of it on a line of its own. If there are several exercises, solve all of them and name in the title which one it is.
        - "answer": only the result, with its unit. If there is no solution, say so.
        - "headings": the words "Exercise", "Solution" and "Answer" in that language.

        A line is plain text without Markdown. Write every formula, number with a unit or single variable in it as LaTeX between \\( and \\). Use only common commands, no packages. In a formula, words go into \\text{}, and a comma in a number is written {,}. Put a long calculation on several lines, not in one.

        Check the result before you answer, for example by putting it into the exercise.
        """
    }

    static let form: JSON = .form([
        "recognised": .aFlag,
        "headings": .form(["exercise": .aText, "solution": .aText, "answer": .aText]),
        "exercise": .list(of: .aText),
        "figure": .aFlag,
        "steps": .list(of: .form(["title": .aText, "lines": .list(of: .aText)])),
        "answer": .list(of: .aText),
    ])

    /// The AI's answer; nil if it recognised no exercise.
    init?(_ json: JSON, language: String) {
        guard json["recognised"]?.flag == true else { return nil }
        func heading(_ key: String, _ otherwise: String) -> String {
            let said = json["headings"]?[key]?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return said.isEmpty ? otherwise : said
        }
        func lines(_ list: JSON?) -> [MathsLine] { (list?.items ?? []).map { Self.line($0.text ?? "") }.filter { !$0.isEmpty } }
        self.language = language
        exerciseTitle = heading("exercise", "Exercise")
        exercise = lines(json["exercise"])
        figure = json["figure"]?.flag ?? false
        solutionTitle = heading("solution", "Solution")
        steps = (json["steps"]?.items ?? []).map { MathsStep(title: Self.plain($0["title"]?.text ?? ""), lines: lines($0["lines"])) }
        answerTitle = heading("answer", "Answer")
        answer = lines(json["answer"])
        if steps.isEmpty && answer.isEmpty { return nil }
    }

    /// A title has no formulas; if one is there all the same, in plain characters.
    private static func plain(_ text: String) -> String {
        line(text).map { piece in
            switch piece {
            case .words(let words): words
            case .formula(let term): MathsText.of(term)
            }
        }.joined().trimmingCharacters(in: .whitespacesAndNewlines)
    }

    // MARK: - Lines

    /// How a formula starts and ends: as asked, or in one of the other ways that are common.
    private static let marks: [([Unicode.Scalar], [Unicode.Scalar])] = [("\\(", "\\)"), ("\\[", "\\]"), ("$$", "$$"), ("$", "$")].map { (Array($0.0.unicodeScalars), Array($0.1.unicodeScalars)) }

    static func line(_ text: String) -> MathsLine {
        let s = Array(text.unicodeScalars)
        func string(_ from: Int, _ to: Int) -> String {
            var out = String.UnicodeScalarView()
            out.append(contentsOf: s[from..<to])
            return String(out)
        }
        func starts(_ mark: [Unicode.Scalar], _ at: Int) -> Bool { at + mark.count <= s.count && s[at..<at + mark.count].elementsEqual(mark) }
        /// Where the formula that starts at [from] ends. A mark in braces is one of a formula within its words: \text{if \(x > 0\)}.
        func end(_ from: Int, _ mark: [Unicode.Scalar]) -> Int? {
            var open = 0, i = from
            while i < s.count {
                if open <= 0, starts(mark, i) { return i }
                switch s[i] {
                // Not after \\, so that \\( and \\) are taken for \( and \) too.
                case "\\": if i + 1 >= s.count || s[i + 1] != "\\" { i += 1 }
                case "{": open += 1
                case "}": open -= 1
                default: break
                }
                i += 1
            }
            return (from..<max(from, s.count)).first { starts(mark, $0) }
        }
        /// $5 and $6 are prices: a formula has no space inside its dollar signs, and no digit after them.
        func isPrice(_ from: Int, _ end: Int) -> Bool {
            s[from].properties.isWhitespace || s[end - 1].properties.isWhitespace || end + 1 < s.count && s[end + 1].properties.generalCategory == .decimalNumber
        }

        var out: MathsLine = [], from = 0, i = 0
        func words(_ to: Int) {
            let w = string(from, to).replacingOccurrences(of: "**", with: "").replacingOccurrences(of: #"\\([$%&#_])"#, with: "$1", options: .regularExpression)
            if !w.allSatisfy(\.isWhitespace) || !w.isEmpty && !out.isEmpty { out.append(.words(w)) }
        }
        while i < s.count {
            if let (start, stop) = marks.first(where: { starts($0.0, i) }), let last = end(i + start.count, stop), last > i + start.count, start.count > 1 || !isPrice(i + 1, last) {
                words(i)
                out.append(.formula(MathsLatex.read(string(i + start.count, last))))
                from = last + stop.count
                i = from
            } else { i += starts(["\\", "$"], i) ? 2 : 1 }
        }
        // A line of LaTeX that wasn't marked as one.
        if from == 0, text.range(of: #"\\[a-zA-Z]{2,}"#, options: .regularExpression) != nil { return [.formula(MathsLatex.read(text))] }
        words(s.count)
        if case .words(let last)? = out.last, last.allSatisfy(\.isWhitespace) { out.removeLast() }
        return out
    }
}

/// A solution as a web page: the exercise, the steps, the answer. For the screen and for the PDF.
enum MathsPage {
    static let note = "The AI can make mistakes. Check the solution before you rely on it."

    /// The inside of the page. [figure] is the JPEG of the exercise, for one that needs it.
    static func body(_ s: MathsSolution, figure: Data?) -> String {
        let rtl = Locale.Language(identifier: s.language).characterDirection == .rightToLeft
        var out = "<div class=\"page\" lang=\"\(MathsMl.escaped(s.language))\" dir=\"\(rtl ? "rtl" : "ltr")\"><h1>\(MathsMl.escaped(s.exerciseTitle))</h1>"
        out += s.exercise.map(line).joined()
        if let figure { out += "<img alt=\"\(MathsMl.escaped(s.exerciseTitle))\" src=\"data:image/jpeg;base64,\(figure.base64EncodedString())\">" }
        out += "<h1>\(MathsMl.escaped(s.solutionTitle))</h1>"
        for (i, step) in s.steps.enumerated() { out += "<div class=\"step\"><h2>\(i + 1). \(MathsMl.escaped(step.title))</h2>\(step.lines.map(line).joined())</div>" }
        if !s.answer.isEmpty { out += "<div class=\"answer\"><h2>\(MathsMl.escaped(s.answerTitle))</h2>\(s.answer.map(line).joined())</div>" }
        return out + "</div>"
    }

    private static func line(_ line: MathsLine) -> String {
        // A formula alone on its line has room for full-sized fractions.
        let tall = line.allSatisfy { if case .words(let w) = $0 { !w.contains(where: \.isLetter) } else { true } }
        return (tall ? "<p class=\"f\">" : "<p>") + line.map { piece in
            switch piece {
            case .words(let words): MathsMl.escaped(words).replacingOccurrences(of: "\n", with: "<br>")
            case .formula(let term): MathsMl.of(term, tall: tall)
            }
        }.joined() + "</p>"
    }

    /// CSS for [body], with the [font] for formulas: with it roots and brackets look the same on every iPhone.
    static func style(font: Data) -> String {
        "@font-face{font-family:PJMath;src:url(data:font/ttf;base64,\(font.base64EncodedString()))}" + MathsMl.style + """
        h1{font-size:1.25em;margin:1.2em 0 .4em}h1:first-child{margin-top:0}h2{font-size:1em;margin:1em 0 .3em}h1,h2{break-after:avoid}\
        p{margin:.4em 0;line-height:1.5}p.f{margin:.2em 0}p.f .fx>span{padding:.35em 0}.note{font-size:.85em;margin-top:1.4em}img{display:block;max-width:100%;max-height:26em;margin:.8em 0}\
        .step p{break-inside:avoid}.answer{border:1px solid;border-radius:6px;padding:.7em .9em;margin-top:1.4em;break-inside:avoid}.answer h2{margin-top:0}
        """
    }

    /// The colours of the screen, as #rrggbb.
    struct Colours: Equatable {
        var ground: String
        var text: String
        var quiet: String
    }

    /// [body] as a page to read on the screen, which can't run or load anything. [size]: of its letters.
    static func screen(_ body: String, style: String, colours: Colours, size: Double) -> String {
        """
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=5">\
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; font-src data:; style-src 'unsafe-inline'">\
        <style>\(style) html{-webkit-text-size-adjust:none}body{margin:0 auto;padding:16px;max-width:640px;font:\(size)px/1.4 -apple-system,sans-serif;background:\(colours.ground);color:\(colours.text);overflow-wrap:break-word}\
        .answer{border-color:\(colours.quiet)}p.f{overflow-x:auto;overflow-y:hidden;padding:.1em .5em;margin-left:-.5em;margin-right:-.5em}</style></head>\
        <body>\(body)<p class="note">\(note)</p></body></html>
        """
    }
}

enum MathsFrame {
    /// Free at each side of the first frame.
    private static let free: CGFloat = 0.1

    /// Twice as wide as high, in the middle, as large as fits with some space around it.
    static func first(in size: CGSize) -> Corners {
        let width = min(size.width * (1 - 2 * free), size.height * (1 - 2 * free) * 2)
        return Corners(CGRect(x: (size.width - width) / 2, y: (size.height - width / 2) / 2, width: width, height: width / 2))
    }
}
