import AVFoundation
import ImageIO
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

     PrintJet's own camera, where it was chosen in Settings, needs to know more: [mode] is what the photo is
     for, without it paper is straightened and photos stay as they are; [side] of a card; with [others]
     it can be used for another tool instead, which then gets the photos.
     */
    func picksFiles(_ source: Binding<PickSource?>, kinds: Set<DocKind>, many: Bool = false, mode: CameraMode? = nil, side: CameraSide? = nil, others: ((CameraMode, [ToolFile]) -> Void)? = nil, onPick: @escaping ([ToolFile]) -> Void) -> some View {
        modifier(FilePicking(source: source, kinds: kinds, many: many, mode: mode, side: side, others: others, onPick: onPick))
    }
}

private struct FilePicking: ViewModifier {
    @Binding var source: PickSource?
    var kinds: Set<DocKind>
    var many: Bool
    var mode: CameraMode?
    var side: CameraSide?
    var others: ((CameraMode, [ToolFile]) -> Void)?
    var onPick: ([ToolFile]) -> Void
    @Environment(\.pickableEndings) private var endings
    @Environment(\.toolCopies) private var copies
    @State private var photos: [PhotosPickerItem] = []
    @State private var opening = false
    @State private var problem: String?

    /// The most pictures at a time, as on Android.
    private static let mostPhotos = 100

    private func shows(_ which: PickSource) -> Binding<Bool> { Binding(get: { source == which }, set: { if !$0, source == which { source = nil } }) }

    /// Hands on what was chosen; the screen takes care of the copies.
    private func pick(_ files: [ToolFile]) {
        note(files)
        onPick(files)
    }

    private func note(_ files: [ToolFile]) {
        ToolCopies.chosen(files)
        copies?.claim(files)
    }

