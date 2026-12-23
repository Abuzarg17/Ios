import ImageIO
import PDFKit
import SwiftUI

/**
 Brings files into My files: from the Files app and Photos, and what another app hands over. Each is
 looked at first, PDFs are asked for their passwords, and then all are kept, or none.
 */
@MainActor
final class FileImports: ObservableObject {
    static let shared = FileImports()

    enum Question {
        /// Another app sent these.
        case keep([ToolFile])
        /// These can't be opened: add them anyway, or leave them out.
        case doubt([ToolFile], bad: [(file: ToolFile, flaw: FileFlaw)], to: String?)
        /// Several pictures and nothing else.
        case pictures([ToolFile], to: String?)
        /// To be read.
        case told(String)
    }

    @Published fileprivate(set) var question: Question?
    /// Opened by the screen around the tabs: one new document, or the pictures that become a scan.
    @Published var next: Route?
    /// What another app handed over for printing, as long as its print screen is open: it can be kept there too.
    @Published private(set) var arrived: ToolFile?
    private var arrivedFor: ObjectIdentifier?
    /// The name of the file that is about to open there.
    private var expected: String?

    let job = ToolJob()
    let questions = ToolQuestions()
    /// What is asked after [question], and what is added after what is being added now.
    private var questionsNext: [Question] = []
    private var asking = false
    private var work: [@MainActor () async throws -> Void] = []

    /// One question after the other, each once there is room for it.
    private func ask(_ new: Question) {
        if case .keep(let more) = new, case .keep(let files)? = questionsNext.last { questionsNext[questionsNext.count - 1] = .keep(files + more) } else { questionsNext.append(new) }
        guard !asking else { return }
        asking = true
        Task {
            while !questionsNext.isEmpty {
                _ = await ScreenRoom.wait()
                question = questionsNext.removeFirst()
                while question != nil { try? await Task.sleep(for: .milliseconds(200)) }
            }
            asking = false
        }
    }

    /// One after the other. Stop ends them all.
    private func run(_ new: @escaping @MainActor () async throws -> Void) {
        work.append(new)
        guard !job.isBusy else { return }
        job.run("Adding files") { [self] in
            defer { work = [] }
            while !work.isEmpty {
                let next = work.removeFirst()
                do { try await next() } catch {
                    try Task.checkCancellation()
                    if error is CancellationError { throw error }
                    ask(.told(ToolJob.sentence(error)))
                }
            }
        }
    }

    /// Files that the user chose in PrintJet; those of My files are copied.
    func start(_ files: [ToolFile], to folder: String?) {
        guard !files.isEmpty else { return }
        hold(files)
        if files.count > 1, files.allSatisfy({ $0.kind == .picture }), Tool.docScan.isHere { ask(.pictures(files, to: folder)) } else { look(files, folder) }
    }

    /// The folder they were chosen in can be left while a question about them is open. Once they are in My files, or are left out, the copies go.
    private func hold(_ files: [ToolFile]) {
        let copies = ToolCopies.hold(files.map(\.url))
        Task {
            repeat { try? await Task.sleep(for: .seconds(1)) } while asking || question != nil || next != nil || !work.isEmpty || job.isBusy
            withExtendedLifetime(copies) {}
        }
    }

    // MARK: - From other apps

    /// A file from another app that PrintJet can't print: whether to keep it. False if it is one for the print screen.
    func takes(_ url: URL) -> Bool {
        let kind = DocKind.of(url.pathExtension)
        guard url.isFileURL, [.excel, .slides, .archive, .media].contains(kind) || kind == .text && !WebText.isPlainText(url) else {
            if url.isFileURL { arrive(url) }
            return false
        }
        offer(url)
        return true
    }

    /// Whether to keep it in My files, once there is room for the question.
    func offer(_ url: URL) {
        copy(url) { file in
            if Self.isInbox(url) { try? FileManager.default.removeItem(at: url) }
            self.ask(.keep([file]))
        }
    }

