import UIKit

/// How the current (or last) job is being sent, for the job's steps.
struct DirectJobStatus: Equatable {
    enum Path: Equatable { case ipp, airPrint }
    var path: Path
    /// "PWG raster, 300 dpi"
    var format: String?
    var line: String
    var percent: Int?
    /// What the printer says about the job afterwards (Get-Job-Attributes).
    var printerState: String?
    /// Why the job went by AirPrint, or what went wrong.
    var note: String?

    var summary: String {
        var parts = [path == .ipp ? "Direct IPP" : "AirPrint"]
        if let format { parts.append(format) }
        parts.append(percent.map { "\(line) \($0)%" } ?? line)
        if let printerState { parts.append(printerState) }
        return parts.joined(separator: " · ") + (note.map { "\n" + $0 } ?? "")
    }
}

/// A direct job the printer has, or is being sent: what Cancel-Job needs to name it. Kept in
/// UserDefaults while it may still print, so a Cancel tapped on the Live Activity after iOS
/// closed PrintJet still reaches it.
struct PrinterJob: Codable, Equatable {
    var endpoint: IppEndpoint
    var version: UInt16
    /// Nil while a Print-Job is uploading: the printer names the job only once it has all of it.
    var id: Int?
    /// The job-name it was sent with (Get-Jobs finds it by this).
    var name: String
    /// Printed on both sides by the printer: impressions are then not sheets.
    var twoSided: Bool
    var date = Date()
    /// The job PrintJet sent to this printer before this one (it may still be printing): Get-Jobs
    /// never takes it, or an older job, for this one.
    var after: Int? = nil

    private static let key = "directJobAtPrinter"

    static func save(_ job: PrinterJob?) {
        guard !DemoMode.isOn else { return }
        if let job, let data = try? JSONEncoder().encode(job) {
            UserDefaults.standard.set(data, forKey: key)
        } else {
            UserDefaults.standard.removeObject(forKey: key)
        }
    }

    /// The job a run iOS closed left at the printer, if it is recent enough to still be printing.
    static func load() -> PrinterJob? {
        guard !DemoMode.isOn, let data = UserDefaults.standard.data(forKey: key),
              let job = try? JSONDecoder().decode(PrinterJob.self, from: data),
              Date().timeIntervalSince(job.date) < 20 * 60 else { return nil }
        return job
    }
}

/**
 Direct IPP for every printer with a known IP address: status and ink levels for the details
 screen, and jobs sent straight to the printer (PDF, or PWG/Apple raster drawn from the pages),
 the way the Android app prints. AirPrint takes over when the direct path can't be used.

 Cancel print: cancel() cuts the drawing and the upload at once; the job is then cancelled at
 the printer with Cancel-Job. Printers with Create-Job and Send-Document get the job created
 first, so its job-id is known while the pages stream; others get Print-Job, and a cut upload's
 job is looked up with Get-Jobs.
 */
@MainActor
final class IppCenter: ObservableObject {

    static let shared = IppCenter()

    /// The last IPP answer from each printer (by Printer.id).
    struct Report: Equatable {
        var date: Date
        var info: IppPrinterInfo?
        var endpoint: IppEndpoint?
        var attempts: [IppAttempt]
        /// The last direct job's problem, when AirPrint had to take over.
        var lastError: String?
    }

    @Published private(set) var reports: [String: Report] = [:]
    @Published private(set) var job: DirectJobStatus?
    private var asking: [String: Task<IppClient.Found?, Never>] = [:]
    private var watcher: Task<Void, Never>?
    /// The running direct job's progress hook (the Live Activity), and the last 10% step given to it.
    private var onPercent: ((Int) -> Void)?
    private var sentStep = -1

    /// The direct job at the printer (or on its way), while it may still print.
    @Published private(set) var atPrinter: PrinterJob? {
        didSet { if atPrinter != oldValue { PrinterJob.save(atPrinter) } }
    }
    /// [atPrinter]'s job-state, as the watcher last heard it.
    @Published private(set) var atPrinterState: Int?
    /// send() is running.
    private var sending = false
    /// Cancel print was tapped for the running job.
    private var cancelRequested = false
    /// What cancel() cuts short: drawing the raster, a request or the upload, the wait for AirPrint.
    private var rendering: Task<Void, Error>?
    private var request: Task<Result<IppClient.Reply, IppClient.Failure>, Never>?
    private var abortAirPrint: (() -> Void)?
    /// How much of the job had gone out when Cancel was tapped.
    private var percentAtCancel: Int?

