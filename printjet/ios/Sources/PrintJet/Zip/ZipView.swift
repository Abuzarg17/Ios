import SwiftUI

/// Packing files into a ZIP, and unpacking one.
struct ZipView: View {
    @StateObject private var model = ZipModel()
    @State private var start: ToolStart
    @State private var source: PickSource?
    @State private var wanted = ZipModel.Work.pack
    @EnvironmentObject private var nav: Navigator
    /// How many screens were open with this one on top.
    @State private var depth = 0

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View {
        Group {
            switch model.task {
            case nil: choosing
            case .pack: packing
            case .unpack: unpacking
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .asks(model.questions)
        .onAppear { depth = nav.path.count }
        .task {
            model.add(ZipDemo.files ?? start.files)
            start.files = []
        }
    }

    // MARK: - Nothing chosen yet

    private var choosing: some View {
        VStack(spacing: 0) {
            Picker("What to do", selection: $wanted) {
                Text("Pack").tag(ZipModel.Work.pack)
                Text("Unpack").tag(ZipModel.Work.unpack)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, 16)
            .padding(.top, 12)
            ToolStartView(tool: .zip, title: "ZIP", message: wanted == .pack ? "Pack several files into one. To pack a folder, select it in My files." : "Take the files out of an archive. " + Unpacker.refusal,
                          many: true, kinds: wanted == .pack ? Set(DocKind.allCases) : [.archive]) { model.add($0, wanted) }
                .environment(\.pickableEndings, wanted == .pack ? nil : Self.archives)
        }
        .background(Color.page)
    }

    private static let archives: Set<String> = ["zip", "tar", "gz", "tgz"]

    // MARK: - Pack

    private var packing: some View {
        let docs = model.docs
        return ToolFrame(
            job: model.job, keeping: Keeping(from: docs), ready: model.ready, summary: Self.files(model.files), detail: Self.size(model.size), canPrint: false,
            doing: "Making the ZIP", make: model.pack
        ) {
            ScrollView {
                VStack(spacing: 12) {
                    list
                    Button { source = .library } label: { Label("Add files", systemImage: "plus").frame(maxWidth: .infinity) }.secondaryActionStyle()
                    if model.hasPdf {
                        SectionTitle(text: "PDFs go in as")
                        Card {
                            Picker("PDFs go in as", selection: $model.format) {
                                ForEach([.pdf] + ConvertFormat.all(from: "pdf")) { Text($0.label).tag($0) }
                            }
                            .pickerStyle(.menu)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 6)
                        }
                    }
                    SectionTitle(text: "Password")
                    Card { Toggle("Lock the ZIP", isOn: $model.locks.animation()).padding(16) }
                    if model.locks {
                        PasswordFields(password: $model.password, again: $model.again, hint: "Write the password down: without it nobody can unpack the files, PrintJet included. Their names stay readable.")
                    }
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .unsaves(model.job, [model.format.rawValue, model.locks ? model.password : ""])
        .navigationTitle("Pack")
        .picksFiles($source, kinds: Set(DocKind.allCases), many: true) { model.add($0) }
    }

    // MARK: - Unpack

    private var unpacking: some View {
        Group {
            if model.items.isEmpty { ScrollView { results.padding(16) } } else {
                ToolFrame(
                    job: model.job, keeping: Keeping(), ready: true, summary: model.items.count == 1 ? "1 archive" : "\(model.items.count) archives", detail: Self.size(model.size), canPrint: false,
                    first: ToolStep(title: "Unpack") { model.unpack { nav.replace(with: .folder($0.id), depth: depth) } }, doing: "", make: { [] }
                ) {
                    ScrollView {
                        VStack(spacing: 12) {
                            results
                            list
                            ToolHint("The files go into a new folder \(model.docs.isEmpty ? "in My files" : "beside the archive").")
                        }
                        .padding(16)
                    }
                }
            }
        }
        .background(Color.page)
        .navigationTitle("Unpack")
    }

    @ViewBuilder
    private var results: some View {
        if !model.made.isEmpty {
            Card {
                HStack(spacing: 10) {
                    Image(systemName: "checkmark.circle.fill").font(.title3).foregroundStyle(Color.ok)
                    Text(model.made.count == 1 ? "1 archive unpacked" : "\(model.made.count) archives unpacked").font(.headline)
                    Spacer(minLength: 0)
                }
                .padding(16)
                ForEach(model.made) { folder in
                    Divider().padding(.leading, 16)
                    Button { nav.open(.folder(folder.id)) } label: {
                        HStack(spacing: 14) {
                            DocThumbnail(doc: folder, width: 38)
                            DocNameAndDetail(doc: folder)
                            Spacer(minLength: 0)
                            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    // MARK: - What is chosen

    private var list: some View {
        Card {
            ForEach(Array(model.items.enumerated()), id: \.element.id) { i, item in
                if i > 0 { Divider().padding(.leading, 68) }
                HStack(spacing: 14) {
                    if let doc = item.current { DocThumbnail(doc: doc, width: 38) } else { IconBadge(symbol: item.kind.symbol, size: 38) }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.current?.name ?? item.name).lineLimit(2)
                        Text((item.current?.isFolder == true ? Self.files(model.count(item)) + " · " : "") + Self.size(model.size(item))).font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    Button { withAnimation { model.remove(item) } } label: { Image(systemName: "xmark").frame(width: 44, height: 44).contentShape(Rectangle()) }
                        .buttonStyle(.plain)
                        .foregroundStyle(.secondary)
                        .accessibilityLabel("Take out \(item.name)")
                }
                .padding(.leading, 16)
                .padding(.trailing, 4)
                .padding(.vertical, 8)
            }
        }
    }

    private static func files(_ n: Int) -> String { n == 1 ? "1 file" : "\(n) files" }
    private static func size(_ n: Int64) -> String { ByteCountFormatStyle(style: .file).format(n) }
}

/// The sample screens `tool-zip` (packing) and `tool-zip-unpack`.
@MainActor
private enum ZipDemo {
    static var files: [ToolFile]? {
        guard let screen = DemoMode.screen, screen.hasPrefix("tool-zip"), screen != "tool-zip-new" else { return nil }
        let docs = Library.shared.tree.docs.filter { ["Bills", "Rental agreement", "Market"].contains($0.name) }
        guard screen == "tool-zip-unpack" else { return docs.map { ToolFile($0) } }
        let zip = ToolFolder.new().appendingPathComponent("Letters.zip")
        try? Zipper.pack(docs.filter { !$0.isFolder }.map { ZipPacked(path: "Letters/" + $0.fileName, file: Library.shared.file(of: $0)) }, to: zip)
        return [ToolFile(url: zip)]
    }
}
