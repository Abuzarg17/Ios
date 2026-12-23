import SwiftUI

/// Which page shows large.
struct ReceiptLarge: Identifiable {
    var page: Int
    var id: Int { page }
}

/// A sentence with what can be done about it.
struct ReceiptNote: View {
    var text: String
    var action: String
    var run: () -> Void

    var body: some View {
        Card {
            HStack(spacing: 12) {
                Text(text).font(.subheadline)
                Spacer(minLength: 0)
                Button(action, action: run).font(.subheadline.weight(.semibold)).frame(minHeight: 44)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 4)
        }
    }
}

/// A page, drawn when it shows.
struct ReceiptPicture: View {
    var model: ReceiptModel
    var page: Int
    var edge: Int
    @State private var picture: UIImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            Color.clear
            if let picture { Image(uiImage: picture).resizable().scaledToFit() } else if failed {
                Text("This page can't be shown.").font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
            } else { ProgressView() }
        }
        .task(id: page) {
            (picture, failed) = (nil, false)
            let drawn = await model.image(page, edge).map { UIImage(cgImage: $0) }
            // Another page shows by now.
            guard !Task.isCancelled else { return }
            (picture, failed) = (drawn, drawn == nil)
        }
    }
}

/// The receipt itself, large, to compare it with what was read.
struct ReceiptPageSheet: View {
    var model: ReceiptModel
    var page: Int
    @StateObject private var zoom = Zoom()
    @State private var picture: UIImage?
    @State private var failed = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ZStack {
                Color.page.ignoresSafeArea()
                if let picture { ZoomPicture(picture: picture, label: "Receipt", zoom: zoom, margin: 16) {} } else if failed {
                    Text("This page can't be shown.").foregroundStyle(.secondary)
                } else { ProgressView() }
            }
            .navigationTitle(model.pages == 1 ? model.title : "Page \(page + 1)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .task {
                picture = await model.image(page, 2400).map { UIImage(cgImage: $0) }
                failed = picture == nil && !Task.isCancelled
            }
        }
        .themedPresentation()
    }
}

/// The receipt whose data shows, and the way to the next one.
struct ReceiptPager: View {
    @ObservedObject var model: ReceiptModel
    var page: Int
    var editing: Bool
    var onOpen: () -> Void

    var body: some View {
        let count = model.receipts.count
        Card {
            Button(action: onOpen) {
                HStack(spacing: 14) {
                    ReceiptPicture(model: model, page: page, edge: 200).frame(width: 40, height: 50).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(model.title).lineLimit(2)
                        Text(model.pages > 1 ? "Page \(page + 1) · tap to see it" : "Tap to see the receipt").font(.footnote).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                }
                .padding(16)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if count > 1, !editing {
                Divider().padding(.leading, 16)
                HStack {
                    Button { model.turn(-1) } label: { Image(systemName: "chevron.backward").frame(width: 56, height: 44) }.disabled(model.at == 0).accessibilityLabel("Previous receipt")
                    Spacer(minLength: 0)
                    Text("\(model.at + 1) / \(count)").font(.subheadline.weight(.semibold)).monospacedDigit().accessibilityLabel("Receipt \(model.at + 1) of \(count)")
                    Spacer(minLength: 0)
                    Button { model.turn(1) } label: { Image(systemName: "chevron.forward").frame(width: 56, height: 44) }.disabled(model.at >= count - 1).accessibilityLabel("Next receipt")
                }
            }
        }
    }
}

/// A group of values as they were read; a missing one is a dash.
struct ReceiptValues: View {
    var section: ReceiptSection
    var receipt: Receipt
    @Environment(\.dynamicTypeSize) private var typeSize
    private static let none = "—"

    var body: some View {
        Card {
            if section == .units { units }
            ForEach(Array(section.fields.enumerated()), id: \.element) { i, field in
                if i > 0 || section == .units { Divider().padding(.leading, 16) }
                value(field)
            }
        }
    }