    private init() {
        atPrinter = PrinterJob.load()
    }

    // MARK: - Asking the printer

    /// Get-Printer-Attributes at the printer's plain-IPP addresses: status, ink and formats.
    @discardableResult
    func refresh(_ p: Printer) async -> IppClient.Found? {
        if let running = asking[p.id] { return await running.value }
        let endpoints = IppEndpoint.candidates(p.allURLs)
        let task = Task { @MainActor () -> IppClient.Found? in
            var found: IppClient.Found?
            var attempts: [IppAttempt] = []
            if !endpoints.isEmpty { (found, attempts) = await IppClient.find(endpoints) }
            var r = self.reports[p.id] ?? Report(date: Date(), attempts: [])
            r.date = Date()
            r.attempts = attempts
            r.info = found?.info
            r.endpoint = found?.endpoint
            self.reports[p.id] = r
            return found
        }
        asking[p.id] = task
        let found = await task.value
        asking[p.id] = nil
        return found
    }

    // MARK: - Sending

    enum Outcome {
        case sent(String)
        /// The printer may have the job: not sent again by AirPrint.
        case uncertain(String)
        /// Nothing was printed; AirPrint can try.
        case unavailable(String)
        /// Cancel print: what was stopped.
        case cancelled(StopReport)
    }

    /// How a job's send ended.
    enum SendResult: Equatable {
        case finished(ok: Bool, message: String)
        case cancelled(StopReport)
    }

    /// A new job starts (it may be cancelled while its pages are drawn, before send()).
    func beginJob() {
        cancelRequested = false
        percentAtCancel = nil
        // The last job's line ("Accepted as job 12 · Printed") isn't this job's: a job cancelled
        // before send() would show it under "Nothing was sent".
        job = nil
    }

    /**
     Sends the job's PDF: direct IPP first, AirPrint if that can't be used. [onPercent] gets the
     share of the job sent (direct IPP only), for the Live Activity.
     */
    func send(_ pdf: URL, title: String, photos: Bool, options: PrintOptions, duplex: FlipEdge?,
              to printer: Printer, onPercent: @escaping (Int) -> Void) async -> SendResult {
        let earlier = atPrinter
        watcher?.cancel()
        atPrinter = nil
        atPrinterState = nil
        guard !cancelRequested else { return .cancelled(StopReport(kind: .nothingSent)) }
        sending = true
        defer { sending = false }
        job = DirectJobStatus(path: .ipp, line: "Finding the printer")
        let outcome = await sendDirect(pdf, title: title, options: options, duplex: duplex, printer: printer,
                                       earlier: earlier, onPercent: onPercent)
        switch outcome {
        case .sent(let message):
            reports[printer.id]?.lastError = nil
            return .finished(ok: true, message: message)
        case .uncertain(let message):
            job?.note = message
            reports[printer.id]?.lastError = message
            return .finished(ok: false, message: message)
        case .cancelled(let report):
            return stopped(report)
        case .unavailable(let why):
            // Cancelled while the direct path was being tried: nothing went out.
            if cancelRequested { return stopped(StopReport(kind: .nothingSent)) }
            NSLog("PrintJet: direct IPP not used for %@: %@", printer.name, why)
            reports[printer.id]?.lastError = why
            job = DirectJobStatus(path: .airPrint, line: "Sending", note: "Direct IPP: \(why)")
            return await airPrint(pdf, title: title, photos: photos, options: options, duplex: duplex, printer: printer)
        }
    }

    private func stopped(_ report: StopReport) -> SendResult {
        switch report.kind {
        case .nothingSent: job?.line = "Not sent"
        case .airPrint: job?.line = "With AirPrint"
        case .alreadyFinished: job?.line = "Sent"
        default: job?.line = report.percentSent.flatMap { $0 < 100 ? "Stopped at \($0)%" : nil } ?? "Stopped"
        }
        job?.percent = nil
        if let state = report.jobState { job?.printerState = IppJobState.label(state) }
        return .cancelled(report)
    }

