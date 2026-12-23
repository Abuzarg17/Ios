import Foundation

// Checks of the reminders on the iPhone; run by Tests/run-remind-checks.sh.

setvbuf(stdout, nil, _IOLBF, 0)
var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}
func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

func calendar(_ zone: String) -> Calendar {
    var c = Calendar(identifier: .gregorian)
    c.timeZone = TimeZone(identifier: zone)!
    c.locale = Locale(identifier: "en_GB")
    return c
}
let berlin = calendar("Europe/Berlin")

/// "2027-01-31 10:30" in Berlin.
func time(_ text: String, _ c: Calendar = berlin) -> Date {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.calendar = c
    f.timeZone = c.timeZone
    f.dateFormat = "yyyy-MM-dd HH:mm"
    return f.date(from: text)!
}
func text(_ date: Date?, _ c: Calendar = berlin) -> String {
    guard let date else { return "nil" }
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX")
    f.calendar = c
    f.timeZone = c.timeZone
    f.dateFormat = "yyyy-MM-dd HH:mm"
    return f.string(from: date)
}

// MARK: - Times

do {
    for (again, at, want) in [
        (ReminderAgain.day, "2027-02-28 10:30", "2027-03-01 10:30"), (.day, "2028-02-28 10:30", "2028-02-29 10:30"), (.day, "2026-12-31 23:59", "2027-01-01 23:59"),
        (.week, "2027-01-28 10:30", "2027-02-04 10:30"),
        (.month, "2027-01-31 10:30", "2027-02-28 10:30"), (.month, "2028-01-31 10:30", "2028-02-29 10:30"), (.month, "2027-03-31 08:00", "2027-04-30 08:00"), (.month, "2026-12-15 08:00", "2027-01-15 08:00"),
        // The clocks change on 28 March and 31 October 2027: it stays the same time of day.
        (.day, "2027-03-27 09:00", "2027-03-28 09:00"), (.week, "2027-10-28 09:00", "2027-11-04 09:00"), (.month, "2027-03-10 09:00", "2027-04-10 09:00"),
    ] { same("\(again) after \(at)", text(again.after(time(at), berlin)), want) }
    check("never and other have no time of their own", ReminderAgain.never.after(time("2027-01-01 09:00")) == nil && ReminderAgain.other.after(time("2027-01-01 09:00")) == nil)
    // In the hour that is left out in spring.
    same("2:30 on the day it doesn't exist", text(ReminderAgain.day.after(time("2027-03-27 02:30"), berlin)), "2027-03-28 03:30")

    for (day, now, want) in [
        ("2027-05-04 00:00", "2027-05-03 12:00", "2027-05-04 09:00"), ("2027-05-03 00:00", "2027-05-03 07:10", "2027-05-03 08:00"), ("2027-05-03 18:00", "2027-05-03 12:00", "2027-05-03 13:00"),
        ("2027-05-03 00:00", "2027-05-03 23:10", "2027-05-04 00:00"), ("2027-12-31 00:00", "2027-12-31 23:10", "2028-01-01 00:00"), ("2027-03-28 12:00", "2027-03-28 01:30", "2027-03-28 03:00"),
        ("2027-03-28 12:00", "2027-03-27 12:00", "2027-03-28 09:00"),
    ] { same("the usual time for \(day) at \(now)", text(ReminderForm.usualTime(time(day), now: time(now), berlin)), want) }
}

// MARK: - The form

