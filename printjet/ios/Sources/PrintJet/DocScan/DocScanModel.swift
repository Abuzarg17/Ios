import Combine
import SwiftUI
import VisionKit

/**
 Scan document: pages from the camera or from photos, then PrintJet's own editing: filters, crop,
 turn, order, size and clean-up, each page for itself.

 There are the pages of a new scan, which stay on disk until they are saved or removed, and those of
 a document from My files that is being edited, in a folder of their own. A folder holds "scan", the
 pages, and that goes beside the document in My files (LibraryStore.side).
 */
@MainActor
final class DocScanModel: ObservableObject {
    enum Panel { case colour, cleanUp, order }

    /// A picture on its way into the scan.
    struct Incoming: @unchecked Sendable {
        enum Source {
            /// Page [n] of what Apple's camera brought.
            case scan(VNDocumentCameraScan, Int)
            /// [take]: a copy that was made for this, which goes.
            case file(URL, take: Bool)
        }

        var source: Source
        /// The document of My files it is from.
        var doc: Doc?
        /// The paper in it, if it is known already, from 0 to 1 of the upright picture.
        var corners: Corners?
    }

    @Published private(set) var pages: [DocScanPage] = []
    /// The page that shows.
    @Published var current: String?
    /// The document in My files whose pages these are.
    @Published private(set) var editing: Doc?
    /// Such as "Adding pages"; nil when idle.
    @Published private(set) var busy: String?
    /// What was begun takes a while, and can be ended.
    @Published private(set) var canStop = false
    @Published var message: String?
    /// What was just done to a page, while it can be done to all.
    @Published private(set) var offer: ScanOffer?
    /// The page of a photo just added that has a finger at its edge, until that is answered.
    @Published var finger: String?
    @Published var panel: Panel?
    @Published var crop: ScanCrop?
    /// The iPhone is too full for more pages.
    @Published var noRoom = false
    /// For saved and shared PDFs of the new scan; a document being edited has none. Only in memory: it goes with the pages.
    @Published var password: String?
    @Published private(set) var quality = ScanHabits().quality

    /// Without a scan from last time: pages for the print job that is open, which are kept nowhere.
    let isForJob: Bool
    private let new: ScanPageStore
    private var store: ScanPageStore
    /// How the pages were in the document being edited.
    private var before: [DocScanPage] = []
    /// The text of each page that was read, with the page as it was then. Only in memory.
    private var read: [String: (page: DocScanPage, text: TextPage)] = [:]
    /// The page that the camera's next ones take the place of.
    private var retaking: String?
    /// Photos just added in which no fingers were looked for yet: that waits for the crop.
    private var unsearched: [String] = []
    private var adding = 0
    /// It was left while its pages were a document's or for a print job: what comes later has no place any more.
    private var refuses = false
    private var others: AnyCancellable?
    private var work: Task<Void, Never>?
    private var searching: Task<Void, Never>?
    /// Goes up when the tool is left or another document is opened: what was begun before is another matter then.
    private var visit = 0
    private var habits = ScanHabits()

    // MARK: - Which pages

    private static let home = URL.applicationSupportDirectory.appending(path: "Scans", directoryHint: .isDirectory)
    /// One for the app: Home and Files may both show it.
    private static let kept: ScanPageStore = {
        sweep()
        return ScanPageStore(home.appending(path: "new/\(LibraryStore.scan)", directoryHint: .isDirectory))
    }()

    private static func folder(of doc: Doc) -> URL { home.appending(path: "doc-\(doc.id)", directoryHint: .isDirectory) }
    private static func stamp(_ doc: Doc) -> String { "scanFrom-\(doc.id)" }

