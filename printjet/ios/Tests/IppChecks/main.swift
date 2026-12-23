import Foundation

// Checks for the direct IPP path: request encoding, response parsing, printer facts, format and
// address choice, and the raster encoders. Run with Tests/IppChecks/run.sh. Writes sample raster
// files into the folder given as the first argument, for the comparison with Android's encoder.

var failures = 0
var passed = 0
func check(_ ok: Bool, _ what: String, file: String = #file, line: Int = #line) {
    if ok { passed += 1 } else { failures += 1; print("FAIL line \(line): \(what)"); fflush(stdout) }
}

// MARK: - java.util.Random, for the same sample pixels as AndroidRaster.kt

struct JavaRandom {
    private var seed: Int64
    init(_ s: Int64) { seed = (s ^ 0x5DEECE66D) & ((1 << 48) - 1) }
    mutating func next(_ bits: Int) -> Int32 {
        seed = (seed &* 0x5DEECE66D &+ 0xB) & ((1 << 48) - 1)
        return Int32(truncatingIfNeeded: seed >> (48 - bits))
    }
    mutating func nextInt(_ bound: Int32) -> Int32 {
        if bound & -bound == bound { return Int32((Int64(bound) * Int64(next(31))) >> 31) }
        var bits: Int32, val: Int32
        repeat {
            bits = next(31)
            val = bits % bound
        } while bits &- val &+ (bound - 1) < 0
        return val
    }
}

func samplePage(_ p: Int, color: Bool) -> RasterPage {
    let w = 301, h = 401, bpp = color ? 3 : 1
    return RasterPage(width: w, height: h, dpi: 72, color: color) { y, into in
        var rnd = JavaRandom(Int64(p * 10_000 + y))
        for x in 0..<w {
            for k in 0..<bpp {
                let v: Int
                if y < 120 { v = 255 }
                else if y < 200 { v = (x / 37 + k + p) % 2 == 0 ? 0 : 200 }
                else if y < 300 { v = Int(rnd.nextInt(256)) }
                else { v = (x * 255 / w + k * 60 + p * 30) & 0xff }
                into[x * bpp + k] = UInt8(truncatingIfNeeded: v)
            }
        }
    }
}

func edgePage(color: Bool) -> RasterPage {
    let w = 389, bpp = color ? 3 : 1
    return RasterPage(width: w, height: 700, dpi: 150, color: color) { y, into in
        for x in 0..<w {
            for k in 0..<bpp {
                let v = y < 600 ? (x < 128 ? 10 : (x < 257 ? 20 : (x & 1) * 255)) : ((x * 7 + y * 13 + k) % 5) * 60
                into[x * bpp + k] = UInt8(truncatingIfNeeded: v)
            }
        }
    }
}

func encode(_ write: (RasterSink) throws -> Void) -> [UInt8] {
    var out: [UInt8] = []
    let sink = RasterSink { out += $0 }
    try! write(sink)
    return out
}

// MARK: - Raster

/// Reference decoder for one packed line, written from PWG 5102.4 §4.3.5.
func unpack(_ packed: [UInt8], width: Int, bpp: Int) -> [UInt8]? {
    var out = [UInt8](repeating: 0, count: width * bpp)
    var i = 0, x = 0
    while x < width {
        guard i < packed.count else { return nil }
        let c = Int(packed[i]); i += 1
        if c <= 127 {
            for r in 0...c { for k in 0..<bpp { out[(x + r) * bpp + k] = packed[i + k] } }
            i += bpp; x += c + 1
        } else {
            let n = 257 - c
            for k in 0..<n * bpp { out[x * bpp + k] = packed[i + k] }
            i += n * bpp; x += n
        }
    }
    return x == width && i == packed.count ? out : nil
}

var rng = SystemRandomNumberGenerator()
for bpp in [1, 3] {
    for width in [1, 2, 3, 127, 128, 129, 130, 300, 1000] {
        for trial in 0..<20 {
            var line = [UInt8](repeating: 0, count: width * bpp)
            var x = 0
            while x < width {
                let kind = (trial + Int.random(in: 0..<3, using: &rng)) % 3
                let len = min(width - x, 1 + Int.random(in: 0..<(kind == 1 ? 300 : 5), using: &rng))
                var px = (0..<bpp).map { _ in UInt8.random(in: 0...255, using: &rng) }
                for k in 0..<len {
                    if kind == 0 { px = (0..<bpp).map { _ in UInt8.random(in: 0...255, using: &rng) } }
                    for b in 0..<bpp { line[(x + k) * bpp + b] = px[b] }
                }
                x += len
            }
            let packed = Raster.packLine(line, width: width, bpp: bpp)
            check(unpack(packed, width: width, bpp: bpp) == line, "packLine round trip bpp=\(bpp) width=\(width)")
            check(packed.count <= line.count + width + 8, "packLine fits its buffer")
        }
    }
}

