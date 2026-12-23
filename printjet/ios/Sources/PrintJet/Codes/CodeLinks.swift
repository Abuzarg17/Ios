import Foundation

/// A web address in a code's text: where it stands, and what opens.
struct CodeLink: Equatable {
    var place: Range<String.Index>
    var url: String
    /// The site's name as it is sent: what really opens, whatever stands before an @.
    var site: String
}

/// The text of a code as it is shown, and the web addresses in it. A code can come from anybody.
enum CodeLinks {
    /**
     [text] without what could make an address look like another one: the unseen signs that turn the
     direction of writing, and letters of several scripts in a site's name (a Cyrillic "a" in
     "bank.com"), which stands here in the form that browsers send, "xn--...".
     */
    static func shown(_ text: String) -> String {
        var plain = String(String.UnicodeScalarView(text.unicodeScalars.filter { !turns($0) }))
        for word in words(plain).reversed() where url(String(plain[word])) != nil {
            let all = String(plain[word]), site = site(all), name = String(all[site])
            if CodeScript.isMixed(name), let sent = CodeSite.ascii(name) { plain.replaceSubrange(word, with: all.replacingCharacters(in: site, with: sent)) }
        }
        return plain
    }

    private static func turns(_ s: Unicode.Scalar) -> Bool {
        (0x202A...0x202E).contains(s.value) || (0x2066...0x2069).contains(s.value) || [0x200E, 0x200F, 0x061C].contains(s.value)
    }

    /// The words that are web addresses: with http or https, or like "example.com/a", which gets the https:// that it needs to open.
    static func find(_ text: String) -> [CodeLink] {
        words(text).compactMap { place in url(String(text[place])).map { CodeLink(place: place, url: $0.url, site: $0.site) } }
    }

    /// Where the words of [text] are.
    private static func words(_ text: String) -> [Range<String.Index>] {
        var out: [Range<String.Index>] = [], at = text.startIndex
        let whole = text.trimmingCharacters(in: .whitespacesAndNewlines)
        while at < text.endIndex {
            if text[at].isWhitespace || "([<\"'".contains(text[at]) {
                at = text.index(after: at)
                continue
            }
            let end = text[at...].firstIndex(where: \.isWhitespace) ?? text.endIndex
            // The dot or bracket after an address belongs to the sentence around it, if there is one.
            out.append(text[at..<end].count == whole.count ? at..<end : bare(text, at..<end))
            at = end
        }
        return out
    }

    private static func bare(_ text: String, _ word: Range<String.Index>) -> Range<String.Index> {
        var w = text[word]
        func ends() -> Bool {
            guard w.count > 1, let last = w.last else { return false }
            return ".,;!'\">]".contains(last) || last == ")" && w.filter { $0 == ")" }.count > w.filter { $0 == "(" }.count
        }
        while ends() { w.removeLast() }
        return w.startIndex..<w.endIndex
    }

    private static func url(_ word: String) -> (url: String, site: String)? {
        guard word.contains(".") || word.contains("://"), word.unicodeScalars.allSatisfy({ ![.control, .format, .privateUse, .unassigned].contains($0.properties.generalCategory) }) else { return nil }
        // Browsers read a \ as a /: what stands before it would pass for the site.
        guard !word.contains("\\") else { return nil }
        let at = site(word)
        guard let name = CodeSite.ascii(String(word[at])) else { return nil }
        var address = word.replacingCharacters(in: at, with: name)
        if let end = word.range(of: "://") {
            let scheme = word[..<end.lowerBound].lowercased()
            guard scheme == "http" || scheme == "https" else { return nil }
            // In small letters: codes often write it in capitals.
            address = scheme + address.dropFirst(scheme.count)
            guard matches(name, "[A-Za-z0-9]([A-Za-z0-9._-]*[A-Za-z0-9])?\\.?") || matches(name, "\\[[0-9A-Fa-f:.]+\\]") else { return nil }
        } else {
            // "report.pdf" is the name of a file, and "1.5" a number.
            let ending = String(name.split(separator: ".").last ?? "").lowercased()
            guard matches(address, "([A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?\\.)+([A-Za-z]{2,63}|xn--[A-Za-z0-9-]+)(:[0-9]{1,5})?([/?#].*)?") || matches(address, "([0-9]{1,3}\\.){3}[0-9]{1,3}(:[0-9]{1,5})?([/?#].*)?") else { return nil }
            guard address.contains("/") || !files.contains(ending) else { return nil }
            address = "https://" + address
        }
        guard let url = URL(string: address), let host = url.host, !host.isEmpty else { return nil }
        return (address, name)
    }

