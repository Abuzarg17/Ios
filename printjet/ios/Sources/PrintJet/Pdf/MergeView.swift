import PDFKit
import SwiftUI

/// Merge: two or more PDFs, in the order the user likes, as one.
struct MergeView: View {
    @StateObject private var files = PdfFiles(single: false)
    @StateObject private var job = ToolJob()
    @State private var start: ToolStart
    @State private var source: PickSource?
    @State private var leave = false

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if files.files.isEmpty {
                ToolStartView(tool: .merge, title: "Merge PDFs", message: "Join two or more PDFs into one, in the order you like.", many: true) { files.add($0) }
            } else { frame }
        }
        .opensPdfs(files)
        .picksFiles($source, kinds: Tool.merge.takes, many: true) { files.add($0) }
        .task {
            files.add(start.files)
            start.files = []
        }
    }

    private var frame: some View {
        let docs = files.docs, pages = files.files.reduce(0) { $0 + $1.pages }
        return ToolFrame(
            job: job, keeping: Keeping(from: docs, set: { [signed = docs.contains(where: \.signed)] in $0.signed = signed }), ready: files.files.count >= 2 && !files.isOpening,
            summary: files.files.count == 1 ? "1 file" : "\(files.files.count) files",
            detail: files.hadPassword ? "New file has no password" : pages == 1 ? "1 page" : "\(pages) pages", doing: "Merging files", make: make,
            onKept: { new in
                // What was read from receipts goes along with their pages.
                var at = 0
                for file in files.files {
                    if let from = Library.shared[file.from?.id] { Library.shared.attempt { try $0.follow(from, to: new[0], pages: (0..<at + file.pages).map { $0 < at ? nil : $0 - at }) } }
                    at += file.pages
                }
                if leave { Library.shared.delete(docs) }
            }
        ) {
            List {
                Section {
                    ForEach(files.files) { file in
                        HStack(spacing: 14) {
                            PdfThumb(doc: file.doc, index: 0, edge: 160).frame(width: 40, height: 50)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(file.name).lineLimit(2)
                                Text(file.pages == 1 ? "1 page" : "\(file.pages) pages").font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                        .swipeActions { Button("Leave out", role: .destructive) { files.remove(file.id) } }
                    }
                    .onMove { files.move(from: $0, to: $1) }
                    .onDelete { i in i.map { files.files[$0].id }.forEach(files.remove) }
                } footer: {
                    Text(files.files.count < 2 ? "Add another file: there is nothing to join yet." : "The files are joined from top to bottom. Drag one by its handle to change the order.")
                }
                Section { Button { source = .library } label: { Label("Add from My files", systemImage: "folder") }; Button { source = .files } label: { Label("Add from the Files app", systemImage: "doc") } }
                if !docs.isEmpty && files.files.count > 1 { Section { OriginalsToggle(docs: docs, isOn: $leave).listRowInsets(EdgeInsets()) } }
            }
            .environment(\.editMode, .constant(.active))
        }
        .navigationTitle("Merge PDFs")
        .navigationBarTitleDisplayMode(.inline)
        .asksBeforeLeaving(files.files.count > 1 && !job.saved)
        .unsaves(job, files.files.map(\.id))
    }

    private func make() async throws -> [URL] {
        let docs = files.files.map(\.doc)
        let to = ToolFolder.new().appendingPathComponent(PdfNames.of(files.files[0].name, "(merged)") + ".pdf")
        try await aside { try PdfFile.write(PdfBinder.join(docs.map(PdfFile.raw)) { try Task.checkCancellation() }, to: to) }
        return [to]
    }
}
