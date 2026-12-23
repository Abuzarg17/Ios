import SwiftUI

struct PrintersView: View {
    @EnvironmentObject private var state: AppState
    @State private var adding = false
    @State private var details: Printer?

    var body: some View {
        NavigationStack {
            Group {
                if state.printers.isEmpty {
                    ScrollView {
                        EmptyStateView(
                            symbol: "printer",
                            title: state.scanning ? "Searching for printers" : "No printers found",
                            message: state.scanning
                                ? "This takes a few seconds."
                                : "Make sure the printer is on and joined to this Wi-Fi, and that PrintJet may use the local network (Settings → PrintJet)."
                        ) {
                            if !state.scanning {
                                HStack {
                                    Button("Add by IP") { adding = true }.buttonStyle(.bordered)
                                    Button("Scan again") { state.scan() }.buttonStyle(.borderedProminent)
                                }
                            }
                        }
                        .padding(.top, 40)
                    }
                } else {
                    List {
                        Section {
                            ForEach(state.printers) { p in
                                Button { details = p } label: { PrinterRow(printer: p, selected: p.id == state.selectedID) }
                                    .foregroundStyle(.primary)
                                    .swipeActions {
                                        if p.isManual {
                                            Button("Remove", role: .destructive) { state.removeManual(p) }
                                        }
                                    }
                            }
                        } header: {
                            Text("\(state.printers.count) on this network")
                        } footer: {
                            Text("Tap a printer for details. Printers that don't appear can be added by IP address with +.")
                        }
                    }
                    .listStyle(.insetGrouped)
                    .refreshable { state.scan() }
                }
            }
            .background(Color.page)
            .navigationTitle("Printers")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    // The scan button turns into the spinner while it looks (no empty bar button).
                    if state.scanning {
                        ProgressView().accessibilityLabel("Searching for printers")
                    } else {
                        Button { state.scan() } label: { Image(systemName: "arrow.clockwise") }
                            .accessibilityLabel("Scan again")
                    }
                    Button { adding = true } label: { Image(systemName: "plus") }
                        .accessibilityLabel("Add printer by IP address")
                }
            }
        }
        .sheet(item: $details) { p in
            // The printer as it is now: its name can change while the details are open.
            PrinterDetails(printer: state.printers.first { $0.id == p.id } ?? p).presentationDetents(DemoMode.screen == "printer-ink" ? [.large] : [.medium, .large])
        }
        .sheet(isPresented: $adding) { AddPrinterView().presentationDetents([.medium]) }
        .sensoryFeedback(.selection, trigger: state.selectedID)
        .onAppear { if DemoMode.screen == "printer-ink" { details = state.selected } }
    }
}

struct PrinterRow: View {
    var printer: Printer
    var selected: Bool
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: 14) {
            IconBadge(symbol: "printer", size: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(printer.displayName).lineLimit(typeSize.isAccessibilitySize ? 3 : 2)
                Text(printer.subtitle.nilIfEmpty ?? printer.capabilities.nilIfEmpty ?? "On this network")
                    .font(.footnote).foregroundStyle(.secondary).lineLimit(typeSize.isAccessibilitySize ? 3 : 1)
            }
            Spacer(minLength: 8)
            if selected {
                Image(systemName: "checkmark.circle.fill").foregroundStyle(Color.brand).accessibilityLabel("Selected")
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }
}

