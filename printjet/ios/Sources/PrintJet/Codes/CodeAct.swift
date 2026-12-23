import Foundation

/// What can be done with a code besides copying and sharing it. Everything else in a code is only text:
/// nothing is opened that isn't one of these, and nothing without a tap.
enum CodeAct: Equatable {
    case web(CodeLink)
    case call(number: String)
    case write(address: String, subject: String, body: String)
    case message(number: String, body: String)
    case map(latitude: Double, longitude: Double)
    /// An app can't join a Wi-Fi without a right that a copy signed for free doesn't have: its name and password are to be copied.
    case wifi(CodeWifi)

    /// [text] as it is shown (CodeLinks.shown).
    static func find(_ text: String) -> [CodeAct] {
        let line = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let wifi = CodeWifi(line) { return [.wifi(wifi)] }
        if let colon = line.firstIndex(of: ":"), line.unicodeScalars.allSatisfy({ ![.control, .format].contains($0.properties.generalCategory) }) {
            let rest = String(line[line.index(after: colon)...])
            switch line[..<colon].lowercased() {
            case "tel": return number(rest).map { [.call(number: $0)] } ?? []
            case "sms", "smsto": return sms(rest).map { [$0] } ?? []
            case "mailto": return mail(rest).map { [$0] } ?? []
            case "geo": return place(rest).map { [$0] } ?? []
            default: break
            }
        }
        var seen: Set<String> = []
        return CodeLinks.find(text).filter { seen.insert($0.url).inserted }.prefix(most).map(CodeAct.web)
    }

    /// More addresses than this are left as text, underlined.
    private static let most = 5

    /// What opens; nil for a Wi-Fi.
    var url: URL? {
        func packed(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: Self.plain) ?? "" }
        switch self {
        case .web(let link): return URL(string: link.url)
        case .call(let number): return URL(string: "tel:\(number)")
        case .message(let number, let body): return URL(string: "sms:\(number)" + (body.isEmpty ? "" : "&body=\(packed(body))"))
        case .write(let address, let subject, let body):
            let more = [("subject", subject), ("body", body)].filter { !$0.1.isEmpty }.map { "\($0.0)=\(packed($0.1))" }
            return URL(string: "mailto:\(address.addingPercentEncoding(withAllowedCharacters: Self.plain.union(["@", "+"])) ?? "")" + (more.isEmpty ? "" : "?" + more.joined(separator: "&")))
        case .map(let latitude, let longitude): return URL(string: "https://maps.apple.com/?ll=\(latitude),\(longitude)&q=\(latitude),\(longitude)")
        case .wifi: return nil
        }
    }

    /// A password is in it.
    var isSecret: Bool { if case .wifi(let wifi) = self { !wifi.password.isEmpty } else { false } }

    private static let plain = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    /**
     A telephone number, without the signs that only part it. None with * or #: such "numbers" change
     how a phone works, or ring somebody else. None with a comma: more would be dialled after it.
     */
    private static func number(_ text: String) -> String? {
        // "tel:+49-30-123;ext=5" and "?..." say more than the number.
        let text = text.split(separator: ";", omittingEmptySubsequences: false).first.map(String.init) ?? "", plain = text.removingPercentEncoding ?? ""
        guard plain.allSatisfy({ "0123456789+-.() ".contains($0) }) else { return nil }
        let digits = plain.filter { "0123456789+".contains($0) }
        guard digits.range(of: "\\A\\+?[0-9]{2,20}\\z", options: .regularExpression) != nil else { return nil }
        return digits
    }

    /// "sms:+49301234?body=Hello" and "SMSTO:+49301234:Hello".
    private static func sms(_ text: String) -> CodeAct? {
        let end = text.firstIndex { ":?".contains($0) } ?? text.endIndex
        guard let number = number(String(text[..<end])) else { return nil }
        guard end < text.endIndex else { return .message(number: number, body: "") }
        let rest = String(text[text.index(after: end)...])
        return .message(number: number, body: text[end] == ":" ? rest : fields(rest)["body"] ?? "")
    }

    /// One address, a subject and a text. Copies to others and files to add, which a mail link can ask for, are left out.
    private static func mail(_ text: String) -> CodeAct? {
        let end = text.firstIndex(of: "?") ?? text.endIndex
        guard let address = String(text[..<end]).removingPercentEncoding, address.range(of: "\\A[^\\s@,;:<>()\\[\\]\"\\\\?&%/]+@[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?\\z", options: .regularExpression) != nil else { return nil }
        let more = end < text.endIndex ? fields(String(text[text.index(after: end)...])) : [:]
        return .write(address: address, subject: more["subject"] ?? "", body: more["body"] ?? "")
    }

    private static func fields(_ text: String) -> [String: String] {
        var out: [String: String] = [:]
        for part in text.split(separator: "&") {
            guard let sign = part.firstIndex(of: "=") else { continue }
            let name = part[..<sign].lowercased()
            if out[name] == nil { out[name] = String(part[part.index(after: sign)...]).removingPercentEncoding }
        }
        return out
    }

    private static func place(_ text: String) -> CodeAct? {
        let numbers = text.prefix { !";?".contains($0) }.split(separator: ",", omittingEmptySubsequences: false)
        guard (2...3).contains(numbers.count), numbers.allSatisfy({ $0.range(of: "\\A-?[0-9]{1,3}(\\.[0-9]{1,15})?\\z", options: .regularExpression) != nil || $0 == numbers.last && numbers.count == 3 }),
              let latitude = Double(numbers[0]), let longitude = Double(numbers[1]), abs(latitude) <= 90, abs(longitude) <= 180 else { return nil }
        return .map(latitude: latitude, longitude: longitude)
    }
}

