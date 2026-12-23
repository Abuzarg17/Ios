import PDFKit
import SwiftUI

/// Protect: a password for a PDF without one; for a PDF that has one, another or none.
struct ProtectView: View {
    @StateObject private var files = PdfFiles(single: true)
    @StateObject private var job = ToolJob()
    @State private var start: ToolStart
    @State private var source: PickSource?
    @State private var password = ""
    @State private var again = ""
    @State private var remove = false
    /// Nil until it is known.
    @State private var traits: PdfTraits?

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if let file = files.files.first { frame(file) } else {
                ToolStartView(tool: .protect, title: "Protect PDF", message: "Make a copy of a PDF that opens only with a password.") { files.add($0) }
            }
        }
        .opensPdfs(files)
        .picksFiles($source, kinds: Tool.protect.takes) { files.add($0) }
        .onChange(of: files.files.first?.id) {
            remove = false
            password = ""
            again = ""
        }
        .task {
            files.add(start.files)
            start.files = []
        }
        .task(id: files.files.first?.id) {
            traits = nil
            guard let doc = files.files.first?.doc else { return }
            let new = await PdfFile.traits(doc)
            if !Task.isCancelled { traits = new }
        }
    }

    private func frame(_ file: OpenPdf) -> some View {
        let original = files.original
        return ToolFrame(
            job: job,
            keeping: Keeping(from: files.docs, replaces: original, version: files.version, lost: lost(original), samePages: true, set: { [signed = original?.signed == true] in $0.signed = signed }),
            ready: traits != nil && (remove || PdfPassword.problem(password, again) == nil),
            summary: file.pages == 1 ? "1 page" : "\(file.pages) pages", canPrint: false, doing: remove ? "Removing the password" : "Adding the password", make: { try await make(file) }
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    Card { ChosenPdf(file: file) { source = .library } }
                    if file.hadPassword {
                        ToolHint("This file has a password. Change it, or remove it.")
                        Picker("Password", selection: $remove) {
                            Text("Change").tag(false)
                            Text("Remove").tag(true)
                        }
                        .pickerStyle(.segmented)
                    }
                    if remove { ToolHint("The new file has no password: anyone can open it.") } else { PasswordFields(password: $password, again: $again) }
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .navigationTitle("Protect PDF")
        .navigationBarTitleDisplayMode(.inline)
    }

    /// A password is what the user wants here: nothing is said of that.
    private func lost(_ original: Doc?) -> String? {
        SignatureLoss.words(scanned: Library.shared.hasScan(original), signed: traits?.isSigned == true, limited: false, attached: traits?.losesFiles == true, edited: Library.shared.isEdited(original))
    }

    private func make(_ file: OpenPdf) async throws -> [URL] {
        let to = ToolFolder.new().appendingPathComponent(PdfNames.of(file.name, remove ? "(unlocked)" : "(locked)") + ".pdf")
        let doc = file.doc, password = remove ? nil : password
        try await aside {
            if let password { try PdfFile.write(doc, to: to, password: password) } else { try PdfFile.write(PdfFile.unlocked(doc), to: to) }
        }
        return [to]
    }
}

/// A new password, typed twice. The line below says at once when a letter can't be used.
struct PasswordFields: View {
    @Binding var password: String
    @Binding var again: String
    var hint = "Write the password down: without it nobody can open the file, PrintJet included."
    @State private var shown = false

    private var line: String {
        if !password.isEmpty, let bad = PdfPassword.problem(password, password) { return bad }
        return password.isEmpty || again.isEmpty ? hint : PdfPassword.problem(password, again) ?? "The passwords match."
    }

    var body: some View {
        Card {
            field("Password", $password)
            Divider().padding(.leading, 16)
            field("Password again", $again)
        }
        HStack(alignment: .top) {
            ToolHint(line)
            Button(shown ? "Hide" : "Show") { shown.toggle() }.font(.footnote.weight(.semibold))
        }
    }

    private func field(_ title: String, _ text: Binding<String>) -> some View {
        Group { if shown { TextField(title, text: text) } else { SecureField(title, text: text) } }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .keyboardType(.asciiCapable)
            .padding(16)
    }
}