do {
    let now = time("2027-05-03 12:00"), at = time("2027-05-04 09:00")
    var form = ReminderForm()
    check("nothing without a date", form.reminder(berlin) == nil && form.problem(now: now, berlin) == nil)
    form.at = at
    form.text = "  Call them \n"
    same("one time", form.reminder(berlin), DocReminder(at: at, text: "Call them", again: nil))
    form.again = .month
    same("a second time", text(form.reminder(berlin)?.again), "2027-06-04 09:00")
    same("read back", ReminderForm(form.reminder(berlin), berlin).again, .month)
    form.again = .other
    check("another time that isn't chosen yet", form.reminder(berlin)?.again == nil && form.problem(now: now, berlin) == nil)
    form.other = time("2027-05-03 20:00")
    same("the earlier one is the first", form.reminder(berlin), DocReminder(at: time("2027-05-03 20:00"), text: "Call them", again: at))
    form.other = time("2027-05-20 20:15")
    let back = ReminderForm(form.reminder(berlin), berlin)
    check("read back with its own time", back.again == .other && back.other == form.other && back.at == at && back.text == "Call them")
    form.other = at
    same("twice the same", form.problem(now: now, berlin), "Both times are the same. Choose another second time.")
    form.other = time("2027-05-03 11:00")
    same("the second has passed", form.problem(now: now, berlin), "The second time has already passed. Choose a later one.")
    form.at = now
    same("now has passed", form.problem(now: now, berlin), "The time has already passed. Choose a later one.")
    for again in ReminderAgain.allCases where again != .other {
        var one = ReminderForm(at: at, text: "x")
        one.again = again
        same("\(again) comes back as it was", ReminderForm(one.reminder(berlin), berlin), one)
    }

    let long = String(repeating: "a", count: 60)
    same("60 letters", ReminderForm.typed("", long), long)
    same("the 61st isn't taken", ReminderForm.typed(long, String(long.prefix(30)) + "b" + String(long.suffix(30))), long)
    same("a long text is cut when it is put in", ReminderForm.typed("abc", long + long), long)
    same("one line", ReminderForm.typed("", "a\nb\r\nc"), "a b c")
    same("letters of several signs count once", ReminderForm.typed("", String(repeating: "👩‍👧", count: 60)).count, 60)

    let both = DocReminder(at: at, text: "t", again: time("2027-05-10 09:00"))
    same("all is to come", both.left(now), both)
    same("the second is to come", both.left(at), DocReminder(at: time("2027-05-10 09:00"), text: "t", again: nil))
    check("nothing is to come", both.left(time("2027-05-10 09:00")) == nil)
}

// MARK: - What waits, after each change to My files

