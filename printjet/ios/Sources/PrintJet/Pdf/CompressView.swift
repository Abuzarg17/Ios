import PDFKit
import SwiftUI

/// The smaller copy, in a folder of its own. It goes when nothing needs it any more: another level, another file, or the screen left.
private final class SmallPdf {
    let file: URL
    init(_ name: String) { file = ToolFolder.new().appendingPathComponent(name) }
    deinit { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }
}

/// Compress: a smaller copy of a PDF. It is made first, so that what it saves is known before it is kept.
struct CompressView: View {
    /// What is known about the chosen PDF.
    private struct Facts: Equatable {
        var size = 0
        var signed = false
        /// Pages from PrintJet's camera, which have steps of their own.
        var scan = false
        var tooBig: Bool { !scan && size > 200 * 1024 * 1024 }
    }

    @StateObject private var files = PdfFiles(single: true)
    @StateObject private var job = ToolJob()
    @State private var start: ToolStart
    @State private var source: PickSource?
    @State private var level = CompressLevel.optimal
    @State private var facts: Facts?
    @State private var made: SmallPdf?
    /// The levels that made this file no smaller: nothing is promised for them any more.
    @State private var useless: Set<CompressLevel> = []

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if let file = files.files.first { frame(file) } else {
                ToolStartView(tool: .compress, title: "Compress PDF", message: "Make a PDF smaller, to send it or to save space.") { files.add($0) }
            }
        }
        .opensPdfs(files)
        .picksFiles($source, kinds: Tool.compress.takes) { files.add($0) }
        .task {
            files.add(start.files)
            start.files = []
        }
        .task(id: files.files.first?.id) { await look() }
    }

    private func look() async {
        level = .optimal
        useless = []
        made = nil
        facts = nil
        guard let doc = files.files.first?.doc, let url = doc.documentURL else { return }
        let scan = files.docs.first?.scanned == true
        // The shrinker can't look into a file with a password; the open document can.
        let signed = await PdfFile.traits(doc).isSigned
        guard !Task.isCancelled else { return }
        facts = try? await aside { Facts(size: Self.size(url), signed: signed || (try? PdfShrinker(url).isSigned) == true, scan: scan) }
    }

    nonisolated private static func size(_ file: URL) -> Int { (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? Int) ?? 0 }

    private static func text(_ size: Int) -> String { ByteCountFormatStyle(style: .file).format(Int64(size)) }

    /// What part of [from] is saved, never below nothing.
    private static func saved(_ from: Int, _ to: Int) -> String { "−\(from <= 0 ? 0 : max(0, Int(((1 - Double(to) / Double(from)) * 100).rounded())))%" }

    private func frame(_ file: OpenPdf) -> some View {
        let done = made.map { Self.size($0.file) }, about = facts.map { level.estimate($0.size, pages: file.pages, scan: $0.scan) }, nothing = done == nil && useless.contains(level)
        let tooBig = facts?.tooBig == true
        return ToolFrame(
            job: job, keeping: keeping(files.docs.first, file), ready: facts != nil && !tooBig,
            summary: tooBig ? "Too big" : nothing ? "No smaller" : done.map(Self.text) ?? about.map { "About \(Self.text($0))" } ?? file.name,
            detail: tooBig || nothing ? nil : facts.flatMap { f in (done ?? about).map { Self.saved(f.size, $0) } },
            first: made == nil ? ToolStep(title: "Compress") { compress(file) } : nil, doing: "Saving", make: copy
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    Card { ChosenPdf(file: file, detail: [facts.map { Self.text($0.size) }, file.pages == 1 ? "1 page" : "\(file.pages) pages"].compactMap { $0 }.joined(separator: ", ")) { source = .library } }
                    if tooBig { ToolHint("This file is too big to compress. Choose one of up to 200 MB.") } else {
                        SectionTitle(text: "Compression level")
                        Card {
                            ForEach(CompressLevel.allCases) { l in
                                if l != .light { Divider().padding(.leading, 56) }
                                row(l, file, done)
                            }
                        }
                        ToolHint(facts?.scan == true ? "The more it is compressed, the less sharp its pages are." : "The more it is compressed, the more its pictures lose. Text and drawings stay sharp.")
                    }
                    if facts?.signed == true { ToolHint("This PDF is digitally signed. That can't hold for a smaller copy, so the copy has no digital signature.") }
                    if file.hadPassword { ToolHint("The smaller file opens without the password.") }
                }
                .padding(16)
            }
        }
        .navigationTitle("Compress PDF")
        .navigationBarTitleDisplayMode(.inline)
        .asksBeforeLeaving(made != nil && !job.saved, title: "Leave without saving?", message: "The smaller file isn't saved yet.")
        .unsaves(job, made?.file)
    }

    /// Its pages look the same, so it is still what [doc] was.
    private func keeping(_ doc: Doc?, _ file: OpenPdf) -> Keeping {
        let lost = SignatureLoss.words(scanned: false, signed: facts?.signed == true, limited: file.doc.isEncrypted, attached: false, locked: file.hadPassword)
        return Keeping(from: files.docs, replaces: files.original, version: files.version, lost: lost, keepsBeside: true, samePages: true, anew: { [] }, set: { [signed = files.isSigned] in
            $0.signed = signed
            $0.scanned = doc?.scanned == true
        })
    }

    private func row(_ l: CompressLevel, _ file: OpenPdf, _ done: Int?) -> some View {
        // Once the copy is made, its level says what it came to.
        let real = l == level ? done : nil, size = real ?? facts.map { l.estimate($0.size, pages: file.pages, scan: $0.scan) }, nothing = useless.contains(l)
        return Button {
            guard l != level else { return }
            level = l
            made = nil
        } label: {
            HStack(spacing: 16) {
                Image(systemName: l == level ? "largecircle.fill.circle" : "circle").font(.title3).foregroundStyle(l == level ? Color.brand : Color(uiColor: .tertiaryLabel))
                VStack(alignment: .leading, spacing: 2) {
                    Text(l.title)
                    Text(nothing ? "No smaller" : size.map { real == nil ? "About \(Self.text($0))" : Self.text($0) } ?? " ").font(.footnote).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                if let facts, let size, !nothing { Text(Self.saved(facts.size, size)).font(.headline).monospacedDigit() }
            }
            .padding(16)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(l == level ? .isSelected : [])
    }

    private func compress(_ file: OpenPdf) {
        guard let facts else { return }
        let doc = file.doc, name = file.name, level = level, job = job
        job.run("Compressing") {
            let small = try await aside { () -> SmallPdf? in
                let small = SmallPdf(LibraryStore.clean(name) + ".pdf"), shrinker = try PdfShrinker(PdfFile.raw(doc))
                var last = -1
                do {
                    try shrinker.shrink(to: small.file, level: level, scan: facts.scan, pack: PictureShrinker.pack) { page, all in
                        try Task.checkCancellation()
                        guard page != last else { return }
                        last = page
                        job.far(Double(page) / Double(max(1, all)))
                    }
                } catch is OddPdf { throw LibraryError("This PDF can't be compressed. It may be damaged.") }
                try PdfFile.check(small.file, pages: doc.pageCount)
                return Self.size(small.file) < facts.size ? small : nil
            }
            if let small { made = small } else {
                useless.insert(level)
                job.problem = level == .high ? "This PDF is already as small as it gets." : "With this level the PDF doesn't get any smaller."
            }
        }
    }

    /// The copy stays here until another level is chosen: a second one goes to where it is saved.
    private func copy() async throws -> [URL] {
        guard let made else { throw CancellationError() }
        let to = ToolFolder.new().appendingPathComponent(made.file.lastPathComponent)
        try FileManager.default.copyItem(at: made.file, to: to)
        return [to]
    }
}
