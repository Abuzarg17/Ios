import Foundation

/// What would be lost if the tool were left now: a translation, photos that may be nowhere else, or part of one into another language.
enum TranslateLoss { case translation, photos, attempt }

/**
 The document in Translate and all that was done with it, without its files. It is written as it is
 to find it again should iOS close PrintJet (TranslateModel), so nothing of a private document
 leaves this for the disk.
 */
struct TranslateDesk: Codable, Equatable {
    /// Which screen shows; the work stands over it.
    enum Step: String, Codable { case languages, part, result }

    /// All of the document as it was read, until there is a translation: the next try needn't read it again.
    struct Read: Codable, Equatable {
        var ai: Bool
        var pieces: [TranslatePiece]
    }

    /// A translation that isn't finished, while the screen may still show the one before it: the next try goes on with it.
    struct Attempt: Codable, Equatable {
        var to: TranslateLanguage
        var ai: Bool
        var pieces: [TranslatePiece]
        /// Of a chosen part of a document that is too long.
        var part = false
    }

    /// What a tap on Translate leads to.
    enum Start { case nothing, tooLong, ready }

    /// About 80 full pages. More takes too long at once, and too much of it could go wrong.
    static let mostText = 200_000
    static let mostPictures = 50

    var step = Step.languages
    /// What shows: its language is nil as long as there is no translation.
    var shown = TranslatedText()
    /// The document's files, by their names in the folder of the drafts.
    var sources: [String] = []
    /// The ids of those that are in My files; of a saved translation, if one was opened.
    var from: [String] = []
    /// One that was saved before was opened: the changed one can take its place.
    var reopened = false
    /// Its file as it was then (Doc.changed): if another tool changes that meanwhile, nothing takes its place.
    var version: Date?
    /// Photos that may be nowhere else.
    var taken = false
    /// The file that Save and Share make.
    var format = TranslateFormat.pdf

    /// The language marked in the list.
    var chosen: TranslateLanguage?
    /// Whether the AI reads the pages from their pictures itself, and whether it can: any PDF or
    /// picture. What text a scan holds unseen says nothing about how well it was recognised.
    var aiReads = false
    var aiCanRead = false

    /// How what is [shown] was read.
    private(set) var readByAI = false
    private(set) var read: Read?
    private(set) var attempt: Attempt?
    /// The attempt that is being worked on.
    private(set) var now: Attempt?
    /// The numbers of the [parts] to translate, when they are too many for once.
    private(set) var part: Set<Int> = []
    /// What was saved last, to know whether anything changed since.
    private(set) var kept: TranslatedText?

    var language: TranslateLanguage? { shown.language }

    // MARK: - What would be lost

    /// Only the words count: not how they came there.
    var content: TranslatedText { TranslatedText(language: language, pieces: shown.pieces.map { TranslatePiece(page: 0, text: $0.text, translation: $0.translation) }) }
    var isUnsaved: Bool { language != nil && content != kept }
    var hasPhotos: Bool { taken && !sources.isEmpty }
    /// The first of what isn't saved.
    var loss: TranslateLoss? { isUnsaved ? .translation : hasPhotos ? .photos : attempt != nil ? .attempt : nil }

    mutating func saved(_ content: TranslatedText) { kept = content }

    // MARK: - Translating

    /// Pieces that have no translation yet, and those whose original was changed after it.
    var missing: Int { shown.pieces.filter { $0.isOpen && $0.translation == nil }.count }
    var outdated: Int { shown.pieces.filter { $0.isOpen && $0.translation != nil }.count }

    /// Whether translating into the chosen language now would change anything.
    var canTranslate: Bool { chosen != nil && (chosen != language || aiReads != readByAI || shown.pieces.contains(where: \.isOpen)) }

    /// Whether something the user wrote would be replaced.
    var replacesEdits: Bool {
        aiReads != readByAI ? shown.pieces.contains { $0.edited || $0.typed } : shown.pieces.contains { $0.edited && ($0.isOpen || chosen != language) }
    }

    /// An attempt that goes on.
    private func goesOn(_ to: TranslateLanguage) -> Attempt? { attempt.flatMap { $0.to == to && $0.ai == aiReads ? $0 : nil } }

    /// Whether the text has to be read before it can be translated into [to].
    func needsReading(for to: TranslateLanguage) -> Bool { goesOn(to) == nil && (shown.pieces.isEmpty || aiReads != readByAI) && read?.ai != aiReads }

    mutating func didRead(_ pieces: [TranslatePiece]) { read = Read(ai: aiReads, pieces: pieces) }

    /// What is left to translate: all of it into a new language, or only what was changed or failed.
    mutating func start(_ to: TranslateLanguage) -> Start {
        if let again = goesOn(to) {
            now = again
        } else if let read, read.ai == aiReads, shown.pieces.isEmpty || aiReads != readByAI {
            if !read.pieces.contains(where: { $0.picture || !$0.text.allSatisfy(\.isWhitespace) }) { return .nothing }
            var size = 0
            let fits = read.pieces.prefix { size += Self.weight($0, aiReads); return size <= most }.count
            if fits < read.pieces.count {
                part = Set(0..<fits)
                step = .part
                return .tooLong
            }
            now = Attempt(to: to, ai: aiReads, pieces: read.pieces)
        } else {
            now = Attempt(to: to, ai: aiReads, pieces: to == language ? shown.pieces : shown.pieces.map(\.again))
        }
        return .ready
    }

