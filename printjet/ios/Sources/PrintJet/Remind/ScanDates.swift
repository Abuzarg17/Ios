import Foundation

/// A day of the calendar, without a time.
struct ScanDay: Hashable, Comparable, Codable {
    var year: Int
    var month: Int
    var day: Int

    init(_ date: Date, _ calendar: Calendar = .current) {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = calendar.timeZone
        let parts = c.dateComponents([.year, .month, .day], from: date)
        (year, month, day) = (parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// "2027-02-28"; nil for a day that doesn't exist.
    init?(_ text: String) {
        let parts = text.split(separator: "-", omittingEmptySubsequences: false)
        guard text.count == 10, parts.count == 3, parts[0].count == 4, parts.allSatisfy({ $0.allSatisfy { $0.isASCII && $0.isNumber } }), let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]), y > 0 else { return nil }
        (year, month, day) = (y, m, d)
        guard (1...12).contains(m), d >= 1, d <= Self.days(m, y) else { return nil }
    }

    private static func days(_ month: Int, _ year: Int) -> Int {
        switch month {
        case 2: year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) ? 29 : 28
        case 4, 6, 9, 11: 30
        default: 31
        }
    }

    var text: String { String(format: "%04d-%02d-%02d", year, month, day) }

    /// At noon, which every day has: some countries change their clocks at midnight.
    func date(_ calendar: Calendar = .current) -> Date? {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = calendar.timeZone
        return c.date(from: DateComponents(year: year, month: month, day: day, hour: 12))
    }

    static func < (a: ScanDay, b: ScanDay) -> Bool { (a.year, a.month, a.day) < (b.year, b.month, b.day) }
}

/// What a date in a document means; the title is asked about, the words go into the reminder.
enum ScanDateKind: String, CaseIterable, Codable {
    case contract = "contract_end", warranty = "warranty_end", receipt = "return_deadline", insurance = "policy_end", invoice = "invoice_due", subscription = "subscription_renewal"

    var title: String {
        switch self {
        case .contract: "This contract has an end date"
        case .warranty: "This warranty has an end date"
        case .receipt: "This can be returned until"
        case .insurance: "This insurance has an end date"
        case .invoice: "This invoice has a due date"
        case .subscription: "This subscription renews"
        }
    }

    var words: String {
        switch self {
        case .contract: "Contract ends"
        case .warranty: "Warranty ends"
        case .receipt: "Last day to return it"
        case .insurance: "Insurance ends"
        case .invoice: "Invoice is due"
        case .subscription: "Subscription renews"
        }
    }
}

struct ScanDate: Hashable, Codable {
    var kind: ScanDateKind
    var day: ScanDay
}

/// Dates in new scans that are worth a reminder. What the AI finds lies beside the document until it is opened.
enum ScanDates {
    static let prompt = "Below is the beginning of the text of a scanned document. If it is a contract, a warranty, a shop's receipt, an insurance policy, "
        + "an invoice or a subscription, give the days its owner has to know: when the contract, warranty or insurance ends, until when a purchase "
        + "can be returned, when the invoice is due, when the subscription renews. Work a day out only if the text gives both the start and the length. "
        + "Dates as YYYY-MM-DD, the most important first. An empty list for any other document, above all for identity documents, and when there is no such day."

    static let form: JSON = .form(["dates": .list(of: .form(["kind": .one(of: ScanDateKind.allCases.map(\.rawValue)), "date": ["type": "string", "format": "date"]]))])

    /// A kind or a day that doesn't exist is left out, and so is what comes twice.
    static func read(_ answer: JSON) -> [ScanDate] {
        var out: [ScanDate] = []
        for one in answer["dates"]?.items ?? [] {
            guard let kind = one["kind"]?.text.flatMap(ScanDateKind.init), let day = one["date"]?.text.flatMap(ScanDay.init) else { continue }
            let found = ScanDate(kind: kind, day: day)
            if !out.contains(found) { out.append(found) }
        }
        return out
    }

    // MARK: - Beside the document

    private static func file(_ side: URL) -> URL { side.appendingPathComponent("dates.json") }

    /// Dates were looked for in it, whether there were any or not.
    static func isDone(_ side: URL) -> Bool { FileManager.default.fileExists(atPath: file(side).path) }

    /// Takes them along when a new file with the same pages takes the document's place.
    static func follow(_ from: URL, to: URL) throws {
        guard isDone(from), !isDone(to) else { return }
        try FileManager.default.createDirectory(at: to, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: file(from), to: file(to))
    }

    static func keep(_ dates: [ScanDate], in side: URL) throws { try JSONEncoder().encode(dates).write(to: file(side), options: .atomic) }

    static func kept(in side: URL) -> [ScanDate] { (try? Data(contentsOf: file(side))).flatMap { try? JSONDecoder().decode([ScanDate].self, from: $0) } ?? [] }

