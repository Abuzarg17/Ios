import SwiftUI

/// Pages: their order, new ones, cropping, numbers, footer and backgrounds.
struct PagesView: View {
    @StateObject private var model = PagesModel()
    @State private var start: ToolStart

    init(start: ToolStart) { _start = State(initialValue: start) }

    var body: some View { PagesWork(model: model, files: model.files, job: model.job, start: $start) }
}

private struct PagesWork: View {
    @ObservedObject var model: PagesModel
    @ObservedObject var files: PdfFiles
    @ObservedObject var job: ToolJob
    @Binding var start: ToolStart
    @EnvironmentObject private var nav: Navigator
    @State private var ask: Ask?
    /// What was chosen in a sheet is done once it has gone: an alert or another sheet can't open before.
    @State private var then: (() -> Void)?
    @State private var source: PickSource?
    @State private var screen: Screen?
    /// The page that shows on the screen of single pages, and the first one to be seen in the grid.
    @State private var one = 0
    @State private var top: Int?
    @State private var isDragging = false
    @State private var sharing: MadeFiles?
    /// How many screens were open with this one on top.
    @State private var depth = 0

    private enum Ask: Hashable, Identifiable {
        case add, split, send(move: Bool)
        var id: Self { self }
    }

    private enum Screen: Identifiable {
        case one, numbers, footer
        var id: Self { self }
    }

    var body: some View {
        Group {
            if let edit = model.edit { frame(edit) } else if job.isBusy { ProgressView("Opening the PDF").frame(maxWidth: .infinity, maxHeight: .infinity).background(Color.page).navigationTitle(start.title) } else {
                ToolStartView(tool: .pages, title: start.title, message: message) { files.add($0) }
            }
        }
        .opensPdfs(files)
        // The camera and Photos give pictures, each a page; the others PDFs, with all of their pages.
        .picksFiles($source, kinds: source == .camera || source == .photos ? [.picture] : [.pdf], many: true) { model.add($0) }
        .task {
            files.add(start.files)
            start.files = []
        }
        .onChange(of: files.files.map(\.id), initial: true) { model.take() }
        .task(id: model.edit == nil) {
            guard model.edit != nil else { return }
            // The alert that asked for the password goes first.
            if files.hadPassword { try? await Task.sleep(for: .milliseconds(400)) }
            // The page that was being read.
            if start.page > 0, model.pages.indices.contains(start.page) {
                let id = model.pages[start.page].id
                (top, model.look) = (id, id)
            }
            start.page = 0
            open(start.part)
            start.part = nil
        }
        // The screen on top goes first, if one is there.
        .onChange(of: model.isGone) { if model.isGone { if screen == nil { leave() } else { screen = nil } } }
        .onAppear { depth = nav.path.count }
        .onDisappear { if nav.path.count < depth { model.isLeft = true } }
    }

    private var message: String {
        switch start.part {
        case .addPage: "Add pages from the camera, your photos or another PDF, or blank ones."
        case .numbering: "Put page numbers on every page of a PDF."
        case .footer: "Put a line of text at the bottom of every page of a PDF."
        default: "Put the pages of a PDF in order, add and remove some, crop, turn and number them."
        }
    }

    /// The part whose tile was tapped, now that there is a document.
    private func open(_ part: Shortcut?) {
        switch part {
        case .addPage: ask = .add
        case .numbering: number()
        case .footer: show(.footer)
        default: if DemoMode.screen == "tool-pages-one" || DemoMode.screen == "tool-pages-crop", let first = model.pages.first { show(.one, first.id) }
        }
    }

    private func show(_ new: Screen, _ page: Int = 0) {
        model.pause()
        model.notice = nil
        one = page
        screen = new
    }

    private func number() {
        model.startNumbers()
        show(.numbers)
    }

    /// Back, past the screen of a document that isn't there any more.
    private func leave() {
        if let id = files.files.first?.from?.id { nav.back(to: .doc(id)) }
        if !nav.path.isEmpty { nav.path.removeLast() }
    }

    // MARK: - The pages

    private func keeping(_ own: Doc?) -> Keeping {
        let model = model, signed = own?.signed == true
        var out = Keeping(from: model.sources, replaces: own, version: model.version)
        out.pages = { model.order }
        out.set = { $0.signed = signed }
        if own != nil {
            out.lost = model.losses.asked
            out.anew = { model.anew }
        }
        return out
    }

