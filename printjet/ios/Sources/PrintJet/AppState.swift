import SwiftUI
import UIKit

/// Everything the screens share: printers, the chosen one, the open document, the running job.
/// One for the app, shared with the Live Activity's buttons (PrintActivity.swift).
@MainActor
final class AppState: ObservableObject {

    static let shared = AppState()

    @Published private(set) var discovered: [Printer] = []
    /// Names given to printers ("Home", "Office"): PrinterNames.
    @Published private(set) var names: [String: String] = DemoMode.isOn ? [:] : PrinterNames.load()
    @Published private(set) var manual: [Printer] = []
    @Published private(set) var scanning = false
    @Published private(set) var reachable: [String: Bool] = [:]
    /// The address that answered for each printer; jobs go there.
    @Published private(set) var printURL: [String: URL] = [:]
    /// What the last check tried, for the printer's details screen.
    @Published private(set) var lastCheck: [String: [AddressCheck]] = [:]
    private var checking: Set<String> = []
    private var retry: Task<Void, Never>?
    @Published var selectedID: String? = nil {
        didSet { defaults.set(selectedID, forKey: "printer") }
    }
    /// The open document's settings. The ones a new document keeps (PrintOptions.forNewDocument)
    /// are remembered here; settings a screen opened its document with (temporaryOptions) are not.
    @Published var options = PrintOptions() {
        didSet { if restoreOptions == nil { save(options, "options") } }
    }
    @Published var document: PrintDocument? { didSet { if document != nil { StartScreen.isTaken = true } } }
    /// The running job; every change also goes to the Live Activity.
    @Published var job: JobStage? { didSet { syncActivity() } }
    @Published private(set) var history: [HistoryEntry] = []
    @Published var openError: String?
    /// A screen Siri, Shortcuts or the Action button asked for (Intents/IntentRouting.swift).
    @Published var route: AppRoute? { didSet { if route != nil { StartScreen.isTaken = true } } }

    private let defaults = UserDefaults.standard
    private lazy var discovery = PrinterDiscovery(
        onChange: { [weak self] list in
            self?.discovered = list
            self?.autoSelect()
        },
        onScanning: { [weak self] busy in self?.scanning = busy }
    )

    private init() {
        selectedID = UserDefaults.standard.string(forKey: "printer")
        options = Self.load("options") ?? PrintOptions()
        history = Self.load("history") ?? []
        manual = Self.load("manual") ?? []
        // A two-sided job left waiting for side 2 by the last run (the app may have been closed).
        if let waiting: PendingBacks = Self.load("pendingBacks") {
            if FileManager.default.fileExists(atPath: Self.backsFile.path) {
                pendingBacks = waiting
                activityJob = ActivityJob(title: waiting.title, printer: waiting.printer.displayName, sides: 2, sheets: waiting.sheets)
            } else {
                defaults.removeObject(forKey: "pendingBacks")
            }
        }
        PrintActivityController.resume(waiting: pendingBacks.map {
            PrintActivityAttributes.ContentState(stage: .turnOver, side: 1, sides: 2, sheets: $0.sheets, asksPin: $0.isPrivate)
        })
    }

    /// Every printer found or added, under the names given to them.
    var printers: [Printer] {
        PrinterNames.apply(names, to: discovered)
            .sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
            + PrinterNames.apply(names, to: manual)
    }

    var selected: Printer? { printers.first { $0.id == selectedID } }

    var readiness: Readiness {
        guard let p = selected else { return scanning ? .searching : .none }
        switch reachable[p.id] {
        case true?: return .ready
        case false?: return .unreachable
        case nil: return .checking
        }
    }

    // MARK: - Printers

    func scan() { discovery.start() }

    func stopScan() { discovery.stop() }

    func choose(_ p: Printer) {
        selectedID = p.id
        checkReachable(p)
    }

    func addManual(address: String) -> String? {
        guard let p = PrinterDiscovery.manualPrinter(address: address) else {
            return "Enter an IP address, like 192.168.1.20"
        }
        manual.removeAll { $0.id == p.id }
        manual.append(p)
        save(manual, "manual")
        choose(p)
        return nil
    }

