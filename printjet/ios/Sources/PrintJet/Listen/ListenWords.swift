import PDFKit
import SwiftUI

/**
 The text that is read, with the sentence of the moment marked and kept in sight. A tap on a sentence
 goes there; with VoiceOver, a double tap on a paragraph. Whoever scrolls wants to look at something
 else: then it [follows] no more. UIKit's text view knows where in the text a finger is, and where a
 sentence stands; SwiftUI's Text doesn't.
 */
struct ListenWords: UIViewRepresentable {
    var script: ListenScript
    /// Writes "Page 2" above the first paragraph of a page.
    var numbered: Bool
    var sentence: ListenSentence?
    @Binding var follows: Bool
    var onPlace: (Int) -> Void

    func makeUIView(context: Context) -> ListenTextView {
        let view = ListenTextView()
        view.delegate = context.coordinator
        return view
    }

    func updateUIView(_ view: ListenTextView, context: Context) {
        view.onPlace = { place in
            follows = true
            onPlace(place)
        }
        view.onScroll = { if follows { follows = false } }
        // Read here, so that another text size draws it anew.
        view.show(script, numbered: numbered, size: context.environment.dynamicTypeSize)
        view.mark(sentence, follow: follows)
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        func scrollViewWillBeginDragging(_ scrollView: UIScrollView) { (scrollView as? ListenTextView)?.onScroll() }

        func scrollViewShouldScrollToTop(_ scrollView: UIScrollView) -> Bool {
            (scrollView as? ListenTextView)?.onScroll()
            return true
        }
    }
}

final class ListenTextView: UITextView {
    var onPlace: (Int) -> Void = { _ in }
    var onScroll: () -> Void = {}

    /// Nothing else holds it for sure.
    private let storage = NSTextStorage()
    private var script: ListenScript?
    private var size: DynamicTypeSize?
    /// Where each paragraph begins in what is shown: the page numbers stand between them.
    private var starts: [Int] = []
    private var marked: ListenSentence?
    private var follows = true
    private var laidOut = CGSize.zero

    init() {
        // The older text system: it tells exact places anywhere in a long text.
        let layout = NSLayoutManager(), container = NSTextContainer(size: CGSize(width: 0, height: CGFloat.greatestFiniteMagnitude))
        container.widthTracksTextView = true
        layout.addTextContainer(container)
        storage.addLayoutManager(layout)
        super.init(frame: .zero, textContainer: container)
        isEditable = false
        isSelectable = false
        backgroundColor = .clear
        alwaysBounceVertical = true
        // Its paragraphs are, one by one.
        isAccessibilityElement = false
        addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(tapped)))
    }

    required init?(coder: NSCoder) { fatalError("made in code") }

    // MARK: - The text

    func show(_ new: ListenScript, numbered: Bool, size: DynamicTypeSize) {
        if new === script, size == self.size { return }
        script = new
        self.size = size
        marked = nil
        starts = []
        let all = NSMutableAttributedString()
        func style(right: Bool, after: CGFloat) -> NSParagraphStyle {
            let style = NSMutableParagraphStyle()
            style.baseWritingDirection = right ? .rightToLeft : .leftToRight
            style.alignment = right ? .right : .left
            style.lineHeightMultiple = 1.2
            style.paragraphSpacing = after
            return style
        }
        let small = UIFont.preferredFont(forTextStyle: .footnote), normal = UIFont.preferredFont(forTextStyle: .body)
        for (i, sentences) in new.paragraphs.enumerated() {
            guard let first = sentences.first, let last = sentences.last else { continue }
            if numbered, i == 0 || new.paragraphs[i - 1].first?.page != first.page {
                all.append(NSAttributedString(string: "Page \(first.page + 1)\n", attributes: [.font: small, .foregroundColor: UIColor.secondaryLabel, .paragraphStyle: style(right: false, after: 4)]))
            }
            starts.append(all.length)
            let words = new.words(first.start, last.end)
            all.append(NSAttributedString(string: words + "\n", attributes: [.font: normal, .foregroundColor: UIColor.label, .paragraphStyle: style(right: words.isRightToLeft, after: 12)]))
        }
        // All lines of a book at once would take seconds; those of a few pages take none, and then every place is exact.
        layoutManager.allowsNonContiguousLayout = all.length > 100_000
        textStorage.setAttributedString(all)
        accessibilityElements = new.paragraphs.indices.map { ListenParagraph(self, $0) }
    }

    /// Where [sentence] stands in what is shown.
    func range(_ sentence: ListenSentence) -> NSRange? {
        guard let script, starts.indices.contains(sentence.paragraph) else { return nil }
        return NSRange(location: starts[sentence.paragraph] + sentence.start - script.paragraphs[sentence.paragraph][0].start, length: sentence.end - sentence.start)
    }

    func mark(_ sentence: ListenSentence?, follow: Bool) {
        let changed = sentence != marked
        if changed {
            if let old = marked.flatMap(range) { textStorage.removeAttribute(.backgroundColor, range: old) }
            if let new = sentence.flatMap(range) { textStorage.addAttribute(.backgroundColor, value: tintColor.withAlphaComponent(0.22), range: new) }
            marked = sentence
        }
        if follow, changed || !follows { toMark() }
        follows = follow
    }

    override func tintColorDidChange() {
        super.tintColorDidChange()
        if let now = marked.flatMap(range) { textStorage.addAttribute(.backgroundColor, value: tintColor.withAlphaComponent(0.22), range: now) }
    }

    // MARK: - Places

    /// What part of the view [range] takes.
    func frame(of range: NSRange) -> CGRect {
        layoutManager.boundingRect(forGlyphRange: layoutManager.glyphRange(forCharacterRange: range, actualCharacterRange: nil), in: textContainer)
            .offsetBy(dx: textContainerInset.left, dy: textContainerInset.top)
    }

    /// Scrolls to the marked sentence if it isn't well in sight.
    private func toMark(animated: Bool = true) {
        guard bounds.height > 0, let range = marked.flatMap(range) else { return }
        let place = frame(of: range), top = contentOffset.y
        if place.minY >= top, place.maxY <= top + bounds.height * 0.8 { return }
        let lowest = max(0, contentSize.height - bounds.height)
        setContentOffset(CGPoint(x: 0, y: min(max(0, place.minY - bounds.height * 0.2), lowest)), animated: animated && window != nil && !UIAccessibility.isReduceMotionEnabled)
    }

    override func layoutSubviews() {
        // Lines of a comfortable length, also on an iPad.
        let side = max(16, (bounds.width - 680) / 2)
        if textContainerInset.left != side { textContainerInset = UIEdgeInsets(top: 12, left: side, bottom: 72, right: side) }
        super.layoutSubviews()
        // Turned, or shown for the first time: the lines are other ones now.
        if laidOut != bounds.size {
            laidOut = bounds.size
            if follows { DispatchQueue.main.async { MainActor.assumeIsolated { self.toMark(animated: false) } } }
        }
    }

    @objc private func tapped(_ tap: UITapGestureRecognizer) {
        if let sentence = sentence(at: tap.location(in: self)) { onPlace(sentence.start) }
    }

    /// The one a finger is on, or beside.
    func sentence(at: CGPoint) -> ListenSentence? {
        guard let script, !starts.isEmpty else { return nil }
        let place = layoutManager.characterIndex(for: CGPoint(x: at.x - textContainerInset.left, y: at.y - textContainerInset.top), in: textContainer, fractionOfDistanceBetweenInsertionPoints: nil)
        var paragraph = max(0, (starts.firstIndex { $0 > place } ?? starts.count) - 1)
        // Between two paragraphs stands only the number of the next one's page.
        if place > starts[paragraph] + words(of: paragraph).utf16.count, paragraph + 1 < starts.count { paragraph += 1 }
        let sentences = script.paragraphs[paragraph]
        // Beside the last word is still this paragraph.
        let inText = min(sentences[0].start + max(0, place - starts[paragraph]), sentences[sentences.count - 1].end - 1)
        return script.sentences[script.sentence(at: inText)]
    }

    // MARK: - VoiceOver

    override func accessibilityScroll(_ direction: UIAccessibilityScrollDirection) -> Bool {
        onScroll()
        return super.accessibilityScroll(direction)
    }

    fileprivate func words(of paragraph: Int) -> String {
        guard let script, script.paragraphs.indices.contains(paragraph) else { return "" }
        return script.words(script.paragraphs[paragraph][0].start, script.paragraphs[paragraph].last?.end ?? 0)
    }

    fileprivate func frame(of paragraph: Int) -> CGRect {
        guard starts.indices.contains(paragraph) else { return .zero }
        return UIAccessibility.convertToScreenCoordinates(frame(of: NSRange(location: starts[paragraph], length: words(of: paragraph).utf16.count)), in: self)
    }

    fileprivate func read(from paragraph: Int) {
        if let script, script.paragraphs.indices.contains(paragraph) { onPlace(script.paragraphs[paragraph][0].start) }
    }
}

