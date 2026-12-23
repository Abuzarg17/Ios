import Foundation

/// A kind of detail found in a text.
enum TextDetailKind: String, CaseIterable, Identifiable {
    case name, business, phone, email, link, address, iban, date

    var id: String { rawValue }

    var many: String {
        switch self {
        case .name: "Names"
        case .business: "Businesses"
        case .phone: "Phone numbers"
        case .email: "E-mails"
        case .link: "Links"
        case .address: "Addresses"
        case .iban: "Bank accounts"
        case .date: "Dates"
        }
    }
}

/// Something of use in a text, as it is written there. [day]: what a date means, with hour and minute if they are given.
struct TextDetail: Hashable {
    var kind: TextDetailKind
    var value: String
    var day: DateComponents?

    /// The same detail written another way.
    fileprivate var key: String { kind.rawValue + (kind == .phone || kind == .iban ? value.filter { $0.isLetter || $0.isNumber || $0 == "+" } : value.lowercased()) }
}

/// Finds details by rules, on the iPhone. Names and businesses have no such rules: see TextAI.
enum TextDetails {
    /// The moment a day in a text begins, or its time: years are written as most of the world counts them, whatever calendar the iPhone shows.
    static func date(_ day: DateComponents) -> Date? { Calendar(identifier: .gregorian).date(from: day) }

    /// What is in [text], each once, in the order it comes. [region] tells which of 3/4 is the month.
    static func find(_ text: String, region: String? = Locale.current.region?.identifier) -> [TextDetail] {
        // Whatever ends a line, one sign does here.
        let text = text.textLines.joined(separator: "\n"), s = text as NSString
        var found: [(at: Int, detail: TextDetail)] = [], taken: [NSRange] = []
        func add(_ at: NSRange, _ detail: TextDetail) {
            guard !taken.contains(where: { NSIntersectionRange($0, at).length > 0 }) else { return }
            taken.append(at)
            found.append((at.location, detail))
        }
        for m in email.all(s) { add(m.range, TextDetail(kind: .email, value: s.substring(with: m.range))) }
        for m in link.all(s) {
            var value = s.substring(with: m.range)
            while let last = value.last, ".,;:)!?".contains(last) { value.removeLast() }
            add(NSRange(location: m.range.location, length: value.utf16.count), TextDetail(kind: .link, value: value))
        }
        for m in iban.all(s) {
            guard let value = account(s.substring(with: m.range)) else { continue }
            add(NSRange(location: m.range.location, length: value.utf16.count), TextDetail(kind: .iban, value: value))
        }
        for (at, detail) in dates(s, monthFirst: ["US", "PH"].contains(region)) { add(at, detail) }
        for (at, value) in addresses(text) { add(at, TextDetail(kind: .address, value: value)) }
        for m in phone.all(s) where isPhone(s.substring(with: m.range), s, m.range.location) { add(m.range, TextDetail(kind: .phone, value: s.substring(with: m.range).trimmingCharacters(in: .whitespaces))) }
        var known = Set<String>()
        return found.sorted { $0.at < $1.at }.map(\.detail).filter { known.insert($0.key).inserted }
    }

    // MARK: - Mail and links

    private static let email = TextRule("[A-Za-z0-9][A-Za-z0-9._%+-]*@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}")

    private static let endings = "com|org|net|info|eu|de|at|ch|fr|es|it|nl|be|pl|se|no|dk|uk|in|io|app|dev|gov|edu"

    /// With http or www, or a bare name with a well-known ending, all small or all capital: "here.It" is a missing space.
    private static let link = TextRule(
        "(?<![\\w@.])(?:(?i:https?)://[^\\s<>\"]+|(?i:www)\\.[^\\s<>\"]+\\.[^\\s<>\"]+|[A-Za-z0-9][A-Za-z0-9-]*(?:\\.[A-Za-z0-9-]+)*\\.(?:\(endings)|\(endings.uppercased()))(?:/[^\\s<>\"]*)?(?![\\w@]))"
    )

    /// The address to open for a link as it was written.
    static func address(of link: String) -> String { link.lowercased().hasPrefix("http://") || link.lowercased().hasPrefix("https://") ? link : "https://" + link }

    // MARK: - Bank accounts

    private static let iban = TextRule("(?<![A-Za-z0-9])[A-Z]{2}[0-9]{2}(?: ?[A-Z0-9]){11,30}")

    /// Letters and digits of an IBAN in the countries that people here are likely to meet.
    private static let lengths: [String: Int] = Dictionary(uniqueKeysWithValues: (
        "AD24 AE23 AL28 AT20 AZ28 BA20 BE16 BG22 BH22 BR29 CH21 CY28 CZ24 DE22 DK18 EE20 EG29 ES24 FI18 FO18 FR27 GB22 GE22 GI23 GL18 GR27 HR21 HU28 IE22 IL23 IQ23 "
            + "IS26 IT27 JO30 KW30 KZ20 LB28 LI21 LT20 LU20 LV21 MC27 MD24 ME22 MK19 MT31 NL18 NO15 PK24 PL28 PS29 PT25 QA29 RO24 RS22 SA24 SE24 SI19 SK24 SM27 TN24 TR26 UA29 VA22 XK20"
    ).split(separator: " ").map { (String($0.prefix(2)), Int($0.dropFirst(2)) ?? 0) })

