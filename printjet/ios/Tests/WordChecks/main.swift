import Foundation

// The Word converter's checks (WordChecks.swift). With "--dump <folder>", also converts each
// .docx in the folder to HTML in <folder>/swift-html, for comparing with the Android converter.
// With "--demo <file>", writes the sample notice instead.

let args = CommandLine.arguments
// "--demo <file>": writes the sample notice (WordSamples.demo, the simulator's word-* screens).
if args.count >= 3 && args[1] == "--demo" {
    try WordSamples.demo().write(to: URL(fileURLWithPath: args[2]))
    print("wrote \(args[2])")
    exit(0)
}
if args.count >= 3 && args[1] == "--dump" {
    let dir = URL(fileURLWithPath: args[2])
    let out = dir.appendingPathComponent("swift-html")
    try? FileManager.default.createDirectory(at: out, withIntermediateDirectories: true)
    let files = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
    for name in files.sorted() where name.hasSuffix(".docx") {
        let base = String(name.dropLast(5))
        do {
            let pkg = try DocxPackage(url: dir.appendingPathComponent(name))
            defer { pkg.close() }
            var options = WordOptions()
            options.pageNumbers = ProcessInfo.processInfo.environment["PJ_WORD_PAGENUM"] == "1"
            let h = try DocxHtml(pkg, options: options).convert()
            try h.html.write(to: out.appendingPathComponent(base + ".html"), atomically: true, encoding: .utf8)
            let media = h.media.keys.sorted().map { "\"\($0)\":\"\(h.media[$0]!)\"" }.joined(separator: ",")
            let notes = h.notes.map { "\"" + $0.replacingOccurrences(of: "\"", with: "'") + "\"" }.joined(separator: ",")
            let json = "{\"media\":{\(media)},\"page\":[\(h.page.widthPt),\(h.page.heightPt),\(h.page.top),\(h.page.right),\(h.page.bottom),\(h.page.left)],\"notes\":[\(notes)],\"furniture\":\"\(String(describing: h.furniture).replacingOccurrences(of: "\"", with: "'"))\"}"
            try json.write(to: out.appendingPathComponent(base + ".json"), atomically: true, encoding: .utf8)
            print("converted \(name)")
        } catch {
            print("failed \(name): \(error)")
        }
    }
}

let results = WordChecks.run()
var failed = 0
for r in results {
    if r.passed {
        print("ok    \(r.name)")
    } else {
        failed += 1
        print("FAIL  \(r.name): \(r.detail)")
    }
}
print("\(results.count - failed) of \(results.count) Word checks passed")
exit(failed == 0 ? 0 : 1)
