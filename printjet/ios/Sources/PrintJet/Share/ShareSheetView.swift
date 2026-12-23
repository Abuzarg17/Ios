import SwiftUI

/// The share extension's sheet: a preview, the printer, copies, paper and colour, and Print.
struct ShareSheetView: View {
    @ObservedObject var job: ShareJob
    @Environment(\.dynamicTypeSize) private var typeSize
    /// Cancel print asks first.
    @State private var confirmCancel = false

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("Print")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        // While sending: Cancel print, after asking. Otherwise: close the sheet.
                        Button("Cancel") {
                            if job.phase == .sending { confirmCancel = true } else { job.cancel() }
                        }
                    }
                }
        }
        // The extension can't read the app's settings (no App Group, see ThemeStore), so this is
        // Blue there; in the app's screenshot mode it is the app's accent.
        .themeAccent(.current)
        .sensoryFeedback(.success, trigger: isSent)
        .sensoryFeedback(.warning, trigger: isCancelled) { _, now in now }
        .alert("Cancel this print?", isPresented: $confirmCancel) {
            Button("Keep printing", role: .cancel) {}
            Button("Cancel print", role: .destructive) { job.cancelPrint() }
        } message: {
            Text("If AirPrint already has the job, iOS won't let PrintJet stop it.")
        }
        .alert("Couldn't print", isPresented: Binding(
            get: { job.error != nil },
            set: { if !$0 { job.error = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(job.error ?? "")
        }
    }

    private var isSent: Bool { if case .sent = job.phase { true } else { false } }
    private var isCancelled: Bool { if case .cancelled = job.phase { true } else { false } }

    @ViewBuilder
    private var content: some View {
        switch job.phase {
        case .loading:
            VStack(spacing: 12) {
                ProgressView()
                Text("Preparing…").font(.subheadline).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.page)
        case .failed(let message):
            EmptyStateView(symbol: "exclamationmark.triangle", title: "Can't print this", message: message) {
                Button("Close") { job.cancel() }.secondaryActionStyle()
            }
            .frame(maxHeight: .infinity)
            .background(Color.page)
        case .sent(let message):
            VStack(spacing: 10) {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 52))
                    .foregroundStyle(Color.ok)
                    .symbolEffect(.bounce, value: isSent)
                Text("Sent").font(.headline)
                Text(message).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            .padding(32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.page)
        case .cancelled(let message):
            VStack(spacing: 10) {
                Image(systemName: "xmark.circle.fill")
                    .font(.system(size: 52))
                    .foregroundStyle(.secondary)
                Text("Print cancelled").font(.headline)
                Text(message).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                HStack(spacing: 12) {
                    Button("Print again") { job.printAgain() }.secondaryActionStyle()
                    Button("Close") { job.cancel() }.primaryActionStyle()
                }
                .controlSize(.large)
                .padding(.top, 12)
            }
            .padding(32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.page)
        case .ready, .sending:
            form
        }
    }

    private var form: some View {
        ScrollView {
            VStack(spacing: 16) {
                previewArea
                printerCard
                Card {
                    row("square.on.square", "Copies") {
                        Stepper("\(job.options.copies)", value: $job.options.copies, in: 1...ShareJob.maxCopies)
                            .fixedSize()
                            .sensoryFeedback(.selection, trigger: job.options.copies)
                    }
                    Divider().padding(.leading, 52)
                    row("doc", "Paper") {
                        // A menu with a plain label: a menu-style Picker adds a trailing inset, so
                        // its value stopped short of the stepper and the Colour control above and below.
                        Menu {
                            Picker("Paper", selection: $job.options.paper) {
                                ForEach(Paper.allCases) { Text($0.label).tag($0) }
                            }
                        } label: {
                            HStack(spacing: 4) {
                                Text(job.options.paper.label)
                                Image(systemName: "chevron.up.chevron.down").imageScale(.small)
                            }
                        }
                        .accessibilityLabel("Paper")
                        .accessibilityValue(job.options.paper.label)
                    }
                    Divider().padding(.leading, 52)
                    row("paintpalette", "Colour") {
                        Picker("Colour", selection: $job.options.color) {
                            Text("Colour").tag(ColorMode.color)
                            Text("B&W").tag(ColorMode.grayscale)
                        }
                        .pickerStyle(.segmented)
                        .fixedSize()
                    }
                }
                Button {
                    job.printWithSystemOptions()
                } label: {
                    Label("More print options", systemImage: "slider.horizontal.3")
                        .font(.subheadline)
                }
                .disabled(job.phase != .ready)
                if job.skipped > 0 {
                    Text(job.skipped == 1 ? "1 shared item can't be printed and was left out."
                         : "\(job.skipped) shared items can't be printed and were left out.")
                        .font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
            }
            .padding(16)
        }
        .background(Color.page)
        .disabled(job.phase == .sending)
        .bottomBar { footer }
    }

    private var previewArea: some View {
        VStack(spacing: 10) {
            if let image = job.preview {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .frame(maxHeight: 220)
                    .clipShape(RoundedRectangle(cornerRadius: 3, style: .continuous))
                    .shadow(color: .black.opacity(0.14), radius: 6, y: 2)
                    .accessibilityLabel("Preview of the first sheet")
            }
            if let doc = job.document {
                HStack(spacing: 6) {
                    Text(doc.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    if doc.pageCount > 1, !doc.isPhotos {
                        Text("· \(doc.pageCount) pages").font(.subheadline).foregroundStyle(.secondary).fixedSize()
                    }
                }
                .padding(.horizontal, 16)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 4)
    }

    private var printerCard: some View {
        let stacked = typeSize.isAccessibilitySize
        return Card {
            HStack(spacing: 14) {
                IconBadge(symbol: "printer", size: 40)
                VStack(alignment: .leading, spacing: 4) {
                    Text(job.printer?.name ?? "Choose a printer").lineLimit(stacked ? 3 : 2)
                    if job.printer != nil {
                        StatusPill(readiness: job.readiness)
                    } else {
                        Text("AirPrint printers on this Wi-Fi").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 8)
                Button(job.printer == nil ? "Choose" : "Change") { job.choosePrinter() }
                    .secondaryActionStyle()
                    .controlSize(.small)
            }
            .padding(14)
        }
    }

    private var footer: some View {
        let sending = job.phase == .sending
        return HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text("\(job.sheets) \(job.sheets == 1 ? "sheet" : "sheets") of paper")
                    .font(.headline)
                    .contentTransition(.numericText(value: Double(job.sheets)))
                Text("\(job.options.paper.label) · \(job.options.color == .color ? "Colour" : "Black & white")")
                    .font(.footnote).foregroundStyle(.secondary).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if sending {
                // In thumb reach while the job goes out.
                ProgressView()
                Button(role: .destructive) { confirmCancel = true } label: {
                    Text("Cancel").font(.headline).padding(.horizontal, 6)
                }
                .buttonStyle(.bordered)
                .tint(.red)
                .controlSize(.large)
            } else {
                Button {
                    if job.printer == nil { job.choosePrinter() } else { job.print() }
                } label: {
                    Label(job.printer == nil ? "Choose printer" : "Print", systemImage: "printer")
                        .padding(.horizontal, 6)
                        .font(.headline)
                }
                .primaryActionStyle()
                .controlSize(.large)
                .disabled(job.sheets == 0)
            }
        }
        .animation(.snappy, value: job.sheets)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    private func row<Control: View>(_ symbol: String, _ title: String, @ViewBuilder control: () -> Control) -> some View {
        HStack(spacing: 14) {
            Image(systemName: symbol).foregroundStyle(.secondary).frame(width: 24)
            Text(title)
            Spacer(minLength: 8)
            control()
        }
        .padding(.horizontal, 14)
        .frame(minHeight: 52)
    }
}