let solid = RasterPage(width: 2480, height: 3508, dpi: 300, color: true) { _, into in
    for i in 0..<into.count { into[i] = 255 }
}
let solidBytes = encode { try Raster.writePwg($0, sheet: RasterSheet(widthPoints: 595, heightPoints: 842, mediaKeyword: "iso_a4_210x297mm"), pages: [solid]) }
check(solidBytes.count < 4 + 1796 + 2_000, "a blank A4 page packs to almost nothing (\(solidBytes.count) bytes)")
check(Array(solidBytes.prefix(4)) == Array("RaS2".utf8), "PWG sync word")

let greyPage = RasterPage(width: 2550, height: 3300, dpi: 300, color: false) { _, _ in }
let h = Raster.pwgHeader(sheet: RasterSheet(widthPoints: 612, heightPoints: 792, mediaKeyword: "na_letter_8.5x11in", duplex: true), page: greyPage, totalPages: 3)
func be32(_ b: [UInt8], _ o: Int) -> Int { Int(b[o]) << 24 | Int(b[o + 1]) << 16 | Int(b[o + 2]) << 8 | Int(b[o + 3]) }
check(h.count == 1796, "PWG header size")
check(String(decoding: h[0..<9], as: UTF8.self) == "PwgRaster", "MediaClass")
for (o, v) in [(272, 1), (276, 300), (280, 300), (352, 612), (356, 792), (372, 2550), (376, 3300), (388, 8), (392, 2550), (400, 18), (420, 1), (452, 3)] {
    check(be32(h, o) == v, "PWG header offset \(o) = \(v), got \(be32(h, o))")
}
check(String(decoding: h[1732..<1750], as: UTF8.self) == "na_letter_8.5x11in", "cupsPageSizeName")

// URF: header then the page header at offset 12.
let urf = encode { try Raster.writeUrf($0, sheet: RasterSheet(widthPoints: 288, heightPoints: 432, mediaKeyword: "x", duplex: true, tumble: false), pages: [samplePage(0, color: true)]) }
check(Array(urf.prefix(8)) == Array("UNIRAST".utf8) + [0], "URF sync word")
check(be32(urf, 8) == 1, "URF page count")
check(Array(urf[12..<16]) == [24, 1, 3, 4], "URF bpp, colour space, duplex, quality")
check(be32(urf, 24) == 301 && be32(urf, 28) == 401 && be32(urf, 32) == 72, "URF width, height, dpi")

// Sample files for run.sh's comparison with AndroidRaster.kt.
if CommandLine.arguments.count > 1 {
    let dir = URL(fileURLWithPath: CommandLine.arguments[1])
    try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    for color in [true, false] {
        let pages = [samplePage(0, color: color), samplePage(1, color: color), edgePage(color: color)]
        let tag = color ? "rgb" : "gray"
        for (sheet, name) in [
            (RasterSheet(widthPoints: 288, heightPoints: 432, mediaKeyword: "na_index-4x6_4x6in"), "simplex"),
            (RasterSheet(widthPoints: 595, heightPoints: 842, mediaKeyword: "iso_a4_210x297mm", duplex: true, tumble: true), "tumble"),
        ] {
            let pwg = encode { try Raster.writePwg($0, sheet: sheet, pages: pages) }
            let urf = encode { try Raster.writeUrf($0, sheet: sheet, pages: pages) }
            try! Data(pwg).write(to: dir.appendingPathComponent("\(tag)-\(name).pwg"))
            try! Data(urf).write(to: dir.appendingPathComponent("\(tag)-\(name).urf"))
        }
    }
}

// MARK: - IPP requests

func attr(_ tag: UInt8, _ name: String, _ value: String) -> [UInt8] {
    let n = Array(name.utf8), v = Array(value.utf8)
    return [tag, UInt8(n.count >> 8), UInt8(n.count & 0xff)] + n + [UInt8(v.count >> 8), UInt8(v.count & 0xff)] + v
}

