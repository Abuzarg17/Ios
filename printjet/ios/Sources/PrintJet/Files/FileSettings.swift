import SwiftUI

/// My files in Settings.
struct FileSettings: View {
    @State private var bin = FilePrefs.bin
    @State private var turningOff = false
    @State private var example = ""

    var body: some View {
        Section {
            NavigationLink { NameFormatView() } label: { LabeledContent("Names of new documents", value: example) }
            Toggle("Bin", isOn: Binding(get: { bin }, set: { on in
                if on { FilePrefs.bin = true; bin = true } else { turningOff = true }
            })).id("settings-files")
        } header: {
            Text("My files")
        } footer: {
            Text(bin ? "What you delete stays in the bin until you empty it." : "What you delete is gone for good.")
        }
        .turnsBinOff($turningOff)
        .onChange(of: turningOff) { bin = FilePrefs.bin }
        .onAppear {
            bin = FilePrefs.bin
            example = ScanInsights.names ? "Scans by AI" : DocNames.next(in: Library.shared.tree.docs)
        }
    }
}

/// How new documents are named: up to three parts, a date, a time and words, in any order.
struct NameFormatView: View {
    @State private var parts = DocNames.format
    @FocusState private var typing: Bool

    private var words: Int? { parts.firstIndex { $0.kind == .text } }
    private var full: Bool { parts.count >= DocNames.mostParts }

    var body: some View {
        let now = Date(), docs = Library.shared.tree.docs, used = parts.filter { !$0.value.trimmingCharacters(in: .whitespaces).isEmpty }
        let shown = used.isEmpty ? DocNames.usual : used
        List {
            ScanNamesSwitch()
            Section("The next document") { Text(DocNames.name(shown, now, number: DocNames.number(docs, shown, now: now))).font(.headline) }
            order(now, DocNames.number(docs, shown, now: now))
            writing
            choices("Date", .date, DocNames.dates, now)
            choices("Time", .time, DocNames.times, now)
        }
        // The handles to drag with.
        .environment(\.editMode, .constant(.active))
        .navigationTitle("Names")
        .navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
        .toolbar { ToolbarItem(placement: .primaryAction) { Button("Reset") { withAnimation { parts = DocNames.usual } }.disabled(parts == DocNames.usual) } }
        .onChange(of: parts) { DocNames.format = parts }
    }

    private static func title(_ kind: NamePart.Kind) -> String { kind == .date ? "Date" : kind == .time ? "Time" : "Words" }

    private func order(_ now: Date, _ number: Int) -> some View {
        Section {
            ForEach(parts, id: \.kind) { part in
                HStack {
                    Text(Self.title(part.kind)).foregroundStyle(.secondary)
                    Spacer(minLength: 12)
                    Text(part.value.isEmpty ? "–" : part.written(now, number: number))
                }
            }
            .onMove { parts.move(fromOffsets: $0, toOffset: $1) }
            .onDelete { parts.remove(atOffsets: $0) }
        } header: {
            Text("Parts")
        } footer: { Text(parts.isEmpty ? "Without any part, names are as at first." : "Drag a part to its place.") }
    }

    private var writing: some View {
        Section {
            if let words {
                TextField("Words", text: Binding(get: { parts.indices.contains(words) ? parts[words].value : "" }, set: { new in if parts.indices.contains(words) { parts[words].value = NameBuilder.typed(new) } }))
                    .focused($typing)
                    .submitLabel(.done)
                if !parts[words].isNumbered { Button("Number the documents of a day") { parts[words].value = NamePart.numbered } }
            } else {
                Button("Add words") { parts.append(NamePart(kind: .text, value: NamePart.numbered)) }.disabled(full)
            }
        } header: {
            Text("Words")
        } footer: { Text("“\(NamePart.numbered)” becomes Doc 1, Doc 2 and so on, each day from 1. Up to \(DocNames.mostText) letters.") }
    }

    private func choices(_ title: String, _ kind: NamePart.Kind, _ patterns: [String], _ now: Date) -> some View {
        Section(title) {
            ForEach(patterns, id: \.self) { pattern in
                let on = parts.contains { $0.kind == kind && $0.value == pattern }
                Button { withAnimation { parts = NameBuilder.tap(parts, kind, pattern) } } label: {
                    HStack {
                        Text(NamePart(kind: kind, value: pattern).written(now, number: 1)).foregroundStyle(.primary)
                        Spacer(minLength: 0)
                        if on { Image(systemName: "checkmark").foregroundStyle(Color.brand) }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
    }
}
