import SwiftUI
import UniformTypeIdentifiers

/**
 The Web page and Text sources: which of their screens is showing, and the document one made.

 Both screens are sheets over the tabs (`webTextComposer()` on RootView). A finished document is
 opened in the print screen once its sheet has gone, so the two presentations never overlap.
 Also takes the links, text and .txt files handed to PrintJet from other apps (`handle`).
 */
@MainActor
final class WebText: ObservableObject {
    static let shared = WebText()

    enum Composer: Identifiable, Equatable {
        /// The Web page screen, with an address filled in (or "").
        case web(String)
        /// The Text screen, with text filled in (or "").
        case text(String)

        var id: String {
            switch self {
            case .web(let address): "web:" + address
            case .text: "text"
            }
        }
    }

    @Published var composer: Composer?
    /// Opened in the print screen when the sheet has gone.
    private var ready: PrintDocument?
    /// What was typed in the Text screen, kept while PrintJet runs.
    var textDraft = ""

    /// Text longer than this skips the editor and goes straight to the preview.
    private static let editorLimit = 100_000

    /// Where the text on the screen is from, where My files know.
    private var origin: PrintOrigin?
    /// What was typed before a private text came: that one isn't kept for the next time.
    private var ownDraft: String?

    /// The private text on the screen.
    var shownOrigin: PrintOrigin? { composer != nil && origin?.isPrivate == true ? origin : nil }

    private func show(_ new: Composer, _ from: PrintOrigin?) {
        // A text on the screen stays there.
        origin = shownOrigin.map { .of([$0, from]) } ?? from
        if case .text(let text) = new, !text.isEmpty {
            if from?.isPrivate == true { ownDraft = ownDraft ?? textDraft }
            textDraft = text
        }
        composer = new
    }

    func show(_ composer: Composer, state: AppState, from origin: PrintOrigin? = nil) {
        guard state.document != nil else { return show(composer, origin) }
        // The print screen is up: close it first (unless it is sending), then show the sheet.
        state.closeDocument()
        guard state.document == nil else { return }
        Task {
            try? await Task.sleep(for: .milliseconds(700))
            show(composer, origin)
        }
    }

    /// The composer made [doc]; its sheet goes and the print screen opens.
    func finish(_ doc: PrintDocument) {
        if doc.origin.isPrivate == nil, let origin { doc.origin = origin }
        ready = doc
        composer = nil
    }

    fileprivate func sheetGone(state: AppState) {
        if let ownDraft { textDraft = ownDraft }
        (ownDraft, origin) = (nil, nil)
        guard let doc = ready else { return }
        ready = nil
        state.open(doc)
    }

    // MARK: - From other apps

    /**
     A URL handed to PrintJet: a web address (http, https), a `printjet://web?url=…` or
     `printjet://text?text=…` link (Shortcuts, other apps), a .txt file, or any other file (PDFs and
     pictures, as before).
     */
    /// [origin]: what it was made from; where nothing is said, My files know their own.
    func handle(_ url: URL, state: AppState, from origin: PrintOrigin? = nil, made: Bool = false) {
        let origin = origin ?? (url.isFileURL ? Library.shared.origin(of: url) : nil)
        // A Word or text file is still to be read: it goes when PrintJet locks.
        let made = made && origin?.isPrivate == true
        if made { Handover.printed(url, isRead: false) }
        switch url.scheme?.lowercased() {
        case "http", "https":
            show(.web(url.absoluteString), state: state)
        case "printjet":
            let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
            if url.host == "text" {
                show(.text(value("text") ?? ""), state: state)
            } else {
                show(.web(value("url") ?? ""), state: state)
            }
        default:
            if url.isFileURL, WordImport.isWord(url) {
                // .docx and the like: converted to PDF on the phone (Word/).
                WordImport.shared.open(url, state: state, from: origin)
            } else if url.isFileURL, Self.isPlainText(url) {
                openTextFile(url, state: state, from: origin)
            } else if let doc = PrintDocument.file(at: url) {
                doc.origin = origin ?? PrintOrigin()
                state.open(doc)
                if made { Handover.printed(url, isRead: true) }
            } else if url.isFileURL, WordImport.looksLikeWord(url) {
                // A Word file without its name's extension.
                WordImport.shared.open(url, state: state, from: origin)
            } else if PrintDocument.isLocked(url) {
                state.openError = "This PDF has a password. Make a copy without it with Protect, then print the copy."
            } else {
                state.open(nil)
            }
        }
    }

