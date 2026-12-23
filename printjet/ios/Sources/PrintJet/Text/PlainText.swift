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
        s = gone(s, "\\s+", " ")
        s = gone(s, "<br\\b[^>]*>", "\n")
        s = gone(s, "</(p|div|h[1-6]|li|tr|section|article|header|footer|blockquote|pre|table|ul|ol)\\s*>", "\n\n")
        s = gone(s, "</t[dh]\\s*>", "\t")
        s = gone(s, "<[^>]*>", "")
        // "&amp;" last: "&amp;lt;" stands for "&lt;".
        let signs = [("&nbsp;", "\u{a0}"), ("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&#39;", "'"), ("&apos;", "'"), ("&amp;", "&")]
        for (name, sign) in signs { s = s.replacingOccurrences(of: name, with: sign) }
        return gone(gone(s, "[ \\t]*\\n[ \\t]*", "\n"), "\\n{3,}", "\n\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
