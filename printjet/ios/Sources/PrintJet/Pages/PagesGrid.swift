import SwiftUI
import UIKit

/// The picture of a page once it is drawn. While a changed one is drawn, the last picture stays, with the page it shows.
struct PagesDrawn<Content: View>: View {
    var page: PagesPage
    var pictures: PagesPictures
    /// The pixels of its longer side.
    var edge: Int
    /// In a pager: this page is near the one that shows. The pictures of others are let go of.
    var isNear = true
    @ViewBuilder var content: (PagesPage, UIImage?) -> Content
    @State private var last: (page: PagesPage, picture: UIImage)?

    var body: some View {
        let there = isNear ? pictures.ready(page, edge) : nil
        content(there == nil ? last?.page ?? page : page, there ?? last?.picture)
            .task(id: isNear ? page : nil) { if !isNear { last = nil } else if let new = await pictures.of(page, edge) { last = (page, new) } }
    }
}

/// A page as it will be, with its number and the footer.
struct PagesPicture: View {
    var page: PagesPage
    /// Its place in the document, from 0.
    var index: Int
    var edit: PagesEdit
    var pictures: PagesPictures
    var edge: Int

    var body: some View {
        PagesDrawn(page: page, pictures: pictures, edge: edge) { seen, picture in
            let size = seen.shown
            ZStack {
                Color.white
                if let picture { Image(uiImage: picture).resizable() }
                PagesLines(page: size, lines: PagesSetter.phone.on(index, of: edit.pages.count, size, edit.numbers, edit.footer).lines)
            }
            .aspectRatio(size.width / size.height, contentMode: .fit)
            .overlay(Rectangle().strokeBorder(Color(uiColor: .separator), lineWidth: 0.5))
        }
    }
}

/// Numbers and footer over the picture of a page.
struct PagesLines: View {
    /// Its size as shown, in points.
    var page: PdfSize
    var lines: [PagesLine]

    var body: some View {
        Canvas { canvas, size in canvas.withCGContext { PagesLine.draw(lines, in: $0, scale: size.width / page.width) } }
            .accessibilityHidden(true)
    }
}

/// One page in the grid, with its number below and a mark if it is chosen.
private struct PagesTile: View {
    @ObservedObject var model: PagesModel
    var id: Int
    var onOpen: (Int) -> Void

    var body: some View {
        if let edit = model.edit, let at = edit.at(id) {
            let isOn = model.ticked.contains(id), shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
            VStack(spacing: 4) {
                PagesPicture(page: edit.pages[at], index: at, edit: edit, pictures: model.pictures, edge: 420)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .padding(6)
                    .background(isOn ? Color.brand.opacity(0.14) : Color.card, in: shape)
                    .overlay { if isOn { shape.strokeBorder(Color.brand, lineWidth: 2) } }
                    .overlay(alignment: .topTrailing) {
                        Image(systemName: isOn ? "checkmark.circle.fill" : "circle").symbolRenderingMode(.palette)
                            .foregroundStyle(isOn ? Color.white : Color(uiColor: .systemGray2), isOn ? Color.brand : .clear)
                            .font(.title3).background(.white, in: Circle()).padding(8)
                    }
                Text("\(at + 1)").font(.caption.weight(.semibold)).monospacedDigit().foregroundStyle(.secondary).dynamicTypeSize(...DynamicTypeSize.accessibility1)
            }
            .accessibilityElement()
            .accessibilityLabel("Page \(at + 1)")
            .accessibilityAddTraits(isOn ? [.isButton, .isSelected] : .isButton)
            .accessibilityAction { model.tap(id) }
            .accessibilityAction(named: "Open") { onOpen(id) }
            // VoiceOver can't drag. As on the finger, the chosen pages go along.
            .accessibilityActions { ForEach(PagesOrder.allCases) { way in Button(way.title) { way.move(id, in: model) } } }
        }
    }
}

/// Where pages can be put without dragging them.
enum PagesOrder: CaseIterable, Identifiable {
    case first, earlier, later, last

    var id: Self { self }

    var title: String {
        switch self {
        case .first: "To the start"
        case .earlier: "One place earlier"
        case .later: "One place later"
        case .last: "To the end"
        }
    }

    var symbol: String {
        switch self {
        case .first: "arrow.up.to.line"
        case .earlier: "arrow.up"
        case .later: "arrow.down"
        case .last: "arrow.down.to.line"
        }
    }

    @MainActor
    func move(_ ids: Set<Int>, in model: PagesModel) {
        guard let edit = model.edit else { return }
        let now = edit.before(ids)
        model.move(ids, to: self == .first ? 0 : self == .last ? edit.pages.count : max(0, now + (self == .earlier ? -1 : 1)))
    }