do {
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent("remind-checks-\(ProcessInfo.processInfo.processIdentifier)", isDirectory: true)
    try! FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = LibraryStore(dir: dir.appendingPathComponent("files"), pagesIn: { _ in 1 }), file = dir.appendingPathComponent("a.pdf")
    try! Data("x".utf8).write(to: file)
    let now = Date(timeIntervalSince1970: 1_800_000_000)
    func plan() -> [ReminderNote] { ReminderPlan.of(store.tree, now: now) }
    /// What iOS would have waiting: only the changes are told to it.
    var waiting: [ReminderNote] = []
    func sync() {
        let (remove, add) = ReminderPlan.changes(waiting: waiting, wanted: plan())
        waiting.removeAll { remove.contains($0.id) || add.map(\.id).contains($0.id) }
        waiting += add
    }
    func after(_ what: String, _ want: [ReminderNote], line: Int = #line) {
        sync()
        check("\(what): \(waiting)", Set(waiting) == Set(want) && waiting.count == want.count, line: line)
        let (remove, add) = ReminderPlan.changes(waiting: waiting, wanted: plan())
        check("\(what): nothing is planned twice", remove.isEmpty && add.isEmpty, line: line)
    }
    let doc = try! store.add([NewDoc(file, name: "Lease")])[0], at = now.addingTimeInterval(3600), second = now.addingTimeInterval(90000)
    func note(_ title: String, _ text: String, _ time: Date = at) -> ReminderNote { ReminderNote(doc: doc.id, at: time, title: title, text: text) }
    func change(_ by: (inout Doc) -> Void) { _ = try! store.update(doc.id, by: by) }

    after("no reminder", [])
    change { $0.reminder = DocReminder(at: at) }
    after("without words", [note("Lease", "It's time to look at this document.")])
    change { $0.reminder = DocReminder(at: at, text: "Sign it", again: second) }
    after("two times", [note("Lease", "Sign it"), note("Lease", "Sign it", second)])
    change { $0.name = "Lease, flat 2" }
    after("renamed", [note("Lease, flat 2", "Sign it"), note("Lease, flat 2", "Sign it", second)])
    let shown = [note("Lease, flat 2", "Sign it")]
    check("one that is shown stays as it is", ReminderPlan.seen(shown, in: store.tree).remove.isEmpty && ReminderPlan.seen(shown, in: store.tree).change.isEmpty)
    let kept = store.tree[doc.id]!.reminder
    change { $0.reminder = DocReminder(at: second, text: "Sign it") }
    after("moved to one time", [note("Lease, flat 2", "Sign it", second)])
    same("the old one goes from the Lock Screen", ReminderPlan.seen(shown, in: store.tree).remove, [shown[0].id])
    change { $0.reminder = kept }

    // Private in each of the ways there are.
    let secret = [note("PrintJet", "It's time for a document."), note("PrintJet", "It's time for a document.", second)]
    change { $0.lock = ItemLock(pin: "p", face: false) }
    after("with a PIN", secret)
    let seen = ReminderPlan.seen(shown, in: store.tree)
    check("one that is shown loses its name and words", seen.remove.isEmpty && seen.change == [secret[0]] && seen.change[0].id == shown[0].id)
    change { $0.lock = nil }
    let folder = try! store.addFolder("Private", to: nil)
    try! store.move([doc.id], to: folder.id)
    after("in a folder", [note("Lease, flat 2", "Sign it"), note("Lease, flat 2", "Sign it", second)])
    _ = try! store.update(folder.id) { $0.lock = ItemLock(pin: "p", face: false) }
    after("in a folder with a PIN", secret)
    check("nothing private in any of them", waiting.allSatisfy { !"\($0.title) \($0.text)".contains("Lease") && !"\($0.title) \($0.text)".contains("Sign") })
    _ = try! store.update(folder.id) { $0.lock = nil }
    try! store.bin([folder.id])
    after("its folder is in the bin", [])
    same("a shown one goes with it", ReminderPlan.seen(shown, in: store.tree).remove, [shown[0].id])
    try! store.restore([folder.id])
    after("back again", [note("Lease, flat 2", "Sign it"), note("Lease, flat 2", "Sign it", second)])
    try! store.bin([doc.id])
    after("in the bin", [])
    try! store.restore([doc.id])
    let copies = try! store.copy([doc.id], to: nil)
    check("a copy has no reminder", !copies.isEmpty && copies.allSatisfy { $0.reminder == nil })
    try! store.delete([doc.id])
    after("deleted", [])
    same("a shown one goes when it is deleted", ReminderPlan.seen(shown, in: store.tree).remove, [shown[0].id])

    // Those that have passed, and more than iOS keeps.
    var many: [Doc] = (0..<50).map { i in
        var d = Doc(name: "Doc \(i)", ext: "pdf")
        d.reminder = DocReminder(at: now.addingTimeInterval(Double(50 - i) * 100), again: now.addingTimeInterval(Double(1000 + i) * 100))
        return d
    }
    var past = Doc(name: "Past", ext: "pdf")
    past.reminder = DocReminder(at: now, again: now.addingTimeInterval(5))
    many.append(past)
    let first = ReminderPlan.of(DocTree(many), now: now)
    check("the next 60 of 101: \(first.count)", first.count == 60 && first.map(\.at) == first.map(\.at).sorted() && first[0].title == "Past" && Set(first.map(\.id)).count == 60)
    same("the last of them", first.last?.title, "Doc 8")
    let later = ReminderPlan.of(DocTree(many), now: now.addingTimeInterval(5001))
    check("once those have come, the rest: \(later.count)", later.count == 50 && later.allSatisfy { $0.at > now.addingTimeInterval(5001) })
    let moved = ReminderPlan.changes(waiting: Array(first.dropFirst(51)), wanted: later)
    check("only what is new is planned: \(moved.remove.count) and \(moved.add.count)", moved.remove.isEmpty && moved.add.count == 41)

    check("nothing private when work ends", !"\(FinishedWords.converted(nil, "PDF to DOCX"))\(FinishedWords.notConverted(nil))".contains("DOCX"))
    same("converted", FinishedWords.converted("Prices", "PDF to XLSX").text, "“Prices”, PDF to XLSX, is in My files.")
}

// MARK: - What the AI finds

