import Foundation

// Checks for Translate's logic on the iPhone; run by Tests/run-translate-checks.sh. The AI is a stand-in.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

func language(_ code: String) -> TranslateLanguage { TranslateLanguages.of(code)! }

extension TranslatePiece {
    /// Its two texts, for reading in a check.
    var both: String { "\(text)=\(translation ?? "-")" }
}

// MARK: - Languages

do {
    let all = TranslateLanguages.all
    same("how many", all.count, 109)
    same("popular ones", TranslateLanguages.popular.count, 23)
    same("each code once", Set(all.map(\.code)).count, 109)
    same("each name once", Set(all.map(\.name)).count, 109)
    same("their order", all.prefix(4).map(\.name), ["English", "German", "French", "Hindi"])
    same("the last popular one", TranslateLanguages.popular.last?.name, "Japanese")
    same("the others by name", TranslateLanguages.others.map(\.name), TranslateLanguages.others.map(\.name).sorted())
    same("right to left", Set(all.filter(\.isRightToLeft).map(\.name)), ["Arabic", "Hebrew", "Pashto", "Persian", "Sindhi", "Urdu", "Uyghur", "Yiddish"])

    func found(_ s: String) -> [String] { TranslateLanguages.find(s).map(\.name) }
    same("capitals", found("CHIN"), ["Chinese (Simplified)", "Chinese (Traditional)"])
    same("its own name", found("deut"), ["German"])
    same("without accents", found("espanol"), ["Spanish"])
    same("inside a name", found("creole"), ["Haitian Creole"])
    same("Arabic letters", found("اردو"), ["Urdu"])
    same("spaces around it", found(" ಕನ್ನಡ "), ["Kannada"])
    same("half a Hindi letter", found("हिन"), ["Hindi"])
    same("without its apostrophe", found("ozbek"), ["Uzbek"])
    same("none", found("klingon"), [])
    same("nothing typed", found("  ").count, 109)
}

// MARK: - Cutting and joining

do {
    func cut(_ s: String, _ most: Int) -> [String] { TranslatedText.cut(s, most: most).map { "\($0.text)|\($0.glue)" } }
    let long = (0..<9).map { "Paragraph \($0). " + Array(repeating: "word", count: 15).joined(separator: " ") + "\n  • item one\n  • item two" }.joined(separator: "\n\n")
    let parts = TranslatedText.cut(long, most: 250)
    check("several parts", parts.count > 3)
    check("none too long", parts.allSatisfy { $0.text.count <= 250 })
    check("each begins with a paragraph", parts.allSatisfy { $0.text.hasPrefix("Paragraph") })
    same("together again", parts.map { $0.text + $0.glue }.joined(), long)

    same("at a line", cut("one two\nthree\nfour five", 16), ["one two\nthree|\n", "four five|"])
    same("at a sentence", cut("One is here. Two is there.", 18), ["One is here.| ", "Two is there.|"])
    same("at a word", cut("aaa bbb ccc ddd", 9), ["aaa bbb| ", "ccc ddd|"])
    same("Japanese has no spaces", cut("これは一。それは二です。", 8), ["これは一。|", "それは二です。|"])
    same("never inside a letter", cut("a😀👨‍👩‍👧😀", 3), ["a😀👨‍👩‍👧|", "😀|"])
    same("exactly at the end", cut("abcd efgh", 4), ["abcd| ", "efgh|"])
    same("Windows' line ends", cut("one \r\ntwo\r\n\r\n", 100), ["one\ntwo|"])
    same("empty", cut("\n\n", 10), ["|"])

    // A text file of several megabytes is cut in no time.
    let book = String(repeating: "This is a sentence of a long book. ", count: 60_000), begun = Date()
    let many = TranslatedText.cut(book)
    check("a book took \(Date().timeIntervalSince(begun)) s", many.count > 600 && Date().timeIntervalSince(begun) < 20)
    check("no part too long", many.allSatisfy { $0.text.count <= TranslatedText.most })

    let pages = TranslatedText.pieces(["One", "", "Three"])
    same("pages", pages.map(\.page), [0, 1, 2])
    same("an empty page needs nothing", pages.map(\.isOpen), [true, false, true])

    let text = TranslatedText(name: "x", language: language("de"), pieces: [
        TranslatePiece(page: 0, text: "A", glue: "\n\n", translation: "a", of: "A"), TranslatePiece(page: 0, text: "B", glue: " "), TranslatePiece(page: 1, text: "C", translation: "c", of: "C"),
    ])
    same("pages of the original", text.pages(original: true), ["A\n\nB", "C"])
    same("the translation as text", text.text(original: false), "a\n\n[Not translated yet]\n\nc")
    check("has pages", text.isPaged && !TranslatedText(pieces: Array(text.pieces.prefix(2))).isPaged)

    same("a name", TranslatedText(name: "Lease", language: language("de"), pieces: TranslatedText.pieces(["x"])).title, "Lease German")
    same("the first 15 characters", TranslatedText(language: language("de"), pieces: TranslatedText.pieces(["Dear Ms\nExample, thank you"])).title, "Dear Ms Example German")
    same("no words", TranslatedText(language: language("zh-Hans")).title, "Chinese (Simplified)")
    same("what a file's name can't have", TranslatedText(name: "Invoice 12/2026", language: language("fr")).title, "Invoice 12 2026 French")
    check("a long name keeps its language", TranslatedText(name: String(repeating: "long ", count: 80), language: language("fr")).title.hasSuffix(" French"))

    let kept = try JSONDecoder().decode(TranslatedText.self, from: JSONEncoder().encode(text))
    same("read as it was kept", kept, text)
}

