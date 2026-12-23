import SwiftUI
import PhotosUI
import UniformTypeIdentifiers

struct HomeView: View {
    @EnvironmentObject private var state: AppState
    @Binding var tab: Tab
    /// The screens open on top of Home.
    @ObservedObject var nav: Navigator
    @ObservedObject private var library = Library.shared
    @State private var photoItems: [PhotosPickerItem] = []
    /// The file picker for something to print: anything, or Word files only (Word to PDF).
    @State private var printing: PrintSource?
    /// What the menu of a document asks.
    @State private var asking: FileQuestion?
    @State private var showHelp = false
    @State private var loadingPhotos = false
    /// The photo library, opened by the "Print photos" intent.
    @State private var pickingPhotos = false
    @State private var adding: PickSource?
    /// Narrowest tile; grows with the text size, so big text gets one tile per row.
    @ScaledMetric(relativeTo: .headline) private var tileWidth: CGFloat = 160

    /// Those of the scanning tools that have a large card of their own.
    private static let scanCards: [ToolAction] = [.tool(.docScan), .tool(.scan), .tool(.idCard), .tool(.copy)]

    /// A screen an intent asks for: on top once, however often it is asked for.
    private func shows(_ route: Route) -> Binding<Bool> {
        Binding(get: { nav.path.contains(route) }, set: { if $0 { if !nav.path.contains(route) { nav.open(route) } } else { nav.path.removeAll { $0 == route } } })
    }

    private func start(_ action: ToolAction) { action.start(nav, state: state, print: { printing = .any }, word: { printing = .word }) }