    /// AirPrint takes the PDF and from then on owns the job: iOS gives apps no way to cancel it.
    /// Cancel only stops waiting for it, and says so.
    private func airPrint(_ pdf: URL, title: String, photos: Bool, options: PrintOptions, duplex: FlipEdge?,
                          printer: Printer) async -> SendResult {
        let result: SendResult = await withCheckedContinuation { done in
            var answered = false
            let answer: (SendResult) -> Void = { result in
                guard !answered else { return }
                answered = true
                done.resume(returning: result)
            }
            abortAirPrint = { answer(.cancelled(StopReport(kind: .airPrint))) }
            Printing.send(pdf, title: title, photos: photos, options: options, duplex: duplex, to: printer) { ok, message in
                answer(.finished(ok: ok, message: message))
            }
        }
        abortAirPrint = nil
        switch result {
        case .finished(let ok, _): job?.line = ok ? "Sent" : "Not sent"
        case .cancelled: job?.line = "With AirPrint"
        }
        return result
    }

    /**
     Cancel print while send() runs: stops drawing and uploading at once. sendDirect then asks the
     printer to cancel what it already has, and send() returns .cancelled. Before send(), marks the
     job so it never starts.
     */
    func cancel() {
        guard !cancelRequested else { return }
        cancelRequested = true
        guard sending else { return }
        percentAtCancel = job?.percent
        job?.percent = nil
        job?.line = "Cancelling"
        rendering?.cancel()
        request?.cancel()
        abortAirPrint?()
    }

    /// A request cancel() can cut short (Validate-Job, the upload). Not started at all once Cancel
    /// was tapped: a tap while the job file was being rewritten found nothing to cut.
    private func cuttable(_ work: @escaping @Sendable () async -> Result<IppClient.Reply, IppClient.Failure>)
        async -> Result<IppClient.Reply, IppClient.Failure> {
        if cancelRequested { return .failure(.other(CancellationError())) }
        let task = Task { await work() }
        request = task
        let result = await task.value
        request = nil
        return result
    }

