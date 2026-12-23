import AppIntents
import SwiftUI
import WidgetKit

/*
 The Printer widget: Home Screen small and medium (with StandBy, which uses the small one), and
 Lock Screen circular, rectangular and inline. It asks the printer itself (PrinterProbe.swift)
 every 20 minutes, every 5 while a job is printing or the printer is stopped, and whenever the
 app reloads it after sending a job. The views are in Sources/PrintJet/HomeWidgets.
 */
struct PrinterStatusWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "PrinterStatus", intent: PrinterWidgetIntent.self, provider: PrinterProvider()) { entry in
            PrinterWidgetEntryView(entry: entry)
        }
        .configurationDisplayName("Printer")
        .description("Your printer's status, ink and print jobs, with quick ways to print.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

struct PrinterWidgetEntryView: View {
    @Environment(\.widgetFamily) private var family
    var entry: PrinterEntry

    var body: some View {
        PrinterWidgetView(snapshot: entry.snapshot, family: family)
            .widgetURL(WidgetDestination.home.url)
            .containerBackground(for: .widget) { Color(uiColor: .systemBackground) }
    }
}

// MARK: - Settings

/// Long-press → Edit Widget: which printer. Blank shows the first printer found on the Wi-Fi.
struct PrinterWidgetIntent: WidgetConfigurationIntent {
    static var title: LocalizedStringResource = "Printer"
    static var description = IntentDescription("Choose the printer this widget shows.")

    @Parameter(title: "Printer")
    var printer: WidgetPrinter?

    @Parameter(title: "IP address", description: "For a printer that isn't found by name, like 192.168.1.20.")
    var address: String?
}

/// A printer found with Bonjour, by its service name.
struct WidgetPrinter: AppEntity {
    var id: String

    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Printer"
    static var defaultQuery = WidgetPrinterQuery()

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(PrinterProvider.shortName(id))") }
}

struct WidgetPrinterQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [WidgetPrinter] {
        identifiers.map { WidgetPrinter(id: $0) }
    }

    func suggestedEntities() async throws -> [WidgetPrinter] {
        let found = (try? await PrinterProbe.browse(seconds: 2.5)) ?? []
        return found.map { WidgetPrinter(id: $0.name) }
    }
}

// MARK: - Timeline

struct PrinterEntry: TimelineEntry {
    var date: Date
    var snapshot: PrinterSnapshot
}

struct PrinterProvider: AppIntentTimelineProvider {

    func placeholder(in context: Context) -> PrinterEntry {
        PrinterEntry(date: Date(), snapshot: .sample)
    }

    func snapshot(for configuration: PrinterWidgetIntent, in context: Context) async -> PrinterEntry {
        // The widget gallery: a sample, at once.
        if context.isPreview { return PrinterEntry(date: Date(), snapshot: .sample) }
        return PrinterEntry(date: Date(), snapshot: await Self.load(configuration))
    }

    func timeline(for configuration: PrinterWidgetIntent, in context: Context) async -> Timeline<PrinterEntry> {
        let snapshot = await Self.load(configuration)
        let busy = snapshot.status == .printing || snapshot.status == .stopped
        let next = Date().addingTimeInterval(busy ? 5 * 60 : 20 * 60)
        return Timeline(entries: [PrinterEntry(date: Date(), snapshot: snapshot)], policy: .after(next))
    }

    /// Finds the printer and asks it; falls back to what it said last time when it doesn't
    /// answer.
    static func load(_ config: PrinterWidgetIntent) async -> PrinterSnapshot {
        let target: PrinterProbe.Target
        if let address = config.address, let typed = PrinterProbe.target(address: address) {
            target = typed
        } else {
            let found: [PrinterProbe.Target]
            do {
                found = try await PrinterProbe.browse()
            } catch PrinterProbe.Failure.noAccess {
                return PrinterSnapshot(printer: "PrintJet", status: .noAccess, updated: Date())
            } catch {
                found = []
            }
            let wanted = config.printer?.id
            guard let pick = found.first(where: { $0.name == wanted }) ?? (wanted == nil ? found.first : nil) else {
                return offline(wanted ?? lastPrinter)
            }
            target = pick
        }
        do {
            let snap = try await PrinterProbe.snapshot(of: target, displayName: shortName(target.name))
            save(snap, for: target.name)
            return snap
        } catch {
            return offline(target.name)
        }
    }

    /// The printer's last answer, marked as not answering now; or "No printer found".
    private static func offline(_ name: String?) -> PrinterSnapshot {
        guard let name else { return .sampleNone }
        if var cached = cache(for: name) {
            cached.status = .offline
            cached.message = nil
            if cached.job?.active == true { cached.job = nil }
            return cached
        }
        return PrinterSnapshot(printer: shortName(name), status: .offline, updated: Date())
    }

    // The extension's own defaults: what each printer said last.
    private static let defaults = UserDefaults.standard

    private static var lastPrinter: String? { defaults.string(forKey: "lastPrinter") }

    private static func save(_ snap: PrinterSnapshot, for name: String) {
        defaults.set(name, forKey: "lastPrinter")
        if let data = try? JSONEncoder().encode(snap) { defaults.set(data, forKey: "printer." + name) }
    }

    private static func cache(for name: String) -> PrinterSnapshot? {
        guard let data = defaults.data(forKey: "printer." + name) else { return nil }
        return try? JSONDecoder().decode(PrinterSnapshot.self, from: data)
    }

    /// "HP Smart Tank 580-590 series [1A2B3C]" reads as "HP Smart Tank 580-590 series".
    static func shortName(_ name: String) -> String {
        if let bracket = name.range(of: " [", options: .backwards), name.hasSuffix("]") {
            return String(name[..<bracket.lowerBound])
        }
        return name
    }
}

// MARK: - Control Center (iOS 18)

/// "Print photos", "Test page" and "Scan" in Control Center, on the Lock Screen and on the Action
/// button. Each opens PrintJet there (WidgetOpenIntent, run in the app).
@available(iOS 18.0, *)
struct PrintPhotosControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "app.printjet.ios.control.photos") {
            ControlWidgetButton(action: WidgetOpenIntent(target: .photos)) {
                Label("Print photos", systemImage: "photo.on.rectangle")
            }
        }
        .displayName("Print photos")
        .description("Opens PrintJet to choose photos to print.")
    }
}

@available(iOS 18.0, *)
struct TestPageControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "app.printjet.ios.control.testpage") {
            ControlWidgetButton(action: WidgetOpenIntent(target: .testPage)) {
                Label("Test page", systemImage: "printer.dotmatrix")
            }
        }
        .displayName("Test page")
        .description("Opens PrintJet with a test page ready to print.")
    }
}

@available(iOS 18.0, *)
struct ScanControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "app.printjet.ios.control.scan") {
            ControlWidgetButton(action: WidgetOpenIntent(target: .scan)) {
                Label("Scan", systemImage: "doc.viewfinder")
            }
        }
        .displayName("Scan")
        .description("Opens PrintJet to scan a document.")
    }
}
