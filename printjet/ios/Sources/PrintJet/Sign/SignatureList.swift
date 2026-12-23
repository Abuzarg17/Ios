import SwiftUI

/// The saved signatures, newest first: to choose one of them, or to look after them in Settings.
struct SignatureList: View {
    /// Nil where there is no page to put one on.
    var onUse: ((Signature) -> Void)?
    @State private var saved: [Signature]?
    /// Deleted since the list was opened: Undo brings the last one back.
    @State private var deleted: [Signature] = []
    @State private var making = false
    @State private var made: Signature?
    @State private var sharing: MadeFiles?
    @State private var problem: String?

    var body: some View {
        List {
            Section { Button { making = true } label: { Label("New signature", systemImage: "plus").frame(minHeight: 32) } } footer: { Text("Signatures are kept on this iPhone only.") }
            if let saved, !saved.isEmpty {
                Section(onUse == nil ? "Saved" : "Choose signature") {
                    ForEach(Array(saved.enumerated()), id: \.element.id) { i, signature in row(signature, i + 1) }
                }
            }
        }
        .safeAreaInset(edge: .bottom) {
            if let last = deleted.last {
                HStack {
                    Text("Signature deleted").font(.subheadline)
                    Spacer()
                    Button("Undo") { bring(back: last) }.font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                }
                .padding(.horizontal, 20)
                .background(.bar)
            }
        }
        .animation(.default, value: saved)
        .task { await load() }
        .sheet(isPresented: $making, onDismiss: {
            // Not earlier: using it closes this list, and two sheets can't go at once.
            if let new = made { onUse?(new) }
            made = nil
            Task { await load() }
        }) { SignatureMaker { made = $0 }.themedPresentation() }
        .sheet(item: $sharing) { ScanShareSheet(items: $0.urls, paper: false).ignoresSafeArea().presentationDetents([.medium, .large]) }
        .alert("That didn't work", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(problem ?? "") }
    }

    private func row(_ signature: Signature, _ number: Int) -> some View {
        HStack(spacing: 8) {
            let picture = SignaturePicture(signature: signature).padding(8).frame(height: 72).onSignaturePaper(10)
            if let onUse { Button { onUse(signature) } label: { picture.contentShape(Rectangle()) }.accessibilityLabel("Signature \(number)").accessibilityHint("Uses it") } else { picture.accessibilityElement().accessibilityLabel("Signature \(number)") }
            Menu {
                Button { export(signature) } label: { Label("Save as a PNG picture", systemImage: "square.and.arrow.up") }
                Button(role: .destructive) { delete(signature) } label: { Label("Delete", systemImage: "trash") }
            } label: { Image(systemName: "ellipsis.circle").font(.title3).frame(width: 44, height: 44) }
                .accessibilityLabel("More for signature \(number)")
        }
        .buttonStyle(.plain)
        .swipeActions { Button(role: .destructive) { delete(signature) } label: { Label("Delete", systemImage: "trash") } }
    }

    private func load() async { saved = try? await aside { SignatureStore.list() } }

    private func export(_ signature: Signature) { Task { do { sharing = try await signature.exported() } catch { problem = ToolJob.sentence(error) } } }

    private func delete(_ signature: Signature) {
        Task {
            do {
                try await aside { try SignatureStore.delete(signature) }
                deleted.append(signature)
            } catch { problem = ToolJob.sentence(error) }
            await load()
        }
    }

    private func bring(back signature: Signature) {
        deleted.removeAll { $0 == signature }
        Task {
            try? await aside { SignatureStore.back(signature) }
            await load()
        }
    }
}

extension SignatureStore {
    /// Where the picture lies that is being shared; it goes once that is done.
    static let shared = FileManager.default.temporaryDirectory.appendingPathComponent("SharedSignature", isDirectory: true)
    static func dropShared() { try? FileManager.default.removeItem(at: shared) }
}

extension Signature {
    /// Its picture in its colour, to be saved or sent wherever the user wants.
    func exported() async throws -> MadeFiles {
        try await aside {
            SignatureStore.dropShared()
            let to = SignatureStore.shared.appendingPathComponent("Signature.png")
            try? FileManager.default.createDirectory(at: SignatureStore.shared, withIntermediateDirectories: true)
            guard let png = picture()?.pngData() else { throw LibraryError("The signature can't be read.") }
            do { try png.write(to: to, options: .completeFileProtectionUnlessOpen) } catch { throw LibraryError("The picture couldn't be saved. The iPhone may be full.") }
            return MadeFiles(urls: [to])
        }
    }
}

/// The saved signatures in Settings, once a tool uses them.
struct SignatureSettings: View {
    @State private var count: Int?

    var body: some View {
        if Tool.sign.isHere {
            Section {
                NavigationLink {
                    SignatureList().navigationTitle("Signatures").navigationBarTitleDisplayMode(.inline)
                } label: {
                    LabeledContent { Text(count.map { $0 == 0 ? "None" : "\($0)" } ?? "") } label: { Label("Signatures", systemImage: "signature") }
                }
            }
            .task { await look() }
        }
    }

    private func look() async { count = try? await aside { SignatureStore.list().count } }
}