    /// The IBAN at the start of [text], if its length and check digits are right.
    private static func account(_ text: String) -> String? {
        guard let wanted = lengths[String(text.prefix(2))] else { return nil }
        var out = "", n = 0
        for c in text {
            // Something goes on without a space: not the number's end.
            if n == wanted { if c != " " { return nil } else { break } }
            if c != " " { n += 1 }
            out.append(c)
        }
        guard n == wanted else { return nil }
        let signs = out.utf8.filter { $0 != 0x20 }
        // The number, its first four signs at the end and letters as 10 to 35, leaves 1 when divided by 97.
        let left = (signs.dropFirst(4) + signs.prefix(4)).reduce(0) { sum, c in c < 0x41 ? (sum * 10 + Int(c) - 0x30) % 97 : (sum * 100 + Int(c) - 0x41 + 10) % 97 }
        return left == 1 ? out : nil
    }

    // MARK: - Phone numbers

    private static let phone = TextRule("(?<![\\w.,/+-])(?:\\+|\\()?\\d(?:[ ()/.\\-–]{0,3}\\d){6,14}(?![\\w]|[.,]\\d)")
    private static let phoneWord = TextRule("(?i)(tel|phone|fon|mobil|cell|handy|fax|call|whatsapp|móvil|portable)[^\\n\\d]{0,16}$")
    private static let grouped = TextRule("^\\(?\\d{3}\\)?[ .-]\\d{3}[ .-]\\d{4}$")
    private static let areaCode = TextRule("^\\(?0\\d")

    /// Digits alone may be anything: they need a +, a 0 before the area code, the American shape, or a word before them.
    private static func isPhone(_ number: String, _ text: NSString, _ at: Int) -> Bool {
        let digits = number.filter(\.isNumber).count
        guard (7...15).contains(digits) else { return false }
        let from = max(0, at - 30)
        if phoneWord.fits(text.substring(with: NSRange(location: from, length: at - from))) { return true }
        if number.hasPrefix("+") { return digits >= 8 }
        return grouped.fits(number.trimmingCharacters(in: .whitespaces)) || (areaCode.fits(number) && digits >= 9 && number.contains { " ()/-".contains($0) })
    }

    // MARK: - Dates

    /// The months' names in the languages that are read most; what two of them share belongs to the first.
    private static let months: [String: Int] = {
        var out: [String: Int] = [:]
        for language in ["en", "de", "fr", "es", "it", "pt", "nl", "sv", "nb", "tr", "id", "ms", "af"] {
            let names = DateFormatter()
            names.locale = Locale(identifier: language)
            names.calendar = Calendar(identifier: .gregorian)
            let lists: [[String]?] = [names.monthSymbols, names.shortMonthSymbols, names.standaloneMonthSymbols, names.shortStandaloneMonthSymbols]
            for list in lists {
                for (i, name) in (list ?? []).prefix(12).enumerated() {
                    var name = name.lowercased()
                    while name.last == "." { name.removeLast() }
                    if name.count > 2, !name.contains(where: \.isNumber), out[name] == nil { out[name] = i + 1 }
                }
            }
        }
        return out
    }()

    private static let numbers = TextRule("(?<![\\d./-])(\\d{1,4})([./-])(\\d{1,2})\\2(\\d{4}|\\d{2})(?![\\d/-]|\\.\\d)")
    private static let dayFirst = TextRule("(?<!\\d)(\\d{1,2})(?:\\.|st|nd|rd|th|er)?(?: (?:de|of)(?= ))? ?(\\p{L}{3,12})\\.?(?: de|,)? ?(\\d{4})(?!\\d)")
    private static let monthFirst = TextRule("(?<!\\p{L})(\\p{L}{3,12})\\.? (\\d{1,2})(?:st|nd|rd|th)?,? (\\d{4})(?!\\d)")
    private static let time = TextRule("^(?:,? ?(?:at|um|à|a las|alle|om|,|-|–)?) ?(\\d{1,2})[:.](\\d{2})(?!\\d|[.,]\\d)(?: ?([AaPp])\\.?[Mm]\\b)?")

    private static func date(_ y: Int, _ m: Int, _ d: Int) -> DateComponents? {
        let day = DateComponents(calendar: Calendar(identifier: .gregorian), year: y < 100 ? (y < 70 ? 2000 : 1900) + y : y, month: m, day: d)
        return (1900..<2200).contains(day.year ?? 0) && day.isValidDate ? DateComponents(year: day.year, month: m, day: d) : nil
    }