private struct PrinterDetails: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @State private var naming = false
    @State private var newName = ""
    var printer: Printer

    private func yesNo(_ v: Bool?) -> String { v.map { $0 ? "Yes" : "No" } ?? "Not reported" }

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                List {
                    Section {
                        LabeledContent("Status") {
                            switch state.reachable[printer.id] {
                            case true?: Text("Ready")
                            case false?: Text("Not responding")
                            case nil: Text("Checking…")
                            }
                        }
                        LabeledContent("Model", value: printer.model ?? printer.name)
                        if let location = printer.location { LabeledContent("Location", value: location) }
                        LabeledContent("Colour", value: yesNo(printer.color))
                        LabeledContent("Two-sided", value: yesNo(printer.duplex))
                        if !printer.formats.isEmpty {
                            LabeledContent("Accepts", value: printer.formats.map(Self.shortFormat).joined(separator: ", "))
                        }
                        LabeledContent("Address", value: Self.show(state.printURL[printer.id] ?? printer.url))
                            .id(Self.lastDetailRow)
                    }
                    PrinterIppSections(printer: printer)
                    PrinterAddressSection(printer: printer)
                    Section {
                        Button {
                            state.choose(printer)
                            dismiss()
                        } label: {
                            Label(printer.id == state.selectedID ? "Selected printer" : "Use this printer", systemImage: "checkmark.circle")
                        }
                        .disabled(printer.id == state.selectedID)
                        Button {
                            state.choose(printer)
                            dismiss()
                            state.openTestPage()
                        } label: {
                            Label("Print test page", systemImage: "printer.dotmatrix")
                        }
                    }
                }
                // Screenshot mode: the printer-ink screens start at the Ink section, with the
                // address above it and the addresses tried below.
                .task {
                    guard DemoMode.screen == "printer-ink" else { return }
                    try? await Task.sleep(for: .milliseconds(800))
                    proxy.scrollTo(Self.lastDetailRow, anchor: .top)
                }
            }
            .navigationTitle(printer.displayName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Edit name") {
                        newName = printer.nickname ?? ""
                        naming = true
                    }
                }
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .alert("Name this printer", isPresented: $naming) {
                TextField(printer.name, text: $newName).textInputAutocapitalization(.words)
                Button("Cancel", role: .cancel) {}
                Button("Save") { state.rename(printer, to: newName) }
            } message: {
                Text("Give each printer its own name, such as Home or Office. Leave it empty to use the printer's own name. The printer itself isn't changed.")
            }
            .onAppear { state.checkReachable(printer) }
        }
    }

    private static let lastDetailRow = "address"

    static func show(_ url: URL) -> String { url.absoluteString.removingPercentEncoding ?? url.absoluteString }

    static func shortFormat(_ mime: String) -> String {
        switch mime {
        case "application/pdf": "PDF"
        case "image/jpeg": "JPEG"
        case "image/urf": "AirPrint raster"
        case "image/pwg-raster": "PWG raster"
        case "application/postscript": "PostScript"
        case "application/vnd.hp-pcl": "PCL"
        default: mime.components(separatedBy: "/").last ?? mime
        }
    }
}

struct AddPrinterView: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @State private var address = ""
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("192.168.1.20", text: $address)
                        .keyboardType(.numbersAndPunctuation)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } header: {
                    Text("IP address")
                } footer: {
                    Text(error ?? "Find the address on the printer's network settings page or its network report.")
                        .foregroundStyle(error == nil ? Color.secondary : Color.red)
                }
            }
            .navigationTitle("Add printer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add") {
                        error = state.addManual(address: address)
                        if error == nil { dismiss() }
                    }
                    .disabled(address.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
    }
}

/// Picks the printer for the current job, from the print screen.
struct PrinterPicker: View {
    @EnvironmentObject private var state: AppState
    @Environment(\.dismiss) private var dismiss
    @State private var adding = false

    var body: some View {
        NavigationStack {
            List {
                if state.printers.isEmpty {
                    Text(state.scanning ? "Searching your Wi-Fi…" : "No printers found on this Wi-Fi.")
                        .foregroundStyle(.secondary)
                }
                ForEach(state.printers) { p in
                    Button {
                        state.choose(p)
                        dismiss()
                    } label: { PrinterRow(printer: p, selected: p.id == state.selectedID) }
                    .foregroundStyle(.primary)
                }
            }
            .navigationTitle("Choose printer")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .primaryAction) { Button("Add by IP") { adding = true } }
            }
            .sheet(isPresented: $adding) { AddPrinterView().presentationDetents([.medium]) }
        }
    }
}
