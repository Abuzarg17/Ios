import SwiftUI

/// Read aloud: a document read by the iPhone's voice, also with the screen off.
struct ListenView: View {
    @StateObject private var model = ListenModel()
    @State private var start: ToolStart
    @EnvironmentObject private var nav: Navigator
    @Environment(\.dismiss) private var dismiss
    @State private var asPages = DemoMode.screen == "tool-listen-pages"
    @State private var languages = DemoMode.screen == "tool-listen-language"
    @State private var follows = true
    @State private var password = ""
    /// The screens that were open with this one on top.
    @State private var path: [Route] = []

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if let r = model.reading { reader(r) } else if model.work != nil || model.locked != nil {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity).navigationTitle("Read aloud")
            } else {
                ToolStartView(tool: .listen, title: "Read aloud", message: "The iPhone reads a PDF, a picture, a Word file or a text to you, without the internet.") {
                    if let file = $0.first { model.open(file) }
                }
            }
        }
        .background(Color.page)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .alert(model.wrongPassword ? "Wrong password" : "Enter password", isPresented: shows(model.locked != nil && model.work == nil), presenting: model.locked) { _ in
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
        } message: { Text("“\($0.name)” is locked.") }
        .alert("Read aloud", isPresented: Binding(get: { trouble != nil }, set: { if !$0 { model.message = nil; model.player.dismissProblem() } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(trouble ?? "") }
        .alert("No text found", isPresented: $model.empty) {
            if model.reading?.more == true { Button("Read all pages") { model.readAll() } }
            Button("Close", role: .cancel) { dismiss() }
        } message: { Text("There is nothing in this document that can be read aloud.") }
        .sheet(isPresented: $languages) { ListenLanguages(model: model).presentationDetents([.medium, .large]).themedPresentation() }
        .task {
            if let file = start.files.first { model.open(file, at: start.page) }
            start.files = []
        }
        .onAppear { path = nav.path }
        // Left with Back, or by something that opened other screens; not when one lies on top.
        .onDisappear { if !nav.path.starts(with: path) { model.close() } }
    }

    private func shows(_ what: Bool) -> Binding<Bool> { Binding(get: { what }, set: { _ in }) }

    /// Why nothing is read.
    private var trouble: String? {
        if let message = model.message { return message }
        switch model.now?.problem {
        case .noVoice: return "This iPhone has no voice for \(ListenLanguages.name(model.now?.language ?? "")). Add one in \(ListenLanguages.settings), or choose another language."
        case .stopped: return "The voice stopped. Tap Play to try again."
        case .soundInUse: return "The sound can't be used now. A call or another app may have it. Tap Play when that is over."
        case nil: return nil
        }
    }

    // MARK: - The reader

    private func reader(_ r: ListenReading) -> some View {
        VStack(spacing: 0) {
            if Claude.isAvailable, r.hasText {
                VStack(spacing: 6) {
                    Picker("Listen to", selection: Binding(get: { r.part }, set: { follows = true; model.choose($0) })) {
                        Text("Full text").tag(ListenPart.text)
                        Text("AI summary").tag(ListenPart.summary)
                    }
                    .pickerStyle(.segmented)
                    .disabled(model.work != nil && model.work != .summarising)
                    if r.part == .text, r.summary == nil { ToolHint("For a summary the text is sent to Anthropic.") }
                }
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            content(r).frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .bottomBar { ListenBar(model: model) { languages = true } }
        .navigationTitle(r.part == .summary ? "AI summary" : r.file.name)
        .toolbar {
            if r.paged, r.hasText {
                ToolbarItem(placement: .primaryAction) {
                    Button { asPages.toggle() } label: { Image(systemName: asPages ? "text.alignleft" : "doc.richtext") }
                        .accessibilityLabel(asPages ? "Show the text" : "Show the pages")
                }
            }
        }
    }

    @ViewBuilder
    private func content(_ r: ListenReading) -> some View {
        let sentence = model.now.flatMap { $0.script === r.current ? $0.sentence : nil }
        // Until there is a text, too: it is the document that was opened.
        if r.paged, asPages || !r.hasText {
            if let pdf = r.pdf { ListenPdf(pdf: pdf, page: r.part == .text ? sentence?.page ?? model.first : nil) } else { ListenPicture(file: r.file) }
        } else if let script = r.current {
            ListenWords(script: script, numbered: r.part == .text && r.pages.count > 1, sentence: sentence, follows: $follows) { model.read(from: $0) }
                .overlay(alignment: .bottom) {
                    if !follows, sentence != nil { Button("Back to where it reads") { follows = true }.primaryActionStyle().padding(.bottom, 12) }
                }
        } else if model.work == .summarising {
            Text("Writing a summary…").foregroundStyle(.secondary)
        } else if model.work != nil { ProgressView() } else if r.part == .summary {
            // It was stopped, or the AI couldn't be reached.
            EmptyStateView(symbol: "text.append", title: "No summary yet", message: "Tap Play to have it written.") {}
        }
    }
}

/// Where it is, and the buttons; above them what is still being read, or the way to the rest of the text.
private struct ListenBar: View {
    @ObservedObject var model: ListenModel
    var onLanguage: () -> Void
    @State private var dragged: Double?
    @Environment(\.verticalSizeClass) private var height

    var body: some View {
        let now = model.now, total = now?.total ?? 0, at = dragged ?? now?.elapsed ?? 0
        // Lying down there is little room: the times beside the slider.
        let low = height == .compact
        VStack(spacing: 8) {
            more
            HStack(spacing: 12) {
                if low { time(at, now) }
                Slider(value: Binding(get: { min(at, max(total, 0.1)) }, set: { dragged = $0 }), in: 0...max(total, 0.1)) { moving in
                    guard !moving, let to = dragged else { return }
                    model.player.seek(seconds: to)
                    dragged = nil
                }
                .disabled(now == nil)
                .accessibilityLabel("Position")
                .accessibilityValue("\(Self.clock(at)) of about \(Self.clock(total))")
                .accessibilityAdjustableAction { model.player.skip($0 == .increment ? 10 : -10) }
                if low { time(total, now) }
            }
            if !low { HStack { time(at, now); Spacer(); time(total, now) } }
            HStack {
                speed(now)
                Spacer()
                button("gobackward.10", "Back 10 seconds") { model.player.skip(-10) }
                Spacer()
                play(now)
                Spacer()
                button("goforward.10", "Forward 10 seconds") { model.player.skip(10) }
                Spacer()
                button("globe", "Language\((now?.spoken).map { ": \(ListenLanguages.name($0))" } ?? "")", onLanguage).frame(minWidth: 64)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(maxWidth: 680)
        .frame(maxWidth: .infinity)
        // Larger would leave no room for the text.
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    @ViewBuilder
    private var more: some View {
        if let doing {
            HStack {
                Text(doing).monospacedDigit()
                Spacer()
                Button("Cancel") { model.cancelWork() }.frame(minHeight: 44)
            }
            .font(.subheadline)
        } else if let r = model.reading, r.more, r.hasText {
            HStack {
                Text(r.pdf.map { "Pages 1 to \(r.pages.count) of \($0.pageCount)" } ?? "The beginning of the text").foregroundStyle(.secondary)
                Spacer()
                Button(r.pdf == nil ? "Read all" : "Read all pages") { model.readAll() }.frame(minHeight: 44)
            }
            .font(.subheadline)
        }
    }

    private var doing: String? {
        switch model.work {
        case .opening: "Getting the text"
        case .recognising(let percent): "Recognising text: \(percent) %"
        case .summarising: "Writing a summary"
        case nil: nil
        }
    }

    private func time(_ seconds: Double, _ now: ListenPlaying?) -> some View {
        Text(now == nil ? " " : Self.clock(seconds)).font(.caption).monospacedDigit().foregroundStyle(.secondary).accessibilityHidden(true)
    }

    /// Minutes and seconds, never hours: 75:00.
    private static func clock(_ seconds: Double) -> String { String(format: "%02d:%02d", Int(max(0, seconds)) / 60, Int(max(0, seconds)) % 60) }

    private func button(_ symbol: String, _ name: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: symbol).font(.title2).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()) }
            .disabled(model.now == nil)
            .accessibilityLabel(name)
    }

    private func play(_ now: ListenPlaying?) -> some View {
        let waits = now?.status == .preparing || now == nil && model.work != nil
        return Button { model.playOrPause() } label: {
            Group {
                if waits { ProgressView().tint(.white) } else { Image(systemName: now?.status == .playing ? "pause.fill" : "play.fill").font(.title) }
            }
            .frame(width: 40, height: 40)
        }
        .primaryActionStyle()
        .buttonBorderShape(.circle)
        .accessibilityLabel(waits ? "Getting ready" : now?.status == .playing ? "Pause" : "Play")
    }

    private func speed(_ now: ListenPlaying?) -> some View {
        Menu {
            Picker("Speed", selection: Binding(get: { now?.speed ?? 1 }, set: { model.player.setSpeed($0) })) {
                ForEach(ListenPlayer.speeds, id: \.self) { Text("\($0.formatted())×").tag($0) }
            }
        } label: { Text("\((now?.speed ?? 1).formatted())×").font(.headline).monospacedDigit().frame(minWidth: 64, minHeight: 44).contentShape(Rectangle()) }
            .disabled(now == nil)
            .accessibilityLabel("Speed")
            .accessibilityValue("\((now?.speed ?? 1).formatted())×")
    }
}

/// Another language for the voice.
private struct ListenLanguages: View {
    @ObservedObject var model: ListenModel
    @Environment(\.dismiss) private var dismiss

    /// PrintJet speaks English, whatever the iPhone speaks.
    static func name(_ language: String) -> String { Locale(identifier: "en_GB").localizedString(forIdentifier: language) ?? (language.isEmpty ? "this language" : language) }

    /// Where voices are added.
    static var settings: String {
        if #available(iOS 26, *) { return "Settings, Accessibility, Read & Speak, Voices" }
        return "Settings, Accessibility, Spoken Content, Voices"
    }

    var body: some View {
        let all = model.player.languages.map { (code: $0, name: Self.name($0)) }.sorted { $0.name < $1.name }
        NavigationStack {
            List {
                Section {
                    ForEach(all, id: \.code) { language in
                        Button {
                            dismiss()
                            model.speak(language.code)
                        } label: {
                            HStack {
                                Text(language.name).foregroundStyle(Color.primary)
                                Spacer()
                                if language.code == model.now?.spoken { Image(systemName: "checkmark").foregroundStyle(Color.brand) }
                            }
                        }
                        .accessibilityAddTraits(language.code == model.now?.spoken ? .isSelected : [])
                    }
                } footer: { Text(all.isEmpty ? "They show once the voice has started." : "More voices, and better ones: \(Self.settings).") }
            }
            .navigationTitle("Language")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }
}
