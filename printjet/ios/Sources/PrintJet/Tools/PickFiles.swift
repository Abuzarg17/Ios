import PhotosUI
import SwiftUI
import UniformTypeIdentifiers
import VisionKit

/// Where a tool's document can come from. [camera] finds the page and straightens it; [photo] takes a photo as it is.
enum PickSource: Identifiable {
    case library, files, photos, camera, photo
    var id: Self { self }
}

extension View {
    /**
     Asks for documents of [kinds] from [source] and hands them on, in the order they were chosen.
     [many]: more than one at a time. Problems are told in an alert.
     */
    func picksFiles(_ source: Binding<PickSource?>, kinds: Set<DocKind>, many: Bool = false, onPick: @escaping ([ToolFile]) -> Void) -> some View {
        modifier(FilePicking(source: source, kinds: kinds, many: many, onPick: onPick))
    }
}

private struct FilePicking: ViewModifier {
    @Binding var source: PickSource?
    var kinds: Set<DocKind>
    var many: Bool
    var onPick: ([ToolFile]) -> Void
    @Environment(\.pickableEndings) private var endings
    @State private var photos: [PhotosPickerItem] = []
    @State private var opening = false
    @State private var problem: String?

    /// The most pictures at a time, as on Android.
    private static let mostPhotos = 100

    private func shows(_ which: PickSource) -> Binding<Bool> { Binding(get: { source == which }, set: { if !$0, source == which { source = nil } }) }

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: shows(.library)) {
                DocPicker(kinds: kinds, many: many) { docs in
                    source = nil
                    onPick(docs.map { ToolFile($0) })
                }
                .themedPresentation()
            }
            .fileImporter(isPresented: shows(.files), allowedContentTypes: endings?.compactMap { UTType(filenameExtension: $0) } ?? DocKind.allCases.filter(kinds.contains).flatMap(\.types), allowsMultipleSelection: many) { result in
                switch result {
                case .success(let urls): open { try await ToolImport.files(urls) }
                case .failure(let error): problem = error.localizedDescription
                }
            }
            .photosPicker(isPresented: shows(.photos), selection: $photos, maxSelectionCount: many ? Self.mostPhotos : 1, selectionBehavior: .ordered, matching: .images, preferredItemEncoding: .current)
            .onChange(of: photos) { _, items in
                guard !items.isEmpty else { return }
                photos = []
                open { try await ToolImport.photos(items) }
            }
            .fullScreenCover(isPresented: shows(.camera)) { camera(plain: false) }
            .fullScreenCover(isPresented: shows(.photo)) { camera(plain: true) }
            .overlay {
                if opening { ProgressView().controlSize(.large).padding(24).background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous)) }
            }
            .alert("Can't open file", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(problem ?? "")
            }
    }

    private func camera(plain: Bool) -> some View {
        CameraPick(plain: plain, pdf: !kinds.contains(.picture)) { files in
            source = nil
            guard let files else { return problem = "The picture couldn't be saved. The iPhone may be full." }
            if !files.isEmpty { onPick(files) }
        }
        .ignoresSafeArea()
    }

    private func open(_ load: @escaping () async throws -> [ToolFile]) {
        opening = true
        Task {
            do { let files = try await load(); opening = false; if !files.isEmpty { onPick(files) } } catch {
                opening = false
                problem = error.localizedDescription
            }
        }
    }
}

/// The camera for a tool: pages as pictures, or as one PDF where the tool takes no pictures; [plain]: one photo as it is.
private struct CameraPick: View {
    var plain: Bool
    var pdf: Bool
    /// Empty when nothing was taken, nil when it couldn't be saved.
    var onDone: ([ToolFile]?) -> Void
    @State private var allowed: Bool?
    @State private var working = false