    /// The chosen part of a document that is too long.
    mutating func startPart(_ to: TranslateLanguage) {
        now = Attempt(to: to, ai: aiReads, pieces: parts.enumerated().filter { part.contains($0.offset) }.map(\.element), part: true)
    }

    mutating func did(_ i: Int, _ piece: TranslatePiece) { now?.pieces[i] = piece }

    /// After the work, or when it broke off: what is done is shown, unless that would take away a
    /// whole translation. False if there was nothing to translate.
    mutating func settle() -> Bool {
        guard let a = now else { return true }
        now = nil
        let done = a.pieces.contains { !$0.isOpen && !$0.text.allSatisfy(\.isWhitespace) }, whole = !a.pieces.contains(where: \.isOpen)
        // One into another language can still be finished.
        if let old = attempt, old.to == a.to, done || old.ai == a.ai { attempt = nil }
        if whole, !done {
            step = .languages
            return false
        }
        if whole || language == nil && done || language == a.to && a.ai == readByAI {
            shown.pieces = a.pieces
            shown.language = a.to
            readByAI = a.ai
            read = nil
            step = .result
        } else if !done, a.part, read != nil {
            // Nothing yet of the chosen part: another one can be chosen.
            step = .part
        } else {
            if done { attempt = a }
            step = .languages
        }
        return true
    }

    // MARK: - How far it is

    /// A piece of text among pictures counts as a page: it is about as long as one. So a page among texts counts as a full piece.
    private static func weight(_ p: TranslatePiece, _ ai: Bool) -> Int { ai ? 1 : p.picture ? TranslatedText.most : p.text.count }

    /// How much there is to do for [now], and in how many parts.
    var toDo: (size: Int, parts: Int) {
        guard let now else { return (0, 0) }
        let open = now.pieces.filter(\.isOpen)
        return (open.reduce(0) { $0 + Self.weight($1, now.ai) }, open.count)
    }

    // MARK: - Too long for once

    /// What can be chosen from.
    var parts: [TranslatePiece] { read?.pieces ?? [] }
    var partSize: Int { parts.enumerated().reduce(0) { $0 + (part.contains($1.offset) ? Self.weight($1.element, aiReads) : 0) } }
    /// The most that is translated at once: characters, or pages that the AI reads from pictures.
    var most: Int { aiReads ? Self.mostPictures : Self.mostText }
    var partFits: Bool { (1...most).contains(partSize) }

    mutating func choosePart(_ i: Int) { part.formSymmetricDifference([i]) }
    mutating func clearPart() { part = [] }

    // MARK: - From one screen to another

    /// The list of languages again, over the translation there is, with its language marked.
    mutating func chooseLanguage() {
        asBefore()
        step = .languages
    }

    /// The next work is on the translation that shows, whatever was set in the list meanwhile.
    mutating func asBefore() {
        chosen = language
        aiReads = readByAI
    }

    /// Whether Back leads to another screen of the tool.
    var hasBefore: Bool { step == .part || step == .languages && language != nil }

    mutating func back() {
        if step == .part { step = .languages } else {
            aiReads = readByAI
            step = .result
        }
    }

    /// As it goes on after iOS closed PrintJet: what was being translated broke off.
    mutating func resume() {
        _ = settle()
        step = language == nil ? .languages : .result
        chosen = attempt?.to ?? language ?? chosen
        aiReads = attempt?.ai ?? (language == nil ? aiReads : readByAI)
    }

    // MARK: - Corrections

    mutating func editText(_ i: Int, _ text: String) {
        guard shown.pieces.indices.contains(i), shown.pieces[i].text != text else { return }
        // An unfinished translation of the same parts gets the new text too: only this part is done again.
        if let a = attempt, a.ai == readByAI, a.pieces.map(\.page) == shown.pieces.map(\.page) {
            attempt?.pieces[i].text = text
            attempt?.pieces[i].typed = true
        }
        shown.pieces[i].text = text
        shown.pieces[i].typed = true
    }

    mutating func editTranslation(_ i: Int, _ text: String) {
        guard shown.pieces.indices.contains(i) else { return }
        var p = shown.pieces[i]
        if p.translation == text || p.picture { return }
        if p.translation == nil {
            p.of = p.text
            p.byHand = true
        }
        p.translation = text
        p.edited = true
        // Written by hand and taken back: it is open again.
        if p.byHand, text.allSatisfy(\.isWhitespace), !p.text.allSatisfy(\.isWhitespace) { p = p.again }
        shown.pieces[i] = p
    }

    // MARK: - Opening

    /// A saved translation, opened again.
    static func again(_ text: TranslatedText, from doc: String, version: Date? = nil, as format: TranslateFormat) -> TranslateDesk {
        var desk = TranslateDesk(step: .result, shown: text, from: [doc], reopened: true, version: version, format: format)
        desk.kept = desk.content
        desk.chosen = text.language
        return desk
    }
}
