import Foundation

// The list of pages, the steps of a crop, what is done to all pages, and the PDF.

private let fm = FileManager.default

private func folder() -> URL {
    let dir = fm.temporaryDirectory.appendingPathComponent("docscan-\(UUID().uuidString)", isDirectory: true)
    try! fm.createDirectory(at: dir, withIntermediateDirectories: true)
    return dir
}

private func picture(_ dir: URL, _ bytes: Int = 10) -> DocScanPage {
    let page = DocScanPage(url: ScanPageStore.newFile(in: dir))
    try! Data(repeating: 7, count: bytes).write(to: page.url)
    return page
}

private let flat = ScanFlat(width: 100, height: 200, points: Array(repeating: 5, count: (ScanFlat.across + 1) * (ScanFlat.down + 1) * 2))
private let frame = Corners([CGPoint(x: 10, y: 20), CGPoint(x: 90, y: 25), CGPoint(x: 95, y: 180), CGPoint(x: 5, y: 170)])

func storeChecks() {
    let dir = folder().appendingPathComponent("scan")
    let store = ScanPageStore(dir)
    same("nothing yet", store.pages, [])
    try! fm.createDirectory(at: dir, withIntermediateDirectories: true)
    let a = picture(dir), b = picture(dir, 20), c = picture(dir, 30)
    store.add(a)
    store.add(c)
    store.add(b, at: 1)
    same("order", store.pages.map(\.id), [a, b, c].map(\.id))
    same("bytes", store.bytes, 60)
    same("room", store.needed, 180 + 52_428_800)
    store.change(b.id) { $0.with { $0.look = ScanLook(filter: .office, strength: 70, texture: 3); $0.corners = frame; $0.size = .card; $0.fixes = [.light, .edges]; $0.from = ["x"]; $0.isPrivate = true }.flattened(flat).turned(-90) }
    let again = ScanPageStore(dir)
    same("read as written", again.pages, store.pages)
    same("turned", again[b.id]?.turn, 270)
    same("flat", again[b.id]?.unrolled, flat)

    store.move(a.id, by: 5)
    same("to the end", store.pages.map(\.id), [b, c, a].map(\.id))
    store.move(a.id, by: -1)
    same("one back", ScanPageStore.load(dir).map(\.id), [b, a, c].map(\.id))
    store.move("gone", by: 1)

    let copy = folder().appendingPathComponent("side/scan")
    try! ScanPageStore.copy(store.pages, to: copy)
    let there = ScanPageStore.load(copy)
    same("copied", there.map(\.id), store.pages.map(\.id))
    check("copied, look and all", there[0].look == store.pages[0].look && there[0].corners == frame && there[0].flat == flat)
    check("where it came from stays out", there.allSatisfy { $0.from.isEmpty && !$0.isPrivate })
    check("in its own folder", there.allSatisfy { $0.url.deletingLastPathComponent().path == copy.path })
    check("no half copies", (try? ScanPageStore.copy(store.pages + [DocScanPage(url: dir.appendingPathComponent("no.jpg"))], to: copy.appendingPathComponent("x"))) == nil && !fm.fileExists(atPath: copy.appendingPathComponent("x").path))

    try! Data().write(to: dir.appendingPathComponent("p-left.jpg"))
    store.tidy()
    check("tidied", !fm.fileExists(atPath: dir.appendingPathComponent("p-left.jpg").path) && fm.fileExists(atPath: a.url.path))
    store.remove([b.id])
    check("removed with its picture", store.pages.count == 2 && !fm.fileExists(atPath: b.url.path) && fm.fileExists(atPath: c.url.path))
    store.clear()
    same("cleared", (try! fm.contentsOfDirectory(atPath: dir.path)), [ScanPageStore.name])

    // A damaged list.
    let hurt = folder(), good = picture(hurt), bent = picture(hurt)
    func write(_ text: String) { try! Data(text.utf8).write(to: hurt.appendingPathComponent(ScanPageStore.name)) }
    let entry = "{\"id\":\"1\",\"file\":\"\(good.url.lastPathComponent)\"}", file = bent.url.lastPathComponent
    write("[\(entry), 5, {\"id\":\"2\"}, {\"id\":\"3\",\"file\":\"not there.jpg\"}, {\"id\":\"4\",\"file\":\"../\(file)\"}, {\"id\":\"5\",\"file\":\"\(file)\",\"turn\":\"x\"}, \(entry), null, {\"id\":\"6\",\"file\":\"\(file)\",\"turn\":-90,\"filter\":\"new\",\"fixes\":[\"curves\",\"light\",\"other\"],\"corners\":[1,2,3],\"flat\":{\"width\":1,\"height\":1,\"points\":[1]},\"size\":\"b9\"}]")
    let left = ScanPageStore.load(hurt)
    same("what can be read of it", left.map(\.id), ["1", "6"])
    check("the unknown falls back", left[1].turn == 270 && left[1].look == .plain && left[1].fixes == [.light] && left[1].corners == nil && left[1].flat == nil && left[1].size == nil)
    write("[\(entry), {\"id\"")
    same("cut off", ScanPageStore.load(hurt), [])
    write("[{\"id\":\"1\",\"file\":\"\(file)\",\"filter\":\"auto\",\"strength\":900,\"texture\":-4,\"corners\":[0,0,10,10,10,0,0,10]}]")
    let odd = ScanPageStore.load(hurt)[0]
    check("numbers beyond their limits", odd.look == ScanLook(filter: .auto, strength: 100, texture: 0) && odd.corners == nil)

    let lost = ScanPageStore(URL(fileURLWithPath: "/proc/none"))
    lost.add(DocScanPage(url: good.url))
    check("a list that can't be written says so", lost.isUnwritten)
}

