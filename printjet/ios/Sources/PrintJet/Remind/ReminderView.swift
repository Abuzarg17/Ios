import SwiftUI

/// The reminder of a document: when, the words, and at most one second time.
struct ReminderView: View {
    var doc: Doc
    var onDone: () -> Void
    @State private var saved: ReminderForm
    @State private var form: ReminderForm
    /// A day alone means 9:00; a time that was chosen stays when the day changes.
    @State private var hasTime: Bool
    @State private var message: String?
    @State private var asking: Question?
    @State private var saving = false
    @FocusState private var typing: Bool

    private enum Question { case delete, leave, refused }

    /// [suggested] fills it in when the document has no reminder to come: a date that was found in it.
    init(doc: Doc, suggested: DocReminder? = nil, onDone: @escaping () -> Void) {
        self.doc = doc
        self.onDone = onDone
        // One that has passed shows as it was, to be set again or deleted; a date found in the document goes before it.
        let old = ReminderForm(doc.reminder.flatMap { $0.left() ?? (suggested == nil ? $0 : nil) })
        let first = old.at == nil ? ReminderForm(suggested) : old
        _saved = State(initialValue: old)
        _form = State(initialValue: first)
        _hasTime = State(initialValue: old.at != nil)
    }

    private var isChanged: Bool { form != saved }

    var body: some View {
        NavigationStack {
            List {
                RefusedReminders()
                when
                words
                second
                if saved.at != nil { Section { Button("Delete reminder", role: .destructive) { asking = .delete } } }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Reminder")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { if isChanged { asking = .leave } else { onDone() } } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save).disabled(form.at == nil || !isChanged || saving) }
            }
        }
        .interactiveDismissDisabled(isChanged)
        .alert("Reminder", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(message ?? "") }
        .background { Color.clear.alert(title, isPresented: Binding(get: { asking != nil }, set: { if !$0 { asking = nil } }), presenting: asking, actions: buttons, message: text) }
    }

    // MARK: - The parts

    private var when: some View {
        Section {
            if form.at == nil {
                Button { form.at = ReminderForm.usualTime(Calendar.current.date(byAdding: .day, value: 1, to: Date()) ?? Date()) } label: { Label("Set date and time", systemImage: "calendar") }
            } else {
                DatePicker("Date", selection: day, in: first..., displayedComponents: .date)
                DatePicker("Time", selection: time, displayedComponents: .hourAndMinute)
            }
        } header: {
            Text(doc.name).textCase(nil).lineLimit(3)
        }
    }

    /// No day that is over, but for the one that is set.
    private var first: Date {
        let today = Calendar.current.startOfDay(for: Date())
        return min(form.at ?? today, today)
    }

    private var day: Binding<Date> { Binding(get: { form.at ?? Date() }, set: { form.at = hasTime ? $0 : ReminderForm.usualTime($0) }) }

    private var time: Binding<Date> {
        Binding(get: { form.at ?? Date() }, set: {
            form.at = $0
            hasTime = true
        })
    }

