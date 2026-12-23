import Foundation

// Checks for the rules of Share; run by Tests/run-share-checks.sh.

var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) { check("\(what): got \(got), want \(want)", got == want, line: line) }

let pdf = ShareItem(name: "Letter", ext: "pdf", size: 1_000_000, pages: 2), scan = ShareItem(name: "Scan", ext: "pdf", size: 1_000_000, pages: 1, scanned: true)
let jpg = ShareItem(name: "Hills", ext: "JPEG", size: 2_000_000), png = ShareItem(name: "Plan", ext: "png", size: 500_000)
let word = ShareItem(name: "Report", ext: "docx", size: 30_000), text = ShareItem(name: "Notes", ext: "txt", size: 100), sound = ShareItem(name: "Song", ext: "mp3", size: 5_000_000)
func rules(_ items: ShareItem..., folder: String? = nil) -> ShareRules { ShareRules(items: items, folder: folder) }

// What is offered.
same("a PDF", rules(pdf).all, [.pdf, .jpg, .word, .excel, .text, .slides])
same("chosen first", rules(pdf, scan).first.format, .pdf)
same("a picture that is no JPG", rules(png).all, [nil, .pdf, .jpg, .word, .excel, .text, .slides])
same("a JPG", rules(jpg).first.format, .jpg)
same("PDFs and pictures", rules(pdf, jpg).all.first!, nil)
same("Word alone", rules(word).all, [nil, .pdf, .jpg])
same("Word files", rules(word, word).all, [nil])
same("a song", rules(sound).all, [nil])
same("text", rules(text).all, [nil, .pdf])
same("Word beside a PDF keeps the PDF's formats", rules(word, pdf).all, rules(pdf).all)
check("but stays as it is", rules(word, pdf).untouched(word, ShareOptions(format: .jpg)) && !rules(word, pdf).untouched(pdf, ShareOptions(format: .jpg)))

// Switches.
let one = rules(pdf)
same("smaller: PDF and JPG", one.allowed(ShareOptions(format: .pdf, compress: true)), [.pdf, .jpg])
same("a password: only a PDF", one.allowed(ShareOptions(format: .pdf, locks: true)), [.pdf])
same("in a ZIP: anything", one.allowed(ShareOptions(zip: true, locks: true)), one.all)
same("the password brings the format", one.settle(ShareOptions(format: .word, locks: true, password: "a")).format, .pdf)
same("a picture that gets smaller becomes a JPG", rules(png).settle(ShareOptions(compress: true)).format, .jpg)
same("a picture with a password becomes a PDF", rules(png).settle(ShareOptions(locks: true, password: "a")).format, .pdf)
do {
    let off = one.settle(ShareOptions(format: .pdf, locks: false, password: "secret"))
    same("off means gone", off.password, "")
    let mixed = rules(word, pdf)
    check("mixed files need a ZIP for a password", !mixed.canLock(ShareOptions(format: .pdf)) && mixed.canLock(ShareOptions(format: .pdf, zip: true)))
    let left = mixed.settle(ShareOptions(format: .pdf, zip: false, locks: true, password: "secret"))
    check("the ZIP switched off takes the password along", !left.locks && left.password.isEmpty)
    check("Word can't get smaller", !rules(word).canCompress(ShareOptions()) && !mixed.settle(ShareOptions(format: .pdf, compress: true)).compress)
    check("a song can only be locked in a ZIP", !rules(sound).canLock(ShareOptions()) && rules(sound).canLock(ShareOptions(zip: true)))
    let word = rules(word)
    check("Word that becomes a PDF can have a password", word.canLock(ShareOptions(format: .pdf)) && !word.canLock(ShareOptions()))
}
do {
    var big = pdf
    big.size = 300_000_000
    let r = rules(big)
    check("too big to get smaller", !r.canCompress(ShareOptions(format: .pdf)) && r.canCompress(ShareOptions(format: .jpg)))
    let o = r.settle(ShareOptions(format: .jpg, compress: true, locks: true, password: "a"))
    check("a big one: the password wins", o.locks && !o.compress && o.format == .pdf)
    big.scanned = true
    check("a scan of any size", rules(big).canCompress(ShareOptions(format: .pdf)))
}
// Whatever is switched, what comes out goes together, and nothing changes once it is right.
let kinds = [pdf, scan, jpg, png, word, text, sound]
for a in kinds { for b in kinds + [a] {
    for r in [rules(a), rules(a, b)] { for format in [nil] + ConvertFormat.allCases.map({ Optional($0) }) { for bits in 0..<8 {
        let o = r.settle(ShareOptions(format: format, zip: bits & 1 > 0, compress: bits & 2 > 0, locks: bits & 4 > 0, password: "a"))
        check("\(a.ext) \(b.ext) \(o.format?.ext ?? "-") \(bits)", r.allowed(o).contains(o.format) && r.settle(o) == o && (!o.locks || r.canLock(o)) && (!o.compress || r.canCompress(o)) && (o.zip == (bits & 1 > 0)))
        // A password that was asked for is on every file that leaves, or on the ZIP.
        if o.locks, !o.zip { check("locked", r.items.allSatisfy { !r.untouched($0, o) } && o.format == .pdf) }
    } } }
} }

