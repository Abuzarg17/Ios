import SwiftUI

/// Get text: the text of a photo or a PDF, to correct, copy and save, and the details in it.
struct GetTextView: View {
    var start: ToolStart
    @StateObject private var model = GetTextModel()

    var body: some View { TextSteps(start: start, model: model, job: model.job) }
}

/// What the tool shows, from choosing a file to its corrected text, and what it has to ask on the way.
private struct TextSteps: View {
    var start: ToolStart
    @ObservedObject var model: GetTextModel
    @ObservedObject var job: ToolJob
    @EnvironmentObject private var nav: Navigator
    @Environment(\.dismiss) private var dismiss
    @State private var page = 0
    @State private var looking = false
    @State private var choosing = false
    @State private var chosen: TextLanguages?
    @State private var password = ""
    /// How many screens were open with this one on top; 0 before it was.
    @State private var depth = 0

    var body: some View {
        content
            .background(Color.page)
            .navigationTitle(start.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar(model.work == nil ? .automatic : .hidden, for: .tabBar)
            .navigationBarBackButtonHidden(holds)
            .toolbar {
                if holds { ToolbarItem(placement: .cancellationAction) { Button(action: back) { Image(systemName: "chevron.backward") }.accessibilityLabel("Back") } }
            }
            // After the sheet has gone: the choice may lead to a question.
            .sheet(isPresented: $choosing, onDismiss: {
                if let chosen { model.choose(chosen) }
                chosen = nil
            }) {
                TextLanguagesView(languages: model.languages) { chosen = $0 }.themedPresentation()
            }
            .modifier(TextQuestions(model: model, job: job, isCovered: looking))
            .alert("Enter password", isPresented: Binding(get: { model.locked != nil }, set: { _ in }), presenting: model.locked) { _ in
                SecureField("Password", text: $password)
                Button("Open") {
                    let typed = password
                    password = ""
                    // After the alert has gone: a wrong password shows it again.
                    Task { model.unlock(typed) }
                }
                Button("Cancel", role: .cancel) {
                    password = ""
                    model.skipLocked()
                }
            } message: { Text($0.wrong ? "That password doesn't open “\($0.file.name)”. Try again." : "“\($0.file.name)” is locked.") }
            .onAppear {
                guard depth == 0 else { return }
                depth = nav.path.count
                if !start.files.isEmpty { model.open(start.files) }
                if DemoMode.screen == "tool-text-languages" { choosing = true }
            }
            // Left with Back; a screen on top of this one leaves it at work.
            .onDisappear { if nav.path.count < depth { model.close() } }
            .task(id: model.work != nil) { if model.work != nil, let screen = DemoMode.screen { looking = model.demo(screen) } }
    }

    @ViewBuilder
    private var content: some View {
        if let r = model.reading {
            TextProgress(title: "Reading page \(r.page + 1) of \(model.edits.pages.count)", part: r.of > 1 ? Double(r.done) / Double(r.of) : nil, hint: hint(r)) { model.stop() }
        } else if model.work == nil, job.isBusy || depth == 0 && !start.files.isEmpty {
            TextProgress(title: "Opening…", part: job.progress) { model.stop() }
        } else if model.work == nil {
            ToolStartView(tool: .text, title: start.title, message: "Take the text out of a photo or PDF. Correct it next to the page, copy it, or save it.", many: true) { model.open($0) }
                .bottomBar {
                    TextLanguageButton(languages: model.languages) { choosing = true }.controlSize(.large).padding(.horizontal, 16).padding(.vertical, 10)
                }
        } else if let converted = model.converted {
            TextConvertedView(model: model, job: job, converted: converted)
        } else {
            TextCorrecting(model: model, job: job, page: $page, looking: $looking) { choosing = true }
        }
    }

    private func hint(_ r: GetTextModel.Reading) -> String? {
        let open = "Leave PrintJet open: the iPhone stops apps that aren’t."
        return r.ai ? "The AI is reading. This can take a minute for each page. \(open)" : r.of > 1 ? open : nil
    }

    /// Back does something else than to leave.
    private var holds: Bool { !model.isFree || model.converted != nil || model.loses != nil }

    /// Ends what is going on, or leaves; asks before something gets lost.
    private func back() {
        if !model.isFree {
            model.stop()
            // Nothing to show and nothing to lose.
            if model.work == nil || model.converted == nil && model.loses == nil && model.edits.pages.allSatisfy({ $0 == nil }) { dismiss() }
        } else if let converted = model.converted {
            guard !converted.saved else { return model.dropConverted() }
            model.question = TextQuestion(title: "Discard the converted pages?", text: "They weren’t saved. The text itself stays.", yes: "Discard", no: "Keep them", loses: true) { model.dropConverted() }
        } else if let lost = model.loses {
            model.question = TextQuestion(title: "Leave without saving?", text: lost, yes: "Leave", no: "Stay", loses: true) { dismiss() }
        } else { dismiss() }
    }
}

/// What the work has to ask, and what went wrong with it. [isCovered]: a sheet lies over it, which tells the problems itself.
struct TextQuestions: ViewModifier {
    @ObservedObject var model: GetTextModel
    @ObservedObject var job: ToolJob
    var isCovered = false

    func body(content: Content) -> some View {
        content
            .alert(model.question?.title ?? "", isPresented: Binding(get: { model.question != nil }, set: { if !$0 { model.question = nil } }), presenting: model.question) { q in
                // After the alert has gone: one question can lead to the next.
                Button(q.yes, role: q.loses ? .destructive : nil) { Task { q.act() } }
                Button(q.no, role: .cancel) {}
            } message: { Text($0.text) }
            .alert("That didn't work", isPresented: Binding(get: { job.problem != nil && !isCovered }, set: { if !$0 { job.problem = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(job.problem ?? "") }
    }
}

/// In the middle of the screen while something takes its time.
struct TextProgress: View {
    var title: String
    var part: Double?
    var hint: String?
    var onStop: () -> Void

    var body: some View {
        ViewThatFits(in: .vertical) {
            all
            ScrollView { all }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var all: some View {
        VStack(spacing: 16) {
            Text(title).font(.headline).multilineTextAlignment(.center).accessibilityAddTraits(.updatesFrequently)
            if let part {
                ProgressView(value: part)
                Text(part.formatted(.percent.precision(.fractionLength(0)))).font(.subheadline).monospacedDigit().foregroundStyle(.secondary)
            } else { ProgressView().controlSize(.large) }
            if let hint { Text(hint).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center) }
            Button("Stop", action: onStop).controlSize(.large).secondaryActionStyle()
        }
        .frame(maxWidth: 420)
        .padding(32)
        .frame(maxWidth: .infinity)
    }
}

struct TextLanguageButton: View {
    var languages: TextLanguages
    var onTap: () -> Void

    var body: some View {
        Button(action: onTap) { Label(languages.label(), systemImage: "globe").lineLimit(1).frame(minHeight: 30) }
            .secondaryActionStyle()
            .accessibilityLabel("Language: \(languages.label())")
    }
}
