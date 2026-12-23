import Foundation

/**
 Every tool: its name, what it is for, and which files it can start with. This list is the only one:
 Home, All tools and My files are drawn from it. The names are those of PrintJet for Android.
 */
enum Tool: String, CaseIterable, Identifiable, Codable {
    case docScan, idCard, qr, measure, count, maths, scan, copy
    case edit, pages, sign, watermark, merge, split, compress, protect
    case convert, text, listen, translate, zip, web, receipt, ask
    case share

    var id: String { rawValue }

    var title: String {
        switch self {
        case .docScan: "Scan document"
        case .idCard: "ID card"
        case .qr: "QR code"
        case .measure: "Measure"
        case .count: "Count"
        case .maths: "Math"
        case .scan: "Printer scan"
        case .copy: "Copy"
        case .edit: "Edit PDF"
        case .pages: "Pages"
        case .sign: "Sign"
        case .watermark: "Watermark"
        case .merge: "Merge"
        case .split: "Split"
        case .compress: "Compress"
        case .protect: "Protect"
        case .convert: "Convert"
        case .text: "Get text"
        case .listen: "Read aloud"
        case .translate: "Translate"
        case .zip: "ZIP"
        case .web: "Web page"
        case .receipt: "Receipts"
        case .ask: "Ask AI"
        case .share: "Share"
        }
    }

    var hint: String {
        switch self {
        case .docScan: "With the camera"
        case .idCard: "Both sides on one page"
        case .qr: "Read codes and barcodes"
        case .measure: "Lengths and areas in a photo"
        case .count: "Things of one kind in a photo"
        case .maths: "Solve a photographed exercise"
        case .scan: "With the printer's scanner"
        case .copy: "Scan and print"
        case .edit: "Write, draw, cover up"
        case .pages: "Order, add, crop, number"
        case .sign: "Add your signature"
        case .watermark: "Text across the pages"
        case .merge: "Join PDFs"
        case .split: "Take out pages"
        case .compress: "Make the file smaller"
        case .protect: "Add a password"
        case .convert: "PDF, Word, Excel, pictures"
        case .text: "From a photo or a PDF"
        case .listen: "Listen to a document"
        case .translate: "Into another language"
        case .zip: "Pack and unpack"
        case .web: "From a link"
        case .receipt: "Amounts from a receipt"
        case .ask: "Summary, translation, questions"
        case .share: "Format, size, password"
        }
    }

    var symbol: String {
        switch self {
        case .docScan: "doc.viewfinder"
        case .idCard: "person.text.rectangle"
        case .qr: "qrcode.viewfinder"
        case .measure: "ruler"
        case .count: "number"
        case .maths: "function"
        case .scan: "scanner"
        case .copy: "doc.on.doc"
        case .edit: "pencil.and.outline"
        case .pages: "rectangle.on.rectangle"
        case .sign: "signature"
        case .watermark: "seal"
        case .merge: "arrow.triangle.merge"
        case .split: "scissors"
        case .compress: "arrow.down.right.and.arrow.up.left"
        case .protect: "lock"
        case .convert: "arrow.left.arrow.right"
        case .text: "text.viewfinder"
        case .listen: "speaker.wave.2"
        case .translate: "character.bubble"
        case .zip: "doc.zipper"
        case .web: "globe"
        case .receipt: "list.bullet.rectangle"
        case .ask: "sparkles"
        case .share: "square.and.arrow.up"
        }
    }

    /// The files it can start with; empty for a tool that makes its own.
    var takes: Set<DocKind> {
        switch self {
        case .docScan, .scan, .copy, .web: []
        case .idCard, .qr, .measure, .count, .maths: [.picture]
        case .edit, .pages, .sign, .watermark, .merge, .split, .compress, .protect: [.pdf]
        case .convert: [.pdf, .picture, .word, .excel, .slides, .text]
        case .text, .receipt: [.pdf, .picture]
        case .listen, .translate, .ask: [.pdf, .picture, .word, .slides, .text]
        case .zip: [.archive]
        case .share: Set(DocKind.allCases)
        }
    }

    /// Has a button for the AI, which only the owner's own copies have (Claude.isAvailable).
    var usesAI: Bool {
        switch self {
        case .count, .maths, .translate, .receipt, .ask: true
        default: false
        }
    }

