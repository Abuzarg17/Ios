import Foundation
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

// Peak-memory check for printing ten 48 MP photos. See run.sh.

let photos = 10
let width = 8064, height = 6048
/// Most the new way may add to the process's footprint while previewing and printing 10 photos.
let limitMB = 400.0

func footprint() -> UInt64 {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
    let kr = withUnsafeMutablePointer(to: &info) {
        $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
            task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
        }
    }
    return kr == KERN_SUCCESS ? info.phys_footprint : 0
}

/// Samples the footprint every 2 ms on its own thread and keeps the highest.
final class PeakSampler {
    private let lock = NSLock()
    private var peak: UInt64 = 0
    private var running = true
    let base = footprint()

    init() {
        Thread.detachNewThread { [self] in
            while true {
                let now = footprint()
                lock.lock()
                peak = max(peak, now)
                let go = running
                lock.unlock()
                if !go { break }
                usleep(2000)
            }
        }
    }

    /// Peak growth over the starting footprint, in MB.
    func stop() -> Double {
        lock.lock(); running = false; peak = max(peak, footprint()); let p = peak; lock.unlock()
        return Double(p > base ? p - base : 0) / 1_048_576
    }
}

func fail(_ message: String) -> Never {
    print("FAIL: \(message)")
    exit(1)
}

func files(_ dir: URL) -> [URL] {
    (0..<photos).map { dir.appendingPathComponent("photo-\($0).heic") }
}

let args = CommandLine.arguments
guard args.count == 3 else { fail("usage: photo-memory make|after|before <dir>") }
let dir = URL(fileURLWithPath: args[2], isDirectory: true)
let a4 = CGSize(width: 595.28, height: 841.89)

