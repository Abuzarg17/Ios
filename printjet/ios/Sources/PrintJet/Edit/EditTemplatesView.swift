import SwiftUI

/// The saved texts: a tap gives one to [onText]. They are changed here, too.
struct EditTemplatesView: View {
    var onText: (String) -> Void
    @State private var templates = EditTemplates()
    /// The one that is being changed, or a new one.
    @State private var editing: Editing?
    @State private var problem = false

    /// On this iPhone only.
    private static var file: URL { URL.applicationSupportDirectory.appending(path: "Saved texts.json") }

    private struct Editing: Identifiable {
        let id = UUID()
        var old: EditTemplate?
        /// It was tapped to be put in, but was still empty.
        var uses = false
    }

    var body: some View {
        NavigationStack {
            List {
                Section("General") { ForEach(templates.all.filter(\.general), id: \.self, content: row) }
                let own = templates.all.filter { !$0.general }
                if !own.isEmpty { Section("Your own") { ForEach(own, id: \.self, content: row) } }
            }
            .navigationTitle("Saved texts")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .primaryAction) { Button { editing = Editing() } label: { Image(systemName: "plus") }.accessibilityLabel("Add a text") } }
            .editCloses()
        }
        .onAppear { templates = EditTemplates(Self.file) }
        .sheet(item: $editing) { one in
            EditTemplateForm(old: one.old) { name, value in
                change { $0.save(one.old, name: name, value: value) }
                editing = nil
                if one.uses, !value.isEmpty { onText(value) }
            } onDelete: {
                if let old = one.old { change { $0.delete(old) } }
                editing = nil
            }
            .themedPresentation()
        }
        .alert("That didn't work", isPresented: $problem) { Button("OK", role: .cancel) {} } message: { Text("The texts couldn't be saved. The iPhone may be full.") }
    }

    private func row(_ one: EditTemplate) -> some View {
        HStack(spacing: 0) {
            // Nothing to put in yet: it is asked for.
            Button { if one.value.isEmpty { editing = Editing(old: one, uses: true) } else { onText(one.value) } } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(one.name).foregroundStyle(.primary)
                    Text(one.value.isEmpty ? "Empty. Tap to fill it in." : one.value).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Button { editing = Editing(old: one) } label: { Image(systemName: "pencil").frame(width: 44, height: 44) }
                .buttonStyle(.borderless)
                .accessibilityLabel("Change \(one.name)")
        }
        .swipeActions { if !one.general { Button("Delete", role: .destructive) { change { $0.delete(one) } } } }
    }

    private func change(_ by: (inout EditTemplates) -> Void) {
        var new = templates
        by(&new)
        do {
            try new.write(to: Self.file)
            templates = new
        } catch { problem = true }
    }
}

/// One saved text; a general one keeps its name.
private struct EditTemplateForm: View {
    var old: EditTemplate?
    var onSave: (_ name: String, _ value: String) -> Void
    var onDelete: () -> Void
    @State private var name: String
    @State private var value: String
    @FocusState private var focus: Field?

    private enum Field { case name, value }

    init(old: EditTemplate?, onSave: @escaping (_ name: String, _ value: String) -> Void, onDelete: @escaping () -> Void) {
        (self.old, self.onSave, self.onDelete) = (old, onSave, onDelete)
        _name = State(initialValue: old?.name ?? "")
        _value = State(initialValue: old?.value ?? "")
    }

    var body: some View {
        NavigationStack {
            Form {
                if old?.general != true { TextField("Name", text: $name).focused($focus, equals: .name) }
                TextField("Text", text: $value, axis: .vertical).lineLimit(1...6).focused($focus, equals: .value)
                if old?.general == false { Button("Delete", role: .destructive, action: onDelete) }
            }
            .navigationTitle(old?.name ?? "New text")
            .navigationBarTitleDisplayMode(.inline)
            .editCloses()
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { onSave(name, value.trimmingCharacters(in: .whitespacesAndNewlines)) }.disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .onAppear { focus = old == nil ? .name : .value }
        }
        .presentationDetents([.medium, .large])
    }
}
