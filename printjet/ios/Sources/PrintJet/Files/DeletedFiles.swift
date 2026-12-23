import SwiftUI
import UIKit

/// Deleting from My files: into the bin, with a way back, or for good if the user wants no bin.
@MainActor
final class DeletedFiles: ObservableObject {
    static let shared = DeletedFiles()

    /// What just went into the bin.
    struct Gone: Identifiable, Equatable {
        let id = UUID()
        var ids: [String]
        var text: String
    }

    enum Question { case bin, reminder(Int) }

    @Published var gone: Gone?
    @Published var question: Question?
    private static let told = "filesBinTold"

    /// What has to be asked before [docs] go; nil if nothing has.
    func warning(_ docs: [Doc]) -> String? {
        let library = Library.shared, all = docs.flatMap { $0.isFolder ? [$0] + library.tree.under($0.id) : [$0] }
        let kinds = all.compactMap { $0.isFolder ? library.store.autoOf($0.id)?.title : nil }
        var out: [String] = []
        if !kinds.isEmpty { out.append("PrintJet puts new files into \(kinds.count == 1 ? "“\(kinds[0])”" : "these folders") by itself. Without \(kinds.count == 1 ? "it" : "them") they go to the top of My files.") }
        if !FilePrefs.bin { out.append("This can't be undone.") }
        return out.isEmpty ? nil : out.joined(separator: " ")
    }

    func delete(_ docs: [Doc]) {
        guard !docs.isEmpty else { return }
        let library = Library.shared
        guard FilePrefs.bin else { return library.delete(docs, forGood: true) }
        library.delete(docs)
        guard library.problem == nil else { return }
        gone = Gone(ids: docs.map(\.id), text: docs.count == 1 ? "“\(docs[0].name)” is in the bin" : "\(docs.count) items are in the bin")
        if !UserDefaults.standard.bool(forKey: Self.told), !DemoMode.isOn {
            Task {
                guard await ScreenRoom.wait(), question == nil else { return }
                UserDefaults.standard.set(true, forKey: Self.told)
                question = .bin
            }
        }
    }

    /// Closes the notice about documents whose place was closed, such as the Safe.
    func forget(_ which: (String) -> Bool) { if gone?.ids.contains(where: which) == true { gone = nil } }

    func undo() {
        guard let gone else { return }
        self.gone = nil
        Library.shared.attempt { try $0.restore(gone.ids) }
    }

    /// Asked when PrintJet comes to the front.
    func remind() {
        Task {
            guard FilePrefs.bin, BinReminder.isDue(Library.shared.tree.bin(of: nil)), await ScreenRoom.wait() else { return }
            let bin = Library.shared.tree.bin(of: nil)
            guard question == nil, !ScreenRoom.printing, FilePrefs.bin, BinReminder.isDue(bin) else { return }
            question = .reminder(bin.count)
        }
    }

    /// Out of the bin, after the PINs of [docs] and of what they hold. [then]: once they are gone.
    static func deleteForGood(_ docs: [Doc], _ then: @escaping @MainActor () -> Void = {}) {
        Locks.shared.ask(Library.shared.tree.whole(docs)) {
            Library.shared.delete(docs, forGood: true)
            then()
        }
    }

    static func empty(_ then: @escaping @MainActor () -> Void = {}) { deleteForGood(Library.shared.tree.bin(of: nil), then) }
}

extension View {
    /// Says what went into the bin, with Undo, and asks about the bin. Once, around the tabs.
    func deletedFiles() -> some View { modifier(DeletedNotice()) }
}

private struct DeletedNotice: ViewModifier {
    @ObservedObject private var deleted = DeletedFiles.shared
    @State private var turningOff = false

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if let gone = deleted.gone {
                    HStack(spacing: 12) {
                        Text(gone.text).font(.subheadline).lineLimit(2)
                        Spacer(minLength: 0)
                        Button("Undo") { withAnimation { deleted.undo() } }.font(.subheadline.weight(.semibold))
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .padding(.horizontal, 16)
                    // Above the tab bar.
                    .padding(.bottom, 64)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                    .task(id: gone.id) {
                        UIAccessibility.post(notification: .announcement, argument: gone.text)
                        try? await Task.sleep(for: .seconds(UIAccessibility.isVoiceOverRunning ? 15 : 6))
                        if !Task.isCancelled, deleted.gone == gone { withAnimation { deleted.gone = nil } }
                    }
                }
            }
            .animation(.default, value: deleted.gone)
            .background { Color.clear.alert(title, isPresented: Binding(get: { deleted.question != nil }, set: { if !$0 { deleted.question = nil } }), presenting: deleted.question) { question in
                switch question {
                case .bin:
                    Button("OK") {}
                    // Once more: everything in the bin is deleted with it.
                    Button("Use no bin", role: .destructive) { Task { if await ScreenRoom.wait() { turningOff = true } } }
                case .reminder:
                    // Counted once it is answered: something may have come in front of it.
                    Button("Empty", role: .destructive) {
                        BinReminder.asked()
                        DeletedFiles.empty()
                    }
                    Button("Keep", role: .cancel) { BinReminder.asked() }
                }
            } message: { question in
                switch question {
                case .bin: Text("What you delete goes into the bin, at the end of My files. It stays there until you empty it.")
                case .reminder(let n): Text(n == 1 ? "One item is in it, for more than a month now." : "\(n) items are in it, some for more than a month now.")
                }
            } }
            .turnsBinOff($turningOff)
    }

    private var title: String { if case .reminder = deleted.question { "Empty the bin?" } else { "There is a bin" } }
}

extension View {
    /// [then]: once it is off.
    func turnsBinOff(_ asking: Binding<Bool>, _ then: @escaping @MainActor () -> Void = {}) -> some View {
        background { Color.clear.alert("Use no bin?", isPresented: asking) {
            Button("Use no bin", role: .destructive) {
                DeletedFiles.empty {
                    FilePrefs.bin = false
                    then()
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("What is in the bin now is deleted for good, and so is everything you delete from now on.")
        } }
    }
}
