import Foundation

/// What Cancel print managed to stop, for the "Print cancelled" screen and the Live Activity.
struct StopReport: Equatable {
    enum Kind: Equatable {
        /// Stopped before anything went to the printer.
        case nothingSent
        /// The printer cancelled its job (Cancel-Job accepted).
        case stopped
        /// The printer had already finished the job.
        case alreadyFinished
        /// The printer says the job can't be cancelled now.
        case notPossible
        /// The printer turned the request down, with its reason.
        case refused(String)
        /// The cancel request got no answer.
        case noAnswer
        /// The upload was cut before the printer named the job, and Get-Jobs didn't find it.
        case stoppedSending
        /// AirPrint has the job; iOS gives apps no way to cancel it.
        case airPrint
    }

    var kind: Kind
    /// Sheets the printer says it printed (job-media-sheets-completed).
    var sheetsDone: Int? = nil
    /// How much of the job had been sent.
    var percentSent: Int? = nil
    /// The job's state at the printer afterwards (7 cancelled, 9 printed).
    var jobState: Int? = nil

    /// Which part of the job was stopped.
    enum Part {
        /// A one-pass job.
        case whole
        /// Two-sided by hand, while side 1 was being prepared or sent.
        case sideOne
        /// Two-sided by hand, waiting for the stack to be turned over: side 1 is at the printer.
        case turnOver
        /// Two-sided by hand, while side 2 was being sent.
        case sideTwo
    }

    /// Whether the cancelled part had reached the printer (or AirPrint).
    var reachedPrinter: Bool { kind != .nothingSent }

    /// Cancel came too late: the printer had already printed all of what was being stopped, and
    /// nothing else was dropped (at side 1 or the turn-over, side 2 still is), so the job printed.
    func printedAnyway(_ part: Part) -> Bool {
        kind == .alreadyFinished && (part == .whole || part == .sideTwo)
    }

    /// What the cancelled job's screen says. [sheets]: sheets in the part that was stopped.
    func message(sheets: Int?, part: Part) -> String {
        switch part {
        case .whole:
            return printerLine(sheets: sheets)
        case .sideOne:
            return reachedPrinter ? printerLine(sheets: sheets) + " Side 2 won't print." : printerLine(sheets: sheets)
        case .turnOver:
            switch kind {
            case .alreadyFinished: return "Side 1 had already printed. Side 2 won't print."
            case .stopped:
                if let done = sheetsDone, let total = sheets, done > 0, done < total {
                    return "The printer stopped side 1 after \(done) of \(total) sheets. Side 2 won't print."
                }
                return "The printer cancelled side 1. Side 2 won't print."
            default: return printerLine(sheets: sheets) + " Side 2 won't print."
            }
        case .sideTwo:
            if !reachedPrinter { return "Side 1 printed. Side 2 was stopped before anything was sent." }
            if kind == .alreadyFinished { return "Both sides printed. The printer had already finished side 2." }
            return "Side 1 printed. " + printerLine(sheets: sheets)
        }
    }

    /// Side 2 was dropped at the turn-over, and PrintJet had no direct job for side 1 to cancel.
    static let sideTwoDropped = "Side 2 won't print. If side 1 is still coming out, press Cancel on the printer."

    /// What came back from Cancel-Job.
    enum CancelReply: Equatable {
        /// No reply, or one that couldn't be read.
        case noAnswer
        /// An HTTP status other than 200.
        case http(Int)
        /// The IPP status-code.
        case ipp(UInt16)
    }

    /**
     What Cancel-Job (RFC 8011 §4.3.3) did, from its [reply] and the job's [state] and [sheets]
     afterwards (Get-Job-Attributes; nil when the printer didn't say). [percentSent]: how much of
     the job had gone out when its upload was cut; nil once the printer had all of it.
     */
    static func afterCancel(_ reply: CancelReply, state: Int?, sheets: Int?, percentSent: Int?) -> StopReport {
        var report = cancelOutcome(reply, state: state, sheets: sheets, whole: (percentSent ?? 100) >= 100)
        // Cancelled before any of the pages went out (just after Create-Job).
        if percentSent == 0, report.kind == .stopped { report.kind = .nothingSent }
        return report
    }

    private static func cancelOutcome(_ reply: CancelReply, state: Int?, sheets: Int?, whole: Bool) -> StopReport {
        let status: UInt16
        switch reply {
        case .noAnswer: return StopReport(kind: .noAnswer)
        case .http(let code): return StopReport(kind: .refused("HTTP \(code)"))
        case .ipp(let code): status = code
        }
        let ended = state == 7 || state == 8
        if status <= 0x00FF {
            if state == 9 && whole { return StopReport(kind: .alreadyFinished, jobState: 9) }
            // Accepted. A printer that needs a moment to stop says processing until it has
            // (processing-to-stop-point): the job is on its way to cancelled, not "Printing".
            // "Printed" for a job whose upload was cut isn't shown.
            let shown: Int? = ended ? state : (state == 9 ? nil : 7)
            return StopReport(kind: .stopped, sheetsDone: sheets, jobState: shown)
        }
        guard status == IppStatus.notPossible || status == IppStatus.notFound else {
            return StopReport(kind: .refused(IppStatus.name(status)), jobState: state)
        }
        // Not possible: the job has ended, or is already stopping. Not found: the printer let go of it.
        if ended { return StopReport(kind: .stopped, sheetsDone: sheets, jobState: state) }
        if !whole && (state == nil || state == 9) {
            // The cut upload ended the job: the printer never had all of it, so it didn't finish it.
            return StopReport(kind: .stopped, sheetsDone: sheets)
        }
        if state == 9 || (state == nil && status == IppStatus.notFound) {
            return StopReport(kind: .alreadyFinished, jobState: state)
        }
        return StopReport(kind: .notPossible, jobState: state)
    }

    private func printerLine(sheets: Int?) -> String {
        switch kind {
        case .nothingSent:
            return "Nothing was sent to the printer."
        case .stopped:
            if let done = sheetsDone, let total = sheets, done > 0, done < total {
                return "Stopped after \(done) of \(total) sheets. A sheet already printing may still come out."
            }
            return "The printer cancelled the job. Pages already sent to it may still come out."
        case .alreadyFinished:
            return "The printer had already finished the job."
        case .notPossible:
            return "The printer says the job can't be cancelled now. If pages keep coming out, press Cancel on the printer."
        case .refused(let why):
            return "The printer didn't cancel the job (\(why)). To stop it, press Cancel on the printer."
        case .noAnswer:
            return "The printer didn't answer. If pages keep coming out, press Cancel on the printer."
        case .stoppedSending:
            let at = percentSent.map { " at \($0)%" } ?? ""
            return "Stopped sending\(at). If the printer prints part of it, press Cancel on the printer."
        case .airPrint:
            return Printing.cannotCancel
        }
    }
}
