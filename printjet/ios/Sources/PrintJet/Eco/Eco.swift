import SwiftUI

/**
 Pages that didn't need paper, counted on this iPhone each time they leave PrintJet as a file: to another
 app, or to a place in the Files app. What is scanned, printed or kept in My files doesn't count.
 */
@MainActor
final class Eco: ObservableObject {
    static let shared = Eco()

    private static let pagesKey = "ecoPages", toldKey = "ecoTold", onKey = "ecoOn"

    @Published private(set) var state: EcoState {
        didSet {
            guard !DemoMode.isOn, state != oldValue else { return }
            let kept = UserDefaults.standard
            kept.set(state.on, forKey: Self.onKey)
            kept.set(state.pages, forKey: Self.pagesKey)
            kept.set(state.told?.rawValue, forKey: Self.toldKey)
        }
    }

    private init() {
        if DemoMode.isOn {
            let news = DemoMode.screen == "eco-news"
            state = EcoState(pages: 137, told: news ? .firstLeaves : .seedling)
        } else {
            let kept = UserDefaults.standard
            state = EcoState(on: kept.object(forKey: Self.onKey) as? Bool ?? true, pages: kept.integer(forKey: Self.pagesKey), told: kept.string(forKey: Self.toldKey).flatMap(EcoLevel.init))
        }
    }

    var on: Bool {
        get { state.on }
        set { state.on = newValue }
    }

    func tell(_ level: EcoLevel) { state.tell(level) }

    /// These files went elsewhere. [pages]: of the documents they were made from, where that is known.
    func left(_ files: [URL], pages: Int = 0) {
        guard state.on, !files.isEmpty else { return }
        Task {
            let made = (try? await aside { files.reduce(0) { $0 + Self.pages(in: $1) } }) ?? 0
            state.count(EcoPages.shared(documents: pages, made: made))
        }
    }

    /// The iPhone's share sheet was closed. [items]: what it was given; words and links aren't pages.
    func shared(_ activity: UIActivity.ActivityType?, _ done: Bool, _ items: [Any], pages: Int = 0) {
        guard done, EcoPages.leaves(activity?.rawValue, app: Bundle.main.bundleIdentifier ?? "") else { return }
        left(items.compactMap { $0 as? URL }.filter(\.isFileURL), pages: pages)
    }

    nonisolated private static func pages(in file: URL) -> Int {
        let kind = DocKind.of(file.pathExtension)
        return EcoPages.of(kind, pdf: kind == .pdf ? CGPDFDocument(file as CFURL)?.numberOfPages : nil)
    }
}

/// Shares one file as it is, with the iPhone's share sheet.
struct ShareFileButton<Content: View>: View {
    var file: URL
    @ViewBuilder var label: Content
    @State private var sharing: MadeFiles?

    var body: some View {
        Button { sharing = MadeFiles(urls: [file]) } label: { label }
            .sheet(item: $sharing) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
    }
}
