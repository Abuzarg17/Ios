import Foundation

func paperChecks() {
    func quad(_ v: [Double]) -> Corners { Corners((0..<4).map { CGPoint(x: v[2 * $0], y: v[2 * $0 + 1]) }) }
    func find(_ name: String, _ photo: ScanRaster, _ at: Corners) {
        let found = ScanPaperFinder.find(photo)
        let off = found.map { f in zip(f.all, at.all).map { $0.far($1) }.max()! }
        check("\(name): off by \(off.map { "\($0)" } ?? "nothing found")", (off ?? 1e9) < CGFloat(photo.width) * 0.015)
    }
    let straight = quad([120, 130, 880, 130, 880, 1210, 120, 1210]), tilted = quad([190, 120, 900, 230, 780, 1240, 80, 1090]), steep = quad([230, 250, 770, 240, 930, 1200, 70, 1220])
    let page = MadeUp.page()
    func on(_ c: Corners, _ p: ScanRaster? = nil, table: UInt32 = MadeUp.rgb(70, 50, 38)) -> ScanRaster { MadeUp.onTable(p ?? page, 1000, 1333, c, table: table) }
    let plain = on(tilted), light = MadeUp.lit(on(tilted, table: MadeUp.rgb(196, 190, 180)))
    find("straight", MadeUp.lit(on(straight)), straight)
    find("tilted", MadeUp.lit(plain), tilted)
    find("steep", MadeUp.lit(on(steep)), steep)
    find("shadow", MadeUp.lit(plain, shadow: true), tilted)
    find("warm", MadeUp.lit(plain, shadow: true, warm: true), tilted)
    find("light table", light, tilted)
    find("colours", MadeUp.lit(on(steep, MadeUp.page(colours: true))), steep)
    find("noisy", MadeUp.lit(on(steep), noise: 30), steep)
    MadeUp.show("paper", MadeUp.lit(plain, shadow: true), light)
    // The corners give the page back.
    let back = MadeUp.lit(plain).straightened(tilted, 600, 850)
    check("straightened: paper at the corners", [(5, 5), (594, 5), (594, 844), (5, 844)].allSatisfy { ScanRaster.luma(back[$0.0, $0.1]) > 170 })

    func none(_ name: String, _ p: ScanRaster) { check("\(name): \(String(describing: ScanPaperFinder.find(p)))", ScanPaperFinder.find(p) == nil) }
    none("a bare table", MadeUp.lit(ScanRaster(width: 1000, height: 1333, filled: MadeUp.rgb(90, 70, 50)), noise: 20))
    none("a page that fills the photo", MadeUp.lit(page, shadow: true))
    let scene = ScanRaster(width: 1000, height: 1333, filled: MadeUp.rgb(140, 180, 220))
    MadeUp.fill(scene, 0, 800, 1000, 533, MadeUp.rgb(80, 130, 60))
    MadeUp.disc(scene, 300, 500, 180, MadeUp.rgb(50, 100, 40))
    MadeUp.disc(scene, 760, 200, 70, MadeUp.rgb(255, 255, 0))
    none("a scene", scene)
    none("a tiny picture", ScanRaster(width: 20, height: 30))
}