    /// For the print screen, which has its own copy: another one for My files.
    private func arrive(_ url: URL) {
        dropArrived()
        expected = url.deletingPathExtension().lastPathComponent
        guard Self.isInbox(url) else { return copy(url, quiet: true) { [self] file in if expected == file.name || arrivedFor != nil { arrived = file } } }
        // Before a Word file is read, which removes it from there. The rest goes once the print screen has read it.
        arrived = (try? ToolFolder.copy(url)).map { ToolFile(url: $0) }
        Task {
            try? await Task.sleep(for: .seconds(30))
            try? FileManager.default.removeItem(at: url)
        }
    }

    /// iOS leaves what other apps send in Documents/Inbox, for PrintJet to remove.
    private static func isInbox(_ url: URL) -> Bool {
        guard let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else { return false }
        return url.resolvingSymlinksInPath().path.hasPrefix(docs.appendingPathComponent("Inbox", isDirectory: true).resolvingSymlinksInPath().path + "/")
    }

    /// Before the other app takes its file back: a file isn't copied but cloned, which is quick, unless it is still in iCloud.
    private func copy(_ url: URL, quiet: Bool = false, _ then: @escaping @MainActor (ToolFile) -> Void) {
        let scoped = url.startAccessingSecurityScopedResource()
        Task {
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            do { then(ToolFile(url: try await aside { try ToolFolder.copy(url) })) } catch { if !quiet { ask(.told(ToolJob.sentence(error))) } }
        }
    }

    /// The print screen shows [document], or nothing any more: what arrived belongs to the one that was made of it.
    func shown(_ document: PrintDocument?) {
        let id = document.map { ObjectIdentifier($0) }
        if let id, let name = expected, document?.title == name { arrivedFor = id } else if id == nil || id != arrivedFor {
            dropArrived()
        }
        // A Word file comes only once it is converted; until then nothing is open.
        if id != nil { expected = nil }
    }

    private func dropArrived() {
        // Not while it is being added.
        if let arrived, !job.isBusy { try? FileManager.default.removeItem(at: arrived.url.deletingLastPathComponent()) }
        arrived = nil
        arrivedFor = nil
    }

    /// From the print screen, which stays open.
    func keepArrived() {
        guard let file = arrived else { return }
        look([file], nil)
    }

    // MARK: - Bringing in

    fileprivate func look(_ files: [ToolFile], _ folder: String?) {
        run { [self] in
            let seen = try await aside { try Self.look(files) }
            if seen.bad.isEmpty { try await keep(seen.all, folder) } else { ask(.doubt(seen.all, bad: seen.bad, to: folder)) }
        }
    }

    fileprivate func add(_ files: [ToolFile], _ folder: String?) {
        guard !files.isEmpty else { return }
        run { [self] in try await keep(files, folder) }
    }

    /// The files, with the ending that what is in them asks for, and those that can't be opened.
    nonisolated private static func look(_ files: [ToolFile]) throws -> (all: [ToolFile], bad: [(file: ToolFile, flaw: FileFlaw)]) {
        var all: [ToolFile] = [], bad: [(file: ToolFile, flaw: FileFlaw)] = []
        for var file in files {
            try Task.checkCancellation()
            // A document of My files was looked at when it came.
            if file.doc == nil {
                let size = (try? FileManager.default.attributesOfItem(atPath: file.url.path)[.size] as? NSNumber)?.int64Value ?? 0
                if file.kind == .other, let head = try? FileHandle(forReadingFrom: file.url) {
                    let start = (try? head.read(upToCount: 12)) ?? Data()
                    try? head.close()
                    if let ending = FileFlaw.ending(start) {
                        // "Statement 03.2024" has no ending, although there is a point in it.
                        let to = file.url.deletingLastPathComponent().appendingPathComponent(file.url.lastPathComponent + "." + ending)
                        try FileManager.default.moveItem(at: file.url, to: to)
                        file = ToolFile(url: to)
                    }
                }
                let flaw = size == 0 ? FileFlaw.empty : isReadable(file) ? nil : .damaged
                if let flaw { bad.append((file, flaw)) }
            }
            all.append(file)
        }
        return (all, bad)
    }

