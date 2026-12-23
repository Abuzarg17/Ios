import SwiftUI
import UIKit

/// "Sheet 2 of 5 · back": which sheet side is showing, on the print screen and full screen.
enum SheetLabel {
    static func text(_ index: Int, of count: Int, twoSided: Bool) -> String {
        let i = max(0, min(index, count - 1))
        if twoSided {
            return "Sheet \(i / 2 + 1) of \((count + 1) / 2) · \(i % 2 == 0 ? "front" : "back")"
        }
        return "Sheet \(i + 1) of \(count)"
    }
}

/**
 The print screen's sheets full screen, drawn by the same code as the preview and the job, so
 what you zoom into is what prints: swipe between sheet sides (front and back when two-sided),
 pinch up to 5×, double-tap to zoom in 2.5× where you tapped or back out, drag around when
 zoomed, swipe down or Done to close.

 Pages and zooming are UIKit (UIPageViewController, a UIScrollView per sheet), which handles
 pinch, pan and paging together reliably; pages turn only while the sheet is at fit. The sheet
 on screen is drawn again at 2400 px (4096 px once zoomed past about 2.5×) off the main thread;
 the others show the preview's own picture, so at most one large sheet is held at a time.
 */
struct SheetViewer: View {
    let doc: PrintDocument
    let faces: [Face]
    let options: PrintOptions
    let twoSided: Bool
    /// The sheet side showing; the print screen's preview follows it.
    @Binding var index: Int
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            SheetPages(doc: doc, faces: faces, options: options, twoSided: twoSided, index: $index,
                       onClose: { dismiss() })
                .ignoresSafeArea()
                .background(Color.black.ignoresSafeArea())
                .navigationTitle(SheetLabel.text(index, of: faces.count, twoSided: twoSided))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { dismiss() }
                    }
                }
                // Black in light and dark mode, with a light status bar: pages stay white on it.
                .toolbarBackground(Color.black, for: .navigationBar)
                .toolbarBackground(.visible, for: .navigationBar)
                .toolbarColorScheme(.dark, for: .navigationBar)
        }
        .environment(\.colorScheme, .dark)
        // VoiceOver's escape (two-finger scrub) closes, like Done.
        .accessibilityAction(.escape) { dismiss() }
    }
}

private struct SheetPages: UIViewControllerRepresentable {
    let doc: PrintDocument
    let faces: [Face]
    let options: PrintOptions
    let twoSided: Bool
    @Binding var index: Int
    var onClose: () -> Void

    func makeUIViewController(context: Context) -> SheetPagesController {
        let labels = faces.indices.map { SheetLabel.text($0, of: faces.count, twoSided: twoSided) }
        let controller = SheetPagesController(doc: doc, faces: faces, options: options, labels: labels,
                                              start: min(max(0, index), max(0, faces.count - 1)))
        let index = $index
        controller.onIndex = { index.wrappedValue = $0 }
        controller.onClose = onClose
        return controller
    }

    func updateUIViewController(_ controller: SheetPagesController, context: Context) {}
}