    /// What an earlier run left: pages of private documents, and of documents that are gone.
    private static func sweep() {
        let files = FileManager.default
        try? files.createDirectory(at: home, withIntermediateDirectories: true)
        // Working copies: My files is in the backup.
        var here = home, out = URLResourceValues()
        out.isExcludedFromBackup = true
        try? here.setResourceValues(out)
        let tree = Library.shared.tree
        for folder in (try? files.contentsOfDirectory(at: home, includingPropertiesForKeys: nil)) ?? [] where folder.lastPathComponent.hasPrefix("doc-") {
            let doc = tree[String(folder.lastPathComponent.dropFirst(4))]
            if doc.map(tree.isPrivate) ?? true || ScanPageStore.load(folder.appending(path: LibraryStore.scan)).contains(where: \.isPrivate) { try? files.removeItem(at: folder) }
        }
        let new = ScanPageStore(home.appending(path: "new/\(LibraryStore.scan)", directoryHint: .isDirectory))
        new.remove(new.pages.filter(\.isPrivate).map(\.id))
        new.tidy()
    }

    init(forJob: Bool = false) {
        isForJob = forJob
        new = forJob || DemoMode.isOn ? ScanPageStore(ToolFolder.new().appending(path: LibraryStore.scan, directoryHint: .isDirectory)) : Self.kept
        store = new
        show()
        if new.adding > 0 { busy = Self.addingText }
        // Pages that still come from the time before, or from the other tab.
        others = NotificationCenter.default.publisher(for: Self.came, object: new).sink { [weak self] _ in MainActor.assumeIsolated { self?.someCame() } }
    }

    private static let came = Notification.Name("PrintJetScanPagesCame"), addingText = "Adding pages"

    private func someCame() {
        guard store === new, adding == 0 else { return }
        show()
        if busy == nil, new.adding > 0 { busy = Self.addingText } else if busy == Self.addingText, new.adding == 0 { busy = nil }
    }

    /// Pages are on their way into what shows.
    var isAdding: Bool { adding > 0 || store.adding > 0 }

    /// The pages as they are now.
    private func show() {
        let place = pages.firstIndex { $0.id == current } ?? 0
        pages = store.pages
        if !pages.contains(where: { $0.id == current }) { current = pages.isEmpty ? nil : pages[min(place, pages.count - 1)].id }
        if store.isUnwritten { message = "The iPhone is full, so these pages can't be kept for later. Save them, or make some room." }
    }

    /// Changes the pages that show.
    private func change(_ by: (ScanPageStore) -> Void) {
        by(store)
        show()
    }

    var page: DocScanPage? { pages.first { $0.id == current } }
    var isBusy: Bool { busy != nil }

    /// The documents of My files that these pages belong to or were taken from: what is made of them is as private.
    var sources: [Doc] {
        var ids: Set<String> = []
        return ([editing?.id] + pages.flatMap(\.from)).compactMap { Library.shared[$0] }.filter { ids.insert($0.id).inserted }
    }

    /// Nothing of these pages may be kept for later unless it is saved.
    var isPrivate: Bool { editing.map { Library.shared.tree.isPrivate(Library.shared[$0.id] ?? $0) } == true || pages.contains(where: \.isPrivate) }

    /// The document being edited isn't what is in My files any more.
    var isChanged: Bool { editing != nil && pages != before }

    /// Leaving now would lose something.
    var losesWork: Bool { isChanged || isAdding && (editing != nil || isForJob || isPrivate) || editing == nil && !pages.isEmpty && (isPrivate || isForJob) || crop?.isChanged == true }

    /// The name of the document made now.
    var name: String { editing.map { Library.shared[$0.id]?.name ?? $0.name } ?? DocNames.next(in: Library.shared.tree.docs) }

    /// Pictures become pages; a scan from My files opens with its pages, at the one with this number.
    func open(_ files: [ToolFile], at: Int = 0) {
        if let doc = files.first?.current, files.count == 1, doc.scanned { return edit(doc, at) }
        // Another tab may have changed the pages of the new scan meanwhile.
        show()
        let pictures = files.filter { $0.kind == .picture }
        if pictures.count < files.count { message = "Only scans have pages that can be edited here. Use Edit PDF or Pages for this file." }
        add(pictures)
    }

