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
    @State private var isAsking = false
    @State private var typed = ""

    var body: some View {
        if count > 1 {
            HStack {
                button("Previous page", "chevron.left", page - 1)
                Button {
                    typed = ""
                    isAsking = true
                } label: { Text("Page \(page + 1) of \(count)").font(.subheadline.weight(.semibold)).monospacedDigit().frame(minHeight: 44) }
                    .accessibilityHint("Goes to another page")
                button("Next page", "chevron.right", page + 1)
            }
            .frame(maxWidth: .infinity)
            .alert("Go to page", isPresented: $isAsking) {
                TextField("1 to \(count)", text: $typed).keyboardType(.numberPad)
                Button("Go") { if let to = Int(typed) { onPage(min(count, max(1, to)) - 1) } }
                Button("Last page") { onPage(count - 1) }
                Button("Cancel", role: .cancel) {}
            }
        }
    }

    private func button(_ title: String, _ symbol: String, _ to: Int) -> some View {
        Button { onPage(to) } label: { Image(systemName: symbol).frame(width: 44, height: 44) }.accessibilityLabel(title).disabled(!(0..<count).contains(to))
    }
}

/// What a changed copy of a PDF can't keep.
struct PdfTraits: Equatable {
    var isSigned = false
    /// It opens only with a password, or its owner has forbidden something.
    var isLimited = false
    /// Files attached to it that are lost.
    var losesFiles = false
}

extension PageDrawing {
    func raw(_ doc: PDFDocument) throws -> PdfRaw { try PdfFile.raw(doc) }

    /// Read from the document itself: a copy without its password has lost these already.
    func traits(_ doc: PDFDocument) -> PdfTraits {
        var out = PdfTraits(isLimited: doc.isEncrypted)
        guard let root = doc.documentRef?.catalog else { return out }
        func dict(_ from: CGPDFDictionaryRef, _ key: String) -> CGPDFDictionaryRef? {
            var there: CGPDFDictionaryRef?
            return CGPDFDictionaryGetDictionary(from, key, &there) ? there : nil
        }
        func list(_ from: CGPDFDictionaryRef, _ key: String) -> [CGPDFDictionaryRef] {
            var all: CGPDFArrayRef?
            guard CGPDFDictionaryGetArray(from, key, &all), let all else { return [] }
            return (0..<CGPDFArrayGetCount(all)).compactMap { i in
                var one: CGPDFDictionaryRef?
                return CGPDFArrayGetDictionary(all, i, &one) ? one : nil
            }
        }
        func isSignature(_ field: CGPDFDictionaryRef) -> Bool {
            var kind: UnsafePointer<CChar>?
            guard CGPDFDictionaryGetName(field, "FT", &kind), let kind else { return false }
            return String(cString: kind) == "Sig" && dict(field, "V") != nil
        }
        // Fields may lie in one another, and in a broken file in a circle.
        var todo = dict(root, "AcroForm").map { list($0, "Fields") } ?? [], left = 20_000
        while let field = todo.popLast(), left > 0 {
            left -= 1
            if isSignature(field) {
                out.isSigned = true
                break
            }
            todo += list(field, "Kids")
        }
        // A copy has them if the file can be read as it is.
        out.losesFiles = dict(root, "Names").flatMap { dict($0, "EmbeddedFiles") } != nil && (try? PdfFile.asItIs(doc)) == nil
        return out
    }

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
     behind it. Each step may stop it, and tells how far it is.
     */
    static func drawnOn(_ doc: PDFDocument, _ name: String, _ added: String, job: ToolJob, _ draw: @escaping (PdfRaw, () throws -> Void) throws -> Void) async throws -> URL {
        let to = ToolFolder.new().appendingPathComponent(PdfNames.of(name, added) + ".pdf")
        // PDFKit draws a document, or copies it, for one at a time only.
        let from = try await PageDrawing.shared.raw(doc)
        try await aside {
            let count = from.pages().count
            var done = 0, told = 0.0
            func step() throws {
                try Task.checkCancellation()
                done += 1
                // How many things hang on the pages isn't known before: it comes near the end, but never says that it is there.
                let far = Double(done) / Double(done + count)
                guard far - told >= 0.01 else { return }
                told = far
                job.far(far)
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
    static func traits(_ doc: PDFDocument) async -> PdfTraits { await PageDrawing.shared.traits(doc) }
}
