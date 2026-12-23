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

    static func forget(in side: URL) { try? FileManager.default.removeItem(at: file(side)) }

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

    /// The first of [pages], each whole, until there are [most] letters.
    static func whole(_ pages: [String], for most: Int = most) -> String {
        var out: [String] = []
        for page in pages {
            if of(out, most: most).count >= most { break }
            out.append(page)
        }
        return out.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func question(_ prompt: String, _ text: String) -> String {
        // The text can't end the part it stands in.
        "\(prompt)\n\n<document>\n\(text.replacingOccurrences(of: "</document>", with: " ", options: .caseInsensitive))\n</document>"
    }

    /// Something to go by, and no identity paper.
    static func maySend(_ text: String) -> Bool { text.contains { $0.isLetter || $0.isNumber } && !isIdentity(text) }

    /**
     A passport, ID card or driving licence: nothing of it is sent. Known by the lines for machines at
     its foot, or by its title among the first words. [text]: all that was read of it, not only what
     would be sent, as those lines may come later.
     */
    static func isIdentity(_ text: String) -> Bool {
        let first = String(text.precomposedStringWithCanonicalMapping.prefix(200))
        return text.split(whereSeparator: \.isNewline).contains(where: isForMachines) || first.range(of: titles, options: [.regularExpression, .caseInsensitive]) != nil
            || first.split(whereSeparator: \.isNewline).contains { $0.trimmingCharacters(in: .whitespaces).range(of: otherTitles, options: .regularExpression) != nil }
    }

    /// "P<UTOERIKSSON<<ANNA<MARIA<<<<", also if only a piece of it was read, or some letters wrongly: the iPhone's reader takes "<<" for "«" now and then.
    private static func isForMachines(_ line: Substring) -> Bool {
        let l = line.filter { !$0.isWhitespace }.replacingOccurrences(of: "«", with: "<<").replacingOccurrences(of: "‹", with: "<")
        let clean = l.allSatisfy { $0.isASCII && ($0.isUppercase || $0.isNumber || $0 == "<") }
        return clean && (l.count >= 28 && l.contains("<<") || l.range(of: code, options: .regularExpression) != nil) || l.filter { $0 == "<" }.count >= 6 && !l.contains(">")
    }

    /// The kind of paper and its country begin the first of these lines.
    private static let code = "^[ACIPV][A-Z0-9]?<[A-Z0-9<]{8}"

    private static let titles = "\\b(" + [
        "passport", "passeport", "reisepass", "pasaporte", "passaporto", "passaporte", "paspoort",
        "(identi(ty|fication)|(national|resident)\\s*id)\\s*card", "emirates\\s*id", "personalausweis", "identit(\u{E4}|ae)tskarte", "identiteitskaart", "carte\\s*(nationale\\s*)?d.{1,2}identit",
        "carta\\s*d.{1,2}identit", "carteira\\s*de\\s*identidade", "cart.o\\s*de\\s*cidad", "(documento|carn(e|\u{E9})|c(e|\u{E9})dula|tarjeta)\\s*(nacional\\s*)?de\\s*(identidad|ciudadan)", "aadhaar",
        "driv(ing|er)(.?s)?\\s*licen[cs]e", "f(\u{FC}|ue)hrerschein", "permis\\s*de\\s*conduire", "patente\\s*di\\s*guida", "(permiso|licencia)\\s*de\\s*conduc", "rijbewijs",
        "carta\\s*de\\s*condu", "carteira\\s*nacional\\s*de\\s*habilita", "residen(ce|t)\\s*permit", "permanent\\s*resident", "aufenthaltstitel", "titre\\s*de\\s*s(e|\u{E9})jour", "carte\\s*de\\s*(s(e|\u{E9})jour|r(e|\u{E9})sident)",
        "permesso\\s*di\\s*soggiorno", "(permiso|tarjeta)\\s*de\\s*residencia", "verblijfstitel", "verblijfsvergunning",
    ].joined(separator: "|") + ")"

    /// In the scripts whose words have no gaps around them that would tell a title from a sentence: a line with little else.
    private static let otherTitles = "^.{0,12}(" + [
        // Chinese: passport, identity card and its number, driving licence, permits for Hong Kong, Macau and Taiwan
        "\u{62A4}\u{7167}", "\u{8B77}\u{7167}", "\u{8EAB}\u{4EFD}\u{8BC1}", "\u{8EAB}\u{4EFD}\u{8B49}", "\u{516C}\u{6C11}\u{8EAB}\u{4EFD}\u{53F7}\u{7801}", "\u{9A7E}\u{9A76}\u{8BC1}", "\u{99D5}\u{99DB}\u{57F7}\u{7167}", "\u{901A}\u{884C}\u{8BC1}", "\u{901A}\u{884C}\u{8B49}",
        // Japanese: passport, driving licence, residence card, My Number card
        "\u{65C5}\u{5238}", "\u{904B}\u{8EE2}\u{514D}\u{8A31}\u{8A3C}", "\u{5728}\u{7559}\u{30AB}\u{30FC}\u{30C9}", "\u{500B}\u{4EBA}\u{756A}\u{53F7}\u{30AB}\u{30FC}\u{30C9}",
        // Korean: passport, resident card, driving licence, foreigner's card
        "\u{C5EC}\u{AD8C}", "\u{C8FC}\u{BBFC}\u{B4F1}\u{B85D}\u{C99D}", "\u{C6B4}\u{C804}\u{BA74}\u{D5C8}\u{C99D}", "\u{C678}\u{AD6D}\u{C778}\u{B4F1}\u{B85D}\u{C99D}",
        // Hindi: passport, Aadhaar, identity card, driving licence
        "\u{92A}\u{93E}\u{938}\u{92A}\u{94B}\u{930}\u{94D}\u{91F}", "\u{906}\u{927}\u{93E}\u{930}", "\u{92A}\u{939}\u{91A}\u{93E}\u{928} \u{92A}\u{924}\u{94D}\u{930}", "\u{921}\u{94D}\u{930}\u{93E}\u{907}\u{935}\u{93F}\u{902}\u{917} \u{932}\u{93E}\u{907}\u{938}\u{947}\u{902}\u{938}",
    ].joined(separator: "|") + ").{0,20}$"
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