    private func edit(_ doc: Doc, _ at: Int) {
        guard doc.id != editing?.id else { return }
        // Those of the new scan aren't this document's.
        (busy, pages, current) = ("Opening the pages", [], nil)
        let now = visit, folder = Self.folder(of: doc), from = Library.shared.store.side(of: doc).appending(path: LibraryStore.scan, directoryHint: .isDirectory)
        // Changes from last time that were neither saved nor given up, if the document is still as it was.
        let isSame = (UserDefaults.standard.object(forKey: Self.stamp(doc)) as? Double).map { abs($0 - doc.changed.timeIntervalSince1970) < 0.01 } == true
        Task {
            let to = folder.appending(path: LibraryStore.scan, directoryHint: .isDirectory)
            let opened: Bool? = try? await aside {
                if isSame, !ScanPageStore.load(to).isEmpty { return true }
                try? FileManager.default.removeItem(at: folder)
                let pages = ScanPageStore.load(from)
                guard !pages.isEmpty else { throw LibraryError("") }
                try ScanPageStore.copy(pages, to: to)
                return false
            }
            guard now == visit else { return Self.drop(folder, doc) }
            busy = nil
            guard let opened else { return message = "The pages of this scan can't be opened. The iPhone may be full." }
            UserDefaults.standard.set(doc.changed.timeIntervalSince1970, forKey: Self.stamp(doc))
            store = ScanPageStore(to)
            before = ScanPageStore.load(from).map { p in p.with { $0.url = to.appending(path: p.url.lastPathComponent, directoryHint: .notDirectory) } }
            editing = doc
            pages = store.pages
            current = pages.indices.contains(at) ? pages[at].id : pages.first?.id
            if opened, isChanged { message = "These pages have changes from last time that aren't saved yet." }
        }
    }

    private static func drop(_ folder: URL, _ doc: Doc) {
        UserDefaults.standard.removeObject(forKey: stamp(doc))
        Task.detached { try? FileManager.default.removeItem(at: folder) }
    }

    /// Back to the new scan's pages.
    private func endEditing() {
        refuses = true
        editing = nil
        before = []
        read = [:]
        store = new
        pages = store.pages
        current = pages.first?.id
    }

    /// Leaves the document's changes unsaved, for good.
    func discard() {
        guard let doc = editing else { return }
        endEditing()
        Self.drop(Self.folder(of: doc), doc)
    }

    /// The document goes, as its only page was deleted. It is in the bin, with that page.
    func deleteDocument() {
        guard let doc = editing else { return }
        Library.shared.delete([doc], forGood: !FilePrefs.bin)
        discard()
    }

    /**
     The tool is left. The pages of a new scan stay for the next time, until they are saved or removed;
     so do changes to a document when something else closes the tools without asking. Private ones don't.
     */
    func close() {
        visit += 1
        refuses = refuses || isForJob
        work?.cancel()
        searching?.cancel()
        (work, searching, crop, panel, offer, finger, message, retaking) = (nil, nil, nil, nil, nil, nil, nil, nil)
        (unsearched, canStop, busy) = ([], false, nil)
        if editing != nil {
            if isChanged, !isPrivate { endEditing() } else { discard() }
        } else if isForJob { new.clear() } else { new.remove(new.pages.filter(\.isPrivate).map(\.id)) }
        read = [:]
        password = nil
        ScanImaging.forget()
    }

    // MARK: - More pages

