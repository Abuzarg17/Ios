import AVFoundation
import PDFKit
import UIKit

/// What only an iPhone can run of Read aloud and Translate, for `-PJScreen tool-checks` (Tools/ToolChecks.swift).
@MainActor
enum SpeakTrials {
    static let all: [(String, @MainActor () async throws -> Void)] = [
        ("a tap finds its sentence, from the left and the right", taps),
        ("the pages begin at the one that is read", begins),
        ("only pages without text are recognised, and only once", pages),
        ("the iPhone has a voice for English", voices),
        ("a translation becomes a PDF, a Word file and a text", files),
    ]

    private static func need(_ right: Bool, _ otherwise: @autoclosure () -> String) throws { if !right { throw LibraryError(otherwise()) } }

    private static let arabic = "الإيجار سبعمئة في الشهر. يدفع في اليوم الثالث."

    private static func taps() throws {
        let script = ListenScript(pages: ["The flat has two rooms. The rent is 700 a month, and it is due on the third working day of each month. Pets are allowed.\n\nA second paragraph.", arabic])
        let view = ListenTextView()
        view.frame = CGRect(x: 0, y: 0, width: 390, height: 600)
        view.show(script, numbered: true, size: .large)
        view.layoutIfNeeded()
        for sentence in script.sentences {
            guard let range = view.range(sentence) else { throw LibraryError("“\(script.words(sentence.start, sentence.end))” isn't shown") }
            // Its first word: the middle of a sentence over two lines may be another one's.
            let length = (view.text as NSString).substring(with: range).prefix { $0 != " " }.utf16.count
            let word = view.frame(of: NSRange(location: range.location, length: length)), found = view.sentence(at: CGPoint(x: word.midX, y: word.midY))
            try need(found == sentence, "“\(script.words(sentence.start, sentence.end))” at \(Int(word.midX)), \(Int(word.midY)) gives “\(found.map { script.words($0.start, $0.end) } ?? "nothing")”; its letters are at \((max(0, range.location - 3)..<range.location + length).map { let box = view.frame(of: NSRange(location: $0, length: 1)); return "\(Int(box.minX))-\(Int(box.maxX))" })")
        }
        let number = view.frame(of: (view.text as NSString).range(of: "Page 2"))
        try need(view.sentence(at: CGPoint(x: number.midX, y: number.midY))?.page == 1, "a tap on “Page 2” isn't on that page")
        // The first sentence of the second page begins its line; the next one stands left of it.
        let first = view.frame(of: script.sentences.first { $0.page == 1 }.flatMap(view.range) ?? NSRange())
        try need(first.maxX > 300, "Arabic isn't at the right: \(Int(first.minX)) to \(Int(first.maxX))")
        try need(view.sentence(at: CGPoint(x: 200, y: 5000)) == script.sentences.last, "below the text isn't the last sentence")
    }

    private static func begins() async throws {
        let doc = try PdfFile.open(file("five.pdf", DemoFiles.page((1...5).map { ("Page \($0)", ["Some words."]) })))
        guard let fourth = doc.page(at: 3), let window = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).flatMap(\.windows).first else { throw LibraryError("no page or no window") }
        let view = ListenPdfView()
        view.displayMode = .singlePageContinuous
        view.autoScales = true
        view.document = doc
        view.show(fourth)
        window.insertSubview(view, at: 0)
        defer { view.removeFromSuperview() }
        view.frame = CGRect(x: 0, y: 0, width: 390, height: 600)
        try await Task.sleep(for: .seconds(0.5))
        try need(view.currentPage == fourth, "it shows page \(view.currentPage.map { doc.index(for: $0) + 1 } ?? 0)")
    }

    private static func pages() async throws {
        let written = try PdfFile.open(file("written.pdf", DemoFiles.page([("Page one", ["It has some words to read."]), ("Page two", ["Invoice 4711 for the garden"])])))
        guard let first = written.page(at: 0), let second = written.page(at: 1).flatMap({ DocText.image(of: $0) }).flatMap({ PDFPage(image: UIImage(cgImage: $0)) }) else { throw LibraryError("no pages") }
        let doc = PDFDocument()
        doc.insert(first, at: 0)
        doc.insert(second, at: 1)
        var recognised: [Int: String] = [:]
        let texts = try await ListenPages.read(doc) { _, _ in } found: { recognised[$0] = $1 }
        try need(texts.count == 2 && texts[0].contains("some words") && texts[1].contains("4711"), "\(texts)")
        try need(recognised.keys.sorted() == [1], "recognised \(recognised.keys.sorted())")
        var again = 0
        let known = try await ListenPages.read(doc, known: [1: "known"]) { _, _ in again += 1 } found: { _, _ in }
        try need(known.last == "known" && again == 0, "read again: \(known), \(again)")
        let begun = try await ListenPages.read(doc, most: 1) { _, _ in } found: { _, _ in }
        try need(begun.count == 1, "\(begun.count) pages instead of the first")
    }

    private static func voices() async throws {
        let voice = ListenPhoneVoice()
        var ready = false
        voice.open { if case .ready = $0 { ready = true } }
        for _ in 0..<100 where !ready { try await Task.sleep(for: .milliseconds(100)) }
        try need(ready, "the voices weren't listed within ten seconds")
        let spoken = voice.use("en", speed: 1)
        try need(spoken?.hasPrefix("en") == true, "\(spoken ?? "none"), of \(voice.languages.count) languages")
        try need(voice.use("xx", speed: 1) == nil, "a voice for a language that doesn't exist")
    }

    private static func files() async throws {
        guard let to = TranslateLanguages.of("ar") else { throw LibraryError("no Arabic") }
        let text = TranslatedText(name: "Lease", language: to, pieces: [TranslatePiece(page: 0, text: "The rent is 700 a month.", translation: arabic, of: "The rent is 700 a month.")])
        let dir = ToolFolder.new(), pdf = dir.appendingPathComponent("a.pdf"), word = dir.appendingPathComponent("a.docx"), plain = dir.appendingPathComponent("a.txt")
        try await HtmlPdf.write(TranslateFiles.html(text), to: pdf, style: TranslateFiles.style)
        let doc = try PdfFile.open(pdf), pages = (0..<doc.pageCount).map { doc.page(at: $0)?.string ?? "" }
        try need(pages.count == 2 && pages[0].contains("Translation") && pages[1].contains("The rent is 700"), "\(pages)")
        try TranslateFiles.word(text).write(to: word)
        try Data(TranslateFiles.plain(text).utf8).write(to: plain)
        for file in [word, plain] {
            let read = try await DocText.read(file).joined(separator: "\n")
            try need(read.contains(arabic) && read.contains("The rent is 700"), "\(file.pathExtension): \(read.prefix(200))")
        }
    }

    private static func file(_ name: String, _ data: Data) throws -> URL {
        let file = ToolFolder.new().appendingPathComponent(name)
        try data.write(to: file)
        return file
    }
}