    @MainActor
    func move(_ id: Int, in model: PagesModel) { move(model.ticked.contains(id) ? model.ticked : [id], in: model) }
}

/**
 All pages, three to a row, to choose and to drag. It is a UICollectionView: SwiftUI's own dragging
 scrolls no list along and moves only one page at a time. A line shows between which pages the held
 ones go.
 */
struct PagesGrid: UIViewRepresentable {
    @ObservedObject var model: PagesModel
    @Binding var isDragging: Bool
    /// The first page to be seen.
    @Binding var top: Int?
    var onOpen: (Int) -> Void

    func makeCoordinator() -> Hand { Hand(self) }

    func makeUIView(context: Context) -> UICollectionView {
        let view = UICollectionView(frame: .zero, collectionViewLayout: Self.layout)
        view.backgroundColor = .clear
        view.alwaysBounceVertical = true
        view.contentInset = UIEdgeInsets(top: 8, left: 0, bottom: 16, right: 0)
        context.coordinator.serve(view)
        return view
    }

    func updateUIView(_ view: UICollectionView, context: Context) {
        context.coordinator.grid = self
        // SwiftUI's `disabled` alone doesn't stop a list of UIKit from being touched.
        view.allowsSelection = context.environment.isEnabled
        view.dragInteractionEnabled = context.environment.isEnabled
        context.coordinator.show()
        guard let look = model.look else { return }
        context.coordinator.scroll(to: look)
        Task { model.look = nil }
    }