    private func value(_ field: ReceiptField) -> some View {
        let text = receipt[field].isEmpty ? Self.none : receipt[field], strong: Font.Weight = field == .total ? .bold : .regular, end = section == .units
        let name = Text(field.title).font(.subheadline.weight(strong)).foregroundStyle(.secondary)
        let shown = Text(text).fontWeight(strong).textSelection(.enabled)
        return VStack(alignment: .leading, spacing: 8) {
            if typeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 2) {
                    name
                    shown
                }
            } else {
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    name.frame(width: 128, alignment: .leading)
                    shown.multilineTextAlignment(end ? .trailing : .leading).frame(maxWidth: .infinity, alignment: end ? .trailing : .leading)
                }
            }
            if let doubt = receipt.doubt(field) { Label(doubt, systemImage: "info.circle").font(.footnote).foregroundStyle(.secondary) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .accessibilityElement(children: .combine)
    }

    /// The items as a table, with the subtotal below their prices.
    @ViewBuilder
    private var units: some View {
        line("Unit name", "N°", "Unit price", head: true)
        ForEach(Array((receipt.items.isEmpty ? [ReceiptItem()] : receipt.items).enumerated()), id: \.offset) { _, item in
            Divider().padding(.leading, 16)
            line(item.name, item.quantity, item.price)
        }
    }

    private func line(_ name: String, _ quantity: String, _ price: String, head: Bool = false) -> some View {
        func cell(_ text: String, _ side: Alignment = .leading) -> some View {
            Text(text.isEmpty ? Self.none : text)
                .font(head ? .footnote : .subheadline)
                .foregroundStyle(head ? .secondary : .primary)
                .multilineTextAlignment(side == .trailing ? .trailing : .leading)
        }
        return Group {
            if typeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 2) {
                    cell(name)
                    HStack(alignment: .firstTextBaseline) {
                        cell(quantity)
                        Spacer(minLength: 12)
                        cell(price, .trailing)
                    }
                }
            } else {
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    cell(name).frame(maxWidth: .infinity, alignment: .leading)
                    cell(quantity, .trailing).frame(width: 56, alignment: .trailing)
                    cell(price, .trailing).frame(width: 96, alignment: .trailing)
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .accessibilityElement(children: .combine)
    }
}

/// The same group to be edited.
struct ReceiptFields: View {
    var section: ReceiptSection
    @Binding var receipt: Receipt

    var body: some View {
        if section == .units {
            ForEach(receipt.items.indices, id: \.self) { i in
                Card {
                    field("Unit name", item(i, \.name))
                    Divider().padding(.leading, 16)
                    HStack(alignment: .top, spacing: 0) {
                        field("N°", item(i, \.quantity)).frame(maxWidth: 130)
                        Divider()
                        field("Unit price", item(i, \.price))
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityLabel("Unit \(i + 1)")
            }
            Button { receipt.items.append(ReceiptItem()) } label: { Label("Add a unit", systemImage: "plus").frame(minHeight: 44) }
        }
        Card {
            ForEach(Array(section.fields.enumerated()), id: \.element) { i, f in
                if i > 0 { Divider().padding(.leading, 16) }
                field(f.title, Binding(get: { receipt[f] }, set: { receipt[f] = $0 }))
            }
        }
    }

    private func item(_ i: Int, _ part: WritableKeyPath<ReceiptItem, String>) -> Binding<String> {
        Binding(get: { receipt.items.indices.contains(i) ? receipt.items[i][keyPath: part] : "" }, set: { if receipt.items.indices.contains(i) { receipt.items[i][keyPath: part] = $0 } })
    }

    private func field(_ title: String, _ text: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.footnote).foregroundStyle(.secondary).accessibilityHidden(true)
            TextField("", text: text, axis: .vertical).autocorrectionDisabled().accessibilityLabel(title)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