/// The sheet sides side by side, a page each; a swipe down at fit closes.
final class SheetPagesController: UIViewController, UIPageViewControllerDataSource, UIPageViewControllerDelegate,
                                  UIGestureRecognizerDelegate {
    private let doc: PrintDocument
    private let faces: [Face]
    private let options: PrintOptions
    private let labels: [String]
    private let pages = UIPageViewController(transitionStyle: .scroll, navigationOrientation: .horizontal,
                                             options: [.interPageSpacing: 20])
    private var index: Int
    var onIndex: ((Int) -> Void)?
    var onClose: (() -> Void)?

    init(doc: PrintDocument, faces: [Face], options: PrintOptions, labels: [String], start: Int) {
        self.doc = doc
        self.faces = faces
        self.options = options
        self.labels = labels
        index = start
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    private var current: ZoomSheetController? { pages.viewControllers?.first as? ZoomSheetController }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        addChild(pages)
        pages.view.frame = view.bounds
        pages.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        pages.view.backgroundColor = .black
        view.addSubview(pages.view)
        pages.didMove(toParent: self)
        pages.dataSource = self
        pages.delegate = self
        if !faces.isEmpty {
            pages.setViewControllers([page(index)], direction: .forward, animated: false)
        }
        let close = UIPanGestureRecognizer(target: self, action: #selector(swipeDown(_:)))
        close.delegate = self
        view.addGestureRecognizer(close)
    }

    override func viewSafeAreaInsetsDidChange() {
        super.viewSafeAreaInsetsDidChange()
        // The bars and the home indicator: a sheet at fit sits between them.
        for case let page as ZoomSheetController in pages.viewControllers ?? [] { page.insets = view.safeAreaInsets }
    }

    private func page(_ i: Int) -> ZoomSheetController {
        let page = ZoomSheetController(doc: doc, face: faces[i], options: options, index: i, label: labels[i])
        page.insets = view.safeAreaInsets
        page.onZoom = { [weak self] zoomed in self?.zoomChanged(zoomed, page: i) }
        page.actions = [
            UIAccessibilityCustomAction(name: "Next sheet") { [weak self] _ in self?.go(by: 1) ?? false },
            UIAccessibilityCustomAction(name: "Previous sheet") { [weak self] _ in self?.go(by: -1) ?? false },
        ]
        if DemoMode.screen == "viewer-zoomed", i == index { page.demoZoom = CGPoint(x: 0.84, y: 0.24) }
        return page
    }

    private func zoomChanged(_ zoomed: Bool, page i: Int) {
        guard i == current?.index else { return }
        // Zoomed in, a swipe moves around the sheet; the next sheet comes only at fit.
        pages.dataSource = zoomed ? nil : self
    }

    /// VoiceOver's escape (two-finger Z) closes the viewer; focus is in these UIKit views.
    override func accessibilityPerformEscape() -> Bool {
        onClose?()
        return true
    }

    /// VoiceOver's Next and Previous sheet.
    private func go(by step: Int) -> Bool {
        let next = index + step
        guard faces.indices.contains(next) else { return false }
        pages.setViewControllers([page(next)], direction: step > 0 ? .forward : .reverse, animated: true) { [weak self] _ in
            self?.arrived()
        }
        return true
    }

    private func arrived() {
        guard let page = current else { return }
        index = page.index
        onIndex?(index)
        // Arriving by VoiceOver's Next/Previous from a zoomed sheet: swiping comes back at fit.
        pages.dataSource = page.isZoomed ? nil : self
        UIAccessibility.post(notification: .pageScrolled, argument: page.label)
    }

    // MARK: Pages

    func pageViewController(_ pvc: UIPageViewController, viewControllerBefore vc: UIViewController) -> UIViewController? {
        guard let i = (vc as? ZoomSheetController)?.index, i > 0 else { return nil }
        return page(i - 1)
    }

    func pageViewController(_ pvc: UIPageViewController, viewControllerAfter vc: UIViewController) -> UIViewController? {
        guard let i = (vc as? ZoomSheetController)?.index, i + 1 < faces.count else { return nil }
        return page(i + 1)
    }

    func pageViewController(_ pvc: UIPageViewController, didFinishAnimating finished: Bool,
                            previousViewControllers: [UIViewController], transitionCompleted completed: Bool) {
        if completed { arrived() }
    }

    // MARK: Swipe down to close

    func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
        guard let pan = g as? UIPanGestureRecognizer, current?.isZoomed == false else { return false }
        let v = pan.velocity(in: view)
        return v.y > 0 && v.y > abs(v.x) * 1.5
    }

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }

    @objc private func swipeDown(_ pan: UIPanGestureRecognizer) {
        guard let sheet = current?.view else { return }
        let t = pan.translation(in: view)
        switch pan.state {
        case .began:
            // No page turning while the sheet is being pulled down.
            pages.dataSource = nil
        case .changed:
            let y = max(0, t.y)
            let shrink = 1 - min(y / max(view.bounds.height, 1), 1) * 0.3
            sheet.transform = CGAffineTransform(translationX: t.x * 0.4, y: y).scaledBy(x: shrink, y: shrink)
        case .ended where t.y > 120 || pan.velocity(in: view).y > 900:
            onClose?()
        default:
            pages.dataSource = self
            UIView.animate(withDuration: 0.25, delay: 0, usingSpringWithDamping: 0.85, initialSpringVelocity: 0) {
                sheet.transform = .identity
            }
        }
    }
}