    /// Whether the iPhone version has it yet. A tool joins this list with its screen (ToolScreen.swift).
    private static let built: Set<Tool> = [.docScan, .scan, .copy, .web, .ask, .merge, .split, .compress, .protect,
                                          .pages, .sign, .watermark, .edit, .text, .listen, .translate, .convert, .idCard, .qr, .maths, .receipt,
                                          .measure, .count, .zip, .share]

    /// Count finds things by itself, too; its button for the AI is only there with the AI.
    var isHere: Bool { Self.built.contains(self) && (!usesAI || self == .count || Claude.isAvailable) }

    /// The tools that can work on [files], in the order of the list.
    static func on(_ kinds: [DocKind]) -> [Tool] { allCases.filter { t in t.isHere && !kinds.isEmpty && kinds.allSatisfy(t.takes.contains) } }
}

/// A part of a tool that has a tile of its own: the tool opens, and as soon as it has a file it goes straight there.
enum Shortcut: String, CaseIterable, Identifiable, Codable {
    case passport
    case addText, addImage, markUp, hide, blur, shapes, forms
    case addPage, footer, numbering
    case toText, toExcel, toWord, toPdf, toSlides, toJpg
    case summarise, finishWriting, makeShorter, simplify, checkLogic, checkGrammar, solveTasks, findMisleading, rewrite

    var id: String { rawValue }

    var tool: Tool {
        switch self {
        case .passport: .idCard
        case .addText, .addImage, .markUp, .hide, .blur, .shapes, .forms: .edit
        case .addPage, .footer, .numbering: .pages
        case .toText, .toExcel, .toWord, .toPdf, .toSlides, .toJpg: .convert
        case .summarise, .finishWriting, .makeShorter, .simplify, .checkLogic, .checkGrammar, .solveTasks, .findMisleading, .rewrite: .ask
        }
    }

    var title: String {
        switch self {
        case .passport: "Passport"
        case .addText: "Add text"
        case .addImage: "Add image"
        case .markUp: "Mark up"
        case .hide: "Hide"
        case .blur: "Blur"
        case .shapes: "Add shapes"
        case .forms: "Fill in a form"
        case .addPage: "Add page"
        case .footer: "Add footer"
        case .numbering: "Add numbering"
        case .toText: "To TXT"
        case .toExcel: "To XLS"
        case .toWord: "To DOC"
        case .toPdf: "To PDF"
        case .toSlides: "To PPT"
        case .toJpg: "To JPG"
        case .summarise: "Summarise"
        case .finishWriting: "Finish writing"
        case .makeShorter: "Make shorter"
        case .simplify: "Simplify"
        case .checkLogic: "Check for logic"
        case .checkGrammar: "Check for grammar"
        case .solveTasks: "Solve tasks and tests"
        case .findMisleading: "Find misleading info"
        case .rewrite: "Rewrite"
        }
    }

    /// What it is for, where there is room to say it.
    var hint: String {
        switch self {
        case .passport: "The open passport, in its real size"
        case .addText: "Write on a page"
        case .addImage: "Put a picture on a page"
        case .markUp: "Pen and highlighter"
        case .hide: "Cover private details"
        case .blur: "Make details unreadable"
        case .shapes: "Arrows, boxes, ticks"
        case .forms: "Type into the fields of a PDF"
        case .addPage: "More pages in a document"
        case .footer: "A line at the foot of each page"
        case .numbering: "A number on each page"
        case .toText: "Only the words"
        case .toExcel: "Tables for Excel"
        case .toWord: "Text to edit in Word"
        case .toPdf: "From pictures and Office files"
        case .toSlides: "Slides for PowerPoint"
        case .toJpg: "A picture of each page, together in a ZIP"
        case .summarise: "The main points of a text"
        case .finishWriting: "Carry on a text you started"
        case .makeShorter: "The same in fewer words"
        case .simplify: "In plain language"
        case .checkLogic: "Gaps and contradictions"
        case .checkGrammar: "Spelling, grammar, commas"
        case .solveTasks: "Exercises, with the way there"
        case .findMisleading: "Claims to be careful with"
        case .rewrite: "The same in other words"
        }
    }