let endpoint = IppEndpoint(host: "192.168.1.58", port: 631, path: "ipp/print")!
check(endpoint.httpURL.absoluteString == "http://192.168.1.58:631/ipp/print", "endpoint http URL")
check(endpoint.printerURI == "ipp://192.168.1.58:631/ipp/print", "endpoint printer-uri")

// Print-Job, as IppPrinter.buildRequest writes it (plus print-quality, which Android doesn't send).
let job = IppRequest.job(.printJob, endpoint: endpoint, format: .pwg, title: "Holiday",
                         settings: IppJobSettings(sides: "one-sided", colorMode: "monochrome", media: "iso_a4_210x297mm"))
var expected: [UInt8] = [0x01, 0x01, 0x00, 0x02, 0, 0, 0, 1, 0x01]
expected += attr(0x47, "attributes-charset", "utf-8")
expected += attr(0x48, "attributes-natural-language", "en")
expected += attr(0x45, "printer-uri", "ipp://192.168.1.58:631/ipp/print")
expected += attr(0x42, "requesting-user-name", "PrintJet")
expected += attr(0x42, "job-name", "Holiday")
expected += attr(0x49, "document-format", "image/pwg-raster")
expected += [0x02]
expected += attr(0x44, "media", "iso_a4_210x297mm")
expected += attr(0x44, "sides", "one-sided")
expected += attr(0x44, "print-color-mode", "monochrome")
expected += [0x03]
check([UInt8](job.encoded) == expected, "Print-Job bytes match the Android request")

let v2 = IppRequest.job(.printJob, endpoint: endpoint, format: .pdf, title: " ", settings: IppJobSettings(), version: 0x0200)
check(Array([UInt8](v2.encoded).prefix(4)) == [0x02, 0x00, 0x00, 0x02], "IPP 2.0 retry header")
check([UInt8](v2.encoded).suffix(2) == [UInt8(ascii: "f"), 0x03], "no job group when nothing is set")
check(String(decoding: [UInt8](v2.encoded), as: UTF8.self).contains("PrintJet job"), "blank title becomes PrintJet job")

let quality = IppRequest.job(.validateJob, endpoint: endpoint, format: .pdf, title: "x", settings: IppJobSettings(quality: 5))
check([UInt8](quality.encoded).suffix(24) == [0x02, 0x23, 0, 13] + Array("print-quality".utf8) + [0, 4, 0, 0, 0, 5, 0x03], "print-quality is an enum")
check([UInt8](quality.encoded)[3] == 0x04, "Validate-Job operation id")

let gpa = [UInt8](IppRequest.printerAttributes(endpoint).encoded)
check(gpa[3] == 0x0B, "Get-Printer-Attributes operation id")
let gpaText = String(decoding: gpa, as: UTF8.self)
for name in ["marker-levels", "marker-colors", "document-format-supported", "urf-supported"] {
    check(gpaText.contains(name), "Get-Printer-Attributes asks for \(name)")
}
let gja = [UInt8](IppRequest.jobAttributes(endpoint, jobID: 77).encoded)
check(gja[3] == 0x09, "Get-Job-Attributes operation id")
let jobIDBytes: [UInt8] = [0x21, 0, 6] + Array("job-id".utf8) + [0, 4, 0, 0, 0, 77]
check((0...(gja.count - jobIDBytes.count)).contains { Array(gja[$0..<$0 + jobIDBytes.count]) == jobIDBytes }, "job-id is an integer")

// MARK: - IPP responses

