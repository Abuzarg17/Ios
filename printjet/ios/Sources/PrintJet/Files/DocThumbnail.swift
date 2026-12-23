import QuickLookThumbnailing
import SwiftUI

/// A small picture of a document's first page; its kind's symbol until there is one, and for what
/// has none. A private document shows nothing of itself.
struct DocThumbnail: View {
    var doc: Doc
    var width: CGFloat = 44
    @ObservedObject private var library = Library.shared
    @Environment(\.displayScale) private var scale
    @State private var image: UIImage?

    private var height: CGFloat { (width * 1.3).rounded() }
    private var locked: Bool { library.tree.isPrivate(doc) }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: width * 0.14, style: .continuous)
        ZStack {
            if doc.isFolder {
                shape.fill(Color.brand.opacity(0.12))
                // What is in it, where there is room for that.
                let inside = locked || doc.icon != nil || width < 70 ? [] : library.tree.children(doc.id).filter { !$0.isFolder }.prefix(4)
                if !inside.isEmpty {
                    LazyVGrid(columns: Array(repeating: GridItem(.fixed(width * 0.36), spacing: width * 0.08), count: 2), spacing: width * 0.08) {
                        ForEach(inside) { DocThumbnail(doc: $0, width: width * 0.36) }
                    }
                } else {
                Image(systemName: doc.icon ?? "folder.fill").font(.system(size: width * 0.44)).foregroundStyle(Color.brand)
                }
            } else if let image, !locked {
                Image(uiImage: image).resizable().scaledToFill().frame(width: width, height: height, alignment: .top).clipShape(shape)
                    // Many papers are white on white.
                    .overlay(shape.strokeBorder(Color(uiColor: .separator), lineWidth: 0.5))
            } else {
                shape.fill(Color(uiColor: .tertiarySystemFill))
                Image(systemName: doc.kind.symbol).font(.system(size: width * 0.4)).foregroundStyle(.secondary)
            }
        }
        .frame(width: width, height: height)
        .task(id: [doc.id, doc.ext, "\(doc.changed.timeIntervalSince1970)", "\(locked)"]) {
            image = nil
            guard !doc.isFolder, !locked else { return }
            image = await Thumbnails.image(of: doc, file: library.file(of: doc), size: CGSize(width: width, height: height), scale: scale)
        }
        .accessibilityHidden(true)
    }
}

/// Pictures of documents as the iPhone itself makes them, kept in memory while there is room.
enum Thumbnails {
    nonisolated(unsafe) private static let kept: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.countLimit = 300
        return cache
    }()

    /// One of them became private.
    static func forget() { kept.removeAllObjects() }

    static func image(of doc: Doc, file: URL, size: CGSize, scale: CGFloat) async -> UIImage? {
        let key = "\(doc.id) \(doc.changed.timeIntervalSince1970) \(Int(size.width))" as NSString
        if let known = kept.object(forKey: key) { return known }
        let request = QLThumbnailGenerator.Request(fileAt: file, size: size, scale: scale, representationTypes: .thumbnail)
        guard let made = try? await QLThumbnailGenerator.shared.generateBestRepresentation(for: request).uiImage else { return nil }
        kept.setObject(made, forKey: key)
        return made
    }
}