    /// [earlier]: the last job PrintJet sent, which Cancel must never take for this one.
    private func sendDirect(_ pdf: URL, title: String, options: PrintOptions, duplex: FlipEdge?,
                            printer: Printer, earlier: PrinterJob?, onPercent: @escaping (Int) -> Void) async -> Outcome {
        let found = await refresh(printer)
        if cancelRequested { return .cancelled(StopReport(kind: .nothingSent)) }
        guard let found else {
            let last = reports[printer.id]?.attempts.last
            return .unavailable(last.map { "\($0.detail) at \(Self.show($0.url))" } ?? "no IP address for the printer yet")
        }
        let endpoint = found.endpoint, info = found.info
        let formats = info.formats.isEmpty ? printer.formats : info.formats
        guard let format = DirectFormat.choose(formats) else {
            return .unavailable("it takes only \(formats.joined(separator: ", "))")
        }
        if info.acceptingJobs == false { return .unavailable("the printer isn't accepting jobs") }

        // Validate-Job: settings the printer refuses are dropped (it uses its own defaults).
        var settings = IppJobSettings(options: options, duplex: duplex, info: info)
        let validate = IppRequest.job(.validateJob, endpoint: endpoint, format: format, title: title,
                                      settings: settings, version: found.version).encoded
        job?.line = "Checking the settings"
        let checked = await cuttable { await IppClient.post(validate, to: endpoint.httpURL, timeout: 10) }
        if cancelRequested { return .cancelled(StopReport(kind: .nothingSent)) }
        switch checked {
        case .failure(let f):
            return .unavailable("Validate-Job: \(f.message)")
        case .success(let reply):
            guard reply.http == 200, let ipp = reply.ipp else { return .unavailable("Validate-Job: HTTP \(reply.http)") }
            if ipp.status == IppStatus.attributesNotSupported {
                settings = IppJobSettings()
            } else if !ipp.ok && ipp.status != IppStatus.operationNotSupported {
                return .unavailable("Validate-Job: \(IppStatus.name(ipp.status))")
            }
        }

        // The request and the document go in one file, uploaded with a fixed length: Send-Document
        // (its job-id written in once Create-Job answers) where the printer has Create-Job, else
        // Print-Job.
        var twoStep = info.createsJobs
        let sendDocument = IppRequest.sendDocument(endpoint, jobID: 0, format: format, version: found.version)
        let printJob = IppRequest.job(.printJob, endpoint: endpoint, format: format, title: title,
                                      settings: settings, version: found.version).encoded
        var header = twoStep ? sendDocument.encoded : printJob
        let raster = format == .pdf ? nil : RasterChoice.choose(format: format, info: info, wantColor: options.color == .color)
        job?.format = format.label + (raster.map { ", \($0.dpi) dpi" + ($0.color ? "" : ", grey") } ?? "")
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("ipp-job-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: file) }
        do {
            job?.line = "Preparing pages"
            let paper = options.paper, first = header
            let task = Task.detached(priority: .userInitiated) {
                if let raster {
                    try RasterRenderer.write(pdf: pdf, header: first, to: file, format: format, choice: raster,
                                             paper: paper, duplex: duplex) { page, of in
                        Task { @MainActor in IppCenter.shared.preparing(page, of) }
                    }
                } else {
                    // The PDF is streamed from its file after the request, not loaded whole.
                    try Self.writeJob(header: first, pdf: pdf, to: file)
                }
            }
            rendering = task
            defer { rendering = nil }
            try await task.value
        } catch {
            if cancelRequested { return .cancelled(StopReport(kind: .nothingSent)) }
            return .unavailable("couldn't prepare the job: \(error.localizedDescription)")
        }
        if cancelRequested { return .cancelled(StopReport(kind: .nothingSent)) }

        let name = IppRequest.jobName(title)
        var version = found.version
        // At most twice: Create-Job + Send-Document, then Print-Job if the printer turned that down.
        while true {
            var jobID: Int?
            if twoStep, let offset = sendDocument.jobIDValueOffset {
                job?.line = "Starting the job"
                let create = IppRequest.createJob(endpoint, title: title, settings: settings, version: version).encoded
                // Not cut short: its job-id is what Cancel needs.
                switch await IppClient.post(create, to: endpoint.httpURL, timeout: 10) {
                case .failure(let f):
                    if cancelRequested { return .cancelled(StopReport(kind: .nothingSent)) }
                    return .unavailable("Create-Job: \(f.message)")
                case .success(let reply):
                    if reply.http == 200, let ipp = reply.ipp, ipp.ok, let id = ipp.int("job-id") {
                        jobID = id
                    } else {
                        NSLog("PrintJet: Create-Job refused (%@), using Print-Job",
                              reply.ipp.map { IppStatus.name($0.status) } ?? "HTTP \(reply.http)")
                    }
                }
                if let jobID {
                    let ref = PrinterJob(endpoint: endpoint, version: version, id: jobID, name: name, twoSided: duplex != nil)
                    atPrinter = ref
                    // Nothing sent yet, but the printer holds an empty job: cancel that.
                    if cancelRequested { return .cancelled(await stopAtPrinter(ref, percent: 0)) }
                    do {
                        try await Task.detached { try Self.patch(file, at: offset, with: IppRequest.jobIDBytes(jobID)) }.value
                    } catch {
                        await Self.quietCancel(ref, jobID)
                        atPrinter = nil
                        return .unavailable("couldn't prepare the job: \(error.localizedDescription)")
                    }
                } else {
                    if cancelRequested { return .cancelled(StopReport(kind: .nothingSent)) }
                    twoStep = false
                    do {
                        try await Self.replaceHeader(in: file, old: header.count, with: printJob)
                        header = printJob
                    } catch {
                        return .unavailable("couldn't prepare the job: \(error.localizedDescription)")
                    }
                    continue
                }
            } else {
                twoStep = false
                // A cut Print-Job is found with Get-Jobs by its name: the same document sent just
                // before, maybe still printing, has it too.
                let before = earlier?.endpoint == endpoint ? earlier?.id : nil
                atPrinter = PrinterJob(endpoint: endpoint, version: version, id: nil, name: name, twoSided: duplex != nil,
                                       after: before)
            }
            let operation = twoStep ? "Send-Document" : "Print-Job"

            job?.line = "Sending"
            job?.percent = 0
            self.onPercent = onPercent
            sentStep = -1
            let progress: @Sendable (Int) -> Void = { percent in
                Task { @MainActor in IppCenter.shared.sent(percent) }
            }
            let url = endpoint.httpURL
            var result = await cuttable { await IppClient.post(file: file, to: url, progress: progress) }
            if !twoStep, !cancelRequested, case let .success(reply) = result,
               reply.ipp?.status == IppStatus.versionNotSupported, version == 0x0101 {
                // Only the version differs: the first two bytes are rewritten and the job sent again.
                do {
                    try await Task.detached { try Self.patch(file, at: 0, with: [0x02, 0x00]) }.value
                    version = 0x0200
                    atPrinter?.version = version
                    job?.percent = 0
                    result = await cuttable { await IppClient.post(file: file, to: url, progress: progress) }
                } catch {}
            }
            self.onPercent = nil
            let percent = percentAtCancel ?? job?.percent
            job?.percent = nil

            if cancelRequested {
                var sent = percent
                if case let .success(reply) = result, let ipp = reply.ipp, ipp.ok {
                    // Cancel came as the upload ended: the printer has all of it, and a Print-Job
                    // it took names its job here.
                    sent = 100
                    if atPrinter?.id == nil, let id = ipp.int("job-id") { atPrinter?.id = id }
                }
                return .cancelled(await stopAtPrinter(atPrinter, percent: sent))
            }
            switch result {
            case .failure(let f):
                if f.mayHaveArrived {
                    job?.line = "No reply"
                    return .uncertain("The whole job reached \(printer.displayName), but it didn't reply (\(f.message)). Check the printer before sending it again.")
                }
                // A job the printer created but only got part of: cancelled before AirPrint tries.
                if let jobID, let ref = atPrinter { await Self.quietCancel(ref, jobID) }
                atPrinter = nil
                return .unavailable("\(operation): \(f.message)")
            case .success(let reply):
                guard reply.http == 200 else {
                    if let jobID, let ref = atPrinter { await Self.quietCancel(ref, jobID) }
                    atPrinter = nil
                    return .unavailable("\(operation): HTTP \(reply.http)")
                }
                guard let ipp = reply.ipp else {
                    job?.line = "Unreadable reply"
                    return .uncertain("\(printer.displayName) took the job but its reply couldn't be read. Check the printer before sending it again.")
                }
                guard ipp.ok else {
                    if twoStep, let jobID, let ref = atPrinter {
                        // Turned down after Create-Job: the same job once more with Print-Job,
                        // the way PrintJet sent before, before AirPrint.
                        NSLog("PrintJet: Send-Document refused (%@), using Print-Job", IppStatus.name(ipp.status))
                        await Self.quietCancel(ref, jobID)
                        atPrinter = nil
                        if cancelRequested { return .cancelled(StopReport(kind: .nothingSent)) }
                        twoStep = false
                        do {
                            try await Self.replaceHeader(in: file, old: header.count, with: printJob)
                            header = printJob
                        } catch {
                            return .unavailable("couldn't prepare the job: \(error.localizedDescription)")
                        }
                        continue
                    }
                    atPrinter = nil
                    return .unavailable("\(operation): \(IppStatus.name(ipp.status)) (\(String(format: "0x%04X", ipp.status)))")
                }
                let id = jobID ?? ipp.int("job-id")
                job?.line = "Accepted" + (id.map { " as job \($0)" } ?? "")
                if let id {
                    atPrinter?.id = id
                    watch(id, at: endpoint, version: version)
                } else {
                    atPrinter = nil
                }
                return .sent("Sent to \(printer.displayName) over IPP. It should come out in a moment.")
            }
        }
    }

    private func preparing(_ page: Int, _ of: Int) {
        guard sending, !cancelRequested else { return }
        job?.line = "Preparing page \(page) of \(of)"
    }

    private func sent(_ percent: Int) {
        guard job?.percent != nil else { return }
        job?.percent = percent
        // The Live Activity in 10% steps: iOS limits how often it may change.
        if percent / 10 != sentStep {
            sentStep = percent / 10
            onPercent?(percent)
        }
    }

    /// Follows the job at the printer (Get-Job-Attributes) for a few minutes, while the app runs.
    private func watch(_ jobID: Int, at endpoint: IppEndpoint, version: UInt16) {
        watcher?.cancel()
        watcher = Task { @MainActor [weak self] in
            for _ in 0..<60 {
                try? await Task.sleep(for: .seconds(3))
                guard !Task.isCancelled else { return }
                let request = IppRequest.jobAttributes(endpoint, jobID: jobID, version: version).encoded
                guard case let .success(reply) = await IppClient.post(request, to: endpoint.httpURL),
                      let ipp = reply.ipp, ipp.ok, let state = ipp.int("job-state") else { continue }
                guard !Task.isCancelled, let self, self.job?.path == .ipp else { return }
                self.job?.printerState = IppJobState.label(state)
                if self.atPrinter?.id == jobID {
                    self.atPrinterState = state
                    if IppJobState.isFinal(state) { self.atPrinter = nil }
                }
                if IppJobState.isFinal(state) { return }
            }
        }
    }

    static func show(_ url: URL) -> String {
        "\(url.host ?? url.absoluteString)\(url.port.map { ":\($0)" } ?? "")"
    }

    // MARK: - Cancelling at the printer

    /// A direct job the printer may still be printing (the job screen offers Cancel print).
    var canCancelAtPrinter: Bool {
        guard !sending, atPrinter?.id != nil else { return false }
        return !(atPrinterState.map(IppJobState.isFinal) ?? false)
    }

    /**
     Cancel print once the job is with the printer: side 1 while the stack waits to be turned
     over, a job still printing after it was sent, or one left by a run iOS closed. Asks the
     printer to cancel it. Nil when PrintJet has no direct job there to stop.
     */
    func cancelAtPrinter() async -> StopReport? {
        guard !sending else { return nil }
        if let state = atPrinterState, IppJobState.isFinal(state) {
            // The watcher heard the job end: printed (9), or cancelled or aborted at the printer.
            atPrinter = nil
            return StopReport(kind: state == 9 ? .alreadyFinished : .stopped, jobState: state)
        }
        guard let ref = atPrinter else { return nil }
        watcher?.cancel()
        // The job was sent whole: its line ("Accepted as job 12") stays, with the printer's word.
        let line = job?.line
        let report = await stopAtPrinter(ref, percent: nil)
        if job?.path == .ipp {
            if let line { job?.line = line }
            if let state = report.jobState { job?.printerState = IppJobState.label(state) }
        }
        return report
    }

    /// Asks the printer to cancel [ref]'s job. Without a job-id (a Print-Job whose upload was
    /// cut), Get-Jobs finds PrintJet's newest unfinished job of that name first.
    private func stopAtPrinter(_ ref: PrinterJob?, percent: Int?) async -> StopReport {
        guard let ref else { return StopReport(kind: .nothingSent) }
        job?.line = "Cancelling"
        var id = ref.id
        if id == nil {
            // A moment for the printer to notice the upload stopped.
            try? await Task.sleep(for: .milliseconds(600))
            id = await Self.findJob(ref)
        }
        var report: StopReport
        if let id {
            report = await Self.cancelJob(ref, id, percentSent: percent)
        } else if percent == 0 {
            report = StopReport(kind: .nothingSent)
        } else {
            report = StopReport(kind: .stoppedSending)
        }
        report.percentSent = percent
        atPrinter = nil
        atPrinterState = report.jobState
        return report
    }

    /// Cancel-Job, then Get-Job-Attributes for how far it got (StopReport.afterCancel says what
    /// that means). Sent from a detached task, so a cancelled caller can't cut the request itself.
    /// [percentSent]: how much of a cut upload went out; nil once the printer had all of it.
    nonisolated private static func cancelJob(_ ref: PrinterJob, _ id: Int, percentSent: Int?) async -> StopReport {
        let request = IppRequest.cancelJob(ref.endpoint, jobID: id, version: ref.version).encoded
        let result = await Task.detached { await IppClient.post(request, to: ref.endpoint.httpURL, timeout: 8) }.value
        let reply: StopReport.CancelReply
        switch result {
        case .failure: reply = .noAnswer
        case .success(let r):
            if r.http != 200 {
                reply = .http(r.http)
            } else if let ipp = r.ipp {
                reply = .ipp(ipp.status)
            } else {
                reply = .noAnswer
            }
        }
        guard case .ipp = reply else { return StopReport.afterCancel(reply, state: nil, sheets: nil, percentSent: percentSent) }
        let after = await progress(ref, id)
        return StopReport.afterCancel(reply, state: after.state, sheets: after.sheets, percentSent: percentSent)
    }

    /// Cancels a job PrintJet gave up on, without reporting.
    nonisolated private static func quietCancel(_ ref: PrinterJob, _ id: Int) async {
        let request = IppRequest.cancelJob(ref.endpoint, jobID: id, version: ref.version).encoded
        _ = await Task.detached { await IppClient.post(request, to: ref.endpoint.httpURL, timeout: 5) }.value
    }

    /// The job's state and the sheets it has printed, if the printer says.
    nonisolated private static func progress(_ ref: PrinterJob, _ id: Int) async -> (state: Int?, sheets: Int?) {
        let request = IppRequest.jobAttributes(ref.endpoint, jobID: id, version: ref.version).encoded
        let result = await Task.detached { await IppClient.post(request, to: ref.endpoint.httpURL, timeout: 4) }.value
        guard case let .success(reply) = result, let ipp = reply.ipp, ipp.ok else { return (nil, nil) }
        let sheets = ipp.int("job-media-sheets-completed") ?? (ref.twoSided ? nil : ipp.int("job-impressions-completed"))
        return (ipp.int("job-state"), sheets)
    }

    /// Get-Jobs: PrintJet's newest unfinished job named as [ref]'s, newer than the job sent before it.
    nonisolated private static func findJob(_ ref: PrinterJob) async -> Int? {
        let request = IppRequest.getJobs(ref.endpoint, version: ref.version).encoded
        let result = await Task.detached { await IppClient.post(request, to: ref.endpoint.httpURL, timeout: 6) }.value
        guard case let .success(reply) = result, let ipp = reply.ipp, ipp.ok else { return nil }
        return ipp.newestJob(named: ref.name, after: ref.after)
    }

    // MARK: - The job file

    /// The request [header] then the PDF, copied a megabyte at a time. Blocking; stops when the
    /// task running it is cancelled.
    nonisolated private static func writeJob(header: Data, pdf: URL, to file: URL) throws {
        guard FileManager.default.createFile(atPath: file.path, contents: header) else {
            throw RasterRenderer.Failure(errorDescription: "there wasn't room to keep the job")
        }
        let out = try FileHandle(forWritingTo: file)
        defer { try? out.close() }
        try out.seekToEnd()
        let input = try FileHandle(forReadingFrom: pdf)
        defer { try? input.close() }
        while let chunk = try input.read(upToCount: 1 << 20), !chunk.isEmpty {
            try Task.checkCancellation()
            try out.write(contentsOf: chunk)
        }
    }

    /// Writes [bytes] over the file at [offset] (the job-id, or the IPP version).
    nonisolated private static func patch(_ file: URL, at offset: Int, with bytes: [UInt8]) throws {
        let handle = try FileHandle(forUpdating: file)
        defer { try? handle.close() }
        try handle.seek(toOffset: UInt64(offset))
        try handle.write(contentsOf: Data(bytes))
    }

    /// The job file with its first [old] bytes (the request) replaced by [header], off the main thread.
    nonisolated private static func replaceHeader(in file: URL, old: Int, with header: Data) async throws {
        try await Task.detached(priority: .userInitiated) {
            let next = file.appendingPathExtension("next")
            guard FileManager.default.createFile(atPath: next.path, contents: header) else {
                throw RasterRenderer.Failure(errorDescription: "there wasn't room to keep the job")
            }
            do {
                let out = try FileHandle(forWritingTo: next)
                defer { try? out.close() }
                try out.seekToEnd()
                let input = try FileHandle(forReadingFrom: file)
                defer { try? input.close() }
                try input.seek(toOffset: UInt64(old))
                while let chunk = try input.read(upToCount: 1 << 20), !chunk.isEmpty {
                    try out.write(contentsOf: chunk)
                }
            } catch {
                try? FileManager.default.removeItem(at: next)
                throw error
            }
            _ = try FileManager.default.replaceItemAt(file, withItemAt: next)
        }.value
    }

    // MARK: - Screenshot mode

    func installDemo(printerID: String) {
        let url = URL(string: "http://192.168.1.58:631/ipp/print")!
        var info = IppPrinterInfo(IppResponse(version: 0x0200, status: 0, requestID: 1, attributes: [:]))
        info.state = 3
        info.reasons = ["marker-supply-low-warning"]
        info.formats = ["image/urf", "image/pwg-raster", "image/jpeg"]
        info.markers = [
            PrinterMarker(name: "Black ink", level: 72, colors: ["#000000"], type: "ink"),
            PrinterMarker(name: "Cyan ink", level: 45, colors: ["#00FFFF"], type: "ink"),
            PrinterMarker(name: "Magenta ink", level: 8, colors: ["#FF00FF"], type: "ink", lowLevel: 10),
            PrinterMarker(name: "Yellow ink", level: 63, colors: ["#FFFF00"], type: "ink"),
        ]
        reports[printerID] = Report(date: Date(), info: info, endpoint: IppEndpoint(host: "192.168.1.58", port: 631, path: "ipp/print"),
                                    attempts: [IppAttempt(url: url, ok: true, detail: IppClient.summary(info))])
    }

    func installDemoJob() {
        job = DirectJobStatus(path: .ipp, format: "PWG raster, 300 dpi", line: "Sending", percent: 62)
    }

    /// Screenshot mode: a direct job the printer cancelled.
    func installDemoCancelled() {
        job = DirectJobStatus(path: .ipp, format: "PWG raster, 300 dpi", line: "Stopped at 38%",
                              printerState: IppJobState.label(7))
    }
}


// MARK: - Drawing raster pages

/// Draws the job's PDF pages into PWG or Apple raster, one page in memory at a time.
enum RasterRenderer {
    struct Failure: LocalizedError {
        var errorDescription: String?
    }