func habitsChecks() {
    let p = DocScanPage(url: URL(fileURLWithPath: "/a.jpg"))
    var pages = [p, DocScanPage(url: p.url), DocScanPage(url: p.url)]
    pages[0].look = ScanLook(filter: .bright, strength: 10)
    pages[0].fixes = [.light, .fingers, .edges]
    pages[1].fixes = [.sharpen]
    pages[2].turn = 90
    same("look", ScanOffer.look(page: p.id).applied(to: pages).map(\.look), Array(repeating: pages[0].look, count: 3))
    same("only what was added", ScanOffer.fixes(page: p.id, added: [.edges, .curves]).applied(to: pages).map(\.fixes), [pages[0].fixes, [.sharpen, .edges], [.edges]])
    same("turns", ScanOffer.turn(page: p.id, degrees: 270).applied(to: pages).map(\.turn), [0, 270, 0])
    same("gone", ScanOffer.look(page: "gone").applied(to: pages), pages)
    var offer = ScanOffer.turned("1", 90, after: nil)
    offer = ScanOffer.turned("1", 90, after: offer)
    same("turned twice", offer, .turn(page: "1", degrees: 180))
    same("another page", ScanOffer.turned("2", 90, after: offer), .turn(page: "2", degrees: 90))
    same("all the way round", ScanOffer.turned("1", 180, after: offer), nil)

    let name = "docscan-\(UUID().uuidString)", store = UserDefaults(suiteName: name)!, habits = ScanHabits(store: store)
    defer { store.removePersistentDomain(forName: name) }
    same("at first", habits.newLook(colourful: true), ScanLook(filter: .original, strength: 50))
    habits.filter = .auto
    habits.remember(80, .auto, colourful: true)
    same("Auto on a colour page", habits.newLook(colourful: true).strength, 80)
    same("Auto on a grey page", habits.newLook(colourful: false).strength, 50)
    habits.remember(20, .clear, colourful: true)
    same("each its own", habits.look(.clear, colourful: false).strength, 20)
    same("papers of Office", Set((0..<200).map { _ in habits.newLook(.office, colourful: true).texture }), Set(0..<ScanTexture.count))
    check("quality and size", habits.quality == .high && habits.size == nil)
    habits.size = .a5
    habits.quality = .low
    check("kept", ScanHabits(store: store).size == .a5 && ScanHabits(store: store).quality == .low)
    store.set("blackWhite", forKey: "scanFilter")
    same("from the first version", habits.filter, .blackWhite)
}

