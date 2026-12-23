import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// "Web page": an address, simplify and pictures options, paper; Preview loads it and opens the
/// print screen.
struct WebPageComposer: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @State private var address: String
    @AppStorage("web.simplify") private var simplify = false
    @AppStorage("web.images") private var images = true
    @State private var loading = false
    @State private var error: String?
    @State private var clipboardHasLink = false
    @State private var page = WebPagePDF()
    /// Bumped by Cancel, so a page still finishing is dropped.
    @State private var attempt = 0
    @FocusState private var focused: Bool

    init(address: String) {
        _address = State(initialValue: address)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("example.com/article", text: $address)
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.go)
                        .focused($focused)
                        .onSubmit(load)
                        .disabled(loading)
                    if clipboardHasLink && !loading {
                        // The system paste button reads the clipboard without iOS asking first.
                        PasteButton(supportedContentTypes: [.url, .plainText]) { providers in
                            Task { await paste(providers) }
                        }
                        .labelStyle(.titleAndIcon)
                        .buttonBorderShape(.capsule)
                    }
                } header: {
                    Text("Web address")
                } footer: {
                    if let error {
                        Text(error).foregroundStyle(.red)
                    }
                }

                Section {
                    Toggle(isOn: $simplify) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Simplify page")
                            Text("Keeps the article, leaves out menus and ads").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    Toggle(isOn: $images) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Print pictures")
                            Text("Turn off to save ink").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    PaperPicker()
                }
                .disabled(loading)
            }
            .navigationTitle("Web page")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        cancelLoad()
                        dismiss()
                    }
                }
            }
            .bottomBar {
                ComposerFooter(title: "Preview", busy: loading ? "Loading page" : nil,
                               disabled: address.trimmingCharacters(in: .whitespaces).isEmpty,
                               action: load, cancel: cancelLoad)
            }
        }
        .task { await checkClipboard() }
        .onAppear { if address.isEmpty && !DemoMode.isOn { focused = true } }
        .onDisappear { page.cancel() }
    }

    /// Whether the clipboard looks like it holds a link, without reading it (no paste prompt).
    private func checkClipboard() async {
        let board = UIPasteboard.general
        if board.hasURLs {
            clipboardHasLink = true
        } else if board.hasStrings {
            let link: PartialKeyPath<UIPasteboard.DetectedValues> = \UIPasteboard.DetectedValues.probableWebURL
            let found = try? await board.detectedPatterns(for: [link])
            clipboardHasLink = found?.contains(link) == true
        }
    }

    private func paste(_ providers: [NSItemProvider]) async {
        for provider in providers {
            if provider.canLoadObject(ofClass: URL.self), let url = await Self.load(URL.self, from: provider) {
                address = url.absoluteString
                return
            }
            if provider.canLoadObject(ofClass: String.self), let text = await Self.load(String.self, from: provider) {
                // The first thing in the text that looks like a link, or the text itself.
                let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue)
                let match = detector?.firstMatch(in: text, range: NSRange(text.startIndex..., in: text))
                address = match?.url?.absoluteString ?? text.trimmingCharacters(in: .whitespacesAndNewlines)
                return
            }
        }
    }

    private static func load<T: _ObjectiveCBridgeable>(_ type: T.Type, from provider: NSItemProvider) async -> T?
    where T._ObjectiveCType: NSItemProviderReading {
        await withCheckedContinuation { c in
            _ = provider.loadObject(ofClass: type) { value, _ in c.resume(returning: value) }
        }
    }

    private func load() {
        guard !loading else { return }
        guard let url = WebPagePDF.address(address) else {
            error = "Enter a web address, like example.com/article."
            return
        }
        address = url.absoluteString
        focused = false
        error = nil
        loading = true
        attempt += 1
        let mine = attempt
        let paper = state.options.paper.size
        let options = WebPagePDF.Options(simplify: simplify, images: images)
        Task {
            do {
                let result = try await page.render(url, options: options, paper: paper)
                guard mine == attempt else { return }
                loading = false
                guard let doc = PrintDocument.pdf(result.pdf, title: result.title) else {
                    error = WebPagePDF.Failure.empty.localizedDescription
                    return
                }
                WebText.shared.finish(doc)
            } catch {
                guard mine == attempt else { return }
                loading = false
                if !(error is CancellationError) { self.error = error.localizedDescription }
            }
        }
    }

    private func cancelLoad() {
        guard loading else { return }
        attempt += 1
        loading = false
        page.cancel()
    }
}

