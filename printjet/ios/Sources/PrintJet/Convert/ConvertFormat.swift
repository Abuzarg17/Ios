import Foundation

/// What a file can be turned into.
enum ConvertFormat: String, CaseIterable, Identifiable {
    case pdf, jpg, word, excel, text, slides

    var id: String { rawValue }

    var label: String {
        switch self {
        case .pdf: "PDF"
        case .jpg: "JPG"
        case .word: "Word"
        case .excel: "Excel"
        case .text: "Text"
        case .slides: "PowerPoint"
        }
    }

    /// The ending of the file it becomes.
    var ext: String {
        switch self {
        case .pdf: "pdf"
        case .jpg: "jpg"
        case .word: "docx"
        case .excel: "xlsx"
        case .text: "txt"
        case .slides: "pptx"
        }
    }

    /**
     What a file with this ending can become, itself left out, in the order in which it is offered.
     Some of a kind can become less than the others, or nothing (CSV, web pages).
     */
    static func all(from ext: String) -> [ConvertFormat] {
        switch ext.lowercased() {
        case "csv", "html", "htm", "xml", "odt", "ods", "odp": return []
        case "rtf": return [.pdf]
        default: break
        }
        return switch DocKind.of(ext) {
        case .pdf: [.text, .word, .excel, .slides, .jpg]
        case .picture: [.word, .excel, .text, .slides, .pdf]
        case .word, .excel, .slides: [.pdf, .jpg]
        case .text: [.pdf]
        case .archive, .media, .other: []
        }
    }

    /// The same for several files, each one's ending and whether it was made by scanning: only scans
    /// and pictures, which then make one document together.
    static func all(from files: [(ext: String, scanned: Bool)]) -> [ConvertFormat] {
        if files.count < 2 { return files.first.map { all(from: $0.ext) } ?? [] }
        return files.allSatisfy { DocKind.of($0.ext) == .picture || $0.scanned && $0.ext == "pdf" } ? all(from: "jpg") : []
    }

    var article: String {
        switch self {
        case .pdf: "a PDF"
        case .jpg: "a JPG picture"
        case .word: "a Word file"
        case .excel: "an Excel file"
        case .text: "a text file"
        case .slides: "a PowerPoint file"
        }
    }

    /// The endings of files that can become [to], or anything at all.
    static func endings(_ to: ConvertFormat? = nil) -> Set<String> {
        Set(DocKind.allCases.flatMap(\.extensions).filter { ext in to.map { $0.canCome(from: ext) } ?? !all(from: ext).isEmpty })
    }

    /// The kinds of files that can become this.
    var sources: Set<DocKind> { Set(Self.endings(self).map(DocKind.of)) }

    /// Whether a file with this ending can become this.
    func canCome(from ext: String) -> Bool { Self.all(from: ext).contains(self) }
}

/// How large pages become as pictures.
enum ConvertScale {
    private static let dots = 200.0
    /// Pixels along the shorter edge: at least so many, unless that takes more than [finest] to a point.
    private static let shortest = 1080.0
    private static let finest = 60.0
    /// Pixels in all: a page in the shape of A4 may have a long edge of 5000.
    private static let most = 5000.0 * 3536

    /// The long edge of what stands on a slide, and the dots an inch of a picture there: it isn't enlarged.
    static let slide = 2560.0
    static let slideDots = 144.0
    /// Points to a picture's pixel.
    static let picture = 72 / slideDots

    /**
     Pixels to a point for a page as a JPG: 200 an inch, more for a card or a label, which would be
     too small to read, and less for a poster, which wouldn't fit in the memory.
     */
    static func jpg(_ width: Double, _ height: Double) -> Double {
        let w = max(width, 1), h = max(height, 1)
        return min(max(dots / 72, min(shortest / min(w, h), finest)), (most / (w * h)).squareRoot())
    }
}

/// Pages out of files that aren't PDFs, and pages that got lost.
enum ConvertPages {
    /// The pages among the pictures in one file, of which the long edges are [edges]: small ones beside a
    /// large one are only there to be shown in lists.
    static func among(_ edges: [Int]) -> [Int] {
        let most = edges.max() ?? 0
        return edges.indices.filter { edges[$0] > 0 && edges[$0] * 3 >= most }
    }

    /// Says that pages are missing, counted from 0.
    static func missing(_ pages: [Int]) -> [String] {
        let all = pages.map { "\($0 + 1)" }
        switch all.count {
        case 0: return []
        case 1: return ["Page \(all[0]) couldn't be read and is missing."]
        case 2...12: return ["Pages \(all.dropLast().joined(separator: ", ")) and \(all[all.count - 1]) couldn't be read and are missing."]
        default: return ["\(all.count) pages couldn't be read and are missing."]
        }
    }
}

enum ConvertNames {
    /// A name for a file that is given one with a day in it: what follows the last point of "Rent
    /// 12.05.2026" isn't an ending.
    static func split(_ file: String) -> (name: String, ext: String) {
        guard let dot = file.lastIndex(of: ".") else { return (file.isEmpty ? "Document" : file, "") }
        let ext = file[file.index(after: dot)...].lowercased()
        guard DocKind.of(ext) != .other else { return (file, "") }
        let name = String(file[..<dot])
        return (name.isEmpty ? "Document" : name, ext)
    }
}
