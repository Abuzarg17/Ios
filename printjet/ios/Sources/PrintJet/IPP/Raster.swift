import Foundation

/*
 PWG Raster (image/pwg-raster, PWG 5102.4) and Apple Raster (image/urf, AirPrint), ported line for
 line from the Android app's Raster.kt, which was checked against CUPS. The output must stay byte
 for byte the same as Android's for the same pixels: Tests/IppChecks/run.sh compares the two.
 Foundation only.
 */

/// One page of 8-bit pixels, rows top to bottom. Colour pages carry 3 bytes per pixel (sRGB),
/// grey pages 1 (sGray, 0 = black). Rows are pulled one at a time, so a 300 dpi page never sits
/// in memory twice.
struct RasterPage {
    var width: Int
    var height: Int
    var dpi: Int
    var color: Bool
    /// Fills the buffer (bytesPerLine long) with row y.
    var readRow: (_ y: Int, _ into: UnsafeMutableBufferPointer<UInt8>) -> Void

    var bytesPerPixel: Int { color ? 3 : 1 }
    var bytesPerLine: Int { width * bytesPerPixel }
}

/// What the page header needs to know about the sheet.
struct RasterSheet {
    var widthPoints: Int
    var heightPoints: Int
    var mediaKeyword: String
    var duplex = false
    var tumble = false
}

/// Collects output and hands it on in 64 KB pieces (to a file, or to memory in the tests).
final class RasterSink {
    private var buffer: [UInt8] = []
    private let flushTo: ([UInt8]) throws -> Void

    init(_ flushTo: @escaping ([UInt8]) throws -> Void) {
        self.flushTo = flushTo
        buffer.reserveCapacity(1 << 16)
    }

    func byte(_ v: Int) throws { buffer.append(UInt8(truncatingIfNeeded: v)); try spill() }

    func int(_ v: Int) throws {
        let u = UInt32(truncatingIfNeeded: v)
        buffer += [UInt8(u >> 24), UInt8((u >> 16) & 0xFF), UInt8((u >> 8) & 0xFF), UInt8(u & 0xFF)]
        try spill()
    }

    func bytes<C: Collection>(_ b: C) throws where C.Element == UInt8 { buffer += b; try spill() }

    func flush() throws {
        guard !buffer.isEmpty else { return }
        try flushTo(buffer)
        buffer.removeAll(keepingCapacity: true)
    }

    private func spill() throws { if buffer.count >= 1 << 16 { try flush() } }
}

enum Raster {

    static let pwgHeaderSize = 1796
    private static let csSGray = 18
    private static let csSRGB = 19

    static func writePwg(_ out: RasterSink, sheet: RasterSheet, pages: [RasterPage], onPage: (Int) -> Void = { _ in }) throws {
        try out.bytes(Array("RaS2".utf8))
        for (index, page) in pages.enumerated() {
            onPage(index)
            try out.bytes(pwgHeader(sheet: sheet, page: page, totalPages: pages.count))
            try encodeLines(out, page)
        }
        try out.flush()
    }

    static func writeUrf(_ out: RasterSink, sheet: RasterSheet, pages: [RasterPage], onPage: (Int) -> Void = { _ in }) throws {
        try out.bytes(Array("UNIRAST".utf8))
        try out.byte(0)
        try out.int(pages.count)
        for (index, page) in pages.enumerated() {
            onPage(index)
            try out.byte(page.color ? 24 : 8)
            try out.byte(page.color ? 1 : 0) // 1 = sRGB, 0 = sGray
            try out.byte(!sheet.duplex ? 1 : (sheet.tumble ? 2 : 3))
            try out.byte(4) // quality: normal
            try out.int(0)
            try out.int(0)
            try out.int(page.width)
            try out.int(page.height)
            try out.int(page.dpi)
            try out.int(0)
            try out.int(0)
            try encodeLines(out, page)
        }
        try out.flush()
    }

