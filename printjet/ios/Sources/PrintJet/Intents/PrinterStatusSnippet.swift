import SwiftUI

/// The card Siri and Shortcuts show for "Check my printer": the printer, its state and its ink.
struct PrinterStatusSnippet: View {
    /// Nil when no printer is known yet.
    var name: String?
    var status: PrinterStatus?

    private var tint: Color {
        guard let status else { return .secondary }
        switch status.state {
        case .unreachable: return .orange
        case .stopped: return .red
        default: return status.problems.isEmpty ? .ok : .orange
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                IconBadge(symbol: "printer", size: 40, tint: .brand)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name ?? "No printer yet").font(.headline).lineLimit(2)
                    if let status {
                        HStack(spacing: 5) {
                            Circle().fill(tint).frame(width: 7, height: 7)
                            Text(([status.headline] + status.problems.filter { $0 != status.headline })
                                .joined(separator: " · "))
                                .font(.subheadline.weight(.medium)).foregroundStyle(tint)
                        }
                    } else {
                        Text("Open PrintJet to find your printer").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 0)
            }
            if let inks = status?.inks, !inks.isEmpty {
                VStack(spacing: 8) {
                    ForEach(Array(inks.enumerated()), id: \.offset) { InkRow(ink: $0.element) }
                }
                if let note = status?.inkNote {
                    Text(note).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
            } else if status?.state == .answering {
                Text("This printer didn't report its ink levels.").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .padding(16)
        // Siri draws the card on its own, outside the app's views: give it the accent here.
        .themeAccent(.current)
    }
}

/// One supply: its name, a level bar in its own colour, and the percentage. Drawn like the
/// details screen's (Views/InkViews.swift): the printer's colour, a hairline on black or yellow.
private struct InkRow: View {
    var ink: InkLevel

    var body: some View {
        let level = ink.supplyLevel
        HStack(spacing: 10) {
            Text(ink.label).font(.footnote).frame(width: 64, alignment: .leading).lineLimit(1)
            if let percent = level.percent {
                InkLevelBar(level: percent, colors: ink.displayColors)
            } else {
                // -1, -2, -3: no amount to draw.
                Text(level.text(ink.kind)).font(.footnote).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            Text(level.percent.map { "\($0)%" } ?? "")
                .font(.footnote.monospacedDigit())
                .foregroundStyle(ink.isLow ? Color.orange : Color.secondary)
                .frame(width: 40, alignment: .trailing)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(InkSupply.spokenName(ink.name, kind: ink.kind))
        .accessibilityValue(level.spoken(ink.kind) + (ink.isLow ? ", low" : ""))
    }
}

/// Screenshot mode (`-PJScreen intent-check-printer`): the snippet as Siri shows it, for an HP
/// with ink levels, one that needs paper, and one that doesn't answer.
struct IntentSnippetGallery: View {
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Check my printer").font(.title2.weight(.bold)).padding(.top, 24)
                sample(name: "HP Smart Tank 580-590 series", status: PrinterStatus(state: .idle, inks: [
                    InkLevel(name: "Black ink", level: 72, colors: ["#000000"]),
                    InkLevel(name: "Cyan ink", level: 45, colors: ["#00FFFF"]),
                    InkLevel(name: "Magenta ink", level: 8, colors: ["#FF00FF"], lowMark: 10),
                    InkLevel(name: "Yellow ink", level: 63, colors: ["#FFFF00"]),
                ]))
                sample(name: "HP DeskJet 2700 series", status: PrinterStatus(state: .stopped, reasons: ["media-empty-error"], inks: [
                    InkLevel(name: "Black Cartridge", level: 30, colors: ["#000000"]),
                    InkLevel(name: "Tri-color Cartridge", level: nil, colors: ["#00FFFF", "#FF00FF", "#FFFF00"], someLeft: true),
                ]))
                sample(name: "Brother HL-L2350DW", status: PrinterStatus(state: .unreachable))
            }
            .padding(16)
        }
        .background(Color.page)
        .tint(.brand)
    }

    private func sample(name: String, status: PrinterStatus) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(CheckPrinterIntent.sentence(name: name, status: status))
                .font(.subheadline).foregroundStyle(.secondary)
            Card { PrinterStatusSnippet(name: name, status: status) }
        }
    }
}