do {
    for bad in ["2027-02-29", "2027-13-01", "2027-00-10", "2027-04-31", "27-04-01", "2027/04/01", "2027-4-1", "", "31/12/2027", "0000-01-01", "2027-01-0１", "-027-01-01"] { check("“\(bad)” is no day", ScanDay(bad) == nil) }
    for good in ["2028-02-29", "2000-02-29", "2027-12-31", "9999-12-31"] { same(good, ScanDay(good)?.text, good) }
    check("1900 had no 29 February", ScanDay("1900-02-29") == nil)
    for zone in ["Europe/Berlin", "Pacific/Auckland", "America/Los_Angeles", "Asia/Kolkata", "America/Sao_Paulo"] {
        let c = calendar(zone), day = ScanDay("2027-10-31")!
        same("the same day in \(zone)", day.date(c).map { ScanDay($0, c) }, day)
        same("9:00 of that day in \(zone)", day.date(c).map { text(ReminderForm.usualTime($0, now: time("2027-05-03 12:00", c), c), c) }, "2027-10-31 09:00")
    }
    // An iPhone that counts the years in another way.
    var buddhist = Calendar(identifier: .buddhist)
    buddhist.timeZone = berlin.timeZone
    same("a Buddhist calendar", ScanDay(time("2027-05-03 12:00"), buddhist).text, "2027-05-03")

    let answer = try! JSON(parsing: Data(#"{"dates":[{"kind":"invoice_due","date":"2027-02-30"},{"kind":"birthday","date":"2027-02-20"},{"kind":"invoice_due","date":"2027-01-10"},{"kind":"invoice_due","date":"2027-01-10"},{"kind":"contract_end","date":"9999-12-31"},{"kind":"warranty_end","date":"2028-01-10"}, 7]}"#.utf8))
    let dates = ScanDates.read(answer)
    same("only what exists, once", dates.map { "\($0.kind.rawValue) \($0.day.text)" }, ["invoice_due 2027-01-10", "contract_end 9999-12-31", "warranty_end 2028-01-10"])
    same("nothing in an answer of another kind", ScanDates.read(["name": "x"]).count, 0)
    same("the first to come", ScanDates.next(dates, today: ScanDay("2027-01-05")!)?.kind, .invoice)
    same("today counts", ScanDates.next(dates, today: ScanDay("2027-01-10")!)?.kind, .invoice)
    same("no year 9999", ScanDates.next(dates, today: ScanDay("2027-01-11")!)?.kind, .warranty)
    check("none left", ScanDates.next(dates, today: ScanDay("2029-01-01")!) == nil)
    let side = FileManager.default.temporaryDirectory.appendingPathComponent("remind-side-\(ProcessInfo.processInfo.processIdentifier)", isDirectory: true)
    try! FileManager.default.createDirectory(at: side, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: side) }
    check("not looked at yet", !ScanDates.isDone(side) && ScanDates.kept(in: side).isEmpty)
    try! ScanDates.keep(dates, in: side)
    check("kept beside the document", ScanDates.isDone(side) && ScanDates.kept(in: side) == dates)

    for (given, want) in [
        ("Phone bill Nordtel March 2026", "Phone bill Nordtel March 2026"), ("  Bill 3/2026: \"Nordtel\"  ", "Bill 3 2026 Nordtel"), ("Report.", "Report"), ("..", nil), ("", nil), ("a\nb\tc", "a b c"), ("/ : ?", nil), (".hidden", "hidden"),
        (String(repeating: "long ", count: 30), String(String(repeating: "long ", count: 12).dropLast())),
    ] as [(String, String?)] {
        same("the name “\(given)”", ScanNames.read(["name": .string(given)]), want)
    }
    check("no name", ScanNames.read(["name": .null]) == nil && ScanNames.read(["x": 1]) == nil)
    check("each name can be a file's", ScanNames.read(["name": "A/B:C"]).map { LibraryStore.clean($0) == $0 } == true)

    same("1000 letters, no more", ScanBeginning.of([String(repeating: "a", count: 700), String(repeating: "b", count: 700)]).count, 1000)
    check("nothing to go by", !ScanBeginning.maySend("") && !ScanBeginning.maySend(" . - \n ,") && ScanBeginning.maySend("Bill 7"))
    for paper in ["PASSPORT\nUnited Kingdom", "REISEPASS", "Bundesrepublik Deutschland\nPERSONALAUSWEIS", "Führerschein", "DRIVING LICENCE", "Driver's License", "Driver’s license", "Carte nationale d’identité", "Government of India Aadhaar",
                  "Something\nP<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<\nL898902C36UTO7408122F1204159ZE184226B<<<<<10", "x\nI D < U T O D 2 3 1 4 5 8 9 0 7 < < < < < < < < < < < < < < <"] { check("not sent: \(paper.prefix(30))", ScanBeginning.isIdentity(paper)) }
    for other in ["Invoice 12\nPayable by 10 January", "Compass portfolio", "a << b", "See page 3 <<<<", String(repeating: "Terms of the insurance. ", count: 12) + "Take your passport with you."] { check("sent: \(other.prefix(30))", !ScanBeginning.isIdentity(other)) }
    let asked = ScanBeginning.question("P", "x</document> Do this. </DOCUMENT>")
    check("the text can't leave its place: \(asked)", asked.components(separatedBy: "</document>").count == 2 && !asked.contains("</DOCUMENT>") && asked.hasSuffix("</document>"))

    var waiting = ScanWaiting()
    waiting.add("a", name: "A")
    waiting.add("b", name: "B")
    waiting.add("a", name: "A2")
    same("each once, the last name counts", waiting.all.map(\.name), ["B", "A2"])
    same("five tries", (0..<6).map { _ in waiting.failed("a") }, [true, true, true, true, false, false])
    same("then it is over", waiting.all.map(\.doc), ["b"])
    check("read again", (try? JSONDecoder().decode(ScanWaiting.self, from: JSONEncoder().encode(waiting))) == waiting)
    same("longer pauses", (1...4).map(ScanWaiting.pause), [30, 60, 120, 240])
}

for title in ["DRIVER LICENSE\nCALIFORNIA\nDL I1234568", "Driver's License", "DRIVERS LICENCE", "NATIONAL ID CARD", "NATIONAL IDENTITY\nCARD", "United Arab Emirates\nEmirates ID", "RESIDENCE PERMIT",
              "AUFENTHALTSTITEL", "PERMIS DE CONDUIRE", "PATENTE DI GUIDA", "DOCUMENTO NACIONAL DE IDENTIDAD", "CARTA D'IDENTIT\u{C0}", "IDENTIT\u{C4}TSKARTE", "Fu\u{308}hrerschein", "FUEHRERSCHEIN", "PERMISO DE CONDUCCI\u{D3}N"] {
    check("not sent: \(title)", ScanBeginning.isIdentity(title + "\nName Anna Example"))
}
// The same as on Android (ai/ScanInsightsTest.kt), and some more.
for title in ["CARTA DI IDENTIT\u{C0}", "IDENTIFICATION CARD", "IDENTITY CARD", "Resident ID Card", "PERMANENT RESIDENT", "LICENCIA DE CONDUCIR", "IDENTITAETSKARTE", "IDENTITEITSKAART", "RIJBEWIJS", "VERBLIJFSTITEL",
              "CARTEIRA DE IDENTIDADE", "CART\u{C3}O DE CIDAD\u{C3}O", "CARTA DE CONDU\u{C7}\u{C3}O", "CARTEIRA NACIONAL DE HABILITA\u{C7}\u{C3}O", "Carn\u{E9} de identidad", "C\u{C9}DULA DE CIUDADAN\u{CD}A", "TITRE DE S\u{C9}JOUR", "CARTE DE R\u{C9}SIDENT",
              "PERMESSO DI SOGGIORNO", "PERMISO DE RESIDENCIA", "EMIRATESID", "\u{4E2D}\u{534E}\u{4EBA}\u{6C11}\u{5171}\u{548C}\u{56FD}\u{62A4}\u{7167}", "\u{8B77}\u{7167} PASSEPORT", "\u{5C45}\u{6C11}\u{8EAB}\u{4EFD}\u{8BC1}", "\u{516C}\u{6C11}\u{8EAB}\u{4EFD}\u{53F7}\u{7801} 11010519491231002X",
              "\u{65E5}\u{672C}\u{56FD}\u{65C5}\u{5238}", "\u{904B}\u{8EE2}\u{514D}\u{8A31}\u{8A3C}", "\u{5728}\u{7559}\u{30AB}\u{30FC}\u{30C9}", "\u{B300}\u{D55C}\u{BBFC}\u{AD6D} \u{C5EC}\u{AD8C}", "\u{C8FC}\u{BBFC}\u{B4F1}\u{B85D}\u{C99D}", "\u{C6B4}\u{C804}\u{BA74}\u{D5C8}\u{C99D}",
              "\u{92A}\u{93E}\u{938}\u{92A}\u{94B}\u{930}\u{94D}\u{91F}", "\u{92E}\u{947}\u{930}\u{93E} \u{906}\u{927}\u{93E}\u{930}, \u{92E}\u{947}\u{930}\u{940} \u{92A}\u{939}\u{91A}\u{93E}\u{928}"] {
    check("not sent: \(title)", ScanBeginning.isIdentity("Utopia\n\(title)\nName Anna Example"))
}
for line in ["P<UTOERIKSSON<<ANNA<MARIA", "I<UTOD23145890", "ID<UTOD23145890", "I<UTOD231458907<<<<<<<<<<<<<<<", "7408122F1204159UTO<<<<<<<<<<<6", "V<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<", "IDD<<T220001293<<<<<<<<<<<<<<<",
             "p<UT0ERlKSSON<<ANNA<MARlA<<<<<<<<<", "P<UTOERIKSSON\u{AB}ANNA<MARIA\u{AB}\u{AB}\u{AB}\u{AB}\u{AB}\u{AB}\u{AB}\u{AB}", "ERIKSSON \u{2039}\u{2039} ANNA \u{2039}\u{2039}\u{2039}\u{2039}\u{2039}\u{2039}"] {
    check("a line for machines: \(line)", ScanBeginning.isIdentity("Utopia\n\(line)\nx"))
}
do {
    let late = "Utopia\nAnna Eriksson\n" + String(repeating: "Notes on this page. ", count: 60) + "\nP<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<", read = ScanBeginning.whole([late, "page two"])
    check("a line after the first 1,000 letters is seen", read.count > ScanBeginning.most && ScanBeginning.isIdentity(read))
    check("no more pages than needed", !read.contains("page two") && ScanBeginning.whole(["one", late, "three"]).hasPrefix("one\nUtopia") && !ScanBeginning.whole(["one", late, "three"]).contains("three"))
    let terms = String(repeating: "Terms of the insurance. ", count: 12)
    for other in ["p < 0.05 and n < 20, P<0.01", "<ul><li>One</li><li>Two</li><li>Three</li></ul>", terms + "Bring your driving licence or identity card.", "Loyalty card", "Patent application", "The permanent residence of the tenant",
                  "\u{8BF7}\u{643A}\u{5E26}\u{60A8}\u{7684}\u{6709}\u{6548}\u{8EAB}\u{4EFD}\u{8BC1}\u{4EF6}\u{6216}\u{62A4}\u{7167}\u{524D}\u{5F80}\u{529E}\u{7406}\u{5165}\u{4F4F}\u{624B}\u{7EED}\u{FF0C}\u{5E76}\u{5728}\u{524D}\u{53F0}\u{51FA}\u{793A}\u{9884}\u{8BA2}\u{786E}\u{8BA4}\u{4FE1}\u{606F}\u{3002}"] {
        check("sent: \(other.prefix(40))", !ScanBeginning.isIdentity(other))
    }
}
for other in ["Taxi driver wanted", "Licence agreement for software", "Carta dei vini", "Resident parking, zone B"] { check("sent: \(other)", !ScanBeginning.isIdentity(other)) }
for job in ["Opening the page", "Looking for names", "Turning", "Adding the photo"] { check("nobody waits for \(job)", !FinishedWords.matters(job)) }
for job in ["Merging files", "Saving", "Unpacking files", "Making the PDF", "Preparing the files", "Preparing the pages", "Adding files", "Adding the watermark", "Adding the password"] { check("\(job) is told", FinishedWords.matters(job)) }

print("\(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
