import SwiftUI

/// Whether to keep the paper of a document: a guess by the AI from the first words of it, only when the user asks.
@MainActor
final class PaperTipModel: ObservableObject {
    /// The switch in Settings.
    nonisolated static let key = "paperTips"

    let job = ToolJob()
    @Published private(set) var tip: PaperTip?

    init() {
        if DemoMode.screen == "paper-tip" { tip = PaperTip(name: "Rental agreement", advice: .keep(years: 3), why: "A tenancy agreement can matter for some years after it has ended.") }
    }

    func ask(_ file: ToolFile) {
        tip = nil
        job.run("Reading the document") { [self] in
            let new = try await Self.find(file)
            try Task.checkCancellation()
            tip = new
        }
    }

    /// The page was left, or another document is wanted.
    func clear() {
        job.stop()
        job.problem = nil
        tip = nil
    }

    private static func find(_ file: ToolFile) async throws -> PaperTip {
        let library = Library.shared
        if let doc = file.current {
            guard !library.tree.isPrivate(doc) else { throw LibraryError("This document is locked, so nothing of it is sent to the AI.") }
            let kinds = library.tree.around(doc).compactMap { library.store.autoOf($0.id) }
            guard !kinds.contains(.idCards), !kinds.contains(.passports) else { throw LibraryError(PaperTip.identity) }
        }
        let text = try await words(file)
        guard text.contains(where: { $0.isLetter || $0.isNumber }) else {
            let isPaper = file.kind == .pdf || file.kind == .picture
            throw LibraryError(isPaper && TextLanguages.now.needsAI ? "The iPhone can't read one of the languages you chose. Read the document with Get text first, then try again." : "There is no text in this document to go by.")
        }
        guard !ScanBeginning.isIdentity(text) else { throw LibraryError(PaperTip.identity) }
        try Task.checkCancellation()
        let answer = try await Claude.new.extract(PaperTip.question(ScanBeginning.of([text], most: PaperTip.most), country: Locale.current.region?.identifier), form: PaperTip.form)
        return .read(answer, name: file.name)
    }

    private static func words(_ file: ToolFile) async throws -> String {
        if file.kind == .pdf || file.kind == .picture {
            let side = file.current.map { Library.shared.store.side(of: $0) } ?? file.url.deletingLastPathComponent().appendingPathComponent("none")
            do { return try await ScanInsights.beginning(file, beside: side, most: PaperTip.most) } catch is TextWork.Locked {
                throw LibraryError("This PDF has a password. Save it without one first.")
            }
        }
        return ScanBeginning.whole(try await DocText.read(file.now), for: PaperTip.most)
    }
}

/// Choose a document, and the AI guesses whether its paper is still needed.
struct PaperTipView: View {
    @StateObject private var model = PaperTipModel()

    var body: some View { PaperTipPage(model: model, job: model.job) }
}

private struct PaperTipPage: View {
    @ObservedObject var model: PaperTipModel
    @ObservedObject var job: ToolJob
    @EnvironmentObject private var nav: Navigator
    /// How many screens were open with this one on top.
    @State private var depth = 0

    private static let kinds: Set<DocKind> = [.pdf, .picture, .word, .slides, .text]

    var body: some View {
        Group {
            if let tip = model.tip { result(tip) } else if job.isBusy {
                EmptyStateView(symbol: "arrow.3.trianglepath", title: "Reading the document", message: "Then the AI is asked.") {
                    ProgressView().padding(.bottom, 8)
                    Button("Cancel") { job.stop() }.secondaryActionStyle()
                }
                .frame(maxHeight: .infinity)
            } else {
                ToolStartView(tool: .text, title: "Keep the paper?", message: "Choose a scanned document. The beginning of its text goes to Anthropic's AI, with the country set on this iPhone. It guesses whether the original is still needed.", kinds: Self.kinds) { files in
                    if let file = files.first { model.ask(file) }
                }
            }
        }
        .background(Color.page)
        .navigationTitle("Keep the paper?")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(job.problem ?? "") }
        .onAppear { depth = nav.path.count }
        .onDisappear { if nav.path.count < depth { model.clear() } }
    }

    private func result(_ tip: PaperTip) -> some View {
        ScrollView {
            VStack(spacing: 12) {
                Card {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(tip.name).font(.subheadline).foregroundStyle(.secondary)
                        Text(tip.advice.title).font(.title2.weight(.bold)).accessibilityAddTraits(.isHeader)
                        Text(tip.advice.line)
                        if !tip.why.isEmpty { Text(tip.why) }
                    }
                    .padding(20)
                }
                ToolHint("This is a guess by the AI, not legal or tax advice. If the paper could matter, ask somebody who knows before you throw it away.")
                Button { model.clear() } label: { Text("Another document").frame(maxWidth: .infinity) }.secondaryActionStyle()
            }
            .padding(16)
        }
    }
}
