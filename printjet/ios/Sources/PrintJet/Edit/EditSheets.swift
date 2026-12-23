import SwiftUI

/// One of our own outlines as a picture.
private struct EditIcon: View {
    var outline: (_ w: CGFloat, _ h: CGFloat, _ line: CGFloat) -> EditOutline
    var ratio: CGFloat = 1
    var width: CGFloat
    var line: CGFloat = 2
    var fill: Color?

    var body: some View {
        Canvas { c, size in
            let path = Path(CGPath.of(outline(size.width, size.height, line)))
            if let fill { c.fill(path, with: .color(fill)) }
            c.stroke(path, with: .foreground, style: StrokeStyle(lineWidth: line, lineCap: .round, lineJoin: .round))
        }
        .frame(width: width, height: width / ratio)
        .accessibilityHidden(true)
    }
}

/// The shapes to choose from.
struct EditShapeSheet: View {
    var onShape: (EditShapeKind) -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 76), spacing: 4)], spacing: 4) {
                    ForEach(EditShapeKind.allCases) { kind in
                        Button { onShape(kind) } label: {
                            EditIcon(outline: { kind.outline($0, $1, inset: $2 / 2) }, ratio: min(1.6, kind.ratio), width: 48, fill: kind.isFilled ? Color(uiColor: .tertiarySystemFill) : nil)
                                .frame(maxWidth: .infinity, minHeight: 72)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(kind.title)
                    }
                }
                .padding(16)
            }
            .navigationTitle("Shapes")
            .navigationBarTitleDisplayMode(.inline)
            .editCloses()
        }
        .presentationDetents([.medium, .large])
        .themedPresentation()
    }
}

/// What a form needs.
struct EditFormSheet: View {
    @ObservedObject var model: EditModel

    var body: some View {
        NavigationStack {
            List {
                ForEach(EditMarkKind.allCases) { kind in
                    row(kind.title) { model.desk.place(.mark(EditMark(kind: kind, colour: model.desk.prefs.mark)), with: .forms) } icon: {
                        EditIcon(outline: { w, h, _ in kind.outline(w, h) }, width: 20, line: 2.5, fill: kind == .dot ? .primary : nil)
                    }
                }
                row("Today's date", model.desk.prefs.today.text) { model.desk.place(.words(model.desk.prefs.today), with: .forms) } icon: { Image(systemName: "calendar") }
                row("Text") { model.desk.choose(.text) } icon: { Image(systemName: "textformat") }
                NavigationLink { EditSignatures { model.sign($0) } } label: { label("Signature", nil) { Image(systemName: "signature") } }
            }
            .navigationTitle("Fill in a form")
            .navigationBarTitleDisplayMode(.inline)
            .editCloses()
        }
        .presentationDetents([.medium, .large])
        .themedPresentation()
    }

    private func label(_ title: String, _ detail: String?, @ViewBuilder icon: () -> some View) -> some View {
        HStack(spacing: 14) {
            icon().frame(width: 28).foregroundStyle(.primary)
            Text(title).foregroundStyle(.primary)
            Spacer(minLength: 0)
            if let detail { Text(detail).foregroundStyle(.secondary) }
        }
        .contentShape(Rectangle())
    }

    private func row(_ title: String, _ detail: String? = nil, _ action: @escaping () -> Void, @ViewBuilder icon: () -> some View) -> some View {
        Button(action: action) { label(title, detail, icon: icon) }.buttonStyle(.plain)
    }
}

/// The saved signatures, and the way to a new one.
private struct EditSignatures: View {
    var onChoose: (Signature) -> Void
    @State private var all: [Signature]?
    @State private var making = false

    var body: some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 12)], spacing: 12) {
                ForEach(all ?? []) { one in
                    Button { onChoose(one) } label: { EditSignaturePicture(signature: one) }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Signature \((all?.firstIndex(of: one) ?? 0) + 1)")
                }
            }
            .padding(16)
        }
        .overlay {
            if all?.isEmpty == true {
                EmptyStateView(symbol: "signature", title: "No signature yet", message: "Make one, and put it on any page with a tap.") { Button("New signature") { making = true }.primaryActionStyle() }
            }
        }
        .background(Color.page)
        .navigationTitle("Signature")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .primaryAction) { Button { making = true } label: { Image(systemName: "plus") }.accessibilityLabel("New signature") } }
        .task {
            guard all == nil else { return }
            let saved = await Task.detached(priority: .userInitiated) { SignatureStore.list() }.value
            (all, making) = (saved, saved.isEmpty)
        }
        .sheet(isPresented: $making) {
            SignatureMaker { made in
                making = false
                onChoose(made)
            }
            .themedPresentation()
        }
    }
}

private struct EditSignaturePicture: View {
    var signature: Signature
    @State private var picture: UIImage?

    var body: some View {
        ZStack { if let picture { Image(uiImage: picture).resizable().scaledToFit() } }
            .padding(12)
            .frame(maxWidth: .infinity)
            .frame(height: 96)
            // Dark ink is on paper in the dark, too.
            .background(.white, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color(uiColor: .separator), lineWidth: 0.5) }
            .contentShape(Rectangle())
            .task(id: signature) { picture = await Task.detached(priority: .userInitiated) { [signature] in signature.picture() }.value }
    }
}

/// The frame around a picture, on the whole screen.
struct EditCrop: View {
    var photo: EditPhoto
    /// Parts of the picture's width and height.
    var onDone: (Corners) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var picture: UIImage?
    @State private var corners: Corners?
    @State private var failed = false

    /// Long edge of the picture on the screen, in dots.
    nonisolated private static let edge = 2000
    private static let whole = Corners(whole: CGSize(width: 1, height: 1))

    var body: some View {
        NavigationStack {
            Group {
                if let picture {
                    let size = picture.size
                    CropFrame(picture: picture, corners: Binding { corners ?? Self.sized(photo.crop ?? Self.whole, size.width, size.height) } set: { corners = $0 })
                } else if failed { EmptyStateView(symbol: "photo", title: "This picture can't be read", message: "Put it on the page again.") } else { ProgressView() }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.page)
            .bottomBar {
                Button("Whole picture") { if let size = picture?.size { corners = Corners(whole: size) } }
                    .secondaryActionStyle().controlSize(.large).frame(maxWidth: .infinity).padding(.vertical, 12).disabled(picture == nil)
            }
            .navigationTitle("Crop")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        if let corners, let size = picture?.size { onDone(Self.sized(corners, 1 / size.width, 1 / size.height)) }
                        dismiss()
                    }
                    .disabled(picture == nil)
                }
            }
        }
        .task {
            let file = photo.file
            picture = await Task.detached(priority: .userInitiated) { ScanImaging.load(file, maxPixels: Self.edge).map { UIImage(cgImage: $0) } }.value
            failed = picture == nil
        }
    }

    private static func sized(_ c: Corners, _ x: CGFloat, _ y: CGFloat) -> Corners { Corners(c.all.map { CGPoint(x: $0.x * x, y: $0.y * y) }) }
}

extension View {
    /// A button that closes the sheet.
    func editCloses() -> some View { modifier(EditCloses()) }
}

private struct EditCloses: ViewModifier {
    @Environment(\.dismiss) private var dismiss
    func body(content: Content) -> some View { content.toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } } }
}