func int32(_ tag: UInt8, _ name: String, _ v: Int32) -> [UInt8] {
    let n = Array(name.utf8), u = UInt32(bitPattern: v)
    return [tag, 0, UInt8(n.count)] + n + [0, 4, UInt8(u >> 24), UInt8((u >> 16) & 0xff), UInt8((u >> 8) & 0xff), UInt8(u & 0xff)]
}
var resp: [UInt8] = [0x02, 0x00, 0x00, 0x00, 0, 0, 0, 1, 0x01]
resp += attr(0x47, "attributes-charset", "utf-8")
resp += [0x04]
resp += attr(0x42, "printer-name", "HP Smart Tank")
resp += attr(0x41, "printer-make-and-model", "HP Smart Tank 580-590 series")
resp += int32(0x23, "printer-state", 3)
resp += attr(0x44, "printer-state-reasons", "media-empty-report")
resp += attr(0x44, "", "marker-supply-low-warning")
resp += attr(0x22, "printer-is-accepting-jobs", "\u{1}")
resp += attr(0x49, "document-format-supported", "image/URF")
resp += attr(0x49, "", "image/pwg-raster")
// A collection in the middle must not end the attribute list or leak its members.
resp += [0x34, 0, 9] + Array("media-col".utf8) + [0, 0]
resp += attr(0x4A, "", "media-size")
resp += [0x34, 0, 0, 0, 0]
resp += attr(0x4A, "", "x-dimension")
resp += int32(0x21, "", 21000)
resp += [0x37, 0, 0, 0, 0]
resp += [0x37, 0, 0, 0, 0]
resp += attr(0x44, "sides-supported", "one-sided")
resp += attr(0x44, "", "two-sided-long-edge")
resp += attr(0x44, "urf-supported", "RS300-600")
resp += attr(0x44, "", "SRGB24")
let resName = Array("pwg-raster-document-resolution-supported".utf8)
resp += [0x32, 0, UInt8(resName.count)] + resName + [0, 9, 0, 0, 1, 0x2c, 0, 0, 1, 0x2c, 3]
resp += attr(0x41, "marker-names", "Black ink")
resp += attr(0x41, "", "Tri-color ink")
resp += int32(0x21, "marker-levels", 64)
resp += int32(0x21, "", -3)
resp += attr(0x42, "marker-colors", "#000000")
resp += attr(0x42, "", "#00FFFF#FF00FF#FFFF00")
resp += attr(0x44, "marker-types", "ink-cartridge")
resp += attr(0x44, "", "ink-cartridge")
resp += [0x03]

let parsed = IppResponse.parse(Data(resp))!
check(parsed.ok && parsed.version == 0x0200, "status and version")
let info = IppPrinterInfo(parsed)
check(info.name == "HP Smart Tank" && info.model == "HP Smart Tank 580-590 series", "name and model")
check(info.state == 3 && info.stateLabel == "Idle", "printer-state")
check(info.acceptingJobs == true, "printer-is-accepting-jobs")
check(info.reasonLabels == ["Out of paper", "Ink low"], "reasons in words: \(info.reasonLabels)")
check(info.formats == ["image/urf", "image/pwg-raster"], "formats lower-cased: \(info.formats)")
check(parsed.attributes["x-dimension"] == nil && parsed.attributes["media-size"] == nil, "collection members skipped")
check(info.duplex == true && info.sides.count == 2, "sides after a collection")
check(info.pwgResolutions == [300], "resolution value")
check(info.markers.count == 2, "two markers: \(parsed.attributes.keys.sorted())")
if info.markers.count == 2 {
check(info.markers[0] == PrinterMarker(name: "Black ink", level: 64, colors: ["#000000"], type: "ink-cartridge"), "black marker \(info.markers[0])")
check(info.markers[1].level == nil && info.markers[1].someLeft && info.markers[1].colors.count == 3, "tri-colour marker with level -3")
}
check(IppResponse.parse(Data([1, 1, 0])) == nil, "short reply")
let cut = IppResponse.parse(Data(Array(resp.prefix(60))))
check(cut != nil && cut!.attributes["printer-name"] == nil, "a cut-off reply keeps what was read")

var jobReply: [UInt8] = [0x01, 0x01, 0x00, 0x01, 0, 0, 0, 1, 0x01]
jobReply += attr(0x47, "attributes-charset", "utf-8")
jobReply += [0x02] + int32(0x21, "job-id", 412) + int32(0x23, "job-state", 5)
jobReply += [0x03]
let jr = IppResponse.parse(Data(jobReply))!
check(jr.ok && jr.status == 1 && jr.int("job-id") == 412 && jr.int("job-state") == 5, "Print-Job reply")
check(IppStatus.name(0x040A) == "document format not supported", "status names")

// MARK: - Choices

check(DirectFormat.choose([]) == .pdf, "unknown formats: PDF")
check(DirectFormat.choose(["image/urf", "application/PDF"]) == .pdf, "PDF first")
check(DirectFormat.choose(["image/urf", "image/pwg-raster", "image/jpeg"]) == .pwg, "PWG before URF, as on Android")
check(DirectFormat.choose(["image/urf", "image/jpeg"]) == .urf, "URF")
check(DirectFormat.choose(["image/jpeg"]) == nil, "JPEG only: left to AirPrint")