    /// Room for an upright A4 page in each place, three in a row; more on an iPad.
    private static var layout: UICollectionViewLayout {
        UICollectionViewCompositionalLayout { _, around in
            let room = around.container.effectiveContentSize.width - 20, across = max(3, Int(room / 190)), width = room / CGFloat(across)
            let item = NSCollectionLayoutItem(layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1 / CGFloat(across)), heightDimension: .fractionalHeight(1)))
            item.contentInsets = NSDirectionalEdgeInsets(top: 6, leading: 6, bottom: 6, trailing: 6)
            let text = UIFont.preferredFont(forTextStyle: .caption1).lineHeight
            let row = NSCollectionLayoutGroup.horizontal(layoutSize: NSCollectionLayoutSize(widthDimension: .fractionalWidth(1), heightDimension: .absolute((width - 24) * 1.414 + 28 + min(text, 40))), repeatingSubitem: item, count: across)
            let section = NSCollectionLayoutSection(group: row)
            section.contentInsets = NSDirectionalEdgeInsets(top: 0, leading: 10, bottom: 0, trailing: 10)
            return section
        }
    }

    @MainActor
    final class Hand: NSObject, UICollectionViewDelegate, UICollectionViewDragDelegate, UICollectionViewDropDelegate {
        var grid: PagesGrid
        private weak var view: UICollectionView?
        private var source: UICollectionViewDiffableDataSource<Int, Int>?
        /// Between which pages the held ones would go.
        private let line = UIView()
        /// The page it scrolled to by itself. As long as it is to be seen, it counts as the first one, until the user scrolls.
        private var aim: Int?

        private var model: PagesModel { grid.model }

        init(_ grid: PagesGrid) { self.grid = grid }

        func serve(_ view: UICollectionView) {
            self.view = view
            let cell = UICollectionView.CellRegistration<UICollectionViewCell, Int> { [weak self] cell, _, id in
                guard let self else { return }
                // Each page has a view of its own: a used cell would show its old page first.
                cell.contentConfiguration = UIHostingConfiguration { PagesTile(model: self.model, id: id, onOpen: { [weak self] in self?.grid.onOpen($0) }).id(id) }.margins(.all, 0)
            }
            source = UICollectionViewDiffableDataSource(collectionView: view) { view, path, id in view.dequeueConfiguredReusableCell(using: cell, for: path, item: id) }
            view.delegate = self
            view.dragDelegate = self
            view.dropDelegate = self
            view.dragInteractionEnabled = true
            line.backgroundColor = .tintColor
            line.layer.cornerRadius = 2
            line.layer.zPosition = 10
            line.isHidden = true
            view.addSubview(line)
        }

        func show() {
            guard let source else { return }
            let ids = model.pages.map(\.id)
            guard source.snapshot().itemIdentifiers != ids else { return }
            let isFirst = source.snapshot().numberOfItems == 0
            var new = NSDiffableDataSourceSnapshot<Int, Int>()
            new.appendSections([0])
            new.appendItems(ids)
            source.apply(new, animatingDifferences: !isFirst && !UIAccessibility.isReduceMotionEnabled) { [weak self] in self?.lookSoon() }
        }

        func scroll(to id: Int) {
            guard let path = source?.indexPath(for: id) else { return }
            aim = id
            view?.scrollToItem(at: path, at: .centeredVertically, animated: !UIAccessibility.isReduceMotionEnabled)
            // It may be there already, and then nothing tells so.
            lookSoon()
        }

        func collectionView(_ view: UICollectionView, didSelectItemAt path: IndexPath) {
            view.deselectItem(at: path, animated: false)
            if let id = source?.itemIdentifier(for: path) { model.tap(id) }
        }

        func scrollViewWillBeginDragging(_ scroll: UIScrollView) { aim = nil }
        func scrollViewDidEndDecelerating(_ scroll: UIScrollView) { seen() }
        func scrollViewDidEndDragging(_ scroll: UIScrollView, willDecelerate: Bool) { if !willDecelerate { seen() } }
        func scrollViewDidEndScrollingAnimation(_ scroll: UIScrollView) { seen() }
        func scrollViewDidScrollToTop(_ scroll: UIScrollView) { seen() }

        private func seen() {
            let there = view?.indexPathsForVisibleItems.sorted().compactMap { source?.itemIdentifier(for: $0) } ?? []
            grid.top = there.first { $0 == aim } ?? there.first
        }

        /// `seen`, but not while SwiftUI is still updating.
        private func lookSoon() {
            Task {
                view?.layoutIfNeeded()
                seen()
            }
        }

        // MARK: - Dragging

        /// The held page first, then those that go along, as a stack under the finger.
        func collectionView(_ view: UICollectionView, itemsForBeginning session: UIDragSession, at path: IndexPath) -> [UIDragItem] {
            guard let id = source?.itemIdentifier(for: path) else { return [] }
            let held = model.hold(id)
            session.localContext = held
            return (held.contains(id) ? [id] : []).map(item) + model.pages.filter { $0.id != id && held.contains($0.id) }.map(\.id).map(item)
        }

        private func item(_ id: Int) -> UIDragItem {
            let item = UIDragItem(itemProvider: NSItemProvider())
            item.localObject = id
            return item
        }

        func collectionView(_ view: UICollectionView, dragSessionWillBegin session: UIDragSession) { grid.isDragging = true }

        func collectionView(_ view: UICollectionView, dragSessionDidEnd session: UIDragSession) {
            grid.isDragging = false
            line.isHidden = true
        }

        func collectionView(_ view: UICollectionView, dragSessionIsRestrictedToDraggingApplication session: UIDragSession) -> Bool { true }

        func collectionView(_ view: UICollectionView, canHandle session: UIDropSession) -> Bool { held(session) != nil }

        func collectionView(_ view: UICollectionView, dropSessionDidUpdate session: UIDropSession, withDestinationIndexPath path: IndexPath?) -> UICollectionViewDropProposal {
            guard let place = gap(session) else { return UICollectionViewDropProposal(operation: .cancel) }
            line.frame = place.line
            line.isHidden = false
            return UICollectionViewDropProposal(operation: .move, intent: .unspecified)
        }

        func collectionView(_ view: UICollectionView, dropSessionDidExit session: UIDropSession) { line.isHidden = true }

        func collectionView(_ view: UICollectionView, performDropWith drop: UICollectionViewDropCoordinator) {
            line.isHidden = true
            guard let held = held(drop.session), let place = gap(drop.session), let edit = model.edit else { return }
            model.move(held, to: edit.before(place.index, but: held))
            model.gotHint()
            show()
            for item in drop.items { if let id = item.dragItem.localObject as? Int, let path = source?.indexPath(for: id) { drop.drop(item.dragItem, toItemAt: path) } }
        }

        private func held(_ session: UIDropSession) -> Set<Int>? { session.localDragSession?.localContext as? Set<Int> }

        /// The place between two pages that is nearest to the finger: how many pages are before it, and where its line is.
        private func gap(_ session: UIDropSession) -> (index: Int, line: CGRect)? {
            guard let view else { return nil }
            let finger = session.location(in: view), seen = view.indexPathsForVisibleItems.compactMap(view.layoutAttributesForItem)
            func far(_ f: CGRect) -> (CGFloat, CGFloat) { (max(0, abs(finger.y - f.midY) - f.height / 2), abs(finger.x - f.midX)) }
            guard let near = seen.min(by: { far($0.frame) < far($1.frame) }) else { return nil }
            let f = near.frame, isRightward = view.effectiveUserInterfaceLayoutDirection == .leftToRight
            // Below all pages is the end.
            let isAfter = (finger.x > f.midX) == isRightward || finger.y > f.maxY && near.indexPath.item == model.pages.count - 1, isRight = isAfter == isRightward
            return (near.indexPath.item + (isAfter ? 1 : 0), CGRect(x: (isRight ? f.maxX + 6 : f.minX - 6) - 2, y: f.minY, width: 4, height: f.height))
        }
    }
}
