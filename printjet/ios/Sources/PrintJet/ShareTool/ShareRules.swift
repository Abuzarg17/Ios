import Foundation

/// A file on the Share screen; [name] is without its ending.
struct ShareItem: Equatable {
    var name: String
    var ext: String
    var size: Int64 = 0
    /// Of a PDF; 0 if it isn't known.
    var pages = 0
    /// Made of camera pages by PrintJet: it gets smaller in its own way.
    var scanned = false
    /// A PDF that opens only with a password.
    var locked = false

    var kind: DocKind { .of(ext) }
    /// What it is already, if that is one of the formats.
    var format: ConvertFormat? { ["jpg", "jpeg"].contains(ext.lowercased()) ? .jpg : ConvertFormat.allCases.first { $0.ext == ext.lowercased() } }
}

/// What is set on the Share screen; without a [format] the files stay as they are. Never print it, for the [password].
struct ShareOptions: Equatable {
    var format: ConvertFormat?
    var zip = false
    var compress = false
    var level = CompressLevel.optimal
    /// The switch for a password. The words themselves count once they are typed twice.
    var locks = false
    var password = ""
}

/// What can be done with [items], and what the choices mean for each other. [folder]: the one folder of My files they were chosen by.
struct ShareRules {
    /// Of all files that are shared, as far as it is known.
    var paper: Int { items.reduce(0) { $0 + EcoPages.of($1.kind, pdf: $1.pages) } }

    var items: [ShareItem]
    var folder: String?

    private static let order: [ConvertFormat] = [.pdf, .jpg, .word, .excel, .text, .slides]
    /// 200 MiB, as in Compress.
    private static let most: Int64 = 209_715_200

    private var pages: [ShareItem] { items.filter { $0.kind == .pdf || $0.kind == .picture } }

    /// Nothing but PDFs and pictures: only they can get smaller, or a password of their own.
    var documents: Bool { !items.isEmpty && pages.count == items.count }
    /// Some are, and choose among the formats; the others go as they are.
    var mixed: Bool { !pages.isEmpty && !documents }
    private var pictures: Bool { !items.isEmpty && items.allSatisfy { $0.kind == .picture } }

    /// Whether the chosen format is for [item] too: another kind of file can be converted alone, but not among others.
    func converts(_ item: ShareItem) -> Bool { items.count == 1 || item.kind == .pdf || item.kind == .picture }

    /// The format that all PDFs and pictures have already.
    private var own: ConvertFormat? {
        guard let first = pages.first?.format else { return nil }
        return pages.allSatisfy { $0.format == first } ? first : nil
    }

    private static func can(_ item: ShareItem, _ to: ConvertFormat) -> Bool { item.format == to || to == .jpg && item.kind == .picture || to.canCome(from: item.ext.lowercased()) }

    /// What is offered, in order. Nil is "as they are".
    var all: [ConvertFormat?] {
        let pages = pages
        if !pages.isEmpty { return (own == nil ? [nil] : []) + Self.order.filter { f in pages.allSatisfy { Self.can($0, f) } } }
        guard items.count == 1 else { return [nil] }
        return [nil] + Self.order.filter { $0 != items[0].format && Self.can(items[0], $0) }
    }

    var first: ShareOptions { ShareOptions(format: own) }

    func label(_ format: ConvertFormat?) -> String {
        if let format { return format.label }
        let endings = Set(items.map { $0.ext.uppercased() })
        return endings.count == 1 && endings != [""] ? endings.first! : items.count == 1 ? "As it is" : "As they are"
    }

    /// Whether a PDF is too big to become a smaller one. Pictures of its pages can still be small.
    var tooBig: Bool { items.contains { $0.kind == .pdf && !$0.scanned && $0.size > Self.most } }

    /// Those of [all] that go with the switches: what gets smaller is a PDF or a JPG, and only a PDF or a ZIP can have a password.
    func allowed(_ o: ShareOptions) -> [ConvertFormat?] {
        all.filter { (!o.compress || $0 == .pdf && !tooBig || $0 == .jpg) && (!o.locks || o.zip || $0 == .pdf) }
    }

    func canCompress(_ o: ShareOptions) -> Bool { documents && all.contains { $0 == .pdf || $0 == .jpg } && (!tooBig || o.format == .jpg) }