func cropChecks() {
    let size = CGSize(width: 100, height: 200)
    for turn in [0, 90, 180, 270] {
        let shown = turn % 180 == 0 ? size : CGSize(width: 200, height: 100), t = frame.turned(turn, into: shown)
        same("there and back at \(turn)", t.stored(turn, in: shown), frame)
        check("a frame at \(turn)", t.isSound() && t.box.maxX <= shown.width && t.box.maxY <= shown.height)
        same("the whole at \(turn)", Corners(whole: size).turned(turn, into: shown), Corners(whole: shown))
    }
    same("a quarter", frame.turned(90, into: CGSize(width: 200, height: 100)).topLeft, CGPoint(x: 30, y: 5))

    let file = URL(fileURLWithPath: "/a.jpg")
    let one = ScanCrop.Page(DocScanPage(url: file, turn: 90, corners: frame), stored: size), two = ScanCrop.Page(DocScanPage(url: file), stored: size)
    same("upright", one.size, CGSize(width: 200, height: 100))
    var crop = ScanCrop([one, two], at: two.id)
    same("opened at", crop.current?.id, two.id)
    check("unchanged", !crop.isChanged && crop.result.isEmpty && !crop.canUndo(one))
    let near = Corners(CGRect(x: 10, y: 10, width: 50, height: 60))
    crop.drag(one, near)
    check("while dragged", crop.corners(one) == near && !crop.canUndo(one))
    crop.letGo(one)
    check("a step", crop.canUndo(one) && crop.last(one) == .drag)
    crop.letGo(one)
    crop.drag(one, near)
    crop.letGo(one)
    crop.undo(one)
    check("held and not moved is no step", !crop.canUndo(one) && !crop.isChanged)
    crop.drag(one, near)
    crop.letGo(one)
    same("stored as the picture is", crop.result[one.id]?.corners, near.stored(90, in: one.size))
    crop.expand(one)
    same("offered", crop.offer?.by, .expand)
    same("all of it is no crop", crop.cropped(one).corners, nil)
    let taken = crop.takeOffer()
    check("on the others", taken?.on == [two] && crop.offer == nil)
    crop.undo(one)
    crop.undo(one)
    crop.undo(one)
    check("back to the start", !crop.canUndo(one) && !crop.isChanged)
    var single = ScanCrop([one], at: "?")
    single.expand(one)
    check("nothing to offer on one page", single.offer == nil && single.at == one.id)

    // Curves.
    crop.flatten(two, true)
    check("to be looked for", crop.open == [two] && crop.isChanged && crop.shape(two) == nil)
    crop.found(two, crop.corners(two), flat)
    check("found", crop.open.isEmpty && crop.cropped(two).unrolled == flat)
    crop.step(two, .drag, near)
    check("another crop: once more", crop.open == [two] && crop.shape(two) == nil)
    crop.found(two, near, nil)
    check("not found: only cropped", !crop.flattens(two) && crop.open.isEmpty && crop.cropped(two).flat == nil && crop.cropped(two).corners == near)
    var bent = ScanCrop([ScanCrop.Page(DocScanPage(url: file, corners: frame).flattened(flat), stored: size)], at: "")
    let page = bent.pages[0]
    check("known from before", bent.flattens(page) && !bent.isShapeOpen(page) && !bent.isChanged)
    bent.flatten(page, false)
    check("switched off", bent.isChanged && bent.result[page.id]?.flat == nil && bent.result[page.id]?.corners == frame)
}

