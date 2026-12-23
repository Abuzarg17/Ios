import EventKitUI
import SwiftUI

// MARK: - Languages

/// The languages to look for. Done takes the choice, Cancel forgets it.
struct TextLanguagesView: View {
    @State var languages: TextLanguages
    var onChoose: (TextLanguages) -> Void
    @State private var note: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(TextLanguages.offered) { language in
                let on = languages.chosen.contains(language)
                Button { (languages, note) = languages.ticking(language) } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(language.label).foregroundStyle(Color.primary)
                            let sent = language.needsAI ? "read by the AI, pages are sent to Anthropic" : "", more: String = [language.english, sent].filter { !$0.isEmpty }.joined(separator: " · ")
                            if !more.isEmpty { Text(more).font(.footnote).foregroundStyle(.secondary) }
                        }
                        Spacer(minLength: 0)
                        if on { Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(Color.brand) }
                    }
                    .frame(minHeight: 32)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
            .bottomBar { if let note { Text(note).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading).padding(16) } }
            .animation(.default, value: note)
            .navigationTitle("Languages to detect")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        onChoose(languages)
                        dismiss()
                    }
                }
            }
        }
    }
}

// MARK: - Details

/// What of use is in the text, by kinds, each with what can be done with it.
struct TextDetailsView: View {
    @ObservedObject var model: GetTextModel
    @ObservedObject var job: ToolJob
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var only: TextDetailKind?
    @State private var copied: TextDetail?
    @State private var date: TextDate?

    var body: some View {
        let all: [TextDetail] = (model.names ?? []) + model.details
        let kinds: [TextDetailKind] = TextDetailKind.allCases.filter { k in all.contains { $0.kind == k } }
        // A new search may have found none of the kind that was chosen.
        let shown: TextDetailKind? = only.flatMap { kinds.contains($0) ? $0 : nil }
        NavigationStack {
            List {
                if kinds.count > 1 {
                    Section { filter(kinds, shown) }.listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                }
                ForEach(kinds.filter { shown == nil || shown == $0 }) { kind in
                    Section(kind.many) { ForEach(all.filter { $0.kind == kind }, id: \.self) { row($0) } }
                }
                if Claude.isAvailable, model.names == nil {
                    Section {
                        if let what = job.doing {
                            HStack(spacing: 12) {
                                ProgressView()
                                Text("\(what)…")
                                Spacer(minLength: 0)
                                Button("Stop") { job.stop() }.buttonStyle(.borderless)
                            }
                        } else { Button("Find names and businesses") { model.findNames() } }
                    } footer: { Text("The text is sent to Anthropic for this.") }
                } else if model.names?.isEmpty == true {
                    Section { Text("No names were found.").foregroundStyle(.secondary) }
                }
            }
            .navigationTitle("Details")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(job.problem ?? "") }
            .sheet(item: $date) { TextCalendarEntry(date: $0) { date = nil }.ignoresSafeArea() }
        }
        .presentationDetents([.medium, .large])
        .task(id: copied) {
            try? await Task.sleep(for: .seconds(2))
            if !Task.isCancelled { copied = nil }
        }
        // Whatever goes on in here ends with it.
        .onDisappear { job.stop() }
    }

    private func filter(_ kinds: [TextDetailKind], _ shown: TextDetailKind?) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                chip("All", shown == nil) { only = nil }
                ForEach(kinds) { k in chip(k.many, shown == k) { only = k } }
            }
        }
        .scrollIndicators(.hidden)
    }

    private func chip(_ title: String, _ on: Bool, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            Text(title).font(.subheadline.weight(.medium)).foregroundStyle(on ? Color.white : Color.primary)
                .padding(.horizontal, 14).frame(minHeight: 44)
                .background(on ? Color.brand : Color.card, in: Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private func row(_ d: TextDetail) -> some View {
        HStack(spacing: 0) {
            Text(d.value).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading)
            switch d.kind {
            case .phone: act("phone", "Call \(d.value)") { open("tel:" + d.value.filter { $0.isASCII && ($0.isNumber || $0 == "+") }) }
            case .email: act("envelope", "New mail to \(d.value)") { open("mailto:" + escaped(d.value)) }
            case .link: act("safari", "Open \(d.value)") { open(TextDetails.address(of: d.value)) }
            case .address: act("map", "Show \(d.value) on a map") { open("https://maps.apple.com/?q=" + escaped(d.value.textLines.joined(separator: ", "))) }
            case .date: if let day = d.day { act("calendar.badge.plus", "Add \(d.value) to the calendar") { date = TextDate(day: day) } }
            default: EmptyView()
            }
            act(copied == d ? "checkmark" : "doc.on.doc", "Copy \(d.value)") {
                UIPasteboard.general.string = d.value
                copied = d
            }
        }
        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 4))
    }

    private func act(_ symbol: String, _ label: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { Image(systemName: symbol).frame(width: 44, height: 44) }.buttonStyle(.borderless).accessibilityLabel(label)
    }

    private func escaped(_ text: String) -> String { text.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "@._-"))) ?? "" }

    private func open(_ address: String) {
        guard let url = URL(string: address) else { return job.problem = "This can’t be opened." }
        openURL(url) { if !$0 { job.problem = "No app on this iPhone opens this." } }
    }
}

/// A day in a text, for the calendar.
private struct TextDate: Identifiable {
    let id = UUID()
    var day: DateComponents
}

/// A new entry in the calendar, as iOS shows it: it needs no access to the calendar, and only the user saves it.
private struct TextCalendarEntry: UIViewControllerRepresentable {
    var date: TextDate
    var onDone: () -> Void

    func makeUIViewController(context: Context) -> EKEventEditViewController {
        let store = EKEventStore(), event = EKEvent(eventStore: store), start = Calendar.current.date(from: date.day) ?? Date()
        // A day without a time lasts the whole day.
        event.isAllDay = date.day.hour == nil
        event.startDate = start
        event.endDate = event.isAllDay ? start : start.addingTimeInterval(3600)
        let entry = EKEventEditViewController()
        entry.eventStore = store
        entry.event = event
        entry.editViewDelegate = context.coordinator
        return entry
    }

    func updateUIViewController(_ entry: EKEventEditViewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(onDone) }

    final class Coordinator: NSObject, EKEventEditViewDelegate {
        let onDone: () -> Void
        init(_ onDone: @escaping () -> Void) { self.onDone = onDone }
        func eventEditViewController(_ controller: EKEventEditViewController, didCompleteWith action: EKEventEditViewAction) { onDone() }
    }
}