    var body: some View {
        ZStack {
            Color.black
            if working {
                ProgressView().controlSize(.large).tint(.white)
            } else if allowed == true, plain {
                CameraPicker(front: false) { photo in keep { Self.file(photo) } }
            } else if allowed == true {
                DocScanCamera(onScan: { [pdf] scan in keep { Self.files(scan, pdf: pdf) } }, onCancel: { onDone([]) })
            } else if allowed == false {
                EmptyStateView(symbol: "camera", title: "Camera is off for PrintJet", message: "Turn on Camera for PrintJet in Settings to take pictures of documents.") {
                    HStack(spacing: 12) {
                        Button("Close") { onDone([]) }.secondaryActionStyle()
                        Button("Open Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) } }.primaryActionStyle()
                    }
                }
                .environment(\.colorScheme, .dark)
            }
        }
        .task { allowed = ScanSession.cameraAvailable ? await DocScanCamera.requestAccess() : false }
    }

    private func keep(_ make: @escaping @Sendable () -> [ToolFile]?) {
        working = true
        Task { onDone(await Task.detached(priority: .userInitiated) { make() }.value) }
    }

    /// As large as it was taken: for counting and measuring every pixel helps.
    nonisolated private static func file(_ photo: UIImage) -> [ToolFile]? {
        let to = ToolFolder.new().appendingPathComponent("Photo.jpg")
        guard let data = photo.jpegData(compressionQuality: 0.92), (try? data.write(to: to)) != nil else { return nil }
        return [ToolFile(url: to, name: "Photo", kind: .picture)]
    }

    nonisolated private static func files(_ scan: VNDocumentCameraScan, pdf: Bool) -> [ToolFile]? {
        let dir = ToolFolder.new()
        let pages = (0..<scan.pageCount).compactMap { i in autoreleasepool { ScanImaging.store(scan.imageOfPage(at: i), in: dir) } }
        guard pages.count == scan.pageCount else { return nil }
        guard pdf else { return pages.enumerated().map { ToolFile(url: $1, name: pages.count == 1 ? "Photo" : "Photo \($0 + 1)", kind: .picture) } }
        let to = dir.appendingPathComponent("Scanned document.pdf")
        let data = ScanImaging.pdf(pages.map { DocScanPage(url: $0) }, filter: .original, paper: Paper.localDefault.size)
        guard (try? data.write(to: to)) != nil else { return nil }
        return [ToolFile(url: to)]
    }
}

/// Documents of My files to choose from, of the kinds a tool takes; folders can be opened.
struct DocPicker: View {
    var kinds: Set<DocKind>
    var many = false
    var onPick: ([Doc]) -> Void
    @ObservedObject private var library = Library.shared
    @Environment(\.pickableEndings) private var endings
    @Environment(\.dismiss) private var dismiss
    @State private var folders: [String] = []
    @State private var chosen: [String] = []
    @State private var words = ""

    var body: some View {
        NavigationStack {
            List {
                if words.isEmpty, let folder = library[folders.last] {
                    Button { folders.removeLast() } label: { Label("Back from “\(folder.name)”", systemImage: "chevron.left") }
                }
                ForEach(rows) { doc in
                    Button { tap(doc) } label: {
                        HStack(spacing: 12) {
                            DocThumbnail(doc: doc, width: 36)
                            DocNameAndDetail(doc: doc)
                            Spacer(minLength: 0)
                            if doc.isFolder {
                                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                            } else if many {
                                PickMark(number: chosen.firstIndex(of: doc.id).map { $0 + 1 })
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(chosen.contains(doc.id) ? .isSelected : [])
                }
            }
            .overlay {
                if rows.isEmpty {
                    let inside = words.isEmpty && !folders.isEmpty
                    EmptyStateView(symbol: "folder", title: inside ? "This folder is empty" : words.isEmpty ? "No documents yet" : "Nothing found",
                                   message: inside ? "It has no document this tool can work on." : words.isEmpty ? "My files has no document this tool can work on." : "No document has this name.")
                }
            }
            .searchable(text: $words, prompt: "Search your documents")
            .navigationTitle("My files")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                if many {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(chosen.isEmpty ? "Add" : "Add \(chosen.count)") { onPick(chosen.compactMap { library[$0] }) }.disabled(chosen.isEmpty)
                    }
                }
            }
        }
    }

    /// Locked folders and documents aren't offered here.
    private var rows: [Doc] {
        let tree = library.tree
        let fit = { (doc: Doc) in doc.lock == nil && kinds.contains(doc.kind) && endings?.contains(doc.ext) != false }
        if !words.isEmpty { return DocSort.recent.of(tree.open(nil).filter { !$0.isFolder && fit($0) && $0.name.localizedCaseInsensitiveContains(words) }) }
        let here = tree.children(folders.last)
        return here.filter { $0.isFolder && $0.lock == nil } + DocSort.recent.of(here.filter { !$0.isFolder && fit($0) })
    }

    private func tap(_ doc: Doc) {
        if doc.isFolder {
            folders.append(doc.id)
        } else if !many {
            onPick([doc])
        } else if let i = chosen.firstIndex(of: doc.id) {
            chosen.remove(at: i)
        } else {
            chosen.append(doc.id)
        }
    }
}

/// The round mark of something that can be chosen: its place in the order, or empty.
struct PickMark: View {
    var number: Int?