check(RasterChoice.choose(format: .urf, info: info, wantColor: true) == RasterChoice(dpi: 300, color: true), "URF 300 dpi colour")
var w8 = info
w8.urf = ["RS600", "W8"]
check(RasterChoice.choose(format: .urf, info: w8, wantColor: true) == RasterChoice(dpi: 600, color: false), "URF W8 only: 600 dpi grey")
var pwgOnly = info
pwgOnly.pwgResolutions = [150, 600]
pwgOnly.pwgTypes = ["sgray_8", "srgb_8"]
check(RasterChoice.choose(format: .pwg, info: pwgOnly, wantColor: true) == RasterChoice(dpi: 150, color: true), "nearest resolution to 300")
check(RasterChoice.choose(format: .pwg, info: nil, wantColor: false) == RasterChoice(dpi: 300, color: false), "unknown: 300 dpi")

let urls = [
    URL(string: "ipps://HP%20Smart%20Tank._ipps._tcp.local.")!,
    URL(string: "ipp://HP%20Smart%20Tank._ipp._tcp.local.")!,
    URL(string: "ipp://192.168.1.58:631/ipp/print")!,
    URL(string: "ipps://192.168.1.58:443/ipp/print")!,
    URL(string: "ipp://192.168.1.77:8631/printers/q")!,
]
let cands = IppEndpoint.candidates(urls)
check(cands.map(\.httpURL.absoluteString) == ["http://192.168.1.58:631/ipp/print", "http://192.168.1.77:8631/printers/q"], "candidates: \(cands.map(\.httpURL.absoluteString))")
check(IppEndpoint.candidates([URL(string: "ipp://192.168.1.9")!]).first?.printerURI == "ipp://192.168.1.9:631/ipp/print", "default port and path")
check(endpoint.withPath("")?.printerURI == "ipp://192.168.1.58:631/", "root path")

var o = PrintOptions()
o.paper = .a4
o.color = .grayscale
let s1 = IppJobSettings(options: o, duplex: nil, info: info)
check(s1 == IppJobSettings(sides: "one-sided", colorMode: "monochrome", media: "iso_a4_210x297mm"), "settings from options: \(s1)")
var noSides = info
noSides.sides = []
noSides.media = ["na_letter_8.5x11in"]
o.quality = .best
let s2 = IppJobSettings(options: o, duplex: nil, info: noSides)
check(s2.sides == nil && s2.media == nil && s2.quality == 5, "unsupported media left out: \(s2)")
check(IppJobSettings(options: o, duplex: .short, info: nil).sides == "two-sided-short-edge", "duplex short edge")
check(Paper.allCases.allSatisfy { !$0.pwgKeyword.isEmpty }, "every paper has a media name")

// MARK: - Cancel print: Create-Job, Send-Document, Cancel-Job, Get-Jobs (RFC 8011)

let opHead: (UInt8) -> [UInt8] = { op in
    [0x01, 0x01, 0x00, op, 0, 0, 0, 1, 0x01]
        + attr(0x47, "attributes-charset", "utf-8")
        + attr(0x48, "attributes-natural-language", "en")
        + attr(0x45, "printer-uri", "ipp://192.168.1.58:631/ipp/print")
}
let user = attr(0x42, "requesting-user-name", "PrintJet")
let boolTrue: (String) -> [UInt8] = { name in [0x22, 0, UInt8(name.utf8.count)] + Array(name.utf8) + [0, 1, 1] }

// Cancel-Job: the job named right after printer-uri, then the user that sent it.
let cancelBytes = [UInt8](IppRequest.cancelJob(endpoint, jobID: 412).encoded)
check(cancelBytes == opHead(0x08) + int32(0x21, "job-id", 412) + user + [0x03], "Cancel-Job bytes")
check([UInt8](IppRequest.cancelJob(endpoint, jobID: 9, version: 0x0200).encoded).prefix(4) == [0x02, 0x00, 0x00, 0x08], "Cancel-Job over IPP 2.0")

// Create-Job: like Print-Job without document-format, with the job's settings.
let create = [UInt8](IppRequest.createJob(endpoint, title: "Holiday",
                                          settings: IppJobSettings(sides: "one-sided", media: "iso_a4_210x297mm")).encoded)
check(create == opHead(0x05) + user + attr(0x42, "job-name", "Holiday")
      + [0x02] + attr(0x44, "media", "iso_a4_210x297mm") + attr(0x44, "sides", "one-sided") + [0x03], "Create-Job bytes")