func pdfChecks() {
    same("decoding", [(8000, 4200), (8000, 5600), (4000, 4000), (6000, 4200), (8000, 1000)].map { ScanPlan.decodeEdge($0, wanted: $1) }, [4000, 4000, 4000, 4200, 1000])
    let file = URL(fileURLWithPath: "/a.jpg"), photo = CGSize(width: 3000, height: 4000)
    var page = DocScanPage(url: file)
    same("as it is", ScanPlan.shape(page, file: photo), photo)
    page.size = .a4
    same("A4", ScanPlan.shape(page, file: photo).width.rounded(), 2827)
    same("lying", ScanPlan.shape(page, file: CGSize(width: 4000, height: 3000)).height.rounded(), 2827)
    let small = ScanPlan.pixels(page, file: photo, edge: 1000)
    check("on the screen", small == (707, 1000))
    check("never larger", ScanPlan.pixels(page, file: CGSize(width: 300, height: 400), edge: 1000) == (283, 400) && ScanPlan.pixels(page, file: CGSize(width: 300, height: 400), edge: 1000, enlarge: true) == (707, 1000))
    same("a plain JPEG as it is", ScanPlan.making(page, file: photo, quality: .high, fits: true).untouched, true)
    same("not at a lower quality", ScanPlan.making(page, file: photo, quality: .low, fits: true).untouched, false)
    same("not another kind of file", ScanPlan.making(page, file: photo, quality: .high, fits: false).untouched, false)
    same("HD enlarges", ScanPlan.making(page, file: CGSize(width: 900, height: 1200), quality: .hd, fits: true), ScanPlan.Making(untouched: false, edge: 3508, enlarge: true, jpeg: 100))
    page.size = .original
    same("but not Original size", ScanPlan.making(page, file: CGSize(width: 900, height: 1200), quality: .hd, fits: true).enlarge, false)
    page.look = ScanLook(filter: .bright)
    same("a filter", ScanPlan.making(page, file: photo, quality: .high, fits: true).untouched, false)
    same("a long screenshot", ScanPlan.importEdge(CGSize(width: 1000, height: 10000)), 15491)
    same("a photo", ScanPlan.importEdge(photo), 4200)
    same("paper lies with the page", ScanPlan.paper(.a5, shape: CGSize(width: 20, height: 10), usual: .zero), CGSize(width: 595, height: 420))
    same("its own shape", ScanPlan.paper(.original, shape: CGSize(width: 100, height: 200), usual: .zero), CGSize(width: 421, height: 842))

    // A made-up JPEG: JFIF, a note with a place, a table, a comment, Adobe's, the picture.
    func part(_ mark: UInt8, _ body: String) -> Data { Data([0xFF, mark, 0, UInt8(body.utf8.count + 2)]) + Data(body.utf8) }
    let rest = Data([0xFF, 0xDA, 0, 3, 9, 0xFF, 0xE1, 0, 2, 0xFF, 0xD9])
    let jpeg = Data([0xFF, 0xD8]) + part(0xE0, "JFIF") + part(0xE1, "Exif: a place") + part(0xDB, "table") + part(0xFE, "me") + part(0xEE, "Adobe") + rest
    let clean = Data([0xFF, 0xD8]) + part(0xE0, "JFIF") + part(0xDB, "table") + part(0xEE, "Adobe") + rest
    same("no notes in it", ScanPlan.withoutNotes(jpeg), clean)
    same("nor in a part of a file", ScanPlan.withoutNotes((Data([1, 2, 3]) + jpeg)[3...]), clean)
    same("without notes as it is", ScanPlan.withoutNotes(clean), clean)
    same("cut off: as it is", ScanPlan.withoutNotes(jpeg.prefix(20)), jpeg.prefix(20))
    same("something else", ScanPlan.withoutNotes(Data("hello".utf8)), Data("hello".utf8))

    // Four turns of a picture of 2 x 3 dots, and one fitted, with text.
    let grey = PdfPicture(data: Data([0, 50, 100, 150, 200, 250]), isJpeg: false, width: 2, height: 3, parts: 1)
    let out = ScanPdf(), a4 = CGSize(width: 595, height: 842)
    for turn in [0, 90, 180, 270] { out.add(grey, turn: turn, paper: a4, stretch: true) }
    let said = TextPage(parts: [.piece(TextPiece(id: 0, box: TextBox(0, 0, 1, 0.1), text: "Grüße 12"))], source: .phone)
    out.add(PdfPicture(data: Data([1, 2, 3, 4]), isJpeg: false, width: 4, height: 1, parts: 1), turn: 0, paper: a4, stretch: false, text: said)
    let to = folder().appendingPathComponent("a.pdf")
    try! out.write(to: to)
    let back = try! PdfRaw(to), pages = back.pages()
    same("pages", pages.count, 5)
    // Where the picture's upper left corner (0, 1) and lower right one (1, 0) come to lie.
    let places: [(Double, Double, Double, Double)] = pages.prefix(4).map { page in
        let words = String(decoding: back.content(page.dict)!, as: UTF8.self).split(separator: " ").compactMap { Double($0) }
        let m = PdfMatrix(a: words[0], b: words[1], c: words[2], d: words[3], x: words[4], y: words[5]), p = m(0, 1), q = m(1, 0)
        return (p.x, p.y, q.x, q.y)
    }
    check("upright", places[0] == (0, 842, 595, 0))
    check("turned right: its upper left is at the upper right", places[1] == (595, 842, 0, 0))
    check("upside down", places[2] == (595, 0, 0, 842))
    check("turned left: its upper left is at the lower left", places[3] == (0, 0, 595, 842))
    let last = String(decoding: back.content(pages[4].dict)!, as: UTF8.self)
    check("fitted in the middle", last.contains("595 0 0 148.75000 0 346.62500"))
    check("text over the picture", last.contains("3 Tr") && last.contains("00470072"))
    let tm = last.split(separator: "\n").first { $0.contains("Tm") }!.split(separator: " ")
    let y = Double(tm[tm.firstIndex(of: "Tm")! - 1])!
    check("in its place, at \(y)", y > 480 && y < 495.4)
    check("readable by others", (try? Data(contentsOf: to))?.starts(with: Data("%PDF-1.5".utf8)) == true)
    if let shots = ProcessInfo.processInfo.environment["DOCSCAN_SHOTS"] { try? fm.removeItem(atPath: shots + "/pages.pdf"); try? fm.copyItem(at: to, to: URL(fileURLWithPath: shots + "/pages.pdf")) }
}

// In the app it stands beside code that needs the iPhone (AI/AskModel.swift).
extension String {
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
}