    /// Writes [header] then the raster to [file]. Blocking: run it off the main thread.
    static func write(pdf: URL, header: Data, to file: URL, format: DirectFormat, choice: RasterChoice,
                      paper: Paper, duplex: FlipEdge?, onPage: (Int, Int) -> Void) throws {
        guard let doc = CGPDFDocument(pdf as CFURL), doc.numberOfPages > 0 else {
            throw Failure(errorDescription: "the pages couldn't be read")
        }
        // Whole points and pixels, as on Android (300 dpi A4: 2479 × 3508).
        let widthPt = Int(paper.size.width.rounded()), heightPt = Int(paper.size.height.rounded())
        let w = widthPt * choice.dpi / 72, h = heightPt * choice.dpi / 72
        let color = choice.color
        let space = color ? CGColorSpace(name: CGColorSpace.sRGB) : CGColorSpace(name: CGColorSpace.genericGrayGamma2_2)
        let bytesPerRow = color ? w * 4 : w
        guard let space,
              let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: bytesPerRow, space: space,
                                  bitmapInfo: color ? CGImageAlphaInfo.noneSkipLast.rawValue : CGImageAlphaInfo.none.rawValue),
              let data = ctx.data else {
            throw Failure(errorDescription: "there wasn't enough memory for a \(w) × \(h) page")
        }
        let base = data.assumingMemoryBound(to: UInt8.self)
        ctx.interpolationQuality = .high

