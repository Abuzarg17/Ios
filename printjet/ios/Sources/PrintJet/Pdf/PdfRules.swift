import Foundation

/// How a file is being split.
struct SplitChoice: Equatable {
    enum By { case pages, ranges, each }

    var by = By.pages
    /// Pages are counted from 0.
    var picked: Set<Int> = []
    /// Before each of these a new file begins.
    var cuts: Set<Int> = []
    var separate = false

    /// The pages of each new file.
    func groups(_ count: Int) -> [[Int]] {
        switch by {
        case .pages:
            let p = picked.filter { $0 < count }.sorted()
            return p.isEmpty ? [] : separate ? p.map { [$0] } : [p]
        case .ranges:
            // One range is the whole file: nothing to split yet.
            let r = Self.ranges(count, cuts)
            return r.count > 1 ? r : []
        case .each: return (0..<count).map { [$0] }
        }
    }

    /// A page tapped: picked or not; or the line before it: the start of a new file, or not.
    mutating func tap(_ page: Int) {
        switch by {
        case .pages: picked.formSymmetricDifference([page])
        case .ranges: if page > 0 { cuts.formSymmetricDifference([page]) }
        case .each: break
        }
    }

    /// The new files together hold every page: then the original isn't needed any more.
    func holdsAll(_ count: Int) -> Bool { by != .pages || (0..<count).allSatisfy(picked.contains) }

    /// "Take out pages" with none picked: every page becomes a file, once the user has said so.
    func isEveryPage(_ count: Int) -> Bool { by == .pages && picked.isEmpty && count > 1 }

    /// The page groups when a file is cut before each page in [cuts]: cuts at 2 and 5 of 7 pages give 0-1, 2-4 and 5-6.
    static func ranges(_ count: Int, _ cuts: Set<Int>) -> [[Int]] {
        let starts = (cuts.filter { (1..<count).contains($0) } + [0]).sorted()
        return starts.enumerated().map { i, start in Array(start..<(i + 1 < starts.count ? starts[i + 1] : count)) }
    }
}

/// Names for what the PDF tools make, without ".pdf".
enum PdfNames {
    /// The ending stays whole, however long the name: it tells the files apart.
    static func of(_ name: String, _ ending: String) -> String { LibraryStore.clean(name, ending: " \(ending)") }

    static func split(_ name: String, _ groups: [[Int]]) -> [String] {
        groups.map { g in
            let run = g.count > 1 && g.last! - g.first! == g.count - 1
            return of(name, g.count == 1 ? "page \(g[0] + 1)" : run ? "pages \(g.first! + 1)-\(g.last! + 1)" : "\(g.count) pages")
        }
    }
}

enum PdfPassword {
    /// Why [password] can't be used, or nil. Letters, digits and signs of an English keyboard only:
    /// other apps turn anything else into bytes in their own ways, and the file wouldn't open there.
    static func problem(_ password: String, _ again: String) -> String? {
        if password.isEmpty { return "Enter a password." }
        if !password.unicodeScalars.allSatisfy({ (32...126).contains($0.value) }) { return "Use English letters, numbers and signs." }
        return password == again ? nil : "The passwords don't match."
    }
}
