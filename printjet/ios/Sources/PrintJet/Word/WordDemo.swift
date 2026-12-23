import SwiftUI
import PDFKit

/**
 Screenshot mode only (`-PJScreen word-checks`): the converter's checks (WordChecks, the same as
 Tests/run-word-checks.sh) run on the iPhone simulator, then the sample notice is converted with
 WebKit and the PDF measured, so a screenshot shows whether the pages come out as Word lays them:
 paper size, text column edges, header, footer and its page count. Not reachable in normal use.
 */
struct WordChecksScreen: View {
    struct Line: Identifiable {
        let id = UUID()
        let name: String
        let ok: Bool
        let detail: String
    }

    @State private var lines: [Line] = []
    @State private var summary = "Running…"

    var body: some View {
        NavigationStack {
            List {
                Section("Word to PDF on this iPhone") {
                    Text(summary).font(.footnote.monospaced())
                }
                Section("Checks") {
                    ForEach(lines) { line in
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: line.ok ? "checkmark.circle.fill" : "xmark.octagon.fill")
                                .foregroundStyle(line.ok ? Color.ok : Color.red)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(line.name).font(.footnote.weight(.semibold))
                                if !line.detail.isEmpty {
                                    Text(line.detail).font(.caption2.monospaced()).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Word checks")
            .navigationBarTitleDisplayMode(.inline)
        }
        .task { await run() }
    }

    private func run() async {
        let checks = await withCheckedContinuation { (c: CheckedContinuation<[WordChecks.Result], Never>) in
            let t = Thread { c.resume(returning: WordChecks.run()) }
            t.stackSize = 16 << 20
            t.start()
        }
        let failed = checks.filter { !$0.passed }
        var out: [Line] = failed.map { Line(name: $0.name, ok: false, detail: $0.detail) }
        let files = WordFonts.allFiles + ["layout.js", "OFL-PJClassic.txt", "OFL-PJOfficeSans.txt", "OFL-PJOfficeSerif.txt"]
        let missing = files.filter { WordBundle.url($0) == nil }
        out.append(Line(name: "Fonts, their licences and layout.js are in the app", ok: missing.isEmpty,
                        detail: missing.isEmpty ? "\(files.count) files" : "missing " + missing.joined(separator: ", ")))

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PrintJetWordChecks", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let docx = dir.appendingPathComponent("notice.docx")
        let pdfURL = dir.appendingPathComponent("notice.pdf")
        var info = ""
        do {
            try WordSamples.demo().write(to: docx)
            let started = Date()
            let engine = WordToPdf()
            let result = try await engine.convert(docx, kind: .docx, options: WordOptions(), to: pdfURL)
            let seconds = Date().timeIntervalSince(started)
            info = String(format: "%d pages in %.1f s\n", result.pages, seconds) + result.diagnostics
            out += Self.measure(pdfURL)
        } catch {
            out.append(Line(name: "Convert the sample notice", ok: false, detail: error.localizedDescription))
        }
        out += await Self.borderProbe(in: dir)
        out.append(Line(name: "\(checks.count - failed.count) of \(checks.count) converter checks passed", ok: failed.isEmpty, detail: ""))
        lines = out
        let bad = out.filter { !$0.ok }.count
        summary = (bad == 0 ? "All passed" : "\(bad) failed") + "\n" + info
    }

    /// Thin lines as WebKit prints them: the same blocks with and without thickensThinLines.
    static func borderProbe(in dir: URL) async -> [Line] {
        let blocks: [(String, String)] = [
            ("Probe A collapsed 0.5pt", "<table style=\"border-collapse:collapse;width:300pt\"><tr><td style=\"border:0.5pt solid #000\">a</td><td style=\"border:0.5pt solid #000\">b</td></tr></table>"),
            ("Probe B collapsed 0.75pt", "<table style=\"border-collapse:collapse;width:300pt\"><tr><td style=\"border:0.75pt solid #000\">a</td><td style=\"border:0.75pt solid #000\">b</td></tr></table>"),
            ("Probe C collapsed 1.5pt", "<table style=\"border-collapse:collapse;width:300pt\"><tr><td style=\"border:1.5pt solid #000\">a</td><td style=\"border:1.5pt solid #000\">b</td></tr></table>"),
            ("Probe D separate 0.5pt", "<table style=\"border-collapse:separate;border-spacing:0;width:300pt\"><tr><td style=\"border:0.5pt solid #000\">a</td><td style=\"border:0.5pt solid #000\">b</td></tr></table>"),
            ("Probe E block 0.5pt", "<div style=\"border-top:0.5pt solid #000;border-bottom:0.5pt solid #000;width:300pt;height:12pt\"></div>"),
            ("Probe F block 1.5pt", "<div style=\"border-top:1.5pt solid #000;border-bottom:1.5pt solid #000;width:300pt;height:12pt\"></div>"),
        ]
        var html = "<!DOCTYPE html><html><head><title>Probe</title></head><body>"
        for (label, block) in blocks { html += "<p style=\"margin:0 0 6pt 0\">\(label)</p>\(block)<p style=\"margin:0 0 18pt 0\">&nbsp;</p>" }
        html += "</body></html>"
        let source = dir.appendingPathComponent("probe.html")
        var out: [Line] = []
        do { try html.write(to: source, atomically: true, encoding: .utf8) } catch { return [Line(name: "Border probe", ok: false, detail: "\(error)")] }
        for thicken in [false, true] {
            let engine = WordToPdf()
            engine.thickensThinLines = thicken
            let pdfURL = dir.appendingPathComponent(thicken ? "probe-1px.pdf" : "probe.pdf")
            do {
                _ = try await engine.convert(source, kind: .html, options: WordOptions(), to: pdfURL)
            } catch {
                out.append(Line(name: "Border probe", ok: false, detail: error.localizedDescription))
                continue
            }
            guard let pdf = PDFDocument(url: pdfURL), let page = pdf.page(at: 0) else { continue }
            var counts: [String] = []
            for (label, _) in blocks {
                guard let sel = pdf.findString(label, withOptions: []).first else { counts.append("\(label.prefix(7)) ?"); continue }
                let r = sel.bounds(for: page)
                let n = horizontalLines(page, x: r.minX + 4, width: 290, top: r.minY - 1, bottom: r.minY - 34)
                counts.append("\(label.dropFirst(6).prefix(1)) \(n)")
            }
            out.append(Line(name: thicken ? "Lines with thin borders thickened" : "Lines as WebKit draws them",
                            ok: true, detail: counts.joined(separator: ", ") + " (expect 2 each)"))
        }
        return out
    }

    /// Dark rows at least half of [width] long between [top] and [bottom] (PDF points, top > bottom),
    /// counted as lines, on the page drawn at 4 pixels per point.
    static func horizontalLines(_ page: PDFPage, x: CGFloat, width: CGFloat, top: CGFloat, bottom: CGFloat) -> Int {
        let scale: CGFloat = 4
        let box = page.bounds(for: .mediaBox)
        let w = Int(box.width * scale), h = Int(box.height * scale)
        guard let ref = page.pageRef, let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w,
                                                         space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue),
              let data = ctx.data else { return -1 }
        ctx.setFillColor(gray: 1, alpha: 1)
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        ctx.scaleBy(x: scale, y: scale)
        ctx.translateBy(x: -box.minX, y: -box.minY)
        ctx.drawPDFPage(ref)
        let px = data.bindMemory(to: UInt8.self, capacity: w * h)
        // Memory row 0 is the top of the page.
        func row(_ y: CGFloat) -> Int { min(h - 1, max(0, h - 1 - Int(((y - box.minY) * scale).rounded()))) }
        let x0 = max(0, Int((x - box.minX) * scale)), x1 = min(w, Int((x + width - box.minX) * scale))
        var lines = 0
        var inLine = false
        for r in row(top)...max(row(top), row(bottom)) {
            var dark = 0
            for c in x0..<max(x0, x1) where px[r * w + c] < 140 { dark += 1 }
            let line = dark * 2 >= (x1 - x0)
            if line && !inLine { lines += 1 }
            inLine = line
        }
        return lines
    }

    /// Where WebKit and the renderer put things on the sample's pages (A4, 1-inch margins:
    /// the text column runs from 72 to 523.3 pt; header and footer 35.4 pt from the edges).
    static func measure(_ url: URL) -> [Line] {
        guard let pdf = PDFDocument(url: url) else { return [Line(name: "Open the PDF", ok: false, detail: "")] }
        var lines: [Line] = []
        func near(_ a: CGFloat, _ b: CGFloat, _ tolerance: CGFloat) -> Bool { abs(a - b) <= tolerance }
        func f(_ v: CGFloat) -> String { String(format: "%.1f", v) }

        lines.append(Line(name: "Two pages", ok: pdf.pageCount == 2, detail: "\(pdf.pageCount) pages"))
        guard let first = pdf.page(at: 0) else { return lines }
        let box = first.bounds(for: .mediaBox)
        lines.append(Line(name: "A4 paper (595.3 × 841.9 pt)", ok: near(box.width, 595.3, 1) && near(box.height, 841.9, 1),
                          detail: "\(f(box.width)) × \(f(box.height)) pt"))
        let height = box.height

        func found(_ text: String, page index: Int) -> [CGRect] {
            guard let page = pdf.page(at: index) else { return [] }
            return pdf.findString(text, withOptions: []).compactMap { sel in
                sel.pages.contains(page) ? sel.bounds(for: page) : nil
            }
        }

        if let r = found("Class 7B", page: 0).first {
            lines.append(Line(name: "Text column starts at the left margin (72 pt)", ok: near(r.minX, 72, 2.5),
                              detail: "x \(f(r.minX)), top \(f(height - r.maxY)) pt from the top edge"))
            lines.append(Line(name: "First line at the top margin (72 pt)", ok: (height - r.maxY) > 68 && (height - r.maxY) < 84,
                              detail: "\(f(height - r.maxY)) pt"))
        } else {
            lines.append(Line(name: "Find \"Class 7B\" on page 1", ok: false, detail: ""))
        }
        if let r = found("12 March", page: 0).first {
            lines.append(Line(name: "Right tab ends at the right margin (523.3 pt)", ok: near(r.maxX, 523.3, 2.5), detail: "x \(f(r.maxX))"))
        } else {
            lines.append(Line(name: "Find \"12 March\" on page 1", ok: false, detail: ""))
        }
        for index in 0..<min(2, pdf.pageCount) {
            if let r = found("Greenfield School", page: index).first {
                lines.append(Line(name: "Header on page \(index + 1)", ok: near(r.minX, 72, 2.5) && (height - r.maxY) > 30 && (height - r.maxY) < 44,
                                  detail: "x \(f(r.minX)), top \(f(height - r.maxY))"))
            } else {
                lines.append(Line(name: "Header on page \(index + 1)", ok: false, detail: "not found"))
            }
            let label = "Page \(index + 1) of 2"
            // The footer, not the body text that mentions it: near the bottom edge.
            if let r = found(label, page: index).first(where: { $0.minY < 60 }) {
                lines.append(Line(name: "Footer \"\(label)\" centred", ok: near(r.midX, 297.65, 3) && r.minY > 30 && r.minY < 44,
                                  detail: "centre \(f(r.midX)), bottom \(f(r.minY)) pt above the edge"))
            } else {
                lines.append(Line(name: "Footer \"\(label)\"", ok: false, detail: "not found"))
            }
        }
        if let top = found("Subject", page: 0).first, let bottom = found("English", page: 0).first, let page = pdf.page(at: 0) {
            let n = horizontalLines(page, x: 80, width: 420, top: top.maxY + 6, bottom: bottom.minY - 8)
            lines.append(Line(name: "Table borders drawn", ok: n >= 4, detail: "\(n) horizontal lines (expect 5)"))
        }
        if let r = found("Term 2 notice", page: 0).first {
            lines.append(Line(name: "Header's right part at the right margin", ok: near(r.maxX, 523.3, 2.5), detail: "x \(f(r.maxX))"))
        }
        return lines
    }
}
