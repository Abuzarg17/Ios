import SwiftUI

/// Small tiles, four in a row, each one tap away; fewer in a row when the text is large.
struct ToolGrid: View {
    var actions: [ToolAction]
    var onStart: (ToolAction) -> Void
    @ScaledMetric(relativeTo: .caption) private var narrowest: CGFloat = 74

    var body: some View {
        Card {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: narrowest), spacing: 4, alignment: .top)], spacing: 4) {
                ForEach(actions) { action in
                    Button { onStart(action) } label: {
                        VStack(spacing: 6) {
                            IconBadge(symbol: action.symbol, size: 46)
                            Text(action.title).font(.caption.weight(.medium)).multilineTextAlignment(.center)
                                .lineLimit(3).fixedSize(horizontal: false, vertical: true)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(action.title)
                    .accessibilityHint(action.hint)
                }
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 6)
        }
    }
}

/// A group of tools on Home: its name, "See all", and the first few of them.
struct ToolGroup: View {
    /// Without opening the page with all tools.
    static let few = 8
    var section: ToolSection
    /// Tools Home shows elsewhere.
    var without: [ToolAction] = []
    var onAll: () -> Void
    var onStart: (ToolAction) -> Void

    var body: some View {
        let actions = section.actions.filter { !without.contains($0) }
        if !actions.isEmpty {
            VStack(spacing: 12) {
                HStack {
                    SectionTitle(text: section.title)
                    Button("See all", action: onAll).font(.subheadline.weight(.semibold)).padding(.top, 8)
                        .accessibilityLabel("See all, \(section.title)")
                }
                ToolGrid(actions: Array(actions.prefix(Self.few)), onStart: onStart)
            }
        }
    }
}

/// Every tool, in tabs, with what it is for.
struct AllToolsView: View {
    @EnvironmentObject private var nav: Navigator
    @EnvironmentObject private var state: AppState
    @State private var section: ToolSection
    @State private var printing: PrintSource?
    @StateObject private var keeper = TipKeeper()

    init(section: ToolSection) { _section = State(initialValue: ToolSection.here.contains(section) ? section : ToolSection.here.first ?? .scan) }

    var body: some View {
        ScrollViewReader { list in
        ScrollView {
            VStack(spacing: 12) {
                Picker("Tools", selection: $section) {
                    ForEach(ToolSection.here) { Text($0.tab).tag($0) }
                }
                .pickerStyle(.segmented)
                .sensoryFeedback(.selection, trigger: section)
                .id("top")
                TipCard(tips: keeper.tips.of(section), onClose: keeper.close) { start($0) }.id(section)
                Card {
                    ForEach(Array(section.actions.enumerated()), id: \.element.id) { i, action in
                        if i > 0 { Divider().padding(.leading, 68) }
                        Button { start(action) } label: {
                            HStack(spacing: 14) {
                                IconBadge(symbol: action.symbol, size: 38)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(action.title).font(.body.weight(.medium))
                                    Text(action.hint).font(.footnote).foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                            }
                            .multilineTextAlignment(.leading)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 10)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(16)
        }
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button(keeper.tips.anyOpen ? "Hide tips" : "Show tips") {
                    withAnimation {
                        keeper.show(!keeper.tips.anyOpen)
                        // They stand at the top: there they are seen at once.
                        if keeper.tips.anyOpen { list.scrollTo("top", anchor: .bottom) }
                    }
                }
            }
        }
        }
        .background(Color.page)
        .navigationTitle("All tools")
        .navigationBarTitleDisplayMode(.inline)
        .printImporter($printing)
        .onAppear { LastSection.now = section }
        .onChange(of: section) { _, now in LastSection.now = now }
    }

    private func start(_ action: ToolAction) { action.start(nav, state: state, print: { printing = .any }, word: { printing = .word }) }
}

/// Which files the file picker offers for printing.
enum PrintSource { case any, word }

extension View {
    /// The Files app for a document to print; it opens on the print screen.
    func printImporter(_ source: Binding<PrintSource?>) -> some View { modifier(PrintImporter(source: source)) }
}

private struct PrintImporter: ViewModifier {
    @EnvironmentObject private var state: AppState
    @Binding var source: PrintSource?
    /// The picker takes its types when it opens, and [source] is gone when it closes.
    @State private var last = PrintSource.any

    func body(content: Content) -> some View {
        content
            .onChange(of: source) { _, now in if let now { last = now } }
            .fileImporter(isPresented: Binding(get: { source != nil }, set: { if !$0 { source = nil } }),
                          allowedContentTypes: (source ?? last) == .word ? WordImport.types : [.pdf, .image, .plainText] + WordImport.types) { result in
                if case .success(let url) = result { WebText.shared.handle(url, state: state) }
            }
    }
}
