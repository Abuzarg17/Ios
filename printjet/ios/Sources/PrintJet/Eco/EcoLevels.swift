import Foundation

/// What the pages that weren't printed grow into; [from] is how many it takes.
enum EcoLevel: String, CaseIterable, Identifiable {
    case seed, firstLeaves, seedling, sapling, youngTree, trunk, roots, tree

    var id: String { rawValue }

    var from: Int {
        switch self {
        case .seed: 1
        case .firstLeaves: 25
        case .seedling: 100
        case .sapling: 200
        case .youngTree: 500
        case .trunk: 1000
        case .roots: 2000
        case .tree: 4000
        }
    }

    var title: String {
        switch self {
        case .seed: "Seed"
        case .firstLeaves: "First leaves"
        case .seedling: "Seedling"
        case .sapling: "Sapling"
        case .youngTree: "Young tree"
        case .trunk: "Trunk"
        case .roots: "Deep roots"
        case .tree: "Full tree"
        }
    }

    var line: String {
        switch self {
        case .seed: "Your first page without paper. This is how it starts."
        case .firstLeaves: "A small stack of paper stayed in its packet."
        case .seedling: "That would have been a fifth of a pack of paper."
        case .sapling: "Two hundred pages, and no drawer to keep them in."
        case .youngTree: "You have left a whole pack of paper unopened."
        case .trunk: "A thousand pages. This habit stands on its own now."
        case .roots: "Two thousand pages: half a small tree is still standing."
        case .tree: "Four thousand pages are about one small tree. It is yours."
        }
    }

    /// Nil before the first page.
    static func of(_ pages: Int) -> EcoLevel? { allCases.last { pages >= $0.from } }
}

/// The count, whether it goes on, and the highest level the user was told about.
struct EcoState: Equatable {
    var on = true
    private(set) var pages = 0
    private(set) var told: EcoLevel?

    init(on: Bool = true, pages: Int = 0, told: EcoLevel? = nil) { (self.on, self.pages, self.told) = (on, max(0, pages), told) }

    var level: EcoLevel? { .of(pages) }
    var next: EcoLevel? { EcoLevel.allCases.first { $0.from > pages } }

    /// A level that was reached and not told yet; the highest, if there are several.
    var news: EcoLevel? { on ? level.flatMap { $0.from > (told?.from ?? 0) ? $0 : nil } : nil }

    /// How far it is from this level to the next, from 0 to 1.
    var part: Double {
        guard let next else { return 1 }
        let from = level?.from ?? 0
        return Double(pages - from) / Double(next.from - from)
    }

    mutating func count(_ more: Int) {
        guard on, more > 0 else { return }
        let (sum, over) = pages.addingReportingOverflow(more)
        pages = over ? .max : sum
    }

    /// Never back to a lower one.
    mutating func tell(_ level: EcoLevel) { if level.from > (told?.from ?? 0) { told = level } }
}

/// Which files count, and for how many pages.
enum EcoPages {
    /// [pdf]: the pages of a PDF, if they are known. A file whose pages aren't known counts as one; an archive or a recording isn't paper.
    static func of(_ kind: DocKind, pdf: Int?) -> Int {
        switch kind {
        case .pdf: max(1, pdf ?? 1)
        case .picture, .word, .excel, .slides, .text: 1
        case .archive, .media, .other: 0
        }
    }

    /// What was shared, by the pages of the [documents] and of the files [made] of them: three pages are
    /// three as pictures, as Word or in a ZIP, and a Word file of unknown length is as long as its PDF.
    static func shared(documents: Int, made: Int) -> Int { max(documents, made) }

    /// Whether what was chosen in the iPhone's share sheet took the files elsewhere. Printing uses paper,
    /// copying makes no file, and PrintJet itself ([app], and its own part of the sheet) is where they were.
    static func leaves(_ activity: String?, app: String) -> Bool {
        guard let activity else { return true }
        let stays = ["Print", "CopyToPasteboard", "MarkupAsPDF", "AssignToContact"].map { "com.apple.UIKit.activity." + $0 }
        return !stays.contains(activity) && activity != app && !activity.hasPrefix(app + ".")
    }
}

/// Figures, as they are written.
enum EcoWords {
    private static let grams = 19.8
    private static let pagesInATree = 4000.0

    /// "1,250".
    static func number(_ n: Int) -> String {
        let digits = String(n)
        return String(digits.enumerated().flatMap { i, c -> [Character] in i > 0 && (digits.count - i) % 3 == 0 ? [",", c] : [c] })
    }

    /// "999", "1.2k", "12k", "1.2M": where there is little room. Never more than there are.
    static func short(_ n: Int) -> String {
        func of(_ unit: Int, _ name: String) -> String {
            let whole = n / unit, tenth = n % unit / (unit / 10)
            return (whole < 10 && tenth > 0 ? "\(whole).\(tenth)" : number(whole)) + name
        }
        return n < 1000 ? "\(n)" : n < 1_000_000 ? of(1000, "k") : of(1_000_000, "M")
    }

    static func pages(_ n: Int) -> String { n == 1 ? "1 page" : "\(number(n)) pages" }

    /// Under the big number.
    static func saved(_ n: Int) -> String { n == 1 ? "page didn't need paper" : "pages didn't need paper" }

    /// "2.7 kg": a sheet of A4 takes about 20 g of wood.
    static func wood(_ pages: Int) -> String {
        let g = Double(pages) * grams
        if g < 1000 { return "\(Int(g.rounded())) g" }
        let kilos = g / 1000
        return (g < 100_000 ? tenths(kilos) : number(Int(kilos.rounded()))) + " kg"
    }

    /// "0.25": 4,000 sheets are about one small tree.
    static func trees(_ pages: Int) -> String {
        let trees = Double(pages) / pagesInATree
        return pages < 400 ? fixed(trees, 100) : tenths(trees)
    }

    /// The line below the number; nil before the first page.
    static func about(_ pages: Int) -> String? {
        pages < 1 ? nil : "About \(wood(pages)) of wood" + (pages < 40 ? "" : ", or \(trees(pages)) of a small tree")
    }

    /// "15 more pages to First leaves".
    static func left(_ state: EcoState) -> String? {
        state.next.map { "\(number($0.from - state.pages)) more \($0.from - state.pages == 1 ? "page" : "pages") to \($0.title)" }
    }

    private static func tenths(_ x: Double) -> String { fixed(x, 10) }

    /// With a point on every iPhone, as all of PrintJet is in English.
    private static func fixed(_ x: Double, _ steps: Int) -> String {
        let n = Int((x * Double(steps)).rounded()), rest = String(n % steps), digits = steps == 10 ? 1 : 2
        return "\(number(n / steps))." + String(repeating: "0", count: digits - rest.count) + rest
    }
}