    nonisolated private static func isReadable(_ file: ToolFile) -> Bool {
        if file.kind == .pdf {
            guard let doc = PDFDocument(url: file.url) else { return false }
            // One with a password has no pages yet.
            return doc.isLocked || doc.pageCount > 0
        }
        guard file.kind == .picture, file.url.pathExtension.lowercased() != "svg" else { return true }
        guard let picture = CGImageSourceCreateWithURL(file.url as CFURL, nil), CGImageSourceGetCount(picture) > 0 else { return false }
        return CGImageSourceCopyPropertiesAtIndex(picture, 0, nil) != nil
    }

    private func keep(_ files: [ToolFile], _ folder: String?) async throws {
        var new: [NewDoc] = [], still: [String] = [], locked: [URL] = [], open: [URL] = []
        // What was opened with a password doesn't lie around, and the file itself stays until it is kept.
        defer { for file in open { try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) } }
        for file in files {
            guard file.doc == nil else {
                new.append(NewDoc(file.url, name: file.name))
                continue
            }
            let (url, isOpen) = file.kind == .pdf ? try await unlocked(file) : (file.url, true)
            guard let url else { continue }
            if !isOpen { still.append(file.name) }
            if url != file.url {
                open.append(url)
                locked.append(file.url)
            }
            new.append(NewDoc(url, name: file.name, take: true))
        }
        let ready = try await aside { [new] in
            try new.map { file in
                try Task.checkCancellation()
                var file = file
                file.pages = Library.pages(in: file.file)
                return file
            }
        }
        guard !ready.isEmpty else { return }
        let library = Library.shared, to = folder.flatMap { library.tree.hasFolder($0) ? $0 : nil }
        let docs = try library.change { try $0.add(ready, to: to) }
        locked.forEach { try? FileManager.default.removeItem(at: $0) }
        if let arrived, files.contains(where: { $0.id == arrived.id }) { self.arrived = nil }
        if ScreenRoom.printing { ask(.told((docs.count == 1 ? "“\(docs[0].name)” is" : "\(docs.count) files are") + " in My files now.")) } else if still.isEmpty, docs.count == 1 { next = .doc(docs[0].id) }
        if !still.isEmpty { ask(.told("\(ShareRules.few(still)) \(still.count == 1 ? "keeps its password: its owner doesn't" : "keep their passwords: their owners don't") allow changing \(still.count == 1 ? "it" : "them").")) }
    }

    /// The PDF without its password, nil if it is left out. The other way round for one whose owner forbids changing it: it stays as it is.
    private func unlocked(_ file: ToolFile) async throws -> (URL?, isOpen: Bool) {
        var password = "", wrong = false
        while true {
            let word = password
            do {
                return try await aside {
                    let doc = try PdfFile.open(file.url, password: word)
                    if word.isEmpty { return (file.url, true) }
                    guard doc.permissionsStatus == .owner || doc.allowsDocumentChanges && doc.allowsDocumentAssembly else { return (file.url, false) }
                    let open = ToolFolder.new().appendingPathComponent(file.url.lastPathComponent)
                    try PdfFile.write(PdfFile.unlocked(doc), to: open)
                    return (open, true)
                }
            } catch is LockedPdf {
                guard let typed = await questions.password(of: file.name, wrong: wrong, leave: "Leave out") else {
                    try Task.checkCancellation()
                    return (nil, true)
                }
                password = typed
                wrong = true
            } catch let error as LibraryError {
                // Damaged, and wanted all the same.
                if word.isEmpty { return (file.url, true) }
                throw error
            }
        }
    }

    fileprivate func ended() { question = nil }
}

extension View {
    /// The questions of [FileImports], and what it opens. Around the tabs, unless something covers them.
    func fileImports(on: Bool, onOpen: @escaping (Route) -> Void) -> some View { modifier(FileImportsView(on: on, onOpen: onOpen)) }