/// One sheet side that zooms: the preview's picture at once, a sharp one drawn for the screen.
final class ZoomSheetController: UIViewController, UIScrollViewDelegate {
    let index: Int
    let label: String
    private let doc: PrintDocument
    private let face: Face
    private let options: PrintOptions
    private let scroll = UIScrollView()
    private let sheet = UIImageView()
    /// The preview's own picture (cached by PrintDocument), shown until the sharp one is drawn.
    private var thumbnail: UIImage?
    /// Long side in pixels of the sharp picture showing; 0 for the thumbnail.
    private var shown = 0
    private var drawing: Task<Void, Never>?
    private var drawingSize = 0
    /// The sheet's size at fit, in points.
    private var fitted = CGSize.zero
    private var laidOut = CGSize.zero
    private var wasZoomed = false
    var onZoom: ((Bool) -> Void)?
    /// VoiceOver's Next and Previous sheet, on the sheet.
    var actions: [UIAccessibilityCustomAction] = []
    /// Screenshot mode: zoom in at this point of the sheet (0…1) once it is shown.
    var demoZoom: CGPoint?
    /// Room taken by the bars and the home indicator.
    var insets = UIEdgeInsets.zero {
        didSet { if insets != oldValue, isViewLoaded { laidOut = .zero; view.setNeedsLayout() } }
    }

    /// Long sides drawn: about the screen's own pixels at fit, and more once zoomed in.
    private static let sharp = 2400, sharper = 4096

    var isZoomed: Bool { scroll.zoomScale > scroll.minimumZoomScale + 0.01 }