check(!String(decoding: create, as: UTF8.self).contains("document-format"), "Create-Job has no document-format")

// Send-Document: job-id, user, document-format, last-document = true.
let sendDoc = IppRequest.sendDocument(endpoint, jobID: 0, format: .pwg)
let sendBytes = [UInt8](sendDoc.encoded)
check(sendBytes == opHead(0x06) + int32(0x21, "job-id", 0) + user + attr(0x49, "document-format", "image/pwg-raster")
      + boolTrue("last-document") + [0x03], "Send-Document bytes")
// Written ahead with job-id 0, then given the id Create-Job answered, in place.
if let at = sendDoc.jobIDValueOffset {
    var patched = sendBytes
    patched.replaceSubrange(at..<at + 4, with: IppRequest.jobIDBytes(70_001))
    check(patched == [UInt8](IppRequest.sendDocument(endpoint, jobID: 70_001, format: .pwg).encoded), "job-id patched in place")
} else {
    check(false, "Send-Document has a job-id offset")
}
check(IppRequest.job(.printJob, endpoint: endpoint, format: .pdf, title: "x", settings: IppJobSettings()).jobIDValueOffset == nil,
      "Print-Job has no job-id")

// Get-Jobs: PrintJet's unfinished jobs.
let getJobs = [UInt8](IppRequest.getJobs(endpoint).encoded)
var getJobsExpected = opHead(0x0A) + user + attr(0x44, "which-jobs", "not-completed") + boolTrue("my-jobs")
getJobsExpected += attr(0x44, "requested-attributes", "job-id") + attr(0x44, "", "job-name")
getJobsExpected += attr(0x44, "", "job-state") + attr(0x44, "", "job-originating-user-name") + [0x03]
check(getJobs == getJobsExpected, "Get-Jobs bytes")

// Get-Job-Attributes now also names its job before the user.
let gjaStrict = [UInt8](IppRequest.jobAttributes(endpoint, jobID: 77).encoded)
let gjaHead = opHead(0x09) + int32(0x21, "job-id", 77) + user
check(Array(gjaStrict.prefix(gjaHead.count)) == gjaHead, "Get-Job-Attributes job-id after printer-uri")
check(String(decoding: gjaStrict, as: UTF8.self).contains("job-media-sheets-completed"), "asks for sheets completed")