    /// Names [p], or gives it its own name back when [name] is blank.
    func rename(_ p: Printer, to name: String) {
        names = PrinterNames.setting(name, for: p, in: names)
        if !DemoMode.isOn { PrinterNames.save(names) }
    }

    func removeManual(_ p: Printer) {
        manual.removeAll { $0.id == p.id }
        save(manual, "manual")
        if selectedID == p.id { selectedID = nil }
    }

    /// Picks the only printer on the network when nothing was chosen before, and asks the chosen
    /// one again whenever the list changes while it isn't answering (a printer asleep when the
    /// app opened is found again once it wakes).
    private func autoSelect() {
        if selectedID == nil, printers.count == 1, let only = printers.first { choose(only) }
        if let p = selected, reachable[p.id] != true { checkReachable(p) }
    }

    /**
     Asks the printer whether it is there, at each of its addresses in turn until one answers
     (the one that answered last time first, a few seconds each: PrinterAddresses.swift);
     jobs then go to that address. While the chosen printer doesn't answer, it is asked again
     every 15 seconds. [showChecking] shows "Checking…" meanwhile, for a check the user asked for.
     */
    func checkReachable(_ p: Printer? = nil, showChecking: Bool = false) {
        guard let p = p ?? selected, !checking.contains(p.id) else { return }
        if DemoMode.isOn { lastCheck[p.id] = PrinterAddresses.demo(p); printURL[p.id] = lastCheck[p.id]?.first(where: \.ok)?.url; return }
        checking.insert(p.id)
        if showChecking { reachable[p.id] = nil }
        Task { @MainActor in
            // The printer as discovery knows it now: its host name and IP arrive after its name.
            let current = { [weak self] in self?.printers.first { $0.id == p.id } ?? p }
            let result = await PrinterAddresses.check(first: printURL[p.id] ?? PrinterAddresses.remembered(p.id), addresses: { current().allURLs })
            let tried = result.tried
            var answered = result.answered
            // AirPrint's lookup can miss a printer that answers IPP at its IP address (the
            // Android app prints to it there): ask over IPP before calling it not responding.
            if answered == nil, let found = await IppCenter.shared.refresh(current()) { answered = found.endpoint.ippURL }
            checking.remove(p.id)
            lastCheck[p.id] = tried
            if let answered { printURL[p.id] = answered; PrinterAddresses.remember(answered, for: p.id) }
            reachable[p.id] = answered != nil
            NSLog("PrintJet: %@ %@", p.name, tried.map { "\($0.url.absoluteString) \(PrinterAddresses.outcome($0))" }.joined(separator: ", "))
            scheduleRetry()
        }
    }

