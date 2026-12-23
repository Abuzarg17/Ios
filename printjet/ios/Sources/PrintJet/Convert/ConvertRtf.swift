import Foundation

/// What an RTF file has that the iPhone leaves out when it opens one.
enum ConvertRtf {
    private enum Part { case text, margin, other }

    /// In sentences, for the user.
    static func lacks(_ file: Data) -> [String] {
        let bytes = [UInt8](file), backslash = UInt8(ascii: "\\")
        var pictures = false, margins = false, tables = false
        /// What each open group is.
        var groups: [Part] = [], i = 0
        while i < bytes.count {
            switch bytes[i] {
            case UInt8(ascii: "{"): groups.append(groups.last ?? .text)
            case UInt8(ascii: "}"): _ = groups.popLast()
            case backslash:
                var end = i + 1
                while end < bytes.count, 97...122 ~= bytes[end] | 32 { end += 1 }
                if end == i + 1 {
                    // A letter by its number, or a bracket that is text.
                    if groups.last == .margin, end < bytes.count, "'{}\\".utf8.contains(bytes[end]) { margins = true }
                    i += 2
                    continue
                }
                let word = String(decoding: bytes[i + 1..<end], as: UTF8.self), from = end
                if end < bytes.count, bytes[end] == UInt8(ascii: "-") { end += 1 }
                while end < bytes.count, 48...57 ~= bytes[end] { end += 1 }
                switch word {
                case "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf": if !groups.isEmpty { groups[groups.count - 1] = .margin }
                // Small pictures in place of a list's dots.
                case "listpicture": if !groups.isEmpty { groups[groups.count - 1] = .other }
                case "pict": if groups.last == .margin { margins = true } else if groups.last != .other { pictures = true }
                case "chpgn": if groups.last == .margin { margins = true }
                case "trowd": tables = true
                // Bytes that aren't text.
                case "bin": end += min(max(0, Int(String(decoding: bytes[from..<end], as: UTF8.self)) ?? 0), bytes.count - end)
                default: break
                }
                i = end < bytes.count && bytes[end] == 32 ? end + 1 : end
                continue
            default: if bytes[i] > 32, groups.last == .margin { margins = true }
            }
            i += 1
        }
        var out: [String] = []
        if pictures || margins { out.append("Its \(pictures && margins ? "pictures, headers and footers" : pictures ? "pictures" : "headers and footers") aren't in the PDF.") }
        if tables { out.append("Its tables are there as plain text.") }
        return out
    }
}