    var symbol: String {
        switch self {
        case .passport: "book.closed"
        case .addText: "textformat"
        case .addImage: "photo"
        case .markUp: "highlighter"
        case .hide: "eye.slash"
        case .blur: "drop"
        case .shapes: "square.on.circle"
        case .forms: "checklist"
        case .addPage: "doc.badge.plus"
        case .footer: "text.append"
        case .numbering: "list.number"
        case .toText: "doc.plaintext"
        case .toExcel: "tablecells"
        case .toWord: "doc.text"
        case .toPdf: "doc.richtext"
        case .toSlides: "play.rectangle"
        case .toJpg: "photo.on.rectangle"
        case .summarise: "text.quote"
        case .finishWriting: "square.and.pencil"
        case .makeShorter: "arrow.down.and.line.horizontal.and.arrow.up"
        case .simplify: "lightbulb"
        case .checkLogic: "point.3.connected.trianglepath.dotted"
        case .checkGrammar: "textformat.abc.dottedunderline"
        case .solveTasks: "graduationcap"
        case .findMisleading: "exclamationmark.shield"
        case .rewrite: "arrow.triangle.2.circlepath"
        }
    }
}

/// What a tile starts.
enum ToolAction: Hashable, Identifiable {
    case tool(Tool)
    /// A part of a tool.
    case part(Shortcut)
    /// What PrintJet does outside its tools.
    case other(Other)

    enum Other: String {
        case print, passportPhoto, word
    }

    var id: String { "\(self)" }

    var title: String {
        switch self {
        case .tool(let t): t.title
        case .part(let s): s.title
        case .other(.print): "Print"
        case .other(.passportPhoto): "Passport photo"
        case .other(.word): "Word to PDF"
        }
    }

    var hint: String {
        switch self {
        case .tool(let t): t.hint
        case .part(let s): s.hint
        case .other(.print): "A PDF, a picture or a Word file"
        case .other(.passportPhoto): "Auto-fit, plain background, 6×4 in sheet"
        case .other(.word): "Ready to print, save or share"
        }
    }

    var symbol: String {
        switch self {
        case .tool(let t): t.symbol
        case .part(let s): s.symbol
        case .other(.print): "printer"
        case .other(.passportPhoto): "person.crop.square"
        case .other(.word): "doc.text"
        }
    }

    var isHere: Bool {
        switch self {
        case .tool(let t): t.isHere
        case .part(let s): s.tool.isHere
        case .other: true
        }
    }
}

/// The groups on Home and the tabs of All tools; Home shows the first few of each. Every tool is in one of them.
enum ToolSection: String, CaseIterable, Identifiable {
    case scan, edit, convert, ai

    var id: String { rawValue }

    var title: String {
        switch self {
        case .scan: "Scan"
        case .edit: "Edit documents"
        case .convert: "Convert"
        case .ai: "AI"
        }
    }

    var tab: String { self == .edit ? "Edit" : title }

    private var all: [ToolAction] {
        switch self {
        case .scan:
            [.tool(.docScan), .tool(.scan), .tool(.idCard), .tool(.copy), .tool(.qr), .tool(.measure), .tool(.count), .tool(.maths), .part(.passport), .tool(.receipt), .other(.passportPhoto)]
        case .edit:
            [.part(.addPage), .tool(.text), .tool(.compress), .part(.markUp), .part(.hide), .tool(.sign), .part(.addText), .tool(.merge),
             .part(.addImage), .tool(.split), .tool(.watermark), .part(.shapes), .part(.blur), .part(.footer), .part(.numbering),
             .part(.forms), .tool(.edit), .tool(.pages), .tool(.protect), .tool(.listen), .other(.print), .tool(.share)]
        case .convert:
            [.part(.toText), .part(.toExcel), .part(.toWord), .part(.toPdf), .part(.toSlides), .part(.toJpg), .tool(.web), .tool(.zip), .tool(.convert), .other(.word)]
        case .ai:
            [.tool(.ask), .part(.summarise), .part(.finishWriting), .part(.makeShorter), .part(.simplify), .tool(.translate),
             .part(.checkLogic), .part(.checkGrammar), .part(.solveTasks), .part(.findMisleading), .part(.rewrite)]
        }
    }

    /// What this copy of PrintJet can do; empty if that is nothing.
    var actions: [ToolAction] { all.filter(\.isHere) }

    static var here: [ToolSection] { allCases.filter { !$0.actions.isEmpty } }
}

extension AskTask {
    /// The task a tile starts.
    init?(_ shortcut: Shortcut?) {
        switch shortcut {
        case .summarise: self = .summarise
        case .finishWriting: self = .finishWriting
        case .makeShorter: self = .makeShorter
        case .simplify: self = .simplify
        case .checkLogic: self = .checkLogic
        case .checkGrammar: self = .checkGrammar
        case .solveTasks: self = .solveTasks
        case .findMisleading: self = .findMisleading
        case .rewrite: self = .rewrite
        default: return nil
        }
    }
}