    var body: some View {
        ToolStack(nav: nav) {
            ScrollViewReader { list in ScrollView {
                VStack(spacing: 12) {
                    SideTwoCard()
                    PrinterCard { tab = .printers }

                    SectionTitle(text: "Print")
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: tileWidth), spacing: 12)], spacing: 12) {
                        PhotosPicker(selection: $photoItems, maxSelectionCount: 20, matching: .images, preferredItemEncoding: .current) {
                            ActionTile(symbol: "photo.on.rectangle", title: "Photos", subtitle: "From your library")
                        }
                        Button { printing = .any } label: {
                            ActionTile(symbol: "doc", title: "Documents", subtitle: "PDF, Word and text files")
                        }
                        Button { WebText.shared.show(.web(""), state: state) } label: {
                            ActionTile(symbol: "globe", title: "Web page", subtitle: "From a link")
                        }
                        Button { WebText.shared.show(.text(""), state: state) } label: {
                            ActionTile(symbol: "text.alignleft", title: "Text", subtitle: "Type or paste")
                        }
                        Button { nav.open(.passportPhoto) } label: {
                            ActionTile(symbol: "person.crop.square", title: "Passport photo", subtitle: "ID and visa photos")
                        }
                        Button { state.openTestPage() } label: {
                            ActionTile(symbol: "printer.dotmatrix", title: "Test page", subtitle: "Check print quality")
                        }
                    }
                    .buttonStyle(.plain)

                    WordHomeRow { printing = .word }

                    documents

                    HStack {
                        SectionTitle(text: "Scan")
                        Button("See all") { nav.open(.allTools(.scan)) }.font(.subheadline.weight(.semibold)).padding(.top, 8).accessibilityLabel("See all, Scan")
                    }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: tileWidth), spacing: 12)], spacing: 12) {
                        ForEach(Self.scanCards.filter(\.isHere)) { action in
                            Button { start(action) } label: { ActionTile(symbol: action.symbol, title: action.title, subtitle: action.hint) }
                        }
                    }
                    .buttonStyle(.plain)
                    let more = ToolSection.scan.actions.filter { !Self.scanCards.contains($0) && $0 != .other(.passportPhoto) }
                    if !more.isEmpty { ToolGrid(actions: Array(more.prefix(ToolGroup.few)), onStart: start) }

                    ForEach(ToolSection.here.filter { $0 != .scan }) { section in
                        ToolGroup(section: section, without: [.other(.print), .other(.word)], onAll: { nav.open(.allTools(section)) }, onStart: start)
                    }

                    Button { showHelp = true } label: {
                        Card {
                            HStack(spacing: 14) {
                                IconBadge(symbol: "square.and.arrow.up", size: 36)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Print from other apps").font(.subheadline.weight(.semibold))
                                    Text("Share or Open in PrintJet from Files, Mail and Safari").font(.footnote).foregroundStyle(.secondary)
                                }
                                Spacer()
                                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                            }
                            .padding(14)
                        }
                    }
                    .buttonStyle(.plain)

                    HStack {
                        SectionTitle(text: "Recent activity")
                        if !state.history.isEmpty {
                            Button("See all") { tab = .activity }.font(.subheadline.weight(.semibold)).padding(.top, 8)
                        }
                    }
                    Card {
                        if state.history.isEmpty {
                            Text("Your print jobs will appear here.")
                                .font(.subheadline).foregroundStyle(.secondary)
                                .padding(16)
                        } else {
                            ForEach(Array(state.history.prefix(3).enumerated()), id: \.element.id) { i, entry in
                                if i > 0 { Divider().padding(.leading, 52) }
                                HistoryRow(entry: entry)
                            }
                        }
                    }
                }
                .padding(16)
            }
            // Sample screen `home-files`: the part with My files.
            .task {
                guard DemoMode.screen == "home-files", (try? await Task.sleep(for: .seconds(1))) != nil else { return }
                list.scrollTo("home-files", anchor: .top)
            } }
            .background(Color.page)
            .navigationTitle("PrintJet")
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { EcoLeaf { nav.open(.eco) } }
                ToolbarItem(placement: .primaryAction) {
                    Button { nav.open(.allTools(LastSection.now)) } label: { Label("All tools", systemImage: "square.grid.2x2") }
                }
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        if ScanSession.cameraAvailable { Button { nav.open(.docScan) } label: { Label("Scan document", systemImage: "doc.viewfinder") } }
                        Button { adding = .files } label: { Label("Files", systemImage: "doc") }
                        Button { adding = .photos } label: { Label("Photos", systemImage: "photo.on.rectangle") }
                        Button { showHelp = true } label: { Label("From other apps", systemImage: "square.and.arrow.down.on.square") }
                    } label: {
                        Image(systemName: "plus")
                    }
                    .accessibilityLabel("Add to My files")
                }
            }
            .overlay {
                if loadingPhotos { ProgressView().controlSize(.large) }
            }
            .fileQuestions($asking)
            .picksFiles($adding, kinds: Set(DocKind.allCases), many: true) { files in
                tab = .files
                FileImports.shared.start(files, to: nil)
            }
        }
        .onChange(of: photoItems) { _, items in
            guard !items.isEmpty else { return }
            loadingPhotos = true
            Task {
                let photos = await PhotoImport.sources(items)
                loadingPhotos = false
                photoItems = []
                state.open(PrintDocument.photos(photos))
            }
        }
        .printImporter($printing)
        .ecoNews(free: isQuiet)
        .sheet(isPresented: $showHelp) { OtherAppsHelp() }
        .photosPicker(isPresented: $pickingPhotos, selection: $photoItems, maxSelectionCount: 20, matching: .images)
        .intentRoutes(photos: $pickingPhotos, passport: shows(.passportPhoto), scan: shows(.docScan),
                      documents: Binding(get: { printing != nil }, set: { printing = $0 ? .any : nil }), printerScan: shows(.printerScan))
    }

    /// Home in front, and nothing to print or on its way to the printer.
    private var isQuiet: Bool {
        guard tab == .home, nav.path.isEmpty, state.route == nil, !loadingPhotos, !pickingPhotos, !showHelp else { return false }
        guard printing == nil, adding == nil, asking == nil else { return false }
        return state.document == nil && state.pendingBacks == nil && state.job == nil
    }

    // MARK: - My files

    @ViewBuilder
    private var documents: some View {
        let recent = Array(library.tree.recent().prefix(10))
        HStack {
            SectionTitle(text: "Your documents").id("home-files")
            if !recent.isEmpty { Button("See all") { tab = .files }.font(.subheadline.weight(.semibold)).padding(.top, 8).accessibilityLabel("See all documents") }
        }
        Button { nav.open(.search) } label: {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                Text("Search your documents").foregroundStyle(.secondary)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 11)
            .background(Color(uiColor: .tertiarySystemFill), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(.plain)
        HintLine("homeFilesTip", "The + button adds scans and files to My files. The search also finds words inside them.")
        if !recent.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: 14) {
                    ForEach(recent) { doc in
                        VStack(spacing: 0) {
                            Button { nav.open(.doc(doc.id)) } label: {
                                VStack(spacing: 6) {
                                    DocThumbnail(doc: doc, width: 84)
                                    Text(doc.name).font(.caption.weight(.medium)).lineLimit(2).multilineTextAlignment(.center).frame(width: 92)
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("\(doc.name), \(doc.detail)")
                            Menu { DocMenu(doc: doc, asking: $asking) } label: { Image(systemName: "ellipsis").foregroundStyle(.secondary).frame(width: 60, height: 44).contentShape(Rectangle()) }
                                .accessibilityLabel("More for \(doc.name)")
                        }
                    }
                }
            }
            .scrollClipDisabled()
        }
    }
}

/**
 Side 2 of a two-sided-by-hand job, when no document is open: PrintJet was closed while the job
 waited for the stack to be turned over (or side 2 failed). Prints or skips the backs, then shows
 how it went. Also where a side 2 sent from the Live Activity reports back.
 */