/// A paragraph, for VoiceOver.
private final class ListenParagraph: UIAccessibilityElement {
    private weak var view: ListenTextView?
    private let number: Int

    init(_ view: ListenTextView, _ number: Int) {
        self.view = view
        self.number = number
        super.init(accessibilityContainer: view)
        accessibilityHint = "Reads aloud from here."
    }

    override var accessibilityLabel: String? {
        get { view?.words(of: number) }
        set {}
    }

    override var accessibilityFrame: CGRect {
        get { view?.frame(of: number) ?? .zero }
        set {}
    }

    override func accessibilityActivate() -> Bool {
        view?.read(from: number)
        return true
    }
}

/// The pages as they look, to enlarge with two fingers; [page], the one that is read, comes into sight by itself.
struct ListenPdf: UIViewRepresentable {
    var pdf: PDFDocument
    var page: Int?

    func makeUIView(context: Context) -> ListenPdfView {
        let view = ListenPdfView()
        view.displayMode = .singlePageContinuous
        view.autoScales = true
        view.backgroundColor = .clear
        view.document = pdf
        return view
    }

    func updateUIView(_ view: ListenPdfView, context: Context) {
        guard let page, page != context.coordinator.page else { return }
        context.coordinator.page = page
        if let there = pdf.page(at: page) { view.show(there) }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator { var page: Int? }
}

final class ListenPdfView: PDFView {
    /// The page to begin at: PDFKit goes nowhere before it knows how large the view is.
    private var first: PDFPage?
    private var isLaidOut = false

    func show(_ page: PDFPage) {
        // Not under the fingers of somebody who looks at something closely.
        if !isLaidOut { first = page } else if scaleFactor <= scaleFactorForSizeToFit * 1.05 { go(to: page) }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard !isLaidOut, bounds.width > 0 else { return }
        // After PDFKit has laid out its pages.
        Task { @MainActor [weak self] in
            guard let self, !isLaidOut else { return }
            isLaidOut = true
            if let first { go(to: first) }
            first = nil
        }
    }
}

/// A picture that is read, to enlarge with two fingers.
struct ListenPicture: View {
    var file: ToolFile
    @StateObject private var zoom = Zoom()
    @State private var picture: UIImage?

    var body: some View {
        Group {
            if let picture { ZoomPicture(picture: picture, label: file.name, zoom: zoom) } else { ProgressView() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task { picture = try? await aside { ScanImaging.load(file.url, maxPixels: 2400).map { UIImage(cgImage: $0) } } }
    }
}
