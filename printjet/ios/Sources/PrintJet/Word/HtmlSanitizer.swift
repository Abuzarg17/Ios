import Foundation

/// A compiled regular expression (ICU syntax, as Kotlin's) with the few operations the converter needs.
struct WordRegex {
    let re: NSRegularExpression

    init(_ pattern: String) {
        // The patterns are constants in this app; a typo is a programming error caught by the checks.
        re = try! NSRegularExpression(pattern: pattern)
    }

    func replace(_ s: String, with template: String) -> String {
        re.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: template)
    }

    func matches(_ s: String) -> Bool {
        re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil
    }

    /// The whole string matches.
    func matchesWhole(_ s: String) -> Bool {
        guard let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) else { return false }
        return m.range.location == 0 && m.range.length == (s as NSString).length
    }

    /// Group [group] of the first match, or nil.
    func first(_ s: String, group: Int = 1) -> String? {
        guard let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)), group < m.numberOfRanges,
              let r = Range(m.range(at: group), in: s) else { return nil }
        return String(s[r])
    }

    func count(_ s: String) -> Int {
        re.numberOfMatches(in: s, range: NSRange(s.startIndex..., in: s))
    }
}

/**
 Makes HTML from a document safe to lay out: no scripts, frames, forms, embedded objects, style
 sheets that would restyle the whole page, event handlers or javascript: links. The page also
 forbids scripts and outside loads with its Content-Security-Policy; this is the second guard.

 One pass can leave a new tag behind ("<scr<script></script>ipt>" becomes "<script>"), so the
 passes repeat until nothing changes. If that hasn't happened after a few rounds, every tag goes.
 */
enum HtmlSanitizer {
    private static let dropWhole = WordRegex("(?is)<(script|style|iframe|frame|frameset|object|embed|applet|noscript|template|svg|math|form|textarea|select|button)\\b[^>]*>.*?</\\1\\s*>")
    private static let dropTags = WordRegex("(?is)</?(script|style|iframe|frame|frameset|object|embed|applet|link|meta|base|form|input|button|textarea|select|option|noscript|template|html|head|body|title)\\b[^>]*>")
    private static let events = WordRegex("(?i)\\s+on[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)")
    private static let jsUrls = WordRegex("(?i)(href|src|action|formaction|xlink:href)\\s*=\\s*([\"']?)\\s*(javascript|vbscript|data:text/html)[^\"'>\\s]*\\2")
    private static let comments = WordRegex("(?s)<!--.*?-->")
    private static let conditional = WordRegex("(?is)<!\\[if[^\\]]*\\]>|<!\\[endif\\]>")
    private static let anyTag = WordRegex("(?s)<[^>]*>")

    static let maxRounds = 8

    static func clean(_ html: String) -> String {
        var s = html
        for _ in 0..<maxRounds {
            let next = pass(s)
            if next == s { return s }
            s = next
        }
        // Still changing: keep the text only.
        return anyTag.replace(s, with: "").replacingOccurrences(of: "<", with: "&lt;")
    }

    private static func pass(_ html: String) -> String {
        var s = comments.replace(html, with: "")
        s = conditional.replace(s, with: "")
        s = dropWhole.replace(s, with: "")
        s = dropTags.replace(s, with: "")
        s = events.replace(s, with: "")
        s = jsUrls.replace(s, with: "$1=\"#\"")
        return s
    }
}
