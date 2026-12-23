import SwiftUI

/// Share: in what form documents leave PrintJet, and then the iPhone's own share sheet.
struct ShareView: View {
    @StateObject private var model = ShareModel()
    @State private var start: ToolStart
    @State private var sharing: MadeFiles?
    @State private var saving: MadeFiles?
    @State private var copied = false
    @EnvironmentObject private var state: AppState

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            if model.loading { ProgressView().controlSize(.large).frame(maxWidth: .infinity, maxHeight: .infinity).background(Color.page) } else if model.isEmpty {
                ToolStartView(tool: .share, title: "Share", message: "Send documents in the format, the size and with the password you want.", many: true) { files in Task { await model.add(files) } }
            } else { screen }
        }
        .asks(model.passwords.questions)
        .task {
            let files = start.files
            start.files = []
            await model.add(files)
            ShareDemo.set(model)
        }
    }

    private var screen: some View {
        let o = model.options, rules = model.rules
        return ToolFrame(
            job: model.job, keeping: Keeping(), ready: model.ready,
            summary: rules.items.count == 1 ? rules.items[0].name : "\(rules.items.count) files", detail: (o.zip ? "ZIP, " : "") + rules.label(o.format) + size(o),
            first: ToolStep(title: "Share") { make { sharing = MadeFiles(urls: $0) } }, doing: "", make: { [] }
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    what(rules)
                    if rules.all.count > 1 { formats(rules, o) }
                    switches(rules, o)
                    if o.locks { PasswordFields(password: Binding(get: { model.options.password }, set: { new in model.set { $0.password = new } }), again: $model.again, hint: "Tell it to the person who gets the file, but not in the same message.") }
                    if rules.opened(o) { ToolHint("The new file opens without the password.") }
                    others(rules, o)
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .navigationTitle("Share")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $sharing) { ShareOut(files: $0.urls, subject: rules.subject(o), pages: rules.paper) { model.shared() }.ignoresSafeArea().presentationDetents([.medium, .large]) }
        .sheet(item: $saving) { FileSaver(files: $0.urls, pages: rules.paper) { model.shared() }.ignoresSafeArea() }
    }

    private func make(_ then: @escaping @MainActor ([URL]) -> Void) {
        model.job.run("Preparing the files") {
            let files = try await model.make()
            try Task.checkCancellation()
            then(files)
        }
    }

    private func size(_ o: ShareOptions) -> String {
        guard o.compress, let left = model.rules.guess(o, o.level) else { return "" }
        return ", about " + Self.size(left)
    }

    private static func size(_ n: Int64) -> String { ByteCountFormatStyle(style: .file).format(n) }

    // MARK: - The parts

    private func what(_ rules: ShareRules) -> some View {
        Card {
            HStack(spacing: 14) {
                if let doc = model.docs.first { DocThumbnail(doc: doc, width: 38) } else { IconBadge(symbol: rules.items[0].kind.symbol, size: 38) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(ShareRules.few(rules.items.map(\.name))).lineLimit(3)
                    Text((rules.items.count == 1 ? "" : "\(rules.items.count) files, ") + Self.size(rules.size)).font(.footnote).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            .padding(16)
        }
    }

    private func formats(_ rules: ShareRules, _ o: ShareOptions) -> some View {
        let allowed = rules.allowed(o)
        return Group {
            SectionTitle(text: "Format")
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(rules.all, id: \.self) { format in
                        Chip(title: rules.label(format), on: o.format == format) { model.set { $0.format = format } }
                            .disabled(!allowed.contains(format))
                            .opacity(allowed.contains(format) ? 1 : 0.4)
                    }
                }
            }
            if rules.mixed { ToolHint("The format is for PDFs and pictures. The other files go as they are.") } else if allowed.count < rules.all.count {
                ToolHint(o.compress ? "Only PDFs and JPGs can get smaller." : "Only a PDF or a ZIP can have a password.")
            }
        }
    }

    private func switches(_ rules: ShareRules, _ o: ShareOptions) -> some View {
        Card {
            Toggle(isOn: Binding(get: { o.zip }, set: { on in withAnimation { model.set { $0.zip = on } } })) { label("ZIP", rules.items.count == 1 ? "Puts the file into an archive" : "Puts all files into one archive") }.padding(16)
            Divider().padding(.leading, 16)
            Toggle(isOn: Binding(get: { o.locks }, set: { on in withAnimation { model.set { $0.locks = on } } })) {
                label("Password", rules.canLock(o) ? "For the \(o.zip ? "ZIP" : "PDF")" : "Needs a \(rules.all.contains(.pdf) && !rules.mixed ? "PDF or a " : "")ZIP")
            }
            .disabled(!rules.canLock(o))
            .padding(16)
            if rules.documents {
                Divider().padding(.leading, 16)
                Toggle(isOn: Binding(get: { o.compress }, set: { on in withAnimation { model.set { $0.compress = on } } })) { label("Compress", smaller(rules, o)) }
                    .disabled(!rules.canCompress(o))
                    .padding(16)
                if o.compress {
                    Picker("Compression level", selection: Binding(get: { o.level }, set: { level in model.set { $0.level = level } })) {
                        ForEach(CompressLevel.allCases) { level in
                            Text(level.title + (rules.guess(o, level).map { " " + ShareRules.saved(rules.size, $0) } ?? "")).tag(level)
                        }
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 16)
                }
            }
        }
    }

    private func smaller(_ rules: ShareRules, _ o: ShareOptions) -> String {
        if !rules.canCompress(o) { return "Only for files of up to 200 MB" }
        return rules.guess(o.compress || o.format == .jpg ? o : ShareOptions(format: .pdf), o.level).map { "\(Self.size(rules.size)) now, then about \(Self.size($0))" } ?? "Makes the pictures smaller"
    }

    private func label(_ title: String, _ detail: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
            Text(detail).font(.footnote).foregroundStyle(.secondary)
        }
    }

    /// What the share sheet has too, or can't do, in one tap.
    private func others(_ rules: ShareRules, _ o: ShareOptions) -> some View {
        Card {
            row("Save to the Files app", "square.and.arrow.down") { make { saving = MadeFiles(urls: $0) } }.disabled(!model.ready)
            if model.canPrint {
                Divider().padding(.leading, 56)
                row("Print", "printer") {
                    model.job.run("Preparing the pages") {
                        let file = try await model.printable()
                        try Task.checkCancellation()
                        SharePrint.show(file, given: model.given, state: state)
                    }
                }
            }
            if rules.canCopy(o) {
                Divider().padding(.leading, 56)
                row(copied ? "Copied" : "Copy the text", copied ? "checkmark" : "doc.on.doc") {
                    model.job.run("Reading the text") {
                        UIPasteboard.general.string = try await model.text()
                        copied = true
                        UIAccessibility.post(notification: .announcement, argument: "Copied")
                        model.shared()
                    }
                }
                .onChange(of: o) { copied = false }
            }
        }
    }

    private func row(_ title: String, _ symbol: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: symbol).foregroundStyle(Color.brand).frame(width: 26)
                Text(title)
                Spacer(minLength: 0)
            }
            .padding(16)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// The sample screens `tool-share` and `tool-share-zip`, with everything switched on.
@MainActor
private enum ShareDemo {
    static func set(_ model: ShareModel) {
        guard DemoMode.screen == "tool-share-zip" else { return }
        model.set {
            $0.zip = true
            $0.compress = true
            $0.locks = true
        }
    }
}
