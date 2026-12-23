import SwiftUI
import UIKit

/// The crop of all pages, one after the other, saved together.
struct ScanCropView: View {
    @ObservedObject var model: DocScanModel
    /// Cancel was tapped: with changes it is asked first.
    var cancel: () -> Void

    var body: some View {
        if let crop = model.crop, let page = crop.current { content(crop, page) }
    }

    private func content(_ crop: ScanCrop, _ page: ScanCrop.Page) -> some View {
        let at = crop.pages.firstIndex(of: page) ?? 0
        return VStack(spacing: 0) {
            Group {
                if crop.preview { ScanPageView(page: crop.cropped(page), edge: 1800, label: "Page \(at + 1) as it will be") } else {
                    ScanCropPicture(page: page, corners: Binding(get: { model.crop?.corners(page) ?? page.whole }, set: { model.crop?.drag(page, $0) })) { model.crop?.letGo(page) }
                        .id(page.id)
                }
            }
            .padding(8)
            .overlay(alignment: .top) { notes(crop, page) }
            // A search goes on with the frame it began with.
            .disabled(model.isBusy)
            pages(crop, page, at)
            Toggle(isOn: Binding(get: { crop.flattens(page) }, set: { model.flatten(page, $0) })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Flatten curves")
                    Text("For books, and folded or rolled paper").font(.footnote).foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 16)
            .frame(minHeight: 52)
            .disabled(model.isBusy)
            HStack(spacing: 4) {
                button("Expand", "arrow.up.left.and.arrow.down.right", off: crop.preview || crop.last(page) == .expand || crop.corners(page) == page.whole) { model.crop?.expand(page) }
                button("Auto", "viewfinder", off: crop.preview || crop.last(page) == .auto) { model.autoCrop([page], offers: true) }
                button("Undo", "arrow.uturn.backward", off: crop.preview || !crop.canUndo(page)) { model.crop?.undo(page) }
                button(crop.preview ? "Frame" : "Preview", crop.preview ? "crop" : "eye", off: false) { model.previewCrop(page, !crop.preview) }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 4)
            .disabled(model.isBusy)
        }
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("Cancel", action: cancel) }
            ToolbarItem(placement: .confirmationAction) { Button("Done") { model.saveCrop() }.disabled(model.isBusy) }
        }
    }

    private func pages(_ crop: ScanCrop, _ page: ScanCrop.Page, _ at: Int) -> some View {
        HStack {
            if crop.pages.count > 1 { step("Previous page", "chevron.left", crop.pages[max(0, at - 1)], off: at == 0) }
            Text("Page \(at + 1) of \(crop.pages.count)").font(.subheadline.weight(.semibold)).monospacedDigit().foregroundStyle(.secondary).frame(maxWidth: .infinity)
            if crop.pages.count > 1 { step("Next page", "chevron.right", crop.pages[min(crop.pages.count - 1, at + 1)], off: at == crop.pages.count - 1) }
        }
        .frame(minHeight: 44)
        .padding(.horizontal, 16)
    }

    private func step(_ title: String, _ symbol: String, _ to: ScanCrop.Page, off: Bool) -> some View {
        Button {
            model.crop?.preview = false
            model.crop?.at = to.id
        } label: { Image(systemName: symbol).font(.body.weight(.semibold)).frame(width: 44, height: 44) }
            .disabled(off || model.isBusy)
            .accessibilityLabel(title)
    }

    private func button(_ title: String, _ symbol: String, off: Bool, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { BarLabel(title: title, symbol: symbol) }.disabled(off)
    }

    private func notes(_ crop: ScanCrop, _ page: ScanCrop.Page) -> some View {
        VStack(spacing: 8) {
            if let busy = model.busy {
                HStack(spacing: 12) {
                    ProgressView()
                    Text("\(busy)…").font(.subheadline.weight(.semibold))
                }
                .padding(.horizontal, 16)
                .frame(minHeight: 44)
                .background(.regularMaterial, in: Capsule())
            } else if let message = model.message { ScanNote(message) { model.message = nil } } else if crop.notFound.contains(page.id), !crop.preview, !crop.canUndo(page) {
                ScanNote("The edges of the paper weren't found. Drag the corners to them.") { model.crop?.notFound.remove(page.id) }
            } else if let offer = crop.offer, !crop.preview {
                Button { model.cropAll() } label: { Label(offer.by == .expand ? "Expand all pages" : "Auto on all pages", systemImage: "square.on.square").frame(minHeight: 28) }
                    .buttonStyle(.borderedProminent)
                    .buttonBorderShape(.capsule)
            }
        }
        .padding(8)
    }
}

/// The whole picture of a page, upright, with the frame.
private struct ScanCropPicture: View {
    var page: ScanCrop.Page
    @Binding var corners: Corners
    var onDone: () -> Void
    @State private var picture: UIImage?
    @State private var failed = false

    private var whole: DocScanPage { ScanImaging.bare(page.page).flattened(nil).with { ($0.corners, $0.size) = (nil, .original) } }

    var body: some View {
        ZStack {
            if let picture { CropFrame(picture: picture, corners: $corners, size: page.size, onDone: onDone) } else if failed {
                Text("The picture of this page can't be read.").font(.subheadline).foregroundStyle(.secondary)
            } else { ProgressView() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task {
            picture = await ScanImaging.preview(whole, edge: 1800)
            failed = picture == nil
        }
    }
}
