import Foundation
import ActivityKit
import AppIntents

/*
 The print job on the Lock Screen and in the Dynamic Island. This file and PrintActivityViews.swift
 are compiled into the app and into the PrintJetLiveActivity widget extension (Widgets/), which
 draws them. The buttons are LiveActivityIntents: iOS runs them in the app's process, launching
 it in the background if it was closed, so "Print side 2" works without opening PrintJet.
 */

/// What the Live Activity shows for one print job.
struct PrintActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        enum Stage: String, Codable, Hashable {
            case preparing, sending, turnOver, done, failed, cancelled
        }
        var stage: Stage
        /// Two-sided by hand: which side is printing (1 or 2) of how many (1 or 2). When the job
        /// is over: the last side sent.
        var side: Int = 1
        var sides: Int = 1
        /// Sheets of paper in the job (for "When all 3 sheets are out").
        var sheets: Int = 1
        /// The result, or what went wrong.
        var message: String = ""
        /// Direct IPP: how much of the job has gone to the printer, 0-100.
        var percent: Int? = nil
        /// Side 2 of a private document: its button opens PrintJet, which asks for the PIN.
        var asksPin: Bool? = nil
    }

    /// Opens PrintJet for that.
    static let sideTwo = URL(string: "printjet://side2")!

    /// The document's name.
    var title: String
    var printer: String
    /// The app's accent colour (AccentChoice), read when the job starts: the extension can't
    /// read the app's settings.
    var accent: String? = AccentChoice.current.rawValue
}

extension PrintActivityAttributes.ContentState {
    /// One line for the Lock Screen and the expanded Dynamic Island.
    var headline: String {
        switch stage {
        case .preparing: return "Preparing the pages"
        case .sending:
            let text = sides > 1 ? "Printing side \(side) of 2" : "Sending to the printer"
            return percent.map { "\(text) · \($0)%" } ?? text
        case .turnOver: return sheets == 1 ? "Turn the sheet over" : "Turn the stack over"
        case .done: return "Printed"
        case .failed: return "Didn't print"
        case .cancelled: return "Cancelled"
        }
    }

    /// The job can still be stopped from the Lock Screen and the Dynamic Island.
    var canCancel: Bool { stage == .preparing || stage == .sending }

    var detail: String {
        switch stage {
        case .preparing, .sending: return "You can leave PrintJet. This keeps going."
        case .turnOver:
            if sheets == 1 { return "When the sheet is out, put it back in the tray turned over, then tap Print side 2." }
            let which = sheets == 2 ? "both" : "all \(sheets)"
            return "When \(which) sheets are out, put the stack back in the tray, then tap Print side 2."
        case .done, .failed, .cancelled: return message
        }
    }

    /// [detail], or a hint to look in the app when iOS stopped PrintJet before the job was sent
    /// (the activity's stale date passed without an update).
    func detail(stale: Bool) -> String {
        if stale && (stage == .preparing || stage == .sending) {
            return "Open PrintJet to check on the job."
        }
        return detail
    }

    /// A word or two for the compact Dynamic Island.
    var shortStatus: String {
        switch stage {
        case .preparing: return "Preparing"
        case .sending: return percent.map { "\($0)%" } ?? (sides > 1 ? "Side \(side)" : "Sending")
        case .turnOver: return "Turn over"
        case .done: return "Printed"
        case .failed: return "Failed"
        case .cancelled: return "Cancelled"
        }
    }

    var symbol: String {
        switch stage {
        case .preparing: return "doc.badge.gearshape"
        case .sending: return "printer.fill"
        case .turnOver: return "arrow.triangle.2.circlepath"
        case .done: return "checkmark.circle.fill"
        case .failed: return "exclamationmark.triangle.fill"
        case .cancelled: return "xmark.circle.fill"
        }
    }
}

/// "Print side 2" on the Live Activity: the backs of a two-sided-by-hand job.
struct PrintSideTwoIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Print side 2"
    static var description = IntentDescription("Prints the backs once the stack is turned over.")

    @MainActor
    func perform() async throws -> some IntentResult {
        #if !WIDGET_EXTENSION
        await AppState.shared.printBacks()
        #endif
        return .result()
    }
}

/// "Skip" on the Live Activity: keep side 1 only.
struct SkipSideTwoIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Skip side 2"
    static var description = IntentDescription("Ends the job with side 1 printed.")

    @MainActor
    func perform() async throws -> some IntentResult {
        #if !WIDGET_EXTENSION
        AppState.shared.cancelBacks()
        #endif
        return .result()
    }
}

/// "Cancel" on the Live Activity while a job is prepared or sent: the same Cancel print as the
/// job screen's, run in the app's process (stops the upload, IPP Cancel-Job at the printer). The
/// activity then ends showing "Cancelled".
struct CancelPrintIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Cancel print"
    static var description = IntentDescription("Stops the print job and asks the printer to cancel it.")

    @MainActor
    func perform() async throws -> some IntentResult {
        #if !WIDGET_EXTENSION
        await AppState.shared.cancelJob()
        #endif
        return .result()
    }
}
