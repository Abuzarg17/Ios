import SwiftUI
import UniformTypeIdentifiers

extension View {
    /// The converting screen over the tabs while a Word file becomes a PDF, and the clean-up when
    /// a Word document closes (RootView).
    func wordConversion() -> some View { modifier(WordConversionCover()) }
}

private struct WordConversionCover: ViewModifier {
    @EnvironmentObject private var state: AppState
    @ObservedObject private var word = WordImport.shared

    func body(content: Content) -> some View {
        content
            .overlay {
                if let c = word.converting, !c.again {
                    WordConvertingView(title: c.title) { word.cancel() }
                        .transition(.opacity)
                }
            }
            .animation(.easeInOut(duration: 0.2), value: word.converting)
            .onChange(of: state.document.map { ObjectIdentifier($0) }) { _, _ in
                word.documentChanged(state.document)
            }
    }
}

/// What shows while a Word file is being converted: what is happening, and Cancel.
struct WordConvertingView: View {
    var title: String
    var onCancel: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            Spacer()
            VStack(spacing: 14) {
                IconBadge(symbol: "doc.text", size: 64)
                    .padding(.bottom, 6)
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Converting to PDF").font(.title3.weight(.semibold))
                }
                Text("Laying out the pages as the Word file sets them. This stays on your phone.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 40)
            Spacer()
            Button("Cancel", role: .cancel, action: onCancel)
                .secondaryActionStyle()
                .controlSize(.large)
                .padding(.bottom, 24)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.page.ignoresSafeArea())
        .accessibilityElement(children: .contain)
    }
}

/**
 On the print screen, for a PDF made from a Word file: where it came from, Save PDF and Share PDF
 (the converter on its own), page numbers, and anything the conversion left out.
 */
struct WordCard: View {
    @EnvironmentObject private var state: AppState
    @ObservedObject private var word = WordImport.shared
    var info: WordImport.Converted
    @State private var saving = false
    @State private var saved: String?

    var body: some View {
        Card {
            HStack(spacing: 14) {
                IconBadge(symbol: "doc.text", size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Converted from Word").font(.subheadline.weight(.semibold))
                    Text("\(WordImport.paperName(info.page.widthPt, info.page.heightPt)) pages, as the file sets them · made on this phone")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            .padding(14)

            HStack(spacing: 10) {
                Button { saving = true } label: {
                    Label("Save PDF", systemImage: "square.and.arrow.down").frame(maxWidth: .infinity)
                }
                ShareFileButton(file: info.pdf) {
                    Label("Share PDF", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity)
                }
            }
            .secondaryActionStyle()
            .padding(.horizontal, 14)
            .padding(.bottom, saved == nil ? 14 : 6)
            if let saved {
                Text(saved).font(.footnote).foregroundStyle(.secondary)
                    .padding(.horizontal, 14).padding(.bottom, 12)
            }

            if !info.hasPageNumbers {
                Divider().padding(.leading, 14)
                Toggle(isOn: Binding(get: { word.converting?.again == true ? !info.pageNumbers : info.pageNumbers },
                                     set: { word.setPageNumbers($0, state: state) })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Page numbers").font(.subheadline.weight(.semibold))
                        Text(word.converting?.again == true ? "Converting again…"
                             : info.pageNumbers ? "“Page 1 of \(info.pages)” at the foot of each page" : "The file has none; add them at the foot")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .disabled(word.converting != nil)
                .padding(14)
            }
            if let problem = word.problem {
                Divider().padding(.leading, 14)
                row(symbol: "exclamationmark.triangle", title: "Couldn't convert it again", text: problem)
            }
            if !info.notes.isEmpty {
                Divider().padding(.leading, 14)
                row(symbol: "info.circle", title: "Not everything could be drawn", text: info.notes.joined(separator: " "))
            }
        }
        .fileExporter(isPresented: $saving, document: WordPDFFile(url: info.pdf), contentType: .pdf,
                      defaultFilename: String(WordImport.fileName(info.title).dropLast(4))) { result in
            switch result {
            case .success:
                saved = "PDF saved"
                Eco.shared.left([info.pdf])
            case .failure(let error):
                saved = (error as NSError).code == NSUserCancelledError ? nil : "Couldn't save the PDF"
            }
        }
    }

    private func row(symbol: String, title: String, text: String) -> some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: symbol).font(.body).foregroundStyle(.secondary).frame(width: 24)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline.weight(.semibold))
                Text(text).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(14)
    }
}

/// The converted PDF for Save PDF (the system's save-to-Files sheet copies it).
struct WordPDFFile: FileDocument {
    static var readableContentTypes: [UTType] { [.pdf] }
    let url: URL

    init(url: URL) { self.url = url }

    init(configuration: ReadConfiguration) throws {
        throw CocoaError(.featureUnsupported)
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        try FileWrapper(url: url, options: .immediate)
    }
}

/// Home: the converter on its own.
struct WordHomeRow: View {
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Card {
                HStack(spacing: 14) {
                    IconBadge(symbol: "doc.text", size: 36)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Word to PDF").font(.subheadline.weight(.semibold))
                        Text("Convert a .docx here, then print, save or share").font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                }
                .padding(14)
            }
        }
        .buttonStyle(.plain)
    }
}
