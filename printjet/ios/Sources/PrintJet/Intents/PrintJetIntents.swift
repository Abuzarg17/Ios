import AppIntents
import SwiftUI
import UniformTypeIdentifiers

/*
 Siri, Spotlight, Shortcuts and the Action button. The intents live in the app target (no
 extension, so no extra App ID for a free Apple ID): iOS runs them in PrintJet's process.
 Those that need a screen open the app (openAppWhenRun) and hand it an AppRoute or a document;
 "Check my printer" answers without opening it.
 */

/// The intents' errors, as Siri and Shortcuts say them.
struct IntentProblem: Error, CustomLocalizedStringResourceConvertible {
    var localizedStringResource: LocalizedStringResource
    init(_ text: LocalizedStringResource) { localizedStringResource = text }
}

/// Clears the print screen for a new document, unless a job is under way there (a side 2 waiting
/// to be turned over would be lost).
@MainActor
private func makeRoom() throws {
    let state = AppState.shared
    switch state.job {
    case .preparing?, .sending?:
        throw IntentProblem("PrintJet is still sending a job. Try again when it's done.")
    case .turnOver?:
        throw IntentProblem("PrintJet is waiting for you to turn the pages over. Print or skip side 2 first.")
    default:
        state.closeDocument()
    }
}

/// Makes [printer] the chosen one, for intents that open the print screen.
@MainActor
private func choose(_ printer: PrinterEntity?) {
    guard let printer else { return }
    let state = AppState.shared
    if let known = state.printers.first(where: { $0.id == printer.id }) {
        state.choose(known)
    } else {
        // Not found by this run's scan yet: chosen now, checked once the scan finds it.
        state.selectedID = printer.id
    }
}

struct PrintTestPageIntent: AppIntent {
    static let title: LocalizedStringResource = "Print a test page"
    static let description = IntentDescription("Opens PrintJet's test page, ready to print.")
    static let openAppWhenRun = true

    @Parameter(title: "Printer")
    var printer: PrinterEntity?

    static var parameterSummary: some ParameterSummary {
        Summary("Print a test page on \(\.$printer)")
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        try makeRoom()
        choose(printer)
        Locks.shared.whenOpen { AppState.shared.openTestPage() }
        return .result()
    }
}

struct PrintPhotosIntent: AppIntent {
    static let title: LocalizedStringResource = "Print photos"
    static let description = IntentDescription("Opens PrintJet and shows your photo library to choose photos to print.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        Locks.shared.whenOpen { AppState.shared.route = .photos }
        return .result()
    }
}

struct MakePassportPhotoIntent: AppIntent {
    static let title: LocalizedStringResource = "Make a passport photo"
    static let description = IntentDescription("Opens PrintJet's passport and visa photo maker.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        Locks.shared.whenOpen { AppState.shared.route = .passport }
        return .result()
    }
}

struct ScanDocumentIntent: AppIntent {
    static let title: LocalizedStringResource = "Scan a document"
    static let description = IntentDescription("Opens PrintJet's document scanner to scan paper with the camera and print it.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        Locks.shared.whenOpen { AppState.shared.route = .scanDocument }
        return .result()
    }
}

/// A PDF or picture from Shortcuts (Files, Share Sheet input, a downloaded file), opened in the
/// print screen.
struct PrintFileIntent: AppIntent {
    static let title: LocalizedStringResource = "Print file"
    static let description = IntentDescription("Opens a PDF or picture in PrintJet, ready to print.")
    static let openAppWhenRun = true

    @Parameter(title: "File", supportedTypeIdentifiers: ["com.adobe.pdf", "public.image"],
               inputConnectionBehavior: .connectToPreviousIntentResult)
    var file: IntentFile

    @Parameter(title: "Printer")
    var printer: PrinterEntity?

    static var parameterSummary: some ParameterSummary {
        Summary("Print \(\.$file) on \(\.$printer)")
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        let data = file.data
        let title = (file.filename as NSString).deletingPathExtension.nilIfEmpty ?? "Document"
        let isPDF = file.type?.conforms(to: .pdf) == true || data.starts(with: Array("%PDF".utf8))
        let doc: PrintDocument?
        if isPDF {
            doc = PrintDocument.pdf(data, title: title)
        } else {
            // Kept as a file and decoded at print size, not as a whole 48 MP UIImage.
            let url = PhotoFiles.newURL(extension: file.type?.preferredFilenameExtension ?? "jpg")
            let photo = (try? data.write(to: url)) != nil ? PhotoSource(file: url, ownsFile: true) : nil
            doc = photo.flatMap { PrintDocument.photos([$0], title: title) }
        }
        guard let doc else { throw IntentProblem("PrintJet can't open that file. It prints PDFs and pictures.") }
        try makeRoom()
        choose(printer)
        Locks.shared.whenOpen { AppState.shared.open(doc) }
        return .result()
    }
}