switch args[1] {
case "make":
    // A camera-sized picture in Display P3: gradients and fine stripes, so it compresses like a
    // photo rather than a flat colour. Saved turned (EXIF orientation 6), like a portrait shot.
    let p3 = CGColorSpace(name: CGColorSpace.displayP3)!
    guard let ctx = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: p3,
                              bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { fail("no bitmap") }
    let colors = [CGColor(colorSpace: p3, components: [1, 0.1, 0.1, 1])!, CGColor(colorSpace: p3, components: [0.1, 0.3, 1, 1])!] as CFArray
    ctx.drawLinearGradient(CGGradient(colorsSpace: p3, colors: colors, locations: nil)!, start: .zero,
                           end: CGPoint(x: width, y: height), options: [])
    ctx.setStrokeColor(CGColor(colorSpace: p3, components: [1, 1, 0.2, 0.6])!)
    for i in stride(from: 0, to: width, by: 7) {
        ctx.setLineWidth(CGFloat(1 + i % 3))
        ctx.move(to: CGPoint(x: i, y: 0)); ctx.addLine(to: CGPoint(x: width - i / 2, y: height)); ctx.strokePath()
    }
    guard let image = ctx.makeImage() else { fail("no image") }
    let first = files(dir)[0]
    let props: [CFString: Any] = [kCGImagePropertyOrientation: 6, kCGImageDestinationLossyCompressionQuality: 0.8]
    var made = false
    if let dest = CGImageDestinationCreateWithURL(first as CFURL, UTType.heic.identifier as CFString, 1, nil) {
        CGImageDestinationAddImage(dest, image, props as CFDictionary)
        made = CGImageDestinationFinalize(dest)
    }
    if !made {
        // No HEIC encoder on this Mac: JPEG with the same content (ImageIO reads by content, not name).
        guard let dest = CGImageDestinationCreateWithURL(first as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else { fail("no encoder") }
        CGImageDestinationAddImage(dest, image, props as CFDictionary)
        guard CGImageDestinationFinalize(dest) else { fail("couldn't write the photo") }
    }
    for url in files(dir).dropFirst() {
        try? FileManager.default.removeItem(at: url)
        try! FileManager.default.copyItem(at: first, to: url)
    }
    let bytes = (try? FileManager.default.attributesOfItem(atPath: first.path)[.size] as? Int) ?? 0
    print("Made \(photos) photos, \(width)×\(height) Display P3, \(made ? "HEIC" : "JPEG"), \(bytes / 1024) KB each")

case "after":
    // The app's way: file-backed sources, cached screen previews, then the PDF written page by
    // page with each photo decoded at 300 dpi for A4 and kept as JPEG.
    let start = Date()
    let sampler = PeakSampler()
    let sources = files(dir).map { PhotoSource(file: $0, ownsFile: false) }
    guard sources.allSatisfy({ $0 != nil }) else { fail("couldn't open the photos") }
    let all = sources.compactMap { $0 }
    guard all[0].pixelSize == CGSize(width: height, height: width) else {
        fail("EXIF orientation not applied: \(all[0].pixelSize)")
    }
    for s in all { _ = s.preview(needing: 720) }
    guard let preview = all[0].preview(needing: 720), max(preview.width, preview.height) == PhotoSource.previewPixels,
          preview.width < preview.height else { fail("preview size or orientation wrong") }
    guard preview.colorSpace?.name == CGColorSpace.sRGB else { fail("preview not sRGB") }
    let previewMB = sampler.stop()
    let previewTime = Date().timeIntervalSince(start)

    let sampler2 = PeakSampler()
    let out = dir.appendingPathComponent("after.pdf")
    let drawing = PhotoDrawing.print()
    try! PDFStream.write(to: out, pageSize: a4, pages: all.count) { i, cg in
        let photo = all[i]
        let box = CGRect(origin: .zero, size: a4).insetBy(dx: 18, dy: 18)
        let s = min(box.width / photo.pixelSize.width, box.height / photo.pixelSize.height)
        let w = photo.pixelSize.width * s, h = photo.pixelSize.height * s
        drawing.draw(photo, in: CGRect(x: box.midX - w / 2, y: box.midY - h / 2, width: w, height: h), cg: cg)
    }
    let printMB = sampler2.stop()
    let total = Date().timeIntervalSince(start)
    guard let pdf = CGPDFDocument(out as CFURL), pdf.numberOfPages == photos else { fail("PDF pages wrong") }
    let pdfBytes = (try? FileManager.default.attributesOfItem(atPath: out.path)[.size] as? Int) ?? 0
    guard let printed = all[0].printImage(needing: (a4.height - 36) * PhotoSource.printPixelsPerPoint),
          printed.height > printed.width, printed.height >= 3300 else { fail("print image size wrong") }
    print(String(format: "AFTER: previews peak +%.0f MB (%.1f s); printing %d photos peak +%.0f MB; total %.1f s; PDF %.1f MB; print image %d×%d",
                 previewMB, previewTime, photos, printMB, total, Double(pdfBytes) / 1_048_576, printed.width, printed.height))
    if max(previewMB, printMB) > limitMB { fail(String(format: "peak memory +%.0f MB is over %.0f MB", max(previewMB, printMB), limitMB)) }
    print("PASS: peak stays under \(Int(limitMB)) MB")

case "before":
    // The old way: each photo decoded whole (UIImage(data:) keeps its decoded bitmap once a
    // preview has drawn it), and the job PDF built in memory with full-size pictures.
    let start = Date()
    let sampler = PeakSampler()
    var images: [CGImage] = []
    for url in files(dir) {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil),
              let image = CGImageSourceCreateImageAtIndex(src, 0, [kCGImageSourceShouldCacheImmediately: true] as CFDictionary)
        else { fail("decode") }
        images.append(image)
    }
    let data = NSMutableData()
    var box = CGRect(origin: .zero, size: a4)
    let ctx = CGContext(consumer: CGDataConsumer(data: data as CFMutableData)!, mediaBox: &box, nil)!
    for image in images {
        ctx.beginPDFPage(nil)
        let s = min(a4.width / CGFloat(image.width), a4.height / CGFloat(image.height))
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: CGFloat(image.width) * s, height: CGFloat(image.height) * s))
        ctx.endPDFPage()
    }
    ctx.closePDF()
    let mb = sampler.stop()
    print(String(format: "BEFORE: %d photos peak +%.0f MB; %.1f s; PDF %.1f MB", photos, mb, Date().timeIntervalSince(start),
                 Double(data.length) / 1_048_576))

default:
    fail("usage: photo-memory make|after|before <dir>")
}