    static func isPlainText(_ url: URL) -> Bool {
        guard let type = UTType(filenameExtension: url.pathExtension) else { return false }
        return type.conforms(to: .plainText)
    }

    private func openTextFile(_ url: URL, state: AppState, from origin: PrintOrigin?) {
        let copies = ToolCopies.hold([url])
        Task {
            let text = await Task.detached(priority: .userInitiated) { Self.readText(url) }.value
            withExtendedLifetime(copies) {}
            guard let text else {
                state.openError = "PrintJet couldn't read that text file."
                return
            }
            if text.count <= Self.editorLimit {
                show(.text(text), state: state, from: origin)
                return
            }
            // Too long to edit comfortably: lay it out with the usual settings.
            let size = CGFloat(UserDefaults.standard.object(forKey: TextComposer.sizeKey) as? Int ?? TextPages.defaultFontSize)
            let margins = TextPages.Margins(rawValue: UserDefaults.standard.string(forKey: TextComposer.marginsKey) ?? "") ?? .normal
            let paper = state.options.paper.size
            let title = url.deletingPathExtension().lastPathComponent
            let data = await Task.detached(priority: .userInitiated) {
                TextPages.pdf(text, fontSize: size, margins: margins.points, paper: paper)
            }.value
            if state.document != nil { state.closeDocument() }
            let doc = PrintDocument.pdf(data, title: title)
            doc?.origin = origin ?? PrintOrigin()
            state.open(doc)
        }
    }

    nonisolated static func readText(_ url: URL) -> String? {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        var encoding = String.Encoding.utf8
        if let text = try? String(contentsOf: url, usedEncoding: &encoding) { return text }
        guard let data = try? Data(contentsOf: url) else { return nil }
        // Not UTF-8 and no byte order mark: Windows' Western encoding reads anything.
        return String(data: data, encoding: .utf8) ?? String(data: data, encoding: .windowsCP1252)
    }

    // MARK: - Screenshots

    /// Screenshot mode (DemoMode): `web`, `text`, `text-preview` and `web-preview`.
    static func demo(_ screen: String, state: AppState) {
        let sample = """
        Shopping list for Saturday

        Vegetables: tomatoes, onions, spinach, two cucumbers and a bunch of coriander.
        Bakery: one loaf of brown bread, six pav.
        Dairy: milk (2 litres), curd, paneer.

        Remember to pick up the printer paper and the photo paper from the stationery shop on the way back, and ask whether they have the 4×6 glossy packs in stock.
        """
        switch screen {
        case "web":
            Task {
                try? await Task.sleep(for: .milliseconds(600))
                shared.composer = .web("https://en.wikipedia.org/wiki/Printing_press")
            }
        case "text":
            shared.textDraft = sample
            Task {
                try? await Task.sleep(for: .milliseconds(600))
                shared.composer = .text("")
            }
        case "text-preview":
            // The Text screen's own default size, as the real path lays it out.
            let size = CGFloat(UserDefaults.standard.object(forKey: TextComposer.sizeKey) as? Int ?? TextPages.defaultFontSize)
            let data = TextPages.pdf(sample, fontSize: size, margins: TextPages.Margins.normal.points, paper: Paper.a4.size)
            state.open(PrintDocument.pdf(data, title: TextPages.title(for: sample)))
        case "web-preview":
            Task {
                let page = WebPagePDF()
                guard let url = URL(string: "https://en.wikipedia.org/wiki/Printing_press"),
                      let result = try? await page.render(url, options: .init(simplify: true, images: true), paper: Paper.a4.size)
                else { return }
                state.open(PrintDocument.pdf(result.pdf, title: result.title))
            }
        default:
            break
        }
    }
}

extension View {
    /// The Web page and Text screens, shown as sheets when WebText.shared asks for them.
    func webTextComposer() -> some View { modifier(WebTextSheets()) }
}

private struct WebTextSheets: ViewModifier {
    @EnvironmentObject private var state: AppState
    @ObservedObject private var webText = WebText.shared

    func body(content: Content) -> some View {
        content.sheet(item: $webText.composer, onDismiss: { webText.sheetGone(state: state) }) { composer in
            Group {
                switch composer {
                case .web(let address): WebPageComposer(address: address)
                case .text: TextComposer()
                }
            }
            .environmentObject(state)
            .themedPresentation()
        }
    }
}