    /// The endings of files that people write about; none of them is a country's or another common one of sites.
    private static let files: Set<String> = ["pdf", "doc", "docx", "docm", "dot", "dotx", "rtf", "odt", "xls", "xlsx", "xlsm", "csv", "ods", "ppt", "pptx", "odp", "txt", "html", "htm", "xml", "json",
                                             "jpg", "jpeg", "png", "gif", "heic", "webp", "bmp", "tif", "tiff", "svg", "rar", "7z", "gz", "tar", "mp3", "mp4", "wav", "avi", "mkv", "exe", "apk", "ipa", "dmg", "vcf", "ics"]

    private static func matches(_ text: String, _ pattern: String) -> Bool { text.range(of: "\\A(?:\(pattern))\\z", options: .regularExpression) != nil }

    /// Where the site's name stands in an address: after https:// and a user's name, before the port and the page.
    private static func site(_ word: String) -> Range<String.Index> {
        let from = word.range(of: "://")?.upperBound ?? word.startIndex
        var end = word[from...].firstIndex { "/?#".contains($0) } ?? word.endIndex
        let start = word[from..<end].lastIndex(of: "@").map { word.index(after: $0) } ?? from
        if let port = word[start..<end].range(of: ":[0-9]*$", options: .regularExpression), word[start..<port.lowerBound].last != ":" { end = port.lowerBound }
        return start..<end
    }
}

/// The name of a site as it is sent: letters outside a to z in the "xn--" form (RFC 3492).
enum CodeSite {
    /// nil if it can't be a site's name.
    static func ascii(_ site: String) -> String? {
        if site.unicodeScalars.allSatisfy(\.isASCII) { return site }
        var parts: [String] = []
        for part in site.precomposedStringWithCompatibilityMapping.lowercased().precomposedStringWithCanonicalMapping.split(separator: ".", omittingEmptySubsequences: false) {
            let signs = Array(part.unicodeScalars)
            guard let first = signs.first, let last = signs.last, first != "-", last != "-", !isMark(first) else { return nil }
            // Signs that look like a slash or a dot have no place in a name.
            guard signs.allSatisfy({ $0 == "-" || isLetter($0) || isMark($0) }) else { return nil }
            // What is written from the right doesn't start with a number, nor stand beside letters written from the left.
            if signs.contains(where: CodeScript.isFromRight), !CodeScript.isFromRight(first) || signs.contains(where: { $0.properties.isAlphabetic && !CodeScript.isFromRight($0) && !isMark($0) }) { return nil }
            let sent = signs.allSatisfy(\.isASCII) ? String(part) : punycode(signs.map(\.value)).map { "xn--" + $0 }
            guard let sent, sent.count <= 63 else { return nil }
            parts.append(sent)
        }
        let name = parts.joined(separator: ".")
        // It may have been made of other signs that become ordinary letters: they would pass for another site.
        return name.count <= 253 ? name : nil
    }

    private static func isLetter(_ s: Unicode.Scalar) -> Bool { [.lowercaseLetter, .otherLetter, .modifierLetter, .decimalNumber].contains(s.properties.generalCategory) }
    private static func isMark(_ s: Unicode.Scalar) -> Bool { [.nonspacingMark, .spacingMark].contains(s.properties.generalCategory) }

