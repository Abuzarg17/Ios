import Foundation

// Checks for Scan document; run by Tests/run-docscan-checks.sh. DOCSCAN_SHOTS=<folder> keeps pictures of what was made.

setvbuf(stdout, nil, _IOLBF, 0)
var passed = 0, failed = 0

func check(_ what: String, _ ok: Bool, line: Int = #line) {
    if ok { passed += 1 } else { failed += 1; print("FAILED line \(line): \(what)") }
}

func same<T: Equatable>(_ what: String, _ got: T, _ want: T, line: Int = #line) {
    check("\(what): got \(got), want \(want)", got == want, line: line)
}

let parts: [(String, () -> Void)] = [("looks", looksChecks), ("clean-up", cleanUpChecks), ("paper", paperChecks), ("bent", bentChecks), ("bent-other", bentOtherChecks), ("flat", flatChecks),
                                  ("store", storeChecks), ("habits", habitsChecks), ("crop", cropChecks), ("pdf", pdfChecks)]
let wanted = CommandLine.arguments.dropFirst().filter { !$0.hasPrefix("-") }
for (name, run) in parts where wanted.isEmpty || wanted.contains(name) {
    let start = Date(), before = passed + failed
    run()
    print("\(name): \(passed + failed - before) checks in \(String(format: "%.1f", Date().timeIntervalSince(start))) s")
}
print("Scan document: \(passed) passed, \(failed) failed")
exit(failed == 0 ? 0 : 1)