    func body(content: Content) -> some View {
        content
            // A second tap while a file is still coming would open two; the way back stays free.
            .allowsHitTesting(!opening)
            .sheet(isPresented: shows(.library)) {
                DocPicker(kinds: kinds, many: many) { docs in
                    source = nil
                    pick(docs.map { ToolFile($0) })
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
                open(items.count) { try await ToolImport.photos(items) }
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

    /// How many photos PrintJet's camera takes: one side of a card that has two, and one of what is counted or measured.
    private func most(_ mode: CameraMode) -> Int { many && side == nil && ![.area, .count, .maths, .qr].contains(mode) ? Self.mostPhotos : 1 }

    private func camera(plain: Bool) -> some View {
        let mode = mode ?? (plain ? .photo : .paper)
        return CameraPick(plain: plain, pdf: !kinds.contains(.picture), mode: mode, limit: most(mode), side: side, others: others.map { go in
            { mode, files in
                source = nil
                note(files)
                // Once the camera has gone: one change of screens at a time.
                Task {
                    try? await Task.sleep(for: .milliseconds(450))
                    go(mode, files)
                }
            }
        }) { files in
            source = nil
            guard let files else {
                // Once the camera has gone, or the alert would go with it.
                Task {
                    try? await Task.sleep(for: .milliseconds(450))
                    problem = "The picture couldn't be saved. The iPhone may be full."
                }
                return
            }
            if !files.isEmpty { pick(files) }
        }
    }

    /// [asked]: how many should come.
    private func open(_ asked: Int = 0, _ load: @escaping () async throws -> [ToolFile]) {
        opening = true
        Task {
            do { let files = try await load(); opening = false; if !files.isEmpty { pick(files) }; if files.count < asked { problem = ToolImport.missing(asked - files.count, of: asked) } } catch {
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
    var mode: CameraMode
    var limit: Int
    var side: CameraSide?
    var others: ((CameraMode, [ToolFile]) -> Void)?
    /// Empty when nothing was taken, nil when it couldn't be saved.
    var onDone: ([ToolFile]?) -> Void
    @State private var allowed: Bool?
    @State private var working = false
    /// Photos that couldn't be made into a document: they stay until that works or they are given up.
    @State private var stuck: [ToolFile] = []

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if working {
                ProgressView().controlSize(.large).tint(.white)
            } else if !stuck.isEmpty {
                again
            } else if allowed == true, CameraChoice.chosen() == .own {
                CameraScreen(mode: mode, limit: limit, side: side, strip: others == nil || !CameraMode.here.contains(mode) ? [] : CameraMode.here) { now, shots in
                    let files = CameraShot.files(shots)
                    if now != mode, now == .qr || !files.isEmpty { others?(now, files) } else if pdf, !files.isEmpty { makeDocument(files) } else { onDone(files) }
                }
            } else if allowed == true, plain {
                CameraPicker(front: false) { photo, focal in keep { Self.file(photo, focal) } }.ignoresSafeArea()
            } else if allowed == true {
                DocScanCamera(onScan: { [pdf] scan in keep { Self.files(scan, pdf: pdf) } }, onCancel: { onDone([]) }).ignoresSafeArea()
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

    private var again: some View {
        EmptyStateView(symbol: "exclamationmark.triangle", title: "The document couldn't be made", message: "The iPhone may be full. Make some room, then try again. The photos are still here.") {
            HStack(spacing: 12) {
                Button("Delete photos", role: .destructive) {
                    stuck.forEach { try? FileManager.default.removeItem(at: $0.url) }
                    onDone([])
                }.secondaryActionStyle()
                Button("Try again") { makeDocument(stuck) }.primaryActionStyle()
            }
        }
        .environment(\.colorScheme, .dark)
    }

    private func makeDocument(_ photos: [ToolFile]) {
        working = true
        Task {
            let made = await Task.detached(priority: .userInitiated) { Self.document(photos) }.value
            if let made { return onDone(made) }
            (stuck, working) = (photos, false)
        }
    }

    private func keep(_ make: @escaping @Sendable () -> [ToolFile]?) {
        working = true
        Task { onDone(await Task.detached(priority: .userInitiated) { make() }.value) }
    }

    /// As large as it was taken: for counting and measuring every pixel helps. With its [focal] length, which Measure needs.
    nonisolated private static func file(_ photo: UIImage, _ focal: Int?) -> [ToolFile]? {
        let to = ToolFolder.new().appendingPathComponent("Photo.jpg")
        guard let plain = photo.jpegData(compressionQuality: 0.95) else { return nil }
        guard (try? (focal.flatMap { noted(plain, $0) } ?? plain).write(to: to)) != nil else { return nil }
        return [ToolFile(url: to, name: "Photo", kind: .picture)]
    }

    /// The same picture with the focal length written into it; nothing else of the camera's notes, such as the place.
    nonisolated private static func noted(_ jpeg: Data, _ focal: Int) -> Data? {
        let out = NSMutableData()
        guard let source = CGImageSourceCreateWithData(jpeg as CFData, nil),
              let to = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
        let exif: [CFString: Any] = [kCGImagePropertyExifFocalLenIn35mmFilm: focal]
        let notes: [CFString: Any] = [kCGImagePropertyExifDictionary: exif, kCGImageDestinationLossyCompressionQuality: 0.95]
        CGImageDestinationAddImageFromSource(to, source, 0, notes as CFDictionary)
        return CGImageDestinationFinalize(to) ? out as Data : nil
    }

    nonisolated private static func files(_ scan: VNDocumentCameraScan, pdf: Bool) -> [ToolFile]? {
        let dir = ToolFolder.new()
        let pages = (0..<scan.pageCount).compactMap { i in autoreleasepool { ScanImaging.store(scan.imageOfPage(at: i), in: dir) } }
        guard pages.count == scan.pageCount else { return nil }
        guard pdf else { return pages.enumerated().map { ToolFile(url: $1, name: pages.count == 1 ? "Photo" : "Photo \($0 + 1)", kind: .picture) } }
        return document(pages, in: dir)
    }

    nonisolated private static func document(_ photos: [ToolFile]) -> [ToolFile]? {
        let dir = ToolFolder.new()
        // Upright, and without what the camera wrote into them.
        let pages = photos.compactMap { photo in autoreleasepool { ScanImaging.load(photo.url, maxPixels: 4000).flatMap { ScanImaging.store(UIImage(cgImage: $0), in: dir) } } }
        guard pages.count == photos.count, let made = document(pages, in: dir) else {
            try? FileManager.default.removeItem(at: dir)
            return nil
        }
        (photos.map(\.url) + pages).forEach { try? FileManager.default.removeItem(at: $0) }
        return made
    }

    nonisolated private static func document(_ pages: [URL], in dir: URL) -> [ToolFile]? {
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
            DocTitle(doc: doc).foregroundStyle(.primary).lineLimit(typeSize.isAccessibilitySize ? 3 : 2)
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
    @EnvironmentObject private var nav: Navigator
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
        .picksFiles($source, kinds: takes, many: many, mode: takes.contains(.picture) ? CameraMode.of(tool, nil) : nil, others: nav.camera, onPick: onPick)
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
                    ShareFileButton(file: Library.shared.file(of: doc)) { Image(systemName: "square.and.arrow.up").frame(width: 44, height: 44) }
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

extension CameraMode {
    /// The strip in the camera: what this copy has, and can start with a photo.
    @MainActor
    static var here: [CameraMode] { strip { $0.isHere && ($0 == .docScan || $0.takes.contains(.picture)) } }
}

extension Navigator {
    /// The camera was opened for the tool on top, which has nothing yet, and used for another: that one takes its place.
    var camera: (CameraMode, [ToolFile]) -> Void {
        { [weak self] mode, files in
            guard let self, let tool = mode.tool else { return files.forEach { try? FileManager.default.removeItem(at: $0.url) } }
            replace(with: .tool(ToolStart(tool: tool, part: mode.part, files: files)))
        }
    }
}
