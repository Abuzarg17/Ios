import SwiftUI

/**
 Crop: a frame on the whole page, as turned. Several pages can be done in one go, and nothing
 changes before Done. Each page's steps are kept in points of the page as its file has it.
 */
struct PagesCropper: View {
    @ObservedObject var model: PagesModel
    /// The page that shows.
    @Binding var id: Int
    @StateObject private var job = ToolJob()
    @Environment(\.dismiss) private var dismiss
    @State private var steps: [Int: [Corners]] = [:]
    /// While a finger drags, the frame isn't a step yet.
    @State private var dragged: Corners?
    @State private var isPreview = false
    @State private var isSearching = false
    @State private var note: String?
    @State private var question: PagesQuestion?

    private var isChanged: Bool { steps.values.contains { !$0.isEmpty } }

    var body: some View {
        NavigationStack {
            if let edit = model.edit {
                let at = edit.at(id) ?? 0, page = edit.pages[at]
                content(page, at, edit).disabled(job.isBusy)
                    .background(Color.page)
                    .navigationTitle("Crop")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: leave) }
                        ToolbarItem(placement: .confirmationAction) {
                            if job.isBusy { ProgressView() } else { Button("Done") { model.crop(steps.compactMapValues(\.last), job) { dismiss() } }.disabled(!isChanged) }
                        }
                    }
            }
        }
        .asks($question, back: "Stay")
        .alert("That didn't work", isPresented: Binding(get: { job.problem != nil }, set: { if !$0 { job.problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(job.problem ?? "") }
        .onDisappear { job.stop() }
    }

    private func leave() {
        guard isChanged else { return dismiss() }
        question = PagesQuestion(title: "Leave without cropping?", message: "The frames you drew are lost.", action: "Leave", isRed: true) { dismiss() }
    }

    private func content(_ page: PagesPage, _ at: Int, _ edit: PagesEdit) -> some View {
        var whole = page.again(page.id)
        (whole.crop, whole.size, whole.fit, whole.back) = (nil, nil, false, nil)
        let size = CGSize(width: whole.shown.width, height: whole.shown.height), all = Corners(whole: size)
        let stored = steps[page.id]?.last ?? page.crop?.corners ?? Corners(whole: CGSize(width: page.part.width, height: page.part.height))
        let frame = dragged ?? stored.turned(page.turn, in: CGSize(width: page.part.width, height: page.part.height))
        let isStraight = PagesCrop.isStraight(frame), isWhole = zip(frame.all, all.all).allSatisfy { $0.far($1) < 1 }
        /// To the steps there are by then: Auto may have searched while a frame was drawn.
        func step(_ new: Corners) {
            dragged = nil
            note = nil
            steps[page.id, default: []].append(new.turned((360 - page.turn) % 360, in: size))
        }
        return VStack(spacing: 0) {
            PagesDrawn(page: whole, pictures: model.pictures, edge: 1600) { seen, picture in
                // Not the last page's picture under this page's frame.
                if let picture, seen == whole {
                    if isPreview { PagesCut(picture: picture, frame: frame.scaled(picture.size.width / size.width), label: "Page \(at + 1), cropped") } else {
                        CropFrame(picture: picture, corners: Binding { frame } set: { dragged = $0 }, label: "Page \(at + 1) with a frame", size: size) { if let dragged { step(dragged) } }
                    }
                } else { ProgressView() }
            }
            .id(page.id)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            PagesSteps(index: at, count: edit.pages.count) {
                (dragged, note) = (nil, nil)
                id = edit.pages[$0].id
            }
            Text(note ?? (!isStraight ? "This frame is tilted: the page is straightened and becomes a picture. Its text can't be selected any more."
                    : isWhole ? "Drag the corners or the sides." : "What is outside the frame is hidden, not deleted from the file."))
                .font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity).padding(.horizontal, 16).padding(.vertical, 8)
            Divider()
            PagesRow {
                PagesButton("Whole page", "arrow.up.left.and.arrow.down.right") { step(all) }.disabled(isWhole)
                PagesButton("Auto", "wand.and.stars") { search(whole, size, step) }.disabled(isSearching)
                PagesButton("Undo", "arrow.uturn.backward") { _ = steps[page.id]?.popLast() }.disabled(steps[page.id]?.isEmpty != false)
                if !isStraight { PagesButton("Straighten", "square") { step(Corners(frame.box)) } }
                PagesButton(isPreview ? "Frame" : "Preview", isPreview ? "crop" : "eye") { isPreview.toggle() }
            }
        }
    }

    /// The edges of a sheet on the page.
    private func search(_ page: PagesPage, _ size: CGSize, _ step: @escaping (Corners) -> Void) {
        isSearching = true
        Task {
            defer { isSearching = false }
            guard let image = await model.pictures.of(page, 1600)?.cgImage else { return }
            let found = try? await aside { PaperFinder.find(image) }
            if let found { step(found.scaled(size.width / CGFloat(image.width))) } else if id == page.id { note = "No edges of a sheet were found. Drag the frame by hand." }
        }
    }
}

/// What lies in the frame, as it will be. [frame] is in the picture's pixels.
private struct PagesCut: View {
    var picture: UIImage
    var frame: Corners
    var label: String
    @StateObject private var zoom = Zoom()
    @State private var cut: UIImage?

    var body: some View {
        ZStack { if let cut { ZoomPicture(picture: cut, label: label, zoom: zoom, margin: 16) } else { ProgressView() } }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .task(id: frame) {
                guard let image = picture.cgImage, let new = try? await aside({ image.straightened(frame) }) else { return }
                cut = UIImage(cgImage: new)
            }
    }
}