    /// Of mixed files only the PDFs would have the password, and the others would go without: there it takes a ZIP.
    func canLock(_ o: ShareOptions) -> Bool { o.zip || !mixed && all.contains(.pdf) && (o.format == .pdf || documents) }

    /// Text to paste, without a file.
    func canCopy(_ o: ShareOptions) -> Bool { !o.zip && !items.isEmpty && items.allSatisfy { o.format == .text && converts($0) || (o.format == nil || !converts($0)) && $0.kind == .text } }

    /// [o] with what doesn't fit together put right: the switch just used wins, and the format follows.
    func settle(_ o: ShareOptions) -> ShareOptions {
        var now = o
        if now.compress, !canCompress(now) { now.compress = false }
        if now.locks, !canLock(now) { now.locks = false }
        // A PDF too big to get smaller can have a password only as it is.
        if allowed(now).isEmpty { now.compress = false }
        let allowed = allowed(now)
        if !allowed.contains(now.format) { now.format = pictures && allowed.contains(.jpg) ? .jpg : allowed.first ?? nil }
        if !now.locks { now.password = "" }
        return now
    }

    /// Whether [item] is handed over as it is.
    func untouched(_ item: ShareItem, _ o: ShareOptions) -> Bool {
        !converts(item) || (o.format == nil || o.format == item.format) && !o.compress && (!o.locks || o.zip)
    }

    /// Whether a PDF loses its password on the way.
    func opened(_ o: ShareOptions) -> Bool { items.contains { $0.locked && !untouched($0, o) } && !o.locks }

    /// The name of the ZIP, without its ending.
    var zipName: String { folder ?? (items.count == 1 ? items[0].name : "PrintJet archive") }

    /// The subject of an e-mail: which app, and which files.
    func subject(_ o: ShareOptions) -> String {
        let all = "PrintJet: " + (o.zip ? zipName : items.map(\.name).joined(separator: ", "))
        return all.count > 200 ? all.prefix(199) + "…" : all
    }

    // MARK: - Sizes

    /// All bytes as they are now.
    var size: Int64 { items.reduce(0) { $0 + $1.size } }

    /// About how many bytes will be left with [level]; nil if that can't be told: pictures of a page of letters have nothing to do with the size of its PDF.
    func guess(_ o: ShareOptions, _ level: CompressLevel) -> Int64? {
        guard documents, let to = o.format, to == .pdf || to == .jpg else { return nil }
        var all: Int64 = 0
        for item in items {
            if item.kind == .picture || item.scanned {
                if to == .pdf, item.kind == .pdf { all += Int64(level.estimate(Int(item.size), pages: item.pages, scan: true)) } else {
                    // A PDF of a picture is a little heavier than the picture.
                    let part = to == .pdf ? 1.2 : 0.6
                    all += min(item.size, Int64((Double(item.size) * part * level.scale * level.scale * level.scanQuality).rounded()))
                }
            } else {
                guard to == .pdf else { return nil }
                all += Int64(level.estimate(Int(item.size), pages: item.pages, scan: false))
            }
        }
        return all
    }

    /// "−40%"; nothing for no size at all.
    static func saved(_ from: Int64, _ to: Int64) -> String { "−\(from <= 0 ? 0 : max(0, Int(((1 - Double(to) / Double(from)) * 100).rounded())))%" }

    // MARK: - Names

    /// [name], or with "_1", "_2"… before its ending if it is taken.
    static func free(_ name: String, _ taken: inout Set<String>) -> String {
        let at = name as NSString, ending = at.pathExtension.isEmpty ? "" : "." + at.pathExtension, plain = String(name.dropLast(ending.count))
        var now = name, n = 0
        while !taken.insert(now.folding(options: .caseInsensitive, locale: nil)).inserted {
            n += 1
            now = "\(plain)_\(n)\(ending)"
        }
        return now
    }

    /// "“a”, “b”, “c” and 4 more": as many as a sentence has room for.
    static func few(_ names: [String]) -> String {
        if names.count == 2 { return "“\(names[0])” and “\(names[1])”" }
        return names.prefix(3).map { "“\($0)”" }.joined(separator: ", ") + (names.count > 3 ? " and \(names.count - 3) more" : "")
    }
}
