import SwiftUI

/// The printer details screen's "Addresses tried": each address the last status check asked
/// with AirPrint and what it did, then the plain-IPP ones (IppAttemptRows), and Check again.
struct PrinterAddressSection: View {
    @EnvironmentObject private var state: AppState
    var printer: Printer

    var body: some View {
        Section {
            if let tried = state.lastCheck[printer.id], !tried.isEmpty {
                ForEach(tried, id: \.self) { AddressRow(check: $0) }
            } else {
                Text("Checking…").foregroundStyle(.secondary)
            }
            IppAttemptRows(printer: printer)
            Button {
                state.checkReachable(printer, showChecking: true)
            } label: {
                Label("Check again", systemImage: "arrow.clockwise")
            }
        } header: {
            Text("Addresses tried")
        } footer: {
            Text("PrintJet asks the address that answered last time first, then the others, a few seconds each, and prints to the first that answers: straight over IPP where it can, with AirPrint otherwise. If none answers, wake the printer (press a button on it) and tap Check again.")
        }
    }
}

private struct AddressRow: View {
    var check: AddressCheck

    var body: some View {
        HStack(alignment: .top, spacing: 10) {
            Group {
                if check.ok {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.ok)
                } else if check.tried {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(Color.orange)
                } else {
                    Image(systemName: "minus.circle").foregroundStyle(.secondary)
                }
            }
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(Self.show(check.url))
                    .font(.footnote.monospaced())
                    .foregroundStyle(check.tried ? Color.primary : Color.secondary)
                    .textSelection(.enabled)
                Text("\(PrinterAddresses.kind(check.url)) · \(PrinterAddresses.outcome(check))")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }

    /// The address as people read it: Bonjour names with their spaces and brackets.
    static func show(_ url: URL) -> String { url.absoluteString.removingPercentEncoding ?? url.absoluteString }
}
