import SwiftUI

/// What can be done with a document or a folder, from its three dots or a long touch: in My files and on Home.
struct DocMenu: View {
    var doc: Doc
    @Binding var asking: FileQuestion?
    @ObservedObject private var library = Library.shared

    @ViewBuilder
    var body: some View {
        if !doc.isFolder {
            DocPrintButton(doc: doc)
            DocShareButton(docs: [doc])
            Button { library.star(doc) } label: { Label(doc.starred ? "Unstar" : "Star", systemImage: doc.starred ? "star.slash" : "star") }
            ReminderButton(doc: doc, asking: $asking)
            DocToolsMenu(doc: doc)
            if doc.kind != .archive { DocsToolsMenu(docs: [doc]) }
            Divider()
        } else if doc.lock == nil, library.tree.items(doc) > 0 {
            DocShareButton(docs: [doc])
            DocsToolsMenu(docs: [doc])
            Divider()
        }
        Button { asking = .rename(doc) } label: { Label("Rename", systemImage: "pencil") }
        Button { asking = .move([doc], copy: false) } label: { Label("Move", systemImage: "folder") }
        Button { asking = .move([doc], copy: true) } label: { Label("Copy", systemImage: "doc.on.doc") }
        LockButton(doc: doc)
        Divider()
        Button(role: .destructive) { asking = .delete([doc]) } label: { Label("Delete", systemImage: "trash") }
    }
}