struct SideTwoCard: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        if state.document == nil {
            if let pending = state.pendingBacks {
                waiting(pending)
            } else if case let .done(ok, message)? = state.job {
                result(ok: ok, message: message)
            } else if case let .cancelled(_, _, message)? = state.job {
                result(ok: nil, message: message)
            }
        }
    }

    private var sending: Bool {
        if case .sending? = state.job { return true }
        return false
    }

    private func waiting(_ pending: AppState.PendingBacks) -> some View {
        Card {
            HStack(alignment: .top, spacing: 14) {
                IconBadge(symbol: sending ? "printer.fill" : "arrow.triangle.2.circlepath", size: 44,
                          tint: sending ? .brand : .orange)
                VStack(alignment: .leading, spacing: 3) {
                    Text(sending ? "Printing side 2 of \(pending.title)" : "Side 2 of \(pending.title) is waiting")
                        .font(.headline)
                    Text(sending ? "Sending to \(pending.printer.displayName)."
                         : "Turn the stack over, put it back in the tray, then print side 2 on \(pending.printer.displayName).")
                        .font(.footnote).foregroundStyle(.secondary)
                    if case .done(false, let message)? = state.job {
                        Text(message).font(.footnote).foregroundStyle(.red)
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(16)
            HStack(spacing: 12) {
                if sending {
                    // Side 2 going out from here (no print screen open): stopped here too.
                    CancelPrintButton()
                } else {
                    Button { state.cancelBacks() } label: { Text("Skip").frame(maxWidth: .infinity) }
                        .buttonStyle(.bordered)
                    Button { Task { await state.printBacks() } } label: {
                        Text("Print side 2").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
            .padding(.horizontal, 16)
            .padding(.bottom, 16)
        }
    }

    /// [ok] nil: stopped with Cancel print.
    private func result(ok: Bool?, message: String) -> some View {
        Card {
            HStack(spacing: 14) {
                IconBadge(symbol: ok == true ? "checkmark" : ok == nil ? "xmark" : "exclamationmark", size: 44,
                          tint: ok == true ? .ok : ok == nil ? .secondary : .red)
                VStack(alignment: .leading, spacing: 3) {
                    Text(ok == true ? "Printed" : ok == nil ? "Print cancelled" : "Didn't print").font(.headline)
                    Text(message).font(.footnote).foregroundStyle(.secondary)
                }
                Spacer(minLength: 8)
                Button("OK") { state.job = nil }.font(.subheadline.weight(.semibold))
            }
            .padding(16)
        }
    }
}

/// The chosen printer, its status and what it can do.
struct PrinterCard: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dynamicTypeSize) private var typeSize
    var onChange: () -> Void

    var body: some View {
        // At accessibility text sizes the status goes under the name, which keeps its room.
        let stacked = typeSize.isAccessibilitySize
        Card {
            HStack(spacing: 14) {
                IconBadge(symbol: "printer", size: 48)
                VStack(alignment: .leading, spacing: 2) {
                    Text(state.selected?.displayName ?? (state.scanning ? "Looking for printers" : "No printer selected"))
                        .font(.headline).lineLimit(stacked ? 3 : 2)
                    Text(state.selected?.subtitle.nilIfEmpty
                         ?? (state.selected == nil ? "Same Wi-Fi as this iPhone" : "On this network"))
                        .font(.footnote).foregroundStyle(.secondary).lineLimit(stacked ? 3 : 1)
                    if stacked { status.padding(.top, 4) }
                }
                Spacer(minLength: 8)
                if !stacked { status }
            }
            .padding(16)
            Divider()
            HStack {
                Text(state.selected?.capabilities ?? "")
                    .font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                Spacer()
                Button(state.selected == nil ? "Find printers" : "Change printer", action: onChange)
                    .font(.subheadline.weight(.semibold))
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
    }

    private var status: some View {
        Button {
            state.checkReachable(showChecking: true)
        } label: {
            StatusPill(readiness: state.readiness)
        }
        .buttonStyle(.plain)
        .disabled(state.selected == nil)
        .accessibilityHint("Checks the printer again")
    }
}

private struct OtherAppsHelp: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Label {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Files, Mail and Safari").font(.headline)
                            Text("Share a PDF or picture and choose PrintJet in the row of apps (or Open in… → PrintJet).")
                                .font(.subheadline).foregroundStyle(.secondary)
                        }
                    } icon: { Image(systemName: "square.and.arrow.up") }
                    Label {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("WhatsApp and Word files").font(.headline)
                            Text("Share a .docx, then choose PrintJet in the row of apps. PrintJet turns it into a PDF on your phone, with the file's own pages.")
                                .font(.subheadline).foregroundStyle(.secondary)
                        }
                    } icon: { Image(systemName: "doc.text") }
                    Label {
                        VStack(alignment: .leading, spacing: 4) {
                            Text("Photos").font(.headline)
                            Text("Tap Photos on PrintJet's Home to pick several pictures at once. iPhone's own Share → Print also works with your printer.")
                                .font(.subheadline).foregroundStyle(.secondary)
                        }
                    } icon: { Image(systemName: "photo.on.rectangle") }
                }
            }
            .navigationTitle("Print from other apps")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .presentationDetents([.medium])
    }
}
