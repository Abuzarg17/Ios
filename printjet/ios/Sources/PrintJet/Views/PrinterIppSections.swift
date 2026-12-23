import SwiftUI

/// The printer details screen's IPP part: what the printer reports about itself, and its ink.
struct PrinterIppSections: View {
    @ObservedObject private var ipp = IppCenter.shared
    var printer: Printer

    /// The ink-tank note for these levels, when the printer is one that can't measure its tanks.
    static func inkTankNote(_ printer: Printer, _ info: IppPrinterInfo) -> String? {
        InkSupply.inkTankNote(printer: [printer.name, printer.model, info.model, info.name],
                              supplies: info.markers.map { ($0.supplyLevel, $0.type) })
    }

    var body: some View {
        let report = PrinterInkDemo.report(for: printer) ?? ipp.reports[printer.id]
        if let info = report?.info.map({ answer in
            var info = answer
            info.dropFalseFull(names: [printer.name, printer.model])
            return info
        }) {
            Section {
                if let s = info.stateLabel { LabeledContent("Printer says", value: s) }
                ForEach(info.reasonLabels, id: \.self) { reason in
                    Label(reason, systemImage: "exclamationmark.triangle")
                        .foregroundStyle(.orange)
                }
                if let message = info.stateMessage, !message.isEmpty, message != info.stateLabel {
                    Text(message).font(.footnote).foregroundStyle(.secondary)
                }
                if info.markers.isEmpty {
                    Text("The printer doesn't report its ink levels.").foregroundStyle(.secondary)
                } else {
                    // By position: a printer can list two supplies alike (two "Black" at 100%).
                    ForEach(Array(info.markers.enumerated()), id: \.offset) { InkRow(marker: $0.element) }
                    // Ink-tank printers report full tanks whatever is in them: no level, and why.
                    if let note = Self.inkTankNote(printer, info) {
                        Label {
                            Text(note).font(.footnote).foregroundStyle(.secondary)
                        } icon: {
                            Image(systemName: "info.circle").foregroundStyle(.secondary)
                        }
                    }
                }
            } header: {
                Text("Ink")
            } footer: {
                if let date = report?.date {
                    Text("As the printer reported it over IPP at \(date.formatted(date: .omitted, time: .shortened)). Levels are the printer's estimate.")
                }
            }
        }
    }
}

/// The plain-IPP addresses asked, shown with the AirPrint ones under "Addresses tried".
struct IppAttemptRows: View {
    @EnvironmentObject private var state: AppState
    @ObservedObject private var ipp = IppCenter.shared
    var printer: Printer

    var body: some View {
        let report = PrinterInkDemo.report(for: printer) ?? ipp.reports[printer.id]
        Group {
            ForEach(report?.attempts ?? [], id: \.self) { attempt in
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: attempt.ok ? "checkmark.circle.fill" : "xmark.circle.fill")
                        .foregroundStyle(attempt.ok ? Color.ok : Color.orange)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(attempt.url.absoluteString).font(.footnote.monospaced()).textSelection(.enabled)
                        Text("IPP: \(attempt.detail)").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            if let error = report?.lastError {
                Label {
                    Text("Last job: direct IPP didn't work (\(error)), so it went by AirPrint.")
                        .font(.caption).foregroundStyle(.secondary)
                } icon: {
                    Image(systemName: "info.circle").foregroundStyle(.secondary)
                }
            } else if report != nil, report?.attempts.isEmpty == true {
                Text("IPP: no IP address yet. It appears once the printer's address is found.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        // Asked when the screen opens and again after each Check again.
        .task(id: state.lastCheck[printer.id]?.first?.date) {
            guard !DemoMode.isOn else { return }
            await ipp.refresh(printer)
        }
    }
}

private struct InkRow: View {
    var marker: PrinterMarker

    var body: some View {
        let level = marker.supplyLevel
        let kind = InkSupply.Kind(type: marker.type)
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 8) {
                InkDot(colors: marker.displayColors)
                Text(InkSupply.friendlyName(marker.name)).lineLimit(1)
                Spacer(minLength: 8)
                if marker.isLow {
                    Text("Low").font(.caption.weight(.semibold)).foregroundStyle(.orange)
                }
                Text(level.text(kind)).font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
            }
            // A bar only for a real level: "Some ink left" and "Unknown" have no amount to draw.
            if let percent = level.percent {
                InkLevelBar(level: percent, colors: marker.displayColors).accessibilityHidden(true)
            }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .ignore)
        // "Black ink, 100 percent", "Black toner, some toner left", "Waste ink box, 40 percent".
        .accessibilityLabel("\(InkSupply.spokenName(marker.name, kind: kind)), \(level.spoken(kind))\(marker.isLow ? ", low" : "")")
    }
}

extension PrinterMarker {
    /// The level with RFC 3805's negative values told apart.
    var supplyLevel: InkSupply.Level { InkSupply.Level(percent: level, someLeft: someLeft) }

    /// marker-colors, or a colour from the name when the printer sent none.
    var displayColors: [String] {
        if !colors.isEmpty { return colors }
        return InkSupply.fallbackColor(name: name).map { [$0] } ?? []
    }
}

/// Screenshot mode (`-PJScreen printer-ink`): the HP as the owner's phone showed it, every tank
/// "full" with the printer's own lowercase names, so the ink-tank note and a black ink on the
/// dark card can be checked.
enum PrinterInkDemo {
    static func report(for printer: Printer) -> IppCenter.Report? {
        guard DemoMode.screen == "printer-ink", printer.id == "demo-hp" else { return nil }
        var info = IppPrinterInfo(IppResponse(version: 0x0200, status: 0, requestID: 1, attributes: [:]))
        info.state = 3
        info.model = "HP Smart Tank 580-590 series"
        info.formats = ["image/urf", "image/pwg-raster", "image/jpeg"]
        info.markers = [
            PrinterMarker(name: "cyan ink", level: 100, colors: ["#00FFFF"], type: "ink"),
            PrinterMarker(name: "magenta ink", level: 100, colors: ["#FF00FF"], type: "ink"),
            PrinterMarker(name: "yellow ink", level: 100, colors: ["#FFFF00"], type: "ink"),
            PrinterMarker(name: "black ink", level: 100, colors: ["#000000"], type: "ink"),
        ]
        let url = URL(string: "http://HP57D5B5.local:631/ipp/print")!
        return IppCenter.Report(date: Date(), info: info, endpoint: IppEndpoint(host: "HP57D5B5.local", port: 631, path: "ipp/print"),
                                attempts: [IppAttempt(url: url, ok: true, detail: IppClient.summary(info))])
    }
}
