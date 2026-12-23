import SwiftUI

/// A tool to open: a part of it if a tile for one was tapped, and the documents it starts with.
struct ToolStart: Hashable {
    var tool: Tool
    var part: Shortcut?
    var files: [ToolFile] = []
    /// The page that was in view, counted from 0.
    var page = 0
    /// The tile's name, where the tool speaks of itself.
    var title: String { part?.title ?? tool.title }
}

/// A screen that can be opened on top of a tab.
enum Route: Hashable {
    case tool(ToolStart)
    case allTools(ToolSection)
    case doc(String)
    case folder(String)
    case bin
    /// The bin of the Safe.
    case safeBin(String)
    case passportPhoto
    /// Search in My files, from Home's search field.
    case search
    /// Paper saved, and whether a document's paper is still needed (Eco/).
    case eco, paperTip

    /// What is private in it stays open as long as this screen is.
    var shows: [String] {
        switch self {
        case .doc(let id), .folder(let id), .safeBin(let id): [id]
        case .tool(let start): start.files.compactMap { $0.doc?.id }
        default: []
        }
    }

    static let docScan = Route.tool(ToolStart(tool: .docScan))
    static let printerScan = Route.tool(ToolStart(tool: .scan))
}

/// The screens open on one tab, the last on top.
@MainActor
final class Navigator: ObservableObject {
    @Published var path: [Route] { didSet { onChange() } }
    /// For PINs that nothing on the screen needs any more (Lock/Locks.swift).
    var onChange: () -> Void = {}

    init(_ path: [Route] = []) { self.path = path }

    /// Asks for the PIN first where there is one: for a folder its own, for a tool also those of what it is given.
    func open(_ route: Route) {
        let docs = route.shows.compactMap { Library.shared[$0] }
        var isTool = false
        if case .tool = route { isTool = true }
        Locks.shared.ask(docs, inside: isTool) { self.path.append(route) }
    }

    func open(_ tool: Tool, _ files: [ToolFile] = [], part: Shortcut? = nil) { open(.tool(ToolStart(tool: tool, part: part, files: files))) }

    /// In the place of the screen on top, so that Back doesn't return to it. [depth]: how many screens were
    /// open with the one it replaces on top; what a notification opened over that one stays in front.
    func replace(with route: Route, depth: Int? = nil) {
        let i = min(depth ?? path.count, path.count) - 1
        if i < 0 { path.append(route) } else { path[i] = route }
    }

    /// Closes the screens on top of [route]; false if it isn't open.
    @discardableResult
    func back(to route: Route, depth: Int? = nil) -> Bool {
        guard let i = path.lastIndex(of: route) else { return false }
        if let depth, depth < path.count {
            guard i < depth else { return false }
            path.removeSubrange(i + 1..<depth)
            return true
        }
        path.removeLast(path.count - 1 - i)
        return true
    }
}

/// A tab whose screens open on top of each other: Home and Files.
struct ToolStack<Root: View>: View {
    @ObservedObject var nav: Navigator
    @ViewBuilder var root: Root

    var body: some View {
        NavigationStack(path: $nav.path) {
            root.navigationDestination(for: Route.self) { RouteScreen(route: $0).environmentObject(nav) }
        }
        .environmentObject(nav)
        .libraryProblems()
    }
}

private struct RouteScreen: View {
    var route: Route

    private var files: [ToolFile] { if case .tool(let start) = route { start.files } else { [] } }

    var body: some View { screen.modifier(OwnsCopies(files: files)) }

    @ViewBuilder
    private var screen: some View {
        switch route {
        case .tool(let start): ToolScreen(start: start)
        case .allTools(let section): AllToolsView(section: section)
        case .doc(let id): DocView(id: id)
        case .folder(let id): FilesView(folder: id)
        case .bin: BinView()
        case .safeBin(let safe): BinView(root: safe)
        case .passportPhoto: PassportView()
        case .search: FilesSearchView()
        case .eco: EcoView()
        case .paperTip: PaperTipView()
        }
    }
}

/// The screen of a tool. A new tool gets its line here and its place in Tool.built.
struct ToolScreen: View {
    @EnvironmentObject private var state: AppState
    @EnvironmentObject private var nav: Navigator
    var start: ToolStart

    var body: some View {
        switch start.tool {
        case .docScan: DocScanView(start: start)
        case .scan: ScanView(mode: .scan)
        case .copy: ScanView(mode: .copy)
        case .ask: AskView(start: start)
        case .merge: MergeView(start: start)
        case .split: SplitView(start: start)
        case .compress: CompressView(start: start)
        case .protect: ProtectView(start: start)
        case .pages: PagesView(start: start)
        case .sign: SignView(start: start)
        case .watermark: WatermarkView(start: start)
        case .edit: EditView(start: start)
        case .text: GetTextView(start: start)
        case .listen: ListenView(start: start)
        case .translate: TranslateView(start: start)
        case .convert: ConvertView(start: start)
        case .share: ShareView(start: start)
        case .zip: ZipView(start: start)
        case .idCard: IdCardView(start: start)
        case .qr: CodesView(start: start)
        case .measure: MeasureView(start: start)
        case .count: CountView(start: start)
        case .maths: MathsView(start: start)
        case .receipt: ReceiptView(start: start)
        // The web address is asked for over the screen in front (ToolAction.start).
        case .web: NotHereYet(start: start)
        }
    }
}

/// In the place of a tool that is still being built; such a tool isn't in Tool.built, so it shows nowhere.
struct NotHereYet: View {
    var start: ToolStart

    var body: some View { EmptyStateView(symbol: start.tool.symbol, title: start.title, message: "This tool isn't in the iPhone version yet.") }
}

extension ToolAction {
    /// What a tap on its tile does. [print] asks for a file to print, [word] for a Word file.
    @MainActor
    func start(_ nav: Navigator, state: AppState, print: () -> Void, word: () -> Void) {
        switch self {
        case .tool(.web): WebText.shared.show(.web(""), state: state)
        case .tool(let tool): nav.open(tool)
        case .part(let part): nav.open(part.tool, part: part)
        case .other(.print): print()
        case .other(.passportPhoto): nav.open(.passportPhoto)
        case .other(.word): word()
        }
    }
}