    private func frame(_ edit: PagesEdit) -> some View {
        let count = edit.pages.count, chosen = model.ticked.count, own = model.own
        return ToolFrame(
            job: job, keeping: keeping(own), ready: !isDragging,
            summary: PagesModel.count(count),
            detail: files.hadPassword ? "A new file has no password" : model.losses.isSigned ? "A copy has no digital signature" : model.isChanged && !job.saved ? "Not saved yet" : model.name,
            doing: "Writing the PDF", make: { try await model.make() }, onKept: model.isKept
        ) {
            VStack(spacing: 0) {
                if !model.hintSeen && count > 1 { hint }
                PagesGrid(model: model, isDragging: $isDragging, top: $top) { page in
                    // The buttons are off while a file is written, but VoiceOver's actions aren't.
                    if !job.isBusy { show(.one, page) }
                }
                    .overlay(alignment: .bottom) { PagesNoticeBar(model: model) }
                Divider()
                actions(edit).disabled(isDragging)
            }
        }
        .navigationTitle(chosen == 0 ? "Pages" : "\(chosen) chosen")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Group {
                    PagesUndo(model: model)
                    Button { model.tickAll(chosen < count) } label: { Image(systemName: chosen < count ? "checklist.unchecked" : "checklist.checked") }
                        .accessibilityLabel(chosen < count ? "Select all" : "Deselect all")
                }
                .disabled(job.isBusy || isDragging)
            }
        }
        .asksBeforeLeaving(model.isComing || model.isChanged && !job.saved, title: "Leave without saving?", message: model.isComing ? "The new pages are still being added." : "The changes to these pages are lost. The document stays as it is.")
        .asks($model.question)
        .sensoryFeedback(.selection, trigger: model.ticked)
        .sheet(item: $ask, onDismiss: {
            then?()
            then = nil
        }) { sheet($0, edit).themedPresentation() }
        .sheet(item: $sharing) { ScanShareSheet(items: $0.urls).ignoresSafeArea().presentationDetents([.medium, .large]) }
        // What was offered on that screen was for the page that showed there.
        .onChange(of: screen == nil) { if screen == nil, model.notice?.stays == true { model.notice = nil } }
        .fullScreenCover(item: $screen, onDismiss: { if model.isGone { leave() } else { model.look = one } }) { screen in
            Group {
                switch screen {
                case .one: PagesOne(model: model, id: $one)
                case .numbers: PagesNumbering(model: model)
                case .footer: PagesFooting(model: model)
                }
            }
            .themedPresentation()
        }
    }

    private var hint: some View {
        HStack(spacing: 12) {
            Text("Hold a page and drag it to change the order.").font(.subheadline)
            Spacer(minLength: 0)
            Button("Got it") { model.gotHint() }.font(.subheadline.weight(.semibold)).frame(minHeight: 44)
        }
        .padding(.horizontal, 16)
        .background(Color.card)
    }

    @ViewBuilder
    private func actions(_ edit: PagesEdit) -> some View {
        let chosen = model.ticked, all = edit.ids
        if chosen.isEmpty {
            PagesRow {
                PagesButton("Add page", "plus") { ask = .add }
                PagesButton("Numbering", "number") { number() }
                PagesButton("Footer", "text.append") { show(.footer) }
                PagesButton("Page by page", "doc") { show(.one, edit.pages[top.flatMap(edit.at) ?? 0].id) }
                PagesButton("Split", "scissors") { ask = .split }.disabled(all.count < 2)
                PagesButton("Share", "square.and.arrow.up") { share(all) }
            }
        } else {
            PagesRow {
                PagesButton("Open", "doc") { if let first = edit.pages.first(where: { chosen.contains($0.id) }) { show(.one, first.id) } }
                PagesButton("Turn", "rotate.right") { model.turn(chosen) }
                Menu {
                    // It stays open: One place later is often tapped several times.
                    ForEach(PagesOrder.allCases) { way in Button { way.move(chosen, in: model) } label: { Label(way.title, systemImage: way.symbol) }.menuActionDismissBehavior(way == .first || way == .last ? .automatic : .disabled) }
                } label: { PagesLabel(title: "Order", symbol: "arrow.up.arrow.down") }
                PagesButton("Duplicate", "plus.square.on.square") { model.duplicate(chosen) }
                PagesButton("Share", "square.and.arrow.up") { share(chosen) }
                PagesButton("Move to", "folder") { ask = .send(move: true) }
                PagesButton("Copy to", "doc.on.doc") { ask = .send(move: false) }
                PagesButton("Split off", "scissors") { ask = .split }.disabled(all.count < 2)
                PagesButton("Delete", "trash", role: .destructive) { model.question = model.delete(chosen) }
            }
        }
    }

    private func share(_ ids: Set<Int>) { model.share(ids) { sharing = MadeFiles(urls: $0) } }

    private func close(_ and: @escaping () -> Void) { (then, ask) = (and, nil) }

    @ViewBuilder
    private func sheet(_ which: Ask, _ edit: PagesEdit) -> some View {
        let chosen = model.ticked
        switch which {
        case .add:
            PagesAdd(onSource: { from in close { source = from } }, onBlank: { size in close { model.addBlank(size) } })
        case .split:
            PagesSplit(chosen: chosen.count, count: edit.pages.count, canRemove: model.own != nil) { each, remove in
                let ids = edit.pages.map(\.id).filter { chosen.isEmpty || chosen.contains($0) }
                close { model.split(each ? ids.map { [$0] } : [Set(ids)], remove: remove) }
            }
        case .send(let move):
            PagesTargets(count: chosen.count, move: move, own: model.own) { target in close { model.send(chosen, to: target, move: move) } }
        }
    }
}
