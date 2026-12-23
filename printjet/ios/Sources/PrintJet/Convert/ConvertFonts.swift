import Foundation

/**
 The fonts that the pages of a PDF are written in, as the PDF itself describes them. PDFKit tells only
 those that the iPhone has, and puts another in the place of every font that a PDF brings along: what
 is bold is lost then. The reading is Edit PDF's (Edit/EditContent.swift). Off the main thread.
 */
final class ConvertFonts {
    /// What stands in one font, in the page's own points, which count from the bottom left.
    struct Run {
        /// Where its baseline begins, and which way it goes from there: as long as 1.
        var at: CGPoint
        var way: CGPoint
        var long: Double
        /// How large its letters are.
        var size: Double
        var name: String
        var bold: Bool
    }

    /// The runs of one page.
    struct Page {
        private let runs: [Run]
        /// Which runs are near this height.
        private var near: [Int: [Int]] = [:]
        private static let step = 24.0

        init(_ runs: [Run]) {
            self.runs = runs
            for (i, r) in runs.enumerated() {
                let ends = [r.at.y, r.at.y + r.way.y * r.long]
                guard let low = ends.min(), let high = ends.max(), abs(low) < 1e5, abs(high) < 1e5, r.size < 1e4 else { continue }
                for n in Int(((low - r.size) / Self.step).rounded(.down))...Int(((high + r.size) / Self.step).rounded(.down)) { near[n, default: []].append(i) }
            }
        }

        /// The run that the word in [box] stands in.
        func run(at box: CGRect) -> Run? {
            guard abs(box.midY) < 1e5 else { return nil }
            var best: (run: Run, far: Double)?
            for i in near[Int((box.midY / Self.step).rounded(.down))] ?? [] {
                let r = runs[i], x = box.midX - r.at.x, y = box.midY - r.at.y, along = x * r.way.x + y * r.way.y, above = y * r.way.x - x * r.way.y
                // The middle of the box around letters is about a third of their size above the line they stand on.
                let beside = max(0, -along, along - r.long), off = abs(above - r.size * 0.35)
                // What is drawn later stands over the earlier.
                if off < r.size * 0.6, beside < r.size * 0.5, off + beside <= best?.far ?? .infinity { best = (r, off + beside) }
            }
            return best?.run
        }
    }

    private let pdf: PdfRaw
    private let measure: EditContent.Measure
    private let pages: [(number: Int, dict: [String: PdfObject])]
    /// A drawing with more than this in it, such as a map, takes longer to read than its bold letters are worth.
    private static let most = 6 << 20

    /// Nil if the PDF isn't as it should be. [measure]: as for EditPdfFont.
    init?(_ file: PdfRaw?, pages count: Int, measure: @escaping EditContent.Measure) {
        guard let file, case let all = file.pages(), all.count == count else { return nil }
        (pdf, self.measure, pages) = (file, measure, all)
    }

    /// The fonts of page [n], counted from 0; nil if what it draws can't be read.
    func page(_ n: Int) throws -> Page? {
        guard pages.indices.contains(n) else { return nil }
        let (number, dict) = pages[n]
        guard pdf.streams(dict).reduce(0, { $0 + (pdf[$1].stream?.count ?? 0) }) <= Self.most else { return nil }
        // With what it has from those above it.
        pdf[number].dict = dict
        let content: EditContent
        do { content = try EditContent(pdf, number, page: n, measure: measure) } catch let stop as CancellationError { throw stop } catch { return nil }
        let place = pdf.place(dict).fromScreen, usual = Self.usualStem(content.written)
        func own(_ p: CGPoint) -> CGPoint { let q = place(p.x, p.y); return CGPoint(x: q.x, y: q.y) }
        return Page(content.written.map { w in
            let at = own(w.at), to = own(CGPoint(x: w.at.x + cos(w.angle * .pi / 180), y: w.at.y + sin(w.angle * .pi / 180)))
            return Run(at: at, way: CGPoint(x: to.x - at.x, y: to.y - at.y), long: hypot(w.end.x - w.at.x, w.end.y - w.at.y), size: w.size, name: w.font.name, bold: w.isThick || Self.isBold(w.font, usual))
        })
    }

    // MARK: - Bold

    /// How thick the strokes of most of the page's text are.
    private static func usualStem(_ all: [EditContent.Written]) -> Double {
        var long: [Double: Double] = [:]
        for w in all { long[w.font.stem, default: 0] += hypot(w.end.x - w.at.x, w.end.y - w.at.y) }
        return long.max { $0.value < $1.value }?.key ?? 0
    }

    /// Some fonts lose their names on the way, "F1" or "CIDFont+F2". Then strokes much thicker than those of the
    /// other letters tell; the numbers of some programs mean nothing, and are too large.
    private static func isBold(_ font: EditPdfFont, _ usual: Double) -> Bool {
        font.bold || !font.isTold && (100...220).contains(font.stem) && usual > 0 && font.stem >= usual * 1.3
    }
}

/// How large letters are, from what the PDF says and from the boxes around them.
struct ConvertSizes {
    /// How high the box around letters is, for letters of size 1.
    private static let height = 1.15
    /// The same for most words here, by the sizes PDFKit says. Some PDFs write large letters with a small font, and only make them larger.
    private let usual: Double

    /// [all]: how high the box around each word is, along its line, and the size PDFKit says; 0 if it says none.
    init(_ all: [(high: Double, said: Double)]) {
        let ratios = all.filter { $0.said > 0 }.map { $0.high / $0.said }.sorted()
        usual = ratios.isEmpty ? Self.height : ratios[ratios.count / 2]
    }

    /// [drawn]: the size as the page draws them, if that is known.
    func size(high: Double, said: Double, drawn: Double?) -> Double {
        // Few fonts count in units of their own, so that their size says nothing.
        if let drawn, drawn > 0, 0.8...2.2 ~= high / drawn { return drawn }
        let ratio = said > 0 ? high / said : 0
        guard ratio > usual * 0.6, ratio < usual * 1.6 else { return high / Self.height }
        return said * (0.9...1.6 ~= usual ? 1 : usual / Self.height)
    }
}