    private static func dates(_ text: NSString, monthFirst american: Bool) -> [(NSRange, TextDetail)] {
        var out: [(at: NSRange, day: DateComponents)] = []
        for m in numbers.all(text) {
            let first = m.part(1, text), sign = m.part(2, text), last = m.part(4, text), a = first.asNumber, b = m.part(3, text).asNumber, c = last.asNumber
            let day: DateComponents? = switch first.count {
            case 4: last.count == 2 ? date(a, b, c) : nil
            case 3: nil
            default: sign == "/" && american ? date(c, a, b) ?? date(c, b, a) : date(c, b, a) ?? (sign == "." ? nil : date(c, a, b))
            }
            if let day { out.append((m.range, day)) }
        }
        for m in dayFirst.all(text) {
            if let month = months[m.part(2, text).lowercased()], let day = date(m.part(3, text).asNumber, month, m.part(1, text).asNumber) { out.append((m.range, day)) }
        }
        for m in monthFirst.all(text) {
            if let month = months[m.part(1, text).lowercased()], let day = date(m.part(3, text).asNumber, month, m.part(2, text).asNumber) { out.append((m.range, day)) }
        }
        return out.map { at, day in
            var at = at, day = day
            let end = NSMaxRange(at), after = text.substring(with: NSRange(location: end, length: min(24, text.length - end))) as NSString
            if let t = time.all(after).first {
                let half = t.part(3, after).lowercased(), hour = t.part(1, after).asNumber, minute = t.part(2, after).asNumber
                let full = half.isEmpty ? hour : hour % 12 + (half == "p" ? 12 : 0)
                if full < 24, minute < 60 {
                    (day.hour, day.minute) = (full, minute)
                    at.length += t.range.length
                }
            }
            return (at, TextDetail(kind: .date, value: text.substring(with: at), day: day))
        }
    }

    // MARK: - Addresses

    /// The line with the town: a postcode and a name, or the other way round.
    private static let town = TextRule(
        "^(?:(?:(?:[A-Z]{1,2}-)?\\d{5} \\p{Lu}[\\p{L}.' /-]{2,40}|\\d{4}(?: [A-Z]{2})? \\p{Lu}[\\p{L}.' /-]{2,40}" // Berlin, Paris, Madrid; Wien, Amsterdam
            + "|\\p{Lu}[\\p{L}.' -]{2,40},? [A-Z]{2} \\d{5}(?:-\\d{4})?" // Springfield, IL 62704
            + "|(?:\\p{Lu}[\\p{L}.' -]{2,40},? )?[A-Z]{1,2}\\d[A-Z\\d]? \\d[A-Z]{2}" // London SW1A 1AA
            + "|\\p{Lu}[\\p{L}.' -]{2,40}(?: ?[-–,] ?| )\\d{3} ?\\d{3})(?:,? \\p{Lu}[\\p{L} ]{3,25})?)$" // Bengaluru - 560 001
    )

    /// The line above it, or the part before it: a street with a house number.
    private static let street = TextRule(
        "^(?:\\p{Lu}[\\p{L}\\d.' -]{2,40} \\d{1,4} ?[a-zA-Z]?(?:[-/ ]{1,3}\\d{1,4})?|\\d{1,5}[a-zA-Z]?(?:[-/]\\d{1,5})?,? (?:\\p{Lu}|\\d{1,3}(?:st|nd|rd|th))[\\p{L}\\d.', /#-]{2,60})$"
    )

    /// A town alone could be anything; with a street before it, it is an address.
    private static func addresses(_ text: String) -> [(NSRange, String)] {
        var out: [(NSRange, String)] = [], at = 0
        var above: (at: Int, line: String)?
        for raw in text.split(separator: "\n", omittingEmptySubsequences: false) {
            let line = raw.trimmingCharacters(in: .whitespaces), start = at + raw.prefix { $0.isWhitespace }.utf16.count, end = start + line.utf16.count
            let isTown = town.fits(line)
            let isWhole = line.indices.contains { i in
                (line[i] == "," || line[i] == "·") && town.fits(line[line.index(after: i)...].trimmingCharacters(in: .whitespaces)) && street.fits(line[..<i].trimmingCharacters(in: .whitespaces))
            }
            if isWhole {
                out.append((NSRange(location: start, length: end - start), line))
            } else if isTown, let above, street.fits(above.line) {
                out.append((NSRange(location: above.at, length: end - above.at), above.line + ", " + line))
            }
            var bare = line
            while bare.last == "," { bare.removeLast() }
            above = line.isEmpty ? nil : (start, bare)
            at += raw.utf16.count + 1
        }
        return out
    }
}

/// A regular expression that is right for certain: it is one of ours.
private struct TextRule {
    private let rule: NSRegularExpression

    init(_ pattern: String) { rule = try! NSRegularExpression(pattern: pattern) }

    func all(_ text: NSString) -> [NSTextCheckingResult] { rule.matches(in: text as String, range: NSRange(location: 0, length: text.length)) }

    func fits(_ text: String) -> Bool { rule.firstMatch(in: text, range: NSRange(location: 0, length: text.utf16.count)) != nil }
}

private extension NSTextCheckingResult {
    /// What stood in the brackets number [i]; empty if they weren't needed.
    func part(_ i: Int, _ text: NSString) -> String { range(at: i).location == NSNotFound ? "" : text.substring(with: range(at: i)) }
}

private extension String {
    /// Digits of any writing as a number.
    var asNumber: Int { reduce(0) { $0 * 10 + ($1.wholeNumberValue ?? 0) } }
}