/// Status and ink levels, said by Siri and shown as a small card, without opening PrintJet.
struct CheckPrinterIntent: AppIntent {
    static let title: LocalizedStringResource = "Check my printer"
    static let description = IntentDescription("Tells whether your printer is ready, and its ink levels when the printer reports them.")

    @Parameter(title: "Printer")
    var printer: PrinterEntity?

    static var parameterSummary: some ParameterSummary {
        Summary("Check \(\.$printer)")
    }

    func perform() async throws -> some IntentResult & ProvidesDialog & ShowsSnippetView {
        guard let target = IntentPrinterStore.printer(id: printer?.id) else {
            let text = IntentPrinterStore.all().isEmpty
                ? "PrintJet hasn't found a printer yet. Open PrintJet on the same Wi-Fi as your printer."
                : "Choose a printer in PrintJet first."
            return .result(dialog: "\(text)", view: PrinterStatusSnippet(name: nil, status: nil))
        }
        let status = await PrinterStatusProbe.check(target)
        return .result(dialog: "\(Self.sentence(name: target.displayName, status: status))",
                       view: PrinterStatusSnippet(name: target.displayName, status: status))
    }

    /// What Siri says: "HP Smart Tank is ready. Ink: black 80%, colour 45%."
    static func sentence(name: String, status: PrinterStatus) -> String {
        var parts: [String] = []
        switch status.state {
        case .unreachable:
            return "\(name) isn't responding. Check that it's on and on the same Wi-Fi as this iPhone."
        case .printing: parts.append("\(name) is printing.")
        case .stopped: parts.append("\(name) has stopped.")
        case .idle, .answering: parts.append(status.problems.isEmpty ? "\(name) is ready." : "\(name) needs attention.")
        }
        if !status.problems.isEmpty { parts.append(status.problems.joined(separator: ". ") + ".") }
        // Every ink, an unmeasured one too: "tri-colour some ink left". A laser's are toner.
        // An ink-tank printer's are all unknown: the note says it once.
        let allUnknown = status.inkNote != nil && status.inks.allSatisfy { $0.supplyLevel == .unknown }
        if !status.inks.isEmpty, !allUnknown {
            let word = status.inks.allSatisfy { $0.kind == .toner } ? "Toner" : "Ink"
            parts.append("\(word): " + status.inks.map { "\($0.label.lowercased()) \($0.supplyLevel.text($0.kind).lowercased())" }.joined(separator: ", ") + ".")
        } else if status.state == .answering {
            parts.append("It didn't report its ink levels.")
        }
        if let note = status.inkNote { parts.append(note) }
        return parts.joined(separator: " ")
    }
}

/// The phrases Siri and Spotlight know without any setup; each can go on the Action button.
struct PrintJetShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: CheckPrinterIntent(), phrases: [
            "Check my printer in \(.applicationName)",
            "Check my printer with \(.applicationName)",
            "\(.applicationName) printer status",
            "How much ink is left in \(.applicationName)",
        ], shortTitle: "Check printer", systemImageName: "printer")
        AppShortcut(intent: PrintPhotosIntent(), phrases: [
            "Print photos with \(.applicationName)",
            "Print photos in \(.applicationName)",
            "\(.applicationName) print photos",
        ], shortTitle: "Print photos", systemImageName: "photo.on.rectangle")
        AppShortcut(intent: PrintTestPageIntent(), phrases: [
            "Print a test page with \(.applicationName)",
            "Print a test page in \(.applicationName)",
            "\(.applicationName) test page",
        ], shortTitle: "Test page", systemImageName: "printer.dotmatrix")
        AppShortcut(intent: MakePassportPhotoIntent(), phrases: [
            "Make a passport photo with \(.applicationName)",
            "Make a passport photo in \(.applicationName)",
            "\(.applicationName) passport photo",
        ], shortTitle: "Passport photo", systemImageName: "person.crop.square")
        AppShortcut(intent: ScanDocumentIntent(), phrases: [
            "Scan a document with \(.applicationName)",
            "Scan a document in \(.applicationName)",
            "\(.applicationName) scan",
        ], shortTitle: "Scan document", systemImageName: "doc.viewfinder")
    }

    static let shortcutTileColor: ShortcutTileColor = .blue
}