    /// The 1796-byte cups_page_header2_t, big-endian, filled the way PWG 5102.4 asks.
    static func pwgHeader(sheet: RasterSheet, page: RasterPage, totalPages: Int) -> [UInt8] {
        var h = [UInt8](repeating: 0, count: pwgHeaderSize)
        func str(_ offset: Int, _ value: String) {
            // Kotlin's US_ASCII encoder writes "?" for anything outside ASCII.
            let b = value.unicodeScalars.map { $0.isASCII ? UInt8($0.value) : UInt8(ascii: "?") }
            for (i, c) in b.prefix(63).enumerated() { h[offset + i] = c }
        }
        func int(_ offset: Int, _ value: Int) {
            let u = UInt32(truncatingIfNeeded: value)
            h[offset] = UInt8(u >> 24)
            h[offset + 1] = UInt8((u >> 16) & 0xFF)
            h[offset + 2] = UInt8((u >> 8) & 0xFF)
            h[offset + 3] = UInt8(u & 0xFF)
        }
        str(0, "PwgRaster")                           // MediaClass
        int(272, sheet.duplex ? 1 : 0)                // Duplex
        int(276, page.dpi)                            // HWResolution
        int(280, page.dpi)
        int(340, 1)                                   // NumCopies (copies go in the job itself)
        int(352, sheet.widthPoints)                   // PageSize
        int(356, sheet.heightPoints)
        int(368, sheet.tumble ? 1 : 0)                // Tumble
        int(372, page.width)                          // cupsWidth
        int(376, page.height)                         // cupsHeight
        int(384, 8)                                   // cupsBitsPerColor
        int(388, page.bytesPerPixel * 8)              // cupsBitsPerPixel
        int(392, page.bytesPerLine)                   // cupsBytesPerLine
        int(396, 0)                                   // cupsColorOrder: chunky
        int(400, page.color ? csSRGB : csSGray)
        int(420, page.bytesPerPixel)                  // cupsNumColors
        int(452, totalPages)                          // TotalPageCount
        int(456, 1)                                   // CrossFeedTransform
        int(460, 1)                                   // FeedTransform
        str(1732, sheet.mediaKeyword)                 // cupsPageSizeName
        return h
    }

    private static func encodeLines(_ out: RasterSink, _ page: RasterPage) throws {
        let bpp = page.bytesPerPixel, bpl = page.bytesPerLine
        guard page.height > 0 else { return }
        var current = UnsafeMutableBufferPointer<UInt8>.allocate(capacity: bpl)
        var next = UnsafeMutableBufferPointer<UInt8>.allocate(capacity: bpl)
        let packed = UnsafeMutableBufferPointer<UInt8>.allocate(capacity: bpl + bpl / bpp + 8)
        current.initialize(repeating: 0)
        next.initialize(repeating: 0)
        defer { current.deallocate(); next.deallocate(); packed.deallocate() }

        var y = 0
        page.readRow(0, current)
        while y < page.height {
            var repeatCount = 1
            while y + repeatCount < page.height && repeatCount < 256 {
                page.readRow(y + repeatCount, next)
                if memcmp(next.baseAddress!, current.baseAddress!, bpl) != 0 { break }
                repeatCount += 1
            }
            try out.byte(repeatCount - 1)
            let n = packLine(UnsafeBufferPointer(current), width: page.width, bpp: bpp, into: packed)
            try out.bytes(UnsafeBufferPointer(rebasing: packed[0..<n]))
            y += repeatCount
            if y < page.height {
                // `next` already holds row y unless every row up to the limit matched.
                if repeatCount == 256 { page.readRow(y, next) }
                swap(&current, &next)
            }
        }
    }

    /**
     Packs one line. A control byte 0...127 repeats the next pixel n+1 times; 129...255 is
     followed by 257-n literal pixels. Returns the number of bytes written to [out], which must
     hold width * bpp + width + 8 bytes.
     */
    static func packLine(_ line: UnsafeBufferPointer<UInt8>, width: Int, bpp: Int, into out: UnsafeMutableBufferPointer<UInt8>) -> Int {
        var o = 0
        var x = 0
        @inline(__always) func same(_ a: Int, _ b: Int) -> Bool {
            for k in 0..<bpp where line[a * bpp + k] != line[b * bpp + k] { return false }
            return true
        }
        @inline(__always) func copy(_ from: Int, _ count: Int) {
            for k in 0..<count { out[o + k] = line[from + k] }
            o += count
        }
        while x < width {
            if x + 1 < width && same(x, x + 1) {
                var run = 2
                while x + run < width && run < 128 && same(x, x + run) { run += 1 }
                out[o] = UInt8(run - 1); o += 1
                copy(x * bpp, bpp)
                x += run
            } else {
                var run = 1
                while x + run < width && run < 128 && !(x + run + 1 < width && same(x + run, x + run + 1)) { run += 1 }
                out[o] = run == 1 ? 0 : UInt8(257 - run); o += 1
                copy(x * bpp, run * bpp)
                x += run
            }
        }
        return o
    }

    /// [packLine] on arrays, for the tests.
    static func packLine(_ line: [UInt8], width: Int, bpp: Int) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: line.count + width + 8)
        let n = line.withUnsafeBufferPointer { l in
            out.withUnsafeMutableBufferPointer { packLine(l, width: width, bpp: bpp, into: $0) }
        }
        return Array(out[0..<n])
    }
}