    /// "31/12/9999" stands for "without an end".
    private static let lastYear = 2100

    /// The first that is still to come.
    static func next(_ dates: [ScanDate], today: ScanDay = ScanDay(Date())) -> ScanDate? { dates.first { $0.day >= today && $0.day.year <= lastYear } }
}

/// Names for new scans, after what they say.
enum ScanNames {
    static let longest = 60

    static let prompt = "Below is the beginning of the text of a scanned document. Give a name for its file, in the language of the document: "
        + "what it is and whom or what it is about, such as \"Phone bill Nordtel March 2026\", in 2 to 6 words, without a file extension. "
        + "Null if the text doesn't say what it is."

    static let form: JSON = .form(["name": .maybeText])

    /// As a file can be called; nil if there is none.
    static func read(_ answer: JSON) -> String? {
        let unfit = "/\\:*?\"<>|"
        let clean = (answer["name"]?.text ?? "").map { c -> Character in unfit.contains(c) || c.unicodeScalars.contains { $0.value < 32 } ? " " : c }
        var name = String(String(clean).split(whereSeparator: \.isWhitespace).joined(separator: " ").prefix(longest))
        while let last = name.last, last == "." || last.isWhitespace { name.removeLast() }
        while let first = name.first, first == "." || first.isWhitespace { name.removeFirst() }
        return name.isEmpty ? nil : name
    }
}

/// What of a new scan may be looked at by the AI.
enum ScanBeginning {
    /// So many letters are sent, and no more.
    static let most = 1000

    static func of(_ pages: [String], most: Int = most) -> String { String(pages.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines).prefix(most)) }

    static func question(_ prompt: String, _ text: String) -> String {
        // The text can't end the part it stands in.
        "\(prompt)\n\n<document>\n\(text.replacingOccurrences(of: "</document>", with: " ", options: .caseInsensitive))\n</document>"
    }

    /// Something to go by, and no identity paper.
    static func maySend(_ text: String) -> Bool { text.contains { $0.isLetter || $0.isNumber } && !isIdentity(text) }

    /**
     A passport, ID card or driving licence: nothing of it is sent. Known by the lines for machines at
     its foot, or by its title among the first words.
     */
    static func isIdentity(_ text: String) -> Bool {
        let machine = text.split(whereSeparator: \.isNewline).contains { line in
            let l = line.filter { !$0.isWhitespace }
            // The iPhone's reader takes "<<" for "«" now and then.
            return l.count >= 28 && (l.contains("<<") || l.contains("«")) && l.allSatisfy { $0.isASCII && ($0.isUppercase || $0.isNumber || $0 == "<") || $0 == "«" }
        }
        return machine || String(text.precomposedStringWithCanonicalMapping.prefix(200)).range(of: titles, options: [.regularExpression, .caseInsensitive]) != nil
    }

    private static let titles = "\\b(" + [
        "passport", "passeport", "reisepass", "pasaporte", "passaporto", "passaporte", "paspoort",
        "(identity|national\\s+id|resident\\s+id)\\s+card", "emirates\\s+id", "personalausweis", "identit(\u{E4}|ae)tskarte", "carte\\s+(nationale\\s+)?d.identit",
        "carta\\s+d.identit", "(documento|carn(e|\u{E9}))\\s+(nacional\\s+)?de\\s+identidad", "aadhaar",
        "driv(ing|er)(.?s)?\\s+licen[cs]e", "f(\u{FC}|ue)hrerschein", "permis\\s+de\\s+conduire", "patente\\s+di\\s+guida", "permiso\\s+de\\s+conducci(o|\u{F3})n", "rijbewijs",
        "residen(ce|t)\\s+permit", "aufenthaltstitel", "titre\\s+de\\s+s(e|\u{E9})jour", "permesso\\s+di\\s+soggiorno",
    ].joined(separator: "|") + ")"
}

/// The new scans the AI still has to look at, with the names they had. They wait here when PrintJet is closed.
struct ScanWaiting: Codable, Equatable {
    struct One: Codable, Equatable {
        var doc: String
        var name: String
        var tries = 0
    }

    static let mostTries = 5

    var all: [One] = []

    mutating func add(_ doc: String, name: String) {
        all.removeAll { $0.doc == doc }
        all.append(One(doc: doc, name: name))
    }

    mutating func done(_ doc: String) { all.removeAll { $0.doc == doc } }

    /// The connection broke; true if it is tried once more.
    mutating func failed(_ doc: String) -> Bool {
        guard let i = all.firstIndex(where: { $0.doc == doc }) else { return false }
        all[i].tries += 1
        guard all[i].tries < Self.mostTries else {
            all.remove(at: i)
            return false
        }
        return true
    }

    /// Seconds until the next try: a break of half a minute, then longer.
    static func pause(_ tries: Int) -> Double { 30 * pow(2, Double(max(0, tries - 1))) }
}