// Get-Jobs answer: one group per job, kept apart.
func jobGroup(_ id: Int32, _ name: String?, _ state: Int32, _ owner: String?) -> [UInt8] {
    var g: [UInt8] = [0x02] + int32(0x21, "job-id", id)
    if let name { g += attr(0x42, "job-name", name) }
    g += int32(0x23, "job-state", state)
    if let owner { g += attr(0x42, "job-originating-user-name", owner) }
    return g
}
var jobsReply: [UInt8] = [0x01, 0x01, 0x00, 0x00, 0, 0, 0, 1, 0x01] + attr(0x47, "attributes-charset", "utf-8")
jobsReply += jobGroup(40, "Quarterly report", 5, "PrintJet")
jobsReply += jobGroup(41, "Quarterly report", 3, "PrintJet")
jobsReply += jobGroup(42, "Payroll", 3, "Accounts")          // someone else's
jobsReply += jobGroup(43, "Quarterly report", 9, "PrintJet")  // already printed
jobsReply += [0x03]
let jobsList = IppResponse.parse(Data(jobsReply))!
check(jobsList.jobs.count == 4, "four job groups: \(jobsList.jobs.count)")
check(jobsList.jobs[2]["job-name"]?.first == .string("Payroll"), "groups keep their own attributes")
check(jobsList.ints("job-id") == [40, 41, 42, 43], "all job-ids still in attributes")
check(jobsList.newestJob(named: "Quarterly report") == 41, "newest unfinished job of ours")
check(jobsList.newestJob(named: "Payroll") == nil, "another user's job is never picked")
check(jobsList.newestJob(named: "Holiday") == nil, "another name is never picked")
// The same document sent just before (41, still waiting) is never taken for the job being cancelled.
check(jobsList.newestJob(named: "Quarterly report", after: 41) == nil, "the job sent before isn't taken for this one")
check(jobsList.newestJob(named: "Quarterly report", after: 40) == 41, "a newer job still is")
var shortName: [UInt8] = [0x01, 0x01, 0x00, 0x00, 0, 0, 0, 1, 0x01] + attr(0x47, "attributes-charset", "utf-8")
shortName += jobGroup(7, "Quarterly re", 4, nil) + jobGroup(8, nil, 4, nil) + [0x03]
check(IppResponse.parse(Data(shortName))!.newestJob(named: "Quarterly report") == 7, "a shortened name matches; no name nor owner doesn't")
// nameWithLanguage (RFC 8010 §3.9): the name after its language, not the bytes read whole.
func withLanguage(_ tag: UInt8, _ name: String, _ value: String, lang: String = "en-us") -> [UInt8] {
    let n = Array(name.utf8), l = Array(lang.utf8), v = Array(value.utf8)
    var inner: [UInt8] = [UInt8(l.count >> 8), UInt8(l.count & 0xff)] + l
    inner += [UInt8(v.count >> 8), UInt8(v.count & 0xff)] + v
    var out: [UInt8] = [tag, UInt8(n.count >> 8), UInt8(n.count & 0xff)] + n
    out += [UInt8(inner.count >> 8), UInt8(inner.count & 0xff)] + inner
    return out
}
var langJobs: [UInt8] = [0x01, 0x01, 0x00, 0x00, 0, 0, 0, 1, 0x01] + attr(0x47, "attributes-charset", "utf-8")
langJobs += [0x02] + int32(0x21, "job-id", 90) + withLanguage(0x36, "job-name", "Boarding pass")
langJobs += int32(0x23, "job-state", 5) + withLanguage(0x36, "job-originating-user-name", "PrintJet")
langJobs += [0x04] + withLanguage(0x35, "printer-state-message", "Out of paper", lang: "fr") + [0x03]
let langReply = IppResponse.parse(Data(langJobs))!
check(langReply.jobs.first?["job-name"]?.first == .string("Boarding pass"), "nameWithLanguage reads as the name")
check(langReply.newestJob(named: "Boarding pass") == 90, "a job named with a language is found")
check(langReply.string("printer-state-message") == "Out of paper", "textWithLanguage reads as the text")
check(jr.jobs.count == 1 && jr.jobs[0]["job-id"]?.first == .integer(412), "Print-Job reply's job group")

// operations-supported: Create-Job and Send-Document make the job before its pages.
var opsReply: [UInt8] = [0x01, 0x01, 0x00, 0x00, 0, 0, 0, 1, 0x01, 0x04]
for (i, op) in [2, 4, 5, 6, 8, 9, 10, 11].enumerated() { opsReply += int32(0x23, i == 0 ? "operations-supported" : "", Int32(op)) }
opsReply += [0x03]
let opsInfo = IppPrinterInfo(IppResponse.parse(Data(opsReply))!)
check(opsInfo.operations == [2, 4, 5, 6, 8, 9, 10, 11] && opsInfo.createsJobs, "operations-supported: Create-Job and Send-Document")
check(!info.createsJobs, "no operations-supported: Print-Job")
check(String(decoding: gpa, as: UTF8.self).contains("operations-supported"), "Get-Printer-Attributes asks for operations-supported")
check(IppStatus.notPossible == 0x0404 && IppStatus.name(IppStatus.notPossible) == "not possible", "client-error-not-possible")

// MARK: - Cancel print: what Cancel-Job's answer means (StopReport.afterCancel)

/// The app's Printing is UIKit: only its AirPrint wording is needed here.
enum Printing { static let cannotCancel = "AirPrint already has the job." }