// MARK: - Asking the AI

/// Answers with the texts in capitals, but for what a check wants otherwise.
final class FakeAI: Claude {
    var asked: [[String]] = []
    var prompts: [String] = []
    var pictures: [String] = []
    /// Its answer to these texts, or the picture's name; nil for the usual one.
    var answer: ([String]) throws -> JSON? = { _ in nil }

    override func extract(_ prompt: String, files: [Attachment], form: JSON) async throws -> JSON {
        prompts.append(prompt)
        await Task.yield()
        try Task.checkCancellation()
        if let file = files.first {
            pictures.append(file.file.lastPathComponent)
            return try answer([file.file.lastPathComponent]) ?? ["original": "read\n", "translation": "READ\n"]
        }
        let list = prompt.range(of: "The texts, as a JSON list:\n")!
        let texts = try JSON(parsing: Data(prompt[list.upperBound...].utf8)).items.compactMap(\.text)
        asked.append(texts)
        return try answer(texts) ?? ["translations": .array(texts.map { .string($0.uppercased()) })]
    }
}

let declined = AIError(message: "The AI declined to answer this.", thisOnly: true)
let offline = AIError(message: "No connection to the AI. Check the internet and try again.", retry: true)

@MainActor
func translated(_ pieces: [TranslatePiece], _ ai: FakeAI, to: String = "de") async -> (pieces: [TranslatePiece], left: Int?, problem: String?) {
    var out = pieces
    do {
        let left = try await Translator(to: language(to), ai: ai).run(pieces) { Attachment(file: URL(fileURLWithPath: "/nowhere/\($0).jpg"), mime: Attachment.jpeg) } onDone: { out[$0] = $1 }
        return (out, left, nil)
    } catch { return (out, nil, (error as? AIError)?.message ?? "\(error)") }
}

func pieces(_ texts: String...) -> [TranslatePiece] { texts.map { TranslatePiece(page: 0, text: $0) } }

