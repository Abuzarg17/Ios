import Foundation

private func with(_ p: ScanRaster, _ look: ScanLook, _ fixes: ScanFix...) -> ScanRaster { ScanFilters.apply(p, look, fixes: Set(fixes)) }

/// Mean brightness of a patch of bare paper: top left, or bottom right where the shadow is.
private func bare(_ p: ScanRaster, _ x: Int, _ y: Int) -> Int { (0..<400).reduce(0) { $0 + ScanRaster.luma(p[x + $1 % 20, y + $1 / 20]) } / 400 }

private func isSame(_ a: ScanRaster, _ b: ScanRaster) -> Bool { a.width == b.width && a.height == b.height && (0..<a.count).allSatisfy { a.pixels[$0] == b.pixels[$0] } }

func looksChecks() {
    let shadow = MadeUp.lit(MadeUp.page(pencil: true), shadow: true), colour = MadeUp.lit(MadeUp.page(colours: true), shadow: true)
    MadeUp.show("look-shadow", ScanFilter.allCases.map { with(shadow, ScanLook(filter: $0)) })
    MadeUp.show("look-colour", ScanFilter.allCases.map { with(colour, ScanLook(filter: $0)) })
    MadeUp.show("look-office", (0..<4).map { with(shadow, ScanLook(filter: .office, texture: $0)) })

    // Shadows go where the filter whitens the paper, and at their soft edge.
    check("the shadow is dark", bare(shadow, 1140, 1500) < 130)
    for filter in [ScanFilter.blackWhite, .clear, .greyscale] {
        let done = with(shadow, ScanLook(filter: filter))
        check("\(filter) in the light", bare(done, 40, 40) > 240)
        check("\(filter) in the shade \(bare(done, 1140, 1500))", bare(done, 1140, 1500) > 235)
        let darkest = stride(from: 0, through: 1180, by: 20).map { bare(done, $0, 1350) }.min()!
        check("\(filter) at the shadow's edge \(darkest)", darkest > 235)
        // The stem of a letter in the shade is still dark.
        let ink = (640..<1090).map { ScanRaster.luma(done[$0, 1165]) }.min()!
        check("\(filter) keeps the writing in the shade \(ink)", ink < 110)
    }
    let photo = MadeUp.lit(MadeUp.page(colours: true))
    check("Original at 0 is the picture itself", isSame(with(photo, .plain), photo))
    check("Original at 50 is another", !isSame(with(photo, ScanLook(filter: .original)), photo))
    let grey = with(photo, ScanLook(filter: .greyscale))
    check("grey is grey", (0..<grey.count).allSatisfy { ScanRaster.red(grey.pixels[$0]) == ScanRaster.blue(grey.pixels[$0]) })

    // The curves, with the Android app's numbers.
    func bright(_ s: Int) -> [Int] { ScanFilters.curve(.bright, strength: s) }
    for s in [0, 19] { same("Bright \(s)", bright(s), Array(0...255)) }
    check("Bright makes grey paper white", bright(50)[190] >= 250 && bright(100)[190] == 255)
    check("and text dark, in steps", bright(50)[90] <= 30 && bright(100)[110] <= 30 && bright(20)[190] < bright(40)[190])
    func at(_ filter: ScanFilter, _ strength: Int, _ v: [Int]) -> [Int] { v.map { ScanFilters.curve(filter, strength: strength)[$0] } }
    let places = [0, 64, 128, 190, 200, 230, 255]
    for (f, s) in [(ScanFilter.blackWhite, 0), (.blackWhite, 50), (.blackWhite, 100), (.greyscale, 0), (.greyscale, 50), (.greyscale, 100), (.clear, 5), (.clear, 50), (.clear, 100), (.original, 0), (.original, 50), (.original, 100)] {
        let (got, want) = (at(f, s, places), expected(f, s, places))
        check("\(f) \(s): got \(got), want \(want)", zip(got, want).allSatisfy { abs($0 - $1) <= 1 })
    }
    same("Clear at 100 changes nothing", ScanFilters.curve(.clear, strength: 100), Array(0...255))
    same("Original at 0 changes nothing", ScanFilters.curve(.original, strength: 0), Array(0...255))

    // Auto.
    func colourful(_ p: ScanRaster) -> Bool { ScanSmall(p).isColourful }
    check("no colours in a shadow", !colourful(MadeUp.lit(MadeUp.page(), shadow: true)))
    check("yellow light is not a colour", !colourful(MadeUp.lit(MadeUp.page(), warm: true)))
    check("a picture has colours", colourful(photo) && colourful(MadeUp.lit(MadeUp.page(colours: true), shadow: true, warm: true)))
    check("Auto of a plain page is B/W", isSame(with(shadow, ScanLook(filter: .auto)), with(shadow, ScanLook(filter: .blackWhite))))
    check("Auto of a page with colours is Original", isSame(with(photo, ScanLook(filter: .auto)), with(photo, ScanLook(filter: .original))))

    // The four papers differ, and one is the same each time.
    let papers = (0..<4).map { with(MadeUp.page(), ScanLook(filter: .office, texture: $0)) }
    for i in 0..<4 { for j in 0..<i { check("papers \(j) and \(i)", !isSame(papers[i], papers[j])) } }
    check("paper 5 is paper 1", isSame(with(MadeUp.page(), ScanLook(filter: .office, texture: 5)), papers[1]))
    var chance = ScanChance(seed: 1)
    // java.util.Random(1).nextFloat(), three times.
    same("chance as on Android", (0..<3).map { _ in (chance.next() * 10000).rounded() }, [7309, 1005, 4101])

    // Any size, also the smallest.
    for (w, h) in [(1, 1), (3, 700), (700, 3), (49, 97)] {
        for f in ScanFilter.allCases { same("\(f) \(w) x \(h)", with(ScanRaster(width: w, height: h, filled: MadeUp.paper), ScanLook(filter: f)).count, w * h) }
    }
    let big = MadeUp.lit(MadeUp.page(), shadow: true).drawn(3000, 4000) { CGPoint(x: $0 * 0.4, y: $1 * 0.425) }
    for f in ScanFilter.allCases where CommandLine.arguments.contains("looks") {
        let start = Date()
        _ = with(big, ScanLook(filter: f))
        print("12 megapixels, \(f): \(Int(Date().timeIntervalSince(start) * 1000)) ms")
    }
}

