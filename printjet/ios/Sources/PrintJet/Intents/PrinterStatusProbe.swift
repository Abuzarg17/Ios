import Foundation
import UIKit

/*
 "Check my printer" (CheckPrinterIntent): the printer's state and ink levels, read with one IPP
 Get-Printer-Attributes request, the way the Android app reads them. It runs without opening
 PrintJet, so it has no Bonjour scan to lean on: it asks the printer's IP addresses that PrintJet
 saw last time (IntentPrinterStore), then falls back to AirPrint's own contact check, which
 understands Bonjour names but tells only whether the printer answered.

 The IPP question is the direct-print client's (IPP/IppClient.swift): the same addresses,
 queue paths and IPP/2.0 retry as a job uses.
 */

/// One ink or toner supply, from marker-names, marker-levels and marker-colors.
struct InkLevel: Hashable, Identifiable {
    var name: String
    /// 0-100, or nil when the printer doesn't know (IPP sends -1, -2 or -3).
    var level: Int?
    /// "#RRGGBB" values: one for most supplies, three for a tri-colour cartridge.
    var colors: [String]
    /// The printer's own "low" mark, when it sends marker-low-levels.
    var lowMark: Int?
    /// -3: the printer knows some is left, but not how much.
    var someLeft = false
    /// Ink or toner, from marker-types: what Siri calls it.
    var kind = InkSupply.Kind.ink

    var id: String { name + colors.joined() }

    var isLow: Bool {
        guard let level else { return false }
        return level <= (lowMark ?? 10)
    }

    /// "Black", "Cyan", "Tri-colour": the printer's name made readable (InkSupply, shared with
    /// the details screen and the widget).
    var label: String { InkSupply.friendlyName(name) }

    var supplyLevel: InkSupply.Level { InkSupply.Level(percent: level, someLeft: someLeft) }

    /// marker-colors, or a colour from the name when the printer sent none.
    var displayColors: [String] {
        if !colors.isEmpty { return colors }
        return InkSupply.fallbackColor(name: name).map { [$0] } ?? []
    }
}

struct PrinterStatus: Hashable {
    enum State: Hashable {
        case idle, printing, stopped
        /// It answered AirPrint's check, but didn't say more.
        case answering
        case unreachable
    }

    var state: State
    /// printer-state-reasons, without "none".
    var reasons: [String] = []
    var inks: [InkLevel] = []
    /// For an ink-tank printer without levels to show: its tanks usually can't be measured.
    var inkNote: String?

    var isReachable: Bool { state != .unreachable }

    var headline: String {
        switch state {
        case .idle, .answering: return problems.isEmpty ? "Ready" : "Needs attention"
        case .printing: return "Printing"
        case .stopped: return "Stopped"
        case .unreachable: return "Not responding"
        }
    }

    /// printer-state-reasons a person can act on, in plain words.
    var problems: [String] {
        var out: [String] = []
        for reason in reasons {
            let key = reason.replacingOccurrences(of: "-error", with: "")
                .replacingOccurrences(of: "-warning", with: "")
            guard !reason.hasSuffix("-report") else { continue }
            let text: String?
            switch key {
            case "media-empty", "media-needed", "input-tray-missing": text = "Out of paper"
            case "media-jam": text = "Paper jam"
            case "door-open", "cover-open", "interlock-open": text = "A cover is open"
            case "marker-supply-empty", "toner-empty": text = "Out of ink"
            case "marker-supply-low", "toner-low": text = "Ink is low"
            case "offline", "shutdown": text = "Offline"
            case "paused", "moving-to-paused": text = "Paused"
            default: text = nil
            }
            if let text, !out.contains(text) { out.append(text) }
        }
        return out
    }
}

enum PrinterStatusProbe {

    /// Asks [printer] for its state and ink levels: IPP first, then AirPrint's check. Gives up
    /// within about 20 seconds, inside the time iOS allows an intent.
    static func check(_ printer: Printer) async -> PrinterStatus {
        // The address that answered last time first (PrinterAddresses.swift).
        let urls = PrinterAddresses.order(printer.allURLs, first: PrinterAddresses.remembered(printer.id))
        let endpoints = Array(IppEndpoint.candidates(urls).prefix(3))
        if !endpoints.isEmpty, let found = await IppClient.find(endpoints, timeout: 4).0 {
            // Another printer can have this one's address: home and office networks often use the
            // same ones. Then only this printer's own Bonjour names can still reach it.
            if let wanted = printer.uuid, let got = found.info.uuid, wanted != got {
                for url in urls.filter({ $0.host?.contains("._ipp") == true }).prefix(2) where await contact(url, timeout: 5) {
                    return PrinterStatus(state: .answering)
                }
                return PrinterStatus(state: .unreachable)
            }
            return status(from: found.info, printer: printer)
        }
        for url in urls.prefix(2) {
            if await contact(url, timeout: 5) { return PrinterStatus(state: .answering) }
        }
        return PrinterStatus(state: .unreachable)
    }

    /// The intent's summary of what Get-Printer-Attributes said.
    static func status(from answer: IppPrinterInfo, printer: Printer? = nil) -> PrinterStatus {
        var info = answer
        info.dropFalseFull(names: [printer?.name, printer?.model])
        let state: PrinterStatus.State
        switch info.state {
        case 4?: state = .printing
        case 5?: state = .stopped
        default: state = .idle
        }
        // Waste-ink boxes and other supplies that aren't ink or toner are left out.
        let inks = info.markers.filter { InkSupply.isInk(type: $0.type) }
            .map { InkLevel(name: $0.name, level: $0.level, colors: $0.colors, lowMark: $0.lowLevel.flatMap { $0 > 0 ? $0 : nil },
                            someLeft: $0.someLeft, kind: InkSupply.Kind(type: $0.type)) }
        let note = InkSupply.inkTankNote(printer: [printer?.name, printer?.model, info.model, info.name],
                                         supplies: info.markers.map { (InkSupply.Level(percent: $0.level, someLeft: $0.someLeft), $0.type) })
        return PrinterStatus(state: state, reasons: info.reasons, inks: inks, inkNote: note)
    }

    /// AirPrint's own "is it there" check, cut off after [timeout] seconds.
    @MainActor
    static func contact(_ url: URL, timeout: Double) async -> Bool {
        await withCheckedContinuation { done in
            var finished = false
            let finish: (Bool) -> Void = { ok in
                guard !finished else { return }
                finished = true
                done.resume(returning: ok)
            }
            let printer = UIPrinter(url: url)
            printer.contactPrinter { ok in
                // Holds the printer object until AirPrint answers.
                DispatchQueue.main.async { withExtendedLifetime(printer) { finish(ok) } }
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + timeout) { finish(false) }
        }
    }
}