    /// The same for the print screen.
    func fileImportsPrinting() -> some View {
        modifier(FileImportsView(on: true, onOpen: nil))
            .onAppear { ScreenRoom.printing = true }
            .onDisappear { ScreenRoom.printing = false }
    }
}

private struct FileImportsView: ViewModifier {
    var on: Bool
    var onOpen: ((Route) -> Void)?
    @ObservedObject private var imports = FileImports.shared
    @ObservedObject private var job = FileImports.shared.job

    func body(content: Content) -> some View {
        content
            .overlay { if on, let doing = job.doing { busy(doing) } }
            .onChange(of: imports.next) { _, route in
                guard let route, let onOpen else { return }
                imports.next = nil
                onOpen(route)
            }
            .asks(imports.questions, on: on)
            // Each alert on a view of its own: two on one hide each other.
            .background { Color.clear.alert(title, isPresented: Binding(get: { on && imports.question != nil }, set: { if !$0 { imports.ended() } }), presenting: imports.question, actions: buttons, message: message) }
    }

    private func busy(_ doing: String) -> some View {
        VStack(spacing: 14) {
            ProgressView().controlSize(.large)
            Text("\(doing)…").font(.subheadline.weight(.semibold))
            Button("Stop") { job.stop() }.secondaryActionStyle()
        }
        .padding(24)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
    }

    private var title: String {
        switch imports.question {
        case .keep(let files): files.count == 1 ? "Add this file to My files?" : "Add these files to My files?"
        case .doubt(_, let bad, _): bad.count == 1 ? "This file can't be opened" : "\(bad.count) files can't be opened"
        case .pictures(let files, _): "\(files.count) pictures"
        case .told: "My files"
        case nil: ""
        }
    }

    @ViewBuilder
    private func buttons(_ question: FileImports.Question) -> some View {
        switch question {
        case .keep(let files):
            Button("Add") { imports.look(files, nil) }
            Button("Cancel", role: .cancel) {}
        case .doubt(let all, let bad, let folder):
            let good = all.filter { file in !bad.contains { $0.file.id == file.id } }
            if !good.isEmpty { Button("Add the others") { imports.add(good, folder) } }
            Button("Add anyway") { imports.add(all, folder) }
            Button("Cancel", role: .cancel) {}
        case .pictures(let files, let folder):
            Button("One document") { imports.next = .tool(ToolStart(tool: .docScan, files: files)) }
            Button("Separate pictures") { imports.look(files, folder) }
            Button("Cancel", role: .cancel) {}
        case .told: Button("OK", role: .cancel) {}
        }
    }

    private func message(_ question: FileImports.Question) -> some View {
        switch question {
        case .keep(let files): Text(ShareRules.few(files.map(\.url.lastPathComponent)))
        case .doubt(_, let bad, _): Text(FileFlaw.sentence(bad.map { (name: $0.file.url.lastPathComponent, flaw: $0.flaw) }))
        case .pictures: Text("Make one document with a page for each, or keep every picture by itself?")
        case .told(let text): Text(text)
        }
    }
}

/// "Save in My files" on the print screen, for a file from another app.
struct KeepArrivedButton: View {
    @ObservedObject private var imports = FileImports.shared

    var body: some View { if imports.arrived != nil { Button { imports.keepArrived() } label: { Label("Save in My files", systemImage: "folder.badge.plus") } } }
}

/// How files get from other apps into My files.
struct FilesFromAppsHelp: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                row("square.and.arrow.up", "In the other app", "Tap Share and choose PrintJet in the row of apps, or Open in PrintJet.")
                row("printer", "PDFs, pictures and Word files", "They open for printing. Tap + there, then “Save in My files”.")
                row("folder", "Other files", "Those that iOS offers to PrintJet are added to My files once you say so. From the Files app you can add any kind: tap + and then Files.")
            }
            .navigationTitle("From other apps")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }

    private func row(_ symbol: String, _ title: String, _ text: String) -> some View {
        Label {
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.headline)
                Text(text).font(.subheadline).foregroundStyle(.secondary)
            }
        } icon: { Image(systemName: symbol) }
    }
}