/// "Text": a plain editor, text size, margins and paper; Preview lays it out and opens the print
/// screen.
struct TextComposer: View {
    static let sizeKey = "text.fontSize"
    static let marginsKey = "text.margins"

    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @State private var text = WebText.shared.textDraft
    @AppStorage(TextComposer.sizeKey) private var fontSize = TextPages.defaultFontSize
    @AppStorage(TextComposer.marginsKey) private var margins = TextPages.Margins.normal
    @State private var working = false
    @FocusState private var focused: Bool

    private var isEmpty: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextEditor(text: $text)
                        .focused($focused)
                        .frame(minHeight: 220)
                        .overlay(alignment: .topLeading) {
                            if text.isEmpty {
                                Text("Type or paste text")
                                    .foregroundStyle(.tertiary)
                                    .padding(.top, 8)
                                    .padding(.leading, 5)
                                    .allowsHitTesting(false)
                            }
                        }
                } footer: {
                    if !isEmpty {
                        Text(Self.count(text))
                    }
                }

                Section {
                    Stepper(value: $fontSize, in: TextPages.fontSizes) {
                        HStack {
                            Text("Text size")
                            Spacer()
                            Text("\(fontSize) pt").foregroundStyle(.secondary).monospacedDigit()
                        }
                    }
                    Picker("Margins", selection: $margins) {
                        ForEach(TextPages.Margins.allCases) { Text($0.label).tag($0) }
                    }
                    .remadeForAccent()
                    PaperPicker()
                }
                .disabled(working)
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Text")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .primaryAction) {
                    Button("Clear") { text = "" }.disabled(text.isEmpty || working)
                }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") { focused = false }
                }
            }
            .bottomBar {
                ComposerFooter(title: "Preview", busy: working ? "Laying out pages" : nil,
                               disabled: isEmpty, action: preview, cancel: nil)
            }
        }
        .onAppear { if text.isEmpty && !DemoMode.isOn { focused = true } }
        .onChange(of: text) { _, now in WebText.shared.textDraft = now }
    }

    private func preview() {
        guard !isEmpty, !working else { return }
        focused = false
        working = true
        let text = self.text
        let size = CGFloat(fontSize)
        let inset = margins.points
        let paper = state.options.paper.size
        Task {
            let data = await Task.detached(priority: .userInitiated) {
                TextPages.pdf(text, fontSize: size, margins: inset, paper: paper)
            }.value
            working = false
            if let doc = PrintDocument.pdf(data, title: TextPages.title(for: text)) {
                WebText.shared.finish(doc)
            }
        }
    }

    private static func count(_ text: String) -> String {
        let words = text.split(whereSeparator: { $0.isWhitespace || $0.isNewline }).count
        return words == 1 ? "1 word" : "\(words) words"
    }
}

/// The paper the pages are laid out on; the same setting as the print screen's Paper.
private struct PaperPicker: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Picker("Paper", selection: $state.options.paper) {
            ForEach(Paper.allCases) { Text($0.label).tag($0) }
        }
        .remadeForAccent()
    }
}

/// The bottom bar's main button, with a spinner and Cancel while it works.
private struct ComposerFooter: View {
    var title: String
    /// What is happening, while busy.
    var busy: String?
    var disabled: Bool
    var action: () -> Void
    var cancel: (() -> Void)?

    var body: some View {
        HStack(spacing: 12) {
            if let busy {
                ProgressView()
                Text(busy).font(.subheadline).foregroundStyle(.secondary)
                Spacer()
                if let cancel {
                    Button("Stop", action: cancel)
                        .secondaryActionStyle()
                        .controlSize(.large)
                }
            } else {
                Button(action: action) {
                    Text(title).font(.headline).frame(maxWidth: .infinity)
                }
                .primaryActionStyle()
                .controlSize(.large)
                .disabled(disabled)
            }
        }
        .frame(minHeight: 50)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}
