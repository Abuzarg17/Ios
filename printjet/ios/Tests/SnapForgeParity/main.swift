// Runs the Swift port on cases.json and writes swift.json, for parity.js to compare with SnapForge.
import Foundation

let input = try! JSONSerialization.jsonObject(with: Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))) as! [String: Any]
var out: [String: Any] = [:]
func ints(_ a: Any?) -> [Int] { (a as! [Any]).map { ($0 as! NSNumber).intValue } }
func dbl(_ a: Any?) -> Double { (a as! NSNumber).doubleValue }
func bytes(_ a: Any?) -> [UInt8] { ints(a).map { UInt8($0) } }
func preset(_ id: Any?) -> PassportPreset { PassportPreset.all.first { $0.id == id as! String }! }

out["lighting"] = (input["lighting"] as! [[String: Any]]).map { c -> [Int] in
    let l = ints(c["l"])
    var d = bytes(c["px"])
    Lighting(bright: l[0], contrast: l[1], shadows: l[2], highlights: l[3]).apply(&d)
    return d.map(Int.init)
}
out["flood"] = (input["flood"] as! [[String: Any]]).map { c -> [Int] in
    var d = bytes(c["px"])
    FloodFill.remove(&d, width: (c["w"] as! NSNumber).intValue, height: (c["h"] as! NSNumber).intValue, tolerance: (c["tol"] as! NSNumber).intValue)
    return d.map(Int.init)
}
out["matte"] = (input["matte"] as! [[String: Any]]).map { c -> [Int] in
    var d = bytes(c["px"])
    Matte.apply(&d, mask: bytes(c["mask"]), width: (c["w"] as! NSNumber).intValue, height: (c["h"] as! NSNumber).intValue)
    return d.map(Int.init)
}
out["stats"] = (input["stats"] as! [[String: Any]]).map { c -> [Double] in
    let s = PhotoStats.measure(rgba: bytes(c["px"]), w: (c["w"] as! NSNumber).intValue, h: (c["h"] as! NSNumber).intValue)!
    return [s.bgStd ?? -1, s.faceLum]
}
out["sheets"] = PassportPreset.all.map { p -> [String: Any] in
    let (l, plan) = SheetLayout.printSheet(cell: p.cell)
    let m = SheetLayout.cutMarksSheet(cell: p.cell)
    return ["id": p.id, "plan": [plan.w, plan.h, plan.cols, plan.rows, plan.count],
            "sheet": l.origins.flatMap { [Int($0.x), Int($0.y)] }, "marks": m.origins.flatMap { [Int($0.x), Int($0.y)] },
            "tlen": Int(m.markLength), "dims": p.dims, "frame": [Int(p.frame.width), Int(p.frame.height)],
            "single": JPEGFile.singleName(p), "cutname": JPEGFile.cutMarksName(p), "pdfname": JPEGFile.pdfName(p),
            "sheetinfo": "Fits \(plan.count) photos · \(plan.sizeText) @ 300 DPI", "eye": p.eyeLine]
}
out["fit"] = (input["fit"] as! [[String: Any]]).map { c -> [Double] in
    let p = preset(c["preset"]), img = CGSize(width: dbl(c["iw"]), height: dbl(c["ih"]))
    let f = PhotoFit.initial(image: img, frame: p.frame), r = PhotoFit.zoomRange(image: img, frame: p.frame)
    // The same head as SnapForge's model gives (eyes to chin / 0.55); parity.js gives SnapForge this eye line.
    let ey = CGFloat(dbl(c["ey"])), chin = ey + (CGFloat(dbl(c["cy"])) - ey) / 0.55 * Passport.eyesToChin
    let face = FaceMarks(eyeX: CGFloat(dbl(c["ex"])), eyeY: ey, rY: ey, lY: ey, chinY: chin)
    let a = PhotoFit.autoFit(face: face, preset: p, image: img, frame: p.frame)
    return [f.scale, f.offX, f.offY, r.lowerBound, r.upperBound, a.scale, a.offX, a.offY].map { Double($0) }
}
out["checks"] = (input["checks"] as! [[String: Any]]).map { c -> [String] in
    let p = preset(c["preset"])
    let face: FaceMarks? = (c["face"] as? [Any]).map { f in
        let v = f.map { CGFloat(($0 as! NSNumber).doubleValue) }
        return FaceMarks(eyeX: v[0], eyeY: v[1], rY: v[2], lY: v[3], chinY: v[1] + v[4] * Passport.eyesToChin)
    }
    let fit = PhotoFit(scale: CGFloat(dbl(c["scale"])), offX: CGFloat(dbl(c["offX"])), offY: CGFloat(dbl(c["offY"])))
    let st = c["stats"] as! [Any]
    let rows = PhotoCheck.rows(face: face, fit: fit, preset: p, frame: p.frame, removed: c["removed"] as! Bool,
                               stats: PhotoStats(bgStd: (st[0] as! NSNumber).doubleValue, faceLum: (st[1] as! NSNumber).doubleValue))
    return rows.map { "\($0.state)|\($0.label)|\($0.tip ?? "")" }
}
out["jpeg"] = (input["jpeg"] as! [[String: Any]]).map { c -> [[Int]] in
    let d = Data(bytes(c["buf"]))
    return [[UInt8](JPEGFile.settingDPI(d, dpi: (c["dpi"] as! NSNumber).intValue)).map(Int.init),
            [UInt8](JPEGFile.padded(d, to: (c["min"] as! NSNumber).intValue)).map(Int.init)]
}
let data = try! JSONSerialization.data(withJSONObject: out)
try! data.write(to: URL(fileURLWithPath: CommandLine.arguments[2]))
print("swift done")