    /// Whether there is room for more pages; says so if not. The camera's next ones go to the end, or
    /// take the place of [page].
    func readyForCamera(instead page: DocScanPage? = nil) -> Bool {
        retaking = nil
        let free = (try? URL.applicationSupportDirectory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage
        if let free, free < Int64(store.needed) {
            noRoom = true
            return false
        }
        retaking = page?.id
        return true
    }

    var isRetaking: Bool { retaking != nil }

    /// The camera came back without pages, or didn't open.
    func cameraClosed() { retaking = nil }

    /// What Apple's camera brought: it has cut the pages out already.
    func add(_ scan: VNDocumentCameraScan) {
        let instead = retaking
        retaking = nil
        add((0..<scan.pageCount).map { Incoming(source: .scan(scan, $0)) }, findPaper: false, instead: instead)
    }

    /// Photos and pictures of My files, or with [camera] what PrintJet's own camera took.
    func add(_ files: [ToolFile], camera: Bool = false) {
        let instead = camera ? retaking : nil
        retaking = nil
        // Photos can still arrive from iCloud when the scan they were for is closed.
        guard !refuses else { return files.filter { $0.doc == nil }.forEach { try? FileManager.default.removeItem(at: $0.url) } }
        // It can be changed in the camera too.
        if camera { quality = habits.quality }
        add(files.map { Incoming(source: .file($0.url, take: $0.doc == nil), doc: $0.current, corners: $0.corners) }, findPaper: true, instead: instead)
    }

    /// Takes pictures in, one after the other, with the filter and size chosen last. With [findPaper] the
    /// paper in them is looked for; where it isn't found, the crop opens.
    private func add(_ all: [Incoming], findPaper: Bool, instead: String?) {
        guard !all.isEmpty else { return }
        let store = store, now = visit, dir = store.dir, tree = Library.shared.tree, size = habits.size ?? Self.usualSize, filter = habits.filter
        adding += 1
        store.adding += 1
        busy = Self.addingText
        // It goes on when the scan is left.
        let copies = ToolCopies.hold(all.compactMap { if case .file(let url, _) = $0.source { url } else { nil } })
        Task {
            defer { withExtendedLifetime(copies) {} }
            var added: [String] = [], without: Set<String> = []
            // The first takes the old page's place, and only once it is there.
            let place = instead.flatMap { id in store.pages.firstIndex { $0.id == id } }
            for one in all {
                guard store === new || store === self.store else { break }
                let made = try? await aside { try Self.bring(one, into: dir, findPaper: findPaper, filter: filter) }
                guard var page = made?.page else { continue }
                // The document was given up meanwhile, with its folder.
                guard store === new || store === self.store else { break }
                page.size = size
                page.from = one.doc.map { [$0.id] } ?? []
                page.isPrivate = one.doc.map(tree.isPrivate) ?? false
                // Left meanwhile: what is private, or was for a print job, isn't kept.
                if now != visit, page.isPrivate || isForJob { try? FileManager.default.removeItem(at: page.url); continue }
                store.add(page, at: place.map { $0 + added.count })
                added.append(page.id)
                if findPaper, made?.found == false { without.insert(page.id) }
                if store === self.store { show() }
                NotificationCenter.default.post(name: Self.came, object: store)
            }
            if let instead, !added.isEmpty { store.remove([instead]) }
            adding -= 1
            store.adding -= 1
            NotificationCenter.default.post(name: Self.came, object: store)
            if now == visit || adding == 0 && busy == Self.addingText { busy = nil }
            guard now == visit, store === self.store else { return }
            offer = nil
            show()
            let failed = all.count - added.count
            if failed > 0 { message = "\(failed) \(failed == 1 ? "page" : "pages") couldn't be added. \(failed == 1 ? "It" : "They") may be damaged, or the iPhone may be full." }
            guard let first = added.first else { return }
            current = first
            if findPaper { unsearched = added }
            if let open = added.first(where: without.contains) { await openCrop(open, notFound: without) } else { lookForFingers() }
        }
    }

    private nonisolated static func bring(_ one: Incoming, into dir: URL, findPaper: Bool, filter: ScanFilter) throws -> (page: DocScanPage, found: Bool) {
        var page: DocScanPage
        switch one.source {
        case .scan(let scan, let n):
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            guard let url = autoreleasepool(invoking: { ScanImaging.store(scan.imageOfPage(at: n), in: dir, edge: ScanPlan.pageEdge) }) else { throw LibraryError("The page couldn't be written. The iPhone may be full.") }
            page = DocScanPage(url: url)
        case .file(let url, let take):
            // Whatever comes of it, a copy that was made for this doesn't stay.
            defer { if take { try? FileManager.default.removeItem(at: url) } }
            page = try ScanImaging.bring(url, take: take, into: dir)
        }
        if let known = one.corners, let size = ScanImaging.size(page.url) {
            let shown = page.turn % 180 == 0 ? size : CGSize(width: size.height, height: size.width)
            page.corners = known.on(shown).stored(page.turn, in: shown)
        } else if findPaper { page.corners = ScanImaging.paper(in: page) }
        page.look = ScanHabits().newLook(filter, colourful: filter != .auto || ScanImaging.isColourful(page))
        return (page, page.corners != nil)
    }

    /// The paper of this country, before a size was chosen.
    private static var usualSize: ScanPaperSize { Paper.localDefault == .letter ? .letter : .a4 }

    private func lookForFingers() {
        let photos = unsearched.compactMap { store[$0] }.filter { !$0.fixes.contains(.fingers) }
        unsearched = []
        guard !photos.isEmpty else { return }
        let now = visit
        searching?.cancel()
        searching = Task {
            for page in photos {
                guard (try? await aside({ ScanImaging.hasFingers(page) })) == true else { continue }
                guard now == visit, !Task.isCancelled, store[page.id] != nil else { return }
                finger = page.id
                if crop == nil, panel == nil { current = page.id }
                return
            }
        }
    }

    // MARK: - Changing pages

    /// A filter as it was used last. Auto colour looks at the picture for it: off the main thread.
    nonisolated static func look(_ page: DocScanPage, _ filter: ScanFilter) -> ScanLook {
        ScanHabits().look(filter, colourful: filter != .auto || ScanImaging.isColourful(page))
    }

    func setFilter(_ page: DocScanPage, _ filter: ScanFilter) {
        habits.filter = filter
        let now = visit
        Task {
            guard let look = try? await aside({ ScanHabits().newLook(filter, colourful: filter != .auto || ScanImaging.isColourful(page)) }), now == visit, habits.filter == filter else { return }
            change { $0.change(page.id) { $0.with { $0.look = look } } }
            offer(.look(page: page.id))
        }
    }

    func setStrength(_ page: DocScanPage, _ strength: Int) {
        change { $0.change(page.id) { $0.with { $0.look.strength = strength } } }
        offer(.look(page: page.id))
        guard let filter = store[page.id]?.look.filter else { return }
        Task { try? await aside { ScanHabits().remember(strength, filter, colourful: filter != .auto || ScanImaging.isColourful(page)) } }
    }

    func setSize(_ page: DocScanPage, _ size: ScanPaperSize) {
        habits.size = size
        change { $0.change(page.id) { $0.with { $0.size = size } } }
        offer(.size(page: page.id))
        if size == .original, quality == .hd { message = "HD quality works with every page size but Original size." }
    }

    func setQuality(_ new: ScanQuality) {
        habits.quality = new
        quality = new
    }

    func turn(_ page: DocScanPage) {
        change { $0.change(page.id) { $0.turned(90) } }
        offer(ScanOffer.turned(page.id, 90, after: offer))
    }

    private func offer(_ new: ScanOffer?) { offer = pages.count > 1 ? new : nil }

    /// Does to all pages what was just done to one. The offer stays while the others are looked at.
    func applyToAll() {
        guard let taken = offer else { return }
        offer = nil
        if case .fixes(_, let added) = taken, added.contains(.curves) { return flattenAll(taken) }
        change { s in
            let new = Dictionary(uniqueKeysWithValues: taken.applied(to: s.pages).map { ($0.id, $0) })
            s.change { new[$0.id] ?? $0 }
        }
    }

    func move(_ id: String, by: Int) { change { $0.move(id, by: by) } }

    func remove(_ page: DocScanPage) {
        offer = nil
        read[page.id] = nil
        change { $0.remove([page.id]) }
    }

    func clear() {
        (password, offer, finger, read) = (nil, nil, nil, [:])
        change { $0.clear() }
    }

    // MARK: - Clean-up

    /// Work that takes a while and can be ended with `stop`; what it changes, it changes at its end.
    private func look(_ label: String, _ then: @escaping @MainActor () async throws -> Void) {
        guard !isBusy else { return }
        busy = label
        message = nil
        canStop = true
        let now = visit
        work = Task {
            do { try await then() } catch is CancellationError {} catch { if now == visit { message = ToolJob.sentence(error) } }
            guard now == visit else { return }
            canStop = false
            busy = adding > 0 ? "Adding pages" : nil
        }
    }

    func stop() { work?.cancel() }

    /// How the page is bent; nil if it isn't, or if that can't be told.
    private func shape(_ page: DocScanPage) async throws -> ScanFlat? {
        let found = try await aside { try ScanImaging.bend(page) }
        try Task.checkCancellation()
        return found
    }

    /// Puts one thing right on the page, or everything that needs it ([fix] nil); says so if there is nothing.
    func cleanUp(_ page: DocScanPage, _ fix: ScanFix?) {
        if let fix, page.fixes.contains(fix) {
            change { $0.change(page.id) { p in fix == .curves ? p.flattened(nil) : p.with { $0.fixes.remove(fix) } } }
            offer = nil
            return
        }
        look("Looking at the page") { [self] in
            let flat = fix == .curves || fix == nil && page.unrolled == nil ? try await shape(page) : nil
            var add: Set<ScanFix> = []
            if fix != .curves {
                let now = flat.map(page.flattened) ?? page
                let needed = try await aside { ScanImaging.needed(now) }
                add = fix.map { needed.intersection([$0]) } ?? needed.subtracting(page.fixes)
            }
            try Task.checkCancellation()
            if add.isEmpty, flat == nil { return message = fix?.none ?? "Nothing on this page needs cleaning up." }
            change { $0.change(page.id) { p in (flat.map(p.flattened) ?? p).with { $0.fixes.formUnion(add) } } }
            if flat != nil { add.insert(.curves) }
            offer(.fixes(page: page.id, added: add))
        }
    }

    /// The question about a finger was answered with Remove.
    func removeFinger() {
        guard let page = store[finger] else { return finger = nil }
        finger = nil
        current = page.id
        // It was seen on a smaller picture: no need to look again.
        change { $0.change(page.id) { $0.with { $0.fixes.insert(.fingers) } } }
    }

    /// What was just added to one page on all pages, where curves are made flat: each page is bent in its own way.
    private func flattenAll(_ taken: ScanOffer) {
        look("Looking at the pages") { [self] in
            let others = store.pages.filter { $0.id != taken.page && $0.unrolled == nil }
            var shapes: [String: ScanFlat] = [:]
            for (n, page) in others.enumerated() {
                if others.count > 1 { busy = "Looking at page \(n + 1) of \(others.count)" }
                shapes[page.id] = try await shape(page)
            }
            let missed = others.count - shapes.count
            change { s in
                let new = Dictionary(uniqueKeysWithValues: taken.applied(to: s.pages).map { p in (p.id, shapes[p.id].map(p.flattened) ?? p) })
                s.change { new[$0.id] ?? $0 }
            }
            if missed > 0 { message = "No curved lines of text were found on \(missed) \(missed == 1 ? "page. Its shape stays" : "pages. Their shape stays") as it is." }
        }
    }

    /// Takes back the clean-up of all pages; filters, crops, turns and sizes stay.
    func revertCleanUp() {
        offer = nil
        change { $0.change { $0.with { ($0.fixes, $0.flat) = ([], nil) } } }
    }

    // MARK: - Crop

    /// Opens the crop of all pages at [page].
    func openCrop(_ page: String, notFound: Set<String> = []) async {
        let all = store.pages, now = visit
        let list = (try? await aside { all.compactMap { p in ScanImaging.size(p.url).map { ScanCrop.Page(p, stored: $0) } } }) ?? []
        guard now == visit else { return }
        guard !list.isEmpty else { return message = "The picture of this page can't be read." }
        offer = nil
        crop = ScanCrop(list, at: page, notFound: notFound)
    }

    /// The frame on the paper of these pages. [offers]: the others could have it too.
    func autoCrop(_ on: [ScanCrop.Page], offers: Bool) {
        look("Looking for the paper") { [self] in
            var missed = 0
            for page in on {
                let found = try await aside { ScanImaging.paper(in: page.page) }
                try Task.checkCancellation()
                guard crop != nil else { return }
                if let found { crop?.step(page, .auto, found.turned(page.page.turn, into: page.size)) } else { missed += 1 }
            }
            if offers, missed == 0, let page = on.first { crop?.offer(.auto, page) }
            if missed > 0 { message = on.count == 1 ? "The edges of the paper weren't found. Drag the corners to them." : "The edges of the paper weren't found on \(missed) \(missed == 1 ? "page" : "pages")." }
        }
    }

    /// Expand or Auto on the other pages too.
    func cropAll() {
        guard let taken = crop?.takeOffer() else { return }
        if taken.by == .auto { autoCrop(taken.on, offers: false) } else { for page in taken.on { crop?.step(page, .expand, page.whole) } }
    }

    /// The switch for curves on [page]. It stays off if there is nothing to make flat.
    func flatten(_ page: ScanCrop.Page, _ on: Bool) {
        guard on else {
            crop?.flatten(page, false)
            return message = "The page stays as curved as it is in the picture."
        }
        look("Looking for curved lines") { [self] in if try await findShapes([page]) > 0 { message = ScanFix.curves.none } }
    }

    /// Shows [page] as it will be, or the frame again.
    func previewCrop(_ page: ScanCrop.Page, _ on: Bool) {
        crop?.letGo(page)
        guard on, crop?.open.contains(page) == true else {
            crop?.preview = on
            return
        }
        look("Looking for curved lines") { [self] in
            var missed = 0
            // The frame can still be moved meanwhile: then once more.
            while crop?.open.contains(page) == true { missed += try await findShapes([page]) }
            if missed > 0 { message = ScanFix.curves.none }
            if crop?.at == page.id { crop?.preview = true }
        }
    }

    /// Looks for the shape of the pages as they are cropped now; those without one are no longer to be made flat. How many that are.
    private func findShapes(_ on: [ScanCrop.Page]) async throws -> Int {
        var missed = 0
        for (n, page) in on.enumerated() {
            guard let now = crop else { throw CancellationError() }
            if on.count > 1 { busy = "Looking at page \(n + 1) of \(on.count)" }
            let at = now.corners(page), flat = now.isShapeOpen(page) ? try await shape(now.cropped(page)) : now.shape(page)
            crop?.found(page, at, flat)
            if flat == nil { missed += 1 }
        }
        return missed
    }

    func saveCrop() {
        guard let now = crop else { return }
        if now.open.isEmpty { return keepCrop() }
        // Another crop shows another part of the bent page. A frame can still be moved meanwhile: then once more.
        look("Looking for curved lines") { [self] in
            var missed = 0
            while let open = crop?.open, !open.isEmpty { missed += try await findShapes(open) }
            guard crop != nil else { return }
            keepCrop()
            if missed > 0 { message = "No curved lines of text were found on \(missed) \(missed == 1 ? "page, so it is" : "pages, so they are") only cropped." }
        }
    }

    private func keepCrop() {
        guard let done = crop else { return }
        crop = nil
        message = nil
        let new = done.result
        change { $0.change { p in new[p.id].map { n in p.with { $0.corners = n.corners }.flattened(n.unrolled) } ?? p } }
        current = done.at
        lookForFingers()
    }

    func dropCrop() {
        work?.cancel()
        if let at = crop?.at { current = at }
        crop = nil
        message = nil
        lookForFingers()
    }

    // MARK: - The document

    /// What goes beside the document in My files, made with the last PDF: the pages, to be edited
    /// again, and what they say. Not with a password: they would be there for everyone to see.
    private(set) var side: URL?
    /// The pages as they were when it was made.
    private var made: [DocScanPage] = []

    /// Which page of the document being edited each page is, nil for one that came since; nil altogether for a new scan.
    var order: [Int?]? { editing == nil ? nil : made.map { p in before.firstIndex { $0.id == p.id } } }

    /**
     The pages, as they were set, as one PDF. [full]: to save or share, with the text unseen and the
     password, if one is set; printing needs neither, and a printer couldn't open a locked file. If
     the text can't be read, the PDF is still made and a message says it can't be searched.
     */
    func makePDF(full: Bool, _ job: ToolJob) async throws -> [URL] {
        let list = store.pages, folder = ToolFolder.new(), name = name, quality = quality, usual = Paper.localDefault.size
        guard !list.isEmpty else { throw LibraryError("There are no pages.") }
        if let old = side { try? FileManager.default.removeItem(at: old.deletingLastPathComponent()) }
        (side, made) = (nil, list)
        let text = full ? try await texts(list, job) : [:], lock = full && editing == nil ? password : nil, whole = text.count == list.count
        // The open version never lies under the name that is shared.
        let open = folder.appendingPathComponent(lock == nil ? "\(name).pdf" : "open.pdf"), out = folder.appendingPathComponent("\(name).pdf")
        let share = full ? 0.5 : 1.0
        do {
            try await aside {
                try ScanImaging.write(list, to: open, quality: quality, usual: usual, text: text) { n in
                    try Task.checkCancellation()
                    job.far(1 - share + share * Double(n) / Double(list.count))
                }
                if let lock {
                    defer { try? FileManager.default.removeItem(at: open) }
                    try PdfFile.write(try PdfFile.open(open), to: out, password: lock)
                }
            }
            if full, lock == nil {
                let beside = ToolFolder.new().appendingPathComponent("side", isDirectory: true)
                try await aside {
                    try ScanPageStore.copy(list, to: beside.appendingPathComponent(LibraryStore.scan, isDirectory: true))
                    if whole { try TextKept.keep(list.map { text[$0.id] }, in: beside) }
                }
                side = beside
            }
            try Task.checkCancellation()
        } catch {
            try? FileManager.default.removeItem(at: folder)
            throw error
        }
        return [out]
    }

    /// The document is in My files, and its pages with it: they aren't needed here any more.
    func isKept() {
        if let old = side { try? FileManager.default.removeItem(at: old.deletingLastPathComponent()) }
        guard side != nil, store.pages == made else { return side = nil }
        side = nil
        if editing != nil { discard() } else { clear() }
    }

    /**
     What stands on each page, by its id: as kept beside the document, which the user may have corrected,
     as read before, or read now, from the picture without its filter: that is read better.
     */
    private func texts(_ list: [DocScanPage], _ job: ToolJob) async throws -> [String: TextPage] {
        let old = editing.flatMap { TextKept.layout(in: Library.shared.store.side(of: $0)) }.flatMap { $0.count == before.count ? $0 : nil }
        var out: [String: TextPage] = [:], failed = false
        for (n, page) in list.enumerated() {
            job.far(0.5 * Double(n) / Double(list.count))
            if let i = before.firstIndex(where: { $0.id == page.id }), page.showsSame(as: before[i]), let known = old?[i] { out[page.id] = known; continue }
            if let known = read[page.id], page.showsSame(as: known.page) { out[page.id] = known.text; continue }
            do {
                let picture = try await aside { ScanImaging.draw(ScanImaging.bare(page), edge: ScanPlan.readEdge) }
                guard let picture else { throw LibraryError("Page \(n + 1) can't be read.") }
                let lines = try await Ocr.pieces(in: picture, languages: TextLanguages.now.phone())
                let text = TextLayout.page(lines, size: CGSize(width: picture.width, height: picture.height), source: .phone)
                (out[page.id], read[page.id]) = (text, (page, text))
            } catch is CancellationError { throw CancellationError() } catch { failed = true }
            try Task.checkCancellation()
        }
        if failed { message = "The text of some pages couldn't be read, so it can't be found by a search." }
        return out
    }
}
