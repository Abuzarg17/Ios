import Foundation

// Checks for the AI tools' logic on the iPhone; run by Tests/run-ai-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

let fm = FileManager.default
let root = fm.temporaryDirectory.appendingPathComponent("ai-checks-\(UUID().uuidString)", isDirectory: true)
try fm.createDirectory(at: root, withIntermediateDirectories: true)
defer { try? fm.removeItem(at: root) }

func made(_ name: String, _ data: Data) -> URL {
    let url = root.appendingPathComponent(name)
    try! data.write(to: url)
    return url
}

// JSON.
do {
    let j: JSON = ["b": 1, "a": ["x\n\"\\\u{1}ü", 2.5, nil, true, false]]
    same("written in its order", String(decoding: j.data, as: UTF8.self), #"{"b":1,"a":["x\n\"\\\u0001ü",2.5,null,true,false]}"#)
    let back = try JSON(parsing: j.data)
    same("read again", back["a"], j["a"])
    same("a number", back["b"]?.number, 1)
    same("true is no number", try JSON(parsing: Data("[true,1,0,1.5]".utf8)).items, [true, 1, 0, 1.5])
    let form = JSON.form(["title": .maybeText, "sum": .aNumber])
    same("a form", String(decoding: form.data, as: UTF8.self),
         #"{"type":"object","properties":{"title":{"type":["string","null"]},"sum":{"type":"number"}},"required":["title","sum"],"additionalProperties":false}"#)
    let long = String(repeating: "QUJD", count: 500_000)
    let start = Date()
    same("a long text", JSON.string(long).data.count, long.utf8.count + 2)
    check("quickly", Date().timeIntervalSince(start) < 5)
}

// What is sent.
do {
    let pdf = made("a.pdf", Data("%PDF".utf8)), page = made("p.jpg", Data([1, 2, 3])), text = made("t.txt", Data("Hello \"you\"".utf8))
    let first = Turn(fromUser: true, text: "Summarise", attached: Attached(name: "A", files: [Attachment(file: pdf, mime: Attachment.pdf)], pages: 3))
    let second = Turn(fromUser: true, text: "And these?", attached: Attached(name: "B", files: [Attachment(file: page, mime: Attachment.jpeg), Attachment(file: text, mime: Attachment.text)], pages: 2))
    let r = try JSON(parsing: ClaudeWire.request([first, Turn(fromUser: false, text: "Short."), second]))
    same("model", r["model"]?.text, "claude-sonnet-5-6")
    same("room", r["max_tokens"]?.number, 64000)
    same("streams", r["stream"]?.flag, true)
    same("thinking", r["thinking"]?["type"]?.text, "adaptive")
    same("effort", r["output_config"], ["effort": "medium"])
    same("another model may step in", r["fallbacks"]?.text, "default")
    same("the chat is kept ready", r["cache_control"]?["type"]?.text, "ephemeral")
    let m = r["messages"]?.items ?? []
    same("who", m.map { $0["role"]?.text }, ["user", "assistant", "user"])
    same("a PDF", m[0]["content"]?[0], ["source": ["data": "JVBERg==", "media_type": "application/pdf", "type": "base64"], "type": "document"])
    same("a picture", m[2]["content"]?[0]?["type"]?.text, "image")
    same("a picture's kind", m[2]["content"]?[0]?["source"]?["media_type"]?.text, "image/jpeg")
    same("a text as it is", m[2]["content"]?[1]?["source"], ["data": "Hello \"you\"", "media_type": "text/plain", "type": "text"])
    same("the question last", m[2]["content"]?[2]?["text"]?.text, "And these?")
    let f = try JSON(parsing: ClaudeWire.request([first], form: AskSuggestions.form))
    same("a form is asked for", f["output_config"]?["format"]?["type"]?.text, "json_schema")
    same("not kept ready", f["cache_control"], nil)
    check("other instructions", f["system"] != r["system"])
    let h = Dictionary(uniqueKeysWithValues: ClaudeWire.headers(key: "k"))
    same("headers", h, ["content-type": "application/json", "x-api-key": "k", "anthropic-version": "2026-10-21", "anthropic-beta": "server-side-fallback-2026-07-01"])
}

// How an answer is read.
func reply(_ lines: [String], whole: Bool = false) -> (ClaudeReply, Result<Claude.Answer, Error>) {
    var r = ClaudeReply(whole: whole)
    let end = Result { () throws -> Claude.Answer in
        for l in lines { _ = try r.take(l) }
        return try r.finish()
    }
    return (r, end)
}
func text(_ s: String) -> String { #"data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"\#(s)"}}"# }
func stop(_ s: String) -> String { #"data: {"type":"message_delta","delta":{"stop_reason":"\#(s)","stop_sequence":null}}"# }
func problem(_ r: Result<Claude.Answer, Error>) -> AIError? { if case .failure(let e) = r { e as? AIError } else { nil } }
do {
    let begin = #"data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}"#
    let thinking = #"data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hm"}}"#
    same("an answer", try reply(["event: message_start", thinking, begin, text("Hel"), text("lo"), stop("end_turn")]).1.get(), Claude.Answer(text: "Hello"))
    same("cut off", try reply([text("Hel"), stop("max_tokens")]).1.get(), Claude.Answer(text: "Hel", cutOff: true))
    same("the last text counts for a form", try reply([begin, text("I look."), begin, text("{}"), stop("end_turn")], whole: true).1.get().text, "{}")
    same("a form can't be cut off", problem(reply([begin, text("{"), stop("max_tokens")], whole: true).1)?.tooBig, true)
    same("broken off", problem(reply([text("Hel")]).1)?.retry, true)
    same("declined", problem(reply([stop("refusal")]).1)?.message, "The AI declined to answer this.")
    same("nothing", problem(reply([text(" "), stop("end_turn")]).1)?.thisOnly, true)
    same("busy in the middle", problem(reply([text("Hel"), #"data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"#]).1)?.message, "The AI is busy. Try again in a minute.")
    func p(_ code: Int, _ type: String = "", _ message: String = "") -> AIError {
        ClaudeWire.problem(code: code, body: Data(#"{"type":"error","error":{"type":"\#(type)","message":"\#(message)"}}"#.utf8))
    }
    check("the key", p(401).message.contains("key") && !p(401).retry)
    check("no credit", p(400, "billing_error").message.contains("credit"))
    check("too big", p(413).tooBig)
    same("too long", p(400, "invalid_request_error", "prompt is too long: 1200000 tokens > 1000000 maximum").share.map { ($0 * 1000).rounded() }, 833)
    check("too often", p(429).retry)
    check("busy", p(529).retry)
    check("damaged", p(400, "invalid_request_error", "bad pdf").thisOnly)
    check("not JSON", ClaudeWire.problem(code: 502, body: Data("<html>".utf8)).retry)
}

// Suggestions and tasks.
do {
    let r: JSON = ["suggestions": ["List the dates", " Write a reply ", "What is due?", "list the dates", "Explain the deposit", "Draft a letter that is much too long for it", "Find the phone number", "Compare rents"]]
    same("what can be used", AskSuggestions.usable(r, count: 3, done: []), ["List the dates", "Write a reply", "Explain the deposit"])
    same("without what was done", AskSuggestions.usable(r, count: 5, done: ["Write a reply"]), ["List the dates", "Explain the deposit", "Find the phone number", "Compare rents"])
    same("too few", AskSuggestions.usable(["suggestions": ["List the dates", "Pay"]], count: 3, done: []), [])
    same("none", AskSuggestions.usable(nil, count: 3, done: []), [])
    same("all tasks", AskTask.allCases.map(\.title).prefix(6), ["Summarise", "Translate", "Rewrite", "Make shorter", "Finish writing", "Check for grammar"])
    check("in the phone's language", AskTask.summarise.request(language: "German").text.hasSuffix("Answer in German."))
    check("what was typed goes along", AskTask.rewrite.request().with("My text").hasSuffix("What I give you for it:\nMy text"))
    check("the language has a name", AskTask.phoneLanguage.first?.isUppercase == true && !AskTask.phoneLanguage.contains("-"))
}

// Markdown: the cases of Android's MarkdownTest.
let sample = """
# Bill

Total is **12 < 15** & `x`

- one
  - two
3. three

| Item | Price |
|---|---|
| Pen | **5** |

5 * 3 - 2 = 13
"""
func runs(_ s: String) -> [MarkRun] { if case .line(let l)? = Markdown.parse(s).first { l.runs } else { [] } }
func rows(_ s: String) -> [[String]] { if case .table(let r, _)? = Markdown.parse(s).first { r.map { $0.map(\.words) } } else { [] } }
func line(_ text: String) -> MarkBlock { .line(MarkLine(runs: [MarkRun(text: text)])) }
do {
    let b = Markdown.parse(sample)
    same("a heading", b[0], .line(MarkLine(runs: [MarkRun(text: "Bill")], level: 1)))
    same("bold", runs("Total is **12 < 15** & `x`"), [MarkRun(text: "Total is "), MarkRun(text: "12 < 15", bold: true), MarkRun(text: " & "), MarkRun(text: "x")])
    same("lists", b[2...4].map { if case .line(let l) = $0 { "\(l.bullet ?? "")\(l.indent)" } else { "" } }, ["•0", "•1", "3.0"])
    same("a table", b[5], .table(rows: [[[MarkRun(text: "Item")], [MarkRun(text: "Price")]], [[MarkRun(text: "Pen")], [MarkRun(text: "5", bold: true)]]], head: true))
    same("a sum is no list", b[6], line("5 * 3 - 2 = 13"))
    same("empty cells", rows("| a | | c |\n| | b | |"), [["a", "", "c"], ["", "b", ""]])
    let noHead = "|  |  |\n|---|---|\n| Paint, white | 12 |\n|| 3 |\n| one \\| two | 4 |"
    same("a table without a head", rows(noHead), [["Paint, white", "12"], ["", "3"], ["one | two", "4"]])
    same("says so", Markdown.parse(noHead).map { if case .table(_, let head) = $0 { head } else { true } }, [false])
    same("copied without signs", Markdown.plain(sample), "Bill\n\nTotal is 12 < 15 & x\n\n• one\n  • two\n3. three\n\nItem\tPrice\nPen\t5\n\n5 * 3 - 2 = 13")
    same("a letter in ticks", Markdown.plain("Here it is:\n```\nDear Mr Sample,\n\n  1 * 2 # 3\n```"), "Here it is:\n\nDear Mr Sample,\n\n  1 * 2 # 3")
    same("italics", runs("One *two* _three_ ***four***."), [MarkRun(text: "One "), MarkRun(text: "two", italic: true), MarkRun(text: " "), MarkRun(text: "three", italic: true), MarkRun(text: " "), MarkRun(text: "four", bold: true, italic: true), MarkRun(text: ".")])
    same("bold within italic", runs("*The **rent** is due*"), [MarkRun(text: "The ", italic: true), MarkRun(text: "rent", bold: true, italic: true), MarkRun(text: " is due", italic: true)])
    for s in ["2*3*4", "file_name_2", "a * b * c", "https://example.com/a_b_c?x=*y*"] { same("no signs", runs(s), [MarkRun(text: s)]) }
    same("links say where they lead", Markdown.plain("See [the **form**](https://example.com/a_(b)_c), or write to [office@example.com](mailto:office@example.com)."), "See the form (https://example.com/a_(b)_c), or write to office@example.com.")
    same("but not twice", Markdown.plain("[www.example.com](https://example.com/) or [12345](tel:+4912345)"), "www.example.com or 12345 (+4912345)")
    same("brackets", Markdown.plain("Leave [your name] (see [1]) and [a](b)."), "Leave [your name] (see [1]) and [a](b).")
    same("a quote", Markdown.parse("The letter says:\n> Pay **now**\n>\n> - in cash"), [
        line("The letter says:"), .line(MarkLine(runs: [MarkRun(text: "Pay "), MarkRun(text: "now", bold: true)], indent: 1)), .line(MarkLine(runs: [MarkRun(text: "in cash")], bullet: "•", indent: 1))
    ])
    same("larger than", Markdown.plain("> 5 kg: 7.50"), "> 5 kg: 7.50")
    same("a sign only", Markdown.parse("> next page", quotes: false), [line("> next page")])
    let sum = "  12\n+  5\n----\n  17"
    same("what stands in ticks", Markdown.parse("```text\n\(sum)\n```\n**Done**"), sum.components(separatedBy: "\n").map { .line(MarkLine(runs: [MarkRun(text: $0, code: true)])) } + [.line(MarkLine(runs: [MarkRun(text: "Done", bold: true)]))])
    same("signs in ticks", runs("Type `a*b*` or ``c``."), [MarkRun(text: "Type "), MarkRun(text: "a*b*"), MarkRun(text: " or "), MarkRun(text: "c"), MarkRun(text: ".")])
    same("an answer in ticks as a whole", Markdown.parse("```markdown\n# Bill\n```"), [.line(MarkLine(runs: [MarkRun(text: "Bill")], level: 1))])
    same("to tick", Markdown.plain("- [ ] Pay the rent\n- [x] Read the meter"), "☐ Pay the rent\n☑ Read the meter")
    let table = "| To | Sum |\n|---|---|\n| Asha<br>Hill Road 1 | 5 |"
    same("a break in a table", rows(table), [["To", "Sum"], ["Asha\nHill Road 1", "5"]])
    same("one line for each row", Markdown.plain(table), "To\tSum\nAsha Hill Road 1\t5")
    check("Urdu from the right", "کرایہ نامہ".isRightToLeft && !"12 Rent کرایہ".isRightToLeft && "۷۰۰: کرایہ".isRightToLeft && !"".isRightToLeft)
    let word = Markdown.docx(sample + "\nbad \u{1} sign 😀\n\nکرایہ نامہ")
    check("a Word file is a zip", word.prefix(2) == Data("PK".utf8))
    if let i = CommandLine.arguments.firstIndex(of: "--docx"), i + 1 < CommandLine.arguments.count { try word.write(to: URL(fileURLWithPath: CommandLine.arguments[i + 1])) }
}

// The history.
do {
    let store = ChatStore(root: root.appendingPathComponent("chats", isDirectory: true))
    let a = store.newChat()
    let file = a.appendingPathComponent("doc.pdf")
    try Data("x".utf8).write(to: file)
    let lease = Attached(name: "Lease", files: [Attachment(file: file, mime: Attachment.pdf)], pages: 3, part: "pages 2 to 4", from: ["id1"], whole: false, first: 2)
    let turns = [Turn(fromUser: true, text: "Summarise this", attached: lease, label: "Summarise"), Turn(fromUser: false, text: "It is", cutOff: true, word: "w1")]
    try store.write(a, title: "Lease", turns: turns)
    same("the chat again", store.turns(of: a), turns)
    let shown = store.list()[0]
    same("in the history", [shown.title, shown.question, shown.documents[0], shown.from[0]], ["Lease", "Summarise", "Lease", "id1"])
    let time = shown.time
    try store.write(a, title: "Lease", turns: turns, asked: false)
    same("it keeps its place", store.list()[0].time, time)
    try Data().write(to: a.appendingPathComponent("left.jpg"))
    store.tidy(a)
    same("what nothing shows goes", try fm.contentsOfDirectory(atPath: a.path).sorted(), ["chat.json", "doc.pdf"])
    let b = store.newChat()
    let draft = ChatDraft(typed: "Dear", task: AskTask.rewrite.request())
    try store.write(b, draft: draft)
    same("a draft again", store.draft(of: b), draft)
    same("named by what was typed", store.list().first { $0.dir.lastPathComponent == b.lastPathComponent }?.title, "Dear")
    let c = store.newChat()
    try store.write(c, draft: ChatDraft(attached: lease))
    store.clearUp(startedAt: Date().addingTimeInterval(1))
    same("after a restart: the chat and the text", Set(store.list().map(\.title)), ["Lease", "Dear"])
    check("a document alone isn't work", !fm.fileExists(atPath: c.path))
    try store.write(b, draft: ChatDraft())
    store.tidy(b)
    check("an empty draft goes", !fm.fileExists(atPath: b.path))
}

print("AI tools: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