/// "WIFI:T:WPA;S:Home;P:secret;;"
struct CodeWifi: Equatable {
    var name: String
    /// Empty for an open one.
    var password = ""

    init(name: String, password: String = "") { (self.name, self.password) = (name, password) }

    /// nil if it isn't one, or has no name.
    init?(_ text: String) {
        guard text.prefix(5).uppercased() == "WIFI:" else { return nil }
        var fields: [String: String] = [:], part = "", key: String?, escaped = false
        for c in text.dropFirst(5) {
            if escaped {
                part.append(c)
                escaped = false
            } else if c == "\\" { escaped = true } else if c == ":", key == nil {
                key = part.uppercased()
                part = ""
            } else if c == ";" {
                if let key, fields[key] == nil { fields[key] = part }
                key = nil
                part = ""
            } else { part.append(c) }
        }
        // The last one may lack its sign.
        if let key, fields[key] == nil { fields[key] = part }
        guard let name = fields["S"].map(Self.unquoted), !name.isEmpty else { return nil }
        self.init(name: name, password: fields["T"]?.lowercased() == "nopass" ? "" : fields["P"].map(Self.unquoted) ?? "")
    }

    /// A name such as "ABCD" stands in quotation marks where it could be taken for a number of the hexadecimal kind.
    private static func unquoted(_ text: String) -> String {
        text.count > 2 && text.first == "\"" && text.last == "\"" && text.dropFirst().dropLast().allSatisfy(\.isHexDigit) ? String(text.dropFirst().dropLast()) : text
    }
}

/// Which codes of the camera count. The kinds that correct errors do at once; a bar code when two looks in a row say the same.
struct CodeWatch {
    private var unsure: String?

    /// What is to be shown now that [text] was seen.
    mutating func sees(_ text: String, sure: Bool) -> String? {
        guard !text.isEmpty else { return nil }
        if sure || text == unsure {
            unsure = nil
            return text
        }
        unsure = text
        return nil
    }

    mutating func forget() { unsure = nil }
}

/// The square codes are read in: 180 points, on a tablet 290, in the middle and 36 points higher; smaller where there isn't the room.
enum CodeFrame {
    static func square(in size: CGSize, tablet: Bool = false) -> CGRect {
        let edge = 16.0, side = max(1, min(tablet ? 290 : 180, min(size.width, size.height) - 2 * edge)), free = (size.height - side) / 2
        return CGRect(x: max(0, (size.width - side) / 2), y: max(0, min(edge, free), free - 36), width: side, height: side)
    }

    /// Whether a code seen at [box] is in [square], or hardly outside: bar codes have no height there, and hands shake.
    static func holds(_ square: CGRect, _ box: CGRect) -> Bool {
        let room = square.insetBy(dx: -square.width * 0.08, dy: -square.height * 0.08)
        return !box.isNull && room.minX <= box.minX && room.maxX >= box.maxX && room.minY <= box.minY && room.maxY >= box.maxY
    }
}
