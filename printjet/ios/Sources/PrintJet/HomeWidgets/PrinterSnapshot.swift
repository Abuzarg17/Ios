import Foundation

/*
 What the Home Screen and Lock Screen widgets show about the printer. Compiled into the app (for
 the screenshot gallery) and into the widget extension, which fills it in by asking the printer
 itself over IPP (Widgets/PrinterProbe.swift): with a free Apple ID there is no App Group, so the
 extension can't read the app's settings or job history.
 */
struct PrinterSnapshot: Codable, Hashable {

    enum Status: String, Codable, Hashable {
        /// Answered and idle.
        case ready
        /// Answered and printing (IPP printer-state 4).
        case printing
        /// Answered but stopped: out of paper, jammed, door open… ([message] says what).
        case stopped
        /// Found before but didn't answer this time (asleep, off, other Wi-Fi).
        case offline
        /// No printer on this Wi-Fi.
        case none
        /// iOS refused the local network: PrintJet hasn't been allowed yet.
        case noAccess
    }

    struct Ink: Codable, Hashable {
        var name: String
        /// 0…100, or RFC 3805's -3 (some left) or -1/-2 (unknown), drawn without an amount.
        var level: Int
        /// "#RRGGBB" from marker-colors, if the printer gave one.
        var color: String?
        var isLow: Bool
        /// True for a laser's toner, so VoiceOver says "toner"; nil (ink) in older snapshots.
        var toner: Bool? = nil
    }

    struct Job: Codable, Hashable {
        var name: String
        /// True for a job that is printing or waiting; false for a finished one.
        var active: Bool
        /// Finished jobs: printed (true) or cancelled / aborted (false).
        var ok: Bool
        var finished: Date?
    }

    var printer: String
    var status: Status
    /// The printer's own words for a stop or warning ("Out of paper").
    var message: String?
    var inks: [Ink] = []
    /// The printing or waiting job, else the last finished one.
    var job: Job?
    var updated: Date

    /// The ink that is lowest, for the Lock Screen gauge.
    var lowestInk: Ink? { inks.filter { $0.level >= 0 }.min { $0.level < $1.level } }

    // MARK: - Words

    var statusLabel: String {
        switch status {
        case .ready: return "Ready"
        case .printing: return "Printing"
        case .stopped: return message ?? "Needs attention"
        case .offline: return "Not answering"
        case .none: return "No printer found"
        case .noAccess: return "Open PrintJet"
        }
    }

    /// One short line under the status: the job, a low ink or how to fix a problem.
    var detail: String? {
        switch status {
        case .none: return "Same Wi-Fi as this iPhone"
        case .noAccess: return "Allow Local Network to see the printer here"
        case .offline:
            // A cached answer from earlier, or none: then only a hint.
            return Date().timeIntervalSince(updated) > 120
                ? "Last seen \(updated.formatted(date: .omitted, time: .shortened))"
                : "Is it on, on this Wi-Fi?"
        default:
            if let job, job.active { return job.name }
            if let low = inks.filter(\.isLow).min(by: { $0.level < $1.level }) { return "\(low.name) ink low" }
            if let job { return job.name }
            return nil
        }
    }

    var symbol: String {
        switch status {
        case .ready: return "printer"
        case .printing: return "printer.fill"
        case .stopped: return "exclamationmark.triangle.fill"
        case .offline: return "printer"
        case .none: return "magnifyingglass"
        case .noAccess: return "wifi.exclamationmark"
        }
    }
}

extension PrinterSnapshot {
    /// The widget gallery and Xcode previews: the demo printer, with the ink its Ink section
    /// shows in screenshot mode (IppCenter.installDemo).
    static let sample = PrinterSnapshot(
        printer: "HP Smart Tank 580-590 series", status: .ready,
        inks: [
            Ink(name: "Black", level: 72, color: "#000000", isLow: false),
            Ink(name: "Cyan", level: 45, color: "#00FFFF", isLow: false),
            Ink(name: "Magenta", level: 8, color: "#FF00FF", isLow: true),
            Ink(name: "Yellow", level: 63, color: "#FFFF00", isLow: false),
        ],
        job: Job(name: "Boarding pass", active: false, ok: true, finished: Date().addingTimeInterval(-600)),
        updated: Date())

    static let samplePrinting: PrinterSnapshot = {
        var s = sample
        s.status = .printing
        s.job = Job(name: "Quarterly report", active: true, ok: true, finished: nil)
        return s
    }()

    static let sampleStopped: PrinterSnapshot = {
        var s = sample
        s.status = .stopped
        s.message = "Out of paper"
        s.job = Job(name: "3 photos", active: true, ok: true, finished: nil)
        // An ink the printer can't measure (-3, "some left"), as some report it.
        if let last = s.inks.indices.last { s.inks[last].level = -3; s.inks[last].isLow = false }
        return s
    }()

    static let sampleNone = PrinterSnapshot(printer: "PrintJet", status: .none, updated: Date())
}
