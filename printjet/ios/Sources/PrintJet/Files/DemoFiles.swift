import PDFKit
import UIKit

/// Made-up documents for the sample screens.
@MainActor
enum DemoFiles {
    /// A new My files with a few documents in it.
    static func folder() -> URL {
        let dir = FileManager.default.temporaryDirectory.appending(path: "Demo files", directoryHint: .isDirectory)
        try? FileManager.default.removeItem(at: dir)
        guard DemoTools.withFiles else { return dir }
        UserDefaults.standard.set(DemoMode.screen == "files-grid", forKey: "filesGrid")
        let store = LibraryStore(dir: dir, pagesIn: Library.pages)
        do {
            let bills = try store.addFolder("Bills")
            let work = FileManager.default.temporaryDirectory.appending(path: "Demo new", directoryHint: .isDirectory)
            try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
            func pdf(_ name: String, _ pages: [(String, [String])]) throws -> NewDoc {
                let to = work.appending(path: "\(name).pdf")
                try page(pages).write(to: to)
                return NewDoc(to, take: true)
            }
            let agreement = try store.add([pdf("Rental agreement", (1...3).map { ("Rental agreement", ["Page \($0) of 3"] + clauses) })])
            try store.add([pdf("Garden plan", [("Garden plan", (1...18).map { "Row \($0): carrots, beans and a little parsley beside the path." })])])
            let picture = work.appending(path: "Market.jpg")
            try DemoMode.photo(.hills).jpegData(compressionQuality: 0.8)?.write(to: picture)
            try store.add([NewDoc(picture, take: true)])
            let notes = work.appending(path: "Notes for the meeting on Monday.txt")
            try Data("Bring the plan, the keys and two chairs.\n\nAsk about the parking space.".utf8).write(to: notes)
            try store.add([NewDoc(notes, take: true)])
            let letter = work.appending(path: "Letter to the school.docx")
            try Markdown.docx("# Letter to the school\n\nDear Ms Miller,\n\nour daughter can't come on **Friday**, as she has an appointment at the doctor's.\n\nKind regards").write(to: letter)
            try store.add([NewDoc(letter, take: true)])
            try store.add([pdf("Electricity, October", [("Electricity bill", ["October 2026", "Used: 214 kWh", "To pay: 61.40"])]), pdf("Water, third quarter", [("Water bill", ["July to September 2026", "Used: 31 m³", "To pay: 88.15"])])], to: bills.id)
            if DemoMode.screen == "files-safe" || DemoMode.screen?.hasPrefix("lock-") == true {
                try store.add([pdf("Passport copy", [("Passport", ["A sample, not a real one."])]), pdf("Will", [("Will", ["A sample, not a real one."])])], to: LibraryStore.safe)
                try store.addFolder("Doctor", lock: ItemLock(pin: Pins.keep("1234"), face: false))
            }
            if let first = agreement.first { try store.update(first.id) { $0.starred = true; $0.reminder = DocReminder(at: Date().addingTimeInterval(864_000), text: "Give notice") } }
            if let plan = store.tree.docs.first(where: { $0.name == "Garden plan" }) { try store.update(plan.id) { $0.reminder = DocReminder(at: Date().addingTimeInterval(-3600)) } }
        } catch { NSLog("PrintJet: sample files: %@", error.localizedDescription) }
        return dir
    }

    private static let clauses = [
        "1. The flat is let for living only. It has two rooms, a kitchen and a bath.",
        "2. The rent is 740 a month, payable on the third working day.",
        "3. The deposit is two months' rent and is paid back within six months.",
        "4. The tenant tells the landlord about damage at once.",
        "5. Either side can end the agreement with three months' notice.",
    ]

    /// Plain pages with a heading and lines, with real text in them.
    static func page(_ pages: [(String, [String])]) -> Data {
        let box = CGRect(x: 0, y: 0, width: 595, height: 842)
        return UIGraphicsPDFRenderer(bounds: box).pdfData { ctx in
            for (title, lines) in pages {
                ctx.beginPage()
                (title as NSString).draw(at: CGPoint(x: 60, y: 60), withAttributes: [.font: UIFont.boldSystemFont(ofSize: 24)])
                var y: CGFloat = 120
                for line in lines {
                    let words = NSAttributedString(string: line, attributes: [.font: UIFont.systemFont(ofSize: 13)])
                    let high = words.boundingRect(with: CGSize(width: 475, height: 1000), options: .usesLineFragmentOrigin, context: nil).height
                    words.draw(with: CGRect(x: 60, y: y, width: 475, height: high), options: .usesLineFragmentOrigin, context: nil)
                    y += high + 14
                }
            }
        }
    }
}