    private static func punycode(_ input: [UInt32]) -> String? {
        let basic = input.filter { $0 < 128 }
        var out = basic.compactMap(Unicode.Scalar.init).map(Character.init), n = 128, delta = 0, bias = 72, done = basic.count
        if !basic.isEmpty { out.append("-") }
        func adapt(_ delta: Int, _ count: Int, _ first: Bool) -> Int {
            var d = first ? delta / 700 : delta / 2, k = 0
            d += d / count
            while d > 455 {
                d /= 35
                k += 36
            }
            return k + 36 * d / (d + 38)
        }
        while done < input.count {
            guard let next = input.filter({ Int($0) >= n }).min() else { return nil }
            delta += (Int(next) - n) * (done + 1)
            n = Int(next)
            for c in input {
                if Int(c) < n { delta += 1 }
                guard Int(c) == n else { continue }
                var q = delta, k = 36
                while true {
                    let t = k <= bias ? 1 : k >= bias + 26 ? 26 : k - bias
                    if q < t { break }
                    out.append(digit(t + (q - t) % (36 - t)))
                    q = (q - t) / (36 - t)
                    k += 36
                }
                out.append(digit(q))
                bias = adapt(delta, done + 1, done == basic.count)
                delta = 0
                done += 1
            }
            delta += 1
            n += 1
        }
        return String(out)
    }

    private static func digit(_ d: Int) -> Character { Character(Unicode.Scalar(UInt8(d < 26 ? 97 + d : 22 + d))) }
}

/// Which writing a letter is from, as far as it takes to tell a site's name that mixes several.
enum CodeScript: Hashable {
    case latin, greek, cyrillic, armenian, hebrew, arabic, georgian, cherokee, hangul, kana, bopomofo, han
    /// Another one: most have 128 signs in a row.
    case other(UInt32)

    static func isMixed(_ name: String) -> Bool {
        let all = Set(name.unicodeScalars.compactMap(of))
        // Written side by side in Japanese, Korean and Chinese, and not alike.
        return all.count > 1 && !all.isSubset(of: [.latin, .han, .kana, .hangul, .bopomofo])
    }

    static func isFromRight(_ s: Unicode.Scalar) -> Bool { (0x590...0x8FF).contains(s.value) || (0xFB1D...0xFDFF).contains(s.value) || (0xFE70...0xFEFF).contains(s.value) || (0x10800...0x10FFF).contains(s.value) || (0x1E800...0x1EFFF).contains(s.value) }

    /// nil for numbers, marks and the like, which belong to all.
    static func of(_ s: Unicode.Scalar) -> CodeScript? {
        guard s.properties.isAlphabetic, ![.nonspacingMark, .spacingMark, .decimalNumber].contains(s.properties.generalCategory) else { return nil }
        switch s.value {
        case 0x41...0x24F, 0x250...0x2FF, 0x1D00...0x1DBF, 0x1E00...0x1EFF, 0x2C60...0x2C7F, 0xA720...0xA7FF, 0xAB30...0xAB6F, 0xFF21...0xFF5A: return .latin
        case 0x370...0x3FF, 0x1F00...0x1FFF: return .greek
        case 0x400...0x52F, 0x1C80...0x1C8F, 0x2DE0...0x2DFF, 0xA640...0xA69F: return .cyrillic
        case 0x530...0x58F: return .armenian
        case 0x590...0x5FF, 0xFB1D...0xFB4F: return .hebrew
        case 0x600...0x6FF, 0x750...0x77F, 0x870...0x8FF, 0xFB50...0xFDFF, 0xFE70...0xFEFF: return .arabic
        case 0x10A0...0x10FF, 0x1C90...0x1CBF, 0x2D00...0x2D2F: return .georgian
        case 0x13A0...0x13FF, 0xAB70...0xABBF: return .cherokee
        case 0x1100...0x11FF, 0x3130...0x318F, 0xA960...0xA97F, 0xAC00...0xD7FF: return .hangul
        // The long vowel's sign is used with both.
        case 0x30FC: return nil
        case 0x3040...0x30FF, 0x31F0...0x31FF, 0xFF66...0xFF9D: return .kana
        case 0x3100...0x312F, 0x31A0...0x31BF: return .bopomofo
        case 0x3005...0x3007, 0x3400...0x9FFF, 0xF900...0xFAFF, 0x20000...0x3FFFF: return .han
        default: return .other(s.value >> 7)
        }
    }
}