// What leaves as it is.
check("a PDF as PDF", one.untouched(pdf, ShareOptions(format: .pdf)) && one.untouched(pdf, ShareOptions(format: .pdf, zip: true, locks: true)))
check("not with a password", !one.untouched(pdf, ShareOptions(format: .pdf, locks: true)))
do {
    var locked = pdf
    locked.locked = true
    let r = rules(locked)
    check("its password stays, or is gone", !r.opened(ShareOptions(format: .pdf)) && r.opened(ShareOptions(format: .jpg)) && !r.opened(ShareOptions(format: .pdf, locks: true)))
}
check("text to paste", rules(text).canCopy(ShareOptions()) && one.canCopy(ShareOptions(format: .text)) && !one.canCopy(ShareOptions(format: .text, zip: true)) && !one.canCopy(ShareOptions(format: .pdf)) && rules(text, pdf).canCopy(ShareOptions(format: .text)))

// Names and words.
same("a ZIP of one", one.zipName, "Letter")
same("of a folder", rules(pdf, scan, folder: "Bills").zipName, "Bills")
same("of several", rules(pdf, scan).zipName, "PrintJet archive")
do {
    var taken: Set<String> = []
    same("taken names", ["a.pdf", "A.pdf", "a.pdf", "b", "b"].map { ShareRules.free($0, &taken) }, ["a.pdf", "A_1.pdf", "a_2.pdf", "b", "b_1"])
}
same("subject", rules(pdf, scan).subject(ShareOptions()), "PrintJet: Letter, Scan")
same("no password in it", rules(pdf).subject(ShareOptions(zip: true, locks: true, password: "secret")), "PrintJet: Letter")
same("a long one", ShareRules(items: Array(repeating: pdf, count: 100)).subject(ShareOptions()).count, 200)
same("few", [1, 2, 3, 5].map { n in ShareRules.few((1...n).map(String.init)) }, ["“1”", "“1” and “2”", "“1”, “2”, “3”", "“1”, “2”, “3” and 2 more"])

// Sizes.
same("a picture as JPG", rules(jpg).guess(ShareOptions(format: .jpg), .optimal), Int64((2_000_000 * 0.6 * 0.36 * 0.85).rounded()))
same("a page of letters as JPG", one.guess(ShareOptions(format: .jpg), .optimal), nil)
check("the more, the smaller", { let s = CompressLevel.allCases.map { rules(pdf, jpg).guess(ShareOptions(format: .pdf), $0)! }; return s[0] > s[1] && s[1] > s[2] }())
same("saved", [ShareRules.saved(100, 60), ShareRules.saved(100, 130), ShareRules.saved(0, 0)], ["−40%", "−0%", "−0%"])

print("Share: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