    var body: some View {
        ZStack {
            Circle().fill(number == nil ? Color.clear : Color.brand)
            Circle().strokeBorder(number == nil ? Color(uiColor: .tertiaryLabel) : Color.brand, lineWidth: 1.5)
            if let number { Text("\(number)").font(.caption2.weight(.bold)).monospacedDigit().foregroundStyle(.white).minimumScaleFactor(0.6) }
        }
        .frame(width: 24, height: 24)
    }
}

struct DocNameAndDetail: View {
    var doc: Doc
    @ObservedObject private var library = Library.shared
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(doc.name).foregroundStyle(.primary).lineLimit(typeSize.isAccessibilitySize ? 3 : 2)
            Text(doc.isFolder ? Self.count(library.tree.items(doc)) : doc.detail).font(.footnote).foregroundStyle(.secondary)
        }
        .multilineTextAlignment(.leading)
    }

    static func count(_ n: Int) -> String { n == 0 ? "No items" : n == 1 ? "1 item" : "\(n) items" }
}

/// The start of a tool without a document: what it does, the ways to get one, and the last used that fit.
struct ToolStartView: View {
    var tool: Tool
    var title: String
    var message: String
    var many = false
    /// Others than the tool's own, such as only pictures.
    var kinds: Set<DocKind>?
    /// What its camera button opens: the one for documents, or [.photo].
    var camera = PickSource.camera
    var onPick: ([ToolFile]) -> Void
    @ObservedObject private var library = Library.shared
    @Environment(\.pickableEndings) private var endings
    @State private var source: PickSource?
    @ScaledMetric(relativeTo: .headline) private var narrowest: CGFloat = 150

    private var takes: Set<DocKind> { kinds ?? tool.takes }

    private struct Way: Identifiable {
        var source: PickSource
        var symbol: String
        var title: String
        var id: PickSource { source }
    }

    private var ways: [Way] {
        var out = [Way(source: .library, symbol: "folder", title: "My files"), Way(source: .files, symbol: "doc", title: "Files app")]
        if takes.contains(.picture) { out.append(Way(source: .photos, symbol: "photo.on.rectangle", title: "Photos")) }
        if takes.contains(.picture) || takes.contains(.pdf) { out.append(Way(source: camera, symbol: "camera", title: "Camera")) }
        return out
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                VStack(spacing: 10) {
                    IconBadge(symbol: tool.symbol, size: 64)
                    Text(message).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .padding(.vertical, 20)
                .padding(.horizontal, 24)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: narrowest), spacing: 12)], spacing: 12) {
                    ForEach(ways) { way in
                        Button { source = way.source } label: {
                            Card {
                                HStack(spacing: 12) {
                                    IconBadge(symbol: way.symbol, size: 36)
                                    Text(way.title).font(.subheadline.weight(.semibold))
                                    Spacer(minLength: 0)
                                }
                                .padding(14)
                                .frame(maxHeight: .infinity)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
                let recent = library.tree.recent().filter { $0.lock == nil && takes.contains($0.kind) && endings?.contains($0.ext) != false }.prefix(5)
                if !recent.isEmpty {
                    SectionTitle(text: "Recent documents")
                    Card {
                        ForEach(Array(recent.enumerated()), id: \.element.id) { i, doc in
                            if i > 0 { Divider().padding(.leading, 68) }
                            Button { onPick([ToolFile(doc)]) } label: {
                                HStack(spacing: 14) {
                                    DocThumbnail(doc: doc, width: 38)
                                    DocNameAndDetail(doc: doc)
                                    Spacer(minLength: 0)
                                }
                                .padding(.horizontal, 16)
                                .padding(.vertical, 10)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .padding(16)
        }
        .background(Color.page)
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .picksFiles($source, kinds: takes, many: many, onPick: onPick)
    }
}

/// What a tool made: where it is, and what comes next.
struct ResultCard: View {
    @EnvironmentObject private var nav: Navigator
    var docs: [Doc]
    var title = "Saved in My files"

    var body: some View {
        Card {
            HStack(spacing: 10) {
                Image(systemName: "checkmark.circle.fill").font(.title3).foregroundStyle(Color.ok)
                Text(title).font(.headline)
            }
            .padding(16)
            ForEach(docs) { doc in
                Divider().padding(.leading, 16)
                HStack(spacing: 14) {
                    Button { nav.open(.doc(doc.id)) } label: {
                        HStack(spacing: 14) {
                            DocThumbnail(doc: doc, width: 38)
                            DocNameAndDetail(doc: doc)
                            Spacer(minLength: 0)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Opens it")
                    ShareLink(item: Library.shared.file(of: doc)) { Image(systemName: "square.and.arrow.up").frame(width: 44, height: 44) }
                        .accessibilityLabel("Share \(doc.name)")
                }
                .padding(.leading, 16)
                .padding(.trailing, 8)
                .padding(.vertical, 8)
            }
        }
        .transition(.opacity)
    }
}