/// The Android app's curves, worked out on their own with doubles.
private func expected(_ filter: ScanFilter, _ strength: Int, _ places: [Int]) -> [Int] {
    let t = Double(strength) / 100
    return places.map { i in
        let v = Double(i) / 255, steep = 3 * v * v - 2 * v * v * v, out: Double
        switch filter {
        case .blackWhite: out = (v - 0.7 - 0.1 * t) / 0.15
        case .greyscale: out = v * (0.5 + 2.5 * t) + 0.75 - 0.75 * (0.5 + 2.5 * t)
        case .clear: out = exp(log(max(v, 1e-12)) * 100 / Double(max(10, strength)))
        default:
            let more = max(0, 2 * t - 1)
            out = (v + 0.5 * t * (steep - v)) * (1 + 0.1 * more) - 0.05 * more + 0.15 * more
        }
        return Int((min(1, max(0, out)) * 255).rounded())
    }
}

private let skins = [MadeUp.rgb(225, 175, 150), MadeUp.rgb(205, 150, 120), MadeUp.rgb(140, 90, 65), MadeUp.rgb(85, 55, 42)]

func cleanUpChecks() {
    let clean = MadeUp.page(), needed = ScanCleanUp.needed
    same("a clean page", needed(clean), [])
    same("a colour picture is no finger", needed(MadeUp.page(colours: true)), [])
    same("a shadow", needed(MadeUp.lit(clean, shadow: true)), [.light])
    same("yellow light", needed(MadeUp.lit(clean, warm: true)), [.light])
    same("out of focus, softness \(ScanCleanUp.softness(MadeUp.blurred(clean, 2)))", needed(MadeUp.blurred(clean, 2)), [.sharpen])
    for skin in skins { same("fingers", needed(MadeUp.withFingers(clean, skin)).subtracting([.edges]), [.fingers]) }
    // A brown table has the colour of skin, too; either fix covers it.
    same("a folded corner", needed(MadeUp.foldedCorner()).subtracting([.fingers]), [.edges])

    let held = skins.map { MadeUp.withFingers(MadeUp.lit(clean, shadow: true), $0) }, without = held.map { with($0, .plain, .fingers) }
    MadeUp.show("fix-fingers", zip(held, without).flatMap { [$0, $1] })
    for p in without {
        let thumb = ScanRaster.luma(p[40, 765]), paper = ScanRaster.luma(p[40, 900])
        check("the thumb is gone: \(thumb), paper \(paper)", abs(thumb - paper) < 14)
        same("the text stays", (200..<400).map { p[$0, 295] }, (200..<400).map { held[0][$0, 295] })
    }
    let shade = MadeUp.lit(MadeUp.page(colours: true), shadow: true, warm: true), even = with(shade, .plain, .light)
    check("the light is even", abs(bare(even, 40, 40) - bare(even, 1140, 1500)) < 8)
    let soft = MadeUp.lit(MadeUp.blurred(clean, 2)), crisp = with(soft, .plain, .sharpen)
    let before = ScanCleanUp.softness(soft), after = ScanCleanUp.softness(crisp)
    check("crisper: \(before) -> \(after)", after < before * 0.85)
    let whole = with(MadeUp.foldedCorner(), .plain, .edges)
    check("the corner is paper again", ScanRaster.luma(whole[1190, 10]) > 235)
    MadeUp.show("fix-rest", shade, even, soft, crisp, MadeUp.foldedCorner(), whole)
}
