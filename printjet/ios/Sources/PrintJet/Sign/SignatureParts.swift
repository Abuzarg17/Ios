import PDFKit
import SwiftUI

/// Ink, black on nothing, in its colour.
struct SignatureInk: View {
    var ink: UIImage
    var colour: Argb

    var body: some View { Image(uiImage: ink).renderingMode(.template).resizable().scaledToFit().foregroundStyle(colour.color) }
}

/// A saved signature, read when it shows; as large as its place allows.
struct SignaturePicture: View {
    var signature: Signature
    /// Instead of its own.
    var colour: Argb?
    @State private var ink: UIImage?

    var body: some View {
        ZStack { if let ink { SignatureInk(ink: ink, colour: colour ?? signature.color) } }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .task(id: signature.file) {
                let file = signature.file
                ink = try? await aside { UIImage(contentsOfFile: file.path(percentEncoded: false)) }
            }
    }
}

extension View {
    /// White paper with a thin edge, in light and in dark.
    func onSignaturePaper(_ radius: CGFloat = 16, chosen: Bool = false) -> some View {
        background(.white, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(chosen ? Color.brand : Color(uiColor: .separator), lineWidth: chosen ? 2 : 1).allowsHitTesting(false) }
    }
}

/// A slider with its name above, and what it is set to if there is a word for that.
struct SignatureSlider<Value: BinaryFloatingPoint>: View where Value.Stride: BinaryFloatingPoint {
    var label: String
    @Binding var value: Value
    var range: ClosedRange<Value>
    var shown: String?
    /// It is held, or let go.
    var onHold: (Bool) -> Void = { _ in }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(label)
                Spacer()
                if let shown { Text(shown).foregroundStyle(.secondary).monospacedDigit() }
            }
            .font(.subheadline)
            .accessibilityHidden(true)
            Slider(value: $value, in: range) { Text(label) } onEditingChanged: { onHold($0) }
                .accessibilityValue(shown ?? "\(Int(((value - range.lowerBound) / (range.upperBound - range.lowerBound) * 100).rounded()))%")
        }
    }
}

/// From page to page; nothing for a document of one page. [page] counts from 0.
struct SignaturePages: View {
    var page: Int
    var count: Int
    var onPage: (Int) -> Void

    var body: some View {
        if count > 1 {
            HStack {
                button("Previous page", "chevron.left", page - 1)
                Text("Page \(page + 1) of \(count)").font(.subheadline.weight(.semibold)).monospacedDigit()
                button("Next page", "chevron.right", page + 1)
            }
            .frame(maxWidth: .infinity)
        }
    }

    private func button(_ title: String, _ symbol: String, _ to: Int) -> some View {
        Button { onPage(to) } label: { Image(systemName: symbol).frame(width: 44, height: 44) }.accessibilityLabel(title).disabled(!(0..<count).contains(to))
    }
}

extension PageDrawing {
    /// The size of each page in points, as it is shown.
    func sizes(_ doc: PDFDocument) -> [CGSize] {
        (0..<doc.pageCount).map { i in
            guard let page = doc.page(at: i) else { return PageDrawing.a4 }
            let box = page.bounds(for: .cropBox).size
            if box.width <= 0 || box.height <= 0 { return PageDrawing.a4 }
            return page.rotation % 180 == 0 ? box : CGSize(width: box.height, height: box.width)
        }
    }

    private static let a4 = CGSize(width: 595, height: 842)
}

extension PdfFile {
    /**
     A copy of [doc] with all of its pages, which [draw] draws on, as a file named after [name] with [added]
     behind it. Both are told by a step for each page how far it is.
     */
    static func drawnOn(_ doc: PDFDocument, _ name: String, _ added: String, job: ToolJob, _ draw: @escaping (PdfRaw, () throws -> Void) throws -> Void) async throws -> URL {
        let to = ToolFolder.new().appendingPathComponent(PdfNames.of(name, added) + ".pdf")
        try await aside {
            let from = try raw(doc), count = from.pages().count
            var done = 0
            func step() throws {
                try Task.checkCancellation()
                done += 1
                job.far(min(1, Double(done) / Double(count * 2)))
            }
            do {
                let out = try PdfBinder.bind([from], (0..<count).map { PagePlan(page: $0) }, .first, step: step)
                try draw(out, step)
                try write(out, to: to)
            } catch is OddPdf { throw LibraryError("This PDF can't be changed. It may be damaged.") }
        }
        return to
    }

    /// Whether it is signed digitally, which no copy with something new on it can be.
    static func isSigned(_ doc: PDFDocument) async -> Bool { (try? await aside { try raw(doc).isSigned }) == true }
}
