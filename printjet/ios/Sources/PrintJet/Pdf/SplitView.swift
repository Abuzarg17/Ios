import PDFKit
import SwiftUI

/// Split: takes pages out of a PDF, or cuts it into several files.
struct SplitView: View {
    @StateObject private var files = PdfFiles(single: true)
    @StateObject private var job = ToolJob()
    @State private var start: ToolStart
    @State private var source: PickSource?
    @State private var choice = SplitChoice()
    @State private var leave = false
    @State private var asking = false

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if let file = files.files.first { frame(file) } else {
                ToolStartView(tool: .split, title: "Split PDF", message: "Take pages out of a PDF, or cut it into several files.") { files.add($0) }
            }
        }
        .opensPdfs(files)
        .picksFiles($source, kinds: Tool.split.takes) { files.add($0) }
        // Not before: the other file may need a password that nobody knows.
        .onChange(of: files.files.first?.id) { choice = SplitChoice(by: choice.by) }
        .task {
            files.add(start.files)
            start.files = []
        }
    }

    private func frame(_ file: OpenPdf) -> some View {
        let count = file.pages, groups = choice.groups(count), docs = files.docs
        let every = choice.isEveryPage(count)
        return ToolFrame(
            job: job, keeping: Keeping(from: docs), ready: count > 1 && (every || !groups.isEmpty),
            summary: count < 2 ? "1 page" : every ? "Every page a file" : groups.isEmpty ? "Not cut yet" : groups.count == 1 ? "1 new file" : "\(groups.count) new files",
            detail: file.hadPassword ? "New files have no password" : every ? "\(count) new files" : groups.isEmpty ? nil : pages(groups.reduce(0) { $0 + $1.count }),
            canPrint: groups.count == 1, doing: "Splitting the file", make: { try await make(file) },
            onKept: { new in
                // What was read from receipts goes along with their pages.
                if let from = docs.first { Library.shared.attempt { for (doc, pages) in zip(new, every ? (0..<count).map { [$0] } : groups) { try $0.follow(from, to: doc, pages: pages) } } }
                if leave && (choice.holdsAll(count) || every) { Library.shared.delete(docs) }
            }
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    Card {
                        ChosenPdf(file: file) { source = .library }
                        if count > 1 && !docs.isEmpty {
                            Divider().padding(.leading, 16)
                            OriginalsToggle(docs: docs, isOn: $leave, all: choice.holdsAll(count) || every)
                        }
                    }
                    if count > 1 {
                        Picker("How to split", selection: $choice.by) {
                            Text("Take out pages").tag(SplitChoice.By.pages)
                            Text("By ranges").tag(SplitChoice.By.ranges)
                        }
                        .pickerStyle(.segmented)
                    }
                    ToolHint(count < 2 ? "This PDF has only one page, so there is nothing to split."
                        : choice.by == .ranges ? "Tap the line between two pages to cut there. Tap it again to join them."
                        : "Tap the pages to take out. If you choose none, every page becomes a file.")
                    if count > 1 { if choice.by == .ranges { cutting(file) } else { picking(file) } }
                }
                .padding(16)
            }
        }
        .navigationTitle("Split PDF")
        .navigationBarTitleDisplayMode(.inline)
        .asksBeforeLeaving((!choice.picked.isEmpty || !choice.cuts.isEmpty) && !job.saved)
        .sensoryFeedback(.selection, trigger: choice)
        .unsaves(job, choice)
        .unsaves(job, file.id)
    }

    private func pages(_ n: Int) -> String { n == 1 ? "1 page" : "\(n) pages" }

    private static let columns = [GridItem(.adaptive(minimum: 100), spacing: 12)]

    @ViewBuilder
    private func picking(_ file: OpenPdf) -> some View {
        HStack {
            Text(choice.picked.isEmpty ? "No pages chosen" : "\(choice.picked.count) of \(file.pages) chosen").font(.subheadline.weight(.semibold))
            Spacer()
            Button("All") { choice.picked = Set(0..<file.pages) }.disabled(choice.picked.count == file.pages)
            Button("None") { choice.picked = [] }.disabled(choice.picked.isEmpty).padding(.leading, 12)
        }
        .font(.subheadline.weight(.semibold))
        Toggle("A file for each page", isOn: $choice.separate).disabled(choice.picked.count < 2)
        LazyVGrid(columns: Self.columns, spacing: 14) {
            ForEach(0..<file.pages, id: \.self) { i in
                let on = choice.picked.contains(i)
                Button { choice.tap(i) } label: {
                    VStack(spacing: 6) {
                        PdfThumb(doc: file.doc, index: i)
                            .aspectRatio(0.75, contentMode: .fit)
                            .padding(6)
                            .background(on ? Color.brand.opacity(0.14) : Color.card, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                            .overlay { if on { RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(Color.brand, lineWidth: 2) } }
                            .overlay(alignment: .topTrailing) { if on { Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(.white, Color.brand).font(.title3).padding(8) } }
                        Text("\(i + 1)").font(.caption.weight(.semibold)).monospacedDigit().foregroundStyle(.secondary)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Page \(i + 1)")
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }

    private func cutting(_ file: OpenPdf) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            ForEach(Array(SplitChoice.ranges(file.pages, choice.cuts).enumerated()), id: \.element) { i, part in
                (Text("File \(i + 1)  ").font(.subheadline.weight(.semibold)) + Text(part.count == 1 ? "Page \(part[0] + 1)" : "Pages \(part[0] + 1)–\(part[part.count - 1] + 1)").font(.subheadline).foregroundStyle(.secondary))
                    .accessibilityAddTraits(.isHeader)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 0)], spacing: 14) {
                    ForEach(part, id: \.self) { page in cutPage(file, page) }
                }
            }
        }
    }

    /// A page with the line after it, where a tap cuts the file or joins it again; none after the last page.
    private func cutPage(_ file: OpenPdf, _ page: Int) -> some View {
        let last = page == file.pages - 1, cut = choice.cuts.contains(page + 1)
        return VStack(spacing: 6) {
            PdfThumb(doc: file.doc, index: page).aspectRatio(0.75, contentMode: .fit).padding(6).background(Color.card, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            Text("\(page + 1)").font(.caption.weight(.semibold)).monospacedDigit().foregroundStyle(.secondary)
        }
        .accessibilityElement()
        .accessibilityLabel("Page \(page + 1)")
        .padding(.trailing, 24)
        .overlay(alignment: .trailing) {
            if !last {
                Button { choice.tap(page + 1) } label: {
                    ZStack {
                        Line().stroke(cut ? Color.brand : Color(uiColor: .tertiaryLabel), style: StrokeStyle(lineWidth: cut ? 3 : 1.5, dash: cut ? [] : [4, 4]))
                        if cut { Image(systemName: "scissors").font(.caption.weight(.bold)).foregroundStyle(.white).frame(width: 24, height: 24).background(Color.brand, in: Circle()) }
                    }
                    .frame(width: 24)
                    // Wider than the space it stands in, for the finger.
                    .padding(.leading, 20)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Cut after page \(page + 1)")
                .accessibilityAddTraits(cut ? .isSelected : [])
            }
        }
    }

    private struct Line: Shape {
        func path(in rect: CGRect) -> Path {
            Path { p in
                p.move(to: CGPoint(x: rect.midX, y: rect.minY))
                p.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
            }
        }
    }

    private func make(_ file: OpenPdf) async throws -> [URL] {
        let groups = choice.isEveryPage(file.pages) ? (0..<file.pages).map { [$0] } : choice.groups(file.pages)
        let dir = ToolFolder.new(), doc = file.doc, job = job
        let out = PdfNames.split(file.name, groups).map { dir.appendingPathComponent($0 + ".pdf") }
        try await aside {
            do {
                let whole = try PdfFile.raw(doc)
                for (i, pages) in groups.enumerated() {
                    try Task.checkCancellation()
                    try autoreleasepool { try PdfFile.write(PdfBinder.take(pages, from: whole), to: out[i]) }
                    job.far(Double(i + 1) / Double(groups.count))
                }
            } catch {
                // Some without the others are of no use.
                try? FileManager.default.removeItem(at: dir)
                throw error
            }
        }
        return out
    }
}