    init(doc: PrintDocument, face: Face, options: PrintOptions, index: Int, label: String) {
        self.doc = doc
        self.face = face
        self.options = options
        self.index = index
        self.label = label
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .clear
        scroll.frame = view.bounds
        scroll.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        scroll.delegate = self
        scroll.contentInsetAdjustmentBehavior = .never
        scroll.showsHorizontalScrollIndicator = false
        scroll.showsVerticalScrollIndicator = false
        scroll.minimumZoomScale = 1
        scroll.maximumZoomScale = 5
        scroll.decelerationRate = .fast
        // At fit there's nothing to drag: swipes go to the pages (and the swipe down).
        scroll.isScrollEnabled = false
        sheet.backgroundColor = .white
        sheet.contentMode = .scaleToFill
        sheet.isAccessibilityElement = true
        sheet.accessibilityLabel = label
        sheet.accessibilityTraits = .image
        sheet.accessibilityHint = "Pinch or double-tap to zoom. Swipe with three fingers for the next sheet."
        sheet.accessibilityCustomActions = actions
        scroll.addSubview(sheet)
        view.addSubview(scroll)

        let doubleTap = UITapGestureRecognizer(target: self, action: #selector(doubleTapped(_:)))
        doubleTap.numberOfTapsRequired = 2
        scroll.addGestureRecognizer(doubleTap)

        Task { @MainActor [weak self] in
            guard let self else { return }
            // The same picture the print screen shows (already drawn, so this is quick).
            let image = await doc.preview(face: face, options: options, width: 360)
            thumbnail = image
            if shown == 0 { sheet.image = image }
        }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        guard scroll.bounds.size != laidOut, scroll.bounds.width > 0 else { return }
        laidOut = scroll.bounds.size
        fit()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        draw(Self.sharp)
        if let point = demoZoom {
            demoZoom = nil
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .milliseconds(700))
                self?.zoom(at: point)
            }
        }
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        // Only the sheet on screen keeps a large picture.
        drawing?.cancel()
        drawing = nil
        drawingSize = 0
        if shown > 0 {
            shown = 0
            sheet.image = thumbnail
        }
    }

    override func didReceiveMemoryWarning() {
        super.didReceiveMemoryWarning()
        guard shown > Self.sharp else { return }
        shown = 0
        sheet.image = thumbnail
        if view.window != nil { draw(Self.sharp) }
    }

    /// The whole sheet between the bars, at zoom 1.
    private func fit() {
        let paper = options.paper.size
        let pad: CGFloat = 12
        let room = CGSize(width: scroll.bounds.width - insets.left - insets.right - 2 * pad,
                          height: scroll.bounds.height - insets.top - insets.bottom - 2 * pad)
        guard room.width > 0, room.height > 0 else { return }
        let scale = min(room.width / paper.width, room.height / paper.height)
        fitted = CGSize(width: (paper.width * scale).rounded(), height: (paper.height * scale).rounded())
        scroll.zoomScale = 1
        sheet.frame = CGRect(origin: .zero, size: fitted)
        scroll.contentSize = fitted
        center()
        scroll.contentOffset = CGPoint(x: -scroll.contentInset.left, y: -scroll.contentInset.top)
        zoomChanged()
    }

    /// Keeps a sheet smaller than the room in the middle of it; a larger one scrolls edge to edge.
    private func center() {
        let b = scroll.bounds.size, c = sheet.frame.size
        let h = max(0, (b.width - insets.left - insets.right - c.width) / 2)
        let v = max(0, (b.height - insets.top - insets.bottom - c.height) / 2)
        scroll.contentInset = UIEdgeInsets(top: insets.top + v, left: insets.left + h, bottom: insets.bottom + v, right: insets.right + h)
    }

    private func zoomChanged() {
        let zoomed = isZoomed
        scroll.isScrollEnabled = zoomed
        guard zoomed != wasZoomed else { return }
        wasZoomed = zoomed
        onZoom?(zoomed)
    }

    /// Zooms 2.5× in around [unit] (0…1 across the sheet), as a double tap there does.
    private func zoom(at unit: CGPoint) {
        zoomIn(around: CGPoint(x: unit.x * fitted.width, y: unit.y * fitted.height))
    }

    private func zoomIn(around p: CGPoint) {
        let scale: CGFloat = 2.5
        let w = scroll.bounds.width / scale, h = scroll.bounds.height / scale
        scroll.zoom(to: CGRect(x: p.x - w / 2, y: p.y - h / 2, width: w, height: h), animated: true)
    }

    @objc private func doubleTapped(_ tap: UITapGestureRecognizer) {
        if isZoomed {
            scroll.setZoomScale(1, animated: true)
        } else {
            // In sheet coordinates at zoom 1.
            zoomIn(around: tap.location(in: sheet))
        }
    }

    /// Draws the sheet at [longSide] pixels unless that (or more) is showing or on its way.
    private func draw(_ longSide: Int) {
        guard longSide > shown, longSide > drawingSize else { return }
        drawing?.cancel()
        drawingSize = longSide
        drawing = Task { @MainActor [weak self] in
            guard let self else { return }
            let image = await doc.sheetImage(face: face, options: options, longSide: longSide)
            guard !Task.isCancelled, let image, view.window != nil else { return }
            drawingSize = 0
            shown = longSide
            UIView.transition(with: sheet, duration: 0.15, options: .transitionCrossDissolve) { self.sheet.image = image }
        }
    }

    // MARK: UIScrollViewDelegate

    func viewForZooming(in scrollView: UIScrollView) -> UIView? { sheet }

    func scrollViewDidZoom(_ scrollView: UIScrollView) {
        center()
        zoomChanged()
    }

    func scrollViewDidEndZooming(_ scrollView: UIScrollView, with view: UIView?, atScale scale: CGFloat) {
        // Pixels the sheet now covers on screen: well past the 2400 px picture (and zoomed in
        // properly, not a small pinch), draw a sharper one.
        let needed = fitted.height * scale * (self.view.window?.screen.scale ?? 3)
        if scale >= 2.4 && needed > CGFloat(Self.sharp) * 1.1 { draw(Self.sharper) }
    }
}