    private func scheduleRetry() {
        retry?.cancel()
        guard let p = selected, reachable[p.id] == false else { return }
        retry = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(15))
            guard !Task.isCancelled, let self, UIApplication.shared.applicationState == .active else { return }
            self.checkReachable(self.selected)
        }
    }

    /// [p] with the address that last answered, for sending a job.
    private func target(_ p: Printer) -> Printer {
        var t = p
        if let url = printURL[p.id] { t.url = url }
        return t
    }

    // MARK: - Documents and jobs

    /// Settings to put back when the document closes (the passport maker uses its own).
    private var restoreOptions: PrintOptions?

    /// The settings a new document opened now would start with: a base for screens that open
    /// their document with settings of their own.
    var newDocumentOptions: PrintOptions { (restoreOptions ?? options).forNewDocument() }

    /// Opens [doc] with [temporaryOptions]; the user's own settings return when it closes.
    func open(_ doc: PrintDocument?, temporaryOptions: PrintOptions) {
        guard let doc else { return open(nil) }
        if restoreOptions == nil { restoreOptions = options }
        options = temporaryOptions
        show(doc)
    }

    /// Opens a new document: one-off settings (copies, pages, pages per sheet, two-sided, photo
    /// paper…) go back to the defaults, the lasting ones stay (PrintOptions.forNewDocument).
    func open(_ doc: PrintDocument?) {
        guard let doc else {
            openError = "PrintJet can't open that file. It prints PDFs and pictures."
            return
        }
        // A document opened with settings of its own (the passport sheet) is replaced: the
        // user's own settings come back first.
        if let saved = restoreOptions {
            restoreOptions = nil
            options = saved
        }
        let fresh = options.forNewDocument()
        if fresh != options { options = fresh }
        show(doc)
    }

    /// The open document made again with the same settings (Word's page numbers turned on or
    /// off): whatever was changed for it stays.
    func reopen(_ doc: PrintDocument) {
        selectedPages = selectedPages.filter { $0 < doc.pageCount }
        if selectedPages.isEmpty { selectedPages = Set(0..<doc.pageCount) }
        doc.origin = document?.origin ?? PrintOrigin()
        document = doc
    }

    /// What a document is called outside the print screen: at the printer, on the Lock Screen and in Activity.
    func publicTitle(_ doc: PrintDocument) -> String {
        switch doc.origin.isPrivate {
        case true?: PublicName.locked
        case false?: doc.title
        case nil: PublicName.of(doc.title, Library.shared.tree)
        }
    }

    var printsPrivate: Bool { document.map { publicTitle($0) == PublicName.locked } == true }

    /// Names that became private while a job with one of them was on its way: Activity gets it at the end.
    private var hiddenNames: [String] = []

    private static func isOne(_ title: String, of names: [String]) -> Bool { names.contains { PublicName.isOf($0, title.replacingOccurrences(of: " + more", with: "")) } }

    /// [old] has got another name.
    func renamed(_ old: Doc) {
        guard history.contains(where: { $0.doc == nil && Self.isOne($0.title, of: [old.name]) }) else { return }
        for i in history.indices where history[i].doc == nil && Self.isOne(history[i].title, of: [old.name]) { history[i].doc = old.id }
        save(history, "history")
    }

    /// These documents are private from now on: what was printed of them loses its name.
    func hide(_ docs: [Doc]) {
        let names = docs.map(\.name), ids = Set(docs.map(\.id))
        func isOne(_ title: String) -> Bool { Self.isOne(title, of: names) }
        func isTold(_ entry: HistoryEntry) -> Bool { entry.title != PublicName.locked && (isOne(entry.title) || entry.doc.map(ids.contains) == true) }
        hiddenNames += names
        func origin(_ title: String) -> PrintOrigin { PrintOrigin(docs: docs.filter { Self.isOne(title, of: [$0.name]) }.map(\.id), isPrivate: true) }
        if let i = document?.title, isOne(i), document?.origin.isPrivate == nil { document?.origin = origin(i) }
        if var pending = pendingBacks, isOne(pending.title) {
            (pending.docs, pending.title) = (origin(pending.title).docs, PublicName.locked)
            pendingBacks = pending
        }
        if let title = activityJob?.title, isOne(title) { activityJob?.title = PublicName.locked }
        PrintActivityController.end(where: isOne)
        guard history.contains(where: isTold) else { return }
        for i in history.indices where isTold(history[i]) { history[i].title = PublicName.locked }
        save(history, "history")
    }

    private func show(_ doc: PrintDocument) {
        // How an earlier job went, or its side 2, is on Home: not over this document.
        if document == nil { rest() }
        selectedPages = Set(0..<doc.pageCount)
        document = doc
    }

    func openTestPage() {
        open(PrintDocument.testPage(printerName: selected?.displayName ?? "your printer"))
    }

    func closeDocument() {
        if case .sending? = job { return }
        if case .turnOver? = job { pendingBacks = nil }
        job = nil
        leaveDocument()
    }

    private func leaveDocument() {
        document = nil
        if let saved = restoreOptions {
            options = saved
            restoreOptions = nil
        }
    }

    /// Nobody gave the PIN of the document on the print screen: it goes, but not its job. That is sent to
    /// its end, a side 2 waits on, and Home shows both.
    func putAway() {
        rest()
        leaveDocument()
    }

    /// A job that is over, or waits for its side 2, as after a new start of PrintJet: the Lock Screen keeps showing it.
    private func rest() {
        switch job {
        case .preparing?, .sending?, nil: break
        default: (activityJob, job) = (nil, nil)
        }
    }

    /// The backs of a two-sided-by-hand job, sent when the user has turned the stack over. Kept on
    /// disk, so "Print side 2" works from the Live Activity after iOS has closed the app.
    struct PendingBacks: Codable, Equatable {
        var title: String
        var photos: Bool
        var printer: Printer
        var options: PrintOptions
        var pages: Int
        var sheets: Int
        /// The private documents it was printed from (PrintOrigin).
        var docs: [String]?
        /// After PrintJet was left, side 2 needs the PIN.
        var isPrivate: Bool { title == PublicName.locked }
    }
    /// How often PrintJet had come back when the PIN counted for side 2; nil if PrintJet was closed since.
    private var backsSince: Int?
    @Published private(set) var pendingBacks: PendingBacks? {
        didSet {
            guard !DemoMode.isOn else { return }
            if let pendingBacks { save(pendingBacks, "pendingBacks") } else {
                defaults.removeObject(forKey: "pendingBacks")
                try? FileManager.default.removeItem(at: Self.backsFile)
            }
        }
    }
    private static var backsFile: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("pending-backs.pdf")
    }

    /// The job the Live Activity shows. Nil when no activity belongs to the current [job].
    private struct ActivityJob {
        var title: String
        var printer: String
        var sides: Int
        var sheets: Int
        /// The side being sent, or last sent.
        var side = 1
    }
    private var activityJob: ActivityJob?

    /// Mirrors [job] on the Live Activity, and gives back the background time once nothing is
    /// being sent.
    private func syncActivity() {
        guard var info = activityJob else { return }
        typealias State = PrintActivityAttributes.ContentState
        switch job {
        case .preparing?:
            PrintActivityController.update(State(stage: .preparing, side: 1, sides: info.sides, sheets: info.sheets))
        case let .sending(side, of)?:
            info.side = side
            activityJob = info
            PrintActivityController.update(State(stage: .sending, side: side, sides: of, sheets: info.sheets))
        case let .turnOver(sheets)?:
            PrintActivityController.update(State(stage: .turnOver, side: 1, sides: 2, sheets: sheets, asksPin: pendingBacks?.isPrivate))
            PrintActivityController.releaseBackground()
        case let .done(ok, message)?:
            PrintActivityController.finish(State(stage: ok ? .done : .failed, side: info.side, sides: info.sides,
                                                 sheets: info.sheets, message: message))
            PrintActivityController.releaseBackground()
            activityJob = nil
        case let .cancelled(_, _, message)?:
            PrintActivityController.finish(State(stage: .cancelled, side: info.side, sides: info.sides,
                                                 sheets: info.sheets, message: message), keep: 5 * 60)
            PrintActivityController.releaseBackground()
            activityJob = nil
        case nil:
            PrintActivityController.endNow()
            PrintActivityController.releaseBackground()
            activityJob = nil
        }
    }

    /// Screenshot mode: the option sheet the print screen opens with.
    @Published var demoSheet: String?

    /// Screenshot mode: sample printers in place of a scan, with a few past jobs.
    func installDemo(printers: [Printer], selected: String) {
        discovered = printers
        // The printers screens show one named by its owner.
        if ["printers", "printer-ink"].contains(DemoMode.screen) { names = ["id:" + selected: "Home"] }
        for p in printers { reachable[p.id] = true }
        selectedID = selected
        history = [
            HistoryEntry(title: "Boarding pass", pages: 1, printer: printers[0].name, date: Date().addingTimeInterval(-600), ok: true, message: ""),
            HistoryEntry(title: "3 photos", pages: 3, printer: printers[0].name, date: Date().addingTimeInterval(-7200), ok: true, message: ""),
        ]
    }

    /// Screenshot mode: side 2 of a two-sided job left waiting, as after a relaunch.
    func installDemoBacks(title: String, sheets: Int, docs: [String]? = nil, printer: Printer? = nil) {
        guard let printer = printer ?? selected else { return }
        pendingBacks = PendingBacks(title: title, photos: false, printer: printer, options: options, pages: sheets * 2, sheets: sheets, docs: docs)
    }

    /// Pages ticked in the page picker when Pages is "Selected".
    @Published var selectedPages: Set<Int> = []

    /// The running job's work (drawing its pages, then sending), so Cancel can stop it.
    private var work: Task<Void, Never>?
    /// Cancel print was confirmed and the job is stopping.
    @Published private(set) var cancelling = false
    /// The last job's history entry, which Cancel marks when it stops a job after it was sent.
    private var lastEntryID: UUID?

    func print() {
        guard let doc = document, let printer = selected else { return }
        hiddenNames = []
        let options = self.options, title = publicTitle(doc)
        let plan = doc.plan(options: options, selected: selectedPages, printerDuplex: printer.duplex == true)
        guard plan.sheets > 0 else {
            activityJob = nil
            job = .done(ok: false, message: "No pages are selected. Choose pages to print in Pages.")
            return
        }
        let pages = plan.faces.reduce(0) { $0 + $1.placements.count }
        let sides = plan.isManual ? 2 : 1, sheets = plan.passes[0].count
        // On the Lock Screen and in the Dynamic Island, and kept running if the user leaves the app.
        activityJob = ActivityJob(title: title, printer: printer.displayName, sides: sides, sheets: sheets)
        PrintActivityController.start(title: title, printer: printer.displayName,
                                      state: .init(stage: .preparing, side: 1, sides: sides, sheets: sheets))
        PrintActivityController.holdBackground()
        IppCenter.shared.beginJob()
        cancelling = false
        job = .preparing
        let part: StopReport.Part = plan.isManual ? .sideOne : .whole
        // Cancel print stops the drawing (this task is cancelled) or the sending (IppCenter.cancel).
        work = Task { @MainActor in
            // Drawn off the main thread, a page at a time, straight to files.
            let first = Self.jobFile()
            do {
                try await doc.writePDF(faces: plan.passes[0], options: options, to: first)
            } catch {
                if cancelling {
                    return finishCancelled(StopReport(kind: .nothingSent), part: part, sheets: sheets, sides: sides,
                                           title: title, pages: pages, printer: printer)
                }
                finish(ok: false, message: "Couldn't prepare the pages: \(error.localizedDescription)",
                       title: title, pages: pages, printer: printer)
                return
            }
            if plan.isManual && !cancelling {
                do {
                    try await doc.writePDF(faces: plan.passes[1], options: options, to: Self.backsFile)
                    // Pages of a document that may be in the Safe have no place in the iPhone's backup.
                    var backs = Self.backsFile, values = URLResourceValues()
                    values.isExcludedFromBackup = true
                    try backs.setResourceValues(values)
                    // The address that answered, for sending side 2 after a relaunch.
                    pendingBacks = PendingBacks(title: title, photos: doc.isPhotos, printer: target(printer), options: options,
                                                pages: pages, sheets: sheets, docs: doc.origin.docs)
                    backsSince = Locks.shared.returns
                } catch {
                    if !cancelling {
                        finish(ok: false, message: "Couldn't keep side 2 for later: \(error.localizedDescription)",
                               title: title, pages: pages, printer: printer)
                        return
                    }
                }
            }
            if cancelling {
                pendingBacks = nil
                return finishCancelled(StopReport(kind: .nothingSent), part: part, sheets: sheets, sides: sides,
                                       title: title, pages: pages, printer: printer)
            }
            job = .sending(side: 1, of: sides)
            let result = await send(first, title: title, photos: doc.isPhotos, options: options,
                                    duplex: plan.printerDuplex, printer: printer)
            switch result {
            case .cancelled(let report):
                pendingBacks = nil
                finishCancelled(report, part: part, sheets: sheets, sides: sides, title: title, pages: pages, printer: printer)
            case let .finished(ok, message):
                if ok && cancelling {
                    // Cancel came just as the last of it went out: the printer is asked to stop it.
                    pendingBacks = nil
                    let report = await stopSent()
                    finishCancelled(report, part: part, sheets: sheets, sides: sides, title: title, pages: pages, printer: printer)
                } else if ok && plan.isManual {
                    job = .turnOver(sheets: sheets)
                } else {
                    if plan.isManual { pendingBacks = nil }
                    finish(ok: ok, message: message, title: title, pages: pages, printer: printer)
                }
            }
        }
    }

    /// A fresh file for side 1 of a job; earlier jobs' files are removed.
    private static func jobFile() -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PrintJetJobs", isDirectory: true)
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent(UUID().uuidString + ".pdf")
    }

    /// Direct IPP first, then AirPrint (IPP/DirectPrint.swift).
    private func send(_ pdf: URL, title: String, photos: Bool, options: PrintOptions, duplex: FlipEdge?, printer: Printer) async -> IppCenter.SendResult {
        await IppCenter.shared.send(pdf, title: title, photos: photos, options: options, duplex: duplex, to: target(printer)) { [weak self] percent in
            self?.mirrorSending(percent)
        }
    }

    /// A direct IPP job's progress, on the Live Activity.
    private func mirrorSending(_ percent: Int) {
        guard !cancelling, let info = activityJob, case let .sending(side, of)? = job else { return }
        PrintActivityController.update(.init(stage: .sending, side: side, sides: of, sheets: info.sheets, percent: percent))
    }

    /// Two-sided by hand: print the backs now that the stack is back in the tray. From the job
    /// screen, the Home card or the Live Activity's button; returns once the job is sent.
    func printBacks() async {
        func isFree() -> Bool { if case .sending? = job { false } else { !cancelling } }
        guard isFree(), let waiting = pendingBacks, await mayPrint(waiting), isFree(), let pending = pendingBacks else { return }
        activityJob = ActivityJob(title: pending.title, printer: pending.printer.displayName, sides: 2, sheets: pending.sheets, side: 2)
        guard FileManager.default.fileExists(atPath: Self.backsFile.path) else {
            pendingBacks = nil
            finish(ok: false, message: "Side 2 was lost. Print the document again.", title: pending.title, pages: pending.pages, printer: pending.printer)
            return
        }
        PrintActivityController.startIfNeeded(title: pending.title, printer: pending.printer.displayName,
                                              state: .init(stage: .sending, side: 2, sides: 2, sheets: pending.sheets))
        PrintActivityController.holdBackground()
        IppCenter.shared.beginJob()
        job = .sending(side: 2, of: 2)
        let task = Task { @MainActor in
            let result = await send(Self.backsFile, title: pending.title + " (side 2)", photos: pending.photos,
                                    options: pending.options, duplex: nil, printer: pending.printer)
            switch result {
            case .cancelled(let report):
                pendingBacks = nil
                finishCancelled(report, part: .sideTwo, sheets: pending.sheets, sides: 2,
                                title: pending.title, pages: pending.pages, printer: pending.printer)
            case let .finished(ok, message):
                if ok && cancelling {
                    pendingBacks = nil
                    let report = await stopSent()
                    finishCancelled(report, part: .sideTwo, sheets: pending.sheets, sides: 2,
                                    title: pending.title, pages: pending.pages, printer: pending.printer)
                    return
                }
                // A failed side 2 stays waiting, so it can be sent again (Try again, or the Home card).
                if ok { pendingBacks = nil }
                finish(ok: ok, message: ok ? "Both sides sent to \(pending.printer.displayName)." : message + " Side 2 is kept, so you can try again.",
                       title: pending.title, pages: pending.pages, printer: pending.printer)
            }
        }
        work = task
        await task.value
    }

    /// A private side 2 asks for the PIN, unless PrintJet has been in front since side 1.
    private func mayPrint(_ pending: PendingBacks) async -> Bool {
        let app = UIApplication.shared.applicationState
        guard pending.isPrivate, backsSince != Locks.shared.returns || app != .active else { return true }
        guard app != .background else {
            // The Lock Screen still had a button that prints: now it has one that opens PrintJet.
            PrintActivityController.update(.init(stage: .turnOver, side: 1, sides: 2, sheets: pending.sheets, asksPin: true))
            return false
        }
        return await Locks.shared.unlockPrint(pending.docs ?? [], "Print side 2")
    }

    /// "Print side 2" on the Lock Screen, for a private document. Any app can open the link: it does nothing for others.
    func openBacks() {
        guard pendingBacks?.isPrivate == true else { return }
        Locks.shared.whenOpen { Task { await self.printBacks() } }
    }

    /// The PINs of [ids] were given just now: also for their side 2.
    func knows(_ ids: [String]) {
        if let docs = pendingBacks?.docs, !docs.isEmpty, docs.allSatisfy(ids.contains) { backsSince = Locks.shared.returns }
    }

    // MARK: - Cancel print

    /**
     Cancel print, wherever the job is: while its pages are drawn (nothing is sent), while it is
     sent (the upload stops and the printer is asked to cancel the job, IPP Cancel-Job), while
     the stack waits to be turned over (side 2 is dropped, side 1 cancelled if still printing),
     or while the printer is still printing a job already sent. Returns once the job has stopped;
     the job screen then shows what happened. From the Live Activity after iOS closed PrintJet,
     cancels the direct job the last run left at the printer.
     */
    func cancelJob() async {
        guard !cancelling else { return }
        // The printer is asked even if PrintJet goes to the background meanwhile (after "Sent" or
        // at the turn-over nothing else holds the time). A job still running keeps its own hold.
        PrintActivityController.holdBackground()
        defer {
            switch job {
            case .preparing?, .sending?: break
            default: PrintActivityController.releaseBackground()
            }
        }
        switch job {
        case .preparing?:
            cancelling = true
            showCancelling()
            IppCenter.shared.cancel()
            // Nothing has gone out yet: the drawing stops between pages.
            work?.cancel()
            await work?.value
            cancelling = false
        case .sending?:
            cancelling = true
            showCancelling()
            IppCenter.shared.cancel()
            // The job's task asks the printer to cancel what it has, then shows the result.
            await work?.value
            cancelling = false
        case .turnOver(let sheets)?:
            cancelling = true
            showCancelling()
            let pending = pendingBacks
            let report = await IppCenter.shared.cancelAtPrinter()
            pendingBacks = nil
            let title = pending?.title ?? document.map(publicTitle) ?? "Document"
            let printer = pending?.printer ?? selected
            if let report {
                finishCancelled(report, part: .turnOver, sheets: sheets, sides: 2, title: title,
                                pages: pending?.pages ?? 0, printer: printer)
            } else {
                cancelled(side: 0, of: 2, message: StopReport.sideTwoDropped, title: title,
                          pages: pending?.pages ?? 0, printer: printer)
            }
        case .done(true, _)?:
            // Sent, but the printer is still printing it.
            guard IppCenter.shared.canCancelAtPrinter else { return }
            cancelling = true
            let report = await IppCenter.shared.cancelAtPrinter() ?? StopReport(kind: .alreadyFinished)
            cancelling = false
            guard case .done? = job else { return }
            let message = report.message(sheets: nil, part: .whole)
            guard report.kind == .stopped else {
                // Already printed, or the printer didn't stop it (no answer, can't, refused): the
                // job stays sent, with what happened and what to do.
                job = .done(ok: true, message: message)
                return
            }
            job = .cancelled(side: 1, of: 1, message: message)
            // The finished job's "Printed" on the Lock Screen would be wrong now.
            PrintActivityController.endAll()
            if let i = history.firstIndex(where: { $0.id == lastEntryID }) {
                history[i].ok = false
                history[i].cancelled = true
                history[i].message = message
                save(history, "history")
            }
            WidgetReload.all()
        case nil:
            // Launched by the Live Activity's Cancel after iOS closed PrintJet mid-job: the direct
            // job the last run left at the printer is cancelled, and a side 2 it kept is dropped
            // (the relaunch had turned its activity into "Turn the stack over").
            cancelling = true
            let report = await IppCenter.shared.cancelAtPrinter()
            cancelling = false
            guard job == nil, let pending = pendingBacks else { return }
            pendingBacks = nil
            let message = report?.message(sheets: pending.sheets, part: .sideOne) ?? StopReport.sideTwoDropped
            PrintActivityController.finish(.init(stage: .cancelled, side: 1, sides: 2, sheets: pending.sheets,
                                                 message: message), keep: 5 * 60)
            activityJob = nil
        default:
            return
        }
    }

    /// Cancel came as the job finished sending: the printer is asked to stop what it has.
    private func stopSent() async -> StopReport {
        if let report = await IppCenter.shared.cancelAtPrinter() { return report }
        return StopReport(kind: IppCenter.shared.job?.path == .airPrint ? .airPrint : .alreadyFinished)
    }

    /// The Live Activity says the job is stopping while Cancel waits for the printer.
    private func showCancelling() {
        guard let info = activityJob else { return }
        PrintActivityController.update(.init(stage: .cancelled, side: info.side, sides: info.sides,
                                             sheets: info.sheets, message: "Stopping the print…"))
    }

    /// Two-sided by hand: keep side 1 only.
    func cancelBacks() {
        guard let pending = pendingBacks, !cancelling else { return }
        if case .sending? = job { return }
        activityJob = ActivityJob(title: pending.title, printer: pending.printer.displayName, sides: 2, sheets: pending.sheets)
        pendingBacks = nil
        finish(ok: true, message: "Printed the first side only.", title: pending.title, pages: pending.pages, printer: pending.printer)
    }

    private func finish(ok: Bool, message: String, title: String, pages: Int, printer: Printer) {
        cancelling = false
        job = .done(ok: ok, message: message)
        record(HistoryEntry(title: title, pages: pages, printer: printer.displayName, date: Date(), ok: ok, message: message), printer: printer)
    }

    /// Cancel print: the job stopped; [report] says how far it got.
    private func finishCancelled(_ report: StopReport, part: StopReport.Part, sheets: Int, sides: Int,
                                 title: String, pages: Int, printer: Printer?) {
        if report.printedAnyway(part), let printer {
            // Too late: the printer had already printed it all. Not called cancelled.
            finish(ok: true, message: report.message(sheets: sheets, part: part), title: title, pages: pages, printer: printer)
            return
        }
        let stoppedSide: Int
        switch part {
        case .whole, .sideOne: stoppedSide = 1
        case .turnOver: stoppedSide = report.kind == .stopped ? 1 : 0
        case .sideTwo: stoppedSide = 2
        }
        cancelled(side: stoppedSide, of: sides, message: report.message(sheets: sheets, part: part),
                  title: title, pages: pages, printer: printer)
    }

    private func cancelled(side: Int, of sides: Int, message: String, title: String, pages: Int, printer: Printer?) {
        cancelling = false
        job = .cancelled(side: side, of: sides, message: message)
        guard let printer else { return }
        record(HistoryEntry(title: title, pages: pages, printer: printer.displayName, date: Date(), ok: false,
                            message: message, cancelled: true), printer: printer)
    }

    private func record(_ entry: HistoryEntry, printer: Printer) {
        var entry = entry
        if Self.isOne(entry.title, of: hiddenNames) { entry.title = PublicName.locked }
        history.insert(entry, at: 0)
        history = Array(history.prefix(30))
        save(history, "history")
        lastEntryID = entry.id
        checkReachable(printer)
        // The Printer widget asks the printer again and shows this job.
        WidgetReload.all()
    }

    /// Adds another file's pages to the open job.
    func append(_ more: PrintDocument?) {
        guard let more else {
            openError = "PrintJet can't open that file. It prints PDFs and pictures."
            return
        }
        let before = document?.pageCount ?? 0
        let printing = printingPages
        document?.append(more)
        if let doc = document {
            // Added pages print too. Odd, Even or a range could leave some of them out, so Pages
            // then turns to Selected: what printed before, and every added page.
            let added = Set(before..<doc.pageCount)
            if options.pageSet == .all || options.pageSet == .selected {
                selectedPages.formUnion(added)
            } else {
                tickPages(printing.union(added))
            }
        }
        objectWillChange.send()
    }

    func clearHistory() {
        history = []
        save(history, "history")
    }

    // MARK: - Storage

    private func save<T: Encodable>(_ value: T, _ key: String) {
        if let data = try? JSONEncoder().encode(value) { defaults.set(data, forKey: key) }
    }

    private static func load<T: Decodable>(_ key: String) -> T? {
        guard let data = UserDefaults.standard.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }
}