let accepted = StopReport.CancelReply.ipp(0x0000)
let cantStop = StopReport.CancelReply.ipp(IppStatus.notPossible)
let gone = StopReport.CancelReply.ipp(IppStatus.notFound)
func after(_ reply: StopReport.CancelReply, _ state: Int?, sheets: Int? = nil, sent: Int?) -> StopReport {
    StopReport.afterCancel(reply, state: state, sheets: sheets, percentSent: sent)
}
// Accepted while the printer still says processing (processing-to-stop-point): cancelled, not "Printing".
check(after(accepted, 5, sheets: 2, sent: nil) == StopReport(kind: .stopped, sheetsDone: 2, jobState: 7), "accepted, still stopping")
check(after(accepted, 3, sent: 40) == StopReport(kind: .stopped, jobState: 7), "accepted while queued")
check(after(accepted, 7, sheets: 3, sent: 40) == StopReport(kind: .stopped, sheetsDone: 3, jobState: 7), "accepted and cancelled")
check(after(accepted, 8, sent: 40) == StopReport(kind: .stopped, jobState: 8), "accepted, aborted")
check(after(accepted, nil, sent: 40) == StopReport(kind: .stopped, jobState: 7), "accepted, state unknown")
check(after(accepted, 9, sheets: 4, sent: nil) == StopReport(kind: .alreadyFinished, jobState: 9), "accepted but already printed")
check(after(accepted, 9, sheets: 1, sent: 60) == StopReport(kind: .stopped, sheetsDone: 1), "a cut job is never called printed")
// Just after Create-Job, before any page went out.
check(after(accepted, 7, sent: 0) == StopReport(kind: .nothingSent, jobState: 7), "empty job cancelled: nothing sent")
check(after(gone, nil, sent: 0).kind == .nothingSent, "empty job gone: nothing sent")
// A cut upload: the printer never had all of the job, so it didn't finish it.
check(after(gone, nil, sent: 38) == StopReport(kind: .stopped), "cut upload, job gone: stopped, not finished")
check(after(cantStop, 9, sheets: 1, sent: 38) == StopReport(kind: .stopped, sheetsDone: 1), "cut upload the printer closed: stopped")
check(after(cantStop, 8, sent: 38) == StopReport(kind: .stopped, jobState: 8), "cut upload the printer aborted")
check(after(cantStop, 5, sent: 38) == StopReport(kind: .notPossible, jobState: 5), "cut upload still printing, can't stop")
// The whole job had gone out.
check(after(cantStop, 9, sheets: 2, sent: nil) == StopReport(kind: .alreadyFinished, jobState: 9), "printed before the cancel")
check(after(gone, nil, sent: 100).kind == .alreadyFinished, "whole job the printer let go of: finished")
check(after(cantStop, 7, sent: nil) == StopReport(kind: .stopped, jobState: 7), "cancelled at the printer already")
check(after(cantStop, 5, sent: nil) == StopReport(kind: .notPossible, jobState: 5), "still printing, can't stop")
check(after(cantStop, nil, sent: nil).kind == .notPossible, "can't stop, state unknown")
// Refusals keep their reason; no reply is no answer.
check(after(.ipp(0x0507), 5, sent: 50) == StopReport(kind: .refused("printer busy"), jobState: 5), "busy: refused with its reason")
check(after(.ipp(0x0401), nil, sent: nil).kind == .refused("forbidden"), "forbidden")
check(after(.http(401), nil, sent: nil).kind == .refused("HTTP 401"), "HTTP refusal")
check(after(.noAnswer, nil, sent: 20).kind == .noAnswer, "no answer")

// The words for each.
check(StopReport(kind: .stopped, sheetsDone: 2).message(sheets: 5, part: .whole)
      == "Stopped after 2 of 5 sheets. A sheet already printing may still come out.", "sheets printed before the stop")
check(StopReport(kind: .stopped).message(sheets: 5, part: .whole)
      == "The printer cancelled the job. Pages already sent to it may still come out.", "stopped, sheets unknown")
check(StopReport(kind: .nothingSent).message(sheets: 3, part: .sideOne) == "Nothing was sent to the printer.", "nothing sent")
check(StopReport(kind: .stoppedSending, percentSent: 38).message(sheets: nil, part: .whole).hasPrefix("Stopped sending at 38%."),
      "stopped sending at a percentage")
check(StopReport(kind: .airPrint).message(sheets: nil, part: .whole) == Printing.cannotCancel, "AirPrint can't be stopped")

// Too late: a job the printer had already printed in full stays printed, not cancelled.
let finished = StopReport(kind: .alreadyFinished, jobState: 9)
check(finished.printedAnyway(.whole), "already printed: stays printed")
check(finished.printedAnyway(.sideTwo), "side 2 already printed: both sides printed")
check(finished.message(sheets: 3, part: .sideTwo) == "Both sides printed. The printer had already finished side 2.", "side 2 words")
check(!finished.printedAnyway(.sideOne), "side 1 already printed: side 2 is still dropped")
check(!finished.printedAnyway(.turnOver), "at the turn-over side 2 is still dropped")
check(!StopReport(kind: .stopped).printedAnyway(.whole) && !StopReport(kind: .noAnswer).printedAnyway(.whole),
      "only a finished job counts as printed")

print("\(passed) checks passed, \(failures) failed")
exit(failures == 0 ? 0 : 1)
