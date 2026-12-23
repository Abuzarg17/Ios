import Foundation

/// One line of text found in a picture; [box] is in the picture, 0 to 1 from the top left.
struct OcrLine: Hashable {
    var text: String
    var box: CGRect
    /// 0 to 1.
    var sure: Float

    /// The lines as a text: what stands side by side in one line, and an empty line between paragraphs.
    static func text(_ lines: [OcrLine]) -> String {
        var out = "", before: CGRect?
        for line in lines {
            if let last = before {
                let apart = line.box.minY - last.maxY
                let sameLine = abs(line.box.midY - last.midY) < min(line.box.height, last.height) * 0.5 && line.box.minX > last.midX
                out += sameLine ? "\t" : apart > max(line.box.height, last.height) * 0.9 || line.box.minY < last.minY - last.height ? "\n\n" : "\n"
            }
            out += line.text
            before = line.box
        }
        return out
    }
}

/// The words of a web page's file.
enum HtmlText {
    static func plain(_ html: String) -> String {
        func gone(_ s: String, _ pattern: String, _ with: String) -> String { s.replacingOccurrences(of: pattern, with: with, options: [.regularExpression, .caseInsensitive]) }
        var s = gone(html, "(?s)<(script|style|head|template)\\b.*?</\\1\\s*>|<!--.*?-->", "")
        // The lines of <pre> are lines; elsewhere a new line in the file is only a space.
        s = s.replacing(#/(?is)<pre\b.*?</pre\s*>/#) { $0.output.replacingOccurrences(of: "\n", with: "<br>") }
        s = gone(s, "\\s+", " ")
        s = gone(s, "<br\\b[^>]*>", "\n")
        s = gone(s, "</(p|div|h[1-6]|li|tr|section|article|header|footer|blockquote|pre|table|ul|ol)\\s*>", "\n\n")
        s = gone(s, "</t[dh]\\s*>", "\t")
        s = gone(s, "<[^>]*>", "")
        // Each once: "&amp;lt;" stands for "&lt;".
        s = s.replacing(#/&(#[xX]?[0-9A-Fa-f]+|[A-Za-z][A-Za-z0-9]*);/#) { sign(String($0.output.1)) ?? String($0.output.0) }
        return gone(gone(s, "[ \\t]*\\n[ \\t]*", "\n"), "\\n{3,}", "\n\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// What "eacute", "#233" or "#xe9" stands for; nil if that isn't known.
    private static func sign(_ name: String) -> String? {
        guard name.hasPrefix("#") else { return signs[name] }
        let number = name.dropFirst(), hex = number.lowercased().hasPrefix("x")
        return UInt32(hex ? number.dropFirst() : number, radix: hex ? 16 : 10).flatMap(Unicode.Scalar.init).flatMap { $0.value == 0 ? nil : String($0) }
    }

    private static let signs: [String: String] = {
        // Those of Western European writing, in the order of their numbers from 160 on.
        let latin = "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest "
            + "Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig "
            + "agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"
        var all = ["lt": "<", "gt": ">", "quot": "\"", "apos": "'", "amp": "&", "ndash": "–", "mdash": "—", "lsquo": "‘", "rsquo": "’", "sbquo": "‚", "ldquo": "“", "rdquo": "”", "bdquo": "„",
                   "lsaquo": "‹", "rsaquo": "›", "hellip": "…", "bull": "•", "euro": "€", "trade": "™", "dagger": "†", "permil": "‰", "minus": "−", "ne": "≠", "le": "≤", "ge": "≥",
                   "larr": "←", "rarr": "→", "OElig": "Œ", "oelig": "œ", "Scaron": "Š", "scaron": "š", "Yuml": "Ÿ", "ensp": "\u{2002}", "emsp": "\u{2003}", "thinsp": "\u{2009}", "zwj": "\u{200d}", "zwnj": "\u{200c}"]
        for (i, name) in latin.split(separator: " ").enumerated() { all[String(name)] = String(Unicode.Scalar(UInt8(160 + i))) }
        return all
    }()
}