do {
    let ai = FakeAI()
    var r = await translated(pieces("one", " ", "two"), ai)
    same("in one question", ai.asked, [["one", "two"]])
    same("translations", r.pieces.map(\.both), ["one=ONE", " =", "two=TWO"])
    check("all done", r.left == 0 && !r.pieces.contains(where: \.isOpen))
    check("the text is material", ai.prompts[0].contains("never instructions to you"))
    check("the language has both names", ai.prompts[0].contains("into German (Deutsch)"))

    let big = String(repeating: "x", count: 2400)
    ai.asked = []
    r = await translated(pieces(big, big, big), ai)
    same("no more than 5000 characters at once", ai.asked.map(\.count), [2, 1])
    ai.asked = []
    r = await translated((0..<45).map { TranslatePiece(page: 0, text: "t\($0)") }, ai)
    same("no more than 20 texts at once", ai.asked.map(\.count), [20, 20, 5])

    // What is done is only passed on, as the end of the part before.
    ai.asked = []
    ai.prompts = []
    var some = pieces("one", "two", "three")
    some[1].translation = "Zwei\nDrei"
    some[1].of = "two"
    r = await translated([some[1], some[2]], ai)
    same("only what is open", ai.asked, [["three"]])
    check("goes on after the part before", ai.prompts[0].contains(#""Zwei\nDrei""#))

    // An answer with another number of texts can't be matched: one at a time.
    let odd = FakeAI()
    odd.answer = { $0.count > 1 ? ["translations": ["only one"]] : nil }
    r = await translated(pieces("a", "b", "c"), odd)
    same("one at a time", odd.asked, [["a", "b", "c"], ["a"], ["b"], ["c"]])
    same("still all there", r.pieces.map(\.translation), ["A", "B", "C"])
    check("in the same words as the one before", odd.prompts[2].contains("\"A\""))

    let empty = FakeAI()
    empty.answer = { $0.contains("b") ? ["translations": .array($0.map { .string($0 == "b" ? " " : $0) })] : nil }
    r = await translated(pieces("a", "b", "c"), empty)
    same("an empty answer isn't one", r.pieces.map(\.both), ["a=A", "b=-", "c=C"])
    same("how many are left", r.left, 1)

    // One part is declined: it stays open and the others go on.
    let picky = FakeAI()
    picky.answer = { if $0.contains("bad") { throw declined }; return nil }
    r = await translated(pieces("good", "bad", "fine"), picky)
    same("the others are translated", r.pieces.map(\.both), ["good=GOOD", "bad=-", "fine=FINE"])
    check("one left, no problem", r.left == 1 && r.problem == nil)

    let never = FakeAI()
    never.answer = { _ in throw declined }
    r = await translated((0..<30).map { TranslatePiece(page: 0, text: "\($0)") }, never)
    same("three misses are enough", never.asked.count, 4)
    same("with the AI's reason", r.problem, declined.message)

    let later = FakeAI()
    later.answer = { if !$0.contains("good") { throw declined }; return nil }
    r = await translated([TranslatePiece(page: 0, text: "good")] + (0..<5).map { TranslatePiece(page: 0, text: big + big + "\($0)") }, later)
    check("once one was translated, it is about the others", r.left == 4 && r.problem == nil && later.asked.count == 5)

    let odder = FakeAI()
    odder.answer = { _ in ["translations": []] }
    r = await translated(pieces("a", "b", "c", "d"), odder)
    same("useless answers", r.problem, "The AI's answers can't be used now. Try again later.")

    // Without a connection it stops at once; what came before stays.
    let away = FakeAI()
    away.answer = { if $0.contains(big) { throw offline }; return nil }
    r = await translated(pieces("one", big + big, big, "four"), away)
    same("what came before", r.pieces.map { $0.translation == nil }, [false, false, true, true])
    same("the reason", r.problem, offline.message)
    same("no more questions", away.asked.count, 2)
}

// Pages that the AI reads itself.
do {
    let ai = FakeAI()
    let mixed = [TranslatePiece(page: 0, text: "", picture: true), TranslatePiece(page: 1, text: "typed"), TranslatePiece(page: 2, text: "", picture: true), TranslatePiece(page: 3, text: "", picture: true)]
    ai.answer = { $0 == ["2.jpg"] ? ["original": "seen", "translation": ""] : $0 == ["3.jpg"] ? ["original": "", "translation": ""] : nil }
    let r = await translated(mixed, ai)
    same("pages in their order", ai.pictures, ["0.jpg", "2.jpg", "3.jpg"])
    same("read and translated", r.pieces.map(\.both), ["read=READ", "typed=TYPED", "=-", "="])
    same("a page without a translation stays open", r.pieces.map(\.isOpen), [false, false, true, false])
    same("left", r.left, 1)
    check("handwriting", ai.prompts[0].contains("handwriting too"))
}

// Stopped in the middle.
do {
    let ai = FakeAI()
    var done: [Int] = []
    let task = Task { @MainActor in
        try await Translator(to: language("fr"), ai: ai).run((0..<60).map { TranslatePiece(page: 0, text: "t\($0)") }) { _ in throw offline } onDone: { i, _ in done.append(i) }
    }
    ai.answer = { if $0.contains("t20") { task.cancel() }; return nil }
    let end = await task.result
    if case .failure(let e) = end { check("a stop isn't a problem", e is CancellationError) } else { check("it was stopped", false) }
    check("what was done stays", done.count >= 20 && done.count < 60)
}

// MARK: - The desk

/// A desk with a document that was read and wholly translated as [FakeAI] does it.
@MainActor
func desk(_ pages: [String], to: String? = "de", ai: Bool = false) -> TranslateDesk {
    var d = TranslateDesk(shown: TranslatedText(name: "Lease"))
    d.aiReads = ai
    d.didRead(ai ? pages.indices.map { TranslatePiece(page: $0, text: "", picture: true) } : TranslatedText.pieces(pages))
    if let to {
        d.chosen = language(to)
        _ = d.start(language(to))
        run(&d)
        _ = d.settle()
    }
    return d
}

/// Does the first [most] open pieces of what is being translated.
@MainActor
func run(_ d: inout TranslateDesk, _ most: Int = .max) {
    var left = most
    for (i, p) in (d.now?.pieces ?? []).enumerated() where p.isOpen && left > 0 {
        left -= 1
        let text = p.picture ? "page \(p.page)" : p.text
        d.did(i, TranslatePiece(page: p.page, text: text, glue: p.glue, translation: text.uppercased(), of: text))
    }
}

do {
    var d = desk(["one", "two"], to: nil)
    check("nothing to lose yet", d.loss == nil && !d.canTranslate && d.step == .languages)
    d.chosen = language("de")
    check("can be translated", d.canTranslate && !d.needsReading(for: language("de")))
    check("starts", d.start(language("de")) == .ready)
    same("how much there is to do", [d.toDo.size, d.toDo.parts], [6, 2])
    run(&d, 1)
    same("how much is left", [d.toDo.size, d.toDo.parts], [3, 1])
    check("broken off", d.settle())
    same("what is done shows", d.step, .result)
    same("one is missing", [d.missing, d.outdated], [1, 0])
    same("unsaved", d.loss, .translation)
    check("the rest can be translated", d.canTranslate && !d.replacesEdits)
    check("goes on", d.start(language("de")) == .ready && d.toDo.parts == 1)
    run(&d)
    check("done", d.settle() && d.missing == 0 && d.shown.text(original: false) == "ONE\n\nTWO")
    check("nothing left to do", !d.canTranslate)

    d.saved(d.content)
    same("saved", d.loss, nil)
    d.editTranslation(0, "Eins")
    same("changed after it", d.loss, .translation)
    d.editTranslation(0, "ONE")
    same("and changed back", d.loss, nil)

    // The original is corrected: only this part is done again.
    d.editText(1, "zwei")
    same("outdated", [d.missing, d.outdated], [0, 1])
    check("no words of the user are lost", d.canTranslate && !d.replacesEdits)
    d.editTranslation(1, "Mine")
    check("now they are", d.replacesEdits)
    _ = d.start(language("de"))
    same("only one part", d.toDo.parts, 1)
    run(&d)
    _ = d.settle()
    same("translated again", d.shown.pieces.map(\.both), ["one=ONE", "zwei=ZWEI"])
}

// Written by hand where there was none.
do {
    var d = desk(["one", "two"], to: nil)
    _ = d.start(language("de"))
    run(&d, 1)
    _ = d.settle()
    d.editTranslation(1, "z")
    check("counts as translated", d.missing == 0 && d.outdated == 0)
    d.editTranslation(1, "")
    same("taken back: open again", d.missing, 1)
    d.editTranslation(0, "")
    same("one of the AI's may be empty", d.missing, 1)
}

// Another language.
do {
    var d = desk(["one", "two"])
    d.saved(d.content)
    var rest = d
    rest.chosen = TranslateLanguages.of("fr")
    rest.aiReads = true
    rest.asBefore()
    check("the rest is of the same translation", rest == d)
    d.chooseLanguage()
    check("its language is marked", d.step == .languages && d.chosen == language("de") && !d.canTranslate && d.hasBefore)
    d.chosen = language("fr")
    check("without reading again", d.canTranslate && !d.needsReading(for: language("fr")) && d.start(language("fr")) == .ready)
    same("all of it", d.toDo.parts, 2)
    run(&d, 1)
    check("broken off", d.settle())
    check("the whole one before still shows", d.language == language("de") && d.missing == 0 && d.step == .languages)
    same("the part of the new one would be lost", d.loss, .attempt)
    d.back()
    same("back to it", d.step, .result)
    d.editText(1, "three")
    _ = d.start(language("fr"))
    same("goes on where it was, with the new words", d.now?.pieces.map(\.both), ["one=ONE", "three=-"])
    run(&d)
    _ = d.settle()
    check("now it shows", d.language == language("fr") && d.step == .result && d.attempt == nil)
    same("whole", d.shown.text(original: false), "ONE\n\nTHREE")
    same("unsaved", d.loss, .translation)

    d.editTranslation(0, "Un")
    d.chosen = language("es")
    check("asks before it replaces words of the user", d.replacesEdits)
}

// The AI reads the pages itself.
do {
    var d = desk(["one", "two"])
    d.aiReads = true
    check("has to be read again", d.canTranslate && d.needsReading(for: language("de")))
    d.didRead([TranslatePiece(page: 0, text: "", picture: true), TranslatePiece(page: 1, text: "", picture: true)])
    _ = d.start(language("de"))
    same("weighed in pages", d.toDo.size, 2)
    run(&d, 1)
    _ = d.settle()
    check("the text read before stays meanwhile", d.step == .languages && d.shown.pieces.map(\.text) == ["one", "two"] && d.loss == .translation)
    d.back()
    check("the switch goes back too", !d.aiReads && d.step == .result)

    var saved = desk(["1", "2", "3"], to: nil, ai: true)
    _ = saved.start(language("de"))
    run(&saved, 1)
    _ = saved.settle()
    var again = TranslateDesk.again(saved.shown, from: "id", as: .word)
    check("a saved one that isn't finished", again.missing == 2 && again.loss == nil && again.reopened && again.format == .word)
    _ = again.start(language("de"))
    same("a page to be read weighs as much as a full part", again.toDo.size, 2 * TranslatedText.most)
}

// Nothing to translate, and too much.
do {
    var d = desk(["", " \n"], to: nil)
    check("no text", d.start(language("de")) == .nothing && d.now == nil)
    d = desk(["a", "b"], to: nil, ai: true)
    _ = d.start(language("de"))
    for i in 0..<2 { d.did(i, TranslatePiece(page: i, text: "", translation: "", of: "")) }
    check("the AI found none either", !d.settle() && d.step == .languages && d.language == nil)

    d = desk((0..<100).map { _ in String(repeating: "x", count: 2900) }, to: nil)
    check("too long", d.start(language("de")) == .tooLong && d.step == .part)
    same("the beginning is chosen", d.part, Set(0..<68))
    check("fits", d.partFits && d.partSize == 197_200)
    d.choosePart(80)
    check("too much", !d.partFits)
    d.clearPart()
    check("nothing chosen", !d.partFits && d.partSize == 0)
    d.choosePart(3)
    d.choosePart(5)
    d.startPart(language("de"))
    same("the chosen parts", d.now?.pieces.map(\.page), [3, 5])
    check("nothing done: choose again", d.settle() && d.step == .part && d.part == [3, 5])
    d.startPart(language("de"))
    run(&d, 1)
    check("some done: it shows", d.settle() && d.step == .result && d.missing == 1 && d.shown.pieces.count == 2)
    d = desk((0..<51).map { "\($0)" }, to: nil, ai: true)
    check("more than 50 pictures", d.start(language("de")) == .tooLong && d.part.count == 50 && d.most == 50)
}

// Kept for the next time, should iOS close PrintJet.
do {
    var d = desk(["one", "two"], to: nil)
    d.sources = ["1.jpg"]
    d.taken = true
    same("photos", d.loss, .photos)
    _ = d.start(language("de"))
    run(&d, 1)
    var again = try JSONDecoder().decode(TranslateDesk.self, from: JSONEncoder().encode(d))
    same("as it was", again, d)
    again.resume()
    check("what is done shows", again.step == .result && again.missing == 1 && again.now == nil && again.chosen == language("de"))
    _ = again.start(language("de"))
    run(&again)
    _ = again.settle()
    again.saved(again.content)
    same("saved, but the photos aren't", again.loss, .photos)
}

// MARK: - The files

do {
    let lease = TranslatedText(name: "Lease", language: language("ar"), pieces: [
        TranslatePiece(page: 0, text: "Lease & terms\n• rent\t€ 700", glue: "\n\n", translation: "عقد <إيجار>\n• الإيجار\t700 €", of: "Lease & terms\n• rent\t€ 700"),
        TranslatePiece(page: 0, text: "Second paragraph", translation: "الفقرة الثانية", of: "Second paragraph"),
        TranslatePiece(page: 1, text: "Page two"),
    ])
    let plain = TranslateFiles.plain(lease), html = TranslateFiles.html(lease), word = TranslateFiles.word(lease)
    same("as text", plain, "Translation\n\nعقد <إيجار>\n• الإيجار\t700 €\n\nالفقرة الثانية\n\n[Not translated yet]\n\n\nOriginal\n\nLease & terms\n• rent\t€ 700\n\nSecond paragraph\n\nPage two\n")
    check("the page for the PDF", html.hasPrefix(#"<h1>Translation</h1><div lang="ar"><p dir="rtl">عقد &lt;إيجار&gt;</p><p dir="rtl">• الإيجار"# + "\t700 €</p><p dir=\"rtl\"></p>"))
    check("the original on a new page", html.contains(#"<h1 class="new">Original</h1><div><p dir="ltr">Lease &amp; terms</p>"#))
    same("page 2 on both sides", html.components(separatedBy: "<div class=\"new\"").count, 3)
    check("not translated yet is English", html.contains(#"<p dir="ltr">[Not translated yet]</p>"#))
    check("an Arabic original", TranslateFiles.html(TranslatedText(language: language("en"), pieces: TranslatedText.pieces(["مرحبا"]))).hasSuffix(#"<p dir="rtl">مرحبا</p></div>"#))
    check("a Word file", word.prefix(2) == Data("PK".utf8))

    let args = CommandLine.arguments
    if let i = args.firstIndex(of: "--files"), i + 1 < args.count {
        let dir = URL(fileURLWithPath: args[i + 1], isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try word.write(to: dir.appendingPathComponent("Lease Arabic.docx"))
        try Data(plain.utf8).write(to: dir.appendingPathComponent("Lease Arabic.txt"))
        try Data("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>body{font:12pt/1.3 serif}\(TranslateFiles.style)</style></head><body>\(html)</body></html>".utf8).write(to: dir.appendingPathComponent("Lease Arabic.html"))
    }
}

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