    private var words: some View {
        Section {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                TextField("What to do with it", text: $form.text, axis: .vertical).lineLimit(1...4).focused($typing)
                    .onChange(of: form.text) { old, new in
                        let taken = ReminderForm.typed(old, new)
                        if taken != new { form.text = taken }
                    }
                if !form.text.isEmpty {
                    Button { form.text = "" } label: { Image(systemName: "xmark.circle.fill").frame(minWidth: 44, minHeight: 32) }
                        .buttonStyle(.plain)
                        .foregroundStyle(.secondary)
                        .accessibilityLabel("Clear description")
                }
            }
        } header: {
            Text("Description")
        } footer: { Text("\(form.text.count) of \(ReminderForm.mostText) letters") }
    }

    private var second: some View {
        Section {
            Picker("Repeat once", selection: again) { ForEach(ReminderAgain.allCases) { Text($0.title).tag($0) } }
                .remadeForAccent()
            if form.again == .other, let other = form.other {
                DatePicker("Second time", selection: Binding(get: { other }, set: { form.other = $0 }), in: min(other, Date())...)
            }
        } footer: {
            if form.at == nil { Text("Set a date first.") } else if form.again != .other, let time = form.second() { Text("Comes once more on \(time.formatted(date: .abbreviated, time: .shortened)).") }
        }
        .disabled(form.at == nil)
    }

    private var again: Binding<ReminderAgain> {
        Binding(get: { form.again }, set: { new in
            typing = false
            form.again = new
            guard new == .other else { return form.other = nil }
            if form.other == nil, let at = form.at { form.other = Calendar.current.date(byAdding: .day, value: 1, to: at).map { ReminderForm.usualTime($0) } }
        })
    }

    // MARK: - Questions

    private var title: String {
        switch asking {
        case .delete: "Delete this reminder?"
        case .leave: "Leave without saving?"
        case .refused: "PrintJet can't notify you"
        case nil: ""
        }
    }

    @ViewBuilder
    private func buttons(_ question: Question) -> some View {
        switch question {
        case .delete: Button("Delete", role: .destructive) { store(nil) }
        case .leave: Button("Leave", role: .destructive, action: onDone)
        case .refused: Button("Open Settings") { Reminders.openSettings() }
        }
        Button("Cancel", role: .cancel) {}
    }

    private func text(_ question: Question) -> some View {
        switch question {
        case .delete: Text("The document stays.")
        case .leave: Text("What you changed here is lost.")
        case .refused: Text("Allow notifications in the iPhone's settings, then save the reminder.")
        }
    }

    // MARK: - Keeping

    /// Nothing is saved before notifications are allowed: a reminder that can't come is worse than none.
    private func save() {
        typing = false
        if let problem = form.problem() { return message = problem }
        saving = true
        Task {
            let may = await Reminders.shared.mayNotify()
            saving = false
            if may { store(form.reminder()) } else { asking = .refused }
        }
    }

    private func store(_ reminder: DocReminder?) {
        // iOS's question may have been open for long.
        if reminder != nil, let problem = form.problem() { return message = problem }
        do {
            guard try Library.shared.change({ try $0.update(doc.id) { $0.reminder = reminder } }) != nil else { return message = "This document is gone, so it can't have a reminder." }
            onDone()
        } catch { message = error.localizedDescription }
    }
}

/// Says that no reminder can come, while notifications are refused, with the way to change it. A row or a section of a list.
struct RefusedReminders: View {
    @ObservedObject private var reminders = Reminders.shared

    var body: some View {
        if reminders.isRefused {
            Section {
                VStack(alignment: .leading, spacing: 0) {
                    Label("Reminders can't come: PrintJet may not notify you on this iPhone.", systemImage: "bell.slash").font(.subheadline)
                    Button("Open Settings") { Reminders.openSettings() }.font(.subheadline.weight(.semibold)).buttonStyle(.borderless).frame(minHeight: 44)
                        // As high as a finger needs it, but the free part below the words is the row's own edge.
                        .padding(.bottom, -10)
                }
            }
        }
    }
}

/// In lists: the document has a reminder. Red once it has passed.
struct ReminderBell: View {
    var reminder: DocReminder

    var body: some View {
        // Drawn again at its times: it can pass while the list is open.
        TimelineView(.explicit([reminder.at, reminder.again].compactMap { $0 }.sorted())) { (_: TimelineViewDefaultContext) in
            let passed = reminder.left() == nil
            Image(systemName: "bell.fill").font(.footnote).foregroundStyle(passed ? Color.red : Color.secondary)
                .accessibilityLabel(passed ? "Its reminder has passed" : "Has a reminder")
        }
    }
}

/// "Set reminder" or "Edit reminder" in a document's menus.
struct ReminderButton: View {
    var doc: Doc
    @Binding var asking: FileQuestion?

    var body: some View { Button { asking = .remind(doc) } label: { Label(doc.reminder == nil ? "Set reminder" : "Edit reminder", systemImage: "bell") } }
}