        func draw(_ number: Int) {
            autoreleasepool {
                ctx.saveGState()
                ctx.setFillColor(UIColor.white.cgColor)
                ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
                if let page = doc.page(at: number) {
                    let box = page.getBoxRect(.mediaBox)
                    ctx.scaleBy(x: CGFloat(w) / box.width, y: CGFloat(h) / box.height)
                    ctx.translateBy(x: -box.minX, y: -box.minY)
                    ctx.drawPDFPage(page)
                }
                ctx.restoreGState()
            }
        }

        guard FileManager.default.createFile(atPath: file.path, contents: header) else {
            throw Failure(errorDescription: "there wasn't room to keep the job")
        }
        let handle = try FileHandle(forWritingTo: file)
        defer { try? handle.close() }
        try handle.seekToEnd()
        // Cancel print stops the drawing at the next block written.
        let sink = RasterSink {
            try Task.checkCancellation()
            try handle.write(contentsOf: Data($0))
        }

        let count = doc.numberOfPages
        let pages = (1...count).map { number in
            RasterPage(width: w, height: h, dpi: choice.dpi, color: color) { y, into in
                // The encoder asks for row 0 first on every page.
                if y == 0 { draw(number) }
                let row = base + y * bytesPerRow
                if color {
                    for x in 0..<w {
                        into[x * 3] = row[x * 4]
                        into[x * 3 + 1] = row[x * 4 + 1]
                        into[x * 3 + 2] = row[x * 4 + 2]
                    }
                } else {
                    memcpy(into.baseAddress!, row, w)
                }
            }
        }
        let sheet = RasterSheet(widthPoints: widthPt, heightPoints: heightPt, mediaKeyword: paper.pwgKeyword,
                                duplex: duplex != nil, tumble: duplex == .short)
        if format == .pwg {
            try Raster.writePwg(sink, sheet: sheet, pages: pages) { onPage($0 + 1, count) }
        } else {
            try Raster.writeUrf(sink, sheet: sheet, pages: pages) { onPage($0 + 1, count) }
        }
    }
}
